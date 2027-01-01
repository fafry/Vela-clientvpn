package com.velavpn.client.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.net.VpnService
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.velavpn.client.VelaApp
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.concurrent.ConcurrentHashMap
import com.velavpn.client.core.backup.BackupChainDto
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupManualNodeDto
import com.velavpn.client.core.backup.BackupRestoreMode
import com.velavpn.client.core.backup.BackupRoutingRuleDto
import com.velavpn.client.core.backup.BackupSubscriptionDto
import com.velavpn.client.core.backup.BackupTunnelSettingsDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.diagnostics.DiagnosticReportSanitizer
import com.velavpn.client.core.diagnostics.DiagnosticsSnapshot
import com.velavpn.client.core.diagnostics.NetworkDiagnosticsRunner
import com.velavpn.client.core.routing.RoutingProfile
import com.velavpn.client.core.routing.RoutingProfileCodec
import com.velavpn.client.core.routing.RoutingProfileTemplateKind
import com.velavpn.client.core.connections.ConnectionEvent
import com.velavpn.client.core.connections.ConnectionTracker
import com.velavpn.client.core.connections.QuickRuleAction
import com.velavpn.client.core.connections.SingBoxConnectionsPoller
import com.velavpn.client.core.vpn.GeoAssetSyncWorker
import com.velavpn.client.data.prefs.DnsPreset
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.update.UpdateCheckResult
import com.velavpn.client.core.update.UpdateChecker
import com.velavpn.client.core.update.UpdateDownloadState
import com.velavpn.client.core.update.UpdateDownloader
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.SubscriptionRepository
import com.velavpn.client.core.subscription.SubscriptionSyncWorker
import com.velavpn.client.core.vpn.AppBypassPacks
import com.velavpn.client.core.vpn.SplitTunnelPresets
import com.velavpn.client.core.vpn.ServerSortOrder
import com.velavpn.client.core.vpn.VelaVpnService
import com.velavpn.client.core.vpn.CoreSelector
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.RealIpChecker
import com.velavpn.client.core.vpn.RealIpInfo
import com.velavpn.client.core.vpn.RuleSetManager
import com.velavpn.client.core.vpn.ServerNodeListFilter
import com.velavpn.client.core.vpn.ServerPingTester
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnLaunchHelper
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.widget.VpnWidgetUpdater
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.data.db.SubscriptionWithNodes
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.DnsMode
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.RoutingPreset
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.components.ServerDisplayFormatter
import com.velavpn.client.ui.screens.TunnelSettingsDraft
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import javax.inject.Inject

@Immutable
data class SpeedSample(
    val downBytesPerSec: Long,
    val upBytesPerSec: Long,
)

@Immutable
data class InstalledAppItem(
    val packageName: String,
    val label: String,
    val isSystem: Boolean = false,
)

@Immutable
data class MainUiState(
    val subscriptions: ImmutableList<SubscriptionWithNodes> = persistentListOf(),
    val selectedNodeId: Long? = null,
    val proxyChains: ImmutableList<ProxyChainEntity> = persistentListOf(),
    val activeChainId: Long? = null,
    val autoSelectModeEnabled: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val xrayTunEngine: com.velavpn.client.data.prefs.XrayTunEngine = com.velavpn.client.data.prefs.XrayTunEngine.VELA_TUN,
    val velaTunStackMode: com.velavpn.client.data.prefs.VelaTunStackMode = com.velavpn.client.data.prefs.VelaTunStackMode.GVISOR,
    val blockQuicEnabled: Boolean = false,
    val localProxyShareEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val isAlwaysOn: Boolean = false,
    val isLockdownEnabled: Boolean = false,
    val applyRoutingToRawJson: Boolean = false,
    val autoCheckUpdatesEnabled: Boolean = true,
    val availableUpdate: AvailableUpdate? = null,
    val isCheckingUpdate: Boolean = false,
    val updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    val updateStatusMessage: String? = null,
    val routingRules: ImmutableList<RoutingRuleEntity> = persistentListOf(),
    val routingProfiles: ImmutableList<RoutingProfile> = persistentListOf(),
    val activeRoutingProfileId: String = RoutingProfile.DEFAULT_PROFILE_ID,
    val routingPreset: RoutingPreset = RoutingPreset.ALL_VPN,
    val bypassCountryCode: String = "ru",
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED,
    val splitPackages: ImmutableSet<String> = persistentSetOf(),
    val installedApps: ImmutableList<InstalledAppItem> = persistentListOf(),
    val hwid: String = "",
    val userAgent: String = "Vela/1.0 (Android)",
    val sendDeviceHeaders: Boolean = true,
    val autoUpdateOnStart: Boolean = true,
    val autoConnectOnStart: Boolean = false,
    val pingMode: PingMode = PingMode.URL_TEST,
    val serverSortMode: ServerSortMode = ServerSortMode.SUBSCRIPTION_ORDER,
    val serverSortOrder: ServerSortOrder = ServerSortOrder.DEFAULT,
    val favoritesFirst: Boolean = false,
    val hideUnreachableServers: Boolean = false,
    val dnsMode: DnsMode = DnsMode.DOH,
    val dnsPreset: DnsPreset = DnsPreset.DEFAULT,
    val fakeIpEnabled: Boolean = false,
    val autoUpdateGeoEnabled: Boolean = true,
    val lastGeoAutoSyncAtMs: Long = 0L,
    val stallDetectionEnabled: Boolean = true,
    val monthlyTrafficMonth: String = "",
    val monthlyUplinkBytes: Long = 0L,
    val monthlyDownlinkBytes: Long = 0L,
    val coreStrategy: CoreStrategy = CoreStrategy.AUTO,
    val tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
    val routingProfilesEnabled: Boolean = true,
    val showSpeedInNotification: Boolean = false,
    val wakeLockEnabled: Boolean = false,
    val muxEnabled: Boolean = false,
    val ipType: IpType = IpType.IPV4,
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val tlsFragmentEnabled: Boolean = false,
    val tlsFragmentPackets: String = "tlshello",
    val tlsFragmentLength: String = "10-20",
    val tlsFragmentInterval: String = "10-20",
    val hy2DefaultUpMbps: Int = 50,
    val hy2DefaultDownMbps: Int = 150,
    val geoAssetsUpdatedAtMs: Long = 0L,
    val geoSource: GeoSource = GeoSource.RUNETFREEDOM,
    val customGeoIpUrl: String = "",
    val customGeoSiteUrl: String = "",
    val geoIpBytes: Long = 0L,
    val geoSiteBytes: Long = 0L,
    val ruleSetCount: Int = 0,
    val updateViaVpnEnabled: Boolean = true,
    val showTechDetails: Boolean = false,
    val favoriteNodeIds: ImmutableSet<Long> = persistentSetOf(),
    val isUpdatingGeoAssets: Boolean = false,
    val isRefreshingSubId: Long? = null,
    val isPinging: Boolean = false,
    val isCheckingIp: Boolean = false,
    val realIpInfo: RealIpInfo? = null,
    val realIpError: String? = null,
    val statusMessage: String? = null,
    val keystoreRecoveryRequired: Boolean = false,
    val keystoreErrorMessage: String? = null,
    val vpnStatus: VpnStatus = VpnStatus.DISCONNECTED,
    val lastError: String? = null,
    val lastCrashText: String? = null,
    val logs: ImmutableList<String> = persistentListOf(),
) {
    val selectedNode: ServerNodeEntity? by lazy(LazyThreadSafetyMode.NONE) {
        var first: ServerNodeEntity? = null
        val targetId = selectedNodeId
        for (sub in subscriptions) {
            for (node in sub.nodes) {
                if (first == null) first = node
                if (node.id == targetId) return@lazy node
            }
        }
        first
    }

    val activeChain: ProxyChainEntity?
        get() = activeChainId?.let { cid -> proxyChains.firstOrNull { it.id == cid } }

    val showTechnicalDetails: Boolean
        get() = showTechDetails
}

private data class LocalPrefsUiState(
    val selectedNodeId: Long? = null,
    val activeChainId: Long? = null,
    val autoSelectModeEnabled: Boolean = false,
    val autoFailoverEnabled: Boolean = true,
    val xrayTunEngine: com.velavpn.client.data.prefs.XrayTunEngine = com.velavpn.client.data.prefs.XrayTunEngine.VELA_TUN,
    val velaTunStackMode: com.velavpn.client.data.prefs.VelaTunStackMode = com.velavpn.client.data.prefs.VelaTunStackMode.GVISOR,
    val blockQuicEnabled: Boolean = false,
    val localProxyShareEnabled: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val autoStartOnBoot: Boolean = false,
    val applyRoutingToRawJson: Boolean = false,
    val autoCheckUpdatesEnabled: Boolean = true,
    val availableUpdate: AvailableUpdate? = null,
    val isCheckingUpdate: Boolean = false,
    val updateDownloadState: UpdateDownloadState = UpdateDownloadState.Idle,
    val updateStatusMessage: String? = null,
    val routingPreset: RoutingPreset = RoutingPreset.ALL_VPN,
    val routingProfiles: List<RoutingProfile> = emptyList(),
    val activeRoutingProfileId: String = RoutingProfile.DEFAULT_PROFILE_ID,
    val bypassCountryCode: String = "ru",
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED,
    val splitPackages: Set<String> = emptySet(),
    val installedApps: List<InstalledAppItem> = emptyList(),
    val hwid: String = "",
    val userAgent: String = "Vela/1.0 (Android)",
    val sendDeviceHeaders: Boolean = true,
    val autoUpdateOnStart: Boolean = true,
    val autoConnectOnStart: Boolean = false,
    val pingMode: PingMode = PingMode.URL_TEST,
    val serverSortMode: ServerSortMode = ServerSortMode.SUBSCRIPTION_ORDER,
    val serverSortOrder: ServerSortOrder = ServerSortOrder.DEFAULT,
    val favoritesFirst: Boolean = false,
    val hideUnreachableServers: Boolean = false,
    val dnsMode: DnsMode = DnsMode.DOH,
    val dnsPreset: DnsPreset = DnsPreset.DEFAULT,
    val fakeIpEnabled: Boolean = false,
    val autoUpdateGeoEnabled: Boolean = true,
    val lastGeoAutoSyncAtMs: Long = 0L,
    val stallDetectionEnabled: Boolean = true,
    val monthlyTrafficMonth: String = "",
    val monthlyUplinkBytes: Long = 0L,
    val monthlyDownlinkBytes: Long = 0L,
    val coreStrategy: CoreStrategy = CoreStrategy.AUTO,
    val tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
    val routingProfilesEnabled: Boolean = true,
    val showSpeedInNotification: Boolean = false,
    val wakeLockEnabled: Boolean = false,
    val muxEnabled: Boolean = false,
    val ipType: IpType = IpType.IPV4,
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val tlsFragmentEnabled: Boolean = false,
    val tlsFragmentPackets: String = "tlshello",
    val tlsFragmentLength: String = "10-20",
    val tlsFragmentInterval: String = "10-20",
    val hy2DefaultUpMbps: Int = 50,
    val hy2DefaultDownMbps: Int = 150,
    val geoAssetsUpdatedAtMs: Long = 0L,
    val geoSource: GeoSource = GeoSource.RUNETFREEDOM,
    val customGeoIpUrl: String = "",
    val customGeoSiteUrl: String = "",
    val geoIpBytes: Long = 0L,
    val geoSiteBytes: Long = 0L,
    val ruleSetCount: Int = 0,
    val updateViaVpnEnabled: Boolean = true,
    val showTechDetails: Boolean = false,
    val favoriteNodeIds: Set<Long> = emptySet(),
    val isUpdatingGeoAssets: Boolean = false,
    val isRefreshingSubId: Long? = null,
    val isPinging: Boolean = false,
    val isCheckingIp: Boolean = false,
    val realIpInfo: RealIpInfo? = null,
    val realIpError: String? = null,
    val statusMessage: String? = null,
    val keystoreRecoveryRequired: Boolean = false,
    val keystoreErrorMessage: String? = null,
)

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repo: SubscriptionRepository,
    private val prefsStore: AppPrefsStore,
    private val pingTester: ServerPingTester,
    private val realIpChecker: RealIpChecker,
    private val ruleSetManager: RuleSetManager,
    private val xrayAssetManager: XrayAssetManager,
    private val connectionsPoller: SingBoxConnectionsPoller,
    private val updateChecker: UpdateChecker,
    private val updateDownloader: UpdateDownloader,
    private val diagnosticsRunner: NetworkDiagnosticsRunner,
    private val json: Json,
) : ViewModel() {

    private val _diagnosticsSnapshot = MutableStateFlow(DiagnosticsSnapshot())
    val diagnosticsSnapshot: StateFlow<DiagnosticsSnapshot> = _diagnosticsSnapshot

    val liveConnections: StateFlow<List<ConnectionEvent>> = ConnectionTracker.events
    val connectionsPaused: StateFlow<Boolean> = ConnectionTracker.isPaused
    val connectionsGrouped: StateFlow<Boolean> = ConnectionTracker.groupByDomain

    private val _speedHistory = MutableStateFlow<ImmutableList<SpeedSample>>(persistentListOf())
    val speedHistory: StateFlow<ImmutableList<SpeedSample>> = _speedHistory

    private var lastAutoPingMs: Long = 0L
    private var updateDownloadJob: kotlinx.coroutines.Job? = null

    private val localPrefs = MutableStateFlow(
        LocalPrefsUiState(
            selectedNodeId = prefsStore.selectedNodeId,
            activeChainId = prefsStore.activeChainId,
            autoSelectModeEnabled = prefsStore.autoSelectModeEnabled,
            autoFailoverEnabled = prefsStore.autoFailoverEnabled,
            routingPreset = prefsStore.routingPreset,
            bypassCountryCode = prefsStore.bypassCountryCode,
            splitTunnelMode = prefsStore.splitTunnelMode,
            splitPackages = prefsStore.splitTunnelPackages,
            hwid = prefsStore.getOrCreateHwid(),
            userAgent = prefsStore.userAgent,
            sendDeviceHeaders = prefsStore.sendDeviceHeaders,
            autoUpdateOnStart = prefsStore.autoUpdateOnStart,
            autoConnectOnStart = prefsStore.autoConnectOnStart,
            pingMode = prefsStore.pingMode,
            serverSortMode = prefsStore.serverSortMode,
            serverSortOrder = prefsStore.serverSortOrder,
            favoritesFirst = prefsStore.favoritesFirst,
            hideUnreachableServers = prefsStore.hideUnreachableServers,
            dnsMode = prefsStore.dnsMode,
            dnsPreset = prefsStore.dnsPreset,
            fakeIpEnabled = prefsStore.fakeIpEnabled,
            autoUpdateGeoEnabled = prefsStore.autoUpdateGeoEnabled,
            lastGeoAutoSyncAtMs = prefsStore.lastGeoAutoSyncAtMs,
            stallDetectionEnabled = prefsStore.stallDetectionEnabled,
            monthlyTrafficMonth = AppPrefsStore.currentYearMonth(),
            monthlyUplinkBytes = prefsStore.getMonthlyTrafficForMonth().first,
            monthlyDownlinkBytes = prefsStore.getMonthlyTrafficForMonth().second,
            coreStrategy = prefsStore.coreStrategy,
            tunnelMode = prefsStore.tunnelMode,
            routingProfilesEnabled = prefsStore.routingProfilesEnabled,
            showSpeedInNotification = prefsStore.showSpeedInNotification,
            wakeLockEnabled = prefsStore.wakeLockEnabled,
            muxEnabled = prefsStore.muxEnabled,
            ipType = prefsStore.ipType,
            customDnsEnabled = prefsStore.customDnsEnabled,
            customDnsUrl = prefsStore.customDnsUrl,
            tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
            tlsFragmentPackets = prefsStore.tlsFragmentPackets,
            tlsFragmentLength = prefsStore.tlsFragmentLength,
            tlsFragmentInterval = prefsStore.tlsFragmentInterval,
            hy2DefaultUpMbps = prefsStore.hy2DefaultUpMbps,
            hy2DefaultDownMbps = prefsStore.hy2DefaultDownMbps,
            xrayTunEngine = prefsStore.xrayTunEngine,
            velaTunStackMode = prefsStore.velaTunStackMode,
            blockQuicEnabled = prefsStore.blockQuicEnabled,
            localProxyShareEnabled = prefsStore.localProxyShareEnabled,
            killSwitchEnabled = prefsStore.killSwitchEnabled,
            autoStartOnBoot = prefsStore.autoStartOnBoot,
            applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
            autoCheckUpdatesEnabled = prefsStore.autoCheckUpdatesEnabled,
            geoAssetsUpdatedAtMs = prefsStore.geoAssetsUpdatedAtMs,
            geoSource = prefsStore.geoSource,
            customGeoIpUrl = prefsStore.customGeoIpUrl,
            customGeoSiteUrl = prefsStore.customGeoSiteUrl,
            updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
            showTechDetails = prefsStore.showTechDetails,
            favoriteNodeIds = prefsStore.favoriteNodeIds,
            keystoreRecoveryRequired = prefsStore.keystoreRecoveryRequired,
            keystoreErrorMessage = prefsStore.keystoreErrorMessage,
        )
    )

    private val dbFlow = combine(
        repo.observeSubscriptionsWithNodes(),
        repo.observeRoutingRules(),
        repo.observeProxyChains(),
    ) { subs, rules, chains -> Triple(subs, rules, chains) }

    // Logs are collected directly inside LogsSubscreen so log bursts never recompose root screens.
    private val vpnFlow = combine(
        VpnRuntimeState.status,
        VpnRuntimeState.lastError,
        VpnRuntimeState.lastCrashText,
        combine(VpnRuntimeState.isAlwaysOn, VpnRuntimeState.isLockdownEnabled) { a, l -> a to l },
    ) { status, lastError, lastCrash, sysFlags ->
        VpnCombinedSnapshot(status, lastError, lastCrash, sysFlags.first, sysFlags.second)
    }

    private val vpnLaunchExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val msg = throwable.message ?: throwable::class.java.simpleName
        VpnRuntimeState.appendLog("VPN launch exception: $msg\n${throwable.stackTraceToString()}", LogSource.APP)
        VpnRuntimeState.updateStatus(VpnStatus.ERROR, error = msg)
        localPrefs.update { it.copy(statusMessage = "VPN error: $msg") }
    }

    val uiState: StateFlow<MainUiState> = combine(
        dbFlow,
        localPrefs,
        vpnFlow,
    ) { (subs, rules, chains), local, vpn ->
        MainUiState(
            subscriptions = subs.toImmutableList(),
            selectedNodeId = local.selectedNodeId,
            proxyChains = chains.toImmutableList(),
            activeChainId = local.activeChainId,
            autoSelectModeEnabled = local.autoSelectModeEnabled,
            autoFailoverEnabled = local.autoFailoverEnabled,
            xrayTunEngine = local.xrayTunEngine,
            velaTunStackMode = local.velaTunStackMode,
            blockQuicEnabled = local.blockQuicEnabled,
            localProxyShareEnabled = local.localProxyShareEnabled,
            killSwitchEnabled = local.killSwitchEnabled,
            autoStartOnBoot = local.autoStartOnBoot,
            applyRoutingToRawJson = local.applyRoutingToRawJson,
            autoCheckUpdatesEnabled = local.autoCheckUpdatesEnabled,
            availableUpdate = local.availableUpdate,
            isCheckingUpdate = local.isCheckingUpdate,
            updateDownloadState = local.updateDownloadState,
            updateStatusMessage = local.updateStatusMessage,
            routingRules = rules.toImmutableList(),
            routingProfiles = local.routingProfiles.toImmutableList(),
            activeRoutingProfileId = local.activeRoutingProfileId,
            routingPreset = local.routingPreset,
            bypassCountryCode = local.bypassCountryCode,
            splitTunnelMode = local.splitTunnelMode,
            splitPackages = local.splitPackages.toImmutableSet(),
            installedApps = local.installedApps.toImmutableList(),
            hwid = local.hwid,
            userAgent = local.userAgent,
            sendDeviceHeaders = local.sendDeviceHeaders,
            autoUpdateOnStart = local.autoUpdateOnStart,
            autoConnectOnStart = local.autoConnectOnStart,
            pingMode = local.pingMode,
            serverSortMode = local.serverSortMode,
            serverSortOrder = local.serverSortOrder,
            favoritesFirst = local.favoritesFirst,
            hideUnreachableServers = local.hideUnreachableServers,
            dnsMode = local.dnsMode,
            dnsPreset = local.dnsPreset,
            fakeIpEnabled = local.fakeIpEnabled,
            autoUpdateGeoEnabled = local.autoUpdateGeoEnabled,
            lastGeoAutoSyncAtMs = local.lastGeoAutoSyncAtMs,
            stallDetectionEnabled = local.stallDetectionEnabled,
            monthlyTrafficMonth = local.monthlyTrafficMonth,
            monthlyUplinkBytes = local.monthlyUplinkBytes,
            monthlyDownlinkBytes = local.monthlyDownlinkBytes,
            coreStrategy = local.coreStrategy,
            tunnelMode = local.tunnelMode,
            routingProfilesEnabled = local.routingProfilesEnabled,
            showSpeedInNotification = local.showSpeedInNotification,
            wakeLockEnabled = local.wakeLockEnabled,
            muxEnabled = local.muxEnabled,
            ipType = local.ipType,
            customDnsEnabled = local.customDnsEnabled,
            customDnsUrl = local.customDnsUrl,
            tlsFragmentEnabled = local.tlsFragmentEnabled,
            tlsFragmentPackets = local.tlsFragmentPackets,
            tlsFragmentLength = local.tlsFragmentLength,
            tlsFragmentInterval = local.tlsFragmentInterval,
            hy2DefaultUpMbps = local.hy2DefaultUpMbps,
            hy2DefaultDownMbps = local.hy2DefaultDownMbps,
            geoAssetsUpdatedAtMs = local.geoAssetsUpdatedAtMs,
            geoSource = local.geoSource,
            customGeoIpUrl = local.customGeoIpUrl,
            customGeoSiteUrl = local.customGeoSiteUrl,
            geoIpBytes = local.geoIpBytes,
            geoSiteBytes = local.geoSiteBytes,
            ruleSetCount = local.ruleSetCount,
            updateViaVpnEnabled = local.updateViaVpnEnabled,
            showTechDetails = local.showTechDetails,
            favoriteNodeIds = local.favoriteNodeIds.toImmutableSet(),
            isUpdatingGeoAssets = local.isUpdatingGeoAssets,
            isRefreshingSubId = local.isRefreshingSubId,
            isPinging = local.isPinging,
            isCheckingIp = local.isCheckingIp,
            realIpInfo = local.realIpInfo,
            realIpError = local.realIpError,
            statusMessage = local.statusMessage,
            keystoreRecoveryRequired = local.keystoreRecoveryRequired,
            keystoreErrorMessage = local.keystoreErrorMessage,
            vpnStatus = vpn.status,
            lastError = vpn.lastError,
            lastCrashText = vpn.lastCrashText,
            isAlwaysOn = vpn.isAlwaysOn,
            isLockdownEnabled = vpn.isLockdownEnabled,
            logs = persistentListOf(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MainUiState())

    init {
        loadInstalledApps()
        refreshGeoSummary()
        initRoutingProfiles()
        SubscriptionSyncWorker.scheduleGlobalFallback(appContext)
        viewModelScope.launch {
            combine(
                VpnRuntimeState.status,
                VpnRuntimeState.rxBytesPerSec,
                VpnRuntimeState.txBytesPerSec,
            ) { status, rx, tx -> Triple(status, rx, tx) }
                .collect { (status, rx, tx) ->
                    if (status == VpnStatus.DISCONNECTED) {
                        if (_speedHistory.value.isNotEmpty()) {
                            _speedHistory.value = persistentListOf()
                        }
                    } else if (status == VpnStatus.CONNECTED) {
                        val next = (_speedHistory.value + SpeedSample(rx, tx)).takeLast(60).toImmutableList()
                        _speedHistory.value = next
                    }
                }
        }
        viewModelScope.launch {
            combine(
                VpnRuntimeState.monthlyTrafficMonth,
                VpnRuntimeState.monthlyTxBytes,
                VpnRuntimeState.monthlyRxBytes,
            ) { month, up, down -> Triple(month, up, down) }
                .collect { (month, up, down) ->
                    if (month.isNotEmpty()) {
                        localPrefs.update {
                            it.copy(
                                monthlyTrafficMonth = month,
                                monthlyUplinkBytes = up,
                                monthlyDownlinkBytes = down,
                            )
                        }
                    }
                }
        }
        viewModelScope.launch {
            if (prefsStore.autoUpdateOnStart) {
                repo.refreshAllSubscriptions()
            }
            if (updateChecker.shouldAutoCheck()) {
                checkForUpdates(force = false, silent = true)
            }
            if (prefsStore.autoConnectOnStart) {
                VpnIpcBridge.hydrateFromPersistedState(appContext)
                VpnIpcBridge.requestStateSync(appContext)
                kotlinx.coroutines.delay(250L)
                val statusNow = VpnRuntimeState.status.value
                val persisted = VpnIpcBridge.loadPersistedState(appContext)?.status
                    ?.let { runCatching { VpnStatus.valueOf(it) }.getOrNull() }
                val alreadyActive = statusNow != VpnStatus.DISCONNECTED ||
                    persisted == VpnStatus.CONNECTED ||
                    persisted == VpnStatus.CONNECTING ||
                    persisted == VpnStatus.PAUSED
                if (!alreadyActive && VpnService.prepare(appContext) == null) {
                    startVpn()
                }
            }
        }
    }

    fun dismissStatusMessage() {
        localPrefs.update { it.copy(statusMessage = null) }
    }

    fun showStatusMessage(message: String) {
        localPrefs.update { it.copy(statusMessage = message) }
    }

    fun importWireGuardConf(rawConfText: String, fileName: String? = null) {
        viewModelScope.launch {
            localPrefs.update { it.copy(statusMessage = "Импорт .conf...") }
            val result = repo.importWireGuardConf(rawConfText, fileName)
            result.fold(
                onSuccess = { msg ->
                    val all = repo.getAllNodes()
                    val selected = prefsStore.selectedNodeId ?: all.firstOrNull()?.id
                    if (selected != null) prefsStore.selectedNodeId = selected
                    localPrefs.update { it.copy(selectedNodeId = selected, statusMessage = msg) }
                },
                onFailure = { err ->
                    localPrefs.update { it.copy(statusMessage = "Ошибка импорта .conf: ${err.message}") }
                },
            )
        }
    }

    fun updateWireGuardNode(
        nodeId: Long,
        name: String,
        endpoint: String,
        mtuRaw: String,
        keepAliveRaw: String,
        dnsRaw: String,
        jcRaw: String = "",
        jminRaw: String = "",
        jmaxRaw: String = "",
        s1Raw: String = "",
        s2Raw: String = "",
        h1Raw: String = "",
        h2Raw: String = "",
        h3Raw: String = "",
        h4Raw: String = "",
    ) {
        viewModelScope.launch {
            val mtu = mtuRaw.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            if (mtuRaw.trim().isNotEmpty() && mtu == null) {
                localPrefs.update { it.copy(statusMessage = "MTU должно быть целым числом (576–9000)") }
                return@launch
            }
            val keepAlive = keepAliveRaw.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            if (keepAliveRaw.trim().isNotEmpty() && keepAlive == null) {
                localPrefs.update { it.copy(statusMessage = "PersistentKeepalive должно быть целым числом (0–65535)") }
                return@launch
            }
            fun parseOptInt(raw: String, label: String): Pair<Boolean, Int?> {
                val t = raw.trim()
                if (t.isEmpty()) return true to null
                val v = t.toIntOrNull()
                if (v == null) {
                    localPrefs.update { it.copy(statusMessage = "$label должно быть целым числом") }
                    return false to null
                }
                return true to v
            }
            fun parseOptLong(raw: String, label: String): Pair<Boolean, Long?> {
                val t = raw.trim()
                if (t.isEmpty()) return true to null
                val v = t.toLongOrNull()
                if (v == null) {
                    localPrefs.update { it.copy(statusMessage = "$label должно быть целым числом") }
                    return false to null
                }
                return true to v
            }
            val (okJc, jc) = parseOptInt(jcRaw, "Jc"); if (!okJc) return@launch
            val (okJmin, jmin) = parseOptInt(jminRaw, "Jmin"); if (!okJmin) return@launch
            val (okJmax, jmax) = parseOptInt(jmaxRaw, "Jmax"); if (!okJmax) return@launch
            val (okS1, s1) = parseOptInt(s1Raw, "S1"); if (!okS1) return@launch
            val (okS2, s2) = parseOptInt(s2Raw, "S2"); if (!okS2) return@launch
            val (okH1, h1) = parseOptLong(h1Raw, "H1"); if (!okH1) return@launch
            val (okH2, h2) = parseOptLong(h2Raw, "H2"); if (!okH2) return@launch
            val (okH3, h3) = parseOptLong(h3Raw, "H3"); if (!okH3) return@launch
            val (okH4, h4) = parseOptLong(h4Raw, "H4"); if (!okH4) return@launch
            val dnsList = dnsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            repo.updateWireGuardNode(
                nodeId = nodeId,
                newName = name,
                newEndpoint = endpoint,
                newMtu = mtu,
                newKeepAlive = keepAlive,
                newDns = dnsList,
                jc = jc,
                jmin = jmin,
                jmax = jmax,
                s1 = s1,
                s2 = s2,
                h1 = h1,
                h2 = h2,
                h3 = h3,
                h4 = h4,
                updateAwgParams = true,
            ).fold(
                onSuccess = { updated ->
                    localPrefs.update { it.copy(statusMessage = "Сохранено: ${updated.name}") }
                },
                onFailure = { err ->
                    localPrefs.update { it.copy(statusMessage = "Ошибка сохранения: ${err.message}") }
                },
            )
        }
    }

    fun importInput(raw: String, decryptionKey: String? = null, sendHwid: Boolean? = null) {
        viewModelScope.launch {
            localPrefs.update { it.copy(statusMessage = "Импорт...") }
            val result = repo.importFromUserInput(raw, decryptionKey, sendHwid)
            result.fold(
                onSuccess = { msg ->
                    val all = repo.getAllNodes()
                    val selected = prefsStore.selectedNodeId ?: all.firstOrNull()?.id
                    if (selected != null) prefsStore.selectedNodeId = selected
                    localPrefs.update { it.copy(selectedNodeId = selected, statusMessage = msg) }
                },
                onFailure = { err ->
                    localPrefs.update { it.copy(statusMessage = "Ошибка импорта: ${err.message}") }
                },
            )
        }
    }

    fun selectNode(nodeId: Long) {
        prefsStore.selectedNodeId = nodeId
        prefsStore.activeChainId = null
        prefsStore.autoSelectModeEnabled = false
        localPrefs.update {
            it.copy(
                selectedNodeId = nodeId,
                activeChainId = null,
                autoSelectModeEnabled = false,
            )
        }
        VpnWidgetUpdater.updateAllAsync(appContext)
    }

    fun selectAutoMode() {
        prefsStore.autoSelectModeEnabled = true
        prefsStore.activeChainId = null
        localPrefs.update {
            it.copy(
                autoSelectModeEnabled = true,
                activeChainId = null,
            )
        }
        VpnWidgetUpdater.updateAllAsync(appContext)
    }

    fun selectChain(chainId: Long) {
        prefsStore.activeChainId = chainId
        prefsStore.autoSelectModeEnabled = false
        localPrefs.update {
            it.copy(
                activeChainId = chainId,
                autoSelectModeEnabled = false,
            )
        }
        VpnWidgetUpdater.updateAllAsync(appContext)
    }

    fun createProxyChain(name: String, entryNodeId: Long, exitNodeId: Long) {
        viewModelScope.launch {
            val id = repo.saveProxyChain(name, entryNodeId, exitNodeId)
            prefsStore.activeChainId = id
            prefsStore.autoSelectModeEnabled = false
            localPrefs.update {
                it.copy(
                    activeChainId = id,
                    autoSelectModeEnabled = false,
                    statusMessage = "Цепочка «$name» создана",
                )
            }
        }
    }

    fun deleteProxyChain(chain: ProxyChainEntity) {
        viewModelScope.launch {
            repo.deleteProxyChain(chain)
            localPrefs.update {
                it.copy(
                    activeChainId = if (it.activeChainId == chain.id) null else it.activeChainId,
                    statusMessage = "Цепочка удалена",
                )
            }
        }
    }

    fun refreshSubscription(subId: Long) {
        viewModelScope.launch {
            localPrefs.update { it.copy(isRefreshingSubId = subId) }
            val res = repo.refreshSubscription(subId)
            val msg = res.fold(
                onSuccess = { count -> "Обновлено: $count сервер(ов)" },
                onFailure = { err -> "Ошибка обновления: ${err.message}" },
            )
            localPrefs.update { it.copy(isRefreshingSubId = null, statusMessage = msg) }
        }
    }

    fun deleteSubscription(sub: SubscriptionEntity) {
        viewModelScope.launch {
            repo.deleteSubscription(sub)
            localPrefs.update {
                it.copy(
                    selectedNodeId = prefsStore.selectedNodeId,
                    activeChainId = prefsStore.activeChainId,
                    favoriteNodeIds = prefsStore.favoriteNodeIds,
                    statusMessage = "Удалена подписка «${sub.title}»",
                )
            }
        }
    }

    fun pingAllServers() {
        viewModelScope.launch {
            val nodes = repo.getAllNodes()
            if (nodes.isEmpty()) return@launch
            val mode = prefsStore.pingMode
            val semaphore = Semaphore(5)
            val pendingUpdates = ConcurrentHashMap<Long, Int?>()
            localPrefs.update { it.copy(isPinging = true) }

            suspend fun flushPending() {
                if (pendingUpdates.isEmpty()) return
                val snapshot = HashMap<Long, Int?>(pendingUpdates.size)
                val it = pendingUpdates.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    snapshot[entry.key] = entry.value
                    it.remove()
                }
                if (snapshot.isNotEmpty()) {
                    repo.updateNodeLatenciesBatch(snapshot)
                }
            }

            try {
                coroutineScope {
                    val flushJob = launch {
                        while (isActive) {
                            delay(180L)
                            flushPending()
                        }
                    }
                    try {
                        nodes.map { node ->
                            async {
                                semaphore.withPermit {
                                    val spec = runCatching {
                                        json.decodeFromString<ProxyOutboundSpec>(node.outboundSpecJson)
                                            .copy(rawFullConfigJson = node.rawFullSingBoxJson)
                                    }.getOrNull()
                                    val supportsPing = spec == null || ServerPingTester.isStatelessPingSupported(spec)
                                    val ms = if (spec != null) {
                                        pingTester.measureNodeDelayMs(spec, mode, node.rawFormat)
                                    } else {
                                        pingTester.measureLatencyMs(node.host, node.port, mode)
                                    }
                                    pendingUpdates[node.id] = if (!supportsPing) null else (ms ?: -1)
                                }
                            }
                        }.awaitAll()
                    } finally {
                        flushJob.cancel()
                        flushPending()
                    }
                }
                VpnWidgetUpdater.updateAllAsync(appContext)
            } finally {
                localPrefs.update { it.copy(isPinging = false) }
            }
        }
    }

    fun autoSelectFastest() {
        viewModelScope.launch {
            val nodes = repo.getAllNodes()
            if (nodes.isEmpty()) return@launch
            val mode = prefsStore.pingMode
            val semaphore = Semaphore(5)
            localPrefs.update { it.copy(isPinging = true) }
            try {
                val measured = coroutineScope {
                    nodes.map { node ->
                        async {
                            semaphore.withPermit {
                                val spec = runCatching {
                                    json.decodeFromString<ProxyOutboundSpec>(node.outboundSpecJson)
                                        .copy(rawFullConfigJson = node.rawFullSingBoxJson)
                                }.getOrNull()
                                val supportsPing = spec == null || ServerPingTester.isStatelessPingSupported(spec)
                                val ms = if (spec != null) {
                                    pingTester.measureNodeDelayMs(spec, mode, node.rawFormat)
                                } else {
                                    pingTester.measureLatencyMs(node.host, node.port, mode)
                                }
                                repo.updateNodeLatency(node.id, if (!supportsPing) null else (ms ?: -1))
                                node to ms
                            }
                        }
                    }.awaitAll()
                }
                val fastest = measured.filter { it.second != null && it.second!! > 0 }.minByOrNull { it.second!! }
                if (fastest != null) {
                    prefsStore.selectedNodeId = fastest.first.id
                    val bestLabel = ServerDisplayFormatter.formatNodeWithFlag(fastest.first.flagEmoji, fastest.first.name)
                    localPrefs.update {
                        it.copy(
                            selectedNodeId = fastest.first.id,
                            statusMessage = "Самый быстрый: $bestLabel (${fastest.second} мс)",
                        )
                    }
                } else {
                    localPrefs.update {
                        it.copy(statusMessage = "Не найдено доступных серверов при пинге")
                    }
                }
                VpnWidgetUpdater.updateAllAsync(appContext)
            } finally {
                localPrefs.update { it.copy(isPinging = false) }
            }
        }
    }

    fun setServerSortMode(mode: ServerSortMode) {
        prefsStore.serverSortMode = mode
        val order = if (mode == ServerSortMode.BY_PING) ServerSortOrder.PING_ASC else ServerSortOrder.DEFAULT
        prefsStore.serverSortOrder = order
        localPrefs.update { it.copy(serverSortMode = mode, serverSortOrder = order) }
    }

    fun setServerSortOrder(order: ServerSortOrder) {
        prefsStore.serverSortOrder = order
        val legacy = if (order == ServerSortOrder.PING_ASC) ServerSortMode.BY_PING else ServerSortMode.SUBSCRIPTION_ORDER
        localPrefs.update { it.copy(serverSortOrder = order, serverSortMode = legacy) }
    }

    fun setFavoritesFirst(enabled: Boolean) {
        prefsStore.favoritesFirst = enabled
        localPrefs.update { it.copy(favoritesFirst = enabled) }
    }

    fun toggleHideUnreachableServers(hide: Boolean) {
        prefsStore.hideUnreachableServers = hide
        localPrefs.update { it.copy(hideUnreachableServers = hide) }
    }

    fun checkRealIp() {
        viewModelScope.launch {
            val viaVpn = VpnRuntimeState.status.value == VpnStatus.CONNECTED
            localPrefs.update { it.copy(isCheckingIp = true, realIpError = null) }
            val res = realIpChecker.checkPublicIp(
                viaVpn = viaVpn,
                tunnelMode = prefsStore.tunnelMode,
            )
            res.fold(
                onSuccess = { info ->
                    localPrefs.update { it.copy(isCheckingIp = false, realIpInfo = info, realIpError = null) }
                },
                onFailure = { err ->
                    localPrefs.update {
                        it.copy(
                            isCheckingIp = false,
                            realIpError = err.message ?: "Не удалось определить IP",
                        )
                    }
                },
            )
        }
    }

    fun dismissRealIpInfo() {
        localPrefs.update { it.copy(realIpInfo = null, realIpError = null) }
    }

    fun startVpn() {
        viewModelScope.launch(vpnLaunchExceptionHandler) {
            val allNodes = repo.getAllNodes()
            val enabledRules = withContext(Dispatchers.IO) {
                repo.getEnabledRulesOnce()
            }
            val chainId = localPrefs.value.activeChainId
            if (chainId != null) {
                val chain = repo.getProxyChainById(chainId)
                val entryNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.entryNodeId } }
                val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
                if (chain == null || entryNode == null || exitNode == null) {
                    localPrefs.update { it.copy(statusMessage = "Узел цепочки недоступен — выберите другой сервер или цепочку") }
                    return@launch
                }
                val title = "${entryNode.flagEmoji} → ${exitNode.flagEmoji} ${ServerDisplayFormatter.stripLeadingFlagEmoji(exitNode.name)}".trim()
                val preCore = runCatching {
                    val eSpec = json.decodeFromString<ProxyOutboundSpec>(entryNode.outboundSpecJson)
                        .copy(rawFullConfigJson = entryNode.rawFullSingBoxJson)
                    val xSpec = json.decodeFromString<ProxyOutboundSpec>(exitNode.outboundSpecJson)
                        .copy(rawFullConfigJson = exitNode.rawFullSingBoxJson)
                    CoreSelector.selectChainCore(eSpec, xSpec, prefsStore.coreStrategy, entryNode.rawFormat, exitNode.rawFormat).core
                }.getOrNull()
                VpnRuntimeState.updateStatus(VpnStatus.CONNECTING, exitNode.id, title, coreType = preCore)
                val selection = VpnLaunchHelper.buildAndStartChain(
                    context = appContext,
                    chain = chain,
                    entryNode = entryNode,
                    exitNode = exitNode,
                    prefsStore = prefsStore,
                    xrayAssetManager = xrayAssetManager,
                    ruleSetManager = ruleSetManager,
                    enabledRules = enabledRules,
                    json = json,
                )
                selection.forcedReason?.let { reason ->
                    localPrefs.update { it.copy(statusMessage = reason) }
                }
                return@launch
            }

            if (localPrefs.value.autoSelectModeEnabled) {
                if (allNodes.isEmpty()) {
                    localPrefs.update { it.copy(statusMessage = "Добавьте серверы для автовыбора") }
                    return@launch
                }
                val now = System.currentTimeMillis()
                val hasFreshLatencies = allNodes.any { (it.latencyMs ?: 0) > 0 } &&
                    (now - lastAutoPingMs) <= 30 * 60_000L
                val measuredNodes = if (hasFreshLatencies) {
                    allNodes
                } else {
                    localPrefs.update { it.copy(isPinging = true, statusMessage = "Подбор лучшего сервера...") }
                    try {
                        val mode = prefsStore.pingMode
                        val semaphore = Semaphore(5)
                        val refreshed = coroutineScope {
                            allNodes.take(15).map { node ->
                                async {
                                    semaphore.withPermit {
                                        val spec = runCatching {
                                            json.decodeFromString<ProxyOutboundSpec>(node.outboundSpecJson)
                                                .copy(rawFullConfigJson = node.rawFullSingBoxJson)
                                        }.getOrNull()
                                        val ms = if (spec != null) {
                                            pingTester.measureNodeDelayMs(spec, mode, node.rawFormat)
                                        } else {
                                            pingTester.measureLatencyMs(node.host, node.port, mode)
                                        }
                                        repo.updateNodeLatency(node.id, ms ?: -1)
                                        node.copy(latencyMs = ms ?: -1)
                                    }
                                }
                            }.awaitAll()
                        }
                        lastAutoPingMs = System.currentTimeMillis()
                        refreshed
                    } finally {
                        localPrefs.update { it.copy(isPinging = false) }
                    }
                }

                val best = ServerNodeListFilter.filterAndSort(
                    nodes = measuredNodes,
                    sortMode = ServerSortMode.BY_PING,
                    hideUnreachable = false,
                ).firstOrNull() ?: measuredNodes.first()

                prefsStore.selectedNodeId = best.id
                localPrefs.update { it.copy(selectedNodeId = best.id) }
                val autoTitle = "🚀 Авто | ${ServerDisplayFormatter.formatNodeWithFlag(best.flagEmoji, best.name)}"
                val preAutoCore = runCatching {
                    val spec = json.decodeFromString<ProxyOutboundSpec>(best.outboundSpecJson)
                        .copy(rawFullConfigJson = best.rawFullSingBoxJson)
                    CoreSelector.selectCore(spec, prefsStore.coreStrategy, best.rawFormat).core
                }.getOrNull()
                VpnRuntimeState.updateStatus(VpnStatus.CONNECTING, best.id, autoTitle, coreType = preAutoCore)
                val selection = VpnLaunchHelper.buildAndStartNode(
                    context = appContext,
                    node = best,
                    prefsStore = prefsStore,
                    xrayAssetManager = xrayAssetManager,
                    ruleSetManager = ruleSetManager,
                    enabledRules = enabledRules,
                    json = json,
                    allCandidates = measuredNodes,
                    isAutoSelectMode = true,
                    autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                )
                selection.forcedReason?.let { reason ->
                    localPrefs.update { it.copy(statusMessage = reason) }
                }
                return@launch
            }

            val selected = allNodes.firstOrNull { it.id == localPrefs.value.selectedNodeId }
                ?: allNodes.firstOrNull()
            if (selected == null) {
                localPrefs.update { it.copy(statusMessage = "Сначала добавьте и выберите сервер") }
                return@launch
            }
            prefsStore.selectedNodeId = selected.id
            localPrefs.update { it.copy(selectedNodeId = selected.id) }

            val preCore = runCatching {
                val spec = json.decodeFromString<ProxyOutboundSpec>(selected.outboundSpecJson)
                    .copy(rawFullConfigJson = selected.rawFullSingBoxJson)
                CoreSelector.selectCore(spec, prefsStore.coreStrategy, selected.rawFormat).core
            }.getOrNull()
            VpnRuntimeState.updateStatus(VpnStatus.CONNECTING, selected.id, selected.name, coreType = preCore)
            try {
                val selection = VpnLaunchHelper.buildAndStartNode(
                    context = appContext,
                    node = selected,
                    prefsStore = prefsStore,
                    xrayAssetManager = xrayAssetManager,
                    ruleSetManager = ruleSetManager,
                    enabledRules = enabledRules,
                    json = json,
                    allCandidates = allNodes,
                    isAutoSelectMode = false,
                    autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                )
                selection.forcedReason?.let { reason ->
                    localPrefs.update { it.copy(statusMessage = reason) }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val msg = t.message ?: t::class.java.simpleName
                VpnRuntimeState.appendLog("Start VPN error: $msg\n${t.stackTraceToString()}", LogSource.APP)
                VpnRuntimeState.updateStatus(VpnStatus.ERROR, selected.id, selected.name, error = msg)
                localPrefs.update { it.copy(statusMessage = "VPN start error: $msg") }
            }
        }
    }

    fun pauseVpn() {
        VelaVpnService.pauseActiveService(appContext)
    }

    fun confirmResetEncryptedPrefs() {
        val ok = prefsStore.confirmResetEncryptedPrefs()
        localPrefs.update {
            it.copy(
                keystoreRecoveryRequired = prefsStore.keystoreRecoveryRequired,
                keystoreErrorMessage = prefsStore.keystoreErrorMessage,
                statusMessage = if (ok) {
                    "Защищённое хранилище сброшено и пересоздано"
                } else {
                    "Не удалось пересоздать защищённое хранилище"
                },
            )
        }
    }

    fun dismissKeystoreRecoveryDialog() {
        localPrefs.update { it.copy(keystoreRecoveryRequired = false) }
    }

    fun resumeVpn() {
        // Inside the app (foreground) we always have full access to DB/prefs and can restart
        // cleanly via ACTION_START with the current/selected server, chain, or Auto mode.
        // This avoids getting stuck in PAUSED when the background service process was killed
        // after stopForegroundCompat() or starting a stale server if the user changed selection.
        startVpn()
    }

    fun stopVpn() {
        val wasPaused = VpnRuntimeState.status.value == VpnStatus.PAUSED
        VelaVpnService.stopAllServices(appContext)
        if (wasPaused) {
            // Immediately reflect DISCONNECTED in UI & widget even if the paused worker process died.
            VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
            VpnWidgetUpdater.updateAllAsync(appContext)
        }
    }

    fun setRoutingPreset(preset: RoutingPreset) {
        prefsStore.routingPreset = preset
        localPrefs.update { it.copy(routingPreset = preset) }
        viewModelScope.launch(Dispatchers.IO) {
            val (profiles, activeId) = repo.syncActiveRoutingProfileFromDb(presetOverride = preset)
            localPrefs.update { it.copy(routingProfiles = profiles, activeRoutingProfileId = activeId) }
        }
    }

    private fun initRoutingProfiles() {
        viewModelScope.launch(Dispatchers.IO) {
            val (profiles, activeId) = repo.ensureRoutingProfilesInitialized()
            localPrefs.update {
                it.copy(
                    routingProfiles = profiles,
                    activeRoutingProfileId = activeId,
                )
            }
        }
    }

    fun switchRoutingProfile(profileId: String, onSwitchedWhileActive: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.switchRoutingProfile(profileId) ?: return@launch
            val (profiles, activeId) = res
            val active = profiles.firstOrNull { it.id == activeId }
            localPrefs.update {
                it.copy(
                    routingProfiles = profiles,
                    activeRoutingProfileId = activeId,
                    routingPreset = active?.resolvedPreset ?: prefsStore.routingPreset,
                    bypassCountryCode = active?.bypassCountryCode ?: prefsStore.bypassCountryCode,
                    routingProfilesEnabled = true,
                )
            }
            val vpnSt = VpnRuntimeState.status.value
            if (vpnSt == VpnStatus.CONNECTED || vpnSt == VpnStatus.CONNECTING) {
                withContext(Dispatchers.Main) { onSwitchedWhileActive() }
            }
        }
    }

    fun createRoutingProfile(
        name: String,
        template: RoutingProfileTemplateKind?,
        copyCurrent: Boolean,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val (profiles, activeId) = repo.createRoutingProfile(name, template, copyCurrent)
            val active = profiles.firstOrNull { it.id == activeId }
            localPrefs.update {
                it.copy(
                    routingProfiles = profiles,
                    activeRoutingProfileId = activeId,
                    routingPreset = active?.resolvedPreset ?: prefsStore.routingPreset,
                    bypassCountryCode = active?.bypassCountryCode ?: prefsStore.bypassCountryCode,
                    routingProfilesEnabled = true,
                    statusMessage = "Создан профиль «${active?.name ?: name}»",
                )
            }
        }
    }

    fun renameRoutingProfile(profileId: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = repo.renameRoutingProfile(profileId, newName) ?: return@launch
            val (profiles, activeId) = res
            localPrefs.update {
                it.copy(
                    routingProfiles = profiles,
                    activeRoutingProfileId = activeId,
                    statusMessage = "Профиль переименован",
                )
            }
        }
    }

    fun deleteRoutingProfile(profileId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteRoutingProfile(profileId).fold(
                onSuccess = { (profiles, activeId) ->
                    val active = profiles.firstOrNull { it.id == activeId }
                    localPrefs.update {
                        it.copy(
                            routingProfiles = profiles,
                            activeRoutingProfileId = activeId,
                            routingPreset = active?.resolvedPreset ?: prefsStore.routingPreset,
                            bypassCountryCode = active?.bypassCountryCode ?: prefsStore.bypassCountryCode,
                            statusMessage = "Профиль удалён",
                        )
                    }
                },
                onFailure = { err ->
                    localPrefs.update { it.copy(statusMessage = err.message ?: "Не удалось удалить профиль") }
                },
            )
        }
    }

    fun refreshDiagnosticsSummary() {
        val activeName = currentActiveProfileName()
        _diagnosticsSnapshot.update {
            it.copy(summaryLines = diagnosticsRunner.buildSummaryLines(activeName))
        }
    }

    fun runNetworkDiagnostics() {
        if (_diagnosticsSnapshot.value.isRunning) return
        val activeName = currentActiveProfileName()
        viewModelScope.launch {
            diagnosticsRunner.runAll(activeName) { snap ->
                _diagnosticsSnapshot.value = snap
            }
        }
    }

    fun buildSanitizedDiagnosticsReport(): String {
        val snap = _diagnosticsSnapshot.value.let {
            if (it.summaryLines.isEmpty()) {
                it.copy(summaryLines = diagnosticsRunner.buildSummaryLines(currentActiveProfileName()))
            } else {
                it
            }
        }
        return DiagnosticReportSanitizer.buildReport(snap, VpnRuntimeState.logs.value)
    }

    fun exportDiagnosticsReportUri(reportText: String): Result<Uri> =
        diagnosticsRunner.writeSanitizedReportFile(reportText)

    private fun currentActiveProfileName(): String {
        val local = localPrefs.value
        return local.routingProfiles.firstOrNull { it.id == local.activeRoutingProfileId }?.name
            ?: RoutingProfile.DEFAULT_PROFILE_NAME
    }

    fun setApplyRoutingToRawJson(enabled: Boolean) {
        prefsStore.applyRoutingToRawJson = enabled
        localPrefs.update { it.copy(applyRoutingToRawJson = enabled) }
    }

    fun setAutoCheckUpdatesEnabled(enabled: Boolean) {
        prefsStore.autoCheckUpdatesEnabled = enabled
        localPrefs.update { it.copy(autoCheckUpdatesEnabled = enabled) }
    }

    fun checkForUpdates(force: Boolean = true, silent: Boolean = false) {
        if (localPrefs.value.isCheckingUpdate) return
        viewModelScope.launch {
            localPrefs.update {
                it.copy(
                    isCheckingUpdate = true,
                    updateStatusMessage = if (silent) it.updateStatusMessage else "Проверка обновлений...",
                )
            }
            when (val res = updateChecker.checkForUpdates(force = force)) {
                is UpdateCheckResult.UpdateAvailable -> {
                    localPrefs.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = res.update,
                            updateStatusMessage = "Доступна Vela v${res.update.version}",
                        )
                    }
                }
                UpdateCheckResult.UpToDate -> {
                    localPrefs.update {
                        it.copy(
                            isCheckingUpdate = false,
                            availableUpdate = null,
                            updateStatusMessage = if (silent) it.updateStatusMessage else "Установлена актуальная версия",
                        )
                    }
                }
                UpdateCheckResult.NotModified -> {
                    localPrefs.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = if (silent) it.updateStatusMessage else "Новых релизов нет",
                        )
                    }
                }
                is UpdateCheckResult.Error -> {
                    localPrefs.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateStatusMessage = if (silent) it.updateStatusMessage else "Ошибка проверки: ${res.message}",
                        )
                    }
                }
            }
        }
    }

    fun dismissAvailableUpdate() {
        localPrefs.update { it.copy(availableUpdate = null, updateDownloadState = UpdateDownloadState.Idle) }
    }

    fun downloadAndInstallUpdate(update: AvailableUpdate) {
        updateDownloadJob?.cancel()
        updateDownloadJob = viewModelScope.launch {
            localPrefs.update {
                it.copy(
                    updateDownloadState = UpdateDownloadState.Downloading(0L, update.apkSizeBytes, "Подготовка..."),
                    updateStatusMessage = null,
                )
            }
            val res = updateDownloader.downloadAndVerify(
                update = update,
                cacheDir = appContext.cacheDir,
                onProgress = { downloaded, total, label ->
                    localPrefs.update {
                        it.copy(
                            updateDownloadState = UpdateDownloadState.Downloading(downloaded, total, label),
                        )
                    }
                },
            )
            res.fold(
                onSuccess = { (file, sha256) ->
                    localPrefs.update {
                        it.copy(
                            updateDownloadState = UpdateDownloadState.ReadyToInstall(file, sha256),
                            updateStatusMessage = "SHA-256 проверен. Запуск установщика...",
                        )
                    }
                    val started = runCatching { UpdateDownloader.installApk(appContext, file) }
                        .getOrDefault(false)
                    if (!started) {
                        localPrefs.update {
                            it.copy(
                                updateStatusMessage = "Разрешите установку из неизвестных источников для Vela и нажмите «Установить»",
                            )
                        }
                    }
                },
                onFailure = { err ->
                    if (err is CancellationException) {
                        localPrefs.update {
                            it.copy(
                                updateDownloadState = UpdateDownloadState.Idle,
                                updateStatusMessage = "Загрузка обновления отменена",
                            )
                        }
                    } else {
                        localPrefs.update {
                            it.copy(
                                updateDownloadState = UpdateDownloadState.Error(err.message ?: "Ошибка загрузки"),
                                updateStatusMessage = "Ошибка обновления: ${err.message}",
                            )
                        }
                    }
                },
            )
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        localPrefs.update {
            it.copy(
                updateDownloadState = UpdateDownloadState.Idle,
                updateStatusMessage = "Загрузка обновления отменена",
            )
        }
    }

    fun installDownloadedUpdate() {
        val ready = localPrefs.value.updateDownloadState as? UpdateDownloadState.ReadyToInstall ?: return
        val started = runCatching { UpdateDownloader.installApk(appContext, ready.apkFile) }.getOrDefault(false)
        if (!started) {
            localPrefs.update {
                it.copy(
                    updateStatusMessage = "Разрешите установку из неизвестных источников для Vela и повторите",
                )
            }
        }
    }

    fun setBypassCountryCode(code: String) {
        prefsStore.bypassCountryCode = code
        localPrefs.update { it.copy(bypassCountryCode = code.lowercase()) }
        viewModelScope.launch(Dispatchers.IO) {
            val (profiles, activeId) = repo.syncActiveRoutingProfileFromDb(countryCodeOverride = code)
            localPrefs.update { it.copy(routingProfiles = profiles, activeRoutingProfileId = activeId) }
        }
    }

    fun addRoutingRule(pattern: String, matchType: RoutingMatchType, action: RoutingAction) {
        viewModelScope.launch {
            repo.addRoutingRule(
                RoutingRuleEntity(
                    pattern = pattern,
                    matchType = matchType.name,
                    action = action.name,
                    enabled = true,
                )
            )
            if (!prefsStore.routingProfilesEnabled) {
                prefsStore.routingProfilesEnabled = true
                localPrefs.update { it.copy(routingProfilesEnabled = true) }
            }
        }
    }

    fun addOrMoveQuickRoutingRule(target: String, action: QuickRuleAction) {
        viewModelScope.launch {
            val normalized = repo.addOrMoveQuickRoutingRule(target, action)
            if (normalized == null) {
                val msg = com.velavpn.client.core.connections.QuickRoutingRuleHelper.INVALID_TARGET_ERROR
                localPrefs.update { it.copy(statusMessage = msg) }
                VpnRuntimeState.appendLog("Quick rule rejected (invalid target): $target", LogSource.APP)
                return@launch
            }
            if (!prefsStore.routingProfilesEnabled) {
                prefsStore.routingProfilesEnabled = true
                localPrefs.update { it.copy(routingProfilesEnabled = true) }
            }
            VpnRuntimeState.appendLog(
                "Quick rule saved: ${normalized.pattern} (${normalized.matchType.name}) -> ${action.routingAction.name}",
                LogSource.APP,
            )
        }
    }

    fun setAutoUpdateGeoEnabled(enabled: Boolean) {
        prefsStore.autoUpdateGeoEnabled = enabled
        localPrefs.update { it.copy(autoUpdateGeoEnabled = enabled) }
        runCatching { GeoAssetSyncWorker.syncSchedule(appContext, enabled) }
    }

    fun resetMonthlyTraffic() {
        val month = AppPrefsStore.currentYearMonth()
        prefsStore.resetMonthlyTraffic(month)
        VpnRuntimeState.updateMonthlyTraffic(month, 0L, 0L)
        localPrefs.update {
            it.copy(
                monthlyTrafficMonth = month,
                monthlyUplinkBytes = 0L,
                monthlyDownlinkBytes = 0L,
                statusMessage = "Статистика трафика за $month сброшена",
            )
        }
    }

    fun startLiveConnectionsMonitoring() {
        connectionsPoller.start(viewModelScope)
    }

    fun stopLiveConnectionsMonitoring() {
        connectionsPoller.stop()
    }

    fun toggleConnectionsPaused() {
        ConnectionTracker.setPaused(!ConnectionTracker.isPaused.value)
    }

    fun toggleConnectionsGrouped(enabled: Boolean) {
        ConnectionTracker.setGroupByDomain(enabled)
    }

    fun clearConnections() {
        ConnectionTracker.clear()
    }

    fun reconnectIfActive() {
        val st = VpnRuntimeState.status.value
        if (st == VpnStatus.CONNECTED || st == VpnStatus.CONNECTING) {
            startVpn()
        }
    }

    fun toggleRoutingRule(rule: RoutingRuleEntity) {
        viewModelScope.launch { repo.toggleRoutingRule(rule) }
    }

    fun deleteRoutingRule(rule: RoutingRuleEntity) {
        viewModelScope.launch { repo.deleteRoutingRule(rule) }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        prefsStore.splitTunnelMode = mode
        localPrefs.update { it.copy(splitTunnelMode = mode) }
    }

    fun toggleSplitPackage(pkg: String, enabled: Boolean) {
        val next = if (enabled) localPrefs.value.splitPackages + pkg else localPrefs.value.splitPackages - pkg
        prefsStore.splitTunnelPackages = next
        localPrefs.update { it.copy(splitPackages = next) }
    }

    fun toggleBypassPack(packPackages: Set<String>) {
        val next = AppBypassPacks.togglePackSelection(localPrefs.value.splitPackages, packPackages)
        prefsStore.splitTunnelPackages = next
        localPrefs.update { it.copy(splitPackages = next) }
    }

    fun applyRuBanksAndGovPreset() {
        val installed = localPrefs.value.installedApps.map { it.packageName }.toSet()
        val result = SplitTunnelPresets.applyRuBanksAndGov(
            currentSelected = localPrefs.value.splitPackages,
            installedPackages = installed,
        )
        prefsStore.splitTunnelPackages = result.selectedPackages
        localPrefs.update {
            it.copy(
                splitPackages = result.selectedPackages,
                statusMessage = when {
                    result.matchedInstalledCount == 0 -> "Банки и госсервисы РФ не найдены среди установленных"
                    result.addedCount == 0 -> "Все найденные приложения (${result.matchedInstalledCount}) уже выбраны"
                    else -> "Добавлено из пресета: ${result.addedCount} (найдено ${result.matchedInstalledCount})"
                },
            )
        }
    }

    fun clearAllSplitTunnelPackages() {
        val empty = SplitTunnelPresets.clearAll()
        prefsStore.splitTunnelPackages = empty
        localPrefs.update {
            it.copy(
                splitPackages = empty,
                statusMessage = "Список Split Tunneling очищен",
            )
        }
    }

    fun setSubscriptionSendHwid(subscriptionId: Long, sendHwid: Boolean?) {
        viewModelScope.launch(Dispatchers.IO) {
            repo.setSubscriptionSendHwid(subscriptionId, sendHwid)
        }
    }

    fun applyTunnelSettings(draft: TunnelSettingsDraft) {
        val prev = localPrefs.value
        val changed = prev.tunnelMode != draft.tunnelMode ||
            prev.routingProfilesEnabled != draft.routingProfilesEnabled ||
            prev.showSpeedInNotification != draft.showSpeedInNotification ||
            prev.wakeLockEnabled != draft.wakeLockEnabled ||
            prev.tlsFragmentEnabled != draft.tlsFragmentEnabled ||
            prev.tlsFragmentPackets != draft.tlsFragmentPackets ||
            prev.tlsFragmentLength != draft.tlsFragmentLength ||
            prev.tlsFragmentInterval != draft.tlsFragmentInterval ||
            prev.muxEnabled != draft.muxEnabled ||
            prev.ipType != draft.ipType ||
            prev.customDnsEnabled != draft.customDnsEnabled ||
            prev.customDnsUrl != draft.customDnsUrl ||
            prev.dnsPreset != draft.dnsPreset ||
            prev.fakeIpEnabled != draft.fakeIpEnabled ||
            prev.autoFailoverEnabled != draft.autoFailoverEnabled ||
            prev.stallDetectionEnabled != draft.stallDetectionEnabled ||
            prev.xrayTunEngine != draft.xrayTunEngine ||
            prev.velaTunStackMode != draft.velaTunStackMode ||
            prev.blockQuicEnabled != draft.blockQuicEnabled ||
            prev.localProxyShareEnabled != draft.localProxyShareEnabled ||
            prev.killSwitchEnabled != draft.killSwitchEnabled

        prefsStore.tunnelMode = draft.tunnelMode
        prefsStore.routingProfilesEnabled = draft.routingProfilesEnabled
        prefsStore.showSpeedInNotification = draft.showSpeedInNotification
        prefsStore.wakeLockEnabled = draft.wakeLockEnabled
        prefsStore.tlsFragmentEnabled = draft.tlsFragmentEnabled
        prefsStore.tlsFragmentPackets = draft.tlsFragmentPackets
        prefsStore.tlsFragmentLength = draft.tlsFragmentLength
        prefsStore.tlsFragmentInterval = draft.tlsFragmentInterval
        prefsStore.muxEnabled = draft.muxEnabled
        prefsStore.ipType = draft.ipType
        prefsStore.customDnsEnabled = draft.customDnsEnabled
        prefsStore.customDnsUrl = draft.customDnsUrl
        prefsStore.dnsPreset = draft.dnsPreset
        prefsStore.fakeIpEnabled = draft.fakeIpEnabled
        prefsStore.autoFailoverEnabled = draft.autoFailoverEnabled
        prefsStore.stallDetectionEnabled = draft.stallDetectionEnabled
        prefsStore.xrayTunEngine = draft.xrayTunEngine
        prefsStore.velaTunStackMode = draft.velaTunStackMode
        prefsStore.blockQuicEnabled = draft.blockQuicEnabled
        prefsStore.localProxyShareEnabled = draft.localProxyShareEnabled
        prefsStore.killSwitchEnabled = draft.killSwitchEnabled
        prefsStore.autoStartOnBoot = draft.autoStartOnBoot

        localPrefs.update {
            it.copy(
                tunnelMode = draft.tunnelMode,
                routingProfilesEnabled = draft.routingProfilesEnabled,
                showSpeedInNotification = draft.showSpeedInNotification,
                wakeLockEnabled = draft.wakeLockEnabled,
                tlsFragmentEnabled = draft.tlsFragmentEnabled,
                tlsFragmentPackets = draft.tlsFragmentPackets,
                tlsFragmentLength = draft.tlsFragmentLength,
                tlsFragmentInterval = draft.tlsFragmentInterval,
                muxEnabled = draft.muxEnabled,
                ipType = draft.ipType,
                customDnsEnabled = draft.customDnsEnabled,
                customDnsUrl = draft.customDnsUrl,
                dnsPreset = draft.dnsPreset,
                fakeIpEnabled = draft.fakeIpEnabled,
                autoFailoverEnabled = draft.autoFailoverEnabled,
                stallDetectionEnabled = draft.stallDetectionEnabled,
                xrayTunEngine = draft.xrayTunEngine,
                velaTunStackMode = draft.velaTunStackMode,
                blockQuicEnabled = draft.blockQuicEnabled,
                localProxyShareEnabled = draft.localProxyShareEnabled,
                killSwitchEnabled = draft.killSwitchEnabled,
                autoStartOnBoot = draft.autoStartOnBoot,
            )
        }

        val active = VpnRuntimeState.status.value == VpnStatus.CONNECTED ||
            VpnRuntimeState.status.value == VpnStatus.CONNECTING
        if (changed && active) {
            VpnRuntimeState.appendLog("Tunnel settings updated; reconnecting active VPN", LogSource.APP)
            startVpn()
        }
    }

    fun setUserAgent(ua: String) {
        prefsStore.userAgent = ua
        localPrefs.update { it.copy(userAgent = prefsStore.userAgent) }
    }

    fun setSendDeviceHeaders(enabled: Boolean) {
        prefsStore.sendDeviceHeaders = enabled
        localPrefs.update { it.copy(sendDeviceHeaders = enabled) }
    }

    fun setAutoUpdateOnStart(enabled: Boolean) {
        prefsStore.autoUpdateOnStart = enabled
        localPrefs.update { it.copy(autoUpdateOnStart = enabled) }
    }

    fun setAutoConnectOnStart(enabled: Boolean) {
        prefsStore.autoConnectOnStart = enabled
        localPrefs.update { it.copy(autoConnectOnStart = enabled) }
    }

    fun setAutoFailoverEnabled(enabled: Boolean) {
        prefsStore.autoFailoverEnabled = enabled
        localPrefs.update { it.copy(autoFailoverEnabled = enabled) }
    }

    fun setPingMode(mode: PingMode) {
        prefsStore.pingMode = mode
        localPrefs.update { it.copy(pingMode = mode) }
    }

    fun setDnsMode(mode: DnsMode) {
        prefsStore.dnsMode = mode
        localPrefs.update { it.copy(dnsMode = mode) }
    }

    fun setFakeIpEnabled(enabled: Boolean) {
        prefsStore.fakeIpEnabled = enabled
        localPrefs.update { it.copy(fakeIpEnabled = enabled) }
    }

    fun setCoreStrategy(strategy: CoreStrategy) {
        prefsStore.coreStrategy = strategy
        localPrefs.update { it.copy(coreStrategy = strategy) }
    }

    fun setShowTechDetails(enabled: Boolean) {
        prefsStore.showTechDetails = enabled
        localPrefs.update { it.copy(showTechDetails = enabled) }
    }

    fun setShowTechnicalDetails(enabled: Boolean) = setShowTechDetails(enabled)

    fun toggleFavoriteNode(nodeId: Long) {
        val next = prefsStore.favoriteNodeIds.toMutableSet()
        if (!next.add(nodeId)) {
            next.remove(nodeId)
        }
        prefsStore.favoriteNodeIds = next
        localPrefs.update { it.copy(favoriteNodeIds = next) }
    }

    fun setTlsFragmentEnabled(enabled: Boolean) {
        prefsStore.tlsFragmentEnabled = enabled
        localPrefs.update { it.copy(tlsFragmentEnabled = enabled) }
    }

    fun updateTlsFragmentParams(packets: String, length: String, interval: String) {
        prefsStore.tlsFragmentPackets = packets
        prefsStore.tlsFragmentLength = length
        prefsStore.tlsFragmentInterval = interval
        localPrefs.update {
            it.copy(
                tlsFragmentPackets = packets,
                tlsFragmentLength = length,
                tlsFragmentInterval = interval,
            )
        }
    }

    fun updateHy2SpeedLimits(upMbps: Int, downMbps: Int) {
        prefsStore.hy2DefaultUpMbps = upMbps
        prefsStore.hy2DefaultDownMbps = downMbps
        localPrefs.update {
            it.copy(
                hy2DefaultUpMbps = prefsStore.hy2DefaultUpMbps,
                hy2DefaultDownMbps = prefsStore.hy2DefaultDownMbps,
            )
        }
    }

    fun setGeoSource(source: GeoSource) {
        prefsStore.geoSource = source
        localPrefs.update { it.copy(geoSource = source) }
    }

    fun updateCustomGeoUrls(geoIpUrl: String, geoSiteUrl: String) {
        prefsStore.customGeoIpUrl = geoIpUrl
        prefsStore.customGeoSiteUrl = geoSiteUrl
        localPrefs.update {
            it.copy(
                customGeoIpUrl = prefsStore.customGeoIpUrl,
                customGeoSiteUrl = prefsStore.customGeoSiteUrl,
            )
        }
    }

    fun setUpdateViaVpnEnabled(enabled: Boolean) {
        prefsStore.updateViaVpnEnabled = enabled
        localPrefs.update { it.copy(updateViaVpnEnabled = enabled) }
    }

    fun refreshGeoSummary() {
        viewModelScope.launch(Dispatchers.IO) {
            val summary = xrayAssetManager.getSummary()
            val srsCount = ruleSetManager.listCachedRuleSets().size
            localPrefs.update {
                it.copy(
                    geoAssetsUpdatedAtMs = summary.updatedAtMs,
                    geoIpBytes = summary.geoIpBytes,
                    geoSiteBytes = summary.geoSiteBytes,
                    ruleSetCount = srsCount,
                )
            }
        }
    }

    fun importLocalGeoUri(uri: Uri) {
        viewModelScope.launch {
            localPrefs.update { it.copy(isUpdatingGeoAssets = true) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val fileName = resolveFileName(uri) ?: "geoip.dat"
                    val maxBytes = 100L * 1024L * 1024L
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) {
                                throw IllegalStateException("Файл превышает лимит 100 МБ")
                            }
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    } ?: throw IllegalStateException("Не удалось прочитать выбранный файл")
                    if (fileName.endsWith(".srs", ignoreCase = true)) {
                        ruleSetManager.importLocalSrs(fileName, bytes).getOrThrow()
                        "Импортирован $fileName (${bytes.size / 1024} КБ)"
                    } else {
                        val size = xrayAssetManager.importLocalGeoDat(fileName, bytes).getOrThrow()
                        "База $fileName импортирована (${size / 1024} КБ)"
                    }
                }
            }
            refreshGeoSummary()
            localPrefs.update {
                it.copy(
                    isUpdatingGeoAssets = false,
                    statusMessage = result.getOrElse { err -> "Ошибка импорта Geo: ${err.message}" },
                )
            }
        }
    }

    private fun resolveFileName(uri: Uri): String? {
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    fun importRoutingProfile(rawInput: String) {
        viewModelScope.launch {
            localPrefs.update { it.copy(statusMessage = "Импорт профиля маршрутизации...") }
            val res = repo.importRoutingProfile(rawInput)
            val (profiles, activeId) = withContext(Dispatchers.IO) {
                repo.ensureRoutingProfilesInitialized()
            }
            val active = profiles.firstOrNull { it.id == activeId }
            localPrefs.update {
                it.copy(
                    routingProfilesEnabled = true,
                    routingProfiles = profiles,
                    activeRoutingProfileId = activeId,
                    routingPreset = active?.resolvedPreset ?: prefsStore.routingPreset,
                    bypassCountryCode = active?.bypassCountryCode ?: prefsStore.bypassCountryCode,
                    statusMessage = res.getOrElse { err -> "Ошибка импорта маршрутизации: ${err.message}" },
                )
            }
        }
    }

    fun exportActiveRoutingProfileForShare(onReady: (profile: RoutingProfile, uriResult: Result<String>, jsonText: String) -> Unit) {
        viewModelScope.launch {
            val (profiles, activeId) = withContext(Dispatchers.IO) {
                repo.syncActiveRoutingProfileFromDb()
            }
            val active = profiles.firstOrNull { it.id == activeId } ?: return@launch
            val uriRes = RoutingProfileCodec.encodeToUri(active)
            val jsonText = RoutingProfileCodec.encodeToJson(active)
            onReady(active, uriRes, jsonText)
        }
    }

    fun exportRoutingProfileUri(profileName: String = "Vela Профиль", onReady: (String) -> Unit) {
        viewModelScope.launch {
            val uri = repo.exportRoutingProfileUri(profileName)
            onReady(uri)
        }
    }

    suspend fun buildBackupJson(
        includeSubscriptionUrls: Boolean,
        encryptionPassword: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val subsWithNodes = repo.getSubscriptionsWithNodesOnce()
        val allNodes = subsWithNodes.flatMap { it.nodes }
        val rules = repo.getAllRoutingRulesOnce()
        val chains = repo.getAllProxyChainsOnce()
        val includeKeys = includeSubscriptionUrls && !encryptionPassword.isNullOrEmpty()

        val subDtos = if (includeSubscriptionUrls) {
            subsWithNodes
                .filter { !it.subscription.isManualGroup && it.subscription.url.startsWith("http", ignoreCase = true) }
                .map {
                    BackupSubscriptionDto(
                        url = it.subscription.url,
                        title = it.subscription.title,
                        updateIntervalHours = it.subscription.updateIntervalHours,
                        isEncrypted = it.subscription.isEncrypted,
                        isManualGroup = it.subscription.isManualGroup,
                        encryptionKey = if (includeKeys) {
                            prefsStore.getSubscriptionDecryptionKey(it.subscription.id)
                        } else {
                            null
                        },
                        sendHwid = it.subscription.sendHwid,
                    )
                }
        } else emptyList()

        val manualNodeDtos = subsWithNodes
            .filter { it.subscription.isManualGroup || !it.subscription.url.startsWith("http", ignoreCase = true) }
            .flatMap { group ->
                group.nodes.map { node ->
                    BackupManualNodeDto(
                        groupTitle = group.subscription.title.ifBlank { "Imported Links" },
                        name = node.name,
                        flagEmoji = node.flagEmoji,
                        countryCode = node.countryCode,
                        protocol = node.protocol,
                        host = node.host,
                        port = node.port,
                        outboundSpecJson = node.outboundSpecJson,
                        rawUri = node.rawUri,
                        sortOrder = node.sortOrder,
                        rawFullSingBoxJson = node.rawFullSingBoxJson,
                        rawFormat = node.rawFormat,
                        preferredCore = node.preferredCore,
                    )
                }
            }

        val ruleDtos = rules.map {
            BackupRoutingRuleDto(
                pattern = it.pattern,
                matchType = it.matchType,
                action = it.action,
                enabled = it.enabled,
            )
        }
        val chainDtos = chains.mapNotNull { ch ->
            val e = allNodes.firstOrNull { it.id == ch.entryNodeId } ?: return@mapNotNull null
            val x = allNodes.firstOrNull { it.id == ch.exitNodeId } ?: return@mapNotNull null
            BackupChainDto(
                name = ch.name,
                entryKey = BackupCodec.nodeKey(e.name, e.host, e.port),
                exitKey = BackupCodec.nodeKey(x.name, x.host, x.port),
            )
        }
        val favKeys = allNodes.filter { it.id in prefsStore.favoriteNodeIds }
            .map { BackupCodec.nodeKey(it.name, it.host, it.port) }

        val (profilesSnapshot, activeProfileId) = repo.syncActiveRoutingProfileFromDb()
        val dto = VelaBackupDto(
            schemaVersion = 1,
            appName = "Vela",
            exportedAtMs = System.currentTimeMillis(),
            includeSubscriptionUrls = includeSubscriptionUrls,
            subscriptions = subDtos,
            manualNodes = manualNodeDtos,
            routingRules = ruleDtos,
            routingProfiles = profilesSnapshot,
            activeRoutingProfileId = activeProfileId,
            splitTunnelMode = prefsStore.splitTunnelMode.name,
            splitTunnelPackages = prefsStore.splitTunnelPackages.toList().sorted(),
            tunnelSettings = BackupTunnelSettingsDto(
                tunnelMode = prefsStore.tunnelMode.name,
                routingProfilesEnabled = prefsStore.routingProfilesEnabled,
                showSpeedInNotification = prefsStore.showSpeedInNotification,
                wakeLockEnabled = prefsStore.wakeLockEnabled,
                tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
                tlsFragmentPackets = prefsStore.tlsFragmentPackets,
                tlsFragmentLength = prefsStore.tlsFragmentLength,
                tlsFragmentInterval = prefsStore.tlsFragmentInterval,
                muxEnabled = prefsStore.muxEnabled,
                ipType = prefsStore.ipType.name,
                customDnsEnabled = prefsStore.customDnsEnabled,
                customDnsUrl = prefsStore.customDnsUrl,
                dnsPreset = prefsStore.dnsPreset.name,
                fakeIpEnabled = prefsStore.fakeIpEnabled,
                autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                xrayTunEngine = prefsStore.xrayTunEngine.name,
                velaTunStackMode = prefsStore.velaTunStackMode.name,
                blockQuicEnabled = prefsStore.blockQuicEnabled,
                localProxyShareEnabled = prefsStore.localProxyShareEnabled,
                killSwitchEnabled = prefsStore.killSwitchEnabled,
                applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
            ),
            chains = chainDtos,
            favoriteNodeKeys = favKeys,
            routingPreset = prefsStore.routingPreset.name,
            bypassCountryCode = prefsStore.bypassCountryCode,
            geoSource = prefsStore.geoSource.name,
            updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
            showTechnicalDetails = prefsStore.showTechnicalDetails,
        )
        val plain = BackupCodec.encodeBackup(dto, json)
        if (!encryptionPassword.isNullOrEmpty()) {
            BackupCodec.encryptBackup(plain, encryptionPassword, json)
        } else {
            plain
        }
    }

    fun isEncryptedBackupJson(rawJson: String): Boolean = BackupCodec.isEncryptedBackup(rawJson, json)

    fun importBackupJson(
        rawJson: String,
        mode: BackupRestoreMode,
        decryptionPassword: String? = null,
    ) {
        viewModelScope.launch {
            localPrefs.update { it.copy(statusMessage = "Восстановление резервной копии...") }
            val dtoResult = withContext(Dispatchers.IO) {
                val plainJson = if (BackupCodec.isEncryptedBackup(rawJson, json)) {
                    val decrypted = BackupCodec.decryptBackup(rawJson, decryptionPassword.orEmpty(), json)
                    decrypted.getOrElse { err ->
                        return@withContext Result.failure<com.velavpn.client.core.backup.VelaBackupDto>(
                            IllegalArgumentException("Ошибка расшифровки: ${err.message}", err),
                        )
                    }
                } else {
                    rawJson
                }
                BackupCodec.decodeBackup(plainJson, json).recoverCatching { err ->
                    throw IllegalArgumentException("Неверный файл резервной копии: ${err.message}", err)
                }
            }
            val dto = dtoResult.getOrElse { err ->
                localPrefs.update { it.copy(statusMessage = err.message ?: "Ошибка восстановления резервной копии") }
                return@launch
            }
            val summary = withContext(Dispatchers.IO) {
                runCatching { repo.applyBackupRestore(dto, mode) }
            }.getOrElse { err ->
                localPrefs.update {
                    it.copy(statusMessage = "Ошибка восстановления резервной копии: ${err.message}")
                }
                return@launch
            }
            runCatching { SplitTunnelMode.valueOf(dto.splitTunnelMode) }.getOrNull()?.let { prefsStore.splitTunnelMode = it }
            if (mode == BackupRestoreMode.REPLACE) {
                prefsStore.splitTunnelPackages = dto.splitTunnelPackages.toSet()
            } else {
                prefsStore.splitTunnelPackages = prefsStore.splitTunnelPackages + dto.splitTunnelPackages
            }
            val ts = dto.tunnelSettings
            runCatching { TunnelMode.valueOf(ts.tunnelMode) }.getOrNull()?.let { prefsStore.tunnelMode = it }
            runCatching { IpType.valueOf(ts.ipType) }.getOrNull()?.let { prefsStore.ipType = it }
            prefsStore.routingProfilesEnabled = ts.routingProfilesEnabled
            prefsStore.showSpeedInNotification = ts.showSpeedInNotification
            prefsStore.wakeLockEnabled = ts.wakeLockEnabled
            prefsStore.tlsFragmentEnabled = ts.tlsFragmentEnabled
            prefsStore.tlsFragmentPackets = ts.tlsFragmentPackets
            prefsStore.tlsFragmentLength = ts.tlsFragmentLength
            prefsStore.tlsFragmentInterval = ts.tlsFragmentInterval
            prefsStore.muxEnabled = ts.muxEnabled
            val validatedCustomDns = if (ts.customDnsUrl.isBlank()) {
                ""
            } else {
                val res = com.velavpn.client.core.vpn.DnsConfigValidator.validate(ts.customDnsUrl)
                if (res.isValid) res.normalized else ""
            }
            prefsStore.customDnsEnabled = ts.customDnsEnabled && validatedCustomDns.isNotBlank()
            prefsStore.customDnsUrl = validatedCustomDns
            runCatching { DnsPreset.valueOf(ts.dnsPreset) }.getOrNull()?.let { prefsStore.dnsPreset = it }
            prefsStore.fakeIpEnabled = ts.fakeIpEnabled
            prefsStore.autoFailoverEnabled = ts.autoFailoverEnabled
            prefsStore.xrayTunEngine = com.velavpn.client.data.prefs.XrayTunEngine.normalize(ts.xrayTunEngine)
            runCatching { com.velavpn.client.data.prefs.VelaTunStackMode.valueOf(ts.velaTunStackMode) }.getOrNull()?.let {
                prefsStore.velaTunStackMode = it
            }
            prefsStore.blockQuicEnabled = ts.blockQuicEnabled
            prefsStore.localProxyShareEnabled = ts.localProxyShareEnabled
            prefsStore.killSwitchEnabled = ts.killSwitchEnabled
            prefsStore.applyRoutingToRawJson = ts.applyRoutingToRawJson
            runCatching { RoutingPreset.valueOf(dto.routingPreset) }.getOrNull()?.let { prefsStore.routingPreset = it }
            prefsStore.bypassCountryCode = dto.bypassCountryCode
            runCatching { GeoSource.valueOf(dto.geoSource) }.getOrNull()?.let { prefsStore.geoSource = it }
            prefsStore.updateViaVpnEnabled = dto.updateViaVpnEnabled
            prefsStore.showTechnicalDetails = dto.showTechnicalDetails

            localPrefs.update {
                it.copy(
                    selectedNodeId = prefsStore.selectedNodeId,
                    activeChainId = prefsStore.activeChainId,
                    splitTunnelMode = prefsStore.splitTunnelMode,
                    splitPackages = prefsStore.splitTunnelPackages,
                    tunnelMode = prefsStore.tunnelMode,
                    ipType = prefsStore.ipType,
                    routingProfilesEnabled = prefsStore.routingProfilesEnabled,
                    showSpeedInNotification = prefsStore.showSpeedInNotification,
                    wakeLockEnabled = prefsStore.wakeLockEnabled,
                    tlsFragmentEnabled = prefsStore.tlsFragmentEnabled,
                    tlsFragmentPackets = prefsStore.tlsFragmentPackets,
                    tlsFragmentLength = prefsStore.tlsFragmentLength,
                    tlsFragmentInterval = prefsStore.tlsFragmentInterval,
                    muxEnabled = prefsStore.muxEnabled,
                    customDnsEnabled = prefsStore.customDnsEnabled,
                    customDnsUrl = prefsStore.customDnsUrl,
                    dnsPreset = prefsStore.dnsPreset,
                    fakeIpEnabled = prefsStore.fakeIpEnabled,
                    autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                    xrayTunEngine = prefsStore.xrayTunEngine,
                    velaTunStackMode = prefsStore.velaTunStackMode,
                    blockQuicEnabled = prefsStore.blockQuicEnabled,
                    localProxyShareEnabled = prefsStore.localProxyShareEnabled,
                    killSwitchEnabled = prefsStore.killSwitchEnabled,
                    applyRoutingToRawJson = prefsStore.applyRoutingToRawJson,
                    routingPreset = prefsStore.routingPreset,
                    routingProfiles = prefsStore.getRoutingProfiles(),
                    activeRoutingProfileId = prefsStore.activeRoutingProfileId,
                    bypassCountryCode = prefsStore.bypassCountryCode,
                    geoSource = prefsStore.geoSource,
                    updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
                    showTechDetails = prefsStore.showTechnicalDetails,
                    favoriteNodeIds = prefsStore.favoriteNodeIds,
                    statusMessage = "Восстановлено: подписок ${summary.subscriptionsRestored}, ручных узлов ${summary.manualNodesRestored}, правил ${summary.rulesRestored}, цепочек ${summary.chainsRestored}, избранного ${summary.favoritesRestored}",
                )
            }
        }
    }

    fun updateGeoAssets() {
        viewModelScope.launch {
            localPrefs.update { it.copy(isUpdatingGeoAssets = true, statusMessage = "Обновление geoip/geosite...") }
            val res = xrayAssetManager.downloadLatestGeoAssets()
            val msg = res.fold(
                onSuccess = { bytes -> "Geo базы обновлены (${bytes / (1024 * 1024)} МБ)" },
                onFailure = { err -> "Ошибка обновления Geo: ${err.message}" },
            )
            refreshGeoSummary()
            localPrefs.update {
                it.copy(
                    isUpdatingGeoAssets = false,
                    geoAssetsUpdatedAtMs = prefsStore.geoAssetsUpdatedAtMs,
                    statusMessage = msg,
                )
            }
        }
    }

    fun clearLogs() {
        VpnRuntimeState.clearLogs()
    }

    fun clearLastCrash() {
        VelaApp.clearLastCrashReport(appContext)
    }

    private fun loadInstalledApps() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                val pm = appContext.packageManager
                runCatching {
                    pm.getInstalledApplications(0)
                        .mapNotNull { info ->
                            val pkg = info.packageName ?: return@mapNotNull null
                            if (pkg == appContext.packageName) return@mapNotNull null
                            val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                            val label = runCatching { info.loadLabel(pm)?.toString() }.getOrNull()
                                ?.ifBlank { pkg } ?: pkg
                            InstalledAppItem(pkg, label, isSystem = isSys)
                        }
                        .distinctBy { it.packageName }
                        .sortedWith(compareBy<InstalledAppItem>({ it.isSystem }, { it.label.lowercase() }))
                }.getOrElse { emptyList() }
            }
            localPrefs.update { it.copy(installedApps = apps) }
        }
    }
    companion object {
        fun resolveToggleAction(status: VpnStatus): VpnToggleAction = when (status) {
            VpnStatus.CONNECTED, VpnStatus.CONNECTING, VpnStatus.RECONNECTING_BLOCKED -> VpnToggleAction.STOP
            VpnStatus.PAUSED -> VpnToggleAction.RESUME
            VpnStatus.DISCONNECTED, VpnStatus.ERROR -> VpnToggleAction.START
            VpnStatus.DISCONNECTING -> VpnToggleAction.NONE
        }
    }
}

enum class VpnToggleAction {
    START,
    RESUME,
    STOP,
    NONE,
}

private data class VpnCombinedSnapshot(
    val status: VpnStatus,
    val lastError: String? = null,
    val lastCrashText: String? = null,
    val isAlwaysOn: Boolean = false,
    val isLockdownEnabled: Boolean = false,
)
