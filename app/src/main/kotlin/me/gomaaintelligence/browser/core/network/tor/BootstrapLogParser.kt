package me.gomaaintelligence.browser.core.network.tor

/** Events the pool extracts from one Tor instance's stdout log. Pure parsing. */
sealed interface TorLogEvent {
    /** `Bootstrapped 85% (ap_conn): Connecting to a relay...` */
    data class Bootstrap(val percent: Int, val phase: String?, val summary: String) : TorLogEvent

    /** `Opened Socks listener connection (ready) on 127.0.0.1:9050` */
    data class SocksListening(val host: String, val port: Int) : TorLogEvent

    data class Warning(val message: String) : TorLogEvent
    data class Error(val message: String) : TorLogEvent
}

object BootstrapLogParser {

    // Tor notice lines look like:
    //   Jan 01 00:00:00.000 [notice] Bootstrapped 85% (ap_conn): Connecting...
    //   Jan 01 00:00:00.000 [notice] Bootstrapped 100% (done): Done
    private val BOOTSTRAP = Regex("""Bootstrapped (\d{1,3})%(?: \(([^)]+)\))?: (.*)""")
    private val SOCKS_LISTENER =
        Regex("""Opened Socks listener connection \(ready\) on ([0-9.]+):(\d{1,5})""")
    private val WARN = Regex("""\[warn\] (.*)""")
    private val ERR = Regex("""\[err\] (.*)""")

    /** Returns the event on [line], or null for lines the pool does not track. */
    fun parse(line: String): TorLogEvent? {
        BOOTSTRAP.find(line)?.let { match ->
            val percent = match.groupValues[1].toIntOrNull() ?: return null
            if (percent !in 0..100) return null
            val phase = match.groupValues[2].ifBlank { null }
            return TorLogEvent.Bootstrap(percent, phase, match.groupValues[3].trim())
        }
        SOCKS_LISTENER.find(line)?.let { match ->
            val port = match.groupValues[2].toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            return TorLogEvent.SocksListening(match.groupValues[1], port)
        }
        ERR.find(line)?.let { return TorLogEvent.Error(it.groupValues[1].trim()) }
        WARN.find(line)?.let { return TorLogEvent.Warning(it.groupValues[1].trim()) }
        return null
    }

    /**
     * A GeoIP failure is fatal for a country instance: without GeoIP, Tor
     * cannot honour `ExitNodes {cc}`, so continuing would risk a wrong-country
     * exit behind a green badge. The pool stops the instance on this.
     */
    fun isGeoIpFailure(event: TorLogEvent): Boolean {
        val message = when (event) {
            is TorLogEvent.Warning -> event.message
            is TorLogEvent.Error -> event.message
            else -> return false
        }
        return message.contains("geoip", ignoreCase = true)
    }
}
