package com.velavpn.client.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.update.UpdateDownloadState
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.ui.InstalledAppItem
import com.velavpn.client.ui.components.SettingsGroupCard
import com.velavpn.client.ui.components.SettingsGroupHeader
import com.velavpn.client.ui.components.SettingsHairlineDivider
import com.velavpn.client.ui.components.SettingsNavigationRow
import com.velavpn.client.ui.components.SettingsValueFormatter
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaText

enum class SettingsSubscreen(val title: String) {
    SPLIT_TUNNEL("Прокси по приложениям"),
    APPEARANCE("Оформление"),
    CONNECTION("Соединение"),
    PROVIDERS("Провайдеры"),
    PING("Пинг серверов"),
    GEO_ROUTING("Geo-базы и маршруты"),
    BACKUP("Резервная копия"),
    URL_SCHEMES("Схемы URL-адресов"),
    LOGS("Логи и диагностика"),
    ABOUT("О приложении"),
}

private val NeutralTint = Color(0xFFC4D0CA)

@Composable
fun SettingsScreen(
    hwid: String,
    userAgent: String,
    sendDeviceHeaders: Boolean,
    autoUpdateOnStart: Boolean,
    autoConnectOnStart: Boolean,
    autoFailoverEnabled: Boolean,
    pingMode: PingMode,
    coreStrategy: CoreStrategy,
    hy2DefaultUpMbps: Int,
    hy2DefaultDownMbps: Int,
    geoAssetsUpdatedAtMs: Long,
    isUpdatingGeoAssets: Boolean,
    autoUpdateGeoEnabled: Boolean = true,
    lastGeoAutoSyncAtMs: Long = 0L,
    onToggleAutoUpdateGeo: (Boolean) -> Unit = {},
    monthlyTrafficMonth: String = "",
    monthlyUplinkBytes: Long = 0L,
    monthlyDownlinkBytes: Long = 0L,
    onResetMonthlyTraffic: () -> Unit = {},
    geoSource: GeoSource,
    customGeoIpUrl: String,
    customGeoSiteUrl: String,
    geoIpBytes: Long,
    geoSiteBytes: Long,
    ruleSetCount: Int,
    updateViaVpnEnabled: Boolean,
    showTechDetails: Boolean,
    splitMode: SplitTunnelMode,
    splitPackages: Set<String>,
    installedApps: List<InstalledAppItem>,
    isLockdownEnabled: Boolean = false,
    onApplyRuBanksGovPreset: () -> Unit = {},
    onClearAllSplitPackages: () -> Unit = {},
    lastCrashText: String?,
    logs: List<String>,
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
    onSelectUserAgent: (String) -> Unit,
    onToggleSendHeaders: (Boolean) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onToggleAutoFailover: (Boolean) -> Unit,
    onToggleUpdateViaVpn: (Boolean) -> Unit,
    onSelectPingMode: (PingMode) -> Unit,
    onSelectCoreStrategy: (CoreStrategy) -> Unit,
    onUpdateHy2SpeedLimits: (Int, Int) -> Unit,
    onSelectGeoSource: (GeoSource) -> Unit,
    onUpdateCustomGeoUrls: (String, String) -> Unit,
    onUpdateGeoAssets: () -> Unit,
    onImportLocalGeoFile: () -> Unit,
    onExportBackup: (includeSubscriptionUrls: Boolean, encryptionPassword: String?) -> Unit,
    onPickRestoreBackupFile: () -> Unit,
    onClearLogs: () -> Unit,
    onClearLastCrash: () -> Unit,
    onToggleShowTechDetails: (Boolean) -> Unit,
    onSetSplitMode: (SplitTunnelMode) -> Unit,
    onToggleAppPackage: (String, Boolean) -> Unit,
    onToggleAppPack: (Set<String>) -> Unit,
    onOpenTunnelSettings: () -> Unit,
    onOpenRoutingScreen: () -> Unit,
    onOpenLiveConnections: () -> Unit,
    onOpenNetworkDiagnostics: () -> Unit = {},
    onCheckRealIp: () -> Unit,
    onTestUrlScheme: (String) -> Unit,
    onSubscreenOpenChange: (Boolean) -> Unit = {},
) {
    var activeSub by rememberSaveable { mutableStateOf<SettingsSubscreen?>(null) }

    LaunchedEffect(activeSub) {
        onSubscreenOpenChange(activeSub != null)
    }

    BackHandler(enabled = activeSub != null) { activeSub = null }

    AnimatedContent(
        targetState = activeSub,
        transitionSpec = {
            (fadeIn(tween(200)) + scaleIn(initialScale = 0.98f, animationSpec = tween(200)))
                .togetherWith(fadeOut(tween(160)))
        },
        label = "settingsSubscreenTransition",
    ) { currentSub ->
        if (currentSub == null) {
            RootSettingsDirectory(
                splitMode = splitMode,
                splitPackagesCount = splitPackages.size,
                coreStrategy = coreStrategy,
                autoUpdateOnStart = autoUpdateOnStart,
                pingMode = pingMode,
                geoSource = geoSource,
                onOpenSub = { activeSub = it },
                onOpenTunnelSettings = onOpenTunnelSettings,
                onOpenNetworkDiagnostics = onOpenNetworkDiagnostics,
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(VelaBg)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { activeSub = null }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Назад",
                            tint = VelaText,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = currentSub.title,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VelaText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                when (currentSub) {
                    SettingsSubscreen.SPLIT_TUNNEL -> SplitTunnelSubscreen(
                        splitMode = splitMode,
                        splitPackages = splitPackages,
                        installedApps = installedApps,
                        isLockdownEnabled = isLockdownEnabled,
                        onSetSplitMode = onSetSplitMode,
                        onToggleAppPackage = onToggleAppPackage,
                        onToggleAppPack = onToggleAppPack,
                        onApplyRuBanksGovPreset = onApplyRuBanksGovPreset,
                        onClearAllSplitPackages = onClearAllSplitPackages,
                    )

                    SettingsSubscreen.APPEARANCE -> AppearanceSubscreen(
                        showTechDetails = showTechDetails,
                        onToggleShowTechDetails = onToggleShowTechDetails,
                    )

                    SettingsSubscreen.CONNECTION -> ConnectionSubscreen(
                        coreStrategy = coreStrategy,
                        hy2DefaultUpMbps = hy2DefaultUpMbps,
                        hy2DefaultDownMbps = hy2DefaultDownMbps,
                        autoFailoverEnabled = autoFailoverEnabled,
                        autoConnectOnStart = autoConnectOnStart,
                        monthlyTrafficMonth = monthlyTrafficMonth,
                        monthlyUplinkBytes = monthlyUplinkBytes,
                        monthlyDownlinkBytes = monthlyDownlinkBytes,
                        onResetMonthlyTraffic = onResetMonthlyTraffic,
                        onSelectCoreStrategy = onSelectCoreStrategy,
                        onUpdateHy2SpeedLimits = onUpdateHy2SpeedLimits,
                        onToggleAutoFailover = onToggleAutoFailover,
                        onToggleAutoConnect = onToggleAutoConnect,
                        onOpenLiveConnections = onOpenLiveConnections,
                        onCheckRealIp = onCheckRealIp,
                    )

                    SettingsSubscreen.PROVIDERS -> ProvidersSubscreen(
                        hwid = hwid,
                        userAgent = userAgent,
                        sendDeviceHeaders = sendDeviceHeaders,
                        autoUpdateOnStart = autoUpdateOnStart,
                        updateViaVpnEnabled = updateViaVpnEnabled,
                        onSelectUserAgent = onSelectUserAgent,
                        onToggleSendHeaders = onToggleSendHeaders,
                        onToggleAutoUpdate = onToggleAutoUpdate,
                        onToggleUpdateViaVpn = onToggleUpdateViaVpn,
                        onOpenUrlSchemes = { activeSub = SettingsSubscreen.URL_SCHEMES },
                    )

                    SettingsSubscreen.PING -> PingSubscreen(
                        pingMode = pingMode,
                        onSelectPingMode = onSelectPingMode,
                    )

                    SettingsSubscreen.GEO_ROUTING -> GeoRoutingSubscreen(
                        geoAssetsUpdatedAtMs = geoAssetsUpdatedAtMs,
                        isUpdatingGeoAssets = isUpdatingGeoAssets,
                        autoUpdateGeoEnabled = autoUpdateGeoEnabled,
                        lastGeoAutoSyncAtMs = lastGeoAutoSyncAtMs,
                        onToggleAutoUpdateGeo = onToggleAutoUpdateGeo,
                        geoSource = geoSource,
                        customGeoIpUrl = customGeoIpUrl,
                        customGeoSiteUrl = customGeoSiteUrl,
                        geoIpBytes = geoIpBytes,
                        geoSiteBytes = geoSiteBytes,
                        ruleSetCount = ruleSetCount,
                        onSelectGeoSource = onSelectGeoSource,
                        onUpdateCustomGeoUrls = onUpdateCustomGeoUrls,
                        onUpdateGeoAssets = onUpdateGeoAssets,
                        onImportLocalGeoFile = onImportLocalGeoFile,
                        onOpenRoutingScreen = onOpenRoutingScreen,
                    )

                    SettingsSubscreen.BACKUP -> BackupSubscreen(
                        onExportBackup = onExportBackup,
                        onPickRestoreBackupFile = onPickRestoreBackupFile,
                    )

                    SettingsSubscreen.URL_SCHEMES -> UrlSchemesSubscreen(
                        onTestUrlScheme = onTestUrlScheme,
                    )

                    SettingsSubscreen.LOGS -> LogsSubscreen(
                        logs = logs,
                        lastCrashText = lastCrashText,
                        onClearLogs = onClearLogs,
                        onClearLastCrash = onClearLastCrash,
                    )

                    SettingsSubscreen.ABOUT -> AboutSubscreen(
                        autoCheckUpdatesEnabled = autoCheckUpdatesEnabled,
                        availableUpdate = availableUpdate,
                        isCheckingUpdate = isCheckingUpdate,
                        updateDownloadState = updateDownloadState,
                        updateStatusMessage = updateStatusMessage,
                        onToggleAutoCheckUpdates = onToggleAutoCheckUpdates,
                        onCheckForUpdates = onCheckForUpdates,
                        onDownloadAndInstallUpdate = onDownloadAndInstallUpdate,
                        onCancelUpdateDownload = onCancelUpdateDownload,
                        onInstallDownloadedUpdate = onInstallDownloadedUpdate,
                    )
                }
            }
        }
    }
}

@Composable
private fun RootSettingsDirectory(
    splitMode: SplitTunnelMode,
    splitPackagesCount: Int,
    coreStrategy: CoreStrategy,
    autoUpdateOnStart: Boolean,
    pingMode: PingMode,
    geoSource: GeoSource,
    onOpenSub: (SettingsSubscreen) -> Unit,
    onOpenTunnelSettings: () -> Unit,
    onOpenNetworkDiagnostics: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VelaBg)
            .statusBarsPadding(),
    ) {
        Text(
            text = "Настройки",
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = VelaText,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .testTag("settings_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "hdr_main", contentType = "group_header") { SettingsGroupHeader("ОСНОВНОЕ") }
            item(key = "card_main", contentType = "group_card") {
                SettingsGroupCard {
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Apps,
                        iconTint = VelaAmber,
                        title = "Прокси по приложениям",
                        valueText = SettingsValueFormatter.splitTunnelValue(splitMode, splitPackagesCount),
                        onClick = { onOpenSub(SettingsSubscreen.SPLIT_TUNNEL) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Palette,
                        iconTint = NeutralTint,
                        title = "Оформление",
                        valueText = "Deep Emerald",
                        onClick = { onOpenSub(SettingsSubscreen.APPEARANCE) },
                    )
                }
            }

            item(key = "hdr_network", contentType = "group_header") { SettingsGroupHeader("СЕТЬ И ЯДРО") }
            item(key = "card_network", contentType = "group_card") {
                SettingsGroupCard {
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Bolt,
                        iconTint = VelaAmber,
                        title = "Соединение",
                        valueText = SettingsValueFormatter.coreStrategyValue(coreStrategy),
                        onClick = { onOpenSub(SettingsSubscreen.CONNECTION) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Layers,
                        iconTint = NeutralTint,
                        title = "Туннель",
                        valueText = "Настроить",
                        modifier = Modifier.testTag("settings_tunnel_row"),
                        onClick = onOpenTunnelSettings,
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Public,
                        iconTint = VelaEmerald,
                        title = "Geo-базы и маршруты",
                        valueText = SettingsValueFormatter.geoSourceValue(geoSource),
                        onClick = { onOpenSub(SettingsSubscreen.GEO_ROUTING) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.NetworkCheck,
                        iconTint = VelaEmerald,
                        title = "Диагностика сети",
                        valueText = "Запустить",
                        onClick = onOpenNetworkDiagnostics,
                    )
                }
            }

            item(key = "hdr_data", contentType = "group_header") { SettingsGroupHeader("ПОДПИСКИ И ДАННЫЕ") }
            item(key = "card_data", contentType = "group_card") {
                SettingsGroupCard {
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Settings,
                        iconTint = NeutralTint,
                        title = "Провайдеры",
                        valueText = SettingsValueFormatter.providersAutoValue(autoUpdateOnStart),
                        onClick = { onOpenSub(SettingsSubscreen.PROVIDERS) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Speed,
                        iconTint = VelaEmerald,
                        title = "Пинг серверов",
                        valueText = SettingsValueFormatter.pingModeValue(pingMode),
                        onClick = { onOpenSub(SettingsSubscreen.PING) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.CloudUpload,
                        iconTint = NeutralTint,
                        title = "Резервная копия",
                        valueText = "JSON",
                        onClick = { onOpenSub(SettingsSubscreen.BACKUP) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Terminal,
                        iconTint = NeutralTint,
                        title = "Логи и диагностика",
                        valueText = "Открыть",
                        onClick = { onOpenSub(SettingsSubscreen.LOGS) },
                    )
                    SettingsHairlineDivider()
                    SettingsNavigationRow(
                        icon = Icons.Rounded.Info,
                        iconTint = NeutralTint,
                        title = "О приложении",
                        valueText = "Vela",
                        onClick = { onOpenSub(SettingsSubscreen.ABOUT) },
                    )
                }
            }
        }
    }
}
