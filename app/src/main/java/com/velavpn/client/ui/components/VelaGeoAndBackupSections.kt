package com.velavpn.client.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.backup.BackupRestoreMode
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBlue
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaLime
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText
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

@OptIn(ExperimentalLayoutApi::class)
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
    val haptics = LocalHapticFeedback.current
    var ipUrl by remember(geoSource, customGeoIpUrl) { mutableStateOf(customGeoIpUrl) }
    var siteUrl by remember(geoSource, customGeoSiteUrl) { mutableStateOf(customGeoSiteUrl) }

    SettingsSectionCard(title = "Geo-базы (Xray / sing-box)") {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GeoSource.entries.forEach { source ->
                val active = source == geoSource
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) VelaEmerald.copy(alpha = 0.18f) else VelaSurfaceHigh)
                        .border(
                            BorderStroke(1.dp, if (active) VelaEmerald else VelaBorder),
                            RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectGeoSource(source)
                        }
                        .padding(horizontal = 14.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = source.label,
                        color = if (active) VelaEmerald else VelaText,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }

        if (geoSource == GeoSource.CUSTOM) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = ipUrl,
                onValueChange = { ipUrl = it },
                label = { Text("geoip.dat URL", fontSize = 12.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VelaSurfaceHigh,
                    unfocusedContainerColor = VelaSurfaceHigh,
                    focusedBorderColor = VelaEmerald,
                    unfocusedBorderColor = VelaBorder,
                    focusedLabelColor = VelaEmerald,
                    unfocusedLabelColor = VelaMuted,
                    cursorColor = VelaEmerald,
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = siteUrl,
                onValueChange = { siteUrl = it },
                label = { Text("geosite.dat URL", fontSize = 12.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = VelaSurfaceHigh,
                    unfocusedContainerColor = VelaSurfaceHigh,
                    focusedBorderColor = VelaEmerald,
                    unfocusedBorderColor = VelaBorder,
                    focusedLabelColor = VelaEmerald,
                    unfocusedLabelColor = VelaMuted,
                    cursorColor = VelaEmerald,
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { onUpdateCustomGeoUrls(ipUrl.trim(), siteUrl.trim()) }) {
                    Text("Сохранить URL", color = VelaEmerald, fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        VelaCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                GeoStatusLine("geoip.dat", formatSize(geoIpBytes), VelaBlue)
                Spacer(Modifier.height(4.dp))
                GeoStatusLine("geosite.dat", formatSize(geoSiteBytes), VelaBlue)
                Spacer(Modifier.height(4.dp))
                GeoStatusLine(".srs rule-sets", "$ruleSetCount шт.", VelaLime)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (geoAssetsUpdatedAtMs > 0L)
                        "Обновлено: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                            .format(Date(geoAssetsUpdatedAtMs))
                    else "Встроенные / не обновлялись",
                    style = TextStyle(
                        color = if (geoAssetsUpdatedAtMs > 0L) VelaMuted else VelaAmber,
                        fontSize = 11.sp,
                        fontFeatureSettings = VELA_TNUM,
                    ),
                )
                if (lastGeoAutoSyncAtMs > 0L) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "Автообновление: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                            .format(Date(lastGeoAutoSyncAtMs)),
                        style = TextStyle(
                            color = VelaMuted,
                            fontSize = 11.sp,
                            fontFeatureSettings = VELA_TNUM,
                        ),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SettingsSwitchRow(
            icon = Icons.Rounded.Language,
            iconTint = VelaEmerald,
            title = "Автообновление Geo/SRS по Wi-Fi",
            subtitle = "Раз в 7 дней при зарядке / нормальном заряде батареи",
            checked = autoUpdateGeoEnabled,
            onCheckedChange = onToggleAutoUpdateGeo,
        )

        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onUpdateGeoAssets()
                },
                enabled = !isUpdatingGeoAssets,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VelaEmerald,
                    contentColor = Color(0xFF06180E),
                    disabledContainerColor = VelaEmerald.copy(alpha = 0.45f),
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                if (isUpdatingGeoAssets) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color(0xFF06180E),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Обновление…", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Text("Обновить", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            OutlinedButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onImportLocalGeoFile()
                },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaText),
                border = BorderStroke(1.dp, VelaBorder),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Text("Импорт .dat / .srs", fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun GeoStatusLine(label: String, value: String, accent: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = VelaMuted, fontSize = 12.sp)
        Text(
            text = value,
            style = TextStyle(
                color = accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = VELA_TNUM,
            ),
        )
    }
}

@Composable
fun BackupRestoreSectionCard(
    onExportBackup: (includeSubscriptionUrls: Boolean, encryptionPassword: String?) -> Unit,
    onPickRestoreBackupFile: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var includeSubs by remember { mutableStateOf(true) }
    var encryptBackup by remember { mutableStateOf(true) }
    var showEncryptDialog by remember { mutableStateOf(false) }
    var showUnencryptedBackupWarning by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordError by remember { mutableStateOf<String?>(null) }

    SettingsSectionCard(title = "Данные и резервная копия") {
        SettingsSwitchRow(
            icon = Icons.Rounded.Language,
            iconTint = VelaBlue,
            title = "Включить ссылки подписок",
            subtitle = "URL-ы серверов внутри файла бэкапа",
            checked = includeSubs,
            onCheckedChange = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                includeSubs = it
                if (it) encryptBackup = true
            }
        )

        VelaDivider()

        SettingsSwitchRow(
            icon = Icons.Rounded.CloudUpload,
            iconTint = if (encryptBackup) VelaEmerald else VelaAmber,
            title = "Зашифровать резервную копию паролем",
            subtitle = "AES-256-GCM + PBKDF2 (150 000 итераций); ключи зашифрованных подписок включаются только в шифрованный бэкап",
            checked = encryptBackup,
            onCheckedChange = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                encryptBackup = it
            }
        )

        VelaDivider()

        SettingsRow(
            icon = Icons.Rounded.CloudUpload,
            iconTint = VelaEmerald,
            title = "Экспорт настроек (JSON)",
            subtitle = "Подписки, правила, Split Tunneling, цепочки и избранное",
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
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
            }
        )

        VelaDivider()

        SettingsRow(
            icon = Icons.Rounded.Restore,
            iconTint = VelaLime,
            title = "Восстановить из файла",
            subtitle = "Открыть vela-backup-*.json через SAF (обычный или шифрованный)",
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onPickRestoreBackupFile()
            }
        )
    }

    if (showEncryptDialog) {
        AlertDialog(
            onDismissRequest = { showEncryptDialog = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            shape = RoundedCornerShape(18.dp),
            title = { Text("Пароль для шифрования", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Файл будет зашифрован AES-256-GCM. Без пароля восстановить данные невозможно.",
                        color = VelaMuted,
                        fontSize = 12.sp,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; passwordError = null },
                        label = { Text("Пароль") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it; passwordError = null },
                        label = { Text("Подтвердите пароль") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    passwordError?.let {
                        Text(text = it, color = VelaAmber, fontSize = 12.sp)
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
                    Text("Экспортировать", color = VelaEmerald, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEncryptDialog = false }) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }

    if (showUnencryptedBackupWarning) {
        AlertDialog(
            onDismissRequest = { showUnencryptedBackupWarning = false },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            shape = RoundedCornerShape(18.dp),
            title = {
                Text(
                    text = "Незашифрованная резервная копия",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Файл резервной копии не зашифрован и содержит URL подписок с токенами доступа (без ключей зашифрованных подписок). Не передавайте его в публичные чаты или открытые облака.",
                    color = VelaMuted,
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
                    Text("Экспортировать с URL", color = VelaAmber, fontWeight = FontWeight.SemiBold)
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
                        Text("Без URL", color = VelaEmerald)
                    }
                    TextButton(onClick = { showUnencryptedBackupWarning = false }) {
                        Text("Отмена", color = VelaMuted)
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
        containerColor = VelaSurface,
        titleContentColor = VelaText,
        textContentColor = VelaText,
        shape = RoundedCornerShape(18.dp),
        title = { Text("Зашифрованная резервная копия", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Введите пароль для расшифровки файла (vela-encrypted-backup-v1).",
                    color = VelaMuted,
                    fontSize = 12.sp,
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Пароль") },
                    singleLine = true,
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
                Text("Расшифровать", color = VelaEmerald, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = VelaMuted) }
        },
    )
}

@Composable
fun BackupRestoreModeDialog(
    onDismiss: () -> Unit,
    onChooseMode: (BackupRestoreMode) -> Unit,
) {
    val haptics = LocalHapticFeedback.current

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VelaSurface,
        titleContentColor = VelaText,
        textContentColor = VelaText,
        shape = RoundedCornerShape(18.dp),
        title = { Text("Как применить резервную копию?", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Объединение добавит отсутствующие элементы без дубликатов. " +
                        "Замена полностью перезапишет текущие настройки.",
                    color = VelaMuted,
                    fontSize = 12.sp
                )
                OptionButton(
                    label = "Объединить (без дубликатов)",
                    accent = VelaEmerald,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onChooseMode(BackupRestoreMode.MERGE)
                    }
                )
                OptionButton(
                    label = "Заменить текущие настройки",
                    accent = VelaAmber,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onChooseMode(BackupRestoreMode.REPLACE)
                    }
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена", color = VelaMuted) }
        }
    )
}

@Composable
private fun OptionButton(label: String, accent: Color, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text = label, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}