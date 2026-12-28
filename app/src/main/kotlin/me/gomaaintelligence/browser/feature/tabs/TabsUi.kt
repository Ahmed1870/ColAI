package me.gomaaintelligence.browser.feature.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.gomaaintelligence.browser.core.model.Session
import me.gomaaintelligence.browser.feature.identities.IdentityAppearance
import me.gomaaintelligence.browser.feature.identities.avatarLetter
import me.gomaaintelligence.browser.feature.identities.parseHexColorOrNull
import kotlin.math.roundToInt

/**
 * Chrome-like thumb bottom bar (Ahmed, 28 Dec 2026): back / forward /
 * address / home / tabs counter / new tab. No country or proxy control
 * lives here anymore — direct is the product, his external VPN is the
 * exit. Advanced routing is behind the toggle in the tabs overview.
 */
@Composable
fun TabBottomBar(
    tabId: String?,
    addressText: String,
    tabCount: Int,
    canGoBack: Boolean,
    canGoForward: Boolean,
    isLoading: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onHome: () -> Unit,
    onNavigate: (String) -> Unit,
    onOpenTabs: () -> Unit,
    onNewTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Keyed by tab: switching tabs can never resurrect the previous
    // tab's address editing state or its keyboard.
    var editingAddress by remember(tabId) { mutableStateOf(false) }
    var addressDraft by remember(tabId) { mutableStateOf("") }
    val addressFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // USER-TAP-KEYBOARD-OK: editingAddress is set only by Ahmed tapping
    // the address pill, so focus + explicit keyboard show here is his
    // tap, never tab open/switch/load.
    LaunchedEffect(editingAddress) {
        if (editingAddress) {
            // USER-TAP-FOCUS-OK
            addressFocus.requestFocus()
            keyboard?.show()
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 2.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = onBack,
                    enabled = canGoBack,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                }
                IconButton(
                    onClick = onForward,
                    enabled = canGoForward,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "تقدم")
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .then(
                            if (!editingAddress) {
                                Modifier.clickable {
                                    addressDraft = addressText
                                    editingAddress = true
                                }
                            } else Modifier
                        )
                        .padding(horizontal = 12.dp)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "العنوان: ${displayAddress(addressText).ifBlank { "ابحث أو اكتب عنوانًا" }}"
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (editingAddress) {
                        BasicTextField(
                            value = addressDraft,
                            onValueChange = { addressDraft = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    editingAddress = false
                                    if (addressDraft.isNotBlank()) {
                                        onNavigate(addressDraft.trim())
                                    }
                                }
                            ),
                            modifier = Modifier.weight(1f).focusRequester(addressFocus)
                        )
                    } else {
                        Text(
                            text = displayAddress(addressText)
                                .ifBlank { "ابحث أو اكتب عنوانًا" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (displayAddress(addressText).isBlank()) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    IconButton(
                        onClick = onReloadOrStop,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            if (isLoading) Icons.Filled.Close else Icons.Filled.Refresh,
                            contentDescription = if (isLoading) "إيقاف التحميل" else "إعادة تحميل الصفحة",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                IconButton(onClick = onHome, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Home, contentDescription = "الرئيسية")
                }

                // Tabs counter, Chrome style: rounded square with the count.
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clickable { onOpenTabs() }
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = "التابات، العدد $tabCount"
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .border(
                                2.dp,
                                MaterialTheme.colorScheme.onSurface,
                                RoundedCornerShape(7.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = tabCount.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                IconButton(onClick = onNewTab, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = "تاب جديد")
                }
            }
        }
    }
}

/**
 * Tabs overview: recent-first cards (page title/host, tab name, colour),
 * tap to switch instantly, swipe or ✕ to close, long-press to rename /
 * recolour / delete permanently. Closing archives the tab and closes its
 * Gecko session — its isolated account data survives and can be reopened
 * from الهويات; permanent delete is the explicit long-press action.
 */
@Composable
fun TabsOverview(
    tabs: List<Session>,
    activeTabId: String?,
    tabMeta: Map<String, TabMeta>,
    advancedRoutingEnabled: Boolean,
    onAdvancedRoutingChange: (Boolean) -> Unit,
    onSelectTab: (Session) -> Unit,
    onCloseTab: (Session) -> Unit,
    onNewTab: () -> Unit,
    onRenameTab: (Session, String) -> Unit,
    onRecolorTab: (Session, String) -> Unit,
    onDeleteTabPermanently: (Session) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var tabForEdit by remember { mutableStateOf<Session?>(null) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "التابات (${tabs.size})",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onNewTab, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = "تاب جديد")
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "إغلاق نظرة التابات")
                    }
                }
                Text(
                    text = "كل تاب معزول تمامًا: حساباته وكوكيزه لا تختلط بغيره. " +
                        "اضغط للتنقل فورًا، اسحب أو اضغط ✕ للإغلاق، واضغط مطولًا للتعديل.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(tabs, key = { it.id }) { tab ->
                        TabCard(
                            tab = tab,
                            meta = tabMeta[tab.id] ?: TabMeta(),
                            isActive = tab.id == activeTabId,
                            onSelect = { onSelectTab(tab) },
                            onClose = { onCloseTab(tab) },
                            onLongPress = { tabForEdit = tab }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "متقدم: توجيه ودولة لكل تاب",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "مطفي افتراضيًا — المتصفح مباشر وVPN الخارجي هو المخرج.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = advancedRoutingEnabled,
                        onCheckedChange = onAdvancedRoutingChange
                    )
                }
            }
        }
    }

    tabForEdit?.let { tab ->
        TabEditDialog(
            tab = tab,
            onDismiss = { tabForEdit = null },
            onRename = { name ->
                onRenameTab(tab, name)
                tabForEdit = null
            },
            onRecolor = { hex ->
                onRecolorTab(tab, hex)
                tabForEdit = null
            },
            onDeletePermanently = {
                onDeleteTabPermanently(tab)
                tabForEdit = null
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabCard(
    tab: Session,
    meta: TabMeta,
    isActive: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onLongPress: () -> Unit
) {
    val appearance = IdentityAppearance.fromSession(tab)
    val color = parseHexColorOrNull(appearance.colorHex)?.let { Color(it) }
        ?: MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val closeThresholdPx = with(density) { 110.dp.toPx() }
    var offsetX by remember(tab.id) { mutableFloatStateOf(0f) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = if (isActive) 4.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .offset { IntOffset(offsetX.roundToInt(), 0) }
            .then(
                if (isActive) {
                    Modifier.border(2.dp, color, RoundedCornerShape(16.dp))
                } else Modifier
            )
            .pointerInput(tab.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (kotlin.math.abs(offsetX) > closeThresholdPx) {
                            onClose()
                        } else {
                            offsetX = 0f
                        }
                    },
                    onDragCancel = { offsetX = 0f },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        offsetX += dragAmount
                    }
                )
            }
            .combinedClickable(onClick = onSelect, onLongClick = onLongPress)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription =
                    "تاب ${tab.accountName}: ${meta.displayTitle(tab.accountName)}" +
                        if (isActive) "، الحالي" else ""
            }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(color),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = appearance.avatarSymbol
                            ?: avatarLetter(meta.host.ifBlank { tab.accountName }),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Spacer(Modifier.size(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tab.accountName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (meta.host.isNotBlank()) {
                        Text(
                            text = meta.host,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "إغلاق تاب ${tab.accountName}",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // Page preview area: title on the tab colour wash. A real
            // thumbnail needs a Gecko capture API that does not exist
            // per-session; title+host+colour is the honest card.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(color.copy(alpha = 0.16f))
                    .padding(10.dp)
            ) {
                Text(
                    text = meta.displayTitle(tab.accountName),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isActive) "الحالي" else "معزول",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isActive) color
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onLongPress) {
                    Text("تعديل")
                }
            }
        }
    }
}

@Composable
private fun TabEditDialog(
    tab: Session,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onRecolor: (String) -> Unit,
    onDeletePermanently: () -> Unit
) {
    var name by remember(tab.id) { mutableStateOf(tab.accountName) }
    var confirmDelete by remember { mutableStateOf(false) }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("تعديل التاب") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("اسم التاب") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "لون التاب",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TabPalette.colors.take(5).forEach { hex ->
                            ColorDot(hex) { onRecolor(hex) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TabPalette.colors.drop(5).forEach { hex ->
                            ColorDot(hex) { onRecolor(hex) }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (confirmDelete) {
                        Text(
                            text = "حذف نهائي؟ حسابات هذا التاب وكوكيزه ستتمسح ولا ترجع.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Row {
                            TextButton(onClick = onDeletePermanently) {
                                Text("نعم، احذف نهائيًا", color = MaterialTheme.colorScheme.error)
                            }
                            TextButton(onClick = { confirmDelete = false }) {
                                Text("تراجع")
                            }
                        }
                    } else {
                        TextButton(onClick = { confirmDelete = true }) {
                            Text(
                                "حذف التاب نهائيًا",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { if (name.isNotBlank()) onRename(name.trim()) },
                    enabled = name.isNotBlank()
                ) { Text("حفظ الاسم") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun ColorDot(hex: String, onClick: () -> Unit) {
    val color = parseHexColorOrNull(hex)?.let { Color(it) } ?: Color.Gray
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(color)
            .clickable { onClick() }
            .semantics {
                role = Role.Button
                contentDescription = "اختيار لون $hex"
            }
    )
}


/**
 * Native new-tab page: Google search + shortcuts over a genuinely blank,
 * isolated tab. The search field is never autofocused; the keyboard
 * appears only when Ahmed taps it himself.
 */
@Composable
fun NewTabPage(
    tabName: String,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var query by remember(tabName) { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val shortcuts = listOf(
        "جوجل" to GOOGLE_URL,
        "ChatGPT" to "https://chatgpt.com/",
        "Claude" to "https://claude.ai/",
        "Gemini" to "https://gemini.google.com/",
        "يوتيوب" to "https://www.youtube.com/",
        "فيسبوك" to "https://www.facebook.com/"
    )
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(48.dp))
                Text(
                    text = "تاب جديد",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "$tabName — معزول تمامًا عن بقية التابات",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(28.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("ابحث في جوجل أو اكتب عنوان موقع") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Search
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (query.isNotBlank()) onNavigate(query.trim())
                        }
                    ),
                    // USER-TAP-KEYBOARD-OK: this field is never
                    // autofocused, so focus means Ahmed tapped it;
                    // show the keyboard explicitly on that tap.
                    modifier = Modifier.fillMaxWidth().onFocusChanged {
                        if (it.isFocused) keyboard?.show()
                    }
                )
                Spacer(Modifier.height(28.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    items(shortcuts) { (label, url) ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .heightIn(min = 72.dp)
                                .clickable { onNavigate(url) }
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "فتح $label في هذا التاب"
                                }
                        ) {
                            Box(
                                modifier = Modifier.padding(10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
