package me.gomaaintelligence.browser.core.model

/** How an identity's traffic leaves the device. */
enum class RouteKind {
    /** Intended direct exit (still routed through the local router by name). */
    DIRECT,

    /** Tor exit restricted to [IdentityRoute.country] where exits exist. */
    TOR,

    /** User-imported WireGuard/SOCKS exit. */
    IMPORTED
}

/**
 * One identity's network route. Changing country produces a new route with
 * epoch+1; the router and the Route Guard extension reject older epochs, so
 * connections from the previous country cannot be reused silently.
 */
data class IdentityRoute(
    val kind: RouteKind = RouteKind.DIRECT,
    val country: String? = null,
    val epoch: Long = 0
) {
    init {
        require(epoch >= 0) { "epoch must be >= 0" }
        if (kind == RouteKind.DIRECT) {
            require(country == null) { "direct route has no exit country" }
        } else {
            require(!country.isNullOrBlank()) { "routed exit needs a country" }
            require(country.length == 2 && country.all { it.isLetter() }) {
                "country must be an ISO 3166-1 alpha-2 code"
            }
        }
    }

    /** Country change while standing on the tab: same identity, new epoch. */
    fun switchedTo(kind: RouteKind, country: String?): IdentityRoute =
        IdentityRoute(kind, country?.uppercase(), epoch + 1)

    /** SOCKS username the local router uses to select and validate this route. */
    fun socksUsername(identityId: String): String =
        "r:${kind.name.lowercase()}:${country?.lowercase() ?: "direct"}:$epoch:$identityId"

    companion object {
        fun fromSession(session: Session): IdentityRoute {
            val kind = runCatching { RouteKind.valueOf(session.routeKind) }
                .getOrDefault(RouteKind.DIRECT)
            return if (kind == RouteKind.DIRECT) {
                IdentityRoute(RouteKind.DIRECT, null, session.routeEpoch)
            } else {
                IdentityRoute(kind, session.routeCountry, session.routeEpoch)
            }
        }
    }
}

/** Fail-closed navigation decision for one identity. */
enum class NavigationDecision { ALLOW, BLOCK }

object RouteGate {
    /**
     * A routed identity may navigate only when the Route Guard is ready, the
     * tab is bound to this identity, and the route was pushed at the current
     * epoch. Anything unknown blocks; it never falls back to direct.
     */
    fun decide(
        route: IdentityRoute,
        guardReady: Boolean,
        tabBoundToIdentity: Boolean,
        pushedEpoch: Long?
    ): NavigationDecision {
        if (route.kind == RouteKind.DIRECT) {
            // Even intended-direct traffic passes the local router by name,
            // so it needs the same guard/binding proof as any other route.
            return if (guardReady && tabBoundToIdentity && pushedEpoch == route.epoch) {
                NavigationDecision.ALLOW
            } else {
                NavigationDecision.BLOCK
            }
        }
        return if (guardReady && tabBoundToIdentity && pushedEpoch == route.epoch) {
            NavigationDecision.ALLOW
        } else {
            NavigationDecision.BLOCK
        }
    }
}
