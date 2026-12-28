package me.gomaaintelligence.browser.core.network.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

class TorPoolTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeProcess : TorProcessHandle {
        private val pipeIn = PipedInputStream()
        private val pipeOut = PipedOutputStream(pipeIn)
        @Volatile var alive = true
        @Volatile var exitCode: Int? = null
        @Volatile var destroyed = false

        override val isAlive: Boolean get() = alive
        override val output: InputStream get() = pipeIn
        override fun exitCodeOrNull(): Int? = exitCode

        override fun destroy() {
            destroyed = true
            alive = false
            exitCode = 0
            runCatching { pipeOut.close() }
        }

        override fun destroyForcibly() = destroy()

        override fun waitFor(timeoutMs: Long): Boolean = !alive

        fun emit(line: String) {
            pipeOut.write((line + "\n").toByteArray())
            pipeOut.flush()
        }

        fun crash(code: Int, lastLine: String) {
            emit(lastLine)
            alive = false
            exitCode = code
            runCatching { pipeOut.close() }
        }
    }

    private class FakeLauncher : TorProcessLauncher {
        val processes = mutableListOf<FakeProcess>()
        val commands = mutableListOf<List<String>>()

        override fun launch(
            command: List<String>,
            workingDirectory: File,
            environment: Map<String, String>
        ): TorProcessHandle {
            commands.add(command)
            return FakeProcess().also { processes.add(it) }
        }
    }

    private var nextPort = 19100

    private fun newPool(
        launcher: FakeLauncher,
        maxWarm: Int = 4,
        binary: File? = File("/native/libtor.so")
    ): CtorTorPool {
        val geoDir = temp.newFolder("geo-${System.nanoTime()}")
        val geoIp = File(geoDir, "geoip").apply { writeText("de") }
        val geoIp6 = File(geoDir, "geoip6").apply { writeText("de") }
        return CtorTorPool(
            baseDirectory = temp.newFolder("pool-${System.nanoTime()}"),
            binaryLocator = TorBinaryLocator { binary },
            launcher = launcher,
            geoIpProvider = GeoIpProvider { GeoIpFiles(geoIp, geoIp6) },
            maxWarm = maxWarm,
            portAllocator = PortAllocator { ++nextPort },
            owningControllerPid = { 4242 },
            stopGraceMs = 10
        )
    }

    private fun cc(code: String) = CountryCode.parse(code)

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        fail("timed out waiting for: $description")
    }

    @Test
    fun ensureBootstrapsToReadyWithEndpoint() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher)

        val starting = pool.ensureCountry(cc("DE"))
        assertTrue(starting.state is TorInstanceState.Bootstrapping)
        assertNull(pool.endpoint(cc("DE"))) // fail-closed until ready
        assertEquals(1, launcher.processes.size)
        assertTrue(launcher.commands[0].contains("--__OwningControllerProcess"))

        // Ensuring again does not relaunch.
        pool.ensureCountry(cc("DE"))
        assertEquals(1, launcher.processes.size)

        launcher.processes[0].emit("[notice] Bootstrapped 45% (conn): Connecting")
        waitUntil("45%") {
            (pool.status(cc("DE")).state as? TorInstanceState.Bootstrapping)?.percent == 45
        }

        launcher.processes[0].emit("[notice] Bootstrapped 100% (done): Done")
        waitUntil("ready") { pool.status(cc("DE")).isReady }
        val endpoint = pool.endpoint(cc("DE"))
        assertNotNull(endpoint)
        assertEquals("127.0.0.1", endpoint!!.socksHost)
        assertEquals(cc("DE"), endpoint.country)
        pool.stopAll()
    }

    @Test
    fun stopOneCountryLeavesOtherRunning() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher)
        pool.ensureCountry(cc("DE"))
        pool.ensureCountry(cc("NL"))
        launcher.processes.forEach { it.emit("[notice] Bootstrapped 100% (done): Done") }
        waitUntil("both ready") { pool.status(cc("DE")).isReady && pool.status(cc("NL")).isReady }

        pool.stop(cc("DE"))
        assertEquals(TorInstanceState.NotRunning, pool.status(cc("DE")).state)
        assertTrue(launcher.processes[0].destroyed)
        assertTrue(pool.status(cc("NL")).isReady)
        assertTrue(!launcher.processes[1].destroyed)
        assertNotNull(pool.endpoint(cc("NL")))
        pool.stopAll()
    }

    @Test
    fun processExitBecomesFailedWithReasonAndRetries() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher)
        pool.ensureCountry(cc("DE"))
        launcher.processes[0].crash(1, "[err] Failed to bind SocksPort: Address already in use")
        waitUntil("failed") { pool.status(cc("DE")).state is TorInstanceState.Failed }
        val reason = (pool.status(cc("DE")).state as TorInstanceState.Failed).reason
        assertTrue(reason.contains("code 1"))
        assertTrue(reason.contains("Address already in use"))
        assertNull(pool.endpoint(cc("DE")))

        // Next ensure retries with a fresh process.
        pool.ensureCountry(cc("DE"))
        assertEquals(2, launcher.processes.size)
        assertTrue(pool.status(cc("DE")).state is TorInstanceState.Bootstrapping)
        pool.stopAll()
    }

    @Test
    fun missingBinaryFailsHonestlyWithoutLaunching() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher, binary = null)
        val status = pool.ensureCountry(cc("DE"))
        assertTrue(status.state is TorInstanceState.Failed)
        assertTrue(
            (status.state as TorInstanceState.Failed).reason.contains("libtor.so")
        )
        assertEquals(0, launcher.processes.size)
    }

    @Test
    fun prewarmRespectsCapAndEvictsLru() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher, maxWarm = 2)
        val plan = pool.prewarm(listOf(cc("DE"), cc("NL"), cc("US")))
        assertEquals(listOf(cc("DE"), cc("NL")), plan.toStart)
        assertEquals(listOf(cc("US")), plan.skipped)
        assertEquals(2, launcher.processes.size)

        // Explicitly ensuring US evicts DE (LRU, not in use).
        pool.ensureCountry(cc("US"))
        assertEquals(TorInstanceState.NotRunning, pool.status(cc("DE")).state)
        assertTrue(launcher.processes[0].destroyed)
        assertTrue(pool.status(cc("NL")).state is TorInstanceState.Bootstrapping)
        assertTrue(pool.status(cc("US")).state is TorInstanceState.Bootstrapping)
        pool.stopAll()
    }

    @Test
    fun inUseCountrySurvivesEviction() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher, maxWarm = 2)
        pool.ensureCountry(cc("DE"))
        pool.markInUse(cc("DE"), true)
        pool.ensureCountry(cc("NL"))
        pool.ensureCountry(cc("US")) // evicts NL, not in-use DE
        assertTrue(pool.status(cc("DE")).state is TorInstanceState.Bootstrapping)
        assertEquals(TorInstanceState.NotRunning, pool.status(cc("NL")).state)
        pool.stopAll()
    }

    @Test
    fun geoIpWarningFailsAndStopsInstance() {
        val launcher = FakeLauncher()
        val pool = newPool(launcher)
        pool.ensureCountry(cc("DE"))
        launcher.processes[0].emit("[warn] Failed to open GEOIP file /x/geoip")
        waitUntil("geoip failed") { pool.status(cc("DE")).state is TorInstanceState.Failed }
        assertTrue(
            (pool.status(cc("DE")).state as TorInstanceState.Failed)
                .reason.contains("GeoIP")
        )
        waitUntil("process destroyed") { launcher.processes[0].destroyed }
        pool.stopAll()
    }
}
