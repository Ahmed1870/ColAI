package me.gomaaintelligence.browser.feature.identities

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import me.gomaaintelligence.browser.core.security.EncryptedStorage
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
 * Country picker sheet: direct (Egypt) first, then Tor countries classified
 * strong (NL/DE/US/AT) then available, with an explicit honesty note.
 *
 * Selecting a row calls [onSwitchRoute] exactly once and dismisses; applying
 * the switch (epoch bump, reload of the same page only, exit check) is the
 * coordinator's job — this sheet performs no network work.
 *
 * [availableCountryCodes]: when the coordinator has live exit availability,
 * pass it and countries outside the set render disabled ("غير متاح حاليًا").
 * Null means "catalog as-is" and the honesty note covers the uncertainty.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CountryPickerSheet(
    currentRoute: RouteChoice,
    onDismiss: () -> Unit,
    onSwitchRoute: (kind: RouteKind, countryCode: String?) -> Unit,
    modifier: Modifier = Modifier,
    availableCountryCodes: Set<String>? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }
    val results = remember(query) { CountryCatalog.searchTorCountries(query) }
    val strong = results.filter { it.tier == TorTier.STRONG }
    val available = results.filter { it.tier == TorTier.AVAILABLE }
    val context = LocalContext.current
    val importedExits = remember {
        EncryptedStorage.getInstance(context).loadImportedExits()
    }
    var showImportSheet by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .navigationBarsPadding()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "دولة الخروج",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "الحالية: ${currentRoute.flagEmoji} ${currentRoute.labelAr}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "إغلاق منتقي الدولة"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("ابحث عن دولة") },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null)
                    },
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

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 520.dp)
                ) {
                    if (query.isBlank()) {
                        item(key = "direct") {
                            RouteRow(
                                flagEmoji = CountryCatalog.flagEmoji(
                                    CountryCatalog.DIRECT_COUNTRY_CODE
                                ),
                                titleAr = "مباشر — مصر",
                                subtitleAr = "خروجك الحقيقي من مصر، بلا Tor",
                                isSelected = currentRoute.kind == RouteKind.DIRECT,
                                isEnabled = true,
                                onClick = {
                                    onSwitchRoute(RouteKind.DIRECT, null)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    if (strong.isNotEmpty()) {
                        item(key = "strong-header") {
                            SectionHeader("Tor — دول قوية (مخارج كثيرة ومستقرة)")
                        }
                        items(strong, key = { "tor-${it.code}" }) { country ->
                            TorCountryRow(
                                country = country,
                                currentRoute = currentRoute,
                                availableCountryCodes = availableCountryCodes,
                                onPick = {
                                    onSwitchRoute(RouteKind.TOR, country.code)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    if (available.isNotEmpty()) {
                        item(key = "available-header") {
                            SectionHeader("Tor — دول متاحة (مخارج أقل)")
                        }
                        items(available, key = { "tor-${it.code}" }) { country ->
                            TorCountryRow(
                                country = country,
                                currentRoute = currentRoute,
                                availableCountryCodes = availableCountryCodes,
                                onPick = {
                                    onSwitchRoute(RouteKind.TOR, country.code)
                                    onDismiss()
                                }
                            )
                        }
                    }
                    if (query.isBlank()) {
                        item(key = "imported-header") {
                            SectionHeader("مخارجك المستوردة")
                        }
                        if (importedExits.isEmpty()) {
                            item(key = "imported-empty") {
                                Text(
                                    text = "لا مخارج مستوردة بعد — استورد WireGuard أو SOCKS5 خاصًا بك",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                            }
                        }
                        items(importedExits, key = { "imported-${it.displayName}" }) { exit ->
                            RouteRow(
                                flagEmoji = CountryCatalog.flagEmoji(exit.declaredCountry),
                                titleAr = exit.displayName,
                                subtitleAr = "مستورد — " +
                                    CountryCatalog.arabicName(exit.declaredCountry) +
                                    " · المحرك غير مفعّل بعد، التصفح متوقف بصدق",
                                isSelected = currentRoute.kind == RouteKind.IMPORTED &&
                                    currentRoute.countryCode == exit.declaredCountry,
                                isEnabled = true,
                                onClick = {
                                    onSwitchRoute(RouteKind.IMPORTED, exit.declaredCountry)
                                    onDismiss()
                                }
                            )
                        }
                        item(key = "imported-add") {
                            RouteRow(
                                flagEmoji = "➕",
                                titleAr = "استيراد مخرج جديد",
                                subtitleAr = "WireGuard ‏(.conf) أو socks5h:// — يُتحقق ويُحفظ مشفرًا",
                                isSelected = false,
                                isEnabled = true,
                                onClick = { showImportSheet = true }
                            )
                        }
                    }
                    if (results.isEmpty()) {
                        item(key = "no-results") {
                            Text(
                                text = "لا دولة بهذا الاسم في القائمة",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 24.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                TorHonestyNote()
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showImportSheet) {
        ImportExitSheet(onDismiss = { showImportSheet = false })
    }
}

@Composable
private fun TorCountryRow(
    country: ExitCountry,
    currentRoute: RouteChoice,
    availableCountryCodes: Set<String>?,
    onPick: () -> Unit
) {
    val isAvailableNow = availableCountryCodes == null ||
        country.code in availableCountryCodes
    RouteRow(
        flagEmoji = country.flagEmoji,
        titleAr = country.arabicName,
        subtitleAr = when {
            !isAvailableNow -> "Tor · غير متاح حاليًا"
            country.tier == TorTier.STRONG -> "Tor · مخارج قوية"
            else -> "Tor · مخارج متاحة"
        },
        isSelected = currentRoute.kind == RouteKind.TOR &&
            currentRoute.countryCode == country.code,
        isEnabled = isAvailableNow,
        onClick = onPick
    )
}

@Composable
private fun RouteRow(
    flagEmoji: String,
    titleAr: String,
    subtitleAr: String,
    isSelected: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit
) {
    val container = if (isSelected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(container)
            .then(
                if (isEnabled) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier.alpha(0.45f)
                }
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {
                role = Role.RadioButton
                selected = isSelected
                contentDescription = buildString {
                    append(titleAr)
                    append("، ")
                    append(subtitleAr)
                    if (isSelected) append("، مختارة حاليًا")
                    if (!isEnabled) append("، غير متاحة")
                }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = flagEmoji, style = MaterialTheme.typography.headlineSmall)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = titleAr,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitleAr,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
private fun SectionHeader(textAr: String) {
    Text(
        text = textAr,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)
    )
}

/** Shared honesty note: Tor limits stated plainly, never hidden. */
@Composable
internal fun TorHonestyNote(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f))
            .padding(12.dp)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    "تنبيه: Tor قد يُحظر من بعض المواقع أو يبطأ التصفح، " +
                        "والدولة لا تُعد مؤكدة حتى يثبتها فحص الخروج"
            },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = "Tor قد يُحظر من بعض المواقع (تحقق إضافي) أو يبطأ التصفح، " +
                "والدولة المطلوبة لا تُعد مؤكدة حتى يثبتها فحص الخروج الفعلي.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer
        )
    }
}

