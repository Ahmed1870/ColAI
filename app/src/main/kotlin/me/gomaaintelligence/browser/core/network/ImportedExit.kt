package me.gomaaintelligence.browser.core.network

import java.util.Base64

/**
 * User-imported exit (WireGuard config or SOCKS5 URI): strict parsing and
 * validation, plus the sing-box configuration it will run under.
 *
 * Engine status (honest): libbox is not embedded yet — it needs a Go/
 * gomobile CI step, a reduced-tag build, and a GPL-3.0 distribution
 * decision (see BUILD-2026-12-28.md). Until then an imported exit can be
 * imported, validated and stored, but identities assigned to it stay
 * BLOCKED by RouteController; they never fall back to direct.
 *
 * Secrets (private key / SOCKS password) live only inside this model and
 * encrypted storage; [toString] is redacted and errors never echo values.
 */
sealed interface ImportedExit {
    val displayName: String

    /** User-declared ISO country of this exit; verified by exit check, not trusted. */
    val declaredCountry: String

    data class WireGuard(
        override val displayName: String,
        override val declaredCountry: String,
        val privateKey: String,
        val addresses: List<String>,
        val dns: List<String>,
        val mtu: Int?,
        val peerPublicKey: String,
        val presharedKey: String?,
        val allowedIps: List<String>,
        val endpointHost: String,
        val endpointPort: Int,
        val persistentKeepalive: Int?
    ) : ImportedExit {
        override fun toString(): String =
            "WireGuard(name=$displayName, country=$declaredCountry, " +
                "endpoint=$endpointHost:$endpointPort, privateKey=<redacted>)"
    }

    data class Socks5(
        override val displayName: String,
        override val declaredCountry: String,
        val host: String,
        val port: Int,
        val username: String?,
        val password: String?,
        /** true = socks5h (DNS resolved at the proxy; required for no DNS leak). */
        val remoteDns: Boolean
    ) : ImportedExit {
        override fun toString(): String =
            "Socks5(name=$displayName, country=$declaredCountry, " +
                "host=$host:$port, password=<redacted>)"
    }
}

sealed interface ImportResult {
    data class Ok(val exit: ImportedExit) : ImportResult

    /** Arabic, user-facing rejection reason; never contains secret values. */
    data class Rejected(val reasonAr: String) : ImportResult
}

object ImportedExitParser {

    private const val MAX_INPUT_CHARS = 64 * 1024

    private val WG_INTERFACE_KEYS = setOf(
        "privatekey", "address", "dns", "mtu", "listenport"
    )
    private val WG_PEER_KEYS = setOf(
        "publickey", "presharedkey", "allowedips", "endpoint", "persistentkeepalive"
    )
    // wg-quick shell hooks and routing tables: refuse, never ignore.
    private val WG_FORBIDDEN_KEYS = setOf(
        "preup", "postup", "predown", "postdown", "table", "fwmark", "saveconfig"
    )

    fun parse(
        rawInput: String,
        displayName: String,
        declaredCountry: String
    ): ImportResult {
        val name = displayName.trim()
        if (name.isEmpty()) return ImportResult.Rejected("اكتب اسمًا للمخرج المستورد")
        val country = declaredCountry.trim().uppercase()
        if (country.length != 2 || !country.all { it in 'A'..'Z' }) {
            return ImportResult.Rejected("اختر دولة المخرج برمز دولة صحيح من حرفين")
        }
        val input = rawInput.trim()
        if (input.isEmpty()) return ImportResult.Rejected("الصق إعدادات المخرج أو اختر ملفها")
        if (input.length > MAX_INPUT_CHARS) {
            return ImportResult.Rejected("ملف الإعدادات أكبر من الحد المسموح")
        }
        return when {
            input.startsWith("socks5://", ignoreCase = true) ||
                input.startsWith("socks5h://", ignoreCase = true) ->
                parseSocksUri(input, name, country)
            input.contains("[Interface]", ignoreCase = true) ->
                parseWireGuard(input, name, country)
            else -> ImportResult.Rejected(
                "صيغة غير معروفة: الصق ملف WireGuard ‏(.conf) أو رابط socks5h://"
            )
        }
    }

    // -- WireGuard -----------------------------------------------------------

    private fun parseWireGuard(
        input: String,
        name: String,
        country: String
    ): ImportResult {
        var section: String? = null
        var interfaceCount = 0
        var peerCount = 0
        val interfaceValues = mutableMapOf<String, String>()
        val peerValues = mutableMapOf<String, String>()

        for (rawLine in input.lines()) {
            val line = rawLine.substringBefore('#').substringBefore(';').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                when (section) {
                    "interface" -> interfaceCount++
                    "peer" -> peerCount++
                    else -> return ImportResult.Rejected("قسم غير معروف في ملف WireGuard: [$section]")
                }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) return ImportResult.Rejected("سطر غير صالح في ملف WireGuard")
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            if (value.isEmpty()) {
                return ImportResult.Rejected("قيمة فارغة لحقل $key في ملف WireGuard")
            }
            if (key in WG_FORBIDDEN_KEYS) {
                return ImportResult.Rejected(
                    "حقل $key مرفوض أمنيًا: أوامر wg-quick لا تُستورد أبدًا"
                )
            }
            val target = when (section) {
                "interface" -> {
                    if (key !in WG_INTERFACE_KEYS) {
                        return ImportResult.Rejected("حقل غير معروف في [Interface]: $key")
                    }
                    interfaceValues
                }
                "peer" -> {
                    if (key !in WG_PEER_KEYS) {
                        return ImportResult.Rejected("حقل غير معروف في [Peer]: $key")
                    }
                    peerValues
                }
                else -> return ImportResult.Rejected("حقل خارج أي قسم في ملف WireGuard")
            }
            if (target.put(key, value) != null) {
                return ImportResult.Rejected("حقل مكرر في ملف WireGuard: $key")
            }
        }

        if (interfaceCount != 1) {
            return ImportResult.Rejected("ملف WireGuard يجب أن يحوي قسم [Interface] واحدًا")
        }
        if (peerCount != 1) {
            return ImportResult.Rejected("ملف WireGuard يجب أن يحوي قسم [Peer] واحدًا بالضبط")
        }

        val privateKey = interfaceValues["privatekey"]
            ?: return ImportResult.Rejected("ينقص PrivateKey في [Interface]")
        if (!isWireGuardKey(privateKey)) {
            return ImportResult.Rejected("PrivateKey غير صالح: يجب أن يكون Base64 لمفتاح 32 بايت")
        }
        val addresses = splitList(interfaceValues["address"])
        if (addresses.isEmpty() || addresses.any { !isCidr(it) }) {
            return ImportResult.Rejected("Address غير صالح: يجب أن يكون عنوان CIDR مثل 10.0.0.2/32")
        }
        val dns = splitList(interfaceValues["dns"])
        if (dns.any { !isIpLiteral(it) }) {
            return ImportResult.Rejected("DNS غير صالح: عناوين IP فقط")
        }
        val mtu = interfaceValues["mtu"]?.let {
            it.toIntOrNull()?.takeIf { v -> v in 576..9000 }
                ?: return ImportResult.Rejected("MTU غير صالح: رقم بين 576 و9000")
        }

        val peerPublicKey = peerValues["publickey"]
            ?: return ImportResult.Rejected("ينقص PublicKey في [Peer]")
        if (!isWireGuardKey(peerPublicKey)) {
            return ImportResult.Rejected("PublicKey غير صالح: يجب أن يكون Base64 لمفتاح 32 بايت")
        }
        if (peerPublicKey == privateKey) {
            return ImportResult.Rejected("PublicKey مطابق لـPrivateKey — ملف غير صالح")
        }
        val presharedKey = peerValues["presharedkey"]
        if (presharedKey != null && !isWireGuardKey(presharedKey)) {
            return ImportResult.Rejected("PresharedKey غير صالح: يجب أن يكون Base64 لمفتاح 32 بايت")
        }
        val allowedIps = splitList(peerValues["allowedips"])
        if (allowedIps.isEmpty() || allowedIps.any { !isCidr(it) }) {
            return ImportResult.Rejected("AllowedIPs غير صالح أو فارغ: عناوين CIDR مطلوبة")
        }
        val endpoint = peerValues["endpoint"]
            ?: return ImportResult.Rejected("ينقص Endpoint في [Peer]")
        val (endpointHost, endpointPort) = parseHostPort(endpoint)
            ?: return ImportResult.Rejected("Endpoint غير صالح: الصيغة host:port بلا scheme")
        val keepalive = peerValues["persistentkeepalive"]?.let {
            it.toIntOrNull()?.takeIf { v -> v in 0..65535 }
                ?: return ImportResult.Rejected("PersistentKeepalive غير صالح: رقم بين 0 و65535")
        }

        return ImportResult.Ok(
            ImportedExit.WireGuard(
                displayName = name,
                declaredCountry = country,
                privateKey = privateKey,
                addresses = addresses,
                dns = dns,
                mtu = mtu,
                peerPublicKey = peerPublicKey,
                presharedKey = presharedKey,
                allowedIps = allowedIps,
                endpointHost = endpointHost,
                endpointPort = endpointPort,
                persistentKeepalive = keepalive
            )
        )
    }

    // -- SOCKS5 URI ------------------------------------------------------------

    private fun parseSocksUri(
        input: String,
        name: String,
        country: String
    ): ImportResult {
        if (input.any { it.isWhitespace() }) {
            return ImportResult.Rejected("رابط SOCKS يحوي مسافات — تحقق من النسخ")
        }
        val remoteDns = input.startsWith("socks5h://", ignoreCase = true)
        val rest = input.substringAfter("://")
        if (rest.contains('/') || rest.contains('?') || rest.contains('#')) {
            return ImportResult.Rejected("رابط SOCKS لا يقبل مسارًا أو استعلامًا بعد العنوان")
        }
        val atCount = rest.count { it == '@' }
        if (atCount > 1) {
            return ImportResult.Rejected("رابط SOCKS يحوي أكثر من @ — رمّز كلمة السر percent-encoding")
        }
        var username: String? = null
        var password: String? = null
        val hostPortPart: String
        if (atCount == 1) {
            val userInfo = rest.substringBefore('@')
            hostPortPart = rest.substringAfter('@')
            val colon = userInfo.indexOf(':')
            if (colon < 0) {
                return ImportResult.Rejected("رابط SOCKS بمستخدم بلا كلمة سر غير مقبول هنا")
            }
            username = percentDecode(userInfo.substring(0, colon))
                ?: return ImportResult.Rejected("ترميز percent غير صالح في اسم مستخدم SOCKS")
            password = percentDecode(userInfo.substring(colon + 1))
                ?: return ImportResult.Rejected("ترميز percent غير صالح في كلمة سر SOCKS")
            if (username.isEmpty() || password.isEmpty()) {
                return ImportResult.Rejected("اسم مستخدم وكلمة سر SOCKS لا يكونان فارغين")
            }
            if (username.toByteArray(Charsets.UTF_8).size > 255 ||
                password.toByteArray(Charsets.UTF_8).size > 255
            ) {
                return ImportResult.Rejected("بيانات SOCKS أطول من حد البروتوكول (255 بايت)")
            }
        } else {
            hostPortPart = rest
        }
        val (host, port) = parseHostPort(hostPortPart)
            ?: return ImportResult.Rejected("عنوان SOCKS غير صالح: الصيغة host:port والمنفذ إلزامي")
        if (!remoteDns) {
            return ImportResult.Rejected(
                "استخدم socks5h:// حتى يُحلّ DNS عند البروكسي ولا يتسرب من جهازك"
            )
        }
        return ImportResult.Ok(
            ImportedExit.Socks5(
                displayName = name,
                declaredCountry = country,
                host = host,
                port = port,
                username = username,
                password = password,
                remoteDns = true
            )
        )
    }

    // -- Shared validation -----------------------------------------------------

    private fun splitList(value: String?): List<String> =
        value?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    private fun isWireGuardKey(value: String): Boolean {
        if (value.length != 44) return false
        return try {
            Base64.getDecoder().decode(value).size == 32
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun isIpLiteral(value: String): Boolean {
        if (value.contains(':')) {
            // IPv6 literal: hex groups and colons only, at least one colon pair or group.
            return value.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' } &&
                value.count { it == ':' } >= 2
        }
        val parts = value.split('.')
        return parts.size == 4 && parts.all {
            it.isNotEmpty() && it.all(Char::isDigit) &&
                (it.toIntOrNull() ?: -1) in 0..255 &&
                (it.length == 1 || !it.startsWith("0"))
        }
    }

    private fun isCidr(value: String): Boolean {
        val slash = value.lastIndexOf('/')
        if (slash <= 0) return false
        val address = value.substring(0, slash)
        val prefix = value.substring(slash + 1).toIntOrNull() ?: return false
        if (!isIpLiteral(address)) return false
        val maxPrefix = if (address.contains(':')) 128 else 32
        return prefix in 0..maxPrefix
    }

    /** host:port with optional [ipv6]; returns null on any malformation. */
    private fun parseHostPort(value: String): Pair<String, Int>? {
        if (value.contains("://") || value.any { it.isWhitespace() }) return null
        val host: String
        val portText: String
        if (value.startsWith("[")) {
            val close = value.indexOf(']')
            if (close <= 1 || close + 1 >= value.length || value[close + 1] != ':') return null
            host = value.substring(1, close)
            portText = value.substring(close + 2)
            if (!isIpLiteral(host) || !host.contains(':')) return null
        } else {
            val colon = value.lastIndexOf(':')
            if (colon <= 0) return null
            host = value.substring(0, colon)
            portText = value.substring(colon + 1)
            if (host.contains(':')) return null // bare IPv6 must be bracketed
            if (!isIpLiteral(host) && !isHostname(host)) return null
        }
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return host to port
    }

    private fun isHostname(value: String): Boolean {
        if (value.length > 253 || value.startsWith('.') || value.endsWith('.')) return false
        return value.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' } &&
                !label.startsWith('-') && !label.endsWith('-')
        }
    }

    private fun percentDecode(value: String): String? {
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%') {
                if (i + 2 >= value.length) return null
                val hex = value.substring(i + 1, i + 3)
                val decoded = hex.toIntOrNull(16) ?: return null
                bytes.add(decoded.toByte())
                i += 3
            } else {
                c.toString().toByteArray(Charsets.UTF_8).forEach { bytes.add(it) }
                i++
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}

/**
 * sing-box configuration for an imported exit, ready for libbox embedding.
 * One SOCKS inbound per exit with a fixed auth_user, route rule by
 * auth_user, final reject — the local router stays owner of epochs and
 * points its IMPORTED upstream at this inbound once the engine lands.
 */
object SingBoxConfig {

    fun build(exit: ImportedExit, inboundPort: Int, authUser: String, authPassword: String): String {
        require(inboundPort in 1..65535) { "inbound port out of range" }
        val outbound = when (exit) {
            is ImportedExit.WireGuard -> wireGuardEndpoint(exit)
            is ImportedExit.Socks5 -> socksOutbound(exit)
        }
        return """
        {
          "log": {"level": "warn"},
          "inbounds": [{
            "type": "socks", "tag": "imported-in",
            "listen": "127.0.0.1", "listen_port": $inboundPort,
            "users": [{"username": ${jsonString(authUser)}, "password": ${jsonString(authPassword)}}]
          }],
          "outbounds": [$outbound, {"type": "block", "tag": "block"}],
          "route": {
            "rules": [{"auth_user": [${jsonString(authUser)}], "outbound": "imported-out"}],
            "final": "block",
            "auto_detect_interface": false
          }
        }
        """.trimIndent()
    }

    private fun wireGuardEndpoint(exit: ImportedExit.WireGuard): String {
        val addresses = exit.addresses.joinToString(",") { jsonString(it) }
        val allowed = exit.allowedIps.joinToString(",") { jsonString(it) }
        val preshared = exit.presharedKey?.let {
            """, "pre_shared_key": ${jsonString(it)}"""
        } ?: ""
        val keepalive = exit.persistentKeepalive?.let {
            """, "persistent_keepalive_interval": $it"""
        } ?: ""
        val mtu = exit.mtu?.let { """, "mtu": $it""" } ?: ""
        return """
        {
          "type": "wireguard", "tag": "imported-out",
          "address": [$addresses],
          "private_key": ${jsonString(exit.privateKey)}$mtu,
          "peers": [{
            "address": ${jsonString(exit.endpointHost)},
            "port": ${exit.endpointPort},
            "public_key": ${jsonString(exit.peerPublicKey)}$preshared,
            "allowed_ips": [$allowed]$keepalive
          }]
        }
        """.trimIndent()
    }

    private fun socksOutbound(exit: ImportedExit.Socks5): String {
        val auth = if (exit.username != null) {
            """, "username": ${jsonString(exit.username)}, "password": ${jsonString(exit.password ?: "")}"""
        } else {
            ""
        }
        return """
        {
          "type": "socks", "tag": "imported-out", "version": "5",
          "server": ${jsonString(exit.host)}, "server_port": ${exit.port}$auth
        }
        """.trimIndent()
    }

    private fun jsonString(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c.code < 0x20) {
                    out.append("\\u%04x".format(c.code))
                } else {
                    out.append(c)
                }
            }
        }
        return out.append('"').toString()
    }
}
