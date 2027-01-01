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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.nativebridge.RustCoreBridge
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.update.UpdateDownloadState
import com.velavpn.client.core.vpn.AppBypassPacks
import com.velavpn.client.core.vpn.BypassPackId
import com.velavpn.client.core.vpn.InstalledAppDescriptor
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.SplitTunnelPresets
import com.velavpn.client.core.vpn.VelaTunCoreEngine
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.ui.InstalledAppItem
import com.velavpn.client.ui.components.AsyncAppIcon
import com.velavpn.client.ui.components.BackupRestoreSectionCard
import com.velavpn.client.ui.components.GeoManagerSectionCard
import com.velavpn.client.ui.components.ServerDisplayFormatter
import com.velavpn.client.ui.components.SettingsRow
import com.velavpn.client.ui.components.SettingsSectionCard
import com.velavpn.client.ui.components.SettingsSwitchRow
import com.velavpn.client.ui.components.VelaCircleIconButton
import com.velavpn.client.ui.components.VelaDivider
import com.velavpn.client.ui.components.VelaGroupedCard
import com.velavpn.client.ui.components.VelaGroupedDivider
import com.velavpn.client.ui.components.VelaKeyValueRow
import com.velavpn.client.ui.components.VelaPillChip
import com.velavpn.client.ui.components.VelaPrimaryPillButton
import com.velavpn.client.ui.components.VelaSearchPillField
import com.velavpn.client.ui.components.VelaSecondaryPillButton
import com.velavpn.client.ui.components.VelaSectionLabel
import com.velavpn.client.ui.components.VelaSwitch
import com.velavpn.client.ui.theme.VelaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val LOG_TIMESTAMP_REGEX = Regex("^\\s*\\[?(\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?|\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2})]?")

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
    var query by rememberSaveable { mutableStateOf("") }
    var showOnlySelected by rememberSaveable { mutableStateOf(false) }
    var showSystemApps by rememberSaveable { mutableStateOf(false) }
    val descriptors = remember(installedApps) {
        installedApps.map { InstalledAppDescriptor(it.packageName, it.isSystem) }
    }
    val installedPackageNames = remember(installedApps) {
        installedApps.map { it.packageName }.toSet()
    }
    val presetPreview = remember(splitPackages, installedPackageNames) {
        SplitTunnelPresets.applyRuBanksAndGov(splitPackages, installedPackageNames)
    }
    // Refresh sort snapshot when filters change or bulk actions (clear all / preset / pack) mutate multiple entries,
    // while keeping single-row toggles pinned in place so rows don't jump out from under the finger.
    var lastSplitSnapshot by remember { mutableStateOf(splitPackages.toSet()) }
    var lastFilterKey by remember { mutableStateOf(Triple(showOnlySelected, showSystemApps, query)) }
    val currentFilterKey = Triple(showOnlySelected, showSystemApps, query)
    val initialSelectedSnapshot = if (
        currentFilterKey != lastFilterKey ||
        kotlin.math.abs(splitPackages.size - lastSplitSnapshot.size) > 1 ||
        (splitPackages.isEmpty() && lastSplitSnapshot.isNotEmpty())
    ) {
        splitPackages.toSet().also {
            lastSplitSnapshot = it
            lastFilterKey = currentFilterKey
        }
    } else {
        lastSplitSnapshot
    }
    val filteredApps = remember(installedApps, query, initialSelectedSnapshot, showOnlySelected, showSystemApps) {
        val q = query.trim().lowercase()
        installedApps.filter { app ->
            if (!showSystemApps && app.isSystem && !initialSelectedSnapshot.contains(app.packageName)) return@filter false
            if (showOnlySelected && !initialSelectedSnapshot.contains(app.packageName)) return@filter false
            q.isEmpty() ||
                app.label.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
        }.sortedByDescending { initialSelectedSnapshot.contains(it.packageName) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        if (isLockdownEnabled) {
            item(key = "lockdown_warning") {
                VelaGroupedCard(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    borderColor = VelaColors.WarningAmber.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = "Режим Android Lockdown активен: система ограничивает исключения приложений, трафик вне VPN может быть заблокирован.",
                        color = VelaColors.WarningAmber,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        // 2 mode pills
        item(key = "split_mode") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VelaPillChip(
                    label = "Все, кроме выбранных",
                    selected = splitMode == SplitTunnelMode.EXCLUDE_SELECTED,
                    onClick = { onSetSplitMode(SplitTunnelMode.EXCLUDE_SELECTED) },
                )
                VelaPillChip(
                    label = "Только выбранные",
                    selected = splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                    onClick = { onSetSplitMode(SplitTunnelMode.INCLUDE_ONLY_SELECTED) },
                )
            }
        }

        // Packs section
        item(key = "split_packs") {
            Column(modifier = Modifier.padding(bottom = 14.dp)) {
                VelaSectionLabel(text = "Наборы")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VelaPillChip(
                        label = SplitTunnelPresets.PRESET_RU_BANKS_GOV_TITLE,
                        selected = presetPreview.matchedInstalledCount > 0 && presetPreview.addedCount == 0,
                        enabled = presetPreview.matchedInstalledCount > 0,
                        onClick = onApplyRuBanksGovPreset,
                    )
                    BypassPackId.entries.forEach { packId ->
                        val packInstalled = remember(descriptors, packId) {
                            AppBypassPacks.installedPackagesForPack(packId, descriptors)
                        }
                        val (selectedCount, totalCount) = remember(packInstalled, splitPackages) {
                            AppBypassPacks.selectedCountInPack(packInstalled, splitPackages)
                        }
                        VelaPillChip(
                            label = packId.title,
                            selected = totalCount > 0 && selectedCount == totalCount,
                            enabled = totalCount > 0,
                            onClick = { onToggleAppPack(packInstalled) },
                        )
                    }
                }
            }
        }

        // Search pill field + filters + selected counter
        item(key = "split_search") {
            Column(
                modifier = Modifier.padding(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VelaSearchPillField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Поиск приложения",
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Выбрано: ${splitPackages.size}",
                        color = VelaColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (splitPackages.isNotEmpty()) {
                            TextButton(onClick = onClearAllSplitPackages) {
                                Text("Сбросить", color = VelaColors.DangerCoral, fontSize = 12.sp)
                            }
                        }
                        TextButton(onClick = { showOnlySelected = !showOnlySelected }) {
                            Text(
                                text = if (showOnlySelected) "Показать все" else "Только выбранные",
                                color = VelaColors.AccentEmerald,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(onClick = { showSystemApps = !showSystemApps }) {
                            Text(
                                text = if (showSystemApps) "Скрыть сист." else "Системные",
                                color = VelaColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
        }

        // Virtualized grouped app rows
        if (filteredApps.isNotEmpty()) {
            itemsIndexed(
                items = filteredApps,
                key = { _, app -> "app_${app.packageName}" },
            ) { index, app ->
                val checked = splitPackages.contains(app.packageName)
                val cardShape = when {
                    filteredApps.size == 1 -> RoundedCornerShape(18.dp)
                    index == 0 -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                    index == filteredApps.lastIndex -> RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
                    else -> RoundedCornerShape(0.dp)
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = cardShape,
                    color = VelaColors.SurfaceCard,
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleAppPackage(app.packageName, !checked) }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncAppIcon(
                                packageName = app.packageName,
                                appLabel = app.label,
                                modifier = Modifier.size(38.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                            ) {
                                Text(
                                    text = app.label,
                                    color = VelaColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = app.packageName,
                                    color = VelaColors.TextSecondary,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            VelaSwitch(
                                checked = checked,
                                onCheckedChange = { onToggleAppPackage(app.packageName, it) },
                            )
                        }
                        if (index < filteredApps.lastIndex) {
                            VelaGroupedDivider()
                        }
                    }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Column {
            VelaSectionLabel(text = "Списки")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsSwitchRow(
                    icon = if (showTechDetails) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Технические детали",
                    subtitle = "Протокол, транспорт, TLS и ядро",
                    checked = showTechDetails,
                    onCheckedChange = onToggleShowTechDetails,
                )
            }
        }

        Column {
            VelaSectionLabel(text = "Тема")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(VelaColors.AccentEmerald),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Изумрудная OLED",
                            color = VelaColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Тёмный фон, зелёный акцент",
                            color = VelaColors.TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Активна",
                        tint = VelaColors.AccentEmerald,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            VelaSectionLabel(text = "Выбор ядра")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CoreStrategy.entries.forEach { st ->
                    val label = when (st) {
                        CoreStrategy.AUTO -> "Авто"
                        CoreStrategy.PREFER_XRAY -> "Xray-core"
                        CoreStrategy.PREFER_SINGBOX -> "sing-box"
                    }
                    VelaPillChip(
                        label = label,
                        selected = coreStrategy == st,
                        onClick = { onSelectCoreStrategy(st) },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Hysteria 2 всегда работает на sing-box даже при приоритете Xray-core.",
                color = VelaColors.TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        }

        SettingsSectionCard(title = "Автоматизация") {
            SettingsSwitchRow(
                icon = Icons.Rounded.SyncAlt,
                iconTint = VelaColors.AccentEmerald,
                title = "Автопереключение при обрыве",
                subtitle = "Переход на другой сервер после 2 сбоев",
                checked = autoFailoverEnabled,
                onCheckedChange = onToggleAutoFailover,
            )
            VelaDivider()
            SettingsSwitchRow(
                icon = Icons.Rounded.Psychology,
                iconTint = VelaColors.AccentEmerald,
                title = "Автоподключение при запуске",
                subtitle = "Поднимает последний выбранный сервер при старте",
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
                    label = { Text("Отдача") },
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
                    label = { Text("Загрузка") },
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

        SettingsSectionCard(title = "Мониторинг") {
            SettingsRow(
                icon = Icons.Rounded.Lan,
                iconTint = VelaColors.AccentEmerald,
                title = "Активные соединения",
                subtitle = "Текущие подключения и быстрые правила доменов",
                onClick = onOpenLiveConnections,
                trailing = {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = VelaColors.AccentEmerald)
                },
            )
            VelaDivider()
            SettingsRow(
                icon = Icons.Rounded.Public,
                iconTint = VelaColors.AccentEmerald,
                title = "Проверить внешний IP",
                subtitle = "Запросить текущий IP / ASN через туннель",
                onClick = onCheckRealIp,
                trailing = {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = VelaColors.AccentEmerald)
                },
            )
            VelaDivider()
            val monthLabel = monthlyTrafficMonth.ifBlank { "текущий месяц" }
            val monthTotal = formatBytesShort(monthlyDownlinkBytes + monthlyUplinkBytes)
            SettingsRow(
                icon = Icons.Rounded.CleaningServices,
                iconTint = VelaColors.WarningAmber,
                title = "Трафик за месяц ($monthLabel)",
                subtitle = "↓ ${formatBytesShort(monthlyDownlinkBytes)} · ↑ ${formatBytesShort(monthlyUplinkBytes)} · всего $monthTotal",
                onClick = onResetMonthlyTraffic,
                trailing = {
                    Text(
                        text = "Сбросить",
                        color = VelaColors.WarningAmber,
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
        safe >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f ГБ", safe / (1024.0 * 1024.0 * 1024.0))
        safe >= 1024L * 1024L -> String.format(Locale.US, "%.1f МБ", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(Locale.US, "%.0f КБ", safe / 1024.0)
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
    val shortHwid = remember(hwid) { ServerDisplayFormatter.formatHwidMiddleEllipsis(hwid) }
    val userAgents = remember {
        listOf("Vela/1.0 (Android)", "v2rayNG/1.9.10", "sing-box/1.11.0", "ClashMeta/1.18.0")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Device section
        Column {
            VelaSectionLabel(text = "Устройство")
            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(VelaColors.SurfaceElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = VelaColors.AccentEmerald,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("HWID", color = VelaColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = shortHwid,
                            color = VelaColors.TextSecondary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    VelaCircleIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        contentDescription = "Копировать HWID",
                        size = 38.dp,
                        iconSize = 17.dp,
                        onClick = { clipboard.setText(AnnotatedString(hwid)) },
                    )
                }
                VelaGroupedDivider()
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    SettingsSwitchRow(
                        icon = Icons.AutoMirrored.Rounded.Send,
                        iconTint = VelaColors.AccentEmerald,
                        title = "Отправлять провайдеру",
                        subtitle = "Передавать HWID и модель устройства",
                        checked = sendDeviceHeaders,
                        onCheckedChange = onToggleSendHeaders,
                    )
                }
            }
        }

        // User-Agent section
        Column {
            VelaSectionLabel(text = "User-Agent")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                userAgents.forEach { ua ->
                    VelaPillChip(
                        label = ua.substringBefore('/'),
                        selected = userAgent == ua,
                        onClick = { onSelectUserAgent(ua) },
                    )
                }
            }
        }

        // Subscription updates section
        Column {
            VelaSectionLabel(text = "Обновление подписок")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Refresh,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Обновлять при запуске",
                    subtitle = "Автоматическая синхронизация по расписанию",
                    checked = autoUpdateOnStart,
                    onCheckedChange = onToggleAutoUpdate,
                )
                VelaGroupedDivider(horizontalPadding = 0.dp)
                SettingsSwitchRow(
                    icon = Icons.Rounded.Shield,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Обновлять через VPN",
                    subtitle = "Загружать подписки через активный туннель",
                    checked = updateViaVpnEnabled,
                    onCheckedChange = onToggleUpdateViaVpn,
                )
                if (onOpenUrlSchemes != null) {
                    VelaGroupedDivider(horizontalPadding = 0.dp)
                    SettingsRow(
                        icon = Icons.Rounded.Link,
                        iconTint = VelaColors.AccentEmerald,
                        title = "Схемы URL-адресов",
                        subtitle = "vela://routing/, happ://, vless:// и другие",
                        onClick = onOpenUrlSchemes,
                        trailing = {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = VelaColors.AccentEmerald,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            VelaSectionLabel(text = "Метод замера задержки")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PingMode.entries.forEach { mode ->
                    VelaPillChip(
                        label = if (mode == PingMode.URL_TEST) "Real-Delay (HTTP 204)" else "TCP Connect",
                        selected = pingMode == mode,
                        onClick = { onSelectPingMode(mode) },
                    )
                }
            }
        }

        Column {
            VelaSectionLabel(text = "Параметры проверки")
            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                VelaKeyValueRow(label = "URL проверки", value = "gstatic.com/generate_204")
                VelaGroupedDivider()
                VelaKeyValueRow(label = "Таймаут", value = "4000 мс")
            }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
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

        Column {
            VelaSectionLabel(text = "Маршрутизация")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsRow(
                    icon = Icons.AutoMirrored.Rounded.AltRoute,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Правила и профили",
                    subtitle = "Импорт vela://routing/, пресеты и свои правила",
                    onClick = onOpenRoutingScreen,
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = VelaColors.AccentEmerald,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsSectionCard(title = "Поддерживаемые схемы") {
            supportedSchemes.forEachIndexed { idx, (scheme, desc) ->
                SettingsRow(
                    icon = Icons.Rounded.Link,
                    iconTint = VelaColors.AccentEmerald,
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
                placeholder = { Text("vela://routing/add/... или vless://...", color = VelaColors.TextSecondary) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = subscreenFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            VelaPrimaryPillButton(
                text = "Проверить схему",
                enabled = testInput.isNotBlank(),
                onClick = {
                    val trimmed = testInput.trim()
                    if (trimmed.isNotEmpty()) onTestUrlScheme(trimmed)
                },
            )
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

    val filterTabs = remember {
        listOf(
            "Все" to null,
            "sing-box" to LogSource.entries.firstOrNull { it.tag.contains("sing", true) },
            "Xray" to LogSource.entries.firstOrNull { it.tag.contains("xray", true) },
            "tun" to LogSource.entries.firstOrNull { it.tag.contains("tun", true) },
            "app" to LogSource.entries.firstOrNull { it.tag.contains("app", true) },
        )
    }

    val displayed = remember(logs, logFilter) {
        val f = if (logFilter == null) logs else logs.filter { it.contains(logFilter!!.tag) }
        f.takeLast(120)
    }
    val keyedLines = remember(displayed) {
        val counts = HashMap<String, Int>(displayed.size)
        displayed.map { line ->
            val occ = counts.getOrDefault(line, 0)
            counts[line] = occ + 1
            "${line.hashCode()}_${line.length}_$occ" to line
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "log_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                filterTabs.forEach { (label, source) ->
                    val selected = logFilter == source && (source != null || label == "Все")
                    VelaPillChip(
                        label = label,
                        selected = selected,
                        onClick = { logFilter = source },
                    )
                }
            }
        }

        item(key = "log_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VelaSecondaryPillButton(
                    text = "Экспорт",
                    contentColor = VelaColors.TextPrimary,
                    onClick = {
                        val text = logs.joinToString("\n").ifBlank { "Логи пока пусты." }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Экспорт логов"))
                    },
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                )
                VelaSecondaryPillButton(
                    text = "Очистить",
                    contentColor = VelaColors.DangerCoral,
                    onClick = onClearLogs,
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                )
            }
        }

        if (!lastCrashText.isNullOrBlank()) {
            item(key = "log_last_crash") {
                VelaGroupedCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = VelaColors.DangerCoral.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.BugReport, null, tint = VelaColors.DangerCoral, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Последний краш", color = VelaColors.DangerCoral, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                        Row {
                            TextButton(onClick = { clipboard.setText(AnnotatedString(lastCrashText)) }) {
                                Text("Копировать", color = VelaColors.AccentEmerald, fontSize = 12.sp)
                            }
                            TextButton(onClick = onClearLastCrash) {
                                Text("Скрыть", color = VelaColors.TextSecondary, fontSize = 12.sp)
                            }
                        }
                    }
                    Text(
                        text = lastCrashText.take(2500),
                        color = VelaColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        if (displayed.isEmpty()) {
            item(key = "log_empty") {
                VelaGroupedCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Text(
                        text = "Логи пока не записаны.",
                        color = VelaColors.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        } else {
            itemsIndexed(
                items = keyedLines,
                key = { _, pair -> pair.first },
            ) { index, (_, line) ->
                val shape = when {
                    displayed.size == 1 -> RoundedCornerShape(18.dp)
                    index == 0 -> RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
                    index == displayed.lastIndex -> RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
                    else -> RoundedCornerShape(0.dp)
                }
                val formatted = remember(line) { formatColoredLogLine(line) }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = shape,
                    color = VelaColors.SurfaceCard,
                ) {
                    Text(
                        text = formatted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(
                            start = 14.dp,
                            end = 14.dp,
                            top = if (index == 0) 12.dp else 2.dp,
                            bottom = if (index == displayed.lastIndex) 12.dp else 2.dp,
                        ),
                    )
                }
            }
        }
    }
}

private fun formatColoredLogLine(line: String): AnnotatedString {
    val upper = line.uppercase()
    val lineColor = when {
        upper.contains("ERROR") || upper.contains("FATAL") || upper.contains("FAIL") || upper.contains("EXCEPTION") ->
            VelaColors.DangerCoral
        upper.contains("WARN") || upper.contains("TIMEOUT") ->
            VelaColors.WarningAmber
        else -> VelaColors.TextPrimary
    }
    val match = LOG_TIMESTAMP_REGEX.find(line)
    return buildAnnotatedString {
        if (match != null && match.range.first == 0) {
            withStyle(SpanStyle(color = VelaColors.AccentEmerald)) {
                append(line.substring(0, match.range.last + 1))
            }
            withStyle(SpanStyle(color = lineColor)) {
                append(line.substring(match.range.last + 1))
            }
        } else {
            withStyle(SpanStyle(color = lineColor)) {
                append(line)
            }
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
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Large version card
        VelaGroupedCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        ) {
            Text(
                text = "Vela ${BuildConfig.VERSION_NAME}",
                color = VelaColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Сборка ${BuildConfig.VERSION_CODE}",
                color = VelaColors.TextSecondary,
                fontSize = 14.sp,
            )
        }

        // Updates section
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VelaSectionLabel(text = "Обновления")
            VelaGroupedCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.CloudDownload,
                    iconTint = VelaColors.AccentEmerald,
                    title = "Проверять автоматически",
                    subtitle = "Раз в 24 часа при открытии",
                    checked = autoCheckUpdatesEnabled,
                    onCheckedChange = onToggleAutoCheckUpdates,
                )
            }
            VelaPrimaryPillButton(
                text = if (isCheckingUpdate) "Проверка…" else "Проверить обновления",
                loading = isCheckingUpdate,
                enabled = !isCheckingUpdate && updateDownloadState !is UpdateDownloadState.Downloading,
                onClick = onCheckForUpdates,
            )
            if (!updateStatusMessage.isNullOrBlank()) {
                Text(
                    text = updateStatusMessage,
                    color = VelaColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            }
            if (availableUpdate != null) {
                VelaGroupedCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = VelaColors.AccentEmerald.copy(alpha = 0.45f),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    Text(
                        text = "Доступна Vela v${availableUpdate.version}",
                        color = VelaColors.AccentEmerald,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = availableUpdate.apkAssetName,
                        color = VelaColors.TextSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    Spacer(Modifier.height(10.dp))
                    when (updateDownloadState) {
                        is UpdateDownloadState.Downloading -> {
                            val total = updateDownloadState.totalBytes
                            val frac = if (total > 0L) (updateDownloadState.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
                            if (frac != null) {
                                LinearProgressIndicator(
                                    progress = { frac },
                                    color = VelaColors.AccentEmerald,
                                    trackColor = VelaColors.SurfaceElevated,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(
                                    color = VelaColors.AccentEmerald,
                                    trackColor = VelaColors.SurfaceElevated,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(updateDownloadState.label, color = VelaColors.TextSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                                TextButton(onClick = onCancelUpdateDownload) {
                                    Text("Отмена", color = VelaColors.DangerCoral)
                                }
                            }
                        }
                        is UpdateDownloadState.ReadyToInstall -> {
                            VelaPrimaryPillButton(
                                text = "Установить v${availableUpdate.version}",
                                onClick = onInstallDownloadedUpdate,
                                height = 48.dp,
                            )
                        }
                        else -> {
                            VelaPrimaryPillButton(
                                text = "Скачать и проверить SHA-256",
                                onClick = { onDownloadAndInstallUpdate(availableUpdate) },
                                height = 48.dp,
                            )
                        }
                    }
                }
            }
        }

        // Components section
        Column {
            VelaSectionLabel(text = "Компоненты")
            VelaGroupedCard(modifier = Modifier.fillMaxWidth()) {
                VelaKeyValueRow(
                    label = "RustCore",
                    value = if (RustCoreBridge.isNativeAvailable) "Активно" else "Kotlin fallback",
                    valueColor = if (RustCoreBridge.isNativeAvailable) VelaColors.AccentEmerald else VelaColors.WarningAmber,
                )
                VelaGroupedDivider()
                VelaKeyValueRow(label = "Xray-core", value = "Встроен")
                VelaGroupedDivider()
                VelaKeyValueRow(
                    label = "Vela TUN",
                    value = velaTunVersion ?: "Недоступен",
                    valueColor = if (velaTunVersion != null) VelaColors.AccentEmerald else VelaColors.WarningAmber,
                )
                VelaGroupedDivider()
                VelaKeyValueRow(label = "sing-box", value = "Libbox")
            }
        }
    }
}

@Composable
private fun subscreenFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = VelaColors.AccentEmerald,
    unfocusedBorderColor = VelaColors.BorderSubtle,
    focusedLabelColor = VelaColors.AccentEmerald,
    unfocusedLabelColor = VelaColors.TextSecondary,
    focusedTextColor = VelaColors.TextPrimary,
    unfocusedTextColor = VelaColors.TextPrimary,
    cursorColor = VelaColors.AccentEmerald,
    focusedContainerColor = VelaColors.SurfaceElevated,
    unfocusedContainerColor = VelaColors.SurfaceElevated,
)
