package me.gomaaintelligence.browser.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPolicyTest {

    private fun internal(url: String): String =
        (LinkPolicy.classify(url) as LinkDecision.Internal).url

    @Test
    fun `any http or https site opens internally whatever the host`() {
        assertEquals("https://example.com/a?b=1", internal("https://example.com/a?b=1"))
        assertEquals("http://news.site/x", internal("http://news.site/x"))
        assertEquals("https://chatgpt.com/", internal("https://chatgpt.com/"))
        assertEquals("about:blank", internal("about:blank"))
    }

    @Test
    fun `intent with fallback opens the fallback internally`() {
        val url = "intent://scan/#Intent;scheme=zxing;package=com.google.zxing;" +
            "S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fscan;end"
        assertEquals("https://example.com/scan", internal(url))
    }

    @Test
    fun `intent with https scheme reconstructs the web url`() {
        val url = "intent://www.youtube.com/watch?v=abc#Intent;scheme=https;" +
            "package=com.google.android.youtube;end"
        assertEquals("https://www.youtube.com/watch?v=abc", internal(url))
    }

    @Test
    fun `intent without web fallback asks instead of auto-opening the app`() {
        val d = LinkPolicy.classify("intent://pay#Intent;scheme=upi;package=com.pay;end")
        assertTrue(d is LinkDecision.AskExternal)
    }

    @Test
    fun `app schemes with web equivalents open internally`() {
        assertEquals(
            "https://wa.me/201012345678?text=hello%20there",
            internal("whatsapp://send?phone=201012345678&text=hello%20there")
        )
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.example.app",
            internal("market://details?id=com.example.app")
        )
        assertEquals("https://www.instagram.com/", internal("instagram://app"))
        assertEquals("https://www.facebook.com/", internal("fb://feed"))
        assertEquals("https://t.me/monzoma", internal("tg://resolve?domain=monzoma"))
    }

    @Test
    fun `non-web schemes ask first and never leave silently`() {
        for (url in listOf(
            "tel:+201012345678", "mailto:a@b.com", "sms:1234",
            "geo:30.0,31.0", "someapp://open/1"
        )) {
            assertTrue(url, LinkPolicy.classify(url) is LinkDecision.AskExternal)
        }
    }

    @Test
    fun `dangerous schemes are blocked with a reason`() {
        for (url in listOf("file:///etc/passwd", "content://x/y", "view-source:https://a.b")) {
            val d = LinkPolicy.classify(url)
            assertTrue(url, d is LinkDecision.Blocked)
            assertTrue((d as LinkDecision.Blocked).reasonAr.isNotBlank())
        }
    }

    @Test
    fun `address bar normalization`() {
        assertEquals("https://example.com", LinkPolicy.normalizeAddress("example.com"))
        assertEquals("https://a.b/c", LinkPolicy.normalizeAddress("a.b/c"))
        assertEquals("https://x.com/", LinkPolicy.normalizeAddress("https://x.com/"))
        assertTrue(
            LinkPolicy.normalizeAddress("أخبار اليوم")
                .startsWith("https://www.google.com/search?q=")
        )
    }
}
