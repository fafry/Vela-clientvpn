package com.velavpn.client.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.components.BackupPasswordPromptDialog
import com.velavpn.client.ui.components.BackupRestoreModeDialog
import com.velavpn.client.ui.components.FloatingBottomBar
import com.velavpn.client.ui.screens.HomeScreen
import com.velavpn.client.ui.screens.LiveConnectionsScreen
import com.velavpn.client.ui.screens.NetworkDiagnosticsScreen
import com.velavpn.client.ui.screens.QrScannerScreen
import com.velavpn.client.ui.screens.RoutingScreen
import com.velavpn.client.ui.screens.ServersScreen
import com.velavpn.client.ui.screens.SettingsScreen
import com.velavpn.client.ui.screens.TunnelSettingsDraft
import com.velavpn.client.ui.screens.TunnelSettingsScreen
import com.velavpn.client.ui.theme.VelaAmber
import com.velavpn.client.ui.theme.VelaBg
import com.velavpn.client.ui.theme.VelaEmerald
import com.velavpn.client.ui.theme.VelaMuted
import com.velavpn.client.ui.theme.VelaSurface
import com.velavpn.client.ui.theme.VelaText
import com.velavpn.client.ui.theme.VelaTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val MAX_SAF_IMPORT_BYTES = 10L * 1024L * 1024L

private suspend fun readSafTextWithLimit(
    context: android.content.Context,
    uri: android.net.Uri,
    maxBytes: Long = MAX_SAF_IMPORT_BYTES,
): String? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")
                }
                out.write(buf, 0, read)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }.getOrNull()
}

private suspend fun readWgConfSafWithLimit(
    context: android.content.Context,
    uri: android.net.Uri,
): Result<Pair<String, String?>> = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.contentResolver
        val displayName = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx) else null
                } else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

        val maxBytes = com.velavpn.client.core.subscription.WireGuardConfCodec.MAX_CONF_BYTES
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("Файл .conf превышает лимит 64 КБ")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("Не удалось открыть выбранный файл")

        val text = com.velavpn.client.core.subscription.WireGuardConfCodec.decodeConfBytes(bytes).getOrThrow()
        text to displayName
    }
}

internal sealed interface IncomingMainIntentAction {
    data object OpenHome : IncomingMainIntentAction
    data class ImportDeepLink(val uri: String) : IncomingMainIntentAction
    data object None : IncomingMainIntentAction
}

internal object MainIntentResolver {
    const val ACTION_QS_TILE_PREFERENCES = "android.service.quicksettings.action.QS_TILE_PREFERENCES"
    const val ACTION_OPEN_HOME = "com.velavpn.client.action.OPEN_HOME"

    fun resolve(action: String?, dataUri: String?): IncomingMainIntentAction {
        if (action == ACTION_QS_TILE_PREFERENCES || action == ACTION_OPEN_HOME) {
            return IncomingMainIntentAction.OpenHome
        }
        val cleanUri = dataUri?.takeIf { it.isNotBlank() }
        if (cleanUri != null) {
            return IncomingMainIntentAction.ImportDeepLink(cleanUri)
        }
        return IncomingMainIntentAction.None
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private var pendingDeepLinkInput by mutableStateOf<String?>(null)
    private var openHomeRequestToken by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        setContent {
            VelaTheme {
                VelaRootScreen(
                    viewModel = viewModel,
                    pendingDeepLinkInput = pendingDeepLinkInput,
                    onConsumePendingDeepLink = { pendingDeepLinkInput = null },
                    openHomeRequestToken = openHomeRequestToken,
                    onConsumeOpenHomeRequest = { openHomeRequestToken = 0 },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val safeAction = runCatching { intent.action }.getOrNull()
        val safeDataUri = runCatching { intent.data?.toString() }.getOrNull()
        when (val resolved = MainIntentResolver.resolve(safeAction, safeDataUri)) {
            IncomingMainIntentAction.OpenHome -> {
                intent.action = null
                intent.data = null
                openHomeRequestToken++
            }
            is IncomingMainIntentAction.ImportDeepLink -> {
                intent.data = null
                pendingDeepLinkInput = resolved.uri
            }
            IncomingMainIntentAction.None -> Unit
        }
    }
}

@Composable
private fun VelaRootScreen(
    viewModel: MainViewModel,
    pendingDeepLinkInput: String? = null,
    onConsumePendingDeepLink: () -> Unit = {},
    openHomeRequestToken: Int = 0,
    onConsumeOpenHomeRequest: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var isSettingsSubOpen by rememberSaveable { mutableStateOf(false) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
    var showTunnelSettings by rememberSaveable { mutableStateOf(false) }
    var showLiveConnections by rememberSaveable { mutableStateOf(false) }
    var showRoutingScreen by rememberSaveable { mutableStateOf(false) }
    var showNetworkDiagnostics by rememberSaveable { mutableStateOf(false) }
    var pendingQrRoutingPreview by remember { mutableStateOf<String?>(null) }
    var pendingIncludeSubsInBackup by remember { mutableStateOf(true) }
    var pendingBackupPassword by remember { mutableStateOf<String?>(null) }
    var pendingRestoreJson by remember { mutableStateOf<String?>(null) }
    var pendingRestorePassword by remember { mutableStateOf<String?>(null) }
    var pendingEncryptedRestoreRaw by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(openHomeRequestToken) {
        if (openHomeRequestToken > 0) {
            selectedTab = 0
            showQrScanner = false
            showTunnelSettings = false
            showLiveConnections = false
            showRoutingScreen = false
            showNetworkDiagnostics = false
            isSettingsSubOpen = false
            onConsumeOpenHomeRequest()
        }
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ok = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!ok) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val vpnPrepareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            viewModel.startVpn()
        }
    }

    val fileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val content = readSafTextWithLimit(context, uri)
                if (!content.isNullOrBlank()) {
                    viewModel.importInput(content)
                }
            }
        }
    }

    val wgConfImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                readWgConfSafWithLimit(context, uri).fold(
                    onSuccess = { (content, fileName) ->
                        viewModel.importWireGuardConf(content, fileName)
                    },
                    onFailure = { err ->
                        viewModel.showStatusMessage("Ошибка импорта .conf: ${err.message}")
                    },
                )
            }
        }
    }

    val geoFileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalGeoUri(uri)
        }
    }

    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val includeSubs = pendingIncludeSubsInBackup
                val password = pendingBackupPassword
                pendingBackupPassword = null
                runCatching {
                    val backupText = viewModel.buildBackupJson(includeSubs, password)
                    withContext(Dispatchers.IO) {
                        val out = context.contentResolver.openOutputStream(uri)
                            ?: error("Не удалось открыть файл для записи")
                        out.bufferedWriter().use { it.write(backupText) }
                    }
                }.onSuccess {
                    viewModel.dismissStatusMessage()
                }.onFailure { err ->
                    viewModel.showStatusMessage("Ошибка экспорта копии: ${err.message ?: err::class.java.simpleName}")
                }
            }
        } else {
            pendingBackupPassword = null
        }
    }

    val backupRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val content = readSafTextWithLimit(context, uri)
                if (!content.isNullOrBlank()) {
                    val isEncrypted = withContext(Dispatchers.IO) {
                        viewModel.isEncryptedBackupJson(content)
                    }
                    if (isEncrypted) {
                        pendingEncryptedRestoreRaw = content
                    } else {
                        pendingRestorePassword = null
                        pendingRestoreJson = content
                    }
                }
            }
        }
    }

    val onToggleConnect: () -> Unit = {
        val st = state.vpnStatus
        when {
            st == VpnStatus.CONNECTED || st == VpnStatus.CONNECTING || st == VpnStatus.RECONNECTING_BLOCKED -> {
                viewModel.stopVpn()
            }
            state.tunnelMode == TunnelMode.PROXY_ONLY -> {
                if (st == VpnStatus.PAUSED) viewModel.resumeVpn() else viewModel.startVpn()
            }
            else -> {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPrepareLauncher.launch(prepareIntent)
                } else if (st == VpnStatus.PAUSED) {
                    viewModel.resumeVpn()
                } else {
                    viewModel.startVpn()
                }
            }
        }
    }

    if (showQrScanner) {
        QrScannerScreen(
            onQrDetected = { scanned ->
                showQrScanner = false
                if (com.velavpn.client.core.routing.RoutingProfileCodec.isVelaRoutingDataUri(scanned) ||
                    com.velavpn.client.core.routing.RoutingProfileCodec.isVelaRoutingJson(scanned)
                ) {
                    pendingQrRoutingPreview = scanned
                } else {
                    viewModel.importInput(scanned)
                }
            },
            onClose = { showQrScanner = false },
        )
        return
    }

    if (showNetworkDiagnostics) {
        val snap by viewModel.diagnosticsSnapshot.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) {
            viewModel.refreshDiagnosticsSummary()
        }
        NetworkDiagnosticsScreen(
            snapshot = snap,
            onRunDiagnostics = { viewModel.runNetworkDiagnostics() },
            onBuildSanitizedReport = { viewModel.buildSanitizedDiagnosticsReport() },
            onExportReportUri = { report -> viewModel.exportDiagnosticsReportUri(report) },
            onBack = { showNetworkDiagnostics = false },
        )
        return
    }

    if (showTunnelSettings) {
        TunnelSettingsScreen(
            initial = TunnelSettingsDraft(
                tunnelMode = state.tunnelMode,
                routingProfilesEnabled = state.routingProfilesEnabled,
                showSpeedInNotification = state.showSpeedInNotification,
                wakeLockEnabled = state.wakeLockEnabled,
                tlsFragmentEnabled = state.tlsFragmentEnabled,
                tlsFragmentPackets = state.tlsFragmentPackets,
                tlsFragmentLength = state.tlsFragmentLength,
                tlsFragmentInterval = state.tlsFragmentInterval,
                muxEnabled = state.muxEnabled,
                ipType = state.ipType,
                customDnsEnabled = state.customDnsEnabled,
                customDnsUrl = state.customDnsUrl,
                dnsPreset = state.dnsPreset,
                fakeIpEnabled = state.fakeIpEnabled,
                autoFailoverEnabled = state.autoFailoverEnabled,
                stallDetectionEnabled = state.stallDetectionEnabled,
                xrayTunEngine = state.xrayTunEngine,
                velaTunStackMode = state.velaTunStackMode,
                blockQuicEnabled = state.blockQuicEnabled,
                localProxyShareEnabled = state.localProxyShareEnabled,
                killSwitchEnabled = state.killSwitchEnabled,
                autoStartOnBoot = state.autoStartOnBoot,
                isAlwaysOn = state.isAlwaysOn,
                isLockdownEnabled = state.isLockdownEnabled,
            ),
            onBack = { showTunnelSettings = false },
            onOpenRoutingSettings = {
                showTunnelSettings = false
                showRoutingScreen = true
            },
            onApplyAndDone = { draft ->
                viewModel.applyTunnelSettings(draft)
                showTunnelSettings = false
            },
        )
        return
    }

    if (showLiveConnections) {
        val events by viewModel.liveConnections.collectAsStateWithLifecycle()
        val paused by viewModel.connectionsPaused.collectAsStateWithLifecycle()
        val grouped by viewModel.connectionsGrouped.collectAsStateWithLifecycle()
        LiveConnectionsScreen(
            events = events,
            isPaused = paused,
            groupByDomain = grouped,
            vpnStatus = state.vpnStatus,
            onBack = { showLiveConnections = false },
            onStartPolling = { viewModel.startLiveConnectionsMonitoring() },
            onStopPolling = { viewModel.stopLiveConnectionsMonitoring() },
            onTogglePause = { viewModel.toggleConnectionsPaused() },
            onToggleGroupByDomain = { viewModel.toggleConnectionsGrouped(it) },
            onClear = { viewModel.clearConnections() },
            onAddDomainRule = { pattern, _, action ->
                val quickAction = when (action) {
                    com.velavpn.client.data.db.RoutingAction.DIRECT ->
                        com.velavpn.client.core.connections.QuickRuleAction.DIRECT
                    com.velavpn.client.data.db.RoutingAction.PROXY ->
                        com.velavpn.client.core.connections.QuickRuleAction.PROXY
                    com.velavpn.client.data.db.RoutingAction.BLOCK ->
                        com.velavpn.client.core.connections.QuickRuleAction.BLOCK
                }
                viewModel.addOrMoveQuickRoutingRule(pattern, quickAction)
            },
            onReconnectVpn = { viewModel.reconnectIfActive() },
        )
        return
    }

    if (showRoutingScreen) {
        val isActiveNodeRawJson = state.selectedNode?.let { node ->
            node.protocol.equals("RAW_XRAY", ignoreCase = true) ||
                node.protocol.equals("RAW_SINGBOX", ignoreCase = true)
        } ?: false
        RoutingScreen(
            preset = state.routingPreset,
            bypassCountryCode = state.bypassCountryCode,
            customRules = state.routingRules,
            routingProfiles = state.routingProfiles,
            activeRoutingProfileId = state.activeRoutingProfileId,
            splitMode = state.splitTunnelMode,
            splitPackages = state.splitPackages,
            installedApps = state.installedApps,
            applyRoutingToRawJson = state.applyRoutingToRawJson,
            isActiveNodeRawJson = isActiveNodeRawJson,
            onToggleApplyRoutingToRawJson = { viewModel.setApplyRoutingToRawJson(it) },
            onSelectPreset = { viewModel.setRoutingPreset(it) },
            onCountryCodeChange = { viewModel.setBypassCountryCode(it) },
            onAddRule = { p, m, a -> viewModel.addRoutingRule(p, m, a) },
            onToggleRule = { viewModel.toggleRoutingRule(it) },
            onDeleteRule = { viewModel.deleteRoutingRule(it) },
            onSetSplitMode = { viewModel.setSplitTunnelMode(it) },
            onToggleAppPackage = { pkg, en -> viewModel.toggleSplitPackage(pkg, en) },
            onToggleAppPack = { pack -> viewModel.toggleBypassPack(pack) },
            onSwitchRoutingProfile = { profileId, onActive ->
                viewModel.switchRoutingProfile(profileId, onActive)
            },
            onCreateRoutingProfile = { name, tpl, copy ->
                viewModel.createRoutingProfile(name, tpl, copy)
            },
            onRenameRoutingProfile = { id, newName ->
                viewModel.renameRoutingProfile(id, newName)
            },
            onDeleteRoutingProfile = { id ->
                viewModel.deleteRoutingProfile(id)
            },
            onReconnectVpn = { viewModel.reconnectIfActive() },
            onImportRoutingProfile = { viewModel.importRoutingProfile(it) },
            onShareRoutingProfile = { onReady ->
                viewModel.exportActiveRoutingProfileForShare(onReady)
            },
            onOpenLiveConnections = {
                showRoutingScreen = false
                showLiveConnections = true
            },
            onBack = { showRoutingScreen = false },
        )
        return
    }

    @OptIn(ExperimentalComposeUiApi::class)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VelaBg)
            .semantics { testTagsAsResourceId = true },
    ) {
        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = {
                (fadeIn(tween(200)) + scaleIn(initialScale = 0.98f, animationSpec = tween(200)))
                    .togetherWith(fadeOut(tween(160)))
            },
            label = "mainTabTransition",
        ) { tab ->
            when (tab) {
                0 -> {
                    val speedHistory by viewModel.speedHistory.collectAsStateWithLifecycle()
                    HomeScreen(
                    state = state,
                    speedHistory = speedHistory,
                    onToggleConnect = onToggleConnect,
                    onPauseVpn = { viewModel.pauseVpn() },
                    onStopVpn = { viewModel.stopVpn() },
                    onSelectNode = { viewModel.selectNode(it) },
                    onSelectAutoMode = { viewModel.selectAutoMode() },
                    onSelectChain = { viewModel.selectChain(it) },
                    onCopyNodeUri = { uriText ->
                        clipboard.setText(AnnotatedString(uriText))
                    },
                    onRefreshSubscription = { viewModel.refreshSubscription(it) },
                    onDeleteSubscription = { viewModel.deleteSubscription(it) },
                    onPingAll = { viewModel.pingAllServers() },
                    onPasteFromClipboard = {
                        val clip = clipboard.getText()?.text.orEmpty()
                        if (clip.isNotBlank()) viewModel.importInput(clip)
                    },
                    onOpenQrScanner = { showQrScanner = true },
                    onAddManualUrl = { input, key -> viewModel.importInput(input, key) },
                    onImportFile = { fileImportLauncher.launch("*/*") },
                    onImportWgConf = { wgConfImportLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                    onDismissStatusMessage = { viewModel.dismissStatusMessage() },
                    onCheckRealIp = { viewModel.checkRealIp() },
                    onDismissIpInfo = { viewModel.dismissRealIpInfo() },
                    onOpenLiveConnections = { showLiveConnections = true },
                    onOpenRoutingScreen = { showRoutingScreen = true },
                    onOpenServersTab = { selectedTab = 1 },
                    onDownloadUpdate = { viewModel.downloadAndInstallUpdate(it) },
                    onDismissUpdateBanner = { viewModel.dismissAvailableUpdate() },
                )
                }
                1 -> ServersScreen(
                    state = state,
                    onSelectNode = { viewModel.selectNode(it) },
                    onSelectAutoMode = { viewModel.selectAutoMode() },
                    onSelectChain = { viewModel.selectChain(it) },
                    onCreateProxyChain = { name, entryId, exitId ->
                        viewModel.createProxyChain(name, entryId, exitId)
                    },
                    onDeleteProxyChain = { viewModel.deleteProxyChain(it) },
                    onCopyNodeUri = { uriText ->
                        clipboard.setText(AnnotatedString(uriText))
                    },
                    onToggleFavoriteNode = { viewModel.toggleFavoriteNode(it) },
                    onRefreshSubscription = { viewModel.refreshSubscription(it) },
                    onDeleteSubscription = { viewModel.deleteSubscription(it) },
                    onSetSubscriptionSendHwid = { id, value -> viewModel.setSubscriptionSendHwid(id, value) },
                    onPingAll = { viewModel.pingAllServers() },
                    onAutoSelectFastest = { viewModel.autoSelectFastest() },
                    onSetSortMode = { viewModel.setServerSortMode(it) },
                    onSetSortOrder = { viewModel.setServerSortOrder(it) },
                    onToggleFavoritesFirst = { viewModel.setFavoritesFirst(it) },
                    onToggleHideUnreachable = { viewModel.toggleHideUnreachableServers(it) },
                    onAddManualUrl = { input, key -> viewModel.importInput(input, key) },
                    onImportFile = { fileImportLauncher.launch("*/*") },
                    onImportWgConf = { wgConfImportLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                    onUpdateWireGuardNode = { nodeId, name, endpoint, mtuRaw, keepAliveRaw, dnsRaw, jc, jmin, jmax, s1, s2, h1, h2, h3, h4 ->
                        viewModel.updateWireGuardNode(nodeId, name, endpoint, mtuRaw, keepAliveRaw, dnsRaw, jc, jmin, jmax, s1, s2, h1, h2, h3, h4)
                    },
                )
                else -> SettingsScreen(
                    hwid = state.hwid,
                    userAgent = state.userAgent,
                    sendDeviceHeaders = state.sendDeviceHeaders,
                    autoUpdateOnStart = state.autoUpdateOnStart,
                    autoConnectOnStart = state.autoConnectOnStart,
                    autoFailoverEnabled = state.autoFailoverEnabled,
                    pingMode = state.pingMode,
                    coreStrategy = state.coreStrategy,
                    hy2DefaultUpMbps = state.hy2DefaultUpMbps,
                    hy2DefaultDownMbps = state.hy2DefaultDownMbps,
                    geoAssetsUpdatedAtMs = state.geoAssetsUpdatedAtMs,
                    isUpdatingGeoAssets = state.isUpdatingGeoAssets,
                    autoUpdateGeoEnabled = state.autoUpdateGeoEnabled,
                    lastGeoAutoSyncAtMs = state.lastGeoAutoSyncAtMs,
                    onToggleAutoUpdateGeo = { viewModel.setAutoUpdateGeoEnabled(it) },
                    monthlyTrafficMonth = state.monthlyTrafficMonth,
                    monthlyUplinkBytes = state.monthlyUplinkBytes,
                    monthlyDownlinkBytes = state.monthlyDownlinkBytes,
                    onResetMonthlyTraffic = { viewModel.resetMonthlyTraffic() },
                    geoSource = state.geoSource,
                    customGeoIpUrl = state.customGeoIpUrl,
                    customGeoSiteUrl = state.customGeoSiteUrl,
                    geoIpBytes = state.geoIpBytes,
                    geoSiteBytes = state.geoSiteBytes,
                    ruleSetCount = state.ruleSetCount,
                    updateViaVpnEnabled = state.updateViaVpnEnabled,
                    showTechDetails = state.showTechDetails,
                    splitMode = state.splitTunnelMode,
                    splitPackages = state.splitPackages,
                    installedApps = state.installedApps,
                    isLockdownEnabled = state.isLockdownEnabled,
                    onApplyRuBanksGovPreset = { viewModel.applyRuBanksAndGovPreset() },
                    onClearAllSplitPackages = { viewModel.clearAllSplitTunnelPackages() },
                    lastCrashText = state.lastCrashText,
                    logs = state.logs,
                    autoCheckUpdatesEnabled = state.autoCheckUpdatesEnabled,
                    availableUpdate = state.availableUpdate,
                    isCheckingUpdate = state.isCheckingUpdate,
                    updateDownloadState = state.updateDownloadState,
                    updateStatusMessage = state.updateStatusMessage,
                    onToggleAutoCheckUpdates = { viewModel.setAutoCheckUpdatesEnabled(it) },
                    onCheckForUpdates = { viewModel.checkForUpdates(force = true) },
                    onDownloadAndInstallUpdate = { viewModel.downloadAndInstallUpdate(it) },
                    onCancelUpdateDownload = { viewModel.cancelUpdateDownload() },
                    onInstallDownloadedUpdate = { viewModel.installDownloadedUpdate() },
                    onSelectUserAgent = { viewModel.setUserAgent(it) },
                    onToggleSendHeaders = { viewModel.setSendDeviceHeaders(it) },
                    onToggleAutoUpdate = { viewModel.setAutoUpdateOnStart(it) },
                    onToggleAutoConnect = { viewModel.setAutoConnectOnStart(it) },
                    onToggleAutoFailover = { viewModel.setAutoFailoverEnabled(it) },
                    onToggleUpdateViaVpn = { viewModel.setUpdateViaVpnEnabled(it) },
                    onSelectPingMode = { viewModel.setPingMode(it) },
                    onSelectCoreStrategy = { viewModel.setCoreStrategy(it) },
                    onUpdateHy2SpeedLimits = { up, down -> viewModel.updateHy2SpeedLimits(up, down) },
                    onSelectGeoSource = { viewModel.setGeoSource(it) },
                    onUpdateCustomGeoUrls = { ipUrl, siteUrl -> viewModel.updateCustomGeoUrls(ipUrl, siteUrl) },
                    onUpdateGeoAssets = { viewModel.updateGeoAssets() },
                    onImportLocalGeoFile = { geoFileImportLauncher.launch(arrayOf("*/*")) },
                    onExportBackup = { includeSubs, encryptionPassword ->
                        pendingIncludeSubsInBackup = includeSubs
                        pendingBackupPassword = encryptionPassword
                        backupExportLauncher.launch(BackupCodec.defaultFileName())
                    },
                    onPickRestoreBackupFile = {
                        backupRestoreLauncher.launch(arrayOf("application/json", "*/*"))
                    },
                    onClearLogs = { viewModel.clearLogs() },
                    onClearLastCrash = { viewModel.clearLastCrash() },
                    onToggleShowTechDetails = { viewModel.setShowTechDetails(it) },
                    onSetSplitMode = { viewModel.setSplitTunnelMode(it) },
                    onToggleAppPackage = { pkg, en -> viewModel.toggleSplitPackage(pkg, en) },
                    onToggleAppPack = { pack -> viewModel.toggleBypassPack(pack) },
                    onOpenTunnelSettings = { showTunnelSettings = true },
                    onOpenRoutingScreen = { showRoutingScreen = true },
                    onOpenLiveConnections = { showLiveConnections = true },
                    onOpenNetworkDiagnostics = { showNetworkDiagnostics = true },
                    onCheckRealIp = { viewModel.checkRealIp() },
                    onTestUrlScheme = { raw -> viewModel.importInput(raw) },
                    onSubscreenOpenChange = { isSettingsSubOpen = it },
                )
            }
        }

        val showBottomBar = selectedTab != 2 || !isSettingsSubOpen
        AnimatedVisibility(
            visible = showBottomBar,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
            exit = fadeOut(tween(140)) + slideOutVertically(tween(180)) { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            FloatingBottomBar(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
            )
        }
    }

    if (state.keystoreRecoveryRequired) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissKeystoreRecoveryDialog() },
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = "Ошибка расшифровки настроек",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Не удалось открыть EncryptedSharedPreferences (${state.keystoreErrorMessage ?: "Keystore"}). Старый файл сохранён в резервную копию. Сбросить защищённое хранилище и создать новый ключ?",
                    color = VelaMuted,
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmResetEncryptedPrefs() }) {
                    Text("Сбросить", color = VelaAmber, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissKeystoreRecoveryDialog() }) {
                    Text("Позже", color = VelaMuted)
                }
            },
        )
    }

    pendingEncryptedRestoreRaw?.let { rawEncrypted ->
        BackupPasswordPromptDialog(
            onDismiss = {
                pendingEncryptedRestoreRaw = null
                pendingRestorePassword = null
            },
            onConfirm = { pw ->
                pendingEncryptedRestoreRaw = null
                pendingRestorePassword = pw
                pendingRestoreJson = rawEncrypted
            },
        )
    }

    pendingRestoreJson?.let { rawJson ->
        BackupRestoreModeDialog(
            onDismiss = {
                pendingRestoreJson = null
                pendingRestorePassword = null
            },
            onChooseMode = { mode ->
                val pw = pendingRestorePassword
                pendingRestoreJson = null
                pendingRestorePassword = null
                viewModel.importBackupJson(rawJson, mode, pw)
            },
        )
    }

    val effectivePendingImport = pendingQrRoutingPreview ?: pendingDeepLinkInput
    val consumeEffectivePendingImport: () -> Unit = {
        if (pendingQrRoutingPreview != null) {
            pendingQrRoutingPreview = null
        } else {
            onConsumePendingDeepLink()
        }
    }
    effectivePendingImport?.let { rawDeepLink ->
        val preview = remember(rawDeepLink) { DeepLinkParser.describeForConfirmation(rawDeepLink) }
        val isSubscriptionLink = remember(rawDeepLink) {
            DeepLinkParser.parseInput(rawDeepLink) is ImportInput.SubscriptionUrl
        }
        var sendHwidForImport by remember(rawDeepLink, state.sendDeviceHeaders) {
            mutableStateOf(state.sendDeviceHeaders)
        }
        AlertDialog(
            onDismissRequest = consumeEffectivePendingImport,
            containerColor = VelaSurface,
            titleContentColor = VelaText,
            textContentColor = VelaText,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = "Подтвердить импорт",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = preview.typeLabel,
                        color = VelaEmerald,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = preview.preview,
                        color = VelaMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (!preview.warning.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = preview.warning,
                            color = VelaAmber,
                            fontSize = 12.sp,
                        )
                    }
                    if (isSubscriptionLink) {
                        androidx.compose.foundation.layout.Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(
                                checked = sendHwidForImport,
                                onCheckedChange = { sendHwidForImport = it },
                            )
                            Text(
                                text = "Передавать HWID этому серверу",
                                color = VelaText,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        consumeEffectivePendingImport()
                        viewModel.importInput(
                            rawDeepLink,
                            sendHwid = if (isSubscriptionLink) sendHwidForImport else null,
                        )
                    },
                ) {
                    Text("Импортировать", color = VelaEmerald, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = consumeEffectivePendingImport) {
                    Text("Отмена", color = VelaMuted)
                }
            },
        )
    }
}
