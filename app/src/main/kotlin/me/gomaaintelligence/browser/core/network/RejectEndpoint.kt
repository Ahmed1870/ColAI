package me.gomaaintelligence.browser.core.network

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Point-in-time counters for [RejectEndpoint]. */
data class RejectStats(
    /** CONNECT (or any command) requests answered with rep=2. */
    val rejected: Long
)

/**
 * Independent always-reject SOCKS5 endpoint, pure JVM (java.net only).
 *
 * This is the second entry of the Route Guard proxy matrix
 * [local router, reject endpoint, null]: if the router refuses or is
 * unreachable, Gecko's failover lands here and every request dies with an
 * explicit rep=2 instead of ever reaching a direct connection.
 *
 * It accepts whatever authentication is offered — username/password with any
 * password (including an empty one, which the extension sometimes sends),
 * or no-auth — reads the request, and always replies rep=2. It never
 * connects to any destination, under any circumstances.
 *
 * Binds 127.0.0.1 only. Port 0 picks a free port (tests).
 */
class RejectEndpoint(
    private val requestedPort: Int = DEFAULT_PORT,
    private val handshakeTimeoutMs: Int = 30_000
) : Closeable {

    init {
        require(requestedPort in 0..65535) { "port out of range: $requestedPort" }
        require(handshakeTimeoutMs > 0) { "handshakeTimeoutMs must be > 0" }
    }

    private val rejected = AtomicLong()
    private val allSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var executor: ExecutorService? = null

    /** Real bound port, or -1 when not running. */
    val boundPort: Int
        get() = serverSocket?.localPort ?: -1

    val isRunning: Boolean
        get() = serverSocket?.isClosed == false

    /** Starts listening on 127.0.0.1. Returns the bound port. Idempotent. */
    @Synchronized
    fun start(): Int {
        serverSocket?.let { if (!it.isClosed) return it.localPort }
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(Socks5Router.LOOPBACK, requestedPort), BACKLOG)
        serverSocket = server
        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "socks5-reject").apply { isDaemon = true }
        }
        executor = pool
        Thread({ acceptLoop(server, pool) }, "socks5-reject-accept").apply {
            isDaemon = true
            start()
        }
        return server.localPort
    }

    /** Stops listening and closes every live connection. Safe to call twice. */
    @Synchronized
    override fun close() {
        val server = serverSocket
        serverSocket = null
        SocksWire.closeQuietly(server)
        allSockets.toList().forEach { SocksWire.closeQuietly(it) }
        allSockets.clear()
        executor?.shutdownNow()
        executor = null
    }

    /** Alias for [close]. */
    fun stop() = close()

    fun stats(): RejectStats = RejectStats(rejected = rejected.get())

    private fun acceptLoop(server: ServerSocket, pool: ExecutorService) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (e: IOException) {
                return
            }
            try {
                client.tcpNoDelay = true
                pool.execute { handle(client) }
            } catch (e: Exception) {
                SocksWire.closeQuietly(client)
                if (server.isClosed) return
            }
        }
    }

    private fun handle(client: Socket) {
        allSockets.add(client)
        try {
            client.soTimeout = handshakeTimeoutMs
            val input = client.getInputStream()
            val output = client.getOutputStream()
            if (!acceptAnyAuth(input, output)) return
            // Read the whole request so the client sees a clean rep=2,
            // then refuse. The destination is never contacted.
            try {
                SocksWire.readRequest(input)
            } catch (e: MalformedSocksException) {
                rejected.incrementAndGet()
                SocksWire.writeReply(output, Socks5Router.REP_NOT_ALLOWED)
                return
            }
            rejected.incrementAndGet()
            SocksWire.writeReply(output, Socks5Router.REP_NOT_ALLOWED)
        } catch (e: Exception) {
            // EOF, timeout, reset, or close() during shutdown: drop quietly.
        } finally {
            allSockets.remove(client)
            SocksWire.closeQuietly(client)
        }
    }

    /**
     * Accepts username/password if offered (any credentials, empty password
     * included), else no-auth if offered. Returns false only when the client
     * offered neither, so no request can ever be read from it.
     */
    private fun acceptAnyAuth(input: InputStream, output: OutputStream): Boolean {
        val greeting = SocksWire.readExact(input, 2)
        val version = greeting[0].toInt() and 0xFF
        val methodCount = greeting[1].toInt() and 0xFF
        val methods = SocksWire.readExact(input, methodCount)
        if (version != 5) {
            output.write(byteArrayOf(5, Socks5Router.METHOD_NONE_ACCEPTABLE.toByte()))
            output.flush()
            return false
        }
        return when {
            methods.any { it.toInt() == Socks5Router.METHOD_USER_PASS } -> {
                output.write(byteArrayOf(5, Socks5Router.METHOD_USER_PASS.toByte()))
                output.flush()
                val authHead = SocksWire.readExact(input, 2)
                SocksWire.readExact(input, authHead[1].toInt() and 0xFF) // username, ignored
                val passwordLength = SocksWire.readExact(input, 1)[0].toInt() and 0xFF
                SocksWire.readExact(input, passwordLength) // password, ignored (may be empty)
                output.write(byteArrayOf(1, 0))
                output.flush()
                true
            }
            methods.any { it.toInt() == METHOD_NO_AUTH } -> {
                output.write(byteArrayOf(5, METHOD_NO_AUTH.toByte()))
                output.flush()
                true
            }
            else -> {
                output.write(byteArrayOf(5, Socks5Router.METHOD_NONE_ACCEPTABLE.toByte()))
                output.flush()
                false
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 18081
        private const val METHOD_NO_AUTH = 0x00
        private const val BACKLOG = 128
    }
}
