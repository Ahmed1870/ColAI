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

/**
 * A brand-new tab is genuinely blank. The native start page (Google search
 * + shortcuts) renders over about:blank; it never inherits the current
 * tab's URL, service root, Gecko state, or container.
 */
const val NEW_TAB_URL = "about:blank"
const val GOOGLE_URL = "https://www.google.com/"

fun isNewTabUrl(url: String?): Boolean =
    url.isNullOrBlank() || url.equals(NEW_TAB_URL, ignoreCase = true)

/** Address-bar label: readable host only, never a clipped full URL. */
fun displayAddress(url: String?): String =
    if (isNewTabUrl(url)) "" else hostOf(url).ifBlank { url.orEmpty() }

/** Pure plan for a fresh tab: new name/colour and a blank start, always. */
data class NewTabPlan(val name: String, val colorHex: String, val url: String = NEW_TAB_URL)

fun newTabPlan(existingNames: Collection<String>, existingCount: Int): NewTabPlan =
    NewTabPlan(
        name = autoTabName(existingNames),
        colorHex = TabPalette.colorForIndex(existingCount)
    )

/** Persisted per-tab page meta keys (EncryptedStorage, no schema change). */
fun tabTitleKey(sessionId: String): String = "tab_title_$sessionId"
fun tabUrlKey(sessionId: String): String = "tab_url_$sessionId"

/** Last known page of one tab, for the overview card. */
data class TabMeta(
    val title: String = "",
    val url: String = ""
) {
    val host: String get() = hostOf(url)

    /**
     * Card headline: page title, else host, else the tab's own name.
     * A stored "title" that is really a raw URL never shows as-is
     * (Ahmed's screenshot: a full google.com/search?q=… on the card).
     */
    fun displayTitle(tabName: String): String {
        val clean = title.trim()
        return when {
            clean.isBlank() -> host.ifBlank { tabName }
            clean.startsWith("http://", ignoreCase = true) ||
                clean.startsWith("https://", ignoreCase = true) ->
                host.ifBlank { hostOf(clean).ifBlank { tabName } }
            else -> clean
        }
    }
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
 * Meaningful auto names (Ahmed, 28 Dec 2026: no random «تاب 3»):
 * a tab born from a home icon is named after its site («Claude»,
 * then «Claude 2»…); a blank tab is «تاب جديد» («تاب جديد 2»…).
 */
fun serviceTabName(serviceName: String, existingNames: Collection<String>): String =
    numberedName(serviceName.trim().ifBlank { "تاب جديد" }, existingNames)

fun blankTabName(existingNames: Collection<String>): String =
    numberedName("تاب جديد", existingNames)

private fun numberedName(base: String, existingNames: Collection<String>): String {
    val taken = existingNames.map { it.trim() }.toSet()
    if (base !in taken) return base
    var n = 2
    while ("$base $n" in taken) n++
    return "$base $n"
}

/** Arabic tab-count label for home cards: تاب واحد / تابان / ٣ تابات. */
fun tabsCountLabel(count: Int): String = when {
    count <= 0 -> ""
    count == 1 -> "تاب واحد"
    count == 2 -> "تابان"
    count in 3..10 -> "$count تابات"
    else -> "$count تابًا"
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
