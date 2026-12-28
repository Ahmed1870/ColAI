package me.gomaaintelligence.browser.core.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RejectEndpointTest {

    private lateinit var destination: EchoExit
    private lateinit var endpoint: RejectEndpoint
    private var endpointPort: Int = -1

    @Before
    fun setUp() {
        destination = EchoExit("EXIT-NEVER")
        endpoint = RejectEndpoint(requestedPort = 0)
        endpointPort = endpoint.start()
    }

    @After
    fun tearDown() {
        endpoint.close()
        destination.close()
    }

    @Test
    fun rejectsWithAnyPassword() {
        val result = SocksClient.request(
            endpointPort,
            "r:tor:de:1:id-a",
            password = "anything-at-all",
            destHost = "127.0.0.1",
            destPort = destination.port
        )
        assertEquals(2, result.rep)
        assertEquals(0, destination.count.get())
    }

    @Test
    fun rejectsUsernameWithoutPassword() {
        // The extension sometimes sends a username with an empty password.
        val result = SocksClient.request(
            endpointPort,
            "r:tor:de:1:id-a",
            password = "",
            destHost = "127.0.0.1",
            destPort = destination.port
        )
        assertEquals(2, result.rep)
        assertEquals(0, destination.count.get())
    }

    @Test
    fun rejectsNoAuthClient() {
        val socket = SocksClient.connectRaw(endpointPort)
        try {
            val output = socket.getOutputStream()
            val input = socket.getInputStream()
            output.write(byteArrayOf(5, 1, 0)) // no-auth only
            output.flush()
            assertTrue(readExactTest(input, 2).contentEquals(byteArrayOf(5, 0)))
            // CONNECT 127.0.0.1:<destination>
            output.write(
                byteArrayOf(
                    5, 1, 0, 1, 127, 0, 0, 1,
                    (destination.port ushr 8).toByte(),
                    (destination.port and 0xFF).toByte()
                )
            )
            output.flush()
            val head = readExactTest(input, 4)
            assertEquals(2, head[1].toInt() and 0xFF)
            readExactTest(input, 4)
            readExactTest(input, 2)
        } finally {
            socket.close()
        }
        assertEquals(0, destination.count.get())
    }

    @Test
    fun rejectsGarbageUsernameAndNonConnect() {
        assertEquals(2, SocksClient.request(endpointPort, "garbage").rep)
        assertEquals(
            2,
            SocksClient.request(endpointPort, "r:tor:de:1:id-a", cmd = 3).rep
        )
        assertEquals(0, destination.count.get())
        assertEquals(2L, endpoint.stats().rejected)
    }

    @Test
    fun unsupportedMethodOnlyGetsNoAcceptableMethod() {
        val socket = SocksClient.connectRaw(endpointPort)
        try {
            socket.getOutputStream().write(byteArrayOf(5, 1, 1)) // GSSAPI only
            socket.getOutputStream().flush()
            val reply = readExactTest(socket.getInputStream(), 2)
            assertTrue(reply.contentEquals(byteArrayOf(5, 0xFF.toByte())))
        } finally {
            socket.close()
        }
        assertEquals(0, destination.count.get())
    }

    @Test
    fun closeStopsListening() {
        val standalone = RejectEndpoint(requestedPort = 0)
        val port = standalone.start()
        assertTrue(port > 0)
        assertEquals(port, standalone.boundPort)
        standalone.close()
        assertFalse(standalone.isRunning)
        assertEquals(-1, standalone.boundPort)
    }
}
