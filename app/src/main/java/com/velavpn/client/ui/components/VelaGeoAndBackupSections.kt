package com.velavpn.client.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.backup.BackupRestoreMode
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.ui.theme.VelaColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "0 КБ"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f КБ", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f МБ", mb)
    return String.format(Locale.US, "%.2f ГБ", mb / 1024.0)
}

@Composable
fun GeoManagerSectionCard(
    geoSource: GeoSource,
    customGeoIpUrl: String,
    customGeoSiteUrl: String,
    geoIpBytes: Long,
    geoSiteBytes: Long,
    ruleSetCount: Int,
    geoAssetsUpdatedAtMs: Long,
    isUpdatingGeoAssets: Boolean,
    autoUpdateGeoEnabled: Boolean = true,
    lastGeoAutoSyncAtMs: Long = 0L,
    onToggleAutoUpdateGeo: (Boolean) -> Unit = {},
    onSelectGeoSource: (GeoSource) -> Unit,
    onUpdateCustomGeoUrls: (String, String) -> Unit,
    onUpdateGeoAssets: () -> Unit,
    onImportLocalGeoFile: () -> Unit,
) {
    var ipUrl by remember(geoSource, customGeoIpUrl) { mutableStateOf(customGeoIpUrl) }
    var siteUrl by remember(geoSource, customGeoSiteUrl) { mutableStateOf(customGeoSiteUrl) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Source chips in horizontal scroll with generous pill padding
        Column {
            VelaSectionLabel(text = "Источник")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GeoSource.entries.forEach { source ->
                    val chipLabel = when (source) {
                        GeoSource.RUNETFREEDOM -> "runetfreedom"
                        GeoSource.LOYALSOLDIER -> "Loyalsoldier"
                        GeoSource.V2FLY -> "v2fly"
                        GeoSource.CUSTOM -> "Свой"
                    }
                    VelaPillChip(
                        label = chipLabel,
                        selected = source == geoSource,
                        horizontalPadding = 18.dp,
                        onClick = { onSelectGeoSource(source) },
                    )
                }
            }
        }

        if (geoSource == GeoSource.CUSTOM) {
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
            ) {
                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VelaColors.SurfaceElevated,
                    unfocusedContainerColor = VelaColors.SurfaceElevated,
                    focusedBorderColor = VelaColors.AccentEmerald,
                    unfocusedBorderColor = VelaColors.BorderSubtle,
                    focusedLabelColor = VelaColors.AccentEmerald,
                    unfocusedLabelColor = VelaColors.TextSecondary,
                    focusedTextColor = VelaColors.TextPrimary,
                    unfocusedTextColor = VelaColors.TextPrimary,
                    cursorColor = VelaColors.AccentEmerald,
                )
                OutlinedTextField(
                    value = ipUrl,
                    onValueChange = { ipUrl = it },
                    label = { Text("geoip.dat URL", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = siteUrl,
                    onValueChange = { siteUrl = it },
                    label = { Text("geosite.dat URL", fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { onUpdateCustomGeoUrls(ipUrl.trim(), siteUrl.trim()) }) {
                        Text("Сохранить URL", color = VelaColors.AccentEmerald, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Files status card
        Column {
            VelaSectionLabel(text = "Файлы")
            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                VelaKeyValueRow(label = "geoip.dat", value = formatSize(geoIpBytes))
                VelaGroupedDivider()
                VelaKeyValueRow(label = "geosite.dat", value = formatSize(geoSiteBytes))
                VelaGroupedDivider()
                VelaKeyValueRow(label = "Наборы .srs", value = "$ruleSetCount шт.")
                VelaGroupedDivider()
                VelaKeyValueRow(
                    label = "Обновлено",
                    value = if (geoAssetsUpdatedAtMs > 0L) {
                        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(Date(geoAssetsUpdatedAtMs))
                    } else {
                        "Встроенные"
                    },
                    valueColor = if (geoAssetsUpdatedAtMs > 0L) VelaColors.TextPrimary else VelaColors.WarningAmber,
                )
                if (lastGeoAutoSyncAtMs > 0L) {
                    VelaGroupedDivider()
                    VelaKeyValueRow(
                        label = "Автообновление",
                        value = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US).format(Date(lastGeoAutoSyncAtMs)),
                    )
                }
            }
        }

        // Primary and secondary actions
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VelaPrimaryPillButton(
                text = if (isUpdatingGeoAssets) "Обновление…" else "Обновить базы",
                loading = isUpdatingGeoAssets,
                onClick = onUpdateGeoAssets,
            )
            VelaSecondaryPillButton(
                text = "Импорт .dat / .srs",
                onClick = onImportLocalGeoFile,
                modifier = Modifier.fillMaxWidth(),
                height = 52.dp,
                fontSizeSp = 15f,
            )
        }

        // Auto update section
        Column {
            VelaSectionLabel(text = "Автоматически")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Refresh,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Обновлять по Wi-Fi",
                    subtitle = "Раз в 7 дней при нормальном заряде батареи",
                    checked = autoUpdateGeoEnabled,
                    onCheckedChange = onToggleAutoUpdateGeo,
                )
            }
        }
    }
}

@Composable
fun BackupRestoreSectionCard(
    onExportBackup: (includeSubscriptionUrls: Boolean, encryptionPassword: String?) -> Unit,
    onPickRestoreBackupFile: () -> Unit,
) {
    var includeSubs by remember { mutableStateOf(true) }
    var encryptBackup by remember { mutableStateOf(true) }
    var showEncryptDialog by remember { mutableStateOf(false) }
    var showUnencryptedBackupWarning by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column {
            VelaSectionLabel(text = "Что сохранить")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Link,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Ссылки подписок",
                    subtitle = "URL-адреса серверов внутри файла копии",
                    checked = includeSubs,
                    onCheckedChange = {
                        includeSubs = it
                        if (it) encryptBackup = true
                    },
                )
                VelaGroupedDivider(horizontalPadding = 0.dp)
                SettingsSwitchRow(
                    icon = Icons.Rounded.Lock,
                    iconTint = if (encryptBackup) VelaColors.AccentEmerald else VelaColors.WarningAmber,
                    title = "Защитить паролем",
                    subtitle = "Шифрование AES-256-GCM + PBKDF2",
                    checked = encryptBackup,
                    onCheckedChange = { encryptBackup = it },
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VelaPrimaryPillButton(
                text = "Создать копию",
                onClick = {
                    when {
                        encryptBackup -> {
                            password = ""
                            confirmPassword = ""
                            passwordError = null
                            showEncryptDialog = true
                        }
                        includeSubs -> showUnencryptedBackupWarning = true
                        else -> onExportBackup(false, null)
                    }
                },
            )
            VelaSecondaryPillButton(
                text = "Восстановить из файла",
                onClick = onPickRestoreBackupFile,
                modifier = Modifier.fillMaxWidth(),
                height = 52.dp,
                fontSizeSp = 15f,
            )
        }

        Text(
            text = "Сохраняются подписки, правила маршрутизации, Split Tunneling, цепочки и избранное. Ключи зашифрованных подписок включаются только в копию с паролем.",
            color = VelaColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
    }

    if (showEncryptDialog) {
        AlertDialog(
            onDismissRequest = { showEncryptDialog = false },
            containerColor = VelaColors.SurfaceCard,
            titleContentColor = VelaColors.TextPrimary,
            textContentColor = VelaColors.TextPrimary,
            shape = RoundedCornerShape(24.dp),
            title = { Text("Пароль для шифрования", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Файл будет зашифрован AES-256-GCM. Без пароля восстановить данные невозможно.",
                        color = VelaColors.TextSecondary,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; passwordError = null },
                        label = { Text("Пароль") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it; passwordError = null },
                        label = { Text("Подтвердите пароль") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    passwordError?.let {
                        Text(text = it, color = VelaColors.WarningAmber, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when {
                            password.length < 4 -> passwordError = "Введите пароль длиной от 4 символов"
                            password != confirmPassword -> passwordError = "Пароли не совпадают"
                            else -> {
                                val chosen = password
                                showEncryptDialog = false
                                onExportBackup(includeSubs, chosen)
                            }
                        }
                    },
                ) {
                    Text("Экспортировать", color = VelaColors.AccentEmerald, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEncryptDialog = false }) {
                    Text("Отмена", color = VelaColors.TextSecondary)
                }
            },
        )
    }

    if (showUnencryptedBackupWarning) {
        AlertDialog(
            onDismissRequest = { showUnencryptedBackupWarning = false },
            containerColor = VelaColors.SurfaceCard,
            titleContentColor = VelaColors.TextPrimary,
            textContentColor = VelaColors.TextPrimary,
            shape = RoundedCornerShape(24.dp),
            title = { Text("Незашифрованная копия", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Файл не зашифрован и содержит URL подписок с токенами доступа. Не передавайте его в публичные чаты или открытые облака.",
                    color = VelaColors.TextSecondary,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showUnencryptedBackupWarning = false
                        onExportBackup(true, null)
                    },
                ) {
                    Text("Экспортировать", color = VelaColors.WarningAmber, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showUnencryptedBackupWarning = false
                            onExportBackup(false, null)
                        },
                    ) {
                        Text("Без URL", color = VelaColors.AccentEmerald)
                    }
                    TextButton(onClick = { showUnencryptedBackupWarning = false }) {
                        Text("Отмена", color = VelaColors.TextSecondary)
                    }
                }
            },
        )
    }
}

@Composable
fun BackupPasswordPromptDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaColors.SurfaceCard,
        titleContentColor = VelaColors.TextPrimary,
        textContentColor = VelaColors.TextPrimary,
        shape = RoundedCornerShape(24.dp),
        title = { Text("Зашифрованная копия", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Введите пароль для расшифровки файла (vela-encrypted-backup-v1).",
                    color = VelaColors.TextSecondary,
                    fontSize = 12.sp,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Пароль") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = password.isNotEmpty(),
                onClick = { onConfirm(password) },
            ) {
                Text("Расшифровать", color = VelaColors.AccentEmerald, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = VelaColors.TextSecondary) }
        },
    )
}

@Composable
fun BackupRestoreModeDialog(
    onDismiss: () -> Unit,
    onChooseMode: (BackupRestoreMode) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaColors.SurfaceCard,
        titleContentColor = VelaColors.TextPrimary,
        textContentColor = VelaColors.TextPrimary,
        shape = RoundedCornerShape(24.dp),
        title = { Text("Как применить копию?", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Объединение добавит отсутствующие элементы без дубликатов. Замена полностью перезапишет текущие настройки.",
                    color = VelaColors.TextSecondary,
                    fontSize = 12.sp,
                )
                OptionButton(
                    label = "Объединить (без дубликатов)",
                    accent = VelaColors.AccentEmerald,
                    onClick = { onChooseMode(BackupRestoreMode.MERGE) },
                )
                OptionButton(
                    label = "Заменить текущие настройки",
                    accent = VelaColors.WarningAmber,
                    onClick = { onChooseMode(BackupRestoreMode.REPLACE) },
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = VelaColors.TextSecondary) }
        },
    )
}

@Composable
private fun OptionButton(label: String, accent: Color, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.65f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
        shape = RoundedCornerShape(50),
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}
