package me.gomaaintelligence.browser.util

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Single decision point for every navigation the browser is asked to make.
 *
 * Ahmed's rule (28 Dec 2026): any site opens inside the same identity/tab,
 * never in an external browser, and nothing leaves the app automatically.
 *
 * - http/https (and about:/data:/blob: page-internal) always load internally
 *   in the same container, whatever the host. There is no per-service
 *   allowlist anymore; that allowlist was the bug that handed off-service
 *   links to Chrome via ACTION_VIEW.
 * - intent:// is decoded: the browser_fallback_url wins, otherwise an
 *   http/https scheme extra reconstructs the web URL. Both open internally.
 * - Known app schemes with a real web equivalent (whatsapp, market,
 *   instagram, fb, tg, twitter, youtube...) open that web page internally.
 * - Non-web schemes (tel/mailto/sms/geo/unknown app schemes) never leave
 *   silently: the UI shows an Arabic prompt and only Ahmed's explicit
 *   «افتح خارجيًا» tap may hand them to Android.
 * - file:/content:/android-app: and friends are blocked with a reason.
 *
 * Pure JVM (no Android Uri) so the whole matrix is unit-tested locally.
 */
sealed interface LinkDecision {
    /** Load [url] inside the same identity/container. */
    data class Internal(val url: String) : LinkDecision

    /** Non-web link: ask Ahmed first; [url] may only open on his tap. */
    data class AskExternal(val url: String, val scheme: String, val labelAr: String) : LinkDecision

    /** Refuse with an Arabic reason shown in-app. */
    data class Blocked(val url: String, val reasonAr: String) : LinkDecision
}

object LinkPolicy {

    private val SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")

    /** Schemes that are part of normal page operation and stay internal. */
    private val INTERNAL_SCHEMES = setOf("http", "https", "about", "data", "blob", "javascript")

    /** Schemes that must never be handed anywhere from a web page. */
    private val BLOCKED_SCHEMES = setOf(
        "file", "content", "android-app", "view-source", "chrome", "resource",
        "moz-extension", "wyciwyg", "jar", "filesystem"
    )

    private val EXTERNAL_LABELS_AR = mapOf(
        "tel" to "رابط مكالمة هاتفية",
        "mailto" to "رابط بريد إلكتروني",
        "sms" to "رابط رسالة نصية",
        "smsto" to "رابط رسالة نصية",
        "geo" to "رابط موقع على الخريطة",
        "bitcoin" to "رابط دفع",
        "upi" to "رابط دفع"
    )

    fun classify(rawUrl: String?): LinkDecision {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return LinkDecision.Blocked(url, "رابط فارغ")
        val scheme = SCHEME_REGEX.find(url)?.groupValues?.get(1)?.lowercase()
            ?: return LinkDecision.Internal(normalizeAddress(url))

        return when {
            scheme in INTERNAL_SCHEMES -> LinkDecision.Internal(url)
            scheme == "intent" -> classifyIntent(url)
            scheme in BLOCKED_SCHEMES -> LinkDecision.Blocked(
                url, "هذا النوع من الروابط ($scheme) محظور داخل المتصفح"
            )
            else -> webEquivalent(scheme, url)?.let { LinkDecision.Internal(it) }
                ?: LinkDecision.AskExternal(
                    url = url,
                    scheme = scheme,
                    labelAr = EXTERNAL_LABELS_AR[scheme] ?: "رابط تطبيق خارجي ($scheme)"
                )
        }
    }

    /**
     * intent://host/path#Intent;scheme=https;package=...;
     * S.browser_fallback_url=<url-encoded>;end
     * Fallback first; else reconstruct scheme://host/path?query when the
     * declared scheme is http/https; else ask (never auto-open the app).
     */
    internal fun classifyIntent(url: String): LinkDecision {
        val fragment = url.substringAfter("#Intent;", "")
        val extras = fragment.split(';')
            .mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null else part.substring(0, eq) to part.substring(eq + 1)
            }
            .toMap()

        val fallback = extras["S.browser_fallback_url"]?.let { decode(it) }
        if (!fallback.isNullOrBlank()) {
            val fbScheme = SCHEME_REGEX.find(fallback)?.groupValues?.get(1)?.lowercase()
            if (fbScheme == "http" || fbScheme == "https") {
                return LinkDecision.Internal(fallback)
            }
        }

        val declaredScheme = extras["scheme"]?.lowercase()
        if (declaredScheme == "http" || declaredScheme == "https") {
            val rest = url.removePrefix("intent://").substringBefore("#Intent;")
            if (rest.isNotBlank()) return LinkDecision.Internal("$declaredScheme://$rest")
        }

        return LinkDecision.AskExternal(url, "intent", "رابط تطبيق خارجي")
    }

    /** Real web equivalent for known app schemes, or null. */
    internal fun webEquivalent(scheme: String, url: String): String? {
        val rest = url.substringAfter("://", url.substringAfter(':', ""))
        return when (scheme) {
            "whatsapp" -> {
                // whatsapp://send?phone=2010...&text=... -> https://wa.me/2010...?text=...
                val phone = queryParam(url, "phone")?.filter { it.isDigit() }
                val text = queryParam(url, "text")
                when {
                    !phone.isNullOrBlank() ->
                        "https://wa.me/$phone" + (text?.let { "?text=${encode(it)}" } ?: "")
                    rest.isNotBlank() -> "https://wa.me/$rest"
                    else -> "https://web.whatsapp.com/"
                }
            }
            "market" -> queryParam(url, "id")?.let {
                "https://play.google.com/store/apps/details?id=${encode(it)}"
            } ?: "https://play.google.com/store"
            "itms-apps", "itms-appss" -> "https://apps.apple.com/"
            "instagram" -> "https://www.instagram.com/" +
                rest.removePrefix("user?username=").trim('/')
                    .takeUnless { it == "app" }.orEmpty()
            "fb", "fb-messenger", "fb-story", "fb-reels" -> "https://www.facebook.com/"
            "threads", "barcelona" -> "https://www.threads.net/"
            "tg" -> rest.removePrefix("resolve?domain=").let {
                if (it.isNotBlank() && !it.contains('?')) "https://t.me/$it"
                else "https://web.telegram.org/"
            }
            "twitter" -> "https://x.com/" + rest.removePrefix("user?screen_name=").trim('/')
            "youtube", "vnd.youtube" -> "https://www.youtube.com/" + rest.trim('/')
            "spotify" -> "https://open.spotify.com/" + rest.replace(':', '/').trim('/')
            else -> null
        }
    }

    /**
     * Address-bar input: full URL stays, bare host gets https://, anything
     * else becomes a web search inside the same identity.
     */
    fun normalizeAddress(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) return text
        val scheme = SCHEME_REGEX.find(text)?.groupValues?.get(1)?.lowercase()
        if (scheme == "http" || scheme == "https") return text
        val looksLikeHost = !text.contains(' ') &&
            (text.contains('.') || text.startsWith("localhost")) &&
            text.substringBefore('/').contains('.')
        return if (looksLikeHost) "https://$text"
        else "https://www.google.com/search?q=${encode(text)}"
    }

    fun isWebUrl(url: String?): Boolean {
        val scheme = url?.trim()?.let { SCHEME_REGEX.find(it)?.groupValues?.get(1)?.lowercase() }
        return scheme == "http" || scheme == "https"
    }

    private fun queryParam(url: String, name: String): String? {
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        return query.split('&').firstNotNullOfOrNull { part ->
            val eq = part.indexOf('=')
            if (eq > 0 && part.substring(0, eq) == name) decode(part.substring(eq + 1)) else null
        }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
