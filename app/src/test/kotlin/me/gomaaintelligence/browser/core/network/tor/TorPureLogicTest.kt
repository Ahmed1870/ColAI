package me.gomaaintelligence.browser.core.network.tor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CountryCodeTest {

    @Test
    fun parsesAndNormalizes() {
        assertEquals("DE", CountryCode.parse("de").iso)
        assertEquals("de", CountryCode.parse(" DE ").torCode)
        assertEquals("NL", CountryCode.parse("Nl").iso)
        assertEquals("EG", CountryCode.parse("eg").iso)
        assertEquals("US", CountryCode.parse("us").iso)
    }

    @Test
    fun rejectsNonIsoAndMalformed() {
        assertNull(CountryCode.parseOrNull(null))
        assertNull(CountryCode.parseOrNull(""))
        assertNull(CountryCode.parseOrNull("D"))
        assertNull(CountryCode.parseOrNull("DEU"))
        assertNull(CountryCode.parseOrNull("D1"))
        assertNull(CountryCode.parseOrNull("XX")) // not an ISO country
        assertNull(CountryCode.parseOrNull("UK")) // ISO code is GB, not UK
        assertNull(CountryCode.parseOrNull("{de}")) // torrc syntax is not a code
        assertThrows(IllegalArgumentException::class.java) { CountryCode.parse("XX") }
        assertFalse(CountryCode.isValid("de1"))
        assertTrue(CountryCode.isValid("gb"))
    }
}

class TorrcBuilderTest {

    private fun config(country: String = "DE", port: Int = 19101) = TorrcConfig(
        country = CountryCode.parse(country),
        socksPort = port,
        dataDirectory = "/data/user/0/app/files/tor-pool/de/data",
        cacheDirectory = "/data/user/0/app/files/tor-pool/de/cache",
        geoIpFile = "/data/user/0/app/files/geoip",
        geoIp6File = "/data/user/0/app/files/geoip6"
    )

    @Test
    fun torrcPinsCountryLoopbackAndIsolation() {
        val torrc = TorrcBuilder.build(config())
        assertTrue(torrc.contains("ExitNodes {de}"))
        assertTrue(torrc.contains("StrictNodes 1"))
        assertTrue(torrc.contains("SocksPort 127.0.0.1:19101 IsolateSOCKSAuth"))
        assertTrue(torrc.contains("SocksPolicy accept 127.0.0.1"))
        assertTrue(torrc.contains("SocksPolicy reject *"))
        assertTrue(torrc.contains("ClientOnly 1"))
        assertTrue(torrc.contains("SafeLogging 1"))
        assertTrue(torrc.contains("DataDirectory /data/user/0/app/files/tor-pool/de/data"))
        assertTrue(torrc.contains("GeoIPFile /data/user/0/app/files/geoip"))
        assertTrue(torrc.contains("GeoIPv6File /data/user/0/app/files/geoip6"))
        assertFalse(torrc.contains("0.0.0.0"))
    }

    @Test
    fun differentCountriesGetDifferentTorrc() {
        val de = TorrcBuilder.build(config("DE", 19101))
        val nl = TorrcBuilder.build(config("NL", 19102))
        assertTrue(nl.contains("ExitNodes {nl}"))
        assertFalse(nl.contains("ExitNodes {de}"))
        assertFalse(de == nl)
    }

    @Test
    fun rejectsUnsafeConfig() {
        assertThrows(IllegalArgumentException::class.java) { config(port = 0) }
        assertThrows(IllegalArgumentException::class.java) { config(port = 65536) }
        assertThrows(IllegalArgumentException::class.java) {
            config().copy(dataDirectory = "/tmp/x\nExitNodes {us}")
        }
        assertThrows(IllegalArgumentException::class.java) {
            config().copy(geoIpFile = "/tmp/geo ip")
        }
        assertThrows(IllegalArgumentException::class.java) {
            config().copy(dataDirectory = "  ")
        }
    }
}

class BootstrapLogParserTest {

    @Test
    fun parsesBootstrapProgress() {
        val line = "Dec 28 01:00:00.000 [notice] Bootstrapped 85% (ap_conn): " +
            "Connecting to a relay to build circuits"
        val event = BootstrapLogParser.parse(line) as TorLogEvent.Bootstrap
        assertEquals(85, event.percent)
        assertEquals("ap_conn", event.phase)

        val done = BootstrapLogParser.parse(
            "Dec 28 01:00:04.000 [notice] Bootstrapped 100% (done): Done"
        ) as TorLogEvent.Bootstrap
        assertEquals(100, done.percent)
        assertEquals("done", done.phase)

        val start = BootstrapLogParser.parse(
            "[notice] Bootstrapped 0% (starting): Starting"
        ) as TorLogEvent.Bootstrap
        assertEquals(0, start.percent)
    }

    @Test
    fun parsesListenerWarnErrAndIgnoresNoise() {
        val listener = BootstrapLogParser.parse(
            "[notice] Opened Socks listener connection (ready) on 127.0.0.1:19101"
        ) as TorLogEvent.SocksListening
        assertEquals("127.0.0.1", listener.host)
        assertEquals(19101, listener.port)

        assertTrue(
            BootstrapLogParser.parse("[warn] something odd") is TorLogEvent.Warning
        )
        assertTrue(
            BootstrapLogParser.parse("[err] something bad") is TorLogEvent.Error
        )
        assertNull(BootstrapLogParser.parse("[notice] Tor 0.4.9.18 running on Android"))
        assertNull(BootstrapLogParser.parse("Bootstrapped 140% (done): Done"))
        assertNull(BootstrapLogParser.parse(""))
    }

    @Test
    fun geoIpFailureDetection() {
        val warn = BootstrapLogParser.parse(
            "[warn] Failed to open GEOIP file /data/geoip"
        )!!
        assertTrue(BootstrapLogParser.isGeoIpFailure(warn))
        val other = BootstrapLogParser.parse("[warn] Couldn't open PT state file")!!
        assertFalse(BootstrapLogParser.isGeoIpFailure(other))
        val bootstrap = BootstrapLogParser.parse("Bootstrapped 10% (conn): x")!!
        assertFalse(BootstrapLogParser.isGeoIpFailure(bootstrap))
    }
}

class WarmPoolPolicyTest {

    private fun cc(code: String) = CountryCode.parse(code)

    @Test
    fun capEvictsLeastRecentlyUsed() {
        val policy = WarmPoolPolicy(maxWarm = 4)
        listOf("DE", "NL", "US", "AT").forEach {
            assertEquals(emptyList<CountryCode>(), policy.admit(cc(it)))
        }
        // Fifth country evicts DE, the least recently used.
        assertEquals(listOf(cc("DE")), policy.admit(cc("CH")))
        assertEquals(listOf(cc("NL"), cc("US"), cc("AT"), cc("CH")), policy.warmCountries())
        assertFalse(policy.isOverCapacity())
    }

    @Test
    fun touchRefreshesRecency() {
        val policy = WarmPoolPolicy(maxWarm = 2)
        policy.admit(cc("DE"))
        policy.admit(cc("NL"))
        policy.touch(cc("DE")) // DE now most recent
        assertEquals(listOf(cc("NL")), policy.admit(cc("US")))
    }

    @Test
    fun inUseCountriesAreNeverEvicted() {
        val policy = WarmPoolPolicy(maxWarm = 2)
        policy.admit(cc("DE"))
        policy.admit(cc("NL"))
        policy.setInUse(cc("DE"), true)
        policy.setInUse(cc("NL"), true)
        // Both warm countries in use: cap exceeded honestly, nothing killed.
        assertEquals(emptyList<CountryCode>(), policy.admit(cc("US")))
        assertTrue(policy.isOverCapacity())
        assertEquals(3, policy.warmCount())
        // Releasing DE makes it evictable; releasing NL too returns under cap.
        assertEquals(listOf(cc("DE")), policy.setInUse(cc("DE"), false))
        assertEquals(emptyList<CountryCode>(), policy.setInUse(cc("NL"), false))
        assertFalse(policy.isOverCapacity())
    }

    @Test
    fun prewarmPlanRespectsCapAndOrder() {
        val policy = WarmPoolPolicy(maxWarm = 3)
        policy.admit(cc("DE"))
        val plan = policy.planPrewarm(
            listOf(cc("NL"), cc("DE"), cc("US"), cc("AT"), cc("CH"), cc("NL"))
        )
        assertEquals(listOf(cc("DE")), plan.alreadyWarm)
        assertEquals(listOf(cc("NL"), cc("US")), plan.toStart)
        assertEquals(listOf(cc("AT"), cc("CH")), plan.skipped)
    }

    @Test
    fun defaultCapIsFour() {
        assertEquals(4, WarmPoolPolicy().maxWarm)
        assertThrows(IllegalArgumentException::class.java) { WarmPoolPolicy(0) }
    }
}
