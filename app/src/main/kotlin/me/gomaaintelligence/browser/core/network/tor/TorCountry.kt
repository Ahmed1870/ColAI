package me.gomaaintelligence.browser.core.network.tor

import java.util.Locale

/**
 * ISO 3166-1 alpha-2 country code for a Tor exit country.
 *
 * Tor's `ExitNodes {cc}` and its GeoIP database speak these codes. Only real
 * ISO codes are accepted: a made-up code would silently produce an instance
 * that can never build a circuit, and the UI must never promise it. Note
 * that "UK" is not an ISO alpha-2 code (the code is "GB") and is rejected.
 */
@JvmInline
value class CountryCode private constructor(val iso: String) {

    /** Lowercase form Tor expects inside `ExitNodes {de}`. */
    val torCode: String get() = iso.lowercase(Locale.ROOT)

    override fun toString(): String = iso

    companion object {
        private val ISO_COUNTRIES: Set<String> = Locale.getISOCountries().toSet()

        /** Parses [raw] (any case, surrounding whitespace tolerated) or throws. */
        fun parse(raw: String): CountryCode =
            parseOrNull(raw)
                ?: throw IllegalArgumentException("not an ISO 3166-1 alpha-2 country code: '$raw'")

        fun parseOrNull(raw: String?): CountryCode? {
            val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
            if (normalized.length != 2 || !normalized.all { it in 'A'..'Z' }) return null
            if (normalized !in ISO_COUNTRIES) return null
            return CountryCode(normalized)
        }

        fun isValid(raw: String?): Boolean = parseOrNull(raw) != null
    }
}

/** Local SOCKS5 endpoint of one country's Tor instance. Loopback only. */
data class TorEndpoint(
    val country: CountryCode,
    val socksHost: String = LOOPBACK,
    val socksPort: Int
) {
    init {
        require(socksHost == LOOPBACK) { "Tor SOCKS must stay on loopback, was $socksHost" }
        require(socksPort in 1..65535) { "invalid SOCKS port $socksPort" }
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}

/**
 * Honest per-country state. [Ready] means the instance reported bootstrap
 * 100% and its process is alive; it does NOT mean the exit country was
 * verified. Exit verification is the coordinator's job, through the same
 * SOCKS endpoint (see [TorPool.endpoint]), so a bootstrapped instance whose
 * country has no usable exits still shows up as a failed exit check instead
 * of a false green badge.
 */
sealed interface TorInstanceState {
    /** No process for this country (never started, stopped, or evicted). */
    data object NotRunning : TorInstanceState

    /** Process alive, Tor bootstrap at [percent] (0..99). */
    data class Bootstrapping(val percent: Int, val phase: String? = null) : TorInstanceState {
        init {
            require(percent in 0..99) { "bootstrap percent must be 0..99, was $percent" }
        }
    }

    /** Bootstrap 100%; [endpoint] accepts SOCKS5 on loopback. */
    data class Ready(val endpoint: TorEndpoint) : TorInstanceState

    /** Start or runtime failure, with the concrete reason (never silent). */
    data class Failed(val reason: String) : TorInstanceState
}

/** Snapshot of one country: its state plus endpoint when [TorInstanceState.Ready]. */
data class TorCountryStatus(
    val country: CountryCode,
    val state: TorInstanceState
) {
    val endpoint: TorEndpoint? get() = (state as? TorInstanceState.Ready)?.endpoint
    val isReady: Boolean get() = state is TorInstanceState.Ready
}
