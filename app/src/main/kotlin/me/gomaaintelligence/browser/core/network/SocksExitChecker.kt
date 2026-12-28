package me.gomaaintelligence.browser.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SNIServerName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Explicit exit-check failure. A check either proves the exit or throws. */
class ExitCheckException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** What the echo endpoint reported, parsed from its JSON body. */
data class ParsedEcho(
    val ip: String,
    /** Alpha-2 country, or null when the endpoint did not report one. */
    val country: String?
)

/** A proven exit: address and country as seen outside, plus round-trip time. */
data class ExitCheckResult(
    val ip: String,
    val country: String?,
    val elapsedMs: Long,
    /** Echo endpoint used, "host:port/path". */
    val endpoint: String
)

/**
 * Verifies a route's real exit through the local router itself, pure JVM.
 *
 * The check connects to the router with the exact same username/password a
 * tab would use (same identity, kind, country and epoch), asks for a CONNECT
 * to the echo endpoint in domain form (DNS at the exit), then speaks TLS
 * with hostname verification to that endpoint and parses its JSON
 * (ipinfo.io/json shape: {"ip": "...", "country": "DE", ...}).
 *
 * Every failure — router unreachable, auth refused, rep != 0, TLS failure,
 * non-200, unparseable body, timeout — throws [ExitCheckException].
 * There is no cached or assumed success.
 */
class SocksExitChecker(
    private val routerHost: String = Socks5Router.LOOPBACK,
    private val routerPort: Int = Socks5Router.DEFAULT_PORT,
    private val echoHost: String = "ipinfo.io",
    private val echoPort: Int = 443,
    private val echoPath: String = "/json",
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 10_000,
    private val sslSocketFactory: SSLSocketFactory =
        SSLSocketFactory.getDefault() as SSLSocketFactory
) {
    init {
        require(routerHost.isNotBlank()) { "routerHost must not be blank" }
        require(routerPort in 1..65535) { "routerPort out of range: $routerPort" }
        require(echoHost.isNotBlank()) { "echoHost must not be blank" }
        require(echoPort in 1..65535) { "echoPort out of range: $echoPort" }
        require(echoPath.startsWith("/")) { "echoPath must start with /" }
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be > 0" }
        require(readTimeoutMs > 0) { "readTimeoutMs must be > 0" }
    }

    /**
     * Runs one check for [username] (IdentityRoute.socksUsername) with the
     * router's per-boot [password]. Throws [ExitCheckException] on any
     * failure; never returns an unverified result.
     */
    fun check(username: String, password: String): ExitCheckResult {
        val userBytes = username.toByteArray(Charsets.UTF_8)
        val passBytes = password.toByteArray(Charsets.UTF_8)
        if (userBytes.size !in 1..255 || passBytes.size !in 1..255) {
            throw ExitCheckException("username/password must be 1..255 bytes")
        }
        val hostBytes = echoHost.toByteArray(Charsets.UTF_8)
        if (hostBytes.size !in 1..255) {
            throw ExitCheckException("echo host too long for SOCKS domain form")
        }

        val startedNanos = System.nanoTime()
        var plain: Socket? = null
        var tls: SSLSocket? = null
        try {
            plain = Socket()
            plain.tcpNoDelay = true
            plain.connect(InetSocketAddress(routerHost, routerPort), connectTimeoutMs)
            plain.soTimeout = readTimeoutMs
            val routerIn = plain.getInputStream()
            val routerOut = plain.getOutputStream()

            routerOut.write(byteArrayOf(5, 1, Socks5Router.METHOD_USER_PASS.toByte()))
            routerOut.flush()
            val methodReply = SocksWire.readExact(routerIn, 2)
            if (methodReply[0].toInt() != 5 ||
                methodReply[1].toInt() != Socks5Router.METHOD_USER_PASS
            ) {
                throw ExitCheckException("router refused username/password auth")
            }
            routerOut.write(byteArrayOf(1, userBytes.size.toByte()))
            routerOut.write(userBytes)
            routerOut.write(byteArrayOf(passBytes.size.toByte()))
            routerOut.write(passBytes)
            routerOut.flush()
            val authReply = SocksWire.readExact(routerIn, 2)
            if (authReply[0].toInt() != 1 || authReply[1].toInt() != 0) {
                throw ExitCheckException("router auth rejected")
            }

            // Domain form: the echo hostname is resolved at the exit.
            routerOut.write(byteArrayOf(5, Socks5Router.CMD_CONNECT.toByte(), 0, 3))
            routerOut.write(byteArrayOf(hostBytes.size.toByte()))
            routerOut.write(hostBytes)
            routerOut.write(
                byteArrayOf((echoPort ushr 8).toByte(), (echoPort and 0xFF).toByte())
            )
            routerOut.flush()
            val head = SocksWire.readExact(routerIn, 4)
            if (head[0].toInt() != 5) throw ExitCheckException("router reply version != 5")
            val rep = head[1].toInt() and 0xFF
            SocksWire.readBoundAddress(routerIn, head[3].toInt() and 0xFF)
            if (rep != Socks5Router.REP_OK) {
                throw ExitCheckException("router rejected exit check: rep=$rep")
            }

            tls = sslSocketFactory.createSocket(plain, echoHost, echoPort, true) as SSLSocket
            tls.tcpNoDelay = true
            tls.soTimeout = readTimeoutMs
            val parameters = tls.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            if (!isIpLiteral(echoHost)) {
                parameters.serverNames = listOf<SNIServerName>(SNIHostName(echoHost))
            }
            tls.sslParameters = parameters
            tls.startHandshake()

            val tlsOut = tls.getOutputStream()
            val request = buildString {
                append("GET ").append(echoPath).append(" HTTP/1.1\r\n")
                append("Host: ").append(echoHost).append("\r\n")
                append("Accept: application/json\r\n")
                append("User-Agent: MonzomaBrowser/exit-check\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            tlsOut.write(request.toByteArray(Charsets.US_ASCII))
            tlsOut.flush()

            val body = readHttpBody(tls.getInputStream())
            val parsed = try {
                parseEchoJson(body)
            } catch (e: IllegalArgumentException) {
                throw ExitCheckException("unparseable echo response: ${e.message}", e)
            }
            val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000
            return ExitCheckResult(
                ip = parsed.ip,
                country = parsed.country,
                elapsedMs = elapsedMs,
                endpoint = "$echoHost:$echoPort$echoPath"
            )
        } catch (e: ExitCheckException) {
            throw e
        } catch (e: Exception) {
            throw ExitCheckException("exit check failed: ${e.message}", e)
        } finally {
            try {
                tls?.close()
            } catch (e: Exception) {
                // Already closed; closing TLS also closes the plain socket.
            }
            SocksWire.closeQuietly(plain)
        }
    }

    /** Reads status line + headers, then the body by length/chunked/EOF. */
    private fun readHttpBody(input: InputStream): String {
        val headerText = readHeaders(input)
        val lines = headerText.split("\r\n")
        val statusLine = lines.firstOrNull() ?: throw ExitCheckException("empty HTTP response")
        val status = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
            ?: throw ExitCheckException("malformed HTTP status line: $statusLine")
        if (status != 200) throw ExitCheckException("echo endpoint HTTP $status")

        var contentLength: Int? = null
        var chunked = false
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when (name) {
                "content-length" -> contentLength = value.toIntOrNull()
                "transfer-encoding" -> chunked = value.lowercase().contains("chunked")
            }
        }
        val declaredLength = contentLength
        val bodyBytes = when {
            chunked -> readChunked(input)
            declaredLength != null -> {
                if (declaredLength < 0 || declaredLength > MAX_BODY_BYTES) {
                    throw ExitCheckException("echo body too large: $declaredLength")
                }
                SocksWire.readExact(input, declaredLength)
            }
            else -> readToEof(input)
        }
        return String(bodyBytes, Charsets.UTF_8)
    }

    private fun readHeaders(input: InputStream): String {
        val buffer = ByteArrayOutputStream()
        var matched = 0 // progress matching "\r\n\r\n"
        val terminator = byteArrayOf(13, 10, 13, 10)
        while (matched < terminator.size) {
            val next = input.read()
            if (next < 0) throw ExitCheckException("EOF inside HTTP headers")
            buffer.write(next)
            if (buffer.size() > MAX_HEADER_BYTES) {
                throw ExitCheckException("HTTP headers too large")
            }
            matched = if (next.toByte() == terminator[matched]) {
                matched + 1
            } else if (next.toByte() == terminator[0]) {
                1
            } else {
                0
            }
        }
        val raw = buffer.toByteArray()
        return String(raw, 0, raw.size - terminator.size, Charsets.US_ASCII)
    }

    private fun readChunked(input: InputStream): ByteArray {
        val body = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input)
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                ?: throw ExitCheckException("malformed chunk size: $sizeLine")
            if (size == 0) {
                // Trailer headers end with an empty line.
                while (readAsciiLine(input).isNotEmpty()) {
                    // Discard trailers.
                }
                return body.toByteArray()
            }
            if (size < 0 || body.size() + size > MAX_BODY_BYTES) {
                throw ExitCheckException("echo body too large")
            }
            body.write(SocksWire.readExact(input, size))
            val crlf = SocksWire.readExact(input, 2)
            if (crlf[0].toInt() != 13 || crlf[1].toInt() != 10) {
                throw ExitCheckException("malformed chunk terminator")
            }
        }
    }

    private fun readAsciiLine(input: InputStream): String {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) throw ExitCheckException("EOF inside chunked body")
            if (next == 10) break
            if (next != 13) buffer.write(next)
            if (buffer.size() > MAX_HEADER_BYTES) {
                throw ExitCheckException("chunk header line too large")
            }
        }
        return String(buffer.toByteArray(), Charsets.US_ASCII)
    }

    private fun readToEof(input: InputStream): ByteArray {
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return body.toByteArray()
            body.write(buffer, 0, read)
            if (body.size() > MAX_BODY_BYTES) {
                throw ExitCheckException("echo body too large")
            }
        }
    }

    companion object {
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_HEADER_BYTES = 16 * 1024

        private val IP_FIELD = Regex("\"ip\"\\s*:\\s*\"([^\"]+)\"")
        private val COUNTRY_FIELD = Regex("\"country\"\\s*:\\s*\"([^\"]+)\"")
        private val COUNTRY_CODE_FIELD = Regex("\"country_code\"\\s*:\\s*\"([^\"]+)\"")

        /**
         * Pure parser for echo JSON (ipinfo shape). Throws
         * [IllegalArgumentException] when no usable IP is present; a missing
         * or malformed country yields null rather than a guessed value.
         */
        fun parseEchoJson(body: String): ParsedEcho {
            val ip = IP_FIELD.find(body)?.groupValues?.get(1)?.trim()
                ?: throw IllegalArgumentException("no ip field in echo response")
            if (!isIpLiteral(ip)) {
                throw IllegalArgumentException("ip field is not an IP literal: $ip")
            }
            val rawCountry = COUNTRY_FIELD.find(body)?.groupValues?.get(1)
                ?: COUNTRY_CODE_FIELD.find(body)?.groupValues?.get(1)
            val country = rawCountry?.trim()?.uppercase()
                ?.takeIf { it.length == 2 && it.all { c -> c.isLetter() } }
            return ParsedEcho(ip = ip, country = country)
        }

        internal fun isIpLiteral(value: String): Boolean {
            if (value.isEmpty() || value.length > 45) return false
            if (!value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == '.' || it == ':' }) {
                return false
            }
            return value.contains('.') || value.contains(':')
        }

        /** Pure chunked-transfer decoder, for tests and reuse. */
        internal fun decodeChunkedBody(raw: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            var offset = 0
            while (true) {
                val lineEnd = indexOfCrlf(raw, offset)
                if (lineEnd < 0) throw IOException("unterminated chunk size")
                val sizeText = String(raw, offset, lineEnd - offset, Charsets.US_ASCII)
                val size = sizeText.substringBefore(';').trim().toIntOrNull(16)
                    ?: throw IOException("malformed chunk size: $sizeText")
                offset = lineEnd + 2
                if (size == 0) return body.toByteArray()
                if (size < 0 || offset + size + 2 > raw.size) {
                    throw IOException("chunk overruns body")
                }
                body.write(raw, offset, size)
                offset += size
                if (raw[offset].toInt() != 13 || raw[offset + 1].toInt() != 10) {
                    throw IOException("malformed chunk terminator")
                }
                offset += 2
            }
        }

        private fun indexOfCrlf(raw: ByteArray, from: Int): Int {
            var i = from
            while (i + 1 < raw.size) {
                if (raw[i].toInt() == 13 && raw[i + 1].toInt() == 10) return i
                i++
            }
            return -1
        }
    }
}
