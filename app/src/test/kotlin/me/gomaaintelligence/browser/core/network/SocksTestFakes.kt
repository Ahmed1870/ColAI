package me.gomaaintelligence.browser.core.network

import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** Loopback-only fakes mirroring spikes/network/router/test_router.py. */

internal fun readExactTest(input: InputStream, count: Int): ByteArray {
    val buffer = ByteArray(count)
    var offset = 0
    while (offset < count) {
        val read = input.read(buffer, offset, count - offset)
        if (read < 0) throw EOFException("eof")
        offset += read
    }
    return buffer
}

/** Fake country exit: banner identifies it; counts connections. */
internal class EchoExit(private val banner: String) : Closeable {
    val count = AtomicInteger(0)
    private val server = ServerSocket()

    val port: Int get() = server.localPort

    init {
        server.reuseAddress = true
        server.bind(InetSocketAddress("127.0.0.1", 0), 64)
        Thread({ loop() }, "echo-exit-$banner").apply { isDaemon = true; start() }
    }

    private fun loop() {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: Exception) {
                return
            }
            client.tcpNoDelay = true
            count.incrementAndGet()
            Thread({ handle(client) }, "echo-exit-conn").apply { isDaemon = true; start() }
        }
    }

    private fun handle(client: Socket) {
        try {
            val output = client.getOutputStream()
            output.write((banner + "\n").toByteArray(Charsets.US_ASCII))
            output.flush()
            val input = client.getInputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (e: Exception) {
            // Peer went away.
        } finally {
            try {
                client.close()
            } catch (e: Exception) {
                // Already closed.
            }
        }
    }

    override fun close() {
        try {
            server.close()
        } catch (e: Exception) {
            // Already closed.
        }
    }
}

/** Upstream SOCKS5 that always exits via its EchoExit and records requests. */
internal class FakeUpstreamSocks(private val exit: EchoExit) : Closeable {
    data class Dest(val host: String, val port: Int, val atyp: Int)

    val dests: MutableList<Dest> = Collections.synchronizedList(mutableListOf())
    val users: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val server = ServerSocket()

    val port: Int get() = server.localPort

    init {
        server.reuseAddress = true
        server.bind(InetSocketAddress("127.0.0.1", 0), 64)
        Thread({ loop() }, "fake-upstream").apply { isDaemon = true; start() }
    }

    private fun loop() {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: Exception) {
                return
            }
            client.tcpNoDelay = true
            Thread({ handle(client) }, "fake-upstream-conn").apply { isDaemon = true; start() }
        }
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val greeting = readExactTest(input, 2)
            readExactTest(input, greeting[1].toInt() and 0xFF)
            output.write(byteArrayOf(5, 2))
            output.flush()
            val authHead = readExactTest(input, 2)
            val user = readExactTest(input, authHead[1].toInt() and 0xFF)
            val passwordLength = readExactTest(input, 1)[0].toInt() and 0xFF
            readExactTest(input, passwordLength)
            users.add(String(user, Charsets.UTF_8))
            output.write(byteArrayOf(1, 0))
            output.flush()

            val head = readExactTest(input, 4)
            val atyp = head[3].toInt() and 0xFF
            val host = when (atyp) {
                1 -> InetAddress.getByAddress(readExactTest(input, 4)).hostAddress
                3 -> {
                    val length = readExactTest(input, 1)[0].toInt() and 0xFF
                    String(readExactTest(input, length), Charsets.UTF_8)
                }
                4 -> InetAddress.getByAddress(readExactTest(input, 16)).hostAddress
                else -> "?"
            }
            val portBytes = readExactTest(input, 2)
            val destPort = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            dests.add(Dest(host, destPort, atyp))

            upstream = Socket()
            upstream.tcpNoDelay = true
            upstream.connect(InetSocketAddress("127.0.0.1", exit.port), 5_000)
            output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            output.flush()
            val up = upstream
            Thread({ pump(client, up) }, "fake-upstream-pump").apply {
                isDaemon = true
                start()
            }
            pump(up, client)
        } catch (e: Exception) {
            // Peer went away.
        } finally {
            try {
                upstream?.close()
            } catch (e: Exception) {
                // Already closed.
            }
            try {
                client.close()
            } catch (e: Exception) {
                // Already closed.
            }
        }
    }

    private fun pump(from: Socket, to: Socket) {
        val buffer = ByteArray(64 * 1024)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (e: Exception) {
            // Peer went away.
        } finally {
            try {
                to.shutdownOutput()
            } catch (e: Exception) {
                // Already closed.
            }
        }
    }

    override fun close() {
        try {
            server.close()
        } catch (e: Exception) {
            // Already closed.
        }
    }
}

internal data class SocksResult(val rep: Int, val banner: String?)

internal object SocksClient {
    const val BOOT_PASSWORD = "boot-secret"

    /**
     * One SOCKS5 request. rep = -1 on method/auth failure, otherwise the
     * reply code; on rep=0 the exit banner is read and payload echo checked.
     */
    fun request(
        routerPort: Int,
        username: String,
        password: String = BOOT_PASSWORD,
        destHost: String = "example.com",
        destPort: Int = 443,
        cmd: Int = 1,
        payload: String = "ping"
    ): SocksResult {
        val socket = connectRaw(routerPort)
        try {
            val handshake = handshake(socket, username, password, destHost, destPort, cmd)
            if (handshake.rep != 0) return SocksResult(handshake.rep, null)
            val banner = readLine(socket.getInputStream())
            val payloadBytes = payload.toByteArray(Charsets.US_ASCII)
            socket.getOutputStream().write(payloadBytes)
            socket.getOutputStream().flush()
            val echo = readExactTest(socket.getInputStream(), payloadBytes.size)
            check(echo.contentEquals(payloadBytes)) { "echo mismatch" }
            return SocksResult(0, banner)
        } finally {
            socket.close()
        }
    }

    /** Opens a successful connection and returns it with the exit banner. */
    fun openConnection(
        routerPort: Int,
        username: String,
        password: String = BOOT_PASSWORD,
        destHost: String = "example.com",
        destPort: Int = 443
    ): Pair<Socket, String> {
        val socket = connectRaw(routerPort)
        val handshake = handshake(socket, username, password, destHost, destPort, 1)
        check(handshake.rep == 0) { "expected rep=0, got ${handshake.rep}" }
        return socket to readLine(socket.getInputStream())
    }

    fun connectRaw(port: Int): Socket {
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress("127.0.0.1", port), 10_000)
        socket.soTimeout = 10_000
        return socket
    }

    private class Handshake(val rep: Int)

    private fun handshake(
        socket: Socket,
        username: String,
        password: String,
        destHost: String,
        destPort: Int,
        cmd: Int
    ): Handshake {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        output.write(byteArrayOf(5, 1, 2))
        output.flush()
        if (!readExactTest(input, 2).contentEquals(byteArrayOf(5, 2))) return Handshake(-1)
        val user = username.toByteArray(Charsets.UTF_8)
        val pass = password.toByteArray(Charsets.UTF_8)
        output.write(byteArrayOf(1, user.size.toByte()))
        output.write(user)
        output.write(byteArrayOf(pass.size.toByte()))
        output.write(pass)
        output.flush()
        if (!readExactTest(input, 2).contentEquals(byteArrayOf(1, 0))) return Handshake(-1)

        output.write(byteArrayOf(5, cmd.toByte(), 0))
        val ipv4 = destHost.split(".")
        if (ipv4.size == 4 && ipv4.all { part ->
                part.toIntOrNull()?.let { it in 0..255 } == true
            }
        ) {
            output.write(1)
            output.write(ipv4.map { it.toInt().toByte() }.toByteArray())
        } else {
            val host = destHost.toByteArray(Charsets.UTF_8)
            output.write(3)
            output.write(host.size)
            output.write(host)
        }
        output.write(byteArrayOf((destPort ushr 8).toByte(), (destPort and 0xFF).toByte()))
        output.flush()

        val head = readExactTest(input, 4)
        val rep = head[1].toInt() and 0xFF
        when (head[3].toInt() and 0xFF) {
            1 -> readExactTest(input, 4)
            3 -> readExactTest(input, readExactTest(input, 1)[0].toInt() and 0xFF)
            4 -> readExactTest(input, 16)
        }
        readExactTest(input, 2)
        return Handshake(rep)
    }

    private fun readLine(input: InputStream): String {
        val buffer = StringBuilder()
        while (true) {
            val next = input.read()
            check(next >= 0) { "eof before banner" }
            if (next == '\n'.code) return buffer.toString()
            buffer.append(next.toChar())
        }
    }
}
