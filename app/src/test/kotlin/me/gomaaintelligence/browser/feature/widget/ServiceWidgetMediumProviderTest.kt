package me.gomaaintelligence.browser.feature.widget

import me.gomaaintelligence.browser.core.model.AIService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ServiceWidgetMediumProviderTest {

    @Test
    fun testMediumActionConstants() {
        assertEquals("me.gomaaintelligence.browser.action.WIDGET_CLICK", ServiceWidgetMediumProvider.ACTION_WIDGET_CLICK)
        assertEquals("me.gomaaintelligence.browser.action.WIDGET_MIC", ServiceWidgetMediumProvider.ACTION_WIDGET_MIC)
        assertEquals("me.gomaaintelligence.browser.action.WIDGET_SEARCH", ServiceWidgetMediumProvider.ACTION_WIDGET_SEARCH)
        assertEquals("me.gomaaintelligence.browser.action.REFRESH_WIDGET", ServiceWidgetMediumProvider.ACTION_REFRESH_WIDGET)
        assertEquals("extra_service_id", ServiceWidgetMediumProvider.EXTRA_SERVICE_ID)
        assertEquals("extra_action", ServiceWidgetMediumProvider.EXTRA_ACTION)
    }

    @Test
    fun testMediumServiceWidgetDataIntegration() {
        val service = AIService(
            id = "claude",
            name = "Claude",
            url = "https://claude.ai",
            faviconUrl = "https://claude.ai/favicon.ico",
            widgetSessionId = "session_claude"
        )
        assertNotNull(service)
        assertEquals("claude", service.id)
        assertEquals("Claude", service.name)
        assertEquals("session_claude", service.widgetSessionId)
    }
}
