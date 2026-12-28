package me.gomaaintelligence.browser.feature.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chrome-like tabs: ordering, naming, colours, direct-never-blocked gate. */
class TabModelTest {

    @Test
    fun recentFirstOrderingWithStableTieBreak() {
        data class T(val id: String, val accessed: Long, val created: Long)
        val tabs = listOf(
            T("old", accessed = 10, created = 1),
            T("newest", accessed = 30, created = 3),
            T("tie-newer-created", accessed = 20, created = 5),
            T("tie-older-created", accessed = 20, created = 2)
        )
        val sorted = sortTabsRecentFirst(tabs, { it.accessed }, { it.created })
        assertEquals(
            listOf("newest", "tie-newer-created", "tie-older-created", "old"),
            sorted.map { it.id }
        )
    }

    @Test
    fun autoNamesNeverCollide() {
        assertEquals("تاب 1", autoTabName(emptyList()))
        assertEquals("تاب 3", autoTabName(listOf("تاب 1", "تاب 2", "شغل")))
        assertEquals("تاب 2", autoTabName(listOf("تاب 1", "تاب 3")))
    }

    @Test
    fun paletteCyclesSafely() {
        assertEquals(TabPalette.colors.first(), TabPalette.colorForIndex(0))
        assertEquals(
            TabPalette.colors.first(),
            TabPalette.colorForIndex(TabPalette.colors.size)
        )
        assertEquals(TabPalette.colors.last(), TabPalette.colorForIndex(-1))
    }

    @Test
    fun hostExtraction() {
        assertEquals("claude.ai", hostOf("https://claude.ai/new?x=1"))
        assertEquals("example.com", hostOf("http://www.example.com:8080/a"))
        assertEquals("", hostOf("about:blank"))
        assertEquals("", hostOf(null))
        assertEquals("", hostOf("not a url"))
    }

    @Test
    fun cardTitleFallsBackTitleThenHostThenTabName() {
        assertEquals("عنوان", TabMeta("عنوان", "https://a.com/").displayTitle("تاب 1"))
        assertEquals("a.com", TabMeta("", "https://www.a.com/x").displayTitle("تاب 1"))
        assertEquals("تاب 1", TabMeta("", "").displayTitle("تاب 1"))
    }

    @Test
    fun directTabsAreNeverBlocked() {
        // Advanced off (default product): nothing blocks, ever.
        assertFalse(tabNavigationBlocked("DIRECT", advancedRoutingEnabled = false))
        assertFalse(tabNavigationBlocked("TOR", advancedRoutingEnabled = false))
        assertFalse(tabNavigationBlocked("IMPORTED", advancedRoutingEnabled = false))
        assertFalse(tabNavigationBlocked(null, advancedRoutingEnabled = false))
        // Advanced on: only explicitly routed tabs wait for proof.
        assertFalse(tabNavigationBlocked("DIRECT", advancedRoutingEnabled = true))
        assertFalse(tabNavigationBlocked("direct", advancedRoutingEnabled = true))
        assertTrue(tabNavigationBlocked("TOR", advancedRoutingEnabled = true))
        assertTrue(tabNavigationBlocked("IMPORTED", advancedRoutingEnabled = true))
    }
}
