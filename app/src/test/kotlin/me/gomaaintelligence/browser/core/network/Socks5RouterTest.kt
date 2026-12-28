package me.gomaaintelligence.browser.core.network

import me.gomaaintelligence.browser.core.model.IdentityRoute
import me.gomaaintelligence.browser.core.model.RouteKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * JVM counterparts of the 15 proven checks in
 * spikes/network/router/test_router.py, adapted to the app username format
 * r:<kind>:<country|direct>:<epoch>:<identityId>.
 */
class Socks5RouterTest {

    private lateinit var deExit: EchoExit
    private lateinit var nlExit: EchoExit
    private lateinit var directExit: EchoExit
    private lateinit var deUpstream: FakeUpstreamSocks
    private lateinit var nlUpstream: FakeUpstreamSocks
    private lateinit var router: Socks5Router
    private var routerPort: Int = -1

    private fun username(kind: RouteKind, country: String?, epoch: Long, id: String): String =
        IdentityRoute(kind, country, epoch).socksUsername(id)

    private val userA get() = username(RouteKind.TOR, "DE", 1, "id-a")
    private val userB get() = username(RouteKind.TOR, "NL", 1, "id-b")
    private val userC get() = username(RouteKind.DIRECT, null, 1, "id-c")

    @Before
    fun setUp() {
        deExit = EchoExit("EXIT-DE")
        nlExit = EchoExit("EXIT-NL")
        directExit = EchoExit("EXIT-DIRECT")
        deUpstream = FakeUpstreamSocks(deExit)
        nlUpstream = FakeUpstreamSocks(nlExit)
        router = Socks5Router(password = SocksClient.BOOT_PASSWORD, requestedPort = 0)
        routerPort = router.start()
        router.setRoute(
            "id-a", RouteKind.TOR, "DE", 1,
            RouterUpstream.Socks5("127.0.0.1", deUpstream.port, "id-a-de-1", "x")
        )
        router.setRoute(
            "id-b", RouteKind.TOR, "NL", 1,
            RouterUpstream.Socks5("127.0.0.1", nlUpstream.port, "id-b-nl-1", "x")
        )
        router.setRoute("id-c", RouteKind.DIRECT, null, 1, RouterUpstream.Direct)
    }

    @After
    fun tearDown() {
        router.close()
        deUpstream.close()
        nlUpstream.close()
        deExit.close()
        nlExit.close()
        directExit.close()
    }

    @Test
    fun defaultPortsAreRouter18080Reject18081() {
        assertEquals(18080, Socks5Router.DEFAULT_PORT)
        assertEquals(18081, RejectEndpoint.DEFAULT_PORT)
        assertTrue(routerPort > 0)
        assertEquals(routerPort, router.boundPort)
    }

    @Test
    fun concurrentTabsTwoCountriesDistinctExits() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futureA = pool.submit(Callable { SocksClient.request(routerPort, userA) })
            val futureB = pool.submit(Callable { SocksClient.request(routerPort, userB) })
            val a = futureA.get()
            val b = futureB.get()
            assertEquals(0, a.rep)
            assertEquals("EXIT-DE", a.banner)
            assertEquals(0, b.rep)
            assertEquals("EXIT-NL", b.banner)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun destinationSentAsDomainDnsAtExit() {
        val result = SocksClient.request(routerPort, userA)
        assertEquals(0, result.rep)
        assertEquals(1, deUpstream.dests.size)
        val dest = deUpstream.dests[0]
        assertEquals(3, dest.atyp) // domain form: resolved at the exit
        assertEquals("example.com", dest.host)
        assertEquals(443, dest.port)
        assertEquals(listOf("id-a-de-1"), deUpstream.users.toList())
    }

    @Test
    fun unknownIdentityRejectedRep2() {
        val result = SocksClient.request(
            routerPort, username(RouteKind.TOR, "DE", 1, "ghost")
        )
        assertEquals(2, result.rep)
    }

    @Test
    fun countryMismatchRejectedRep2() {
        val result = SocksClient.request(
            routerPort, username(RouteKind.TOR, "NL", 1, "id-a")
        )
        assertEquals(2, result.rep)
    }

    @Test
    fun kindMismatchRejectedRep2() {
        val result = SocksClient.request(
            routerPort, username(RouteKind.IMPORTED, "DE", 1, "id-a")
        )
        assertEquals(2, result.rep)
    }

    @Test
    fun malformedUsernamesRejectedRep2() {
        val malformed = listOf(
            "garbage",
            "",
            "r:tor:de:1",
            "r:tor:de:x:id-a",
            "r:tor:de:-1:id-a",
            "r:unknown:de:1:id-a",
            "r:direct:de:1:id-c",
            "r:tor:direct:1:id-a",
            "r:tor:deu:1:id-a",
            "x:tor:de:1:id-a",
            "r:tor:de:1:"
        )
        for (name in malformed) {
            val result = SocksClient.request(routerPort, name)
            assertEquals("username '$name'", 2, result.rep)
        }
    }

    @Test
    fun noExitContactedOnRejects() {
        val before = Triple(deExit.count.get(), nlExit.count.get(), directExit.count.get())
        val destsBefore = deUpstream.dests.size + nlUpstream.dests.size
        SocksClient.request(routerPort, username(RouteKind.TOR, "DE", 1, "ghost"))
        SocksClient.request(routerPort, username(RouteKind.TOR, "NL", 1, "id-a"))
        SocksClient.request(routerPort, username(RouteKind.IMPORTED, "DE", 1, "id-a"))
        SocksClient.request(routerPort, "garbage")
        SocksClient.request(routerPort, username(RouteKind.TOR, "DE", 99, "id-a"))
        assertEquals(
            before,
            Triple(deExit.count.get(), nlExit.count.get(), directExit.count.get())
        )
        assertEquals(destsBefore, deUpstream.dests.size + nlUpstream.dests.size)
    }

    @Test
    fun switchEpochOldRejectedNewWorksSiblingUntouched() {
        router.setRoute(
            "id-a", RouteKind.TOR, "NL", 2,
            RouterUpstream.Socks5("127.0.0.1", nlUpstream.port, "id-a-nl-2", "x")
        )
        // Old epoch, both with the old and the new country, is dead.
        assertEquals(2, SocksClient.request(routerPort, userA).rep)
        assertEquals(
            2,
            SocksClient.request(routerPort, username(RouteKind.TOR, "NL", 1, "id-a")).rep
        )
        val switched = SocksClient.request(
            routerPort, username(RouteKind.TOR, "NL", 2, "id-a")
        )
        assertEquals(0, switched.rep)
        assertEquals("EXIT-NL", switched.banner)
        val sibling = SocksClient.request(routerPort, userB)
        assertEquals(0, sibling.rep)
        assertEquals("EXIT-NL", sibling.banner)
    }

    @Test
    fun killRouteStopsOnlyThatIdentityRep4() {
        assertTrue(router.killRoute("id-a"))
        assertEquals(4, SocksClient.request(routerPort, userA).rep)
        val sibling = SocksClient.request(routerPort, userB)
        assertEquals(0, sibling.rep)
        assertEquals("EXIT-NL", sibling.banner)
        assertFalse(router.killRoute("ghost"))
    }

    @Test
    fun killRouteClosesLiveConnection() {
        val (socket, banner) = SocksClient.openConnection(routerPort, userA)
        assertEquals("EXIT-DE", banner)
        try {
            assertTrue(router.killRoute("id-a"))
            socket.soTimeout = 3_000
            val read = try {
                socket.getInputStream().read()
            } catch (e: Exception) {
                -1 // reset is also a closed connection
            }
            assertEquals(-1, read)
        } finally {
            socket.close()
        }
    }

    @Test
    fun removeRouteRejectsRep2() {
        assertTrue(router.removeRoute("id-a"))
        assertEquals(2, SocksClient.request(routerPort, userA).rep)
        assertFalse(router.removeRoute("id-a"))
        assertEquals(0, SocksClient.request(routerPort, userB).rep)
    }

    @Test
    fun deadUpstreamRep4NoDirectFallback() {
        val closedPort = ServerSocket().use { server ->
            server.bind(InetSocketAddress("127.0.0.1", 0))
            server.localPort
        }
        router.setRoute(
            "id-d", RouteKind.TOR, "DE", 1,
            RouterUpstream.Socks5("127.0.0.1", closedPort, "id-d-de-1", "x")
        )
        val directBefore = directExit.count.get()
        val result = SocksClient.request(
            routerPort,
            username(RouteKind.TOR, "DE", 1, "id-d"),
            destHost = "127.0.0.1",
            destPort = directExit.port
        )
        assertEquals(4, result.rep)
        assertEquals(directBefore, directExit.count.get())
    }

    @Test
    fun deadUpstreamTypeRep4() {
        router.setRoute("id-e", RouteKind.TOR, "DE", 1, RouterUpstream.Dead)
        val result = SocksClient.request(
            routerPort, username(RouteKind.TOR, "DE", 1, "id-e")
        )
        assertEquals(4, result.rep)
        assertEquals(0, deExit.count.get())
    }

    @Test
    fun explicitDirectRouteWorks() {
        val result = SocksClient.request(
            routerPort, userC, destHost = "127.0.0.1", destPort = directExit.port
        )
        assertEquals(0, result.rep)
        assertEquals("EXIT-DIRECT", result.banner)
    }

    @Test
    fun wrongPasswordRejected() {
        val result = SocksClient.request(routerPort, userB, password = "wrong")
        assertEquals(-1, result.rep)
        assertEquals(0, nlExit.count.get())
    }

    @Test
    fun noAuthMethodRefused() {
        val socket = SocksClient.connectRaw(routerPort)
        try {
            socket.getOutputStream().write(byteArrayOf(5, 1, 0))
            socket.getOutputStream().flush()
            val reply = readExactTest(socket.getInputStream(), 2)
            assertTrue(reply.contentEquals(byteArrayOf(5, 0xFF.toByte())))
        } finally {
            socket.close()
        }
    }

    @Test
    fun nonConnectCommandRejectedRep2NoExitTouched() {
        val result = SocksClient.request(routerPort, userA, cmd = 2) // BIND
        assertEquals(2, result.rep)
        assertEquals(0, deExit.count.get())
        assertTrue(deUpstream.dests.isEmpty())
    }

    @Test
    fun statsCountAcceptsAndRejectsByReason() {
        assertEquals(0, SocksClient.request(routerPort, userA).rep)
        assertEquals(
            2,
            SocksClient.request(routerPort, username(RouteKind.TOR, "DE", 1, "ghost")).rep
        )
        assertEquals(-1, SocksClient.request(routerPort, userB, password = "wrong").rep)
        val stats = router.stats()
        assertEquals(1L, stats.accepted)
        assertEquals(1L, stats.rejectedUnknown)
        assertEquals(1L, stats.rejectedAuth)
        assertEquals(2L, stats.rejectedTotal)
    }

    @Test
    fun closeStopsListening() {
        val standalone = Socks5Router(password = "boot-secret", requestedPort = 0)
        val port = standalone.start()
        standalone.close()
        assertFalse(standalone.isRunning)
        assertEquals(-1, standalone.boundPort)
        try {
            SocksClient.connectRaw(port).close()
            fail("connect to closed router must fail")
        } catch (e: Exception) {
            // Expected: connection refused.
        }
    }
}
