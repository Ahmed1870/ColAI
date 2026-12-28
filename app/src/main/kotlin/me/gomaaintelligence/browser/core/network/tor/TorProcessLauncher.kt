package me.gomaaintelligence.browser.core.network.tor

import android.content.Context
import org.torproject.jni.GeoipUtils
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Process plumbing for the pool, isolated behind small interfaces so the pool
 * logic is unit-testable and the one unverifiable-on-this-machine part (real
 * process execution on a device) stays replaceable.
 *
 * Why direct process execution instead of tor-android's `TorService`:
 * `TorService` runs Tor in-process through JNI and its own source states
 * "tor keeps its state in process-wide globals, so only one tor_run_main()
 * may be active per process" (guardianproject/tor-android, TorService.java,
 * runLock comment) with one fixed data directory and torrc. That cannot give
 * one instance per country. The same AAR ships `libtor.so`, which is the tor
 * executable itself renamed (external/Makefile copies tor/src/app/tor to
 * libtor.so), and the README documents using it directly. Executing it from
 * `nativeLibraryDir` is the standard multi-instance route; it requires the
 * native libs to be extracted (packaging.jniLibs.useLegacyPackaging = true,
 * already set in app/build.gradle.kts) because Android will not exec from
 * inside the APK or from app-writable storage (W^X).
 */

/** Locates the executable tor binary, or null when it cannot be executed. */
fun interface TorBinaryLocator {
    fun locate(): File?
}

/** Android locator: `libtor.so` inside the extracted native library dir. */
class AndroidTorBinaryLocator(private val context: Context) : TorBinaryLocator {
    override fun locate(): File? {
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: return null
        val binary = File(nativeDir, "libtor.so")
        return if (binary.isFile && binary.canExecute()) binary else null
    }
}

/** Handle to one running tor child process. */
interface TorProcessHandle {
    val isAlive: Boolean

    /** Merged stdout+stderr (tor logs bootstrap progress there). */
    val output: InputStream

    /** Exit code when the process has finished, null while running. */
    fun exitCodeOrNull(): Int?

    /** SIGTERM: tor shuts down cleanly. */
    fun destroy()

    /** SIGKILL, for a process that ignored SIGTERM. */
    fun destroyForcibly()

    /** Waits up to [timeoutMs]; true when the process has exited. */
    fun waitFor(timeoutMs: Long): Boolean
}

fun interface TorProcessLauncher {
    @Throws(IOException::class)
    fun launch(command: List<String>, workingDirectory: File, environment: Map<String, String>): TorProcessHandle
}

/** Conservative [ProcessBuilder] launcher; no shell, no string splitting. */
class ProcessBuilderTorLauncher : TorProcessLauncher {
    override fun launch(
        command: List<String>,
        workingDirectory: File,
        environment: Map<String, String>
    ): TorProcessHandle {
        val builder = ProcessBuilder(command)
            .directory(workingDirectory)
            .redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        return ProcessHandle(process)
    }

    private class ProcessHandle(private val process: Process) : TorProcessHandle {
        override val isAlive: Boolean get() = process.isAlive
        override val output: InputStream get() = process.inputStream
        override fun exitCodeOrNull(): Int? =
            try {
                process.exitValue()
            } catch (e: IllegalThreadStateException) {
                null
            }

        override fun destroy() = process.destroy()
        override fun destroyForcibly() {
            process.destroyForcibly()
        }

        override fun waitFor(timeoutMs: Long): Boolean =
            process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
}

/** Pure tor command line: binary + our torrc + die with the app process. */
object TorCommandBuilder {
    fun build(binary: File, torrcFile: File, owningControllerPid: Int): List<String> {
        val command = mutableListOf(binary.absolutePath, "-f", torrcFile.absolutePath)
        // If the app process dies uncleanly, tor exits itself instead of
        // orphaning a SOCKS listener on a country port.
        if (owningControllerPid > 0) {
            command.add("--__OwningControllerProcess")
            command.add(owningControllerPid.toString())
        }
        return command
    }
}

/** Allocates a currently-free loopback TCP port. */
fun interface PortAllocator {
    fun allocate(): Int
}

/**
 * Probes an ephemeral port and releases it for tor to bind. The probe/bind
 * race is tiny on loopback; if tor loses it, the process exits at startup
 * and the pool reports Failed with tor's own log line, and the next
 * ensureCountry retries with a fresh port. Never a silent wrong endpoint.
 */
class FreePortAllocator : PortAllocator {
    override fun allocate(): Int =
        ServerSocket(0, 1, InetAddress.getByName(TorEndpoint.LOOPBACK)).use { it.localPort }
}

/** GeoIP files Tor needs to honour `ExitNodes {cc}`. Shared read-only. */
data class GeoIpFiles(val geoIpFile: File, val geoIp6File: File) {
    val isUsable: Boolean
        get() = geoIpFile.isFile && geoIpFile.length() > 0 &&
            geoIp6File.isFile && geoIp6File.length() > 0
}

fun interface GeoIpProvider {
    /** Ensures the files exist on disk; returns them (usable or not). */
    @Throws(IOException::class)
    fun ensureGeoIpFiles(): GeoIpFiles
}

/**
 * GeoIP via tor-android's verified API (source at tag 0.4.9.18.1,
 * org.torproject.jni.GeoipUtils): `overwriteGeoIPFiles(Context)`,
 * `getGeoIPFile(Context)`, `getGeoIP6File(Context)`. Files land in
 * filesDir/geoip{,6} and are shared read-only by every country instance.
 * Installed only when missing/empty; after an app upgrade that ships newer
 * GeoIP data the coordinator should delete the files once so they refresh.
 */
class AndroidGeoIpProvider(private val context: Context) : GeoIpProvider {
    override fun ensureGeoIpFiles(): GeoIpFiles {
        val files = GeoIpFiles(GeoipUtils.getGeoIPFile(context), GeoipUtils.getGeoIP6File(context))
        if (!files.isUsable) {
            GeoipUtils.overwriteGeoIPFiles(context)
        }
        return GeoIpFiles(GeoipUtils.getGeoIPFile(context), GeoipUtils.getGeoIP6File(context))
    }
}
