package me.gomaaintelligence.browser.feature.identities

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.gomaaintelligence.browser.core.model.RouteKind

/**
 * Create-identity sheet: name, colour from a palette, gallery photo or
 * avatar symbol-or-letter, optional group, optional initial exit country.
 * The photo picker is the system photo picker — no storage permission.
 *
 * On success [onCreate] receives a normalized [CreateIdentityDraft]; creating
 * the Session/container and copying the photo private is the coordinator's job.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateIdentitySheet(
    onDismiss: () -> Unit,
    onCreate: (CreateIdentityDraft) -> Unit,
    modifier: Modifier = Modifier,
    existingGroups: List<String> = emptyList()
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var name by remember { mutableStateOf("") }
    var colorHex by remember { mutableStateOf(IdentityPalette.default.hex) }
    var avatarSymbol by remember { mutableStateOf<String?>(null) }
    var groupName by remember { mutableStateOf("") }
    var initialRoute by remember { mutableStateOf<RouteChoice>(RouteChoice.Direct) }
    var showAllCountries by remember { mutableStateOf(false) }
    var attemptedCreate by remember { mutableStateOf(false) }
    var photoUri by remember { mutableStateOf<Uri?>(null) }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) photoUri = uri }

    val draft = CreateIdentityDraft(
        name = name,
        colorHex = colorHex,
        avatarSymbol = avatarSymbol,
        groupName = groupName,
        initialRoute = initialRoute,
        photoUri = photoUri?.toString()
    )
    val nameError = if (attemptedCreate && name.isBlank()) "اكتب اسمًا للهوية" else null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "هوية جديدة",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "إلغاء إنشاء الهوية"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Live preview: avatar + name as it will appear on the card.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    IdentityAvatar(
                        name = name.ifBlank { "هوية" },
                        colorHex = colorHex,
                        symbol = avatarSymbol,
                        size = 64.dp
                    )
                    Column {
                        Text(
                            text = name.ifBlank { "اسم الهوية" },
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${initialRoute.flagEmoji} ${initialRoute.labelAr}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("اسم الهوية") },
                    placeholder = { Text("مثال: Claude حساب 1") },
                    isError = nameError != null,
                    supportingText = if (nameError != null) {
                        { Text(nameError) }
                    } else {
                        null
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))
                SectionLabel("لون الهوية")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    IdentityPalette.colors.forEach { identityColor ->
                        val isSelected = identityColor.hex == colorHex
                        val swatch = parseHexColorOrNull(identityColor.hex)
                            ?.let { Color(it.toInt()) } ?: MaterialTheme.colorScheme.primary
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(
                                            width = 3.dp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            shape = CircleShape
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { colorHex = identityColor.hex }
                                .semantics(mergeDescendants = true) {
                                    role = Role.RadioButton
                                    selected = isSelected
                                    contentDescription = "لون ${identityColor.arabicName}" +
                                        if (isSelected) "، مختار" else ""
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                SectionLabel("صورة الهوية — من المعرض أو رمز أو حرف الاسم")
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = photoUri != null,
                        onClick = {
                            photoPicker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        label = {
                            Text(
                                if (photoUri != null) "تغيير صورة المعرض" else "اختيار صورة من المعرض"
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    if (photoUri != null) {
                        FilterChip(
                            selected = false,
                            onClick = { photoUri = null },
                            label = { Text("حذف الصورة") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = avatarSymbol == null,
                        onClick = { avatarSymbol = null },
                        label = { Text("حرف الاسم (${avatarLetter(name.ifBlank { "هوية" })})") },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    IdentityAvatarSymbols.symbols.forEach { symbol ->
                        FilterChip(
                            selected = avatarSymbol == symbol,
                            onClick = { avatarSymbol = symbol },
                            label = { Text(symbol) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = "رمز $symbol" +
                                        if (avatarSymbol == symbol) "، مختار" else ""
                                }
                        )
                    }
                }
                Text(
                    text = "الصورة تُنسخ داخل التطبيق مصغّرة وبلا بيانات موقع، " +
                        "وإن لم تختر صورة فالرمز أو الحرف بلونك هو الصورة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )

                Spacer(modifier = Modifier.height(16.dp))
                OutlinedTextField(
                    value = groupName,
                    onValueChange = { groupName = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("المجموعة (اختياري)") },
                    placeholder = { Text("مثال: شغل، بحث، تسوق") }
                )
                val groupSuggestions = existingGroups
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                if (groupSuggestions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        groupSuggestions.forEach { group ->
                            FilterChip(
                                selected = groupName.trim() == group,
                                onClick = { groupName = group },
                                label = { Text(group) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                SectionLabel("دولة الخروج الابتدائية (اختياري)")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = initialRoute.kind == RouteKind.DIRECT,
                        onClick = { initialRoute = RouteChoice.Direct },
                        label = { Text("🇪🇬 مباشر — مصر") },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    val countries = if (showAllCountries) {
                        CountryCatalog.allTorCountries
                    } else {
                        CountryCatalog.strongTorCountries
                    }
                    countries.forEach { country ->
                        val choice = RouteChoice.tor(country.code)
                        FilterChip(
                            selected = initialRoute == choice,
                            onClick = { initialRoute = choice },
                            label = { Text("${country.flagEmoji} Tor — ${country.arabicName}") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                TextButton(
                    onClick = { showAllCountries = !showAllCountries },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (showAllCountries) "إخفاء باقي الدول" else "كل دول Tor المتاحة")
                }
                if (initialRoute.kind != RouteKind.DIRECT) {
                    TorHonestyNote()
                    Spacer(modifier = Modifier.height(8.dp))
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        attemptedCreate = true
                        if (draft.validationErrorAr() == null) {
                            onCreate(draft.normalized())
                            onDismiss()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = "إنشاء الهوية",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun SectionLabel(textAr: String) {
    Text(
        text = textAr,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}
