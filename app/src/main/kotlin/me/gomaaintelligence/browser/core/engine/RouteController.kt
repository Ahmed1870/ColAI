package me.gomaaintelligence.browser.core.engine

import android.content.Context
import android.util.Log
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gomaaintelligence.browser.core.database.SessionDao
import me.gomaaintelligence.browser.core.model.IdentityRoute
import me.gomaaintelligence.browser.core.model.NavigationDecision
import me.gomaaintelligence.browser.core.model.RouteGate
import me.gomaaintelligence.browser.core.model.RouteKind
import me.gomaaintelligence.browser.core.model.Session
import me.gomaaintelligence.browser.core.network.RejectEndpoint
import me.gomaaintelligence.browser.core.network.RouteEntry
import me.gomaaintelligence.browser.core.network.RouterUpstream
import me.gomaaintelligence.browser.core.network.Socks5Router
import me.gomaaintelligence.browser.core.network.SocksExitChecker
import me.gomaaintelligence.browser.core.network.tor.AndroidTorPoolFactory
import me.gomaaintelligence.browser.core.network.tor.CountryCode
import me.gomaaintelligence.browser.core.network.tor.TorInstanceState
import me.gomaaintelligence.browser.core.network.tor.TorPool
import me.gomaaintelligence.browser.feature.identities.ExitStatus

/**
 * Owns the local routing fabric: SOCKS5 router (18080), independent reject
 * endpoint (18081), per-country C-tor pool, and the Route Guard extension
 * pushes. Every identity's traffic — including intended-direct — leaves
 * through the router by name; there is no direct fallback anywhere.
 *
 * Country switch contract: DB epoch+1, router table swap (old-epoch live
 * connections are cut by the router), extension map push + ack, then the
 * caller reloads the same page in the same container. Other identities'
 * routes, epochs and connections are never touched.
 */
object RouteController {
    private const val TAG = "RouteController"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Per-boot router password; never persisted, never leaves the device. */
    private val routerPassword: String = ByteArray(18).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    @Volatile private var router: Socks5Router? = null
    @Volatile private var rejectEndpoint: RejectEndpoint? = null
    @Volatile private var torPool: TorPool? = null

    private val _fabricReady = MutableStateFlow(false)
    /** Router + reject endpoint listening. Navigation also needs the guard. */
    val fabricReady: StateFlow<Boolean> = _fabricReady.asStateFlow()

    private val _exitStatuses = MutableStateFlow<Map<String, ExitStatus>>(emptyMap())
    val exitStatuses: StateFlow<Map<String, ExitStatus>> = _exitStatuses.asStateFlow()

    /**
     * identityId -> revision, bumped whenever that identity's upstream
     * becomes healthy (e.g. its Tor country finished bootstrapping) so a
     * navigation deferred by the gate can proceed without user action.
     */
    private val _routeRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val routeRevisions: StateFlow<Map<String, Long>> = _routeRevisions.asStateFlow()

    /** Identities currently registered, by id, with their live route. */
    private val registered = mutableMapOf<String, IdentityRoute>()

    @Synchronized
    fun init(context: Context) {
        if (router != null) return
        try {
            val reject = RejectEndpoint().also { it.start() }
            val socks = Socks5Router(routerPassword).also { it.start() }
            rejectEndpoint = reject
            router = socks
            torPool = AndroidTorPoolFactory.create(context.applicationContext)
            _fabricReady.value = true
            Log.i(TAG, "Routing fabric ready: router=${socks.boundPort} reject=${reject.boundPort}")
            observeTorPool()
        } catch (e: Exception) {
            // Fail closed: fabricReady stays false, navigation stays blocked,
            // and the reason is visible instead of silent direct browsing.
            Log.e(TAG, "Routing fabric failed to start; navigation stays blocked", e)
            _fabricReady.value = false
        }
    }

    /** Prewarm candidate countries (open identities' + strong Tor exits). */
    fun prewarmCandidates(sessions: List<Session>) {
        val pool = torPool ?: return
        val fromSessions = sessions
            .filter { it.routeKind == RouteKind.TOR.name }
            .mapNotNull { CountryCode.parseOrNull(it.routeCountry) }
        val strong = listOf("NL", "DE").mapNotNull { CountryCode.parseOrNull(it) }
        scope.launch { pool.prewarm((fromSessions + strong).distinct()) }
    }

    private fun observeTorPool() {
        val pool = torPool ?: return
        scope.launch {
            pool.statuses.collect { statuses ->
                // A country that just became Ready may unblock identities
                // whose route was registered fail-closed while bootstrapping.
                val waiting = synchronized(registered) { registered.toMap() }
                for ((identityId, route) in waiting) {
                    if (route.kind != RouteKind.TOR) continue
                    val code = CountryCode.parseOrNull(route.country) ?: continue
                    if (statuses[code]?.state is TorInstanceState.Ready) {
                        val entry = router?.route(identityId)
                        if (entry != null && !entry.healthy) {
                            registerRoute(identityId, route)
                            bumpRevision(identityId)
                            checkExit(identityId, route)
                        }
                    }
                }
            }
        }
    }

    private fun bumpRevision(identityId: String) {
        _routeRevisions.value =
            _routeRevisions.value + (identityId to ((_routeRevisions.value[identityId] ?: 0L) + 1L))
    }

    private fun upstreamFor(identityId: String, route: IdentityRoute): Pair<RouterUpstream, Boolean> =
        when (route.kind) {
            RouteKind.DIRECT -> RouterUpstream.Direct to true
            RouteKind.TOR -> {
                val code = CountryCode.parseOrNull(route.country)
                val endpoint = code?.let { torPool?.endpoint(it) }
                if (code != null && endpoint != null) {
                    // Per-identity+epoch SOCKS auth: IsolateSOCKSAuth keeps
                    // this identity's circuits separate inside the instance.
                    RouterUpstream.Socks5(
                        host = endpoint.socksHost,
                        port = endpoint.socksPort,
                        username = "id-$identityId-${route.epoch}",
                        password = "x"
                    ) to true
                } else {
                    // Tor country not ready (or pool absent): fail closed.
                    // observeTorPool re-registers when it becomes Ready.
                    code?.let { torPool?.ensureCountry(it); torPool?.markInUse(it, true) }
                    RouterUpstream.Dead to false
                }
            }
            // Imported exits (WireGuard/SOCKS) land with sing-box; until then
            // an imported route is honestly blocked, never direct.
            RouteKind.IMPORTED -> RouterUpstream.Dead to false
        }

    /**
     * Registers [session]'s route in the router and pushes it to the Route
     * Guard extension. Returns true when the upstream is healthy now.
     * Navigation additionally requires guard ready + tab bound + acked epoch
     * (see [navigationDecision]).
     */
    fun prepareIdentity(session: Session): Boolean {
        val route = IdentityRoute.fromSession(session)
        return registerRoute(session.id, route)
    }

    private fun registerRoute(identityId: String, route: IdentityRoute): Boolean {
        val socks = router ?: return false
        val (upstream, healthy) = upstreamFor(identityId, route)
        socks.setRoute(
            identityId,
            RouteEntry(
                kind = route.kind,
                country = route.country,
                epoch = route.epoch,
                upstream = upstream,
                healthy = healthy
            )
        )
        synchronized(registered) { registered[identityId] = route }
        RouteGuardManager.setIdentityRoute(
            identityId = identityId,
            routeId = "${route.kind.name.lowercase()}:${route.country?.lowercase() ?: "direct"}",
            epoch = route.epoch,
            socksUsername = route.socksUsername(identityId),
            socksPassword = routerPassword
        )
        if (!healthy) {
            _exitStatuses.value = _exitStatuses.value + (identityId to ExitStatus.Blocked(
                when (route.kind) {
                    RouteKind.TOR -> "مخرج الدولة لسه بيجهّز، التصفح متوقف لحد ما يجهز"
                    RouteKind.IMPORTED -> "المخرج المستورد لسه مش مفعّل"
                    RouteKind.DIRECT -> "المسار متوقف"
                }
            ))
        }
        return healthy
    }

    /** Full fail-closed gate for navigating [session] right now. */
    fun navigationDecision(session: Session): NavigationDecision {
        if (!_fabricReady.value) return NavigationDecision.BLOCK
        val route = IdentityRoute.fromSession(session)
        val entry = router?.route(session.id)
        if (entry == null || entry.epoch != route.epoch || !entry.healthy) {
            return NavigationDecision.BLOCK
        }
        return RouteGate.decide(
            route = route,
            guardReady = RouteGuardManager.isReady.value,
            tabBoundToIdentity = RouteGuardManager.boundTabs.value.containsKey(session.id),
            pushedEpoch = RouteGuardManager.pushedEpochs.value[session.id]
        )
    }

    /**
     * Switches one identity's country while standing on its tab: DB epoch+1,
     * router swap, extension push, exit check. The caller reloads the same
     * page; no other identity is touched. Returns the updated session.
     */
    suspend fun switchRoute(
        session: Session,
        kind: RouteKind,
        country: String?,
        sessionDao: SessionDao
    ): Session = withContext(Dispatchers.IO) {
        // Release the old Tor country from in-use protection.
        IdentityRoute.fromSession(session).let { old ->
            if (old.kind == RouteKind.TOR) {
                CountryCode.parseOrNull(old.country)?.let { torPool?.markInUse(it, false) }
            }
        }
        sessionDao.updateRoute(session.id, kind.name, country?.uppercase())
        val updated = sessionDao.getSessionByIdSync(session.id) ?: session.copy(
            routeKind = kind.name,
            routeCountry = country?.uppercase(),
            routeEpoch = session.routeEpoch + 1
        )
        _exitStatuses.value = _exitStatuses.value + (updated.id to ExitStatus.Checking)
        val healthy = prepareIdentity(updated)
        if (healthy) checkExit(updated.id, IdentityRoute.fromSession(updated))
        updated
    }

    /** Exit check through the router with this identity's own route name. */
    fun checkExit(identityId: String, route: IdentityRoute) {
        _exitStatuses.value = _exitStatuses.value + (identityId to ExitStatus.Checking)
        scope.launch {
            val result = runCatching {
                SocksExitChecker().check(route.socksUsername(identityId), routerPassword)
            }
            _exitStatuses.value = _exitStatuses.value + (identityId to result.fold(
                onSuccess = { check ->
                    ExitStatus.Verified(
                        countryCode = check.country ?: "??",
                        ip = check.ip,
                        latencyMs = check.elapsedMs,
                        checkedAtEpochMs = System.currentTimeMillis()
                    )
                },
                onFailure = { e ->
                    Log.w(TAG, "Exit check failed for $identityId: ${e.message}")
                    ExitStatus.Failed("فحص الخروج فشل، الدولة غير مؤكدة")
                }
            ))
        }
    }

    fun forgetIdentity(identityId: String) {
        router?.removeRoute(identityId)
        RouteGuardManager.removeIdentityRoute(identityId)
        synchronized(registered) { registered.remove(identityId) }
        _exitStatuses.value = _exitStatuses.value - identityId
    }
}
