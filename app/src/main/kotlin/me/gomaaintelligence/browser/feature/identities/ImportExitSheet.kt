package me.gomaaintelligence.browser.feature.identities

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.gomaaintelligence.browser.core.network.ImportResult
import me.gomaaintelligence.browser.core.network.ImportedExit
import me.gomaaintelligence.browser.core.network.ImportedExitParser
import me.gomaaintelligence.browser.core.security.EncryptedStorage

/**
 * Import a user exit: WireGuard .conf (paste or file) or socks5h:// URI.
 * Validation is strict and Arabic; secrets go to encrypted storage only.
 *
 * Honesty: the sing-box/libbox engine is not embedded yet, so an imported
 * exit is stored and assignable, but identities using it stay blocked —
 * never silently direct — until the engine lands.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportExitSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = remember { EncryptedStorage.getInstance(context) }

    var exits by remember { mutableStateOf(storage.loadImportedExits()) }
    var name by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("") }
    var configText by remember { mutableStateOf("") }
    var errorAr by remember { mutableStateOf<String?>(null) }
    var successAr by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use {
                            it.bufferedReader(Charsets.UTF_8).readText()
                        }
                    }.getOrNull()
                }
                if (text.isNullOrBlank()) {
                    errorAr = "تعذّرت قراءة الملف — جرّب لصق الإعدادات نصًا"
                } else {
                    configText = text
                    errorAr = null
                }
            }
        }
    }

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
                        text = "مخرج مستورد",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "إغلاق استيراد المخرج"
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = "تنبيه: محرك المخرج المستورد غير مفعّل بعد"
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "المحرك غير مفعّل بعد: المخرج يُحفظ ويُسند للهوية، " +
                            "لكن تصفحها يبقى متوقفًا بصدق ولا يسقط للمباشر أبدًا حتى يصل المحرك.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (exits.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "مخارجك المستوردة",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    exits.forEach { exit ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${CountryCatalog.flagEmoji(exit.declaredCountry)} " +
                                    "${exit.displayName} — ${exitKindLabelAr(exit)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            TextButton(
                                onClick = {
                                    storage.removeImportedExit(exit.displayName)
                                    exits = storage.loadImportedExits()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("حذف")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("اسم المخرج") },
                    placeholder = { Text("مثال: سيرفري الألماني") }
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "دولة المخرج المعلنة",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CountryCatalog.strongTorCountries.forEach { c ->
                        FilterChip(
                            selected = country == c.code,
                            onClick = { country = c.code },
                            label = { Text("${c.flagEmoji} ${c.arabicName}") },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = country,
                    onValueChange = { country = it.uppercase().take(2) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("أو رمز دولة من حرفين (DE, NL, US…)") }
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = configText,
                    onValueChange = { configText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp),
                    label = { Text("إعدادات WireGuard ‏(.conf) أو رابط socks5h://") },
                    placeholder = { Text("[Interface]\nPrivateKey = …") }
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("اختيار ملف .conf من الجهاز")
                }

                errorAr?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                successAr?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = {
                        when (val result = ImportedExitParser.parse(configText, name, country)) {
                            is ImportResult.Ok -> {
                                storage.addImportedExit(result.exit)
                                exits = storage.loadImportedExits()
                                errorAr = null
                                successAr = "حُفظ المخرج «${result.exit.displayName}» مشفرًا. " +
                                    "أسنده من زر دولة الخروج داخل الهوية."
                                configText = ""
                            }
                            is ImportResult.Rejected -> {
                                successAr = null
                                errorAr = result.reasonAr
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = "تحقق واحفظ المخرج",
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

private fun exitKindLabelAr(exit: ImportedExit): String = when (exit) {
    is ImportedExit.WireGuard -> "WireGuard"
    is ImportedExit.Socks5 -> "SOCKS5"
}
