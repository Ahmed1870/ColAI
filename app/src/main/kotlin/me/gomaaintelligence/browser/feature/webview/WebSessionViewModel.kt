package me.gomaaintelligence.browser.feature.webview

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import me.gomaaintelligence.browser.core.database.AppDatabase
import me.gomaaintelligence.browser.core.data.DefaultServicesRepository
import me.gomaaintelligence.browser.core.engine.GeckoSessionPool
import me.gomaaintelligence.browser.core.model.AIService
import me.gomaaintelligence.browser.core.model.Session
import me.gomaaintelligence.browser.core.security.EncryptedStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.util.concurrent.ConcurrentHashMap
import me.gomaaintelligence.browser.core.engine.GeckoRuntimeManager
import me.gomaaintelligence.browser.core.engine.RouteController
import me.gomaaintelligence.browser.core.model.NavigationDecision
import me.gomaaintelligence.browser.core.model.RouteKind
import me.gomaaintelligence.browser.core.engine.UserAgentGenerator
import me.gomaaintelligence.browser.util.LinkDecision
import me.gomaaintelligence.browser.util.LinkPolicy
import me.gomaaintelligence.browser.core.engine.RouteGuardManager
import me.gomaaintelligence.browser.feature.tabs.KEY_ADVANCED_ROUTING
import me.gomaaintelligence.browser.feature.tabs.GOOGLE_URL
import me.gomaaintelligence.browser.feature.tabs.NEW_TAB_URL
import me.gomaaintelligence.browser.feature.tabs.isNewTabUrl
import me.gomaaintelligence.browser.feature.tabs.newTabPlan
import me.gomaaintelligence.browser.feature.tabs.TabMeta
import me.gomaaintelligence.browser.feature.tabs.TabPalette
import me.gomaaintelligence.browser.feature.tabs.autoTabName
import me.gomaaintelligence.browser.feature.tabs.blankTabName
import me.gomaaintelligence.browser.feature.tabs.serviceTabName
import me.gomaaintelligence.browser.feature.tabs.sortTabsRecentFirst
import me.gomaaintelligence.browser.feature.tabs.tabNavigationBlocked
import me.gomaaintelligence.browser.feature.tabs.tabTitleKey
import me.gomaaintelligence.browser.feature.tabs.tabUrlKey

private const val TAG = "WebSessionViewModel"

/**
 * Pure URL and restored-state validation helpers shared by [WebSessionViewModel] delegates.
 *
 * Uses [java.net.URI] so host extraction and cross-service contamination checks remain
 * deterministic in both Android runtime and JVM unit tests.
 */
internal object ServiceNavigationPolicy {
    private val URL_REGEX = Regex("https?://[^\\s\"'\\\\<>]+", RegexOption.IGNORE_CASE)

    private val FOREIGN_SERVICE_MARKERS = mapOf(
        "chatgpt" to listOf("chatgpt.com", "openai.com", "oaistatic.com", "oaiusercontent.com"),
        "claude" to listOf("claude.ai", "anthropic.com", "claudeusercontent.com"),
        "deepseek" to listOf("deepseek.com"),
        "grok" to listOf("grok.com", "x.ai"),
        "gemini" to listOf("gemini.google.com"),
        "perplexity" to listOf("perplexity.ai", "pplx.ai"),
        "meta" to listOf("meta.ai"),
        "lumo" to listOf("lumo.proton.me")
    )

    internal fun extractHost(urlString: String): String? {
        return try {
            val uri = java.net.URI(urlString.trim())
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            uri.host?.lowercase()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    internal fun extractPathAndQuery(urlString: String): Pair<String, String> {
        return try {
            val uri = java.net.URI(urlString.trim())
            Pair(uri.path?.lowercase().orEmpty(), uri.rawQuery?.lowercase().orEmpty())
        } catch (_: Exception) {
            Pair("", "")
        }
    }

    internal fun isAuthOrSsoUri(urlString: String, host: String): Boolean {
        val (path, query) = extractPathAndQuery(urlString)

        if (host == "google.com" || host.endsWith(".google.com") ||
            host == "googleapis.com" || host.endsWith(".googleapis.com") ||
            host == "gstatic.com" || host.endsWith(".gstatic.com") ||
            host == "googleusercontent.com" || host.endsWith(".googleusercontent.com") ||
            host == "youtube.com" || host.endsWith(".youtube.com")
        ) {
            if (host.startsWith("accounts.") || host.startsWith("oauth2.") || host.startsWith("myaccount.") ||
                host.startsWith("apis.") || host.startsWith("ssl.") ||
                path.contains("oauth") || path.contains("signin") || path.contains("servicelogin") ||
                path.contains("checkcookie") || path.contains("auth") || query.contains("oauth") ||
                query.contains("client_id") || query.contains("continue") || query.contains("redirect_uri")
            ) {
                return true
            }
        }

        if (query.contains("response_type=") || query.contains("client_id=") ||
            query.contains("redirect_uri=") || query.contains("code=") ||
            query.contains("state=") || query.contains("session_state=") ||
            path.contains("/oauth") || path.contains("/signin") || path.contains("/callback") ||
            path.contains("/sso") || path.contains("/login") || path.contains("/auth")
        ) {
            return true
        }

        val authDomains = listOf(
            "accounts.google.com",
            "myaccount.google.com",
            "apis.google.com",
            "oauth2.googleapis.com",
            "google.com",
            "appleid.apple.com",
            "idmsa.apple.com",
            "login.microsoftonline.com",
            "login.live.com",
            "account.live.com",
            "msftauth.net",
            "auth.anthropic.com",
            "api.workos.com",
            "auth.workos.com",
            "auth0.com",
            "auth0.openai.com",
            "auth.openai.com",
            "okta.com",
            "clerk.accounts.dev",
            "challenges.cloudflare.com",
            "arkoselabs.com",
            "hcaptcha.com",
            "recaptcha.net",
            "x.com",
            "twitter.com",
            "api.x.com",
            "api.twitter.com"
        )
        return authDomains.any { host == it || host.endsWith(".$it") }
    }

    internal fun isAllowedInContainer(service: AIService, urlString: String): Boolean {
        val host = extractHost(urlString) ?: return false
        val serviceHost = extractHost(service.url).orEmpty()

        if (serviceHost.isNotBlank() && (host == serviceHost || host.endsWith(".$serviceHost"))) {
            return true
        }

        val allowedHostsForService = when (service.id.lowercase()) {
            "chatgpt" -> listOf("chatgpt.com", "openai.com", "auth0.openai.com", "oaistatic.com", "oaiusercontent.com")
            "claude" -> listOf("claude.ai", "anthropic.com", "auth.anthropic.com", "claudeusercontent.com")
            "deepseek" -> listOf("deepseek.com")
            "grok" -> listOf("grok.com", "x.ai", "twitter.com", "x.com", "twimg.com")
            "gemini" -> listOf("gemini.google.com", "google.com", "googleusercontent.com", "gstatic.com")
            "perplexity" -> listOf("perplexity.ai", "pplx.ai")
            "meta" -> listOf(
                "meta.ai",
                "meta.com",
                "auth.meta.com",
                "fbcdn.net",
                "facebook.com",
                "l.facebook.com",
                "fbsbx.com",
                "instagram.com",
                "l.instagram.com",
                "threads.net",
                "threads.com",
                "messenger.com",
                "whatsapp.com"
            )
            "lumo" -> listOf("lumo.proton.me", "proton.me", "account.proton.me", "proton.ai")
            else -> emptyList()
        }

        if (allowedHostsForService.any { host == it || host.endsWith(".$it") }) {
            return true
        }

        return isAuthOrSsoUri(urlString, host)
    }

    /**
     * Rejects persisted [stateJson] if it contains a URL belonging to another canonical AI provider
     * (e.g., `chatgpt.com` accidentally saved into Claude's container state).
     */
    internal fun isSessionStateValidForService(service: AIService, stateJson: String?): Boolean {
        // Ahmed's browser (28 Dec 2026): a tab may open ANY site, so its
        // saved history is valid whatever hosts it visited. Isolation is
        // the tab's own contextId; the old cross-service rejection would
        // silently drop a tab's place after restart for visiting another
        // service's site in it.
        if (stateJson.isNullOrBlank()) return false
        return URL_REGEX.containsMatchIn(stateJson)
    }
}

/**
 * UI State for the GeckoView web session screen.
 */
data class WebUiState(
    val currentService: AIService? = null,
    val currentSession: Session? = null,
    val availableSessions: List<Session> = emptyList(),
    val allServices: List<AIService> = emptyList(),
    val currentUrl: String = "",
    val currentTitle: String = "",
    val progress: Float = 0f,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isSecure: Boolean = true,
    val activeThemeColor: Color? = null,
    val topBackgroundColor: Color? = null,
    val bottomBackgroundColor: Color? = null,
    val rawThemeColor: String? = null,
    val geckoSession: GeckoSession? = null,
    val popupGeckoSession: GeckoSession? = null,
    val isFirstPaintReady: Boolean = false,
    val hasPendingSharedFiles: Boolean = false,
    val pendingSharedFileCount: Int = 0,
    /** True while the fail-closed route gate defers navigation. */
    val routeBlocked: Boolean = false,
    /** Arabic, specific reason the route is not active yet (never silent). */
    val routeBlockedReasonAr: String? = null,
    /** Non-web link waiting for Ahmed's explicit «افتح خارجيًا» tap. */
    val externalLinkPrompt: LinkDecision.AskExternal? = null,
    /** Arabic in-app page failure with retry; never an external browser. */
    val pageErrorAr: String? = null,
    /** All open tabs (every service), recent first, for the overview. */
    val allTabs: List<Session> = emptyList(),
    /** Last known page title/url per tab id, for overview cards. */
    val tabMeta: Map<String, TabMeta> = emptyMap(),
    /** Advanced per-tab routing UI; off by default (direct product). */
    val advancedRoutingEnabled: Boolean = false
)

/**
 * Canonical default accent and surface colors for supported AI providers.
 */
object ServiceBrandColors {
    val CHATGPT = Color(0xFF10A37F)
    val CLAUDE = Color(0xFFD97706)
    val DEEPSEEK = Color(0xFF4D6BFE)
    val GROK = Color(0xFF2A2E39)
    val GEMINI = Color(0xFF4285F4)
    val PERPLEXITY = Color(0xFF20808D)
    val META = Color(0xFF0081FB)
    val LUMO = Color(0xFF6D4AFF)
    val DEFAULT_SURFACE = Color(0xFF0F1117)

    fun getBrandColor(serviceId: String): Color {
        return when (serviceId.lowercase()) {
            DefaultServicesRepository.ID_CHATGPT -> CHATGPT
            DefaultServicesRepository.ID_CLAUDE -> CLAUDE
            DefaultServicesRepository.ID_DEEPSEEK -> DEEPSEEK
            DefaultServicesRepository.ID_GROK -> GROK
            DefaultServicesRepository.ID_GEMINI -> GEMINI
            DefaultServicesRepository.ID_PERPLEXITY -> PERPLEXITY
            DefaultServicesRepository.ID_META -> META
            DefaultServicesRepository.ID_LUMO -> LUMO
            else -> DEFAULT_SURFACE
        }
    }

    fun getBrandSurfaceColor(serviceId: String, isDark: Boolean): Color {
        return if (isDark) {
            when (serviceId.lowercase()) {
                DefaultServicesRepository.ID_CHATGPT -> Color(0xFF212121)
                DefaultServicesRepository.ID_CLAUDE -> Color(0xFF262522)
                DefaultServicesRepository.ID_GEMINI -> Color(0xFF131314)
                DefaultServicesRepository.ID_DEEPSEEK -> Color(0xFF18191C)
                DefaultServicesRepository.ID_GROK -> Color(0xFF000000)
                DefaultServicesRepository.ID_PERPLEXITY -> Color(0xFF191A1A)
                DefaultServicesRepository.ID_META -> Color(0xFF14181F)
                DefaultServicesRepository.ID_LUMO -> Color(0xFF191627)
                else -> Color(0xFF111215)
            }
        } else {
            when (serviceId.lowercase()) {
                DefaultServicesRepository.ID_CLAUDE -> Color(0xFFFAF9F5)
                DefaultServicesRepository.ID_PERPLEXITY -> Color(0xFFF3F3EE)
                DefaultServicesRepository.ID_LUMO -> Color(0xFFF7F5FF)
                else -> Color(0xFFF4F1EA)
            }
        }
    }
}

/**
 * ViewModel managing active GeckoSession container, browser navigation delegates,
 * tab switching, and 120Hz real-time web theme color adaptation.
 */
class WebSessionViewModel(
    application: Application
) : AndroidViewModel(application) {

    private val database = AppDatabase.getDatabase(application)
    private val serviceDao = database.serviceDao()
    private val sessionDao = database.sessionDao()
    private val sessionPool = GeckoSessionPool.getInstance()

    val contentBlocker = GeckoContentBlocker()

    private val _uiState = MutableStateFlow(WebUiState())
    val uiState: StateFlow<WebUiState> = _uiState.asStateFlow()

    private var activeGeckoSession: GeckoSession? = null
    private var oauthPopupSession: GeckoSession? = null
    private var servicesObserverJob: kotlinx.coroutines.Job? = null
    private var initializeJob: kotlinx.coroutines.Job? = null
    private var activateJob: kotlinx.coroutines.Job? = null
    private val sessionUrls = java.util.Collections.synchronizedMap(mutableMapOf<String, String>())
    private val sessionTopBgColors = ConcurrentHashMap<String, Color>()
    private val sessionBottomBgColors = ConcurrentHashMap<String, Color>()
    private val themePorts = ConcurrentHashMap<String, WebExtension.Port>()

    private var pendingSharedText: String? = null
    private var pendingSharedFiles: List<Uri>? = null
    private var pendingInitialAction: String? = null

    /**
     * Binds navigation, content, progress, and history delegates specifically to [geckoSession]
     * for [service] and [session] so callbacks from a previously active tab can never write URLs,
     * history state, or external redirect checks onto another service.
     */
    private fun attachSessionDelegates(
        geckoSession: GeckoSession,
        service: AIService,
        session: Session
    ) {
        geckoSession.navigationDelegate = object : GeckoSession.NavigationDelegate {

            override fun onCanGoBack(target: GeckoSession, canGoBack: Boolean) {
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(canGoBack = canGoBack) }
                }
            }

            override fun onCanGoForward(target: GeckoSession, canGoForward: Boolean) {
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(canGoForward = canGoForward) }
                }
            }

            override fun onLocationChange(
                target: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url.isNullOrBlank()) return
                if (LinkPolicy.isWebUrl(url)) {
                    sessionUrls[session.id] = url
                    persistTabMeta(session.id, url = url)
                }
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(currentUrl = url) }
                    requestThemeProbe(session.id)
            refreshTabs()
                }
            }

            override fun onLoadRequest(
                target: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                when (val decision = LinkPolicy.classify(uri)) {
                    is LinkDecision.Internal -> {
                        if (decision.url != uri) {
                            // intent:// fallback / app-scheme web equivalent:
                            // load the web page here, same identity/container.
                            if (target === activeGeckoSession) {
                                navigateWhenAllowed(session) { target.loadUri(decision.url) }
                            }
                            return GeckoResult.fromValue(AllowOrDeny.DENY)
                        }
                        // Routed identity whose exit is not proven yet must
                        // not leak through an in-page click either.
                        if (LinkPolicy.isWebUrl(uri) &&
                            tabNavigationBlocked(session.routeKind, advancedRoutingEnabled()) &&
                            RouteController.navigationDecision(session) != NavigationDecision.ALLOW
                        ) {
                            if (target === activeGeckoSession) {
                                navigateWhenAllowed(session) { target.loadUri(uri) }
                            }
                            return GeckoResult.fromValue(AllowOrDeny.DENY)
                        }
                    }
                    is LinkDecision.AskExternal -> {
                        if (target === activeGeckoSession) {
                            _uiState.update { it.copy(externalLinkPrompt = decision) }
                        }
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    is LinkDecision.Blocked -> {
                        if (target === activeGeckoSession) {
                            _uiState.update { it.copy(pageErrorAr = decision.reasonAr) }
                        }
                        return GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                }
                if (target === activeGeckoSession &&
                    request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT
                ) {
                    val desiredUa = UserAgentGenerator.getOptimizedUserAgent(uri)
                    if (target.settings.userAgentOverride != desiredUa) {
                        target.settings.userAgentOverride = desiredUa
                    }
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(target: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (target !== activeGeckoSession) return null
                Log.i(TAG, "onNewSession requested with uri: $uri")

                val parsedUri = try { Uri.parse(uri) } catch (_: Exception) { null }
                val host = parsedUri?.host?.lowercase().orEmpty()

                val isAuth = (parsedUri != null && isAuthOrSsoUrl(parsedUri, host)) ||
                    uri.isBlank() || uri == "about:blank" ||
                    host.contains("accounts.google") || host.contains("appleid.apple") ||
                    host.contains("login.microsoftonline") || host.contains("x.com") ||
                    host.contains("twitter.com") || host.contains("auth.anthropic")

                if (isAuth) {
                    val currentContextId = resolveEffectiveContextId(session)
                    if (currentContextId != null) {
                        Log.i(TAG, "Creating child OAuth popup GeckoSession for container: $currentContextId, uri: $uri")
                        val popupSettings = GeckoSessionSettings.Builder()
                            .contextId(currentContextId)
                            .usePrivateMode(false)
                            .useTrackingProtection(false)
                            .displayMode(GeckoSessionSettings.DISPLAY_MODE_BROWSER)
                            .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                            .userAgentOverride(UserAgentGenerator.GOOGLE_AUTH_USER_AGENT)
                            .allowJavascript(true)
                            .build()

                        val popup = GeckoSession(popupSettings)
                        var isDismissed = false
                        var lastPopupUrl = uri

                        val safeDismissPopup: (Boolean) -> Unit = { reloadParent ->
                            if (!isDismissed) {
                                isDismissed = true
                                dismissOAuthPopup(reloadParent = reloadParent)
                            }
                        }

                        popup.contentDelegate = object : GeckoSession.ContentDelegate {
                            override fun onCloseRequest(targetSession: GeckoSession) {
                                Log.i(TAG, "OAuth popup onCloseRequest received (window.close). Dismissing popup.")
                                safeDismissPopup(false)

                                viewModelScope.launch(Dispatchers.Main) {
                                    kotlinx.coroutines.delay(1000)
                                    val currentParentUrl = _uiState.value.currentUrl.lowercase()
                                    if (currentParentUrl.contains("/login") || currentParentUrl.contains("/signin") || currentParentUrl.contains("/auth")) {
                                        Log.i(TAG, "Parent session still on login page ($currentParentUrl), refreshing to apply cookies")
                                        if (activeGeckoSession === geckoSession) {
                                            navigateWhenAllowed(session) {
                                                geckoSession.loadUri(service.url)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        popup.navigationDelegate = object : GeckoSession.NavigationDelegate {
                            override fun onLocationChange(
                                targetSession: GeckoSession,
                                newUrl: String?,
                                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                                hasUserGesture: Boolean
                            ) {
                                Log.d(TAG, "OAuth popup onLocationChange: $newUrl")
                                if (!newUrl.isNullOrBlank()) {
                                    lastPopupUrl = newUrl
                                }
                            }

                            override fun onLoadRequest(
                                targetSession: GeckoSession,
                                request: GeckoSession.NavigationDelegate.LoadRequest
                            ): GeckoResult<AllowOrDeny> {
                                return when (val d = LinkPolicy.classify(request.uri)) {
                                    is LinkDecision.Internal -> {
                                        if (d.url != request.uri) targetSession.loadUri(d.url)
                                        if (d.url != request.uri) {
                                            GeckoResult.fromValue(AllowOrDeny.DENY)
                                        } else {
                                            GeckoResult.fromValue(AllowOrDeny.ALLOW)
                                        }
                                    }
                                    is LinkDecision.AskExternal -> {
                                        _uiState.update { it.copy(externalLinkPrompt = d) }
                                        GeckoResult.fromValue(AllowOrDeny.DENY)
                                    }
                                    is LinkDecision.Blocked -> {
                                        _uiState.update { it.copy(pageErrorAr = d.reasonAr) }
                                        GeckoResult.fromValue(AllowOrDeny.DENY)
                                    }
                                }
                            }

                            override fun onNewSession(
                                targetSession: GeckoSession,
                                subUri: String
                            ): GeckoResult<GeckoSession>? {
                                Log.d(TAG, "OAuth popup requested sub-session: $subUri")
                                when (val d = LinkPolicy.classify(subUri)) {
                                    is LinkDecision.Internal -> targetSession.loadUri(d.url)
                                    is LinkDecision.AskExternal ->
                                        _uiState.update { it.copy(externalLinkPrompt = d) }
                                    is LinkDecision.Blocked ->
                                        _uiState.update { it.copy(pageErrorAr = d.reasonAr) }
                                }
                                return null
                            }
                        }

                        popup.progressDelegate = object : GeckoSession.ProgressDelegate {
                            override fun onPageStop(targetSession: GeckoSession, success: Boolean) {
                                if (!success) return
                                val parsed = try { Uri.parse(lastPopupUrl) } catch (_: Exception) { null }
                                val targetHost = parsed?.host?.lowercase().orEmpty()
                                val path = parsed?.path?.lowercase().orEmpty()
                                val query = parsed?.query?.lowercase().orEmpty()
                                val serviceHost = try { Uri.parse(service.url).host?.lowercase().orEmpty() } catch (_: Exception) { "" }

                                if (serviceHost.isNotBlank() && (targetHost == serviceHost || targetHost.endsWith(".$serviceHost"))) {
                                    val isAuthPath = path.contains("login") || path.contains("auth") ||
                                        path.contains("signin") || path.contains("oauth") ||
                                        path.contains("callback")
                                    val hasAuthParams = query.contains("code=") || query.contains("state=")

                                    if (!isAuthPath && !hasAuthParams && (path == "/" || path.isBlank() || path.contains("chat") || path.contains("new"))) {
                                        Log.i(TAG, "OAuth popup completed login destination ($lastPopupUrl). Syncing to main view.")
                                        safeDismissPopup(false)
                                        if (activeGeckoSession === geckoSession) {
                                            navigateWhenAllowed(session) {
                                                geckoSession.loadUri(service.url)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        try {
                            val delegate = GeckoPromptDelegateRegistry.createDelegate(getApplication())
                            popup.promptDelegate = delegate
                            popup.permissionDelegate = delegate
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not attach prompt delegate to popup", e)
                        }

                        oauthPopupSession = popup
                        _uiState.update { it.copy(popupGeckoSession = popup) }
                        return GeckoResult.fromValue(popup)
                    }
                }

                if (uri.isNotBlank() && uri != "about:blank") {
                    // target=_blank / window.open: same tab, same identity,
                    // same container. Never an external browser.
                    when (val d = LinkPolicy.classify(uri)) {
                        is LinkDecision.Internal ->
                            navigateWhenAllowed(session) { target.loadUri(d.url) }
                        is LinkDecision.AskExternal ->
                            _uiState.update { it.copy(externalLinkPrompt = d) }
                        is LinkDecision.Blocked ->
                            _uiState.update { it.copy(pageErrorAr = d.reasonAr) }
                    }
                }
                return null
            }
        }

        geckoSession.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(target: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    persistTabMeta(session.id, title = title)
                }
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(currentTitle = title.orEmpty()) }
                }
            }

            override fun onWebAppManifest(target: GeckoSession, manifest: JSONObject) {
                if (target !== activeGeckoSession) return
                val themeColor = manifest.optString("theme_color", "")
                if (themeColor.isNotBlank()) {
                    Log.d(TAG, "Web manifest theme color: $themeColor")
                    updateThemeColorFromString(themeColor)
                }
            }

            override fun onExternalResponse(target: GeckoSession, response: WebResponse) {
                Log.i(TAG, "GeckoSession onExternalResponse triggered: ${response.uri}")
                GeckoDownloadHandler.handleExternalResponse(getApplication(), response)
            }

            override fun onCloseRequest(target: GeckoSession) {
                Log.i(TAG, "GeckoSession onCloseRequest received; landing on blank start page.")
                navigateWhenAllowed(session) { target.loadUri(NEW_TAB_URL) }
            }

            override fun onKill(target: GeckoSession) {
                handleSessionProcessDied(target, "killed")
            }

            override fun onCrash(target: GeckoSession) {
                handleSessionProcessDied(target, "crashed")
            }

            override fun onFirstComposite(target: GeckoSession) {
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(isFirstPaintReady = true) }
                }
            }

            override fun onFirstContentfulPaint(target: GeckoSession) {
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(isFirstPaintReady = true) }
                }
            }

            override fun onPaintStatusReset(target: GeckoSession) {
                if (target === activeGeckoSession) {
                    _uiState.update { it.copy(isFirstPaintReady = false) }
                }
            }
        }

        geckoSession.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(target: GeckoSession, url: String) {
                if (LinkPolicy.isWebUrl(url)) {
                    sessionUrls[session.id] = url
                }
                if (target === activeGeckoSession) {
                    _uiState.update {
                        it.copy(
                            isLoading = true,
                            progress = 0.1f,
                            currentUrl = url
                        )
                    }
                }
            }

            override fun onPageStop(target: GeckoSession, success: Boolean) {
                if (target !== activeGeckoSession) return
                val url = _uiState.value.currentUrl
                if (success && LinkPolicy.isWebUrl(url)) {
                    sessionUrls[session.id] = url
                    val storage = EncryptedStorage.getInstance(getApplication())
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        progress = 1.0f,
                        isFirstPaintReady = if (success) true else it.isFirstPaintReady,
                        pageErrorAr = if (success) null else
                            "الصفحة لم تفتح داخل التاب. تحقق من الاتصال ثم أعد المحاولة."
                    )
                }
                requestThemeProbe(session.id)
                triggerPendingActions(target)
            }

            override fun onProgressChange(target: GeckoSession, progress: Int) {
                if (target !== activeGeckoSession) return
                val normalized = (progress / 100f).coerceIn(0f, 1f)
                val loading = progress < 100
                val current = _uiState.value
                if (loading == current.isLoading && kotlin.math.abs(normalized - current.progress) < 0.05f && progress < 100) {
                    return
                }
                _uiState.update {
                    it.copy(
                        progress = normalized,
                        isLoading = loading
                    )
                }
            }

            override fun onSecurityChange(
                target: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation
            ) {
                if (target === activeGeckoSession) {
                    _uiState.update {
                        it.copy(isSecure = securityInfo.isSecure)
                    }
                }
            }
        }

        geckoSession.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onHistoryStateChange(
                target: GeckoSession,
                historyList: GeckoSession.HistoryDelegate.HistoryList
            ) {
                if (target !== activeGeckoSession) return
                if (historyList is GeckoSession.SessionState) {
                    val stateStr = historyList.toString()
                    if (!ServiceNavigationPolicy.isSessionStateValidForService(service, stateStr)) {
                        Log.w(TAG, "Ignoring cross-service history state for ${service.id}/${session.id}")
                        return
                    }
                    // Save in an independent coroutine so navigation init is never cancelled.
                    viewModelScope.launch(Dispatchers.IO) {
                        EncryptedStorage.getInstance(getApplication()).saveSessionState(session.id, stateStr)
                    }
                }
            }
        }
    }

    private fun handleSessionProcessDied(deadSession: GeckoSession, reason: String) {
        Log.w(TAG, "GeckoSession content process $reason; evicting and recovering if active")
        sessionPool.evictDeadSession(deadSession)
        if (deadSession === oauthPopupSession) {
            dismissOAuthPopup(reloadParent = false)
            return
        }
        if (deadSession === activeGeckoSession) {
            val service = _uiState.value.currentService ?: return
            val session = _uiState.value.currentSession ?: return
            sessionUrls.remove(session.id)
            activeGeckoSession = null
            val targetUrl = _uiState.value.currentUrl
                .takeIf { LinkPolicy.isWebUrl(it) }
                ?: service.url
            activateSession(service, session, overrideUrl = targetUrl)
        }
    }

    private fun triggerPendingActions(session: GeckoSession) {
        pendingSharedText?.let { text ->
            injectSharedTextInternal(session, text)
            pendingSharedText = null
        }
        pendingSharedFiles?.let { uris ->
            injectSharedFilesInternal(session, uris)
            pendingSharedFiles = null
        }
        pendingInitialAction?.let { action ->
            executeInitialAction(session, action)
            pendingInitialAction = null
        }
    }

    init {
        val advanced = advancedRoutingEnabled()
        RouteGuardManager.setDirectMode(!advanced)
        _uiState.update { it.copy(advancedRoutingEnabled = advanced) }
        refreshTabs()
        loadServicesAndSessions()
        GeckoPromptDelegateRegistry.onFilesConsumedListener = {
            _uiState.update { it.copy(hasPendingSharedFiles = false, pendingSharedFileCount = 0) }
        }
    }

    /**
     * Dismisses active OAuth popup session and optionally reloads the parent session.
     */
    fun dismissOAuthPopup(reloadParent: Boolean = false) {
        viewModelScope.launch(Dispatchers.Main) {
            val popup = oauthPopupSession
            if (popup != null) {
                try {
                    popup.navigationDelegate = null
                    popup.contentDelegate = null
                    popup.progressDelegate = null
                    if (popup.isOpen) {
                        popup.close()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error closing OAuth popup session", e)
                }
                oauthPopupSession = null
                _uiState.update { it.copy(popupGeckoSession = null) }
            }
            if (reloadParent) {
                kotlinx.coroutines.delay(250)
                _uiState.value.currentSession?.let { identity ->
                    navigateWhenAllowed(identity) { activeGeckoSession?.reload() }
                }
            }
        }
    }

    private fun resolveEffectiveContextId(session: Session?): String? {
        if (session == null) return null
        val storage = EncryptedStorage.getInstance(getApplication())
        return storage.resolveEffectiveContextId(session)
    }

    /**
     * Initializes services and selects either the provided or default service.
     */
    fun initialize(
        serviceId: String? = null,
        sessionId: String? = null,
        targetUrl: String? = null,
        initialAction: String? = null,
        sharedText: String? = null,
        sharedFiles: List<Uri>? = null
    ) {
        if (initialAction != null) pendingInitialAction = initialAction
        if (!sharedText.isNullOrBlank()) pendingSharedText = sharedText
        if (!sharedFiles.isNullOrEmpty()) {
            pendingSharedFiles = sharedFiles
            GeckoPromptDelegateRegistry.setPendingUploadFiles(sharedFiles)
            _uiState.update { it.copy(hasPendingSharedFiles = true, pendingSharedFileCount = sharedFiles.size) }
        }

        val switchingTarget = serviceId != _uiState.value.currentService?.id ||
            (sessionId != null && sessionId != _uiState.value.currentSession?.id)
        if (switchingTarget) {
            activateJob?.cancel()
            val prior = activeGeckoSession
            activeGeckoSession = null
            _uiState.update {
                it.copy(
                    geckoSession = null,
                    popupGeckoSession = null,
                    currentUrl = "",
                    currentTitle = "",
                    isFirstPaintReady = false,
                    isLoading = true
                )
            }
            if (prior != null) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    prior.navigationDelegate = null
                    prior.progressDelegate = null
                    prior.historyDelegate = null
                    contentBlocker.detach(prior)
                    sessionPool.attachDeathWatcher(prior)
                }
            }
        }

        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.IO) {
            var services = serviceDao.getAllServicesList()
            if (services.isEmpty()) {
                DefaultServicesRepository.create(getApplication()).seedIfEmpty()
                services = serviceDao.getAllServicesList()
            }
            if (services.isEmpty()) return@launch

            val targetService = if (serviceId != null) {
                services.find { it.id == serviceId } ?: services.first()
            } else {
                services.first()
            }

            var sessions = sessionDao.getSessionsForServiceList(targetService.id)
            if (sessions.isEmpty()) {
                val newSession = Session(
                    id = java.util.UUID.randomUUID().toString(),
                    serviceId = targetService.id,
                    accountName = "Personal",
                    isDefault = true,
                    createdAt = System.currentTimeMillis()
                )
                sessionDao.insertSession(newSession)
                sessions = listOf(newSession)
            }

            val currentSession = _uiState.value.currentSession
            val targetSession = if (sessionId != null) {
                sessions.find { it.id == sessionId } ?: sessions.firstOrNull()
            } else if (targetService.widgetSessionId != null) {
                sessions.find { it.id == targetService.widgetSessionId } ?: sessions.find { it.isDefault } ?: sessions.firstOrNull()
            } else if (currentSession != null && currentSession.serviceId == targetService.id) {
                currentSession
            } else {
                sessions.find { it.isDefault } ?: sessions.firstOrNull()
            }

            _uiState.update {
                it.copy(
                    allServices = services,
                    currentService = targetService,
                    availableSessions = sessions,
                    currentSession = targetSession,
                    activeThemeColor = null,
                    topBackgroundColor = targetSession?.let { s -> sessionTopBgColors[s.id] },
                    bottomBackgroundColor = targetSession?.let { s -> sessionBottomBgColors[s.id] }
                )
            }

            if (targetSession != null) {
                activateSession(targetService, targetSession, overrideUrl = targetUrl)
            }
        }
    }

    private fun loadServicesAndSessions() {
        servicesObserverJob?.cancel()
        servicesObserverJob = viewModelScope.launch(Dispatchers.IO) {
            serviceDao.getAllServices().collect { services ->
                _uiState.update { it.copy(allServices = services) }
            }
        }
    }

    /**
     * Activates the given [session] in [GeckoSessionPool] and attaches delegates.
     */
    fun activateSession(service: AIService, session: Session, overrideUrl: String? = null) {
        activateJob?.cancel()
        activateJob = viewModelScope.launch(Dispatchers.Main) {
            val isExistingSession = sessionPool.hasSession(session.id)
            val prep = withContext(Dispatchers.IO) {
                val storage = EncryptedStorage.getInstance(getApplication())
                val effectiveContextId = storage.resolveEffectiveContextId(session)
                val sessions = sessionDao.getSessionsForServiceList(service.id)
                sessionDao.updateLastAccessed(session.id, System.currentTimeMillis())
                val restoredState = if (overrideUrl == null && !isExistingSession) {
                    storage.getSessionState(session.id)?.takeIf { saved ->
                        if (ServiceNavigationPolicy.isSessionStateValidForService(service, saved)) {
                            true
                        } else {
                            Log.w(TAG, "Discarding invalid/cross-service SessionState for ${service.id}/${session.id}")
                            storage.clearSessionState(session.id)
                            false
                        }
                    }?.let { saved ->
                        try {
                            GeckoSession.SessionState.fromString(saved)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse saved session state", e)
                            null
                        }
                    }
                } else {
                    null
                }
                Triple(effectiveContextId, sessions, restoredState)
            }
            val (effectiveContextId, sessions, restoredState) = prep

            // Keep death-watcher attached on prior pooled session so background process kills are detected
            activeGeckoSession?.let { prior ->
                prior.navigationDelegate = null
                prior.progressDelegate = null
                prior.historyDelegate = null
                contentBlocker.detach(prior)
                sessionPool.attachDeathWatcher(prior)
            }

            val recordedUrl = (sessionUrls[session.id]
                ?: EncryptedStorage.getInstance(getApplication())
                    .getString(tabUrlKey(session.id)))
                ?.takeIf { url -> LinkPolicy.isWebUrl(url) }
            // A tab with no recorded page is a blank new tab. It must
            // NEVER fall back to the birth service root (that made a new
            // tab reopen ChatGPT, the current tab's service).
            val initialUrl = overrideUrl ?: recordedUrl ?: NEW_TAB_URL
            val geckoSession = sessionPool.getOrCreateSession(
                sessionId = session.id,
                contextId = effectiveContextId,
                targetUrl = initialUrl
            )

            // Per-account content blocking (Item 6)
            // Keep tracking protection off to prevent breaking Claude telemetry/statsig and Google Login
            geckoSession.settings.useTrackingProtection = false

            // Attach per-service/session delegates bound strictly to this container
            attachSessionDelegates(geckoSession, service, session)
            contentBlocker.attach(geckoSession)
            attachThemeProbe(session.id, geckoSession)

            activeGeckoSession = geckoSession
            sessionPool.setActiveSession(session.id)

            if (sessionUrls[session.id] != null && recordedUrl == null) {
                sessionUrls.remove(session.id)
            }
            _uiState.update {
                it.copy(
                    currentService = service,
                    currentSession = session,
                    availableSessions = sessions,
                    currentUrl = overrideUrl ?: recordedUrl ?: NEW_TAB_URL,
                    activeThemeColor = it.activeThemeColor,
                    topBackgroundColor = sessionTopBgColors[session.id],
                    bottomBackgroundColor = sessionBottomBgColors[session.id],
                    geckoSession = geckoSession,
                    isFirstPaintReady = false
                )
            }
            requestThemeProbe(session.id)

            // Restore saved session state if this was a fresh load and no deep link override was provided (Item 5).
            // Every first navigation passes the fail-closed route gate: no
            // load is sent until fabric + guard + tab binding + acked epoch
            // prove this identity exits through its chosen route.
            navigateWhenAllowed(session) {
                if (overrideUrl != null) {
                    geckoSession.loadUri(overrideUrl)
                } else if (!isExistingSession) {
                    if (restoredState != null) {
                        geckoSession.restoreState(restoredState)
                        Log.i(TAG, "Restored GeckoSession state for container ${session.id}")
                    } else {
                        geckoSession.loadUri(initialUrl)
                    }
                } else {
                    // Blank pooled tab stays blank (native start page);
                    // never reload a service root into it.
                    if (recordedUrl.isNullOrBlank()) {
                        geckoSession.loadUri(NEW_TAB_URL)
                    }
                    triggerPendingActions(geckoSession)
                }
            }
        }
    }

    private fun attachThemeProbe(sessionId: String, geckoSession: GeckoSession) {
        GeckoRuntimeManager.withShieldExtension { extension ->
            val delegate = object : WebExtension.MessageDelegate {
                override fun onConnect(port: WebExtension.Port) {
                    themePorts[sessionId] = port
                    port.setDelegate(object : WebExtension.PortDelegate {
                        override fun onPortMessage(message: Any, port: WebExtension.Port) {
                            handleThemeProbeMessage(sessionId, message)
                        }

                        override fun onDisconnect(port: WebExtension.Port) {
                            themePorts.remove(sessionId, port)
                        }
                    })
                }

                override fun onMessage(
                    nativeApp: String,
                    message: Any,
                    sender: WebExtension.MessageSender
                ): GeckoResult<Any>? {
                    handleThemeProbeMessage(sessionId, message)
                    return null
                }
            }

            try {
                geckoSession.webExtensionController.setMessageDelegate(extension, delegate, "monzoma_theme")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to attach monzoma_theme delegate for sessionId=$sessionId", e)
            }
        }
    }

    private fun handleThemeProbeMessage(sessionId: String, raw: Any) {
        val json = when (raw) {
            is JSONObject -> raw
            is String -> try { JSONObject(raw) } catch (_: Exception) { null }
            else -> try { JSONObject(raw.toString()) } catch (_: Exception) { null }
        } ?: return

        if (json.optString("type") != "COLAI_PAGE_BG") return
        val topParsed = ThemeColorAdapter.parseWebColor(json.optString("topColor", ""))
        val bottomParsed = ThemeColorAdapter.parseWebColor(json.optString("bottomColor", ""))

        if (topParsed != null) sessionTopBgColors[sessionId] = topParsed
        if (bottomParsed != null) sessionBottomBgColors[sessionId] = bottomParsed

        if (_uiState.value.currentSession?.id == sessionId && (topParsed != null || bottomParsed != null)) {
            _uiState.update { state ->
                state.copy(
                    topBackgroundColor = topParsed ?: state.topBackgroundColor,
                    bottomBackgroundColor = bottomParsed ?: state.bottomBackgroundColor
                )
            }
        }
    }

    private fun requestThemeProbe(sessionId: String?) {
        val id = sessionId ?: return
        val port = themePorts[id] ?: return
        try {
            port.postMessage(JSONObject().apply { put("type", "COLAI_PROBE_THEME") })
        } catch (_: Exception) {
            themePorts.remove(id, port)
        }
    }

    /**
     * Updates active theme color from a raw web color string.
     */
    fun updateThemeColorFromString(rawColor: String?) {
        val parsed = ThemeColorAdapter.parseWebColor(rawColor)
        _uiState.update {
            it.copy(
                rawThemeColor = rawColor,
                activeThemeColor = parsed ?: it.activeThemeColor
            )
        }
    }

    /**
     * Updates active theme color directly.
     */
    fun updateThemeColor(color: Color?) {
        _uiState.update {
            it.copy(activeThemeColor = color)
        }
    }

    /**
     * Switches to another session within the active service.
     */
    /**
     * Fail-closed navigation gate: [action] runs only when the routing
     * fabric, Route Guard, tab binding and acked route epoch all prove this
     * identity's traffic will leave through its chosen exit. Otherwise the
     * navigation is deferred (never sent direct) and retried as the fabric
     * becomes ready; the UI shows the blocked state meanwhile.
     */
    private var routeWaitJob: kotlinx.coroutines.Job? = null

    /** Advanced routing setting; off = direct product, never gated. */
    fun advancedRoutingEnabled(): Boolean =
        EncryptedStorage.getInstance(getApplication())
            .getBoolean(KEY_ADVANCED_ROUTING, false)

    fun setAdvancedRoutingEnabled(enabled: Boolean) {
        EncryptedStorage.getInstance(getApplication())
            .putBoolean(KEY_ADVANCED_ROUTING, enabled)
        RouteGuardManager.setDirectMode(!enabled)
        _uiState.update {
            it.copy(
                advancedRoutingEnabled = enabled,
                routeBlocked = if (enabled) it.routeBlocked else false,
                routeBlockedReasonAr = if (enabled) it.routeBlockedReasonAr else null
            )
        }
        if (enabled) {
            _uiState.value.currentSession?.let { RouteController.prepareIdentity(it) }
        }
    }

    private fun navigateWhenAllowed(session: Session, action: () -> Unit) {
        // Direct tabs are never blocked: Ahmed runs his own external VPN.
        // Only an explicitly routed tab with advanced routing on waits
        // for the fail-closed route proof.
        if (!tabNavigationBlocked(session.routeKind, advancedRoutingEnabled())) {
            _uiState.update { it.copy(routeBlocked = false, routeBlockedReasonAr = null) }
            action()
            return
        }
        RouteController.prepareIdentity(session)
        if (RouteController.navigationDecision(session) == NavigationDecision.ALLOW) {
            _uiState.update { it.copy(routeBlocked = false, routeBlockedReasonAr = null) }
            action()
            return
        }
        // Routed identity not proven yet: defer, never direct, and say
        // exactly which link of the chain is missing, live.
        _uiState.update {
            it.copy(
                routeBlocked = true,
                isLoading = true,
                routeBlockedReasonAr = RouteController.diagnoseAr(session)
            )
        }
        routeWaitJob?.cancel()
        routeWaitJob = viewModelScope.launch(Dispatchers.Main) {
            val deadline = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < deadline) {
                if (_uiState.value.currentSession?.id != session.id) return@launch
                RouteController.prepareIdentity(session)
                if (RouteController.navigationDecision(session) == NavigationDecision.ALLOW) {
                    _uiState.update {
                        it.copy(routeBlocked = false, routeBlockedReasonAr = null)
                    }
                    action()
                    return@launch
                }
                _uiState.update {
                    it.copy(routeBlockedReasonAr = RouteController.diagnoseAr(session))
                }
                kotlinx.coroutines.delay(500)
            }
            _uiState.update {
                it.copy(
                    routeBlocked = true,
                    isLoading = false,
                    routeBlockedReasonAr = RouteController.diagnoseAr(session) +
                        " — اضغط «إعادة المحاولة»"
                )
            }
            Log.e(TAG, "Route gate still blocked for ${session.id}; navigation not sent direct")
        }
    }

    /** Ahmed's explicit retry: re-prepare the route and reload in place. */
    fun retryRoute() {
        val session = _uiState.value.currentSession ?: return
        _uiState.update { it.copy(pageErrorAr = null) }
        RouteController.retryIdentity(session)
        val url = _uiState.value.currentUrl.takeIf { LinkPolicy.isWebUrl(it) }
        navigateWhenAllowed(session) {
            if (url != null) activeGeckoSession?.loadUri(url)
            else activeGeckoSession?.reload()
        }
    }

    fun dismissExternalLinkPrompt() {
        _uiState.update { it.copy(externalLinkPrompt = null) }
    }

    /**
     * The ONLY external handoff in the browser, reached solely from
     * Ahmed's explicit «افتح خارجيًا» tap on the in-app prompt.
     */
    fun openExternalLinkExplicitly() {
        val prompt = _uiState.value.externalLinkPrompt ?: return
        _uiState.update { it.copy(externalLinkPrompt = null) }
        try {
            // EXPLICIT-EXTERNAL-OK: user tapped «افتح خارجيًا» in-app.
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(prompt.url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            _uiState.update {
                it.copy(pageErrorAr = "لا يوجد تطبيق على الجهاز يفتح هذا الرابط")
            }
        }
    }

    fun dismissPageError() {
        _uiState.update { it.copy(pageErrorAr = null) }
    }

    /**
     * Switches the active identity's exit country while standing on its
     * page: epoch+1 in DB/router/extension, then reload the same page in
     * the same container. Other identities are untouched.
     */
    fun switchRoute(kind: RouteKind, country: String?) {
        val session = _uiState.value.currentSession ?: return
        viewModelScope.launch(Dispatchers.Main) {
            val updated = RouteController.switchRoute(session, kind, country, sessionDao)
            _uiState.update {
                it.copy(
                    currentSession = updated,
                    availableSessions = it.availableSessions.map { s ->
                        if (s.id == updated.id) updated else s
                    }
                )
            }
            val gecko = activeGeckoSession ?: return@launch
            val url = _uiState.value.currentUrl.takeIf { it.startsWith("http") }
            navigateWhenAllowed(updated) {
                if (url != null) gecko.loadUri(url) else gecko.reload()
            }
        }
    }

    fun switchSession(session: Session) {
        val currentService = _uiState.value.currentService ?: return
        activateSession(currentService, session)
    }

    /**
     * Switches to a different AI service, activating its default session.
     */
    fun switchService(service: AIService) {
        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.IO) {
            val sessions = sessionDao.getSessionsForServiceList(service.id)
            val defaultSession = sessions.find { it.isDefault } ?: sessions.firstOrNull()
            if (defaultSession != null) {
                activateSession(service, defaultSession)
            }
        }
    }

    /**
     * Retrieves the currently active [GeckoSession] for the container view.
     */
    fun getActiveGeckoSession(): GeckoSession? = activeGeckoSession

    fun goBack() {
        val session = _uiState.value.currentSession ?: return
        navigateWhenAllowed(session) { activeGeckoSession?.goBack() }
    }

    fun goForward() {
        val session = _uiState.value.currentSession ?: return
        navigateWhenAllowed(session) { activeGeckoSession?.goForward() }
    }

    fun reload() {
        val session = activeGeckoSession
        val service = _uiState.value.currentService
        val currentSession = _uiState.value.currentSession
        if (session == null || !session.isOpen || sessionPool.isSessionDead(session)) {
            if (service != null && currentSession != null) {
                sessionUrls.remove(currentSession.id)
                val targetUrl = _uiState.value.currentUrl
                    .takeIf { LinkPolicy.isWebUrl(it) }
                    ?: service.url
                activateSession(service, currentSession, overrideUrl = targetUrl)
            }
            return
        }
        val identity = currentSession ?: return
        _uiState.update { it.copy(pageErrorAr = null) }
        if (isNewTabUrl(_uiState.value.currentUrl)) {
            navigateWhenAllowed(identity) {
                session.loadUri(GOOGLE_URL)
                _uiState.update { it.copy(currentUrl = GOOGLE_URL) }
            }
        } else {
            navigateWhenAllowed(identity) { session.reload() }
        }
    }

    fun loadUrl(url: String) {
        val session = _uiState.value.currentSession ?: return
        when (val d = LinkPolicy.classify(LinkPolicy.normalizeAddress(url))) {
            is LinkDecision.Internal -> navigateWhenAllowed(session) {
                activeGeckoSession?.loadUri(d.url)
                _uiState.update { it.copy(currentUrl = d.url, pageErrorAr = null) }
            }
            is LinkDecision.AskExternal ->
                _uiState.update { it.copy(externalLinkPrompt = d) }
            is LinkDecision.Blocked ->
                _uiState.update { it.copy(pageErrorAr = d.reasonAr) }
        }
    }

    fun stop() {
        activeGeckoSession?.stop()
    }

    /**
     * Injects shared text from other apps straight into the chat prompt (Item 4).
     */
    fun injectSharedText(text: String?) {
        if (text.isNullOrBlank()) return
        pendingSharedText = text
        val session = activeGeckoSession
        if (session != null && !_uiState.value.isLoading) {
            injectSharedTextInternal(session, text)
            pendingSharedText = null
        }
    }

    private fun injectSharedTextInternal(session: GeckoSession, text: String) {
        try {
            val quoted = JSONObject.quote(text)
            val js = """
                (function() {
                    let attempts = 0;
                    const interval = setInterval(() => {
                        attempts++;
                        try {
                            const textToInsert = $quoted;
                            const input = document.querySelector(
                                '#prompt-textarea, ' +
                                'textarea[data-testid="prompt-textarea"], ' +
                                'div[contenteditable="true"].ProseMirror, ' +
                                'div[contenteditable="true"], ' +
                                '.ql-editor, ' +
                                '[role="textbox"], ' +
                                'textarea, ' +
                                'input[type="text"]'
                            );
                            if (input) {
                                clearInterval(interval);
                                if (input.tagName.toLowerCase() === 'textarea' || input.tagName.toLowerCase() === 'input') {
                                    input.value = (input.value ? input.value + '\n' : '') + textToInsert;
                                    input.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
                                    input.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
                                } else {
                                    input.textContent = (input.textContent ? input.textContent + '\n' : '') + textToInsert;
                                    input.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
                                }
                            } else if (attempts >= 35) {
                                clearInterval(interval);
                            }
                        } catch (e) {
                            console.error('ColAI: Failed to inject shared text', e);
                        }
                    }, 400);
                })();
            """.trimIndent()
            session.loadUri("javascript:$js")
        } catch (e: Exception) {
            Log.e(TAG, "Error injecting shared text into GeckoSession", e)
        }
    }

    /**
     * Clears any pending shared files and dismisses the attachment banner.
     */
    fun clearPendingSharedFiles() {
        pendingSharedFiles = null
        GeckoPromptDelegateRegistry.consumePendingUploadFiles()
        _uiState.update { it.copy(hasPendingSharedFiles = false, pendingSharedFileCount = 0) }
    }

    /**
     * Injects shared images/files directly into the chat prompt or file input.
     */
    fun injectSharedFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        pendingSharedFiles = uris
        GeckoPromptDelegateRegistry.setPendingUploadFiles(uris)
        _uiState.update { it.copy(hasPendingSharedFiles = true, pendingSharedFileCount = uris.size) }
        val session = activeGeckoSession
        if (session != null && !_uiState.value.isLoading) {
            injectSharedFilesInternal(session, uris)
            pendingSharedFiles = null
        }
    }

    private fun injectSharedFilesInternal(session: GeckoSession, uris: List<Uri>) {
        if (uris.isEmpty()) return

        // Register files so that GeckoPromptDelegate auto-confirms when the file prompt opens
        GeckoPromptDelegateRegistry.setPendingUploadFiles(uris)
        _uiState.update { it.copy(hasPendingSharedFiles = true, pendingSharedFileCount = uris.size) }

        // Attempt triggering the provider's file picker button via DOM
        val js = """
            (function() {
                var attempts = 0;
                var interval = setInterval(function() {
                    attempts++;
                    try {
                        var btn = document.querySelector(
                            'button[data-testid="upload-button"], ' +
                            'button[data-testid="attach-button"], ' +
                            'button[data-testid*="attach" i], ' +
                            'button[data-testid*="file-upload" i], ' +
                            'button[aria-label*="attach" i], ' +
                            'button[aria-label*="upload" i], ' +
                            'button[aria-label*="add file" i], ' +
                            'button[aria-label*="add image" i], ' +
                            'button[aria-label*="image" i], ' +
                            'button[aria-label*="Attach" i], ' +
                            'label[for*="file" i], ' +
                            'button[class*="attach" i], ' +
                            'button[class*="upload" i]'
                        );
                        if (btn) {
                            clearInterval(interval);
                            btn.click();
                        } else if (attempts >= 25) {
                            clearInterval(interval);
                        }
                    } catch(e) {
                        clearInterval(interval);
                    }
                }, 400);
            })();
        """.trimIndent()

        try {
            if (session.isOpen) {
                session.loadUri("javascript:$js")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error injecting attach click into GeckoSession", e)
        }
    }

    /**
     * Sets an initial quick action ("mic" or "input") to trigger as soon as the session mounts.
     */
    fun setInitialAction(action: String?) {
        pendingInitialAction = action
        val session = activeGeckoSession
        if (action != null && session != null && !_uiState.value.isLoading) {
            executeInitialAction(session, action)
            pendingInitialAction = null
        }
    }

    private fun executeInitialAction(session: GeckoSession, action: String) {
        val js = when (action) {
            "mic" -> """
                (function() {
                    let retries = 0;
                    const interval = setInterval(() => {
                        retries++;
                        const micBtn = document.querySelector(
                            'button[data-testid="composer-speech-button"], ' +
                            'button[data-testid="voice-mode-button"], ' +
                            'button[data-testid*="mic" i], ' +
                            'button[data-testid*="speech" i], ' +
                            'button[aria-label*="voice" i], ' +
                            'button[aria-label*="mic" i], ' +
                            'button[aria-label*="speech" i], ' +
                            'button[aria-label*="dictat" i], ' +
                            'button[aria-label*="record" i], ' +
                            'button[aria-label*="microphone" i], ' +
                            'button[title*="voice" i], ' +
                            'button[title*="mic" i], ' +
                            '[role="button"][aria-label*="mic" i], ' +
                            '[role="button"][aria-label*="voice" i], ' +
                            '.mic-button'
                        );
                        if (micBtn) {
                            clearInterval(interval);
                            try {
                                micBtn.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
                                ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'].forEach(evtType => {
                                    const evt = new MouseEvent(evtType, { bubbles: true, cancelable: true, view: window });
                                    micBtn.dispatchEvent(evt);
                                });
                                if (typeof micBtn.click === 'function') {
                                    micBtn.click();
                                }
                            } catch(e) {
                                console.error('ColAI: Mic click failed', e);
                            }
                        } else if (retries >= 35) {
                            clearInterval(interval);
                        }
                    }, 400);
                })();
            """.trimIndent()

            // "input" deliberately does nothing: keyboard only on Ahmed's own tap.
            "input" -> return
            else -> return
        }

        try {
            if (session.isOpen) {
                session.loadUri("javascript:$js")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing initial action $action", e)
        }
    }


    // -----------------------------------------------------------------
    // Chrome-like tabs (Ahmed, 28 Dec 2026): a tab is a Session with its
    // own contextId. Switching reuses the pooled GeckoSession, so place,
    // typed text and login survive; after restart the saved Gecko state
    // restores the tab. Closing archives (data survives, reopenable from
    // الهويات); permanent delete is explicit.
    // -----------------------------------------------------------------

    private fun persistTabMeta(sessionId: String, title: String? = null, url: String? = null) {
        val storage = EncryptedStorage.getInstance(getApplication())
        if (!title.isNullOrBlank()) storage.putString(tabTitleKey(sessionId), title)
        if (!url.isNullOrBlank()) storage.putString(tabUrlKey(sessionId), url)
        _uiState.update { state ->
            val old = state.tabMeta[sessionId] ?: TabMeta()
            state.copy(
                tabMeta = state.tabMeta + (sessionId to old.copy(
                    title = title?.takeIf { it.isNotBlank() } ?: old.title,
                    url = url?.takeIf { it.isNotBlank() } ?: old.url
                ))
            )
        }
    }

    /** Reloads the overview list: every open tab, recent first. */
    fun refreshTabs() {
        viewModelScope.launch(Dispatchers.IO) {
            val storage = EncryptedStorage.getInstance(getApplication())
            val tabs = sortTabsRecentFirst(
                sessionDao.getAllSessionsList().filter { !it.isArchived },
                lastAccessed = { it.lastAccessed },
                createdAt = { it.createdAt }
            )
            val meta = tabs.associate { tab ->
                tab.id to TabMeta(
                    title = storage.getString(tabTitleKey(tab.id)).orEmpty(),
                    url = sessionUrls[tab.id]
                        ?: storage.getString(tabUrlKey(tab.id)).orEmpty()
                )
            }
            _uiState.update { it.copy(allTabs = tabs, tabMeta = meta) }
        }
    }

    /**
     * New isolated tab in one tap. The UI switches to a blank start page
     * synchronously — before any DB/Gecko work — so Ahmed can never see
     * the previous tab's page presented as the new tab. Fresh UUID =
     * fresh contextId; no URL, state, or container is inherited.
     */
    fun createTab() {
        val state = _uiState.value
        val service = state.currentService ?: state.allServices.firstOrNull() ?: return
        createBlankTab(service)
    }

    /** Blank isolated tab born under [service]; returns the new tab id. */
    fun createBlankTab(
        service: me.gomaaintelligence.browser.core.model.AIService
    ): String = openFreshTab(
        service, NEW_TAB_URL,
        blankTabName(_uiState.value.allTabs.map { it.accountName })
    )

    /**
     * Home icon tap (Ahmed, 28 Dec 2026): every tap opens the service
     * site in a brand-new isolated tab — fresh UUID/contextId, direct
     * route — even when tabs for the same service already exist. It
     * never switches to or reuses an existing tab/session. Returns the
     * new tab id.
     */
    fun openServiceInNewTab(
        service: me.gomaaintelligence.browser.core.model.AIService
    ): String = openFreshTab(
        service, service.url,
        serviceTabName(service.name, _uiState.value.allTabs.map { it.accountName })
    )

    private fun openFreshTab(
        service: me.gomaaintelligence.browser.core.model.AIService,
        startUrl: String,
        tabName: String
    ): String {
        val state = _uiState.value
        val plan = newTabPlan(
            existingNames = state.allTabs.map { it.accountName },
            existingCount = state.allTabs.size
        )
        val newTab = Session(
            id = java.util.UUID.randomUUID().toString(),
            serviceId = service.id,
            accountName = tabName,
            isDefault = false,
            customColors = plan.colorHex,
            routeKind = "DIRECT",
            routeCountry = null,
            createdAt = System.currentTimeMillis(),
            lastAccessed = System.currentTimeMillis()
        )
        // Detach the previous tab's delegates; its pooled session and
        // isolated data stay untouched in the background.
        activeGeckoSession?.let { prior ->
            prior.navigationDelegate = null
            prior.progressDelegate = null
            prior.historyDelegate = null
            contentBlocker.detach(prior)
            sessionPool.attachDeathWatcher(prior)
        }
        activeGeckoSession = null
        activateJob?.cancel()
        _uiState.update {
            it.copy(
                currentService = service,
                currentSession = newTab,
                geckoSession = null,
                popupGeckoSession = null,
                currentUrl = startUrl,
                currentTitle = "",
                canGoBack = false,
                canGoForward = false,
                isLoading = false,
                progress = 0f,
                isFirstPaintReady = true,
                pageErrorAr = null,
                routeBlocked = false,
                routeBlockedReasonAr = null,
                allTabs = listOf(newTab) + it.allTabs.filterNot { t -> t.id == newTab.id },
                tabMeta = it.tabMeta + (newTab.id to TabMeta())
            )
        }
        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.IO) {
            sessionDao.insertSession(newTab)
            refreshTabs()
            // overrideUrl forces the start load and skips state restore.
            activateSession(service, newTab, overrideUrl = startUrl)
        }
        return newTab.id
    }

    /** Instant switch to any tab, whatever service it was born under. */
    fun switchTab(tab: Session) {
        if (tab.id == _uiState.value.currentSession?.id) return
        viewModelScope.launch(Dispatchers.IO) {
            val service = serviceDao.getServiceByIdSync(tab.serviceId)
                ?: _uiState.value.allServices.find { it.id == tab.serviceId }
                ?: return@launch
            activateSession(service, tab)
        }
    }

    /**
     * Close = archive + close its Gecko session. The isolated account
     * data survives (Chrome closing a tab does not log you out); the tab
     * can be reopened from الهويات. Closing the last tab opens a fresh
     * one, like Chrome.
     */
    fun closeTab(tab: Session) {
        viewModelScope.launch(Dispatchers.Main) {
            sessionPool.closeSession(tab.id)
            themePorts.remove(tab.id)?.let { runCatching { it.disconnect() } }
            val remaining = withContext(Dispatchers.IO) {
                sessionDao.setArchived(tab.id, true)
                sortTabsRecentFirst(
                    sessionDao.getAllSessionsList().filter { !it.isArchived },
                    lastAccessed = { it.lastAccessed },
                    createdAt = { it.createdAt }
                )
            }
            _uiState.update { it.copy(allTabs = remaining) }
            if (_uiState.value.currentSession?.id == tab.id) {
                val next = remaining.firstOrNull()
                if (next != null) {
                    switchTab(next)
                } else {
                    createTab()
                }
            }
        }
    }

    fun renameTab(tab: Session, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = tab.copy(accountName = name.trim())
            sessionDao.updateSession(updated)
            _uiState.update { state ->
                state.copy(
                    currentSession = if (state.currentSession?.id == tab.id) updated
                    else state.currentSession,
                    allTabs = state.allTabs.map { if (it.id == tab.id) updated else it },
                    availableSessions = state.availableSessions.map {
                        if (it.id == tab.id) updated else it
                    }
                )
            }
        }
    }

    fun recolorTab(tab: Session, colorHex: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val symbol = me.gomaaintelligence.browser.feature.identities
                .IdentityAppearance.fromSession(tab).avatarSymbol
            val encoded = if (symbol.isNullOrBlank()) colorHex else "$colorHex|$symbol"
            val updated = tab.copy(customColors = encoded)
            sessionDao.updateSession(updated)
            _uiState.update { state ->
                state.copy(
                    currentSession = if (state.currentSession?.id == tab.id) updated
                    else state.currentSession,
                    allTabs = state.allTabs.map { if (it.id == tab.id) updated else it }
                )
            }
        }
    }

    // No goHome() here on purpose: the bottom-bar home button returns
    // to the icons home screen (MainActivity), never loads a start
    // page inside the current tab (Ahmed, 28 Dec 2026).

    fun createSession(accountName: String) {
        val service = _uiState.value.currentService ?: return
        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.IO) {
            val newSession = Session(
                id = java.util.UUID.randomUUID().toString(),
                serviceId = service.id,
                accountName = accountName,
                isDefault = false,
                createdAt = System.currentTimeMillis()
            )
            sessionDao.insertSession(newSession)
            val sessions = sessionDao.getSessionsForServiceList(service.id)
            _uiState.update { it.copy(availableSessions = sessions) }
            activateSession(service, newSession)
        }
    }

    /**
     * Clears cookies, cache, and local storage for this container session without affecting other accounts (Item 2).
     */
    fun clearSessionData(session: Session) {
        val service = _uiState.value.currentService ?: return
        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.Main) {
            val storage = EncryptedStorage.getInstance(getApplication())
            val effectiveContextId = resolveEffectiveContextId(session) ?: session.id
            sessionUrls.remove(session.id)
            sessionTopBgColors.remove(session.id)
            sessionBottomBgColors.remove(session.id)
            themePorts.remove(session.id)
            sessionPool.closeSession(session.id)
            sessionPool.clearContainerStorage(effectiveContextId)
            withContext(Dispatchers.IO) {
                storage.clearSessionState(session.id)
            }
            if (_uiState.value.currentSession?.id == session.id) {
                activateSession(service, session)
            }
        }
    }

    /**
     * Toggles tracking protection / content blocking for a specific container account (Item 6).
     */
    fun toggleContentBlocking(session: Session, enabled: Boolean) {
        val storage = EncryptedStorage.getInstance(getApplication())
        storage.setSessionContentBlockingEnabled(session.id, enabled)
        if (_uiState.value.currentSession?.id == session.id) {
            activeGeckoSession?.settings?.useTrackingProtection = enabled
        }
    }

    /**
     * Fully deletes a container account including all persistent contextId storage (Item 2).
     */
    fun deleteSession(session: Session) {
        val service = _uiState.value.currentService ?: return
        initializeJob?.cancel()
        initializeJob = viewModelScope.launch(Dispatchers.Main) {
            val storage = EncryptedStorage.getInstance(getApplication())
            val effectiveContextId = resolveEffectiveContextId(session) ?: session.id
            sessionUrls.remove(session.id)
            sessionTopBgColors.remove(session.id)
            sessionBottomBgColors.remove(session.id)
            themePorts.remove(session.id)
            sessionPool.closeSession(session.id)
            sessionPool.clearContainerStorage(effectiveContextId)
            val remaining = withContext(Dispatchers.IO) {
                storage.clearSessionState(session.id)
                storage.setSessionPin(session.id, null)
                sessionDao.deleteSession(session)
                sessionDao.getSessionsForServiceList(service.id)
            }
            _uiState.update { it.copy(availableSessions = remaining) }
            refreshTabs()
            if (_uiState.value.currentSession?.id == session.id) {
                val next = remaining.firstOrNull()
                if (next != null) activateSession(service, next) else createTab()
            }
        }
    }

    private fun isLoginLandingUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/login") ||
            lower.contains("/signin") ||
            lower.contains("/sign_in") ||
            lower.contains("/auth") ||
            lower.contains("/oauth") ||
            lower.contains("accounts.google.") ||
            lower.contains("login.microsoftonline.") ||
            lower.contains("login.live.") ||
            lower.contains("appleid.apple.")
    }

    private fun isAuthOrSsoUrl(uri: Uri, host: String): Boolean {
        return ServiceNavigationPolicy.isAuthOrSsoUri(uri.toString(), host)
    }

    override fun onCleared() {
        super.onCleared()
        activeGeckoSession?.let {
            it.navigationDelegate = null
            it.contentDelegate = null
            it.progressDelegate = null
            it.historyDelegate = null
            contentBlocker.detach(it)
        }
        themePorts.values.forEach { port ->
            try {
                port.disconnect()
            } catch (_: Exception) {}
        }
        themePorts.clear()
        oauthPopupSession?.let { popup ->
            try {
                popup.navigationDelegate = null
                popup.contentDelegate = null
                if (popup.isOpen) {
                    popup.close()
                }
            } catch (_: Exception) {}
            oauthPopupSession = null
        }
    }
}
