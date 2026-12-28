package me.gomaaintelligence.browser.core.network

import me.gomaaintelligence.browser.core.model.RouteKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket

class SocksExitCheckerTest {

    private lateinit var router: Socks5Router
    private lateinit var reject: RejectEndpoint
    private var routerPort: Int = -1
    private var rejectPort: Int = -1

    @Before
    fun setUp() {
        router = Socks5Router(password = SocksClient.BOOT_PASSWORD, requestedPort = 0)
        routerPort = router.start()
        router.setRoute("id-a", RouteKind.TOR, "DE", 1, RouterUpstream.Dead)
        reject = RejectEndpoint(requestedPort = 0)
        rejectPort = reject.start()
    }

    @After
    fun tearDown() {
        router.close()
        reject.close()
    }

    @Test
    fun parsesIpInfoJson() {
        val parsed = SocksExitChecker.parseEchoJson(
            """{"ip":"203.0.113.7","city":"Berlin","country":"DE","org":"AS123"}"""
        )
        assertEquals("203.0.113.7", parsed.ip)
        assertEquals("DE", parsed.country)
    }

    @Test
    fun parsesCountryCodeFallbackAndIpv6() {
        val parsed = SocksExitChecker.parseEchoJson(
            """{ "ip" : "2001:db8::1" , "country_code" : "nl" }"""
        )
        assertEquals("2001:db8::1", parsed.ip)
        assertEquals("NL", parsed.country)
    }

    @Test
    fun missingCountryIsNullNotGuessed() {
        val parsed = SocksExitChecker.parseEchoJson("""{"ip":"198.51.100.3"}""")
        assertEquals("198.51.100.3", parsed.ip)
        assertNull(parsed.country)
        val malformed = SocksExitChecker.parseEchoJson(
            """{"ip":"198.51.100.3","country":"Germany"}"""
        )
        assertNull(malformed.country)
    }

    @Test
    fun missingOrInvalidIpThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            SocksExitChecker.parseEchoJson("""{"country":"DE"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SocksExitChecker.parseEchoJson("""{"ip":"not-an-ip","country":"DE"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            SocksExitChecker.parseEchoJson("not json at all")
        }
    }

    @Test
    fun decodesChunkedBody() {
        val raw = "4\r\nWiki\r\n5\r\npedia\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        assertEquals(
            "Wikipedia",
            String(SocksExitChecker.decodeChunkedBody(raw), Charsets.US_ASCII)
        )
        assertThrows(IOException::class.java) {
            SocksExitChecker.decodeChunkedBody("zz\r\nnope".toByteArray(Charsets.US_ASCII))
        }
    }

    @Test
    fun checkThroughRejectEndpointFailsExplicitlyRep2() {
        val checker = SocksExitChecker(routerPort = rejectPort)
        val error = assertThrows(ExitCheckException::class.java) {
            checker.check("r:tor:de:1:id-a", SocksClient.BOOT_PASSWORD)
        }
        assertTrue(error.message!!.contains("rep=2"))
    }

    @Test
    fun checkUnknownRouteFailsExplicitlyRep2() {
        val checker = SocksExitChecker(routerPort = routerPort)
        val error = assertThrows(ExitCheckException::class.java) {
            checker.check("r:tor:de:1:ghost", SocksClient.BOOT_PASSWORD)
        }
        assertTrue(error.message!!.contains("rep=2"))
    }

    @Test
    fun checkDeadRouteFailsExplicitlyRep4() {
        val checker = SocksExitChecker(routerPort = routerPort)
        val error = assertThrows(ExitCheckException::class.java) {
            checker.check("r:tor:de:1:id-a", SocksClient.BOOT_PASSWORD)
        }
        assertTrue(error.message!!.contains("rep=4"))
    }

    @Test
    fun checkWrongPasswordFailsExplicitly() {
        val checker = SocksExitChecker(routerPort = routerPort)
        val error = assertThrows(ExitCheckException::class.java) {
            checker.check("r:tor:de:1:id-a", "wrong")
        }
        assertTrue(error.message!!.contains("auth"))
    }

    @Test
    fun checkRouterDownFailsExplicitly() {
        val closedPort = ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            server.localPort
        }
        val checker = SocksExitChecker(
            routerPort = closedPort,
            connectTimeoutMs = 2_000,
            readTimeoutMs = 2_000
        )
        assertThrows(ExitCheckException::class.java) {
            checker.check("r:tor:de:1:id-a", SocksClient.BOOT_PASSWORD)
        }
    }
}
