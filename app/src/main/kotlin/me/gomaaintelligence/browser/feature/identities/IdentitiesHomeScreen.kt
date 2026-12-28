package me.gomaaintelligence.browser.feature.identities

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.gomaaintelligence.browser.core.model.IdentityCatalog
import me.gomaaintelligence.browser.core.model.Session

/**
 * Arabic RTL identities home: search, grouping, pin/archive, honest exit
 * badge per card, empty/no-result states, create button.
 *
 * Pure UI: filtering/ordering reuses [IdentityCatalog.visible]; every action
 * leaves through a callback — no network or database work happens here.
 *
 * @param identities all identities (archived included; the screen filters).
 * @param exitStatuses latest honest exit state per session id; missing ids
 *   render as [ExitStatus.Unchecked], never as verified.
 * @param serviceNames optional service label per session id for the subtitle.
 */
@Composable
fun IdentitiesHomeScreen(
    identities: List<Session>,
    onOpenIdentity: (Session) -> Unit,
    onCreateIdentity: (CreateIdentityDraft) -> Unit,
    onTogglePin: (Session) -> Unit,
    onToggleArchive: (Session) -> Unit,
    modifier: Modifier = Modifier,
    onChangePhoto: (Session, String) -> Unit = { _, _ -> },
    onRemovePhoto: (Session) -> Unit = {},
    exitStatuses: Map<String, ExitStatus> = emptyMap(),
    serviceNames: Map<String, String> = emptyMap()
) {
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    var showCreateSheet by remember { mutableStateOf(false) }
    var showImportSheet by remember { mutableStateOf(false) }
    var photoTarget by remember { mutableStateOf<Session?>(null) }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val target = photoTarget
        photoTarget = null
        if (uri != null && target != null) onChangePhoto(target, uri.toString())
    }

    val visible = remember(identities, query, showArchived) {
        IdentityCatalog.visible(identities, query, includeArchived = showArchived)
    }
    val grouped = remember(visible) { groupVisibleIdentities(visible) }
    val archivedCount = remember(identities) { identities.count { it.isArchived } }
    val emptyState = identitiesEmptyState(
        totalCount = identities.size,
        visibleCount = visible.size,
        query = query,
        showArchived = showArchived,
        archivedCount = archivedCount
    )
    val existingGroups = remember(identities) {
        identities.mapNotNull { it.groupName?.trim()?.takeIf { g -> g.isNotEmpty() } }.distinct()
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { showCreateSheet = true },
                    modifier = Modifier.heightIn(min = 56.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(
                        text = "هوية جديدة",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    text = "هوياتي",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 16.dp)
                )
                Text(
                    text = "كل هوية حساب معزول ودولة خروج خاصة بها",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 14.dp)
                )

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("ابحث باسم الهوية أو المجموعة") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "مسح البحث")
                            }
                        }
                    } else {
                        null
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { showArchived = !showArchived }
                        .semantics(mergeDescendants = true) {
                            role = Role.Switch
                            contentDescription =
                                "إظهار الهويات المؤرشفة، العدد $archivedCount، " +
                                    if (showArchived) "مفعّل" else "غير مفعّل"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "إظهار المؤرشفة ($archivedCount)",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Switch(
                        checked = showArchived,
                        onCheckedChange = { showArchived = it }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    androidx.compose.material3.TextButton(
                        onClick = { showImportSheet = true },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("مخرج مستورد (WireGuard / SOCKS)")
                    }
                }

                when (emptyState) {
                    IdentitiesEmptyState.NONE -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 96.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            grouped.forEach { (groupName, sessions) ->
                                item(key = "group-${groupName ?: "ungrouped"}") {
                                    Text(
                                        text = groupName ?: "بلا مجموعة",
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                                    )
                                }
                                items(sessions, key = { it.id }) { session ->
                                    IdentityCard(
                                        session = session,
                                        exitStatus = exitStatuses[session.id]
                                            ?: ExitStatus.Unchecked,
                                        serviceName = serviceNames[session.id],
                                        onOpen = { onOpenIdentity(session) },
                                        onTogglePin = { onTogglePin(session) },
                                        onToggleArchive = { onToggleArchive(session) },
                                        onChangePhoto = {
                                            photoTarget = session
                                            photoPicker.launch(
                                                PickVisualMediaRequest(
                                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                                )
                                            )
                                        },
                                        onRemovePhoto = { onRemovePhoto(session) }
                                    )
                                }
                            }
                        }
                    }
                    IdentitiesEmptyState.NO_IDENTITIES -> EmptyStateBox(
                        titleAr = "لا هويات بعد",
                        bodyAr = "أنشئ أول هوية: حساب معزول تمامًا بلونه ودولة خروجه، " +
                            "ولا يختلط بأي حساب آخر.",
                        actionLabelAr = "إنشاء أول هوية",
                        onAction = { showCreateSheet = true }
                    )
                    IdentitiesEmptyState.NO_SEARCH_RESULTS -> EmptyStateBox(
                        titleAr = "لا نتائج للبحث",
                        bodyAr = "لا هوية تطابق «${query.trim()}». جرّب اسمًا أو مجموعة أخرى.",
                        actionLabelAr = "مسح البحث",
                        onAction = { query = "" }
                    )
                    IdentitiesEmptyState.ALL_ARCHIVED_HIDDEN -> EmptyStateBox(
                        titleAr = "كل هوياتك مؤرشفة",
                        bodyAr = "الهويات المؤرشفة مخفية حاليًا. فعّل «إظهار المؤرشفة» لرؤيتها.",
                        actionLabelAr = "إظهار المؤرشفة",
                        onAction = { showArchived = true }
                    )
                }
            }
        }
    }

    if (showImportSheet) {
        ImportExitSheet(onDismiss = { showImportSheet = false })
    }

    if (showCreateSheet) {
        CreateIdentitySheet(
            onDismiss = { showCreateSheet = false },
            onCreate = onCreateIdentity,
            existingGroups = existingGroups
        )
    }
}

@Composable
private fun IdentityCard(
    session: Session,
    exitStatus: ExitStatus,
    serviceName: String?,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleArchive: () -> Unit,
    onChangePhoto: () -> Unit = {},
    onRemovePhoto: () -> Unit = {}
) {
    val appearance = remember(session.customColors) {
        IdentityAppearance.fromSession(session)
    }
    val route = remember(session.routeKind, session.routeCountry) {
        RouteChoice.fromSession(session)
    }
    val subtitle = listOfNotNull(
        serviceName?.takeIf { it.isNotBlank() },
        session.groupName?.trim()?.takeIf { it.isNotEmpty() },
        if (session.isArchived) "مؤرشفة" else null
    ).joinToString(" · ")

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (session.isArchived) Modifier.alpha(0.62f) else Modifier)
            .semantics(mergeDescendants = false) {
                role = Role.Button
                contentDescription = buildString {
                    append("هوية ${session.accountName}")
                    if (subtitle.isNotEmpty()) append("، $subtitle")
                    append("، دولة الخروج ${route.labelAr}")
                    if (session.isPinned) append("، مثبتة")
                    append("، اضغط للفتح")
                }
            },
        onClick = onOpen,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IdentityAvatar(
                name = session.accountName,
                colorHex = appearance.colorHex,
                symbol = appearance.avatarSymbol,
                size = 54.dp,
                photoPath = session.avatarPhotoPath
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.accountName,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                ExitBadge(
                    routeKind = route.kind,
                    routeCountry = route.countryCode,
                    status = exitStatus
                )
            }
            Column {
                IconButton(onClick = onChangePhoto, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Filled.PhotoCamera,
                        contentDescription = "تغيير صورة هوية ${session.accountName} من المعرض",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (session.avatarPhotoPath != null) {
                    IconButton(onClick = onRemovePhoto, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "حذف صورة هوية ${session.accountName}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(onClick = onTogglePin, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (session.isPinned) {
                            Icons.Filled.PushPin
                        } else {
                            Icons.Outlined.PushPin
                        },
                        contentDescription = if (session.isPinned) {
                            "إلغاء تثبيت هوية ${session.accountName}"
                        } else {
                            "تثبيت هوية ${session.accountName}"
                        },
                        tint = if (session.isPinned) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(onClick = onToggleArchive, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (session.isArchived) {
                            Icons.Filled.Unarchive
                        } else {
                            Icons.Filled.Archive
                        },
                        contentDescription = if (session.isArchived) {
                            "إخراج هوية ${session.accountName} من الأرشيف"
                        } else {
                            "أرشفة هوية ${session.accountName}"
                        },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyStateBox(
    titleAr: String,
    bodyAr: String,
    actionLabelAr: String,
    onAction: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 80.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .padding(horizontal = 24.dp, vertical = 28.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = "$titleAr. $bodyAr"
                }
        ) {
            Text(
                text = titleAr,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = bodyAr,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 52.dp)
            ) {
                Text(actionLabelAr)
            }
        }
    }
}
