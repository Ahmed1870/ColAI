package me.gomaaintelligence.browser.feature.identities

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.gomaaintelligence.browser.core.model.RouteKind

/**
 * Thumb bottom bar for one identity's tab: back/forward, address pill,
 * reload, and the country button (flag + name) that opens [CountryPickerSheet].
 *
 * Picking a country fires [onSwitchRoute] once; the coordinator switches THIS
 * identity's route and reloads the same page — other tabs are untouched.
 * [exitStatus] is rendered honestly via [ExitBadge]: no green before a real
 * exit check. All touch targets are at least 48dp.
 */
@Composable
fun IdentityBottomBar(
    currentRoute: RouteChoice,
    exitStatus: ExitStatus,
    onSwitchRoute: (kind: RouteKind, countryCode: String?) -> Unit,
    modifier: Modifier = Modifier,
    addressText: String? = null,
    onAddressClick: (() -> Unit)? = null,
    /** Address-bar submit: any site/search opens in this same identity. */
    onNavigate: ((String) -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    onReload: (() -> Unit)? = null,
    availableCountryCodes: Set<String>? = null,
    identityName: String? = null,
    identityColorHex: String? = null,
    identitySymbol: String? = null,
    identityPhotoPath: String? = null
) {
    var showCountryPicker by remember { mutableStateOf(false) }
    var editingAddress by remember { mutableStateOf(false) }
    var addressDraft by remember { mutableStateOf("") }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (identityName != null) {
                        IdentityAvatar(
                            name = identityName,
                            colorHex = identityColorHex,
                            symbol = identitySymbol,
                            size = 40.dp,
                            photoPath = identityPhotoPath
                        )
                    }
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "رجوع"
                            )
                        }
                    }
                    if (onForward != null) {
                        IconButton(onClick = onForward, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = "تقدم"
                            )
                        }
                    }

                    // Address pill: tap to type any site/search; it opens
                    // inside this same identity, never externally.
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .then(
                                if (onNavigate != null && !editingAddress) {
                                    Modifier.clickable {
                                        addressDraft = addressText.orEmpty()
                                        editingAddress = true
                                    }
                                } else if (onAddressClick != null) {
                                    Modifier.clickable(onClick = onAddressClick)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 14.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription = "العنوان: ${addressText ?: "ابحث أو اكتب عنوانًا"}"
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (editingAddress && onNavigate != null) {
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
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            Text(
                                text = addressText ?: "ابحث أو اكتب عنوانًا",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (addressText != null) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (onReload != null) {
                        IconButton(onClick = onReload, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "إعادة تحميل الصفحة"
                            )
                        }
                    }

                    // Country button: flag + name, opens the picker.
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .clickable { showCountryPicker = true }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                contentDescription =
                                    "زر دولة الخروج، الحالية ${currentRoute.labelAr}، " +
                                        "اضغط لتغيير دولة هذه الهوية فقط"
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = currentRoute.flagEmoji,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = currentRoute.displayNameAr,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1
                        )
                    }
                }

                ExitBadge(
                    routeKind = currentRoute.kind,
                    routeCountry = currentRoute.countryCode,
                    status = exitStatus,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )
            }
        }
    }

    if (showCountryPicker) {
        CountryPickerSheet(
            currentRoute = currentRoute,
            onDismiss = { showCountryPicker = false },
            onSwitchRoute = onSwitchRoute,
            availableCountryCodes = availableCountryCodes
        )
    }
}
