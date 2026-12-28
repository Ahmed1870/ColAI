package me.gomaaintelligence.browser.core.network

import me.gomaaintelligence.browser.core.model.RouteKind
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Where one identity's traffic actually leaves the device. */
sealed interface RouterUpstream {

    /** Intended direct exit. Exists only as an explicitly named route. */
    object Direct : RouterUpstream

    /**
     * Upstream SOCKS5 exit (a Tor instance, sing-box inbound, imported
     * proxy...). The destination is forwarded in its original address form,
     * so a domain name is resolved at the exit, never locally.
     */
    data class Socks5(
        val host: String,
        val port: Int,
        val username: String,
        val password: String
    ) : RouterUpstream {
        init {
            require(host.isNotBlank()) { "upstream host must not be blank" }
            require(port in 1..65535) { "upstream port out of range: $port" }
            require(username.toByteArray(Charsets.UTF_8).size in 1..255) {
                "upstream username must be 1..255 bytes"
            }
            require(password.toByteArray(Charsets.UTF_8).size in 1..255) {
                "upstream password must be 1..255 bytes"
            }
        }
    }

    /** Route exists but its exit is gone: reject, never fall back to direct. */
    object Dead : RouterUpstream
}

/**
 * One row of the routing table: identityId -> this entry.
 * [country] is an ISO 3166-1 alpha-2 code, null exactly for [RouteKind.DIRECT].
 */
data class RouteEntry(
    val kind: RouteKind,
    val country: String?,
    val epoch: Long,
    val upstream: RouterUpstream,
    val healthy: Boolean = true
) {
    init {
        require(epoch >= 0) { "epoch must be >= 0" }
        if (kind == RouteKind.DIRECT) {
            require(country == null) { "direct route has no exit country" }
        } else {
            require(country != null && country.length == 2 && country.all { it.isLetter() }) {
                "routed exit needs an alpha-2 country"
            }
        }
    }
}

/** Point-in-time counters. Rejections are counted by their exact reason. */
data class RouterStats(
    val accepted: Long,
    val rejectedAuth: Long,
    val rejectedMalformed: Long,
    val rejectedUnknown: Long,
    val rejectedKind: Long,
    val rejectedCountry: Long,
    val rejectedEpoch: Long,
    val rejectedDead: Long,
    val rejectedCommand: Long
) {
    val rejectedTotal: Long
        get() = rejectedAuth + rejectedMalformed + rejectedUnknown + rejectedKind +
            rejectedCountry + rejectedEpoch + rejectedDead + rejectedCommand
}

/**
 * Local fail-closed SOCKS5 router, pure JVM (java.net only).
 *
 * Username format (see IdentityRoute.socksUsername):
 *   r:<kind>:<country|direct>:<epoch>:<identityId>
 * Password: per-boot secret supplied by the owner; username/password auth is
 * mandatory, no-auth is refused.
 *
 * A request is served ONLY if the identity is known AND kind matches AND
 * country matches AND epoch is current AND the route is healthy AND the
 * upstream answers. Every other case gets an explicit SOCKS error reply and
 * the connection is closed; there is never a direct fallback. "Direct" exists
 * only as an explicitly named route. Switching a route's kind/country/epoch,
 * killing it, or removing it also closes that identity's live connections, so
 * no stream survives onto the previous exit; other identities are untouched.
 *
 * Binds 127.0.0.1 only. Port 0 picks a free port (tests); [boundPort] and the
 * return value of [start] report the real port.
 */
class Socks5Router(
    password: String,
    private val requestedPort: Int = DEFAULT_PORT,
    private val handshakeTimeoutMs: Int = 30_000,
    private val dialTimeoutMs: Int = 10_000
) : Closeable {

    private val passwordBytes: ByteArray = password.toByteArray(Charsets.UTF_8)

    init {
        require(passwordBytes.size in 1..255) { "router password must be 1..255 bytes" }
        require(requestedPort in 0..65535) { "port out of range: $requestedPort" }
        require(handshakeTimeoutMs > 0) { "handshakeTimeoutMs must be > 0" }
        require(dialTimeoutMs > 0) { "dialTimeoutMs must be > 0" }
    }

    private val routes = ConcurrentHashMap<String, RouteEntry>()
    private val activeByIdentity = ConcurrentHashMap<String, MutableSet<Socket>>()
    private val allSockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    private val accepted = AtomicLong()
    private val rejectedAuth = AtomicLong()
    private val rejectedMalformed = AtomicLong()
    private val rejectedUnknown = AtomicLong()
    private val rejectedKind = AtomicLong()
    private val rejectedCountry = AtomicLong()
    private val rejectedEpoch = AtomicLong()
    private val rejectedDead = AtomicLong()
    private val rejectedCommand = AtomicLong()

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
        server.bind(InetSocketAddress(LOOPBACK, requestedPort), BACKLOG)
        serverSocket = server
        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "socks5-router").apply { isDaemon = true }
        }
        executor = pool
        Thread({ acceptLoop(server, pool) }, "socks5-router-accept").apply {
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
        activeByIdentity.clear()
        executor?.shutdownNow()
        executor = null
    }

    /** Alias for [close], mirroring the prototype's stop(). */
    fun stop() = close()

    /**
     * Atomically installs/replaces the route for [identityId]. If kind,
     * country or epoch changed (or the new entry is unhealthy/dead), that
     * identity's live connections are closed so nothing keeps flowing
     * through the previous exit.
     */
    fun setRoute(identityId: String, entry: RouteEntry) {
        require(identityId.isNotEmpty()) { "identityId must not be empty" }
        val previous = routes.put(identityId, entry)
        val exitChanged = previous != null && (
            previous.kind != entry.kind ||
                !previous.country.equals(entry.country, ignoreCase = true) ||
                previous.epoch != entry.epoch
            )
        if (exitChanged || !entry.healthy || entry.upstream is RouterUpstream.Dead) {
            closeActive(identityId)
        }
    }

    fun setRoute(
        identityId: String,
        kind: RouteKind,
        country: String?,
        epoch: Long,
        upstream: RouterUpstream,
        healthy: Boolean = true
    ) = setRoute(identityId, RouteEntry(kind, country, epoch, upstream, healthy))

    /** Removes the route and closes its live connections. False if unknown. */
    fun removeRoute(identityId: String): Boolean {
        val removed = routes.remove(identityId) != null
        if (removed) closeActive(identityId)
        return removed
    }

    /**
     * Marks the route unhealthy: new requests get rep=4 and live connections
     * of this identity are closed. Sibling routes are untouched.
     * False if the identity is unknown.
     */
    fun killRoute(identityId: String): Boolean {
        var existed = false
        routes.computeIfPresent(identityId) { _, entry ->
            existed = true
            entry.copy(healthy = false)
        }
        if (existed) closeActive(identityId)
        return existed
    }

    fun route(identityId: String): RouteEntry? = routes[identityId]

    fun stats(): RouterStats = RouterStats(
        accepted = accepted.get(),
        rejectedAuth = rejectedAuth.get(),
        rejectedMalformed = rejectedMalformed.get(),
        rejectedUnknown = rejectedUnknown.get(),
        rejectedKind = rejectedKind.get(),
        rejectedCountry = rejectedCountry.get(),
        rejectedEpoch = rejectedEpoch.get(),
        rejectedDead = rejectedDead.get(),
        rejectedCommand = rejectedCommand.get()
    )

    private fun closeActive(identityId: String) {
        activeByIdentity.remove(identityId)?.toList()?.forEach { SocksWire.closeQuietly(it) }
    }

    private fun registerActive(identityId: String, socket: Socket) {
        activeByIdentity.computeIfAbsent(identityId) {
            Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
        }.add(socket)
    }

    private fun unregisterActive(identityId: String?, socket: Socket) {
        if (identityId != null) activeByIdentity[identityId]?.remove(socket)
    }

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

    private class Resolution(
        val identityId: String?,
        val entry: RouteEntry?,
        val rejectRep: Int,
        val rejectCounter: AtomicLong?
    )

    private fun resolve(username: String): Resolution {
        fun reject(rep: Int, counter: AtomicLong, identityId: String? = null) =
            Resolution(identityId, null, rep, counter)

        val parts = username.split(":", limit = 5)
        if (parts.size != 5 || parts[0] != "r") {
            return reject(REP_NOT_ALLOWED, rejectedMalformed)
        }
        val kind = when (parts[1]) {
            "direct" -> RouteKind.DIRECT
            "tor" -> RouteKind.TOR
            "imported" -> RouteKind.IMPORTED
            else -> return reject(REP_NOT_ALLOWED, rejectedMalformed)
        }
        val countrySegment = parts[2]
        val countryWellFormed = if (kind == RouteKind.DIRECT) {
            countrySegment == "direct"
        } else {
            countrySegment.length == 2 && countrySegment.all { it.isLetter() }
        }
        if (!countryWellFormed) return reject(REP_NOT_ALLOWED, rejectedMalformed)
        val epochText = parts[3]
        if (epochText.isEmpty() || !epochText.all { it.isDigit() }) {
            return reject(REP_NOT_ALLOWED, rejectedMalformed)
        }
        val epoch = epochText.toLongOrNull()
            ?: return reject(REP_NOT_ALLOWED, rejectedMalformed)
        val identityId = parts[4]
        if (identityId.isEmpty()) return reject(REP_NOT_ALLOWED, rejectedMalformed)

        val entry = routes[identityId]
            ?: return reject(REP_NOT_ALLOWED, rejectedUnknown, identityId)
        if (entry.kind != kind) {
            return reject(REP_NOT_ALLOWED, rejectedKind, identityId)
        }
        val entrySegment = entry.country?.lowercase() ?: "direct"
        if (entrySegment != countrySegment.lowercase()) {
            return reject(REP_NOT_ALLOWED, rejectedCountry, identityId)
        }
        if (entry.epoch != epoch) {
            return reject(REP_NOT_ALLOWED, rejectedEpoch, identityId)
        }
        if (!entry.healthy || entry.upstream is RouterUpstream.Dead) {
            return reject(REP_HOST_UNREACHABLE, rejectedDead, identityId)
        }
        return Resolution(identityId, entry, REP_OK, null)
    }

    private fun handle(client: Socket) {
        var identityId: String? = null
        var upstream: Socket? = null
        allSockets.add(client)
        try {
            client.soTimeout = handshakeTimeoutMs
            val input = client.getInputStream()
            val output = client.getOutputStream()

            val username = authenticate(input, output) ?: return
            val resolution = resolve(username)
            identityId = resolution.identityId

            // Read the request before replying so the client sees a clean
            // SOCKS error instead of a reset.
            val request = try {
                SocksWire.readRequest(input)
            } catch (e: MalformedSocksException) {
                rejectedMalformed.incrementAndGet()
                SocksWire.writeReply(output, REP_GENERAL_FAILURE)
                return
            }

            val entry = resolution.entry
            if (entry == null) {
                resolution.rejectCounter?.incrementAndGet()
                SocksWire.writeReply(output, resolution.rejectRep)
                return
            }
            if (request.cmd != CMD_CONNECT) {
                rejectedCommand.incrementAndGet()
                SocksWire.writeReply(output, REP_NOT_ALLOWED)
                return
            }

            // Register before dialing, then re-validate: a switch/kill/remove
            // that raced us either closed this socket or changed the entry,
            // and either way the old exit must not be used.
            registerActive(identityId!!, client)
            if (routes[identityId] != entry) {
                replyStale(output, identityId)
                return
            }

            upstream = try {
                dial(entry, request)
            } catch (e: Exception) {
                rejectedDead.incrementAndGet()
                SocksWire.writeReply(output, REP_HOST_UNREACHABLE)
                return
            }
            allSockets.add(upstream)
            registerActive(identityId, upstream)
            if (routes[identityId] != entry) {
                replyStale(output, identityId)
                return
            }

            client.soTimeout = 0
            upstream.soTimeout = 0
            accepted.incrementAndGet()
            SocksWire.writeReply(output, REP_OK)
            relay(client, upstream)
        } catch (e: Exception) {
            // EOF, timeout, reset, or close() during shutdown: drop quietly.
        } finally {
            unregisterActive(identityId, client)
            upstream?.let {
                unregisterActive(identityId, it)
                allSockets.remove(it)
                SocksWire.closeQuietly(it)
            }
            allSockets.remove(client)
            SocksWire.closeQuietly(client)
        }
    }

    private fun replyStale(output: OutputStream, identityId: String) {
        val current = routes[identityId]
        if (current == null || !current.healthy || current.upstream is RouterUpstream.Dead) {
            if (current != null) rejectedDead.incrementAndGet() else rejectedUnknown.incrementAndGet()
            SocksWire.writeReply(
                output,
                if (current == null) REP_NOT_ALLOWED else REP_HOST_UNREACHABLE
            )
        } else {
            rejectedEpoch.incrementAndGet()
            SocksWire.writeReply(output, REP_NOT_ALLOWED)
        }
    }

    /** Returns the authenticated username, or null after refusing. */
    private fun authenticate(input: InputStream, output: OutputStream): String? {
        val greeting = SocksWire.readExact(input, 2)
        val version = greeting[0].toInt() and 0xFF
        val methodCount = greeting[1].toInt() and 0xFF
        val methods = SocksWire.readExact(input, methodCount)
        if (version != 5 || methods.none { it.toInt() == METHOD_USER_PASS }) {
            rejectedAuth.incrementAndGet()
            output.write(byteArrayOf(5, METHOD_NONE_ACCEPTABLE.toByte()))
            output.flush()
            return null
        }
        output.write(byteArrayOf(5, METHOD_USER_PASS.toByte()))
        output.flush()

        val authHead = SocksWire.readExact(input, 2)
        val authVersion = authHead[0].toInt() and 0xFF
        val username = SocksWire.readExact(input, authHead[1].toInt() and 0xFF)
        val passwordLength = SocksWire.readExact(input, 1)[0].toInt() and 0xFF
        val password = SocksWire.readExact(input, passwordLength)
        if (authVersion != 1 || !MessageDigest.isEqual(password, passwordBytes)) {
            rejectedAuth.incrementAndGet()
            output.write(byteArrayOf(1, 1))
            output.flush()
            return null
        }
        output.write(byteArrayOf(1, 0))
        output.flush()
        return String(username, Charsets.UTF_8)
    }

    private fun dial(entry: RouteEntry, request: SocksRequest): Socket =
        when (val upstream = entry.upstream) {
            is RouterUpstream.Direct -> {
                val socket = Socket()
                try {
                    socket.tcpNoDelay = true
                    // Intended-direct route only: local resolution is the point.
                    socket.connect(InetSocketAddress(request.host, request.port), dialTimeoutMs)
                    socket
                } catch (e: Exception) {
                    SocksWire.closeQuietly(socket)
                    throw e
                }
            }
            is RouterUpstream.Socks5 -> dialSocks5(upstream, request)
            is RouterUpstream.Dead -> throw IOException("dead route")
        }

    private fun dialSocks5(upstream: RouterUpstream.Socks5, request: SocksRequest): Socket {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(upstream.host, upstream.port), dialTimeoutMs)
            socket.soTimeout = dialTimeoutMs
            val input = socket.getInputStream()
            val output = socket.getOutputStream()

            output.write(byteArrayOf(5, 1, METHOD_USER_PASS.toByte()))
            output.flush()
            val methodReply = SocksWire.readExact(input, 2)
            if (methodReply[0].toInt() != 5 || methodReply[1].toInt() != METHOD_USER_PASS) {
                throw IOException("upstream refused username/password auth")
            }
            val user = upstream.username.toByteArray(Charsets.UTF_8)
            val pass = upstream.password.toByteArray(Charsets.UTF_8)
            output.write(byteArrayOf(1, user.size.toByte()))
            output.write(user)
            output.write(byteArrayOf(pass.size.toByte()))
            output.write(pass)
            output.flush()
            val authReply = SocksWire.readExact(input, 2)
            if (authReply[0].toInt() != 1 || authReply[1].toInt() != 0) {
                throw IOException("upstream auth rejected")
            }

            // Original address form is forwarded untouched: a domain name
            // stays a domain name, so DNS happens at the exit (proxyDNS).
            output.write(byteArrayOf(5, CMD_CONNECT.toByte(), 0, request.atyp.toByte()))
            output.write(request.rawAddress)
            output.write(
                byteArrayOf(
                    (request.port ushr 8).toByte(),
                    (request.port and 0xFF).toByte()
                )
            )
            output.flush()

            val head = SocksWire.readExact(input, 4)
            if (head[0].toInt() != 5) throw IOException("upstream reply version")
            val rep = head[1].toInt() and 0xFF
            SocksWire.readBoundAddress(input, head[3].toInt() and 0xFF)
            if (rep != REP_OK) throw IOException("upstream rep=$rep")
            return socket
        } catch (e: Exception) {
            SocksWire.closeQuietly(socket)
            throw e
        }
    }

    private fun relay(client: Socket, upstream: Socket) {
        val pool = executor
        if (pool == null) {
            pump(upstream, client)
            return
        }
        val clientToUpstream = pool.submit(Runnable { pump(client, upstream) })
        pump(upstream, client)
        SocksWire.closeQuietly(client)
        SocksWire.closeQuietly(upstream)
        try {
            clientToUpstream.get()
        } catch (e: Exception) {
            // Pump already ended by socket close.
        }
    }

    private fun pump(from: Socket, to: Socket) {
        val buffer = ByteArray(BUFFER_SIZE)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    output.write(buffer, 0, read)
                    output.flush()
                }
            }
        } catch (e: IOException) {
            // Peer vanished or socket closed by kill/switch/shutdown.
        } finally {
            try {
                to.shutdownOutput()
            } catch (e: Exception) {
                // Already closed.
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 18080
        const val LOOPBACK = "127.0.0.1"

        internal const val REP_OK = 0
        internal const val REP_GENERAL_FAILURE = 1
        internal const val REP_NOT_ALLOWED = 2
        internal const val REP_HOST_UNREACHABLE = 4
        internal const val CMD_CONNECT = 1
        internal const val METHOD_USER_PASS = 0x02
        internal const val METHOD_NONE_ACCEPTABLE = 0xFF
        private const val BACKLOG = 128
        private const val BUFFER_SIZE = 64 * 1024
    }
}

internal class MalformedSocksException(message: String) : IOException(message)

internal class SocksRequest(
    val cmd: Int,
    val atyp: Int,
    val host: String,
    val port: Int,
    /** Address bytes exactly as received (domain form keeps its length byte). */
    val rawAddress: ByteArray
)

/** Shared SOCKS5 wire helpers for the router, reject endpoint and checker. */
internal object SocksWire {

    fun readExact(input: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) throw EOFException("eof after $offset of $count bytes")
            offset += read
        }
        return buffer
    }

    /** Reads VER/CMD/RSV/ATYP + address + port. Throws on unknown ATYP. */
    fun readRequest(input: InputStream): SocksRequest {
        val head = readExact(input, 4)
        if ((head[0].toInt() and 0xFF) != 5) {
            throw MalformedSocksException("request version != 5")
        }
        val cmd = head[1].toInt() and 0xFF
        val atyp = head[3].toInt() and 0xFF
        val (host, rawAddress) = when (atyp) {
            1 -> {
                val bytes = readExact(input, 4)
                InetAddress.getByAddress(bytes).hostAddress to bytes
            }
            3 -> {
                val length = readExact(input, 1)[0].toInt() and 0xFF
                if (length == 0) throw MalformedSocksException("empty domain")
                val bytes = readExact(input, length)
                String(bytes, Charsets.UTF_8) to (byteArrayOf(length.toByte()) + bytes)
            }
            4 -> {
                val bytes = readExact(input, 16)
                InetAddress.getByAddress(bytes).hostAddress to bytes
            }
            else -> throw MalformedSocksException("unknown atyp=$atyp")
        }
        val portBytes = readExact(input, 2)
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)
        return SocksRequest(cmd, atyp, host, port, rawAddress)
    }

    /** Consumes BND.ADDR + BND.PORT of a SOCKS reply. */
    fun readBoundAddress(input: InputStream, atyp: Int) {
        when (atyp) {
            1 -> readExact(input, 4)
            3 -> readExact(input, readExact(input, 1)[0].toInt() and 0xFF)
            4 -> readExact(input, 16)
            else -> throw MalformedSocksException("unknown bound atyp=$atyp")
        }
        readExact(input, 2)
    }

    /** Fixed reply: VER=5, REP, RSV=0, ATYP=IPv4, BND=0.0.0.0:0. */
    fun writeReply(output: OutputStream, rep: Int) {
        output.write(byteArrayOf(5, rep.toByte(), 0, 1, 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (e: Exception) {
            // Already closed.
        }
    }

    fun closeQuietly(server: ServerSocket?) {
        try {
            server?.close()
        } catch (e: Exception) {
            // Already closed.
        }
    }
}
