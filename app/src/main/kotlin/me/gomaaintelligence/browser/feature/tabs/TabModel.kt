package me.gomaaintelligence.browser.feature.tabs

/**
 * Pure tab model for Ahmed's Chrome-like browser (28 Dec 2026):
 * normal tabs, each fully isolated (its own Gecko contextId), switched
 * instantly, recent first. No proxy in the product face: direct by
 * default, Ahmed runs his own external VPN. Advanced per-tab routing
 * stays behind [KEY_ADVANCED_ROUTING], off by default.
 *
 * Pure JVM (no Android, no Room) so the whole matrix is unit-tested
 * locally. A tab IS a Session row; this file only carries the tab
 * presentation/ordering rules.
 */

/** EncryptedStorage key: advanced per-tab country routing UI. Default off. */
const val KEY_ADVANCED_ROUTING = "advanced_routing_enabled"

/** Where a brand-new tab and the home button land. */
const val NEW_TAB_URL = "https://www.google.com/"

/** Persisted per-tab page meta keys (EncryptedStorage, no schema change). */
fun tabTitleKey(sessionId: String): String = "tab_title_$sessionId"
fun tabUrlKey(sessionId: String): String = "tab_url_$sessionId"

/** Last known page of one tab, for the overview card. */
data class TabMeta(
    val title: String = "",
    val url: String = ""
) {
    val host: String get() = hostOf(url)

    /** Card headline: page title, else host, else the tab's own name. */
    fun displayTitle(tabName: String): String =
        title.trim().ifBlank { host.ifBlank { tabName } }
}

/** Host of an http/https URL without www., or "" when unparsable. */
fun hostOf(url: String?): String {
    val text = url?.trim().orEmpty()
    val afterScheme = when {
        text.startsWith("https://", ignoreCase = true) -> text.substring(8)
        text.startsWith("http://", ignoreCase = true) -> text.substring(7)
        else -> return ""
    }
    val host = afterScheme.substringBefore('/').substringBefore('?')
        .substringBefore('#').substringAfter('@').substringBefore(':')
        .trim().lowercase()
    return host.removePrefix("www.")
}

/**
 * Tab colours, auto-assigned in creation order and editable later.
 * Same curated palette as identities (AA on white text).
 */
object TabPalette {
    val colors: List<String> = listOf(
        "#0F766E", "#1D4ED8", "#6D28D9", "#B91C1C", "#C2410C",
        "#A16207", "#15803D", "#0E7490", "#BE185D", "#374151"
    )

    fun colorForIndex(index: Int): String =
        colors[((index % colors.size) + colors.size) % colors.size]
}

/** Auto tab name: «تاب ١» style numbering from 1, never reused blindly. */
fun autoTabName(existingNames: Collection<String>): String {
    val taken = existingNames.map { it.trim() }.toSet()
    var n = 1
    while ("تاب $n" in taken) n++
    return "تاب $n"
}

/**
 * Overview order: most recently used first (Chrome's recent-first grid),
 * ties broken by creation time so the order is stable.
 */
fun <T> sortTabsRecentFirst(
    tabs: List<T>,
    lastAccessed: (T) -> Long,
    createdAt: (T) -> Long
): List<T> = tabs.sortedWith(
    compareByDescending<T> { lastAccessed(it) }.thenByDescending { createdAt(it) }
)

/**
 * The one navigation-gate rule after Ahmed's simplification:
 * direct tabs are NEVER blocked (his external VPN is the exit);
 * only an explicitly routed tab with advanced routing enabled waits
 * for the fail-closed route proof. Anything else would re-break
 * «يفتح أي موقع» behind a proxy he no longer wants in the face.
 */
fun tabNavigationBlocked(routeKind: String?, advancedRoutingEnabled: Boolean): Boolean =
    advancedRoutingEnabled && !routeKind.isNullOrBlank() &&
        !routeKind.equals("DIRECT", ignoreCase = true)
