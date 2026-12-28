package me.gomaaintelligence.browser.feature.webview

import me.gomaaintelligence.browser.core.model.AIService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ahmed's browser (28 Dec 2026): a tab may open ANY site, so its saved
 * history is valid whatever hosts it visited; isolation is the tab's own
 * contextId. Only blank/URL-less state is rejected.
 */
class ServiceNavigationPolicyTest {

    private val chatgpt = AIService(id = "chatgpt", name = "ChatGPT", url = "https://chatgpt.com", faviconUrl = "https://chatgpt.com/favicon.ico")
    private val claude = AIService(id = "claude", name = "Claude", url = "https://claude.ai", faviconUrl = "https://claude.ai/favicon.ico")
    private val perplexity = AIService(id = "perplexity", name = "Perplexity", url = "https://www.perplexity.ai", faviconUrl = "https://www.perplexity.ai/favicon.ico")
    private val meta = AIService(id = "meta", name = "Meta AI", url = "https://www.meta.ai/", faviconUrl = "https://www.meta.ai/favicon.ico")

    @Test
    fun testAnySiteStateIsValidInAnyTab() {
        val chatgptState = """{"entries":[{"uri":"https://chatgpt.com/c/123","title":"ChatGPT"}]}"""
        val perplexityState = """{"entries":[{"uri":"https://www.perplexity.ai/search/foo","title":"Perplexity"}]}"""

        // A tab born under Claude that visited ChatGPT keeps its place
        // after restart; same for Meta AI visiting Perplexity.
        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(chatgpt, chatgptState))
        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(claude, chatgptState))
        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(perplexity, perplexityState))
        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(meta, perplexityState))

        // Blank or URL-less state is still rejected.
        assertFalse(ServiceNavigationPolicy.isSessionStateValidForService(claude, null))
        assertFalse(ServiceNavigationPolicy.isSessionStateValidForService(claude, ""))
        assertFalse(ServiceNavigationPolicy.isSessionStateValidForService(claude, "{}"))
    }

    @Test
    fun testAcceptsMatchingServiceAndSsoSessionState() {
        val claudeWithGoogleSso = """
            {"entries":[
                {"uri":"https://claude.ai/login","title":"Claude"},
                {"uri":"https://accounts.google.com/o/oauth2/auth","title":"Sign in"},
                {"uri":"https://claude.ai/new","title":"Claude"}
            ]}
        """.trimIndent()
        val metaWithFbSso = """
            {"entries":[
                {"uri":"https://www.meta.ai/","title":"Meta AI"},
                {"uri":"https://www.facebook.com/login.php","title":"Facebook"}
            ]}
        """.trimIndent()

        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(claude, claudeWithGoogleSso))
        assertTrue(ServiceNavigationPolicy.isSessionStateValidForService(meta, metaWithFbSso))
    }

    @Test
    fun testContainerUrlAllowancePreventsForeignServiceLeak() {
        assertTrue(ServiceNavigationPolicy.isAllowedInContainer(claude, "https://claude.ai/new"))
        assertTrue(ServiceNavigationPolicy.isAllowedInContainer(claude, "https://accounts.google.com/v3/signin"))
        assertFalse(ServiceNavigationPolicy.isAllowedInContainer(claude, "https://chatgpt.com/"))

        assertTrue(ServiceNavigationPolicy.isAllowedInContainer(meta, "https://www.meta.ai/"))
        assertTrue(ServiceNavigationPolicy.isAllowedInContainer(meta, "https://auth.meta.com/login"))
        assertFalse(ServiceNavigationPolicy.isAllowedInContainer(meta, "https://www.perplexity.ai/"))
    }
}
