package me.gomaaintelligence.browser.core.engine

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import java.util.UUID

/**
 * Owns the built-in Route Guard WebExtension (assets/extensions/route-guard).
 *
 * The extension is the only per-request routing point GeckoView offers:
 * proxy.onRequest reads a synchronous tabId -> identity -> route map that this
 * manager feeds over native messaging. The app cannot know a GeckoSession's
 * tabId, so the extension learns tabId -> identityId from tab.cookieStoreId
 * (firefox-container-<contextId>) and reports every binding back here.
 *
 * Fail-closed contract: [isReady] stays false until the extension is
 * registered AND its native port has connected and acknowledged `hello`.
 * Callers must not navigate routed identities while [isReady] is false.
 * Registration failure is surfaced through [isReady]/[lastError], never
 * swallowed into silent direct browsing.
 */
object RouteGuardManager {
    private const val TAG = "RouteGuardManager"
    private const val EXTENSION_ID = "route-guard@monzoma.local"
    private const val NATIVE_APP = "monzoma_route_guard"

    private val bootId: String = UUID.randomUUID().toString()

    @Volatile
    private var extension: WebExtension? = null

    @Volatile
    private var port: WebExtension.Port? = null

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** identityId -> tabId bindings reported by the extension. */
    private val _boundTabs = MutableStateFlow<Map<String, Int>>(emptyMap())
    val boundTabs: StateFlow<Map<String, Int>> = _boundTabs.asStateFlow()

    /**
     * identityId -> epoch the extension has acknowledged via its `ack` reply
     * to setIdentityRoute. Navigation is allowed only when this equals the
     * identity's current route epoch (see RouteGate); a sent-but-unacked
     * route is not proof the extension will route the next request.
     */
    private val _pushedEpochs = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pushedEpochs: StateFlow<Map<String, Long>> = _pushedEpochs.asStateFlow()

    private var registering = false

    /**
     * Ahmed's simplification: direct is the product (his external VPN is
     * the exit), so direct mode defaults ON and the extension passes
     * requests untouched. Only explicit advanced routing turns it off;
     * routed navigation then stays gated until routes are acked.
     */
    @Volatile
    var directMode: Boolean = true
        private set

    fun setDirectMode(enabled: Boolean) {
        directMode = enabled
        send(JSONObject().put("type", "setDirectMode").put("enabled", enabled))
    }

    @Volatile
    private var runtimeRef: GeckoRuntime? = null

    @Volatile
    private var lastRegisterAttemptMs: Long = 0L

    @Synchronized
    fun ensureRegistered(runtime: GeckoRuntime) {
        runtimeRef = runtime
        if (extension != null || registering) return
        registering = true
        lastRegisterAttemptMs = System.currentTimeMillis()
        try {
            runtime.webExtensionController.ensureBuiltIn(
                "resource://android/assets/extensions/route-guard/",
                EXTENSION_ID
            ).accept(
                { ext ->
                    synchronized(this) {
                        registering = false
                        extension = ext
                    }
                    if (ext == null) {
                        _lastError.value = "Route Guard extension returned null"
                        Log.e(TAG, "Route Guard registration returned null; routed navigation stays blocked")
                    } else {
                        Log.i(TAG, "Route Guard WebExtension registered; waiting for native port")
                        attachBackgroundDelegate(ext)
                    }
                },
                { err ->
                    synchronized(this) { registering = false }
                    _lastError.value = "Route Guard registration failed: ${err?.message}"
                    Log.e(TAG, "Route Guard registration failed; routed navigation stays blocked", err)
                }
            )
        } catch (e: Exception) {
            synchronized(this) { registering = false }
            _lastError.value = "Route Guard registration threw: ${e.message}"
            Log.e(TAG, "Route Guard registration threw; routed navigation stays blocked", e)
        }
    }

    /**
     * Registration used to be attempted exactly once at runtime init; a
     * single failure left the proxy dead for the whole process with no
     * recovery. Callers on the navigation path retry (throttled) here.
     */
    fun retryRegistrationIfNeeded() {
        if (_isReady.value || extension != null || registering) return
        if (System.currentTimeMillis() - lastRegisterAttemptMs < 5_000) return
        runtimeRef?.let { ensureRegistered(it) }
    }

    private fun attachBackgroundDelegate(ext: WebExtension) {
        val delegate = object : WebExtension.MessageDelegate {
            override fun onConnect(newPort: WebExtension.Port) {
                port = newPort
                newPort.setDelegate(object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        handleExtensionMessage(message)
                    }

                    override fun onDisconnect(port: WebExtension.Port) {
                        if (this@RouteGuardManager.port === port) {
                            this@RouteGuardManager.port = null
                            _isReady.value = false
                            _pushedEpochs.value = emptyMap()
                            _lastError.value = "Route Guard native port disconnected"
                            Log.e(TAG, "Route Guard port disconnected; routed navigation blocked")
                        }
                    }
                })
                send(JSONObject().put("type", "hello").put("bootId", bootId))
                send(
                    JSONObject().put("type", "setDirectMode")
                        .put("enabled", directMode)
                )
            }

            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                handleExtensionMessage(message)
                return null
            }
        }
        try {
            ext.setMessageDelegate(delegate, NATIVE_APP)
        } catch (e: Exception) {
            _lastError.value = "Route Guard delegate attach failed: ${e.message}"
            Log.e(TAG, "Route Guard delegate attach failed; routed navigation stays blocked", e)
        }
    }

    private fun handleExtensionMessage(raw: Any) {
        val json = when (raw) {
            is JSONObject -> raw
            is String -> try { JSONObject(raw) } catch (_: Exception) { null }
            else -> try { JSONObject(raw.toString()) } catch (_: Exception) { null }
        } ?: return
        when (json.optString("type")) {
            "ready" -> {
                // A fresh extension boot starts with an empty route map;
                // routes must be re-pushed and re-acked before navigation.
                _pushedEpochs.value = emptyMap()
                _isReady.value = true
                _lastError.value = null
                Log.i(TAG, "Route Guard ready (bootId=$bootId)")
            }
            "tabBound" -> {
                val identityId = json.optString("identityId")
                val tabId = json.optInt("tabId", -1)
                if (identityId.isNotBlank() && tabId >= 0) {
                    _boundTabs.value = _boundTabs.value + (identityId to tabId)
                }
            }
            "ack" -> {
                val reply = json.optJSONObject("reply")
                when (json.optString("inReplyTo")) {
                    "hello" -> {
                        // The extension's own ready post can race the port
                        // delegate attach; the hello ack is ordered proof
                        // the port works both ways, so readiness must not
                        // depend on the racy ready message alone.
                        if (reply?.optBoolean("ok") == true) {
                            _isReady.value = true
                            _lastError.value = null
                            Log.i(TAG, "Route Guard ready via hello ack")
                        }
                    }
                    "setIdentityRoute" -> {
                        val identityId = reply?.optString("identityId").orEmpty()
                        val epoch = reply?.optLong("epoch", -1) ?: -1
                        val acked = reply?.optBoolean("ok") == true ||
                            (reply?.optString("error") == "stale-epoch" &&
                                reply.optLong("currentEpoch", -2) == epoch)
                        if (acked && identityId.isNotBlank() && epoch >= 0) {
                            _pushedEpochs.value =
                                _pushedEpochs.value + (identityId to epoch)
                        }
                    }
                }
            }
            "poisoned" -> {
                _isReady.value = false
                _pushedEpochs.value = emptyMap()
                _lastError.value = "Route Guard poisoned: ${json.optString("reason")}"
                Log.e(TAG, "Route Guard poisoned: ${json.optString("reason")}")
            }
            "privacyReport" -> {
                Log.i(TAG, "Route Guard privacy report: $json")
                val policy = json.optJSONObject("webRTCIPHandlingPolicy")?.optString("value")
                if (policy != "disable_non_proxied_udp") {
                    // WebRTC policy availability on GeckoView is unproven;
                    // routed identities must not open until this is resolved
                    // on a real device (see spikes/extension/REPORT.md §2.4).
                    _lastError.value = "WebRTC IP handling policy not confirmed on this device"
                }
            }
        }
    }

    private fun send(message: JSONObject): Boolean {
        val activePort = port ?: run {
            Log.e(TAG, "Route Guard send before port connected: ${message.optString("type")}")
            return false
        }
        return try {
            activePort.postMessage(message)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Route Guard send failed", e)
            false
        }
    }

    /**
     * Sets the route for one identity. [epoch] must increase on every country
     * change so stale routes and old connections are rejected downstream.
     * Returns false when the guard is not ready; the caller must then block
     * navigation for this identity instead of browsing direct.
     */
    fun setIdentityRoute(
        identityId: String,
        routeId: String,
        epoch: Long,
        socksUsername: String,
        socksPassword: String
    ): Boolean {
        if (!_isReady.value) return false
        return send(
            JSONObject()
                .put("type", "setIdentityRoute")
                .put("identityId", identityId)
                .put("routeId", routeId)
                .put("epoch", epoch)
                .put("username", socksUsername)
                .put("password", socksPassword)
        )
    }

    fun removeIdentityRoute(identityId: String): Boolean {
        _pushedEpochs.value = _pushedEpochs.value - identityId
        return send(JSONObject().put("type", "removeIdentityRoute").put("identityId", identityId))
    }

    fun resetPoison(): Boolean =
        send(JSONObject().put("type", "resetPoison"))
}
