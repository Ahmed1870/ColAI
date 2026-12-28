package me.gomaaintelligence.browser.core.network.tor

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

/**
 * Pool of C-tor instances, one process per exit country, behind the local
 * SOCKS router. The router asks for a country's endpoint; this pool owns
 * starting, warming, capping and stopping the instances.
 *
 * Exit verification is deliberately NOT done here and NOT duplicated: when a
 * country is [TorInstanceState.Ready], [endpoint] returns its loopback SOCKS
 * endpoint and the coordinator runs the generic SOCKS exit check through
 * exactly that endpoint (same path the tab will use) before showing a
 * verified-country badge. No circular dependency on the checker.
 */
interface TorPool {
    /**
     * Live snapshot keyed by country. Countries absent from the map are
     * [TorInstanceState.NotRunning]; failed countries stay present with
     * their reason until retried or stopped.
     */
    val statuses: StateFlow<Map<CountryCode, TorCountryStatus>>

    /**
     * Starts the country's instance if needed (or returns the running /
     * bootstrapping one) and returns its current status. Never blocks on
     * bootstrap; use [awaitReady] for that. A previously failed country is
     * retried fresh. Starting may evict the LRU non-in-use warm country.
     */
    fun ensureCountry(country: CountryCode): TorCountryStatus

    /** [ensureCountry] plus waiting until Ready/Failed or [timeoutMs]. */
    suspend fun awaitReady(country: CountryCode, timeoutMs: Long = DEFAULT_BOOTSTRAP_TIMEOUT_MS): TorCountryStatus

    fun status(country: CountryCode): TorCountryStatus

    /** SOCKS endpoint only when Ready; null otherwise (fail-closed). */
    fun endpoint(country: CountryCode): TorEndpoint?

    /**
     * Warms [countries] in order up to the warm cap; the rest are reported
     * skipped in the returned plan instead of being started and evicted.
     */
    fun prewarm(countries: List<CountryCode>): WarmPoolPolicy.PrewarmPlan

    /**
     * Tells the pool a country is used by an open tab (protected from LRU
     * eviction) or released. The coordinator owns this bookkeeping.
     */
    fun markInUse(country: CountryCode, inUse: Boolean)

    /** Stops one country's instance; every other instance is untouched. */
    fun stop(country: CountryCode)

    fun stopAll()

    companion object {
        /** Cold bootstrap measured 40-48s in the spike; warm ~3.6s. */
        const val DEFAULT_BOOTSTRAP_TIMEOUT_MS = 120_000L
    }
}

/**
 * [TorPool] backed by one `libtor.so` child process per country, each with
 * its own DataDirectory/CacheDirectory/torrc under [baseDirectory]/<cc>/ and
 * its own loopback SOCKS port. See [TorProcessLauncher] for why direct
 * process execution is used instead of tor-android's single-instance
 * TorService.
 */
class CtorTorPool(
    private val baseDirectory: File,
    private val binaryLocator: TorBinaryLocator,
    private val launcher: TorProcessLauncher,
    private val geoIpProvider: GeoIpProvider,
    maxWarm: Int = WarmPoolPolicy.DEFAULT_MAX_WARM,
    private val portAllocator: PortAllocator = FreePortAllocator(),
    private val owningControllerPid: () -> Int = { 0 },
    private val stopGraceMs: Long = 3_000
) : TorPool {

    private class Instance(val country: CountryCode) {
        var state: TorInstanceState = TorInstanceState.Bootstrapping(0)
        var process: TorProcessHandle? = null
        var socksPort: Int = -1
        var intentionalStop: Boolean = false
        val logTail = ArrayDeque<String>()

        fun status() = TorCountryStatus(country, state)
    }

    private val lock = Any()
    private val policy = WarmPoolPolicy(maxWarm)
    private val instances = mutableMapOf<CountryCode, Instance>()

    private val _statuses = MutableStateFlow<Map<CountryCode, TorCountryStatus>>(emptyMap())
    override val statuses: StateFlow<Map<CountryCode, TorCountryStatus>> = _statuses.asStateFlow()

    override fun ensureCountry(country: CountryCode): TorCountryStatus = synchronized(lock) {
        val existing = instances[country]
        if (existing != null) {
            val alive = existing.process?.isAlive == true
            when {
                alive && existing.state is TorInstanceState.Ready -> {
                    policy.touch(country)
                    return@synchronized existing.status()
                }
                alive && existing.state is TorInstanceState.Bootstrapping -> {
                    policy.touch(country)
                    return@synchronized existing.status()
                }
                else -> instances.remove(country) // failed or died: retry fresh below
            }
        }
        startLocked(country)
    }

    override suspend fun awaitReady(country: CountryCode, timeoutMs: Long): TorCountryStatus {
        var current = ensureCountry(country)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (current.state is TorInstanceState.Bootstrapping &&
            System.currentTimeMillis() < deadline
        ) {
            delay(100)
            current = status(country)
        }
        return current
    }

    override fun status(country: CountryCode): TorCountryStatus = synchronized(lock) {
        instances[country]?.status()
            ?: TorCountryStatus(country, TorInstanceState.NotRunning)
    }

    override fun endpoint(country: CountryCode): TorEndpoint? = status(country).endpoint

    override fun prewarm(countries: List<CountryCode>): WarmPoolPolicy.PrewarmPlan =
        synchronized(lock) {
            val plan = policy.planPrewarm(countries)
            // synchronized(lock) is reentrant; ensureCountry re-enters safely.
            plan.toStart.forEach { ensureCountry(it) }
            plan
        }

    override fun markInUse(country: CountryCode, inUse: Boolean) {
        synchronized(lock) {
            val evicted = policy.setInUse(country, inUse)
            evicted.forEach { stopLocked(it) }
            publishLocked()
        }
    }

    override fun stop(country: CountryCode) {
        synchronized(lock) {
            stopLocked(country)
            publishLocked()
        }
    }

    override fun stopAll() {
        synchronized(lock) {
            instances.keys.toList().forEach { stopLocked(it) }
            policy.clear()
            publishLocked()
        }
    }

    // ---- internals; every *Locked function runs under [lock] ----

    private fun startLocked(country: CountryCode): TorCountryStatus {
        val binary = binaryLocator.locate()
            ?: return failLocked(
                country,
                "libtor.so not found or not executable in nativeLibraryDir " +
                    "(native libs must be extracted: packaging.jniLibs.useLegacyPackaging)"
            )

        val geoIp = try {
            geoIpProvider.ensureGeoIpFiles()
        } catch (e: IOException) {
            return failLocked(country, "GeoIP install failed: ${e.message}")
        }
        if (!geoIp.isUsable) {
            return failLocked(
                country,
                "GeoIP files missing or empty; refusing to start because " +
                    "ExitNodes {${country.torCode}} cannot be honoured without GeoIP"
            )
        }

        val countryDir = File(baseDirectory, country.torCode)
        val dataDir = File(countryDir, "data")
        val cacheDir = File(countryDir, "cache")
        if (!dataDir.mkdirs() && !dataDir.isDirectory ||
            !cacheDir.mkdirs() && !cacheDir.isDirectory
        ) {
            return failLocked(country, "cannot create instance directories under $countryDir")
        }
        restrictToOwner(dataDir)
        restrictToOwner(cacheDir)

        val socksPort = try {
            portAllocator.allocate()
        } catch (e: IOException) {
            return failLocked(country, "cannot allocate a loopback SOCKS port: ${e.message}")
        }

        val torrcFile = File(countryDir, "torrc")
        try {
            val torrc = TorrcBuilder.build(
                TorrcConfig(
                    country = country,
                    socksPort = socksPort,
                    dataDirectory = dataDir.absolutePath,
                    cacheDirectory = cacheDir.absolutePath,
                    geoIpFile = geoIp.geoIpFile.absolutePath,
                    geoIp6File = geoIp.geoIp6File.absolutePath
                )
            )
            torrcFile.writeText(torrc)
        } catch (e: IOException) {
            return failLocked(country, "cannot write torrc: ${e.message}")
        } catch (e: IllegalArgumentException) {
            return failLocked(country, "invalid torrc configuration: ${e.message}")
        }

        val process = try {
            launcher.launch(
                command = TorCommandBuilder.build(binary, torrcFile, owningControllerPid()),
                workingDirectory = countryDir,
                environment = mapOf(
                    "HOME" to countryDir.absolutePath,
                    "TMPDIR" to cacheDir.absolutePath
                )
            )
        } catch (e: IOException) {
            return failLocked(country, "cannot launch tor process: ${e.message}")
        }

        val instance = Instance(country).apply {
            this.process = process
            this.socksPort = socksPort
        }
        instances[country] = instance
        val evicted = policy.admit(country)
        publishLocked()
        startReader(instance)
        evicted.forEach { stopLocked(it) }
        publishLocked()
        return instance.status()
    }

    private fun failLocked(country: CountryCode, reason: String): TorCountryStatus {
        val instance = Instance(country).apply {
            state = TorInstanceState.Failed(reason)
            intentionalStop = true
        }
        instances[country] = instance
        policy.remove(country)
        publishLocked()
        return instance.status()
    }

    private fun stopLocked(country: CountryCode) {
        val instance = instances.remove(country) ?: run {
            policy.remove(country)
            return
        }
        policy.remove(country)
        destroyAsync(instance)
    }

    private fun destroyAsync(instance: Instance) {
        instance.intentionalStop = true
        val process = instance.process ?: return
        process.destroy() // SIGTERM; tor exits cleanly
        Thread({
            if (!process.waitFor(stopGraceMs)) process.destroyForcibly()
        }, "tor-${instance.country.torCode}-stop").apply { isDaemon = true }.start()
    }

    private fun startReader(instance: Instance) {
        val process = instance.process ?: return
        Thread({
            try {
                process.output.bufferedReader().useLines { lines ->
                    lines.forEach { line -> onLogLine(instance, line) }
                }
            } catch (e: IOException) {
                // Pipe closed by destroy(); exit handling below decides.
            }
            process.waitFor(1_000)
            onProcessExit(instance)
        }, "tor-${instance.country.torCode}-log").apply { isDaemon = true }.start()
    }

    private fun onLogLine(instance: Instance, line: String) {
        synchronized(lock) {
            if (instances[instance.country] !== instance || instance.intentionalStop) return
            instance.logTail.addLast(line)
            while (instance.logTail.size > MAX_LOG_TAIL) instance.logTail.removeFirst()

            when (val event = BootstrapLogParser.parse(line)) {
                is TorLogEvent.Bootstrap -> {
                    if (event.percent >= 100) {
                        instance.state = TorInstanceState.Ready(
                            TorEndpoint(instance.country, TorEndpoint.LOOPBACK, instance.socksPort)
                        )
                    } else if (instance.state !is TorInstanceState.Ready) {
                        val previous = (instance.state as? TorInstanceState.Bootstrapping)?.percent ?: 0
                        instance.state = TorInstanceState.Bootstrapping(
                            percent = maxOf(previous, event.percent),
                            phase = event.phase
                        )
                    }
                    publishLocked()
                }
                is TorLogEvent.SocksListening -> {
                    if (event.host != TorEndpoint.LOOPBACK) {
                        failRunningLocked(
                            instance,
                            "SOCKS listener opened on ${event.host}:${event.port}, not loopback; stopped"
                        )
                    }
                }
                is TorLogEvent.Warning, is TorLogEvent.Error -> {
                    if (BootstrapLogParser.isGeoIpFailure(event)) {
                        failRunningLocked(
                            instance,
                            "GeoIP failure, ExitNodes cannot be honoured: ${line.trim()}"
                        )
                    }
                }
                null -> Unit
            }
        }
    }

    private fun onProcessExit(instance: Instance) {
        synchronized(lock) {
            if (instances[instance.country] !== instance || instance.intentionalStop) return
            val exitCode = instance.process?.exitCodeOrNull()
            val lastLine = instance.logTail.lastOrNull { it.isNotBlank() }?.trim()
            val reason = buildString {
                append("tor process exited")
                if (exitCode != null) append(" (code $exitCode)")
                if (!lastLine.isNullOrBlank()) append(": ").append(lastLine.take(MAX_REASON_CHARS))
            }
            instance.state = TorInstanceState.Failed(reason)
            instance.intentionalStop = true
            policy.remove(instance.country)
            publishLocked()
        }
    }

    /** Fails a running instance and stops its process; reason stays visible. */
    private fun failRunningLocked(instance: Instance, reason: String) {
        instance.state = TorInstanceState.Failed(reason.take(MAX_REASON_CHARS))
        policy.remove(instance.country)
        publishLocked()
        destroyAsync(instance)
    }

    private fun publishLocked() {
        _statuses.value = instances.mapValues { it.value.status() }
    }

    private fun restrictToOwner(dir: File) {
        // Best effort: app-private storage is already owner-only; tor warns
        // when its data directory is group/world accessible.
        dir.setReadable(false, false); dir.setReadable(true, true)
        dir.setWritable(false, false); dir.setWritable(true, true)
        dir.setExecutable(false, false); dir.setExecutable(true, true)
    }

    companion object {
        private const val MAX_LOG_TAIL = 20
        private const val MAX_REASON_CHARS = 500
    }
}

/** Wiring for the app: filesDir/tor-pool, extracted libtor.so, GeoipUtils. */
object AndroidTorPoolFactory {
    fun create(
        context: Context,
        maxWarm: Int = WarmPoolPolicy.DEFAULT_MAX_WARM
    ): TorPool {
        val appContext = context.applicationContext
        return CtorTorPool(
            baseDirectory = File(appContext.filesDir, "tor-pool"),
            binaryLocator = AndroidTorBinaryLocator(appContext),
            launcher = ProcessBuilderTorLauncher(),
            geoIpProvider = AndroidGeoIpProvider(appContext),
            maxWarm = maxWarm,
            owningControllerPid = { android.os.Process.myPid() }
        )
    }
}
