package me.gomaaintelligence.browser

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import me.gomaaintelligence.browser.core.database.AppDatabase
import me.gomaaintelligence.browser.core.model.AIService
import me.gomaaintelligence.browser.core.model.Session
import me.gomaaintelligence.browser.core.security.AppLockGuard
import me.gomaaintelligence.browser.core.security.EncryptedStorage
import me.gomaaintelligence.browser.core.ui.components.CupertinoActivityIndicator
import me.gomaaintelligence.browser.core.ui.components.CupertinoAppLockOverlay
import me.gomaaintelligence.browser.core.ui.components.CupertinoPinLockDialog
import me.gomaaintelligence.browser.core.ui.components.CupertinoResetWithRecoveryKeyDialog
import me.gomaaintelligence.browser.core.ui.components.CupertinoShareTargetSheet
import me.gomaaintelligence.browser.core.ui.components.SharedPayload
import me.gomaaintelligence.browser.core.ui.theme.ColAISprings
import me.gomaaintelligence.browser.core.ui.theme.ColAITheme
import me.gomaaintelligence.browser.feature.about.AboutScreen
import me.gomaaintelligence.browser.feature.home.AddServiceScreen
import androidx.compose.material3.Button
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import me.gomaaintelligence.browser.core.engine.RouteController
import me.gomaaintelligence.browser.feature.home.HomeScreen
import me.gomaaintelligence.browser.feature.identities.ExitStatus
import me.gomaaintelligence.browser.feature.identities.IdentitiesHomeScreen
import me.gomaaintelligence.browser.feature.identities.IdentityBottomBar
import me.gomaaintelligence.browser.feature.identities.RouteChoice
import me.gomaaintelligence.browser.feature.home.HomeViewModel
import me.gomaaintelligence.browser.feature.home.ServiceCardIcon
import me.gomaaintelligence.browser.feature.notifications.NotificationSettingsScreen
import me.gomaaintelligence.browser.feature.onboarding.OnboardingScreen
import me.gomaaintelligence.browser.feature.onboarding.OpenLinksSetupScreen
import me.gomaaintelligence.browser.feature.onboarding.OpenLinksSetupPolicy
import me.gomaaintelligence.browser.feature.widget.ServiceWidgetMediumProvider
import me.gomaaintelligence.browser.feature.widget.ServiceWidgetProvider
import me.gomaaintelligence.browser.feature.onboarding.SetupScreen
import me.gomaaintelligence.browser.feature.sessions.SessionsManagementScreen
import me.gomaaintelligence.browser.feature.settings.AppLockScreen
import me.gomaaintelligence.browser.feature.settings.SessionLocksScreen
import me.gomaaintelligence.browser.feature.settings.SettingsScreen
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import me.gomaaintelligence.browser.feature.webview.CupertinoOAuthPopupOverlay
import me.gomaaintelligence.browser.feature.webview.GeckoPromptDelegateRegistry
import me.gomaaintelligence.browser.feature.webview.GeckoViewContainer
import me.gomaaintelligence.browser.feature.webview.PendingSharedFilesBanner
import me.gomaaintelligence.browser.feature.webview.ServiceBrandColors
import me.gomaaintelligence.browser.feature.webview.ThemeColorAdapter
import me.gomaaintelligence.browser.feature.webview.WebSessionViewModel
import me.gomaaintelligence.browser.feature.tabs.NewTabPage
import me.gomaaintelligence.browser.feature.tabs.TabBottomBar
import me.gomaaintelligence.browser.feature.tabs.isNewTabUrl
import me.gomaaintelligence.browser.feature.tabs.TabsOverview
import me.gomaaintelligence.browser.util.DeepLinkResolver
import me.gomaaintelligence.browser.util.DeepLinkTarget
import kotlinx.coroutines.delay

private data class ChoicePromptRequest(
    val title: String?,
    val labels: List<String>,
    val selectedIndices: Set<Int>,
    val isMultiple: Boolean,
    val onResult: (List<Int>?) -> Unit
)

@Composable
private fun ChoicePromptDialog(
    request: ChoicePromptRequest,
    isDark: Boolean,
    onSelect: (List<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    var multiSelection by remember(request) { mutableStateOf(request.selectedIndices) }
    val listState = rememberLazyListState()

    LaunchedEffect(request) {
        val firstSelected = request.selectedIndices.minOrNull()
        if (firstSelected != null && firstSelected > 2) {
            listState.scrollToItem((firstSelected - 1).coerceAtLeast(0))
        }
    }

    val containerColor = if (isDark) Color(0xFF1C1C1E) else Color.White
    val primaryTextColor = if (isDark) Color.White else Color(0xFF111827)
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE5E7EB)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = containerColor,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(vertical = 16.dp)) {
                Text(
                    text = request.title?.takeIf { it.isNotBlank() } ?: "Select option",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryTextColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = dividerColor)

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                ) {
                    itemsIndexed(request.labels) { index, label ->
                        val isSelected = if (request.isMultiple) {
                            index in multiSelection
                        } else {
                            index in request.selectedIndices
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (request.isMultiple) {
                                        multiSelection = if (index in multiSelection) {
                                            multiSelection - index
                                        } else {
                                            multiSelection + index
                                        }
                                    } else {
                                        onSelect(listOf(index))
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            if (request.isMultiple) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        multiSelection = if (checked) {
                                            multiSelection + index
                                        } else {
                                            multiSelection - index
                                        }
                                    }
                                )
                            } else {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { onSelect(listOf(index)) }
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = primaryTextColor,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 8.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(color = dividerColor)
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    if (request.isMultiple) {
                        TextButton(onClick = { onSelect(multiSelection.sorted()) }) {
                            Text("Done")
                        }
                    }
                }
            }
        }
    }
}

/**
 * Screen navigation destinations within ColAI.
 */
sealed interface AppScreen {
    data object Onboarding : AppScreen
    data object OpenLinksSetup : AppScreen
    data object Setup : AppScreen
    data object Home : AppScreen
    data object AddService : AppScreen
    data object Settings : AppScreen
    data object AppLock : AppScreen
    data object SessionLocks : AppScreen
    data object SessionsManagement : AppScreen
    data object Identities : AppScreen
    data object NotificationSettings : AppScreen
    data object About : AppScreen
    data class Web(val serviceId: String, val sessionId: String?) : AppScreen
}

private fun screenDepth(screen: AppScreen): Int = when (screen) {
    AppScreen.Onboarding, AppScreen.Setup -> 0
    AppScreen.OpenLinksSetup -> 1
    AppScreen.Home -> 1
    AppScreen.AddService, AppScreen.Settings, is AppScreen.Web -> 2
    AppScreen.AppLock,
    AppScreen.SessionLocks,
    AppScreen.SessionsManagement,
    AppScreen.Identities,
    AppScreen.NotificationSettings,
    AppScreen.About -> 3
}

class MainActivity : FragmentActivity() {

    private val homeViewModel: HomeViewModel by viewModels { HomeViewModel.Factory(application) }
    private val webSessionViewModel: WebSessionViewModel by viewModels()

    private var pendingDeepLink by mutableStateOf<DeepLinkTarget?>(null)
    private var pendingSharePayload by mutableStateOf<SharedPayload?>(null)
    private var pendingChoicePrompt by mutableStateOf<ChoicePromptRequest?>(null)
    private var isAppLocked by mutableStateOf(false)
    private var lastBackgroundedAtMs: Long = 0L

    // Activity Result Launchers for GeckoView file attachment & permissions
    private var pendingFilePickerCallback: ((List<Uri>) -> Unit)? = null
    private val multipleFilesPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        uris.forEach { uri ->
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }
        pendingFilePickerCallback?.invoke(uris)
        pendingFilePickerCallback = null
    }

    private val singleFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
        }
        pendingFilePickerCallback?.invoke(if (uri != null) listOf(uri) else emptyList())
        pendingFilePickerCallback = null
    }

    private var pendingPermissionCallback: ((Boolean) -> Unit)? = null
    private val multiplePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results: Map<String, Boolean> ->
        val allGranted = results.values.all { it }
        pendingPermissionCallback?.invoke(allGranted)
        pendingPermissionCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Register GeckoView prompt & permission handlers to Activity Result Launchers
        GeckoPromptDelegateRegistry.register(
            filePicker = { mimeTypes, isMultiple, onResult ->
                pendingFilePickerCallback = onResult
                try {
                    val types = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes
                    AppLockGuard.suppressNextStop()
                    if (isMultiple) {
                        multipleFilesPickerLauncher.launch(types)
                    } else {
                        singleFilePickerLauncher.launch(types)
                    }
                } catch (e: Exception) {
                    AppLockGuard.clear()
                    Log.e("MainActivity", "Failed to launch file picker", e)
                    onResult(emptyList())
                }
            },
            permissionRequester = { permissions, onResult ->
                pendingPermissionCallback = onResult
                try {
                    AppLockGuard.suppressNextStop()
                    multiplePermissionsLauncher.launch(permissions)
                } catch (e: Exception) {
                    AppLockGuard.clear()
                    Log.e("MainActivity", "Failed to launch permission requester", e)
                    onResult(false)
                }
            },
            choicePrompt = { title, labels, selectedIndices, isMultiple, onResult ->
                runOnUiThread {
                    // Dismiss any superseded prompt so its pending GeckoResult never leaks.
                    pendingChoicePrompt?.let { stale ->
                        runCatching { stale.onResult(null) }
                    }
                    pendingChoicePrompt = ChoicePromptRequest(
                        title = title,
                        labels = labels,
                        selectedIndices = selectedIndices,
                        isMultiple = isMultiple,
                        onResult = onResult
                    )
                }
            }
        )

        handleIncomingIntent(intent)

        val storage = EncryptedStorage.getInstance(applicationContext)
        isAppLocked = if (savedInstanceState != null) {
            savedInstanceState.getBoolean(STATE_APP_LOCKED, storage.isAppLockEnabled()) && storage.isAppLockEnabled()
        } else {
            storage.isAppLockEnabled()
        }
        val initialScreen = when {
            !storage.isOnboardingCompleted() -> AppScreen.Onboarding
            OpenLinksSetupPolicy.shouldShowPrompt(applicationContext, storage) -> AppScreen.OpenLinksSetup
            else -> AppScreen.Home
        }

        val database = AppDatabase.getDatabase(applicationContext)

        setContent {
            val systemDark = isSystemInDarkTheme()
            var currentThemeMode by remember { mutableStateOf(storage.getThemeMode()) }
            var currentContrastLevel by remember { mutableStateOf(storage.getContrastLevel()) }

            val isDark = when (currentThemeMode) {
                "dark" -> true
                "light" -> false
                else -> systemDark
            }

            var currentScreen by remember { mutableStateOf<AppScreen>(initialScreen) }
            var showTabsOverview by remember { mutableStateOf(false) }
            var onboardingFinishesToSetup by remember { mutableStateOf(!storage.isOnboardingCompleted()) }
            val webUiState by webSessionViewModel.uiState.collectAsState()

            // Determine exact visual brightness under top and bottom bars across in-app theme & mirrored web backgrounds
            val fallbackWebSurface = ServiceBrandColors.getBrandSurfaceColor(
                webUiState.currentService?.id ?: "",
                isDark
            )
            val webTopBg = webUiState.topBackgroundColor ?: webUiState.activeThemeColor ?: fallbackWebSurface
            val webBottomBg = webUiState.bottomBackgroundColor ?: webUiState.activeThemeColor ?: fallbackWebSurface

            val statusBarIsDarkBg = if (currentScreen is AppScreen.Web && webUiState.popupGeckoSession == null) {
                ThemeColorAdapter.isColorDark(webTopBg)
            } else {
                isDark
            }
            val navBarIsDarkBg = if (currentScreen is AppScreen.Web && webUiState.popupGeckoSession == null) {
                ThemeColorAdapter.isColorDark(webBottomBg)
            } else {
                isDark
            }

            // Sync window bars using ColAI's active theme or mirrored web background rather than OS dark mode.
            DisposableEffect(statusBarIsDarkBg, navBarIsDarkBg) {
                enableEdgeToEdge(
                    statusBarStyle = if (statusBarIsDarkBg) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    },
                    navigationBarStyle = if (navBarIsDarkBg) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT
                        )
                    }
                )
                onDispose {}
            }

            ColAITheme(
                darkTheme = isDark,
                lightStatusBarIcons = !statusBarIsDarkBg,
                contrastLevel = currentContrastLevel
            ) {
                var showAppLockResetWithRecovery by remember { mutableStateOf(false) }
                var pendingSessionToUnlock by remember { mutableStateOf<Pair<AIService, Session?>?>(null) }
                var sessionToResetWithRecovery by remember { mutableStateOf<Pair<String, String>?>(null) }

                val allSessions by remember { database.sessionDao().getAllSessions() }.collectAsState(initial = emptyList())
                val homeUiState by homeViewModel.uiState.collectAsState()
                val allServices = homeUiState.services

                LaunchedEffect(pendingDeepLink, isAppLocked, currentScreen) {
                    if (isAppLocked) return@LaunchedEffect
                    if (currentScreen == AppScreen.OpenLinksSetup) return@LaunchedEffect
                    val target = pendingDeepLink ?: return@LaunchedEffect
                    when (target) {
                        is DeepLinkTarget.Home -> {
                            currentScreen = AppScreen.Home
                        }
                        is DeepLinkTarget.OpenService -> {
                            storage.setOnboardingCompleted(true)
                            val serviceId = target.serviceId
                            storage.setActiveServiceId(serviceId)

                            val targetService = database.serviceDao().getServiceByIdSync(serviceId)
                                ?: allServices.find { it.id == serviceId }
                            val targetSessionId = target.sessionId
                                ?: (if (serviceId == storage.getWidgetServiceId()) storage.getWidgetSessionId() else null)
                                ?: targetService?.widgetSessionId
                                ?: database.sessionDao().getDefaultSessionForService(serviceId)?.id
                                ?: database.sessionDao().getSessionsForServiceList(serviceId).firstOrNull()?.id

                            if (targetSessionId != null) {
                                storage.setActiveSessionId(targetSessionId)
                            }

                            if (targetSessionId != null && storage.isSessionPinLocked(targetSessionId)) {
                                if (targetService != null) {
                                    val session = database.sessionDao().getSessionByIdSync(targetSessionId)
                                    pendingSessionToUnlock = Pair(targetService, session)
                                }
                            } else {
                                webSessionViewModel.initialize(
                                    serviceId = serviceId,
                                    sessionId = targetSessionId,
                                    targetUrl = target.targetUrl,
                                    initialAction = target.initialAction
                                )
                                currentScreen = AppScreen.Web(serviceId, targetSessionId)
                            }
                        }
                        is DeepLinkTarget.Voice -> {
                            storage.setOnboardingCompleted(true)
                            val serviceId = target.serviceId ?: storage.getWidgetServiceId()
                            if (serviceId == "home" || serviceId.isNullOrBlank()) {
                                currentScreen = AppScreen.Home
                            } else {
                                storage.setActiveServiceId(serviceId)

                                val targetService = database.serviceDao().getServiceByIdSync(serviceId)
                                    ?: allServices.find { it.id == serviceId }
                                val targetSessionId = target.sessionId
                                    ?: (if (serviceId == storage.getWidgetServiceId()) storage.getWidgetSessionId() else null)
                                    ?: targetService?.widgetSessionId
                                    ?: database.sessionDao().getDefaultSessionForService(serviceId)?.id
                                    ?: database.sessionDao().getSessionsForServiceList(serviceId).firstOrNull()?.id

                                if (targetSessionId != null) {
                                    storage.setActiveSessionId(targetSessionId)
                                }

                                if (targetSessionId != null && storage.isSessionPinLocked(targetSessionId)) {
                                    if (targetService != null) {
                                        val session = database.sessionDao().getSessionByIdSync(targetSessionId)
                                        pendingSessionToUnlock = Pair(targetService, session)
                                    }
                                } else {
                                    webSessionViewModel.initialize(
                                        serviceId = serviceId,
                                        sessionId = targetSessionId,
                                        initialAction = "mic"
                                    )
                                    currentScreen = AppScreen.Web(serviceId, targetSessionId)
                                }
                            }
                        }
                        is DeepLinkTarget.Search -> {
                            if (!target.query.isNullOrBlank()) {
                                homeViewModel.onSearchQueryChanged(target.query)
                            }
                            currentScreen = AppScreen.Home
                        }
                    }
                    pendingDeepLink = null
                }

                AnimatedContent(
                    targetState = currentScreen,
                    transitionSpec = {
                        val isPush = screenDepth(targetState) >= screenDepth(initialState)
                        val involvesWeb = initialState is AppScreen.Web || targetState is AppScreen.Web
                        if (isPush) {
                            // Slide in cleanly without alpha-fading SurfaceView-backed GeckoView
                            val enter = if (targetState is AppScreen.Web) {
                                slideInHorizontally(animationSpec = ColAISprings.FluidIntOffset) { it }
                            } else {
                                slideInHorizontally(animationSpec = ColAISprings.FluidIntOffset) { it } +
                                    fadeIn(animationSpec = ColAISprings.Fluid)
                            }
                            val exit = slideOutHorizontally(animationSpec = ColAISprings.FluidIntOffset) { -it / 4 } +
                                fadeOut(animationSpec = ColAISprings.Fluid)
                            (enter togetherWith exit).apply { targetContentZIndex = 1f }
                        } else {
                            val enter = slideInHorizontally(animationSpec = ColAISprings.FluidIntOffset) { -it / 4 } +
                                fadeIn(animationSpec = ColAISprings.Fluid)
                            val exit = if (involvesWeb) {
                                slideOutHorizontally(animationSpec = ColAISprings.FluidIntOffset) { it }
                            } else {
                                slideOutHorizontally(animationSpec = ColAISprings.FluidIntOffset) { it } +
                                    fadeOut(animationSpec = ColAISprings.Fluid)
                            }
                            (enter togetherWith exit).apply { targetContentZIndex = -1f }
                        }
                    },
                    label = "ScreenTransition"
                ) { screen ->
                    when (screen) {
                        is AppScreen.Onboarding -> {
                            OnboardingScreen(
                                onFinish = {
                                    currentScreen = if (onboardingFinishesToSetup) {
                                        AppScreen.Setup
                                    } else {
                                        AppScreen.Home
                                    }
                                }
                            )
                        }

                        is AppScreen.OpenLinksSetup -> {
                            BackHandler { currentScreen = AppScreen.Home }
                            OpenLinksSetupScreen(
                                isDarkTheme = isDark,
                                onFinish = {
                                    storage.setOpenLinksPromptSeen(true)
                                    currentScreen = AppScreen.Home
                                }
                            )
                        }

                        is AppScreen.Setup -> {
                            SetupScreen(
                                onSetupComplete = {
                                    homeViewModel.refresh()
                                    currentScreen = AppScreen.Home
                                }
                            )
                        }

                        is AppScreen.Home -> {
                          BackHandler(enabled = showTabsOverview) {
                              showTabsOverview = false
                          }
                          Box(Modifier.fillMaxSize()) {
                            HomeScreen(
                                viewModel = homeViewModel,
                                onLaunchService = { service, _ ->
                                    // Icon tap = brand-new isolated tab on the
                                    // service site, every time (Ahmed, 28 Dec
                                    // 2026). Existing tabs are never reused.
                                    val newTabId =
                                        webSessionViewModel.openServiceInNewTab(service)
                                    currentScreen = AppScreen.Web(service.id, newTabId)
                                },
                                onOpenManageSessions = {
                                    currentScreen = AppScreen.SessionsManagement
                                },
                                onOpenAddService = {
                                    currentScreen = AppScreen.AddService
                                },
                                onOpenSettings = {
                                    currentScreen = AppScreen.Settings
                                },
                                onToggleTheme = {
                                    val effectiveDark = when (currentThemeMode) {
                                        "dark" -> true
                                        "light" -> false
                                        else -> systemDark
                                    }
                                    val next = if (effectiveDark) "light" else "dark"
                                    currentThemeMode = next
                                    storage.setThemeMode(next)
                                    ServiceWidgetProvider.updateAll(this@MainActivity)
                                    ServiceWidgetMediumProvider.updateAll(this@MainActivity)
                                },
                                isDarkTheme = isDark
                            )
                            Button(
                                onClick = {
                                    // Overview over home itself; selecting a
                                    // tab is what enters it.
                                    webSessionViewModel.refreshTabs()
                                    showTabsOverview = true
                                },
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .navigationBarsPadding()
                                    .padding(start = 16.dp, bottom = 104.dp)
                            ) { Text("التابات (${webUiState.allTabs.size})") }
                            if (showTabsOverview) {
                                TabsOverview(
                                    tabs = webUiState.allTabs,
                                    activeTabId = webUiState.currentSession?.id,
                                    tabMeta = webUiState.tabMeta,
                                    advancedRoutingEnabled =
                                        webUiState.advancedRoutingEnabled,
                                    onAdvancedRoutingChange =
                                        webSessionViewModel::setAdvancedRoutingEnabled,
                                    onSelectTab = { tab ->
                                        showTabsOverview = false
                                        if (storage.isSessionPinLocked(tab.id) &&
                                            tab.id != webUiState.currentSession?.id
                                        ) {
                                            val svc = allServices.find {
                                                it.id == tab.serviceId
                                            }
                                            if (svc != null) {
                                                pendingSessionToUnlock = Pair(svc, tab)
                                            }
                                        } else {
                                            webSessionViewModel.switchTab(tab)
                                            currentScreen = AppScreen.Web(
                                                tab.serviceId, tab.id
                                            )
                                        }
                                    },
                                    onCloseTab = webSessionViewModel::closeTab,
                                    onNewTab = {
                                        showTabsOverview = false
                                        val service = allServices.firstOrNull()
                                        if (service != null) {
                                            val newTabId = webSessionViewModel
                                                .createBlankTab(service)
                                            currentScreen = AppScreen.Web(
                                                service.id, newTabId
                                            )
                                        }
                                    },
                                    onRenameTab = webSessionViewModel::renameTab,
                                    onRecolorTab = webSessionViewModel::recolorTab,
                                    onDeleteTabPermanently =
                                        webSessionViewModel::deleteSession,
                                    onDismiss = { showTabsOverview = false },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                          }
                        }

                        is AppScreen.Identities -> {
                            BackHandler { currentScreen = AppScreen.Home }
                            val exitStatuses by RouteController.exitStatuses.collectAsState()
                            val identityScope = rememberCoroutineScope()
                            IdentitiesHomeScreen(
                                identities = allSessions,
                                exitStatuses = exitStatuses,
                                serviceNames = allServices.associate { it.id to it.name },
                                onOpenIdentity = { session ->
                                    if (storage.isSessionPinLocked(session.id)) {
                                        val svc = allServices.find { it.id == session.serviceId }
                                        if (svc != null) pendingSessionToUnlock = Pair(svc, session)
                                    } else {
                                        webSessionViewModel.initialize(
                                            serviceId = session.serviceId,
                                            sessionId = session.id
                                        )
                                        currentScreen = AppScreen.Web(session.serviceId, session.id)
                                    }
                                },
                                onCreateIdentity = { draft ->
                                    val service = allServices.firstOrNull()
                                    if (service != null) {
                                        identityScope.launch {
                                            val newId = java.util.UUID.randomUUID().toString()
                                            val photoPath = draft.photoUri?.let { uriString ->
                                                kotlinx.coroutines.withContext(
                                                    kotlinx.coroutines.Dispatchers.IO
                                                ) {
                                                    me.gomaaintelligence.browser.core.data
                                                        .IdentityPhotoStore.importPhoto(
                                                            applicationContext, newId, Uri.parse(uriString)
                                                        )
                                                }
                                            }
                                            database.sessionDao().insertSession(
                                                Session(
                                                    id = newId,
                                                    serviceId = service.id,
                                                    accountName = draft.name,
                                                    customColors = draft.encodedCustomColors(),
                                                    groupName = draft.groupName,
                                                    routeKind = draft.initialRoute.kind.name,
                                                    routeCountry = draft.initialRoute.countryCode,
                                                    avatarPhotoPath = photoPath
                                                )
                                            )
                                        }
                                    }
                                },
                                onChangePhoto = { session, uriString ->
                                    identityScope.launch {
                                        val photoPath = kotlinx.coroutines.withContext(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            me.gomaaintelligence.browser.core.data
                                                .IdentityPhotoStore.importPhoto(
                                                    applicationContext, session.id, Uri.parse(uriString)
                                                )
                                        }
                                        if (photoPath != null) {
                                            database.sessionDao()
                                                .setAvatarPhotoPath(session.id, photoPath)
                                        }
                                    }
                                },
                                onRemovePhoto = { session ->
                                    identityScope.launch {
                                        kotlinx.coroutines.withContext(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            me.gomaaintelligence.browser.core.data
                                                .IdentityPhotoStore.deletePhoto(
                                                    applicationContext, session.avatarPhotoPath
                                                )
                                        }
                                        database.sessionDao()
                                            .setAvatarPhotoPath(session.id, null)
                                    }
                                },
                                onTogglePin = { session ->
                                    identityScope.launch {
                                        database.sessionDao().setPinned(session.id, !session.isPinned)
                                    }
                                },
                                onToggleArchive = { session ->
                                    identityScope.launch {
                                        database.sessionDao().setArchived(session.id, !session.isArchived)
                                    }
                                }
                            )
                        }

                        is AppScreen.AddService -> {
                            BackHandler { currentScreen = AppScreen.Home }
                            AddServiceScreen(
                                onNavigateBack = { currentScreen = AppScreen.Home },
                                onServiceCreated = { createdService ->
                                    homeViewModel.refresh()
                                    webSessionViewModel.initialize(
                                        serviceId = createdService.id,
                                        sessionId = createdService.widgetSessionId
                                    )
                                    currentScreen = AppScreen.Web(
                                        serviceId = createdService.id,
                                        sessionId = createdService.widgetSessionId
                                    )
                                },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.Settings -> {
                            BackHandler { currentScreen = AppScreen.Home }
                            SettingsScreen(
                                onNavigateBack = { currentScreen = AppScreen.Home },
                                onOpenSessionsManagement = {
                                    currentScreen = AppScreen.SessionsManagement
                                },
                                onOpenAppLock = {
                                    currentScreen = AppScreen.AppLock
                                },
                                onOpenSessionLocks = {
                                    currentScreen = AppScreen.SessionLocks
                                },
                                onOpenNotificationsSettings = {
                                    currentScreen = AppScreen.NotificationSettings
                                },
                                onOpenAbout = {
                                    currentScreen = AppScreen.About
                                },
                                onThemeChanged = { newMode ->
                                    currentThemeMode = newMode
                                    ServiceWidgetProvider.updateAll(this@MainActivity)
                                    ServiceWidgetMediumProvider.updateAll(this@MainActivity)
                                },
                                onContrastChanged = { newContrast ->
                                    currentContrastLevel = newContrast
                                },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.AppLock -> {
                            BackHandler { currentScreen = AppScreen.Settings }
                            AppLockScreen(
                                onNavigateBack = { currentScreen = AppScreen.Settings },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.SessionLocks -> {
                            BackHandler { currentScreen = AppScreen.Settings }
                            SessionLocksScreen(
                                onNavigateBack = { currentScreen = AppScreen.Settings },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.SessionsManagement -> {
                            BackHandler { currentScreen = AppScreen.Settings }
                            SessionsManagementScreen(
                                onNavigateBack = { currentScreen = AppScreen.Settings },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.NotificationSettings -> {
                            BackHandler { currentScreen = AppScreen.Settings }
                            NotificationSettingsScreen(
                                onNavigateBack = { currentScreen = AppScreen.Settings },
                                isDarkTheme = isDark
                            )
                        }

                        is AppScreen.About -> {
                            BackHandler { currentScreen = AppScreen.Settings }
                            AboutScreen(
                                onNavigateBack = { currentScreen = AppScreen.Settings },
                                onStartOnboarding = {
                                    onboardingFinishesToSetup = false
                                    currentScreen = AppScreen.Onboarding
                                },
                                isDarkTheme = isDark
                            )
                        }



                        is AppScreen.Web -> {
                            BackHandler {
                                if (showTabsOverview) {
                                    showTabsOverview = false
                                } else if (webSessionViewModel.uiState.value.canGoBack) {
                                    webSessionViewModel.goBack()
                                } else {
                                    currentScreen = AppScreen.Home
                                }
                            }

                            Scaffold(
                                modifier = Modifier.fillMaxSize(),
                                containerColor = webBottomBg,
                                bottomBar = {
                                    // Tabs overview is full-screen like Chrome:
                                    // no bottom bar duplicated under it.
                                    if (webUiState.popupGeckoSession == null &&
                                        !showTabsOverview
                                    ) {
                                      Column {
                                        if (webUiState.isLoading &&
                                            webUiState.progress in 0.01f..0.99f
                                        ) {
                                            androidx.compose.material3.LinearProgressIndicator(
                                                progress = { webUiState.progress },
                                                modifier = Modifier.fillMaxWidth().height(2.dp)
                                            )
                                        }
                                        // Country/proxy bar is NOT the product face
                                        // anymore: only behind advanced routing.
                                        val activeIdentity = webUiState.currentSession
                                        if (webUiState.advancedRoutingEnabled &&
                                            activeIdentity != null
                                        ) {
                                            val exitStatuses by RouteController.exitStatuses.collectAsState()
                                            IdentityBottomBar(
                                                currentRoute = RouteChoice.fromSession(activeIdentity),
                                                exitStatus = exitStatuses[activeIdentity.id]
                                                    ?: ExitStatus.Unchecked,
                                                onSwitchRoute = { kind, country ->
                                                    webSessionViewModel.switchRoute(kind, country)
                                                },
                                                addressText = webUiState.currentUrl,
                                                onNavigate = webSessionViewModel::loadUrl,
                                                onBack = webSessionViewModel::goBack,
                                                onForward = webSessionViewModel::goForward,
                                                onReload = webSessionViewModel::reload,
                                                identityName = activeIdentity.accountName,
                                                identityColorHex = me.gomaaintelligence.browser
                                                    .feature.identities.IdentityAppearance
                                                    .fromSession(activeIdentity).colorHex,
                                                identitySymbol = me.gomaaintelligence.browser
                                                    .feature.identities.IdentityAppearance
                                                    .fromSession(activeIdentity).avatarSymbol,
                                                identityPhotoPath = activeIdentity.avatarPhotoPath
                                            )
                                        }
                                        TabBottomBar(
                                            tabId = webUiState.currentSession?.id,
                                            addressText = webUiState.currentUrl,
                                            tabCount = webUiState.allTabs.size
                                                .coerceAtLeast(1),
                                            canGoBack = webUiState.canGoBack,
                                            canGoForward = webUiState.canGoForward,
                                            isLoading = webUiState.isLoading,
                                            onBack = webSessionViewModel::goBack,
                                            onForward = webSessionViewModel::goForward,
                                            onReloadOrStop = {
                                                if (webUiState.isLoading) {
                                                    webSessionViewModel.stop()
                                                } else {
                                                    webSessionViewModel.reload()
                                                }
                                            },
                                            // Home = the icons home screen, from any
                                            // tab, tabs/sessions untouched; back to
                                            // a tab via the tabs button (Ahmed,
                                            // 28 Dec 2026).
                                            onHome = {
                                                showTabsOverview = false
                                                currentScreen = AppScreen.Home
                                            },
                                            onNavigate = webSessionViewModel::loadUrl,
                                            onOpenTabs = {
                                                webSessionViewModel.refreshTabs()
                                                showTabsOverview = true
                                            },
                                            onNewTab = webSessionViewModel::createTab
                                        )
                                      }
                                    }
                                }
                            ) { innerPadding ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                        .consumeWindowInsets(innerPadding)
                                        .imePadding()
                                ) {
                                    val activeDisplaySession = webUiState.popupGeckoSession ?: webUiState.geckoSession
                                    val activeSessionId = webUiState.currentSession?.id
                                    var hasTransitionSettled by remember(activeSessionId) { mutableStateOf(false) }
                                    var safetyTimeoutElapsed by remember(activeSessionId) { mutableStateOf(false) }

                                    LaunchedEffect(activeSessionId) {
                                        hasTransitionSettled = false
                                        safetyTimeoutElapsed = false
                                        delay(220)
                                        hasTransitionSettled = true
                                        delay(480)
                                        safetyTimeoutElapsed = true
                                    }

                                    GeckoViewContainer(
                                        session = activeDisplaySession,
                                        coverColor = webTopBg,
                                        coverUntilFirstPaint = true,
                                        modifier = Modifier.fillMaxSize()
                                    )

                                    val showNewTabPage = webUiState.popupGeckoSession == null &&
                                        !showTabsOverview &&
                                        isNewTabUrl(webUiState.currentUrl)
                                    val showWebVeil = !showNewTabPage &&
                                        webUiState.popupGeckoSession == null &&
                                        (!hasTransitionSettled || (!webUiState.isFirstPaintReady && !safetyTimeoutElapsed))
                                    val isLightCover = (webTopBg.red * 0.299f + webTopBg.green * 0.587f + webTopBg.blue * 0.114f) > 0.55f
                                    val indicatorColor = if (isLightCover) Color(0xFF1C1C1E) else Color(0xFFF2F2F7)

                                    AnimatedVisibility(
                                        visible = showWebVeil,
                                        enter = EnterTransition.None,
                                        exit = fadeOut(animationSpec = tween(durationMillis = 240))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(webTopBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(16.dp)
                                            ) {
                                                webUiState.currentService?.let { svc ->
                                                    Box(
                                                        modifier = Modifier
                                                            .size(64.dp)
                                                            .clip(RoundedCornerShape(18.dp))
                                                            .background(
                                                                if (isLightCover) Color.Black.copy(alpha = 0.05f)
                                                                else Color.White.copy(alpha = 0.08f)
                                                            ),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        ServiceCardIcon(
                                                            service = svc,
                                                            isDark = !isLightCover,
                                                            modifier = Modifier.size(36.dp)
                                                        )
                                                    }
                                                }
                                                CupertinoActivityIndicator(
                                                    radius = 11.dp,
                                                    color = indicatorColor.copy(alpha = 0.72f)
                                                )
                                            }
                                        }
                                    }

                                    if (showNewTabPage) {
                                        NewTabPage(
                                            onNavigate = webSessionViewModel::loadUrl,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }

                                    if (webUiState.popupGeckoSession != null) {
                                        CupertinoOAuthPopupOverlay(
                                            isDark = isDark,
                                            onDismissRequest = {
                                                webSessionViewModel.dismissOAuthPopup(reloadParent = false)
                                            },
                                            modifier = Modifier.align(Alignment.TopCenter)
                                        )
                                    }

                                    if (webUiState.routeBlocked) {
                                        Surface(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .padding(bottom = 16.dp, start = 16.dp, end = 16.dp),
                                            shape = RoundedCornerShape(16.dp),
                                            color = Color(0xFF7A1F1F)
                                        ) {
                                            Column(Modifier.padding(14.dp)) {
                                                Text(
                                                    webUiState.routeBlockedReasonAr
                                                        ?: "جارٍ تفعيل دولة الخروج — التصفح متوقف ومش هيعدي مباشر",
                                                    color = Color.White
                                                )
                                                TextButton(
                                                    onClick = webSessionViewModel::retryRoute
                                                ) {
                                                    Text("إعادة المحاولة", color = Color.White)
                                                }
                                            }
                                        }
                                    }

                                    webUiState.pageErrorAr?.let { errorAr ->
                                        if (!webUiState.routeBlocked) {
                                            Surface(
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .padding(bottom = 16.dp, start = 16.dp, end = 16.dp),
                                                shape = RoundedCornerShape(16.dp),
                                                color = Color(0xFF7A1F1F)
                                            ) {
                                                Column(Modifier.padding(14.dp)) {
                                                    Text(errorAr, color = Color.White)
                                                    Row {
                                                        TextButton(
                                                            onClick = webSessionViewModel::retryRoute
                                                        ) {
                                                            Text("إعادة المحاولة", color = Color.White)
                                                        }
                                                        TextButton(
                                                            onClick = webSessionViewModel::dismissPageError
                                                        ) {
                                                            Text("إغلاق", color = Color.White)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    webUiState.externalLinkPrompt?.let { prompt ->
                                        androidx.compose.material3.AlertDialog(
                                            onDismissRequest =
                                                webSessionViewModel::dismissExternalLinkPrompt,
                                            title = { Text(prompt.labelAr) },
                                            text = {
                                                Text(
                                                    "هذا الرابط لا يفتح داخل المتصفح. " +
                                                        "لن يخرج من التطبيق إلا بضغطك «افتح خارجيًا».\n" +
                                                        prompt.url
                                                )
                                            },
                                            confirmButton = {
                                                TextButton(
                                                    onClick =
                                                        webSessionViewModel::openExternalLinkExplicitly
                                                ) { Text("افتح خارجيًا") }
                                            },
                                            dismissButton = {
                                                TextButton(
                                                    onClick =
                                                        webSessionViewModel::dismissExternalLinkPrompt
                                                ) { Text("إلغاء") }
                                            }
                                        )
                                    }

                                    if (showTabsOverview) {
                                        TabsOverview(
                                            tabs = webUiState.allTabs,
                                            activeTabId = webUiState.currentSession?.id,
                                            tabMeta = webUiState.tabMeta,
                                            advancedRoutingEnabled =
                                                webUiState.advancedRoutingEnabled,
                                            onAdvancedRoutingChange =
                                                webSessionViewModel::setAdvancedRoutingEnabled,
                                            onSelectTab = { tab ->
                                                if (storage.isSessionPinLocked(tab.id) &&
                                                    tab.id != webUiState.currentSession?.id
                                                ) {
                                                    val svc = allServices.find {
                                                        it.id == tab.serviceId
                                                    }
                                                    if (svc != null) {
                                                        pendingSessionToUnlock = Pair(svc, tab)
                                                    }
                                                } else {
                                                    webSessionViewModel.switchTab(tab)
                                                }
                                                showTabsOverview = false
                                            },
                                            onCloseTab = webSessionViewModel::closeTab,
                                            onNewTab = {
                                                webSessionViewModel.createTab()
                                                showTabsOverview = false
                                            },
                                            onRenameTab = webSessionViewModel::renameTab,
                                            onRecolorTab = webSessionViewModel::recolorTab,
                                            onDeleteTabPermanently =
                                                webSessionViewModel::deleteSession,
                                            onDismiss = { showTabsOverview = false },
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }

                                    if (webUiState.hasPendingSharedFiles) {
                                        PendingSharedFilesBanner(
                                            count = webUiState.pendingSharedFileCount,
                                            isDark = isDark,
                                            onDismiss = { webSessionViewModel.clearPendingSharedFiles() },
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .padding(bottom = 16.dp, start = 16.dp, end = 16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }




                // PIN Unlock Dialog
                pendingSessionToUnlock?.let { (service, session) ->
                    val targetSession = session ?: webUiState.availableSessions.find { it.isDefault } ?: webUiState.availableSessions.firstOrNull()
                    val sName = targetSession?.accountName ?: service.name
                    val sId = targetSession?.id ?: service.widgetSessionId
                    if (sId != null) {
                        CupertinoPinLockDialog(
                            sessionName = sName,
                            onDismissRequest = { pendingSessionToUnlock = null },
                            onVerifyPin = { pin -> storage.verifySessionPin(sId, pin) },
                            onForgotPin = if (storage.hasMasterRecoveryKey()) {
                                { sessionToResetWithRecovery = Pair(sId, sName) }
                            } else null,
                            onSuccess = {
                                pendingSessionToUnlock = null
                                if (currentScreen is AppScreen.Web && targetSession != null) {
                                    webSessionViewModel.switchSession(targetSession)
                                } else {
                                    webSessionViewModel.initialize(
                                        serviceId = service.id,
                                        sessionId = sId
                                    )
                                    currentScreen = AppScreen.Web(service.id, sId)
                                }
                            },
                            isDark = isDark
                        )
                    } else {
                        pendingSessionToUnlock = null
                    }
                }

                // Master Recovery Key Reset Dialog (Forgot PIN)
                sessionToResetWithRecovery?.let { (sId, sName) ->
                    CupertinoResetWithRecoveryKeyDialog(
                        sessionName = sName,
                        onDismissRequest = { sessionToResetWithRecovery = null },
                        onVerifyRecoveryKey = { key -> storage.verifyMasterRecoveryKey(key) },
                        onRecoverySuccess = {
                            storage.removeSessionPin(sId)
                            sessionToResetWithRecovery = null
                            pendingSessionToUnlock = null
                        },
                        isDark = isDark
                    )
                }

                // Incoming Share Intent Chooser Sheet (waits until App Lock is unlocked)
                if (!isAppLocked) {
                    pendingSharePayload?.let { payload ->
                        CupertinoShareTargetSheet(
                            payload = payload,
                            services = allServices,
                            sessions = allSessions,
                            onDismissRequest = { pendingSharePayload = null },
                            onTargetSelected = { selectedService, selectedSession ->
                                storage.setOnboardingCompleted(true)
                                storage.setActiveServiceId(selectedService.id)
                                storage.setActiveSessionId(selectedSession.id)
                                webSessionViewModel.initialize(
                                    serviceId = selectedService.id,
                                    sessionId = selectedSession.id,
                                    sharedText = payload.text,
                                    sharedFiles = payload.uris
                                )
                                currentScreen = AppScreen.Web(selectedService.id, selectedSession.id)
                                pendingSharePayload = null
                            },
                            isDark = isDark
                        )
                    }
                }

                pendingChoicePrompt?.let { request ->
                    ChoicePromptDialog(
                        request = request,
                        isDark = isDark,
                        onSelect = { selected ->
                            pendingChoicePrompt = null
                            request.onResult(selected)
                        },
                        onDismiss = {
                            pendingChoicePrompt = null
                            request.onResult(null)
                        }
                    )
                }

                // Full-screen opaque App Lock Gate
                if (isAppLocked) {
                    BackHandler(enabled = true) {
                        moveTaskToBack(true)
                    }
                    CupertinoAppLockOverlay(
                        onVerifyPin = { pin -> storage.verifyAppLockPin(pin) },
                        onSuccess = { isAppLocked = false },
                        onForgotPin = if (storage.hasMasterRecoveryKey()) {
                            { showAppLockResetWithRecovery = true }
                        } else null,
                        suppressAutoBiometric = showAppLockResetWithRecovery,
                        isDark = isDark
                    )

                    if (showAppLockResetWithRecovery) {
                        CupertinoResetWithRecoveryKeyDialog(
                            sessionName = "ColAI App Lock",
                            onDismissRequest = { showAppLockResetWithRecovery = false },
                            onVerifyRecoveryKey = { key -> storage.verifyMasterRecoveryKey(key) },
                            onRecoverySuccess = {
                                storage.removeAppLockPin()
                                showAppLockResetWithRecovery = false
                                isAppLocked = false
                            },
                            isDark = isDark
                        )
                    }
                }

            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_APP_LOCKED, isAppLocked)
    }

    override fun onStart() {
        super.onStart()
        AppLockGuard.clear()
        val storage = EncryptedStorage.getInstance(applicationContext)
        if (storage.isAppLockEnabled() && lastBackgroundedAtMs > 0L) {
            val elapsed = SystemClock.elapsedRealtime() - lastBackgroundedAtMs
            if (elapsed >= storage.getAppLockTimeoutMs()) {
                isAppLocked = true
            }
        }
        lastBackgroundedAtMs = 0L
    }

    override fun onStop() {
        super.onStop()
        val storage = EncryptedStorage.getInstance(applicationContext)
        if (!isChangingConfigurations && !AppLockGuard.consumeSuppression() && storage.isAppLockEnabled()) {
            lastBackgroundedAtMs = SystemClock.elapsedRealtime()
        }
    }

    companion object {
        private const val STATE_APP_LOCKED = "colai_state_app_locked"
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        org.mozilla.geckoview.WebAuthnTokenManager.setHostActivity(this)
    }

    override fun onDestroy() {
        org.mozilla.geckoview.WebAuthnTokenManager.clearHostActivity(this)
        super.onDestroy()
        pendingChoicePrompt?.let { stale ->
            runCatching { stale.onResult(null) }
        }
        pendingChoicePrompt = null
        GeckoPromptDelegateRegistry.unregister()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)
            val uris = when (intent.action) {
                Intent.ACTION_SEND -> {
                    val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) listOf(uri) else emptyList()
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val list: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    list ?: emptyList()
                }
                else -> emptyList()
            }

            val safeUris = copyIncomingUrisToCache(uris)
            if (safeUris.isNotEmpty()) {
                try {
                    val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    val firstUri = safeUris.first()
                    val contentUri = if (firstUri.scheme == "file") {
                        val file = File(firstUri.path ?: "")
                        FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                    } else firstUri

                    val clip = android.content.ClipData.newUri(contentResolver, "Shared Image", contentUri)
                    grantUriPermission(packageName, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipboard?.setPrimaryClip(clip)
                } catch (e: Exception) {
                    Log.w("MainActivity", "Could not copy shared image to clipboard", e)
                }
            }
            if (!text.isNullOrBlank() || safeUris.isNotEmpty()) {
                pendingSharePayload = SharedPayload(text = text, uris = safeUris)
                return
            }
        }

        val target = DeepLinkResolver.resolveIntent(intent)
        if (target != null) {
            pendingDeepLink = target
        }
    }

    private fun copyIncomingUrisToCache(uris: List<Uri>): List<Uri> {
        if (uris.isEmpty()) return emptyList()
        val safeUris = mutableListOf<Uri>()
        val shareDir = File(cacheDir, "shared").apply { mkdirs() }

        uris.forEachIndexed { index, uri ->
            try {
                if (uri.scheme == "file") {
                    val file = File(uri.path ?: "")
                    val appDataDir = applicationInfo.dataDir
                    // Block internal app directory access from external file URIs
                    if (file.canonicalPath.startsWith(appDataDir)) {
                        Log.w("MainActivity", "Blocked attempt to access app private storage: ${file.canonicalPath}")
                        return@forEachIndexed
                    }
                    if (file.exists() && file.canRead()) {
                        safeUris.add(uri)
                        return@forEachIndexed
                    }
                }

                var fileName = "shared_${System.currentTimeMillis()}_$index.jpg"
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val colIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (colIndex != -1 && cursor.moveToFirst()) {
                        val name = cursor.getString(colIndex)
                        if (!name.isNullOrBlank()) fileName = name
                    }
                }

                val sanitizedName = File(fileName).name.replace("[/\\\\?%*:|\"<>]".toRegex(), "_").trim('.')
                val safeName = sanitizedName.ifBlank { "shared_${System.currentTimeMillis()}_$index.jpg" }
                val destFile = File(shareDir, "${System.currentTimeMillis()}_$safeName")
                contentResolver.openInputStream(uri)?.use { input ->
                    destFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                if (destFile.exists() && destFile.length() > 0) {
                    safeUris.add(Uri.fromFile(destFile))
                }
            } catch (e: Exception) {
                Log.e("MainActivity", "Failed to cache incoming share URI: $uri", e)
            }
        }
        return safeUris
    }
}
