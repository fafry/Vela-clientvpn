package com.velavpn.client.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RuleFolder
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.nativebridge.RustCoreBridge
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.update.UpdateDownloadState
import com.velavpn.client.core.vpn.AppBypassPacks
import com.velavpn.client.core.vpn.BypassPackId
import com.velavpn.client.core.vpn.InstalledAppDescriptor
import com.velavpn.client.core.vpn.SplitTunnelPresets
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VelaTunCoreEngine
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.velavpn.client.ui.InstalledAppItem
import com.velavpn.client.ui.components.AsyncAppIcon
import com.velavpn.client.ui.components.BackupRestoreSectionCard
import com.velavpn.client.ui.components.GeoManagerSectionCard
import com.velavpn.client.ui.components.SettingsRow
import com.velavpn.client.ui.components.SettingsSectionCard
import com.velavpn.client.ui.components.SettingsSwitchRow
import com.velavpn.client.ui.components.ServerDisplayFormatter
import com.velavpn.client.ui.components.VELA_TNUM
import com.velavpn.client.ui.components.VelaCard
import com.velavpn.client.ui.components.VelaDivider
import com.velavpn.client.ui.components.bounceClick
import com.velavpn.client.ui.theme.VelaActiveBorder
import com.velavpn.client.ui.theme.VelaActiveFill
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBlue
import com.velavpn.client.ui.theme.VelaBorder
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaLime
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaRed
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaSurfaceHigh
import com.velavpn.client.ui.theme.VelaText

@Composable
internal fun SplitTunnelSubscreen(
    splitMode: SplitTunnelMode,
    splitPackages: Set<String>,
    installedApps: List<InstalledAppItem>,
    isLockdownEnabled: Boolean = false,
    onSetSplitMode: (SplitTunnelMode) -> Unit,
    onToggleAppPackage: (String, Boolean) -> Unit,
    onToggleAppPack: (Set<String>) -> Unit,
    onApplyRuBanksGovPreset: () -> Unit = {},
    onClearAllSplitPackages: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var showOnlySelected by rememberSaveable { mutableStateOf(false) }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    val descriptors = remember(installedApps) {
        installedApps.map { InstalledAppDescriptor(it.packageName, it.isSystem) }
    }
    val installedPackageNames = remember(installedApps) {
        installedApps.map { it.packageName }.toSet()
    }
    val presetResultPreview = remember(splitPackages, installedPackageNames) {
        SplitTunnelPresets.applyRuBanksAndGov(splitPackages, installedPackageNames)
    }
    val filteredApps = remember(installedApps, query, splitPackages, showOnlySelected, showSystemApps) {
        val q = query.trim().lowercase()
        installedApps.filter { app ->
            if (!showSystemApps && app.isSystem && !splitPackages.contains(app.packageName)) return@filter false
            if (showOnlySelected && !splitPackages.contains(app.packageName)) return@filter false
            q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
        }.sortedByDescending { splitPackages.contains(it.packageName) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (isLockdownEnabled) {
            item(key = "lockdown_warning", contentType = "warning") {
                VelaCard(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 16.dp,
                    containerColor = VelaAmber.copy(alpha = 0.14f),
                    borderColor = VelaAmber.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = "Режим Android Lockdown активен: система ограничивает исключения приложений, поэтому трафик вне VPN может быть заблокирован.",
                        color = VelaAmber,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        item(key = "split_mode", contentType = "split_mode") {
            SettingsSectionCard(title = "Режим фильтрации") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SubscreenChoiceChip(
                        label = "Исключать выбранные",
                        selected = splitMode == SplitTunnelMode.EXCLUDE_SELECTED,
                        modifier = Modifier.weight(1f),
                        onClick = { onSetSplitMode(SplitTunnelMode.EXCLUDE_SELECTED) },
                    )
                    SubscreenChoiceChip(
                        label = "Только выбранные",
                        selected = splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                        modifier = Modifier.weight(1f),
                        onClick = { onSetSplitMode(SplitTunnelMode.INCLUDE_ONLY_SELECTED) },
                    )
                }
            }
        }

        item(key = "split_packs", contentType = "split_packs") {
            SettingsSectionCard(title = "Пресеты и быстрые паки") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = presetResultPreview.matchedInstalledCount > 0 && presetResultPreview.addedCount == 0,
                        enabled = presetResultPreview.matchedInstalledCount > 0,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onApplyRuBanksGovPreset()
                        },
                        label = {
                            val suffix = if (presetResultPreview.addedCount > 0) {
                                "+${presetResultPreview.addedCount}"
                            } else {
                                "${presetResultPreview.matchedInstalledCount}"
                            }
                            Text(
                                "${SplitTunnelPresets.PRESET_RU_BANKS_GOV_TITLE} ($suffix)",
                                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = VELA_TNUM),
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = VelaSurfaceHigh,
                            labelColor = VelaMuted,
                            selectedContainerColor = VelaActiveFill,
                            selectedLabelColor = VelaEmerald,
                        ),
                    )
                    BypassPackId.entries.forEach { packId ->
                        val packInstalled = remember(descriptors, packId) {
                            AppBypassPacks.installedPackagesForPack(packId, descriptors)
                        }
                        val (selectedCount, totalCount) = remember(packInstalled, splitPackages) {
                            AppBypassPacks.selectedCountInPack(packInstalled, splitPackages)
                        }
                        val allSelected = totalCount > 0 && selectedCount == totalCount
                        FilterChip(
                            selected = allSelected,
                            enabled = totalCount > 0,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onToggleAppPack(packInstalled)
                            },
                            label = {
                                Text(
                                    "${packId.title} ($selectedCount/$totalCount)",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = VELA_TNUM),
                                )
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = VelaSurfaceHigh,
                                labelColor = VelaMuted,
                                selectedContainerColor = VelaActiveFill,
                                selectedLabelColor = VelaEmerald,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = totalCount > 0,
                                selected = allSelected,
                                borderColor = VelaBorder,
                                selectedBorderColor = VelaActiveBorder,
                            ),
                        )
                    }
                }
                if (splitPackages.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onClearAllSplitPackages()
                        }) {
                            Text("Сбросить всё (${splitPackages.size})", color = VelaRed, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        item(key = "split_search", contentType = "search") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск приложения или пакета", color = VelaMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, null, tint = VelaMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = VelaSurface,
                        unfocusedContainerColor = VelaSurface,
                        focusedBorderColor = VelaEmerald,
                        unfocusedBorderColor = VelaBorder,
                        focusedTextColor = VelaText,
                        unfocusedTextColor = VelaText,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = !showOnlySelected,
                        onClick = { showOnlySelected = false },
                        label = { Text("Все") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VelaActiveFill,
                            selectedLabelColor = VelaEmerald,
                        ),
                    )
                    FilterChip(
                        selected = showOnlySelected,
                        onClick = { showOnlySelected = true },
                        label = { Text("Выбранные (${splitPackages.size})") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VelaActiveFill,
                            selectedLabelColor = VelaEmerald,
                        ),
                    )
                    FilterChip(
                        selected = showSystemApps,
                        onClick = { showSystemApps = !showSystemApps },
                        label = { Text("Показать системные") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = VelaActiveFill,
                            selectedLabelColor = VelaEmerald,
                        ),
                    )
                }
            }
        }

        items(filteredApps, key = { it.packageName }, contentType = { "installed_app" }) { app ->
            val checked = splitPackages.contains(app.packageName)
            VelaCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AsyncAppIcon(
                        packageName = app.packageName,
                        appLabel = app.label,
                        modifier = Modifier.size(36.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                    ) {
                        Text(
                            text = app.label,
                            color = VelaText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = app.packageName,
                            color = VelaMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Switch(
                        checked = checked,
                        onCheckedChange = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleAppPackage(app.packageName, it)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF062013),
                            checkedTrackColor = VelaEmerald,
                            uncheckedThumbColor = VelaMuted,
                            uncheckedTrackColor = VelaSurfaceHigh,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun AppearanceSubscreen(
    showTechDetails: Boolean,
    onToggleShowTechDetails: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Списки и детализация") {
            SettingsSwitchRow(
                icon = if (showTechDetails) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                iconTint = if (showTechDetails) VelaLime else VelaMuted,
                title = "Показывать технические детали",
                subtitle = "Протокол, транспорт, REALITY/TLS и активное ядро",
                checked = showTechDetails,
                onCheckedChange = onToggleShowTechDetails,
            )
        }

        SettingsSectionCard(title = "Палитра интерфейса") {
            SettingsRow(
                icon = Icons.Rounded.Palette,
                iconTint = VelaEmerald,
                title = "Deep Emerald OLED",
                subtitle = "Контрастный тёмный OLED (#090C0B) с изумрудным акцентом (#4ADE80)",
            )
        }
    }
}

@Composable
internal fun ConnectionSubscreen(
    coreStrategy: CoreStrategy,
    hy2DefaultUpMbps: Int,
    hy2DefaultDownMbps: Int,
    autoFailoverEnabled: Boolean,
    autoConnectOnStart: Boolean,
    monthlyTrafficMonth: String = "",
    monthlyUplinkBytes: Long = 0L,
    monthlyDownlinkBytes: Long = 0L,
    onResetMonthlyTraffic: () -> Unit = {},
    onSelectCoreStrategy: (CoreStrategy) -> Unit,
    onUpdateHy2SpeedLimits: (Int, Int) -> Unit,
    onToggleAutoFailover: (Boolean) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onOpenLiveConnections: () -> Unit,
    onCheckRealIp: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Выбор ядра") {
            SubscreenChips(
                options = CoreStrategy.entries.map { it.name },
                selected = coreStrategy.name,
                onSelect = { onSelectCoreStrategy(CoreStrategy.valueOf(it)) },
                labelOf = { name ->
                    when (CoreStrategy.entries.firstOrNull { it.name == name }) {
                        CoreStrategy.AUTO -> "Авто"
                        CoreStrategy.PREFER_XRAY -> "Xray-core"
                        CoreStrategy.PREFER_SINGBOX -> "sing-box"
                        null -> name
                    }
                },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Hysteria 2 всегда работает на sing-box даже при приоритете Xray-core.",
                color = VelaMuted,
                fontSize = 12.sp,
            )
        }

        SettingsSectionCard(title = "Автоматизация и надёжность") {
            SettingsSwitchRow(
                icon = Icons.Rounded.SyncAlt,
                iconTint = VelaAmber,
                title = "Автопереключение при обрыве",
                subtitle = "Переходит на другой сервер после 2 сбоев (пауза 10 мин)",
                checked = autoFailoverEnabled,
                onCheckedChange = onToggleAutoFailover,
            )
            VelaDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Psychology,
                iconTint = VelaEmerald,
                title = "Автоподключение при запуске",
                subtitle = "Поднимает последний выбранный сервер при старте приложения",
                checked = autoConnectOnStart,
                onCheckedChange = onToggleAutoConnect,
            )
        }

        SettingsSectionCard(title = "Лимиты скорости Hysteria 2 (Мбит/с)") {
            var upText by remember(hy2DefaultUpMbps) { mutableStateOf(hy2DefaultUpMbps.toString()) }
            var downText by remember(hy2DefaultDownMbps) { mutableStateOf(hy2DefaultDownMbps.toString()) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = upText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }
                        upText = digits
                        digits.toIntOrNull()?.takeIf { it > 0 }?.let {
                            onUpdateHy2SpeedLimits(it, downText.toIntOrNull()?.takeIf { d -> d > 0 } ?: hy2DefaultDownMbps)
                        }
                    },
                    label = { Text("Отдача (Мбит/с)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(14.dp),
                    colors = subscreenFieldColors(),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focus ->
                            if (!focus.isFocused && (upText.toIntOrNull() ?: 0) <= 0) {
                                upText = hy2DefaultUpMbps.toString()
                            }
                        },
                )
                OutlinedTextField(
                    value = downText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }
                        downText = digits
                        digits.toIntOrNull()?.takeIf { it > 0 }?.let {
                            onUpdateHy2SpeedLimits(upText.toIntOrNull()?.takeIf { u -> u > 0 } ?: hy2DefaultUpMbps, it)
                        }
                    },
                    label = { Text("Загрузка (Мбит/с)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(14.dp),
                    colors = subscreenFieldColors(),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { focus ->
                            if (!focus.isFocused && (downText.toIntOrNull() ?: 0) <= 0) {
                                downText = hy2DefaultDownMbps.toString()
                            }
                        },
                )
            }
        }

        SettingsSectionCard(title = "Мониторинг и диагностика") {
            SettingsRow(
                icon = Icons.Rounded.Lan,
                iconTint = VelaEmerald,
                title = "Активные соединения",
                subtitle = "Список текущих подключений с быстрым исключением доменов",
                onClick = onOpenLiveConnections,
                trailing = {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = VelaMuted)
                },
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Public,
                iconTint = VelaBlue,
                title = "Проверить внешний IP",
                subtitle = "Запросить текущий IP / ASN через активное подключение",
                onClick = onCheckRealIp,
                trailing = {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = VelaMuted)
                },
            )
            VelaDivider()
            val monthLabel = monthlyTrafficMonth.ifBlank { "текущий месяц" }
            val monthTotal = formatBytesShort(monthlyDownlinkBytes + monthlyUplinkBytes)
            SettingsRow(
                icon = Icons.Rounded.CleaningServices,
                iconTint = VelaAmber,
                title = "Трафик за месяц ($monthLabel)",
                subtitle = "↓ ${formatBytesShort(monthlyDownlinkBytes)} · ↑ ${formatBytesShort(monthlyUplinkBytes)} · всего $monthTotal",
                onClick = onResetMonthlyTraffic,
                trailing = {
                    Text(
                        text = "Сбросить",
                        color = VelaAmber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
            )
        }
    }
}

private fun formatBytesShort(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f ГБ", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f МБ", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(java.util.Locale.US, "%.0f КБ", safe / 1024.0)
        else -> "$safe Б"
    }
}

@Composable
internal fun ProvidersSubscreen(
    hwid: String,
    userAgent: String,
    sendDeviceHeaders: Boolean,
    autoUpdateOnStart: Boolean,
    updateViaVpnEnabled: Boolean,
    onSelectUserAgent: (String) -> Unit,
    onToggleSendHeaders: (Boolean) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onToggleUpdateViaVpn: (Boolean) -> Unit,
    onOpenUrlSchemes: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val shortHwid = remember(hwid) { ServerDisplayFormatter.formatHwidMiddleEllipsis(hwid) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Идентификация устройства") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(VelaBlue.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = VelaBlue,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "HWID",
                        style = MaterialTheme.typography.bodyLarge,
                        color = VelaText,
                        maxLines = 1,
                    )
                    Text(
                        text = shortHwid,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = VELA_TNUM,
                        ),
                        color = VelaMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        clipboard.setText(AnnotatedString(hwid))
                    },
                ) {
                    Icon(Icons.Default.ContentCopy, "Копировать полный HWID", tint = VelaEmerald, modifier = Modifier.size(18.dp))
                }
            }
            VelaDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.RuleFolder,
                iconTint = VelaEmerald,
                title = "Отправлять HWID и модель устройства при обновлении подписок",
                subtitle = "Глобальная настройка; можно переопределить для конкретной подписки",
                checked = sendDeviceHeaders,
                onCheckedChange = onToggleSendHeaders,
            )
            VelaDivider()
            Text("User-Agent: $userAgent", color = VelaMuted, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            SubscreenChips(
                options = listOf("Vela/1.0 (Android)", "v2rayNG/1.9.10", "sing-box/1.11.0", "ClashMeta/1.18.0"),
                selected = userAgent,
                onSelect = onSelectUserAgent,
                labelOf = { it.substringBefore('/') },
            )
        }

        SettingsSectionCard(title = "Обновление подписок") {
            SettingsSwitchRow(
                icon = Icons.Rounded.CloudDownload,
                iconTint = VelaLime,
                title = "Обновлять при запуске",
                subtitle = "Автоматически синхронизировать подписки по расписанию провайдера",
                checked = autoUpdateOnStart,
                onCheckedChange = onToggleAutoUpdate,
            )
            VelaDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Dns,
                iconTint = VelaBlue,
                title = "Обновлять через VPN",
                subtitle = "Загружать подписки и базы через активный туннель",
                checked = updateViaVpnEnabled,
                onCheckedChange = onToggleUpdateViaVpn,
            )
            if (onOpenUrlSchemes != null) {
                VelaDivider()
                SettingsRow(
                    icon = Icons.Rounded.Link,
                    iconTint = VelaEmerald,
                    title = "Схемы URL-адресов",
                    subtitle = "vela://routing/, happ://, vless:// и другие",
                    onClick = onOpenUrlSchemes,
                    trailing = {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = VelaMuted)
                    },
                )
            }
        }
    }
}

@Composable
internal fun PingSubscreen(
    pingMode: PingMode,
    onSelectPingMode: (PingMode) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Метод замера задержки") {
            SubscreenChips(
                options = PingMode.entries.map { it.name },
                selected = pingMode.name,
                onSelect = { onSelectPingMode(PingMode.valueOf(it)) },
                labelOf = { if (it == PingMode.URL_TEST.name) "Real-Delay (HTTP 204)" else "TCP Connect" },
            )
        }

        SettingsSectionCard(title = "Параметры проверки") {
            SettingsRow(
                icon = Icons.Rounded.Speed,
                iconTint = VelaEmerald,
                title = "URL проверки 204",
                subtitle = "https://www.gstatic.com/generate_204",
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Bolt,
                iconTint = VelaAmber,
                title = "Таймаут запроса",
                subtitle = "4000 мс (TCP fallback для sing-box при статической проверке)",
            )
        }
    }
}

@Composable
internal fun GeoRoutingSubscreen(
    geoAssetsUpdatedAtMs: Long,
    isUpdatingGeoAssets: Boolean,
    autoUpdateGeoEnabled: Boolean = true,
    lastGeoAutoSyncAtMs: Long = 0L,
    onToggleAutoUpdateGeo: (Boolean) -> Unit = {},
    geoSource: GeoSource,
    customGeoIpUrl: String,
    customGeoSiteUrl: String,
    geoIpBytes: Long,
    geoSiteBytes: Long,
    ruleSetCount: Int,
    onSelectGeoSource: (GeoSource) -> Unit,
    onUpdateCustomGeoUrls: (String, String) -> Unit,
    onUpdateGeoAssets: () -> Unit,
    onImportLocalGeoFile: () -> Unit,
    onOpenRoutingScreen: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        GeoManagerSectionCard(
            geoSource = geoSource,
            customGeoIpUrl = customGeoIpUrl,
            customGeoSiteUrl = customGeoSiteUrl,
            geoIpBytes = geoIpBytes,
            geoSiteBytes = geoSiteBytes,
            ruleSetCount = ruleSetCount,
            geoAssetsUpdatedAtMs = geoAssetsUpdatedAtMs,
            isUpdatingGeoAssets = isUpdatingGeoAssets,
            autoUpdateGeoEnabled = autoUpdateGeoEnabled,
            lastGeoAutoSyncAtMs = lastGeoAutoSyncAtMs,
            onToggleAutoUpdateGeo = onToggleAutoUpdateGeo,
            onSelectGeoSource = onSelectGeoSource,
            onUpdateCustomGeoUrls = onUpdateCustomGeoUrls,
            onUpdateGeoAssets = onUpdateGeoAssets,
            onImportLocalGeoFile = onImportLocalGeoFile,
        )

        SettingsSectionCard(title = "Профили и правила маршрутизации") {
            SettingsRow(
                icon = Icons.AutoMirrored.Rounded.AltRoute,
                iconTint = VelaEmerald,
                title = "Открыть правила маршрутизации",
                subtitle = "Импорт vela://routing/ и happ://routing/, пресеты и свои правила",
                onClick = onOpenRoutingScreen,
                trailing = {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = VelaMuted)
                },
            )
        }
    }
}

@Composable
internal fun BackupSubscreen(
    onExportBackup: (includeSubscriptionUrls: Boolean, encryptionPassword: String?) -> Unit,
    onPickRestoreBackupFile: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BackupRestoreSectionCard(
            onExportBackup = onExportBackup,
            onPickRestoreBackupFile = onPickRestoreBackupFile,
        )
    }
}

@Composable
internal fun UrlSchemesSubscreen(
    onTestUrlScheme: (String) -> Unit,
) {
    var testInput by rememberSaveable { mutableStateOf("") }
    val supportedSchemes = listOf(
        "vela://routing/" to "Профили маршрутизации Vela",
        "happ://routing/" to "Совместимые профили маршрутизации Happ",
        "myvpn://add/<url>" to "Импорт подписки по deep link",
        "myvpn://crypt/<payload>" to "Зашифрованная подписка",
        "vless:// · vmess://" to "Прямой импорт нод Xray / sing-box",
        "hy2:// · hysteria2://" to "Узлы Hysteria 2",
        "trojan:// · ss://" to "Узлы Trojan и Shadowsocks",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Поддерживаемые схемы") {
            supportedSchemes.forEachIndexed { idx, (scheme, desc) ->
                SettingsRow(
                    icon = Icons.Rounded.Link,
                    iconTint = VelaEmerald,
                    title = scheme,
                    subtitle = desc,
                )
                if (idx < supportedSchemes.lastIndex) VelaDivider()
            }
        }

        SettingsSectionCard(title = "Быстрая проверка импорта") {
            OutlinedTextField(
                value = testInput,
                onValueChange = { testInput = it },
                placeholder = { Text("vela://routing/add/... или vless://...", color = VelaMuted) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = subscreenFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    val trimmed = testInput.trim()
                    if (trimmed.isNotEmpty()) onTestUrlScheme(trimmed)
                },
                enabled = testInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VelaEmerald,
                    contentColor = Color(0xFF062013),
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Проверить схему", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun LogsSubscreen(
    logs: List<String>,
    lastCrashText: String?,
    onClearLogs: () -> Unit,
    onClearLastCrash: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var logFilter by remember { mutableStateOf<LogSource?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SettingsSectionCard(title = "Управление журналом") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val text = logs.joinToString("\n").ifBlank { "Логи пока пусты." }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Экспорт логов"))
                    },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaBlue),
                    border = BorderStroke(1.dp, VelaBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Экспорт")
                }
                OutlinedButton(
                    onClick = onClearLogs,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = VelaRed),
                    border = BorderStroke(1.dp, VelaBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.CleaningServices, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Очистить")
                }
            }
            Spacer(Modifier.height(10.dp))
            SubscreenChips(
                options = listOf("ALL") + LogSource.entries.map { it.tag.trim('[', ']') },
                selected = logFilter?.tag?.trim('[', ']') ?: "ALL",
                onSelect = { tag ->
                    logFilter = if (tag == "ALL") null else LogSource.entries.firstOrNull { it.tag.trim('[', ']') == tag }
                },
            )
        }

        if (!lastCrashText.isNullOrBlank()) {
            VelaCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 18.dp,
                containerColor = VelaRed.copy(alpha = 0.10f),
                contentPadding = PaddingValues(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.BugReport, null, tint = VelaRed, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Последний краш", color = VelaRed, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    Row {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(lastCrashText)) }) {
                            Text("Копировать", fontSize = 12.sp)
                        }
                        TextButton(onClick = onClearLastCrash) {
                            Text("Скрыть", fontSize = 12.sp)
                        }
                    }
                }
                Text(
                    text = lastCrashText.take(2500),
                    color = VelaMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        val displayed = remember(logs, logFilter) {
            val f = if (logFilter == null) logs else logs.filter { it.contains(logFilter!!.tag) }
            f.takeLast(80)
        }
        Surface(
            color = VelaSurface,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, VelaBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = if (displayed.isEmpty()) "Логи пока не записаны." else displayed.joinToString("\n"),
                color = VelaMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(14.dp),
            )
        }
    }
}

@Composable
internal fun AboutSubscreen(
    autoCheckUpdatesEnabled: Boolean = true,
    availableUpdate: AvailableUpdate? = null,
    isCheckingUpdate: Boolean = false,
    updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    updateStatusMessage: String? = null,
    onToggleAutoCheckUpdates: (Boolean) -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadAndInstallUpdate: (AvailableUpdate) -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onInstallDownloadedUpdate: () -> Unit = {},
) {
    val velaTunVersion by produceState<String?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { VelaTunCoreEngine.probeVersionOrNull() }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Обновления (GitHub Releases)") {
            SettingsSwitchRow(
                icon = Icons.Rounded.CloudDownload,
                iconTint = VelaEmerald,
                title = "Автопроверка обновлений",
                subtitle = "Не чаще 1 раза в 24 часа при открытии приложения",
                checked = autoCheckUpdatesEnabled,
                onCheckedChange = onToggleAutoCheckUpdates,
            )
            VelaDivider()
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onCheckForUpdates,
                    enabled = !isCheckingUpdate && updateDownloadState !is UpdateDownloadState.Downloading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VelaEmerald,
                        contentColor = Color(0xFF062013),
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = if (isCheckingUpdate) "Проверка..." else "Проверить обновления",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (!updateStatusMessage.isNullOrBlank()) {
                Text(
                    text = updateStatusMessage,
                    color = VelaMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (availableUpdate != null) {
                Spacer(Modifier.height(10.dp))
                VelaDivider()
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Доступна Vela v${availableUpdate.version}",
                    color = VelaEmerald,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                )
                Text(
                    text = availableUpdate.apkAssetName,
                    color = VelaMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
                Spacer(Modifier.height(8.dp))
                when (updateDownloadState) {
                    is UpdateDownloadState.Downloading -> {
                        val total = updateDownloadState.totalBytes
                        val frac = if (total > 0L) (updateDownloadState.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                        if (frac != null) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { frac },
                                color = VelaEmerald,
                                trackColor = VelaSurfaceHigh,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            androidx.compose.material3.LinearProgressIndicator(
                                color = VelaEmerald,
                                trackColor = VelaSurfaceHigh,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = updateDownloadState.label,
                                color = VelaMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onCancelUpdateDownload) {
                                Text("Отмена", color = VelaRed)
                            }
                        }
                    }
                    is UpdateDownloadState.ReadyToInstall -> {
                        Button(
                            onClick = onInstallDownloadedUpdate,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VelaEmerald,
                                contentColor = Color(0xFF062013),
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Установить v${availableUpdate.version}", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    else -> {
                        Button(
                            onClick = { onDownloadAndInstallUpdate(availableUpdate) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VelaEmerald,
                                contentColor = Color(0xFF062013),
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Скачать и проверить SHA-256", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        SettingsSectionCard(title = "Vela VPN") {
            SettingsRow(
                icon = Icons.Rounded.Info,
                iconTint = VelaEmerald,
                title = "Версия приложения",
                subtitle = "Vela v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Memory,
                iconTint = if (RustCoreBridge.isNativeAvailable) VelaEmerald else VelaAmber,
                title = "Нативное ядро RustCore",
                subtitle = if (RustCoreBridge.isNativeAvailable) {
                    "libvela_core.so активно (${RustCoreBridge.loadStatusMessage})"
                } else {
                    "Фолбэк на Kotlin (${RustCoreBridge.loadStatusMessage})"
                },
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Bolt,
                iconTint = if (velaTunVersion != null) VelaEmerald else VelaAmber,
                title = "Прямой движок Vela TUN",
                subtitle = if (velaTunVersion != null) {
                    "Активен: $velaTunVersion (sing-tun / gVisor)"
                } else {
                    "Фолбэк на hev-socks5-tunnel (текущий ABI без libvelatunjni.so)"
                },
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Dns,
                iconTint = VelaBlue,
                title = "Сетевые ядра",
                subtitle = "Vela TUN (Go/gVisor) · Xray-core (libv2ray) · sing-box (libbox) · hev-socks5-tunnel",
            )
        }
    }
}

@Composable
private fun SubscreenChoiceChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) VelaActiveFill else VelaSurfaceHigh,
        border = BorderStroke(1.dp, if (selected) VelaActiveBorder else VelaBorder),
        onClick = onClick,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = if (selected) VelaEmerald else VelaMuted,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubscreenChips(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    labelOf: (String) -> String = { it },
) {
    val haptics = LocalHapticFeedback.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            val isSelected = option == selected
            FilterChip(
                selected = isSelected,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect(option)
                },
                label = {
                    Text(
                        text = labelOf(option),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = VELA_TNUM,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = VelaSurfaceHigh,
                    labelColor = VelaMuted,
                    selectedContainerColor = VelaActiveFill,
                    selectedLabelColor = VelaEmerald,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = VelaBorder,
                    selectedBorderColor = VelaActiveBorder,
                ),
            )
        }
    }
}

@Composable
private fun subscreenFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = VelaEmerald,
    unfocusedBorderColor = VelaBorder,
    focusedLabelColor = VelaEmerald,
    unfocusedLabelColor = VelaMuted,
    focusedTextColor = VelaText,
    unfocusedTextColor = VelaText,
    cursorColor = VelaEmerald,
    focusedContainerColor = VelaSurfaceHigh,
    unfocusedContainerColor = VelaSurfaceHigh,
)
