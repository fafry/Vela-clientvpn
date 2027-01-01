package com.velavpn.client.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.velavpn.client.data.db.ProxyChainDao
import com.velavpn.client.data.db.RoutingRuleDao
import com.velavpn.client.data.db.SubscriptionDao
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.data.prefs.VelaTunStackMode
import com.velavpn.client.data.prefs.XrayTunEngine
import com.velavpn.client.ui.MainActivity
import com.velavpn.client.widget.WidgetVpnTrampolineActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Single system-registered [VpnService] running in the isolated `:vpn` process.
 *
 * Delegates all Go proxy execution to isolated bound worker services:
 * - [XrayWorkerService] (`:xray`) — Xray-core (`libvelatunjni.so`)
 * - [SingBoxWorkerService] (`:singbox`) — sing-box (`libbox.so`)
 *
 * This service NEVER loads either Go runtime into `:vpn`, preventing symbol/runtime collisions
 * while providing unified Android Always-On VPN, Lockdown mode, Kill Switch, and Auto-Failover.
 */
class VelaVpnService : VpnService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface VpnServiceEntryPoint {
        fun xrayAssetManager(): XrayAssetManager
        fun ruleSetManager(): RuleSetManager
        fun prefsStore(): AppPrefsStore
        fun subscriptionDao(): SubscriptionDao
        fun proxyChainDao(): ProxyChainDao
        fun routingRuleDao(): RoutingRuleDao
        fun json(): Json
    }

    private fun entryPoint(): VpnServiceEntryPoint =
        EntryPointAccessors.fromApplication(applicationContext, VpnServiceEntryPoint::class.java)

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val msg = throwable.message ?: throwable::class.java.simpleName
        VpnRuntimeState.appendLog("VPN service crash prevented: $msg\n${throwable.stackTraceToString()}", LogSource.APP)
        VpnRuntimeState.updateStatus(VpnStatus.ERROR, error = msg)
        runCatching {
            stopForegroundCompat()
            stopSelf()
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private var startJob: Job? = null
    private var pauseJob: Job? = null
    private var failoverWatchdogJob: Job? = null
    private val failoverMutex = Mutex()
    private val lifecycleMutex = Mutex()
    private val stateGeneration = AtomicLong(0L)
    private val failoverSelector = AutoFailoverSelector()
    private val stallDetector = StallDetector()
    private val stallProbeMutex = Mutex()
    private val trafficLock = Any()
    private var lastObservedSessionUp: Long = 0L
    private var lastObservedSessionDown: Long = 0L
    private var pendingMonthlyUp: Long = 0L
    private var pendingMonthlyDown: Long = 0L
    private var lastMonthlyFlushMs: Long = 0L
    private var stallProbeJob: Job? = null
    private var killSwitchReconnectJob: Job? = null
    @Volatile private var killSwitchRetryAttempt: Int = 0
    @Volatile private var activeStallDetectionEnabled: Boolean = true
    private val cachedLargeIcon by lazy { resolveLargeIcon() }
    private val proxyHostDnsCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val proxyHostDnsTtlMs = 15L * 60L * 1000L

    @Volatile private var explicitlyPaused: Boolean = false
    @Volatile private var explicitlyStopped: Boolean = false
    @Volatile private var activeFailoverContext: FailoverContextPayload? = null
    @Volatile private var activeAutoFailover: Boolean = false
    @Volatile private var activeAutoSelectMode: Boolean = false
    @Volatile private var activeTunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY
    @Volatile private var activeIpType: IpType = IpType.IPV4
    @Volatile private var activeSplitMode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED
    @Volatile private var activeSplitPackages: Set<String> = emptySet()
    @Volatile private var activeShowSpeed: Boolean = false
    @Volatile private var activeWakeLock: Boolean = false
    @Volatile private var activeCoreType: CoreType = CoreType.SING_BOX
    @Volatile private var activeXrayTunEngine: XrayTunEngine = XrayTunEngine.VELA_TUN
    @Volatile private var activeVelaTunStack: VelaTunStackMode = VelaTunStackMode.GVISOR
    @Volatile private var activeHasLocalProxy: Boolean = false
    @Volatile private var activeLocalProxyConfig: LocalProxyConfig = LocalProxySession.DISABLED
    @Volatile private var activeKillSwitchEnabled: Boolean = false
    @Volatile private var activeNodeId: Long? = null
    @Volatile private var activeNodeName: String = "Vela"
    private val tunLock = Any()
    @Volatile private var activeTunPfd: ParcelFileDescriptor? = null

    @Volatile private var lastConfigJson: String? = null
    @Volatile private var lastNodeId: Long? = null
    @Volatile private var lastNodeName: String = "Vela"
    @Volatile private var lastCoreType: CoreType = CoreType.SING_BOX
    @Volatile private var lastXrayTunEngine: XrayTunEngine = XrayTunEngine.VELA_TUN
    @Volatile private var lastVelaTunStack: VelaTunStackMode = VelaTunStackMode.GVISOR
    @Volatile private var lastSplitMode: SplitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED
    @Volatile private var lastSplitPackages: Set<String> = emptySet()
    @Volatile private var lastTunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY
    @Volatile private var lastIpType: IpType = IpType.IPV4
    @Volatile private var lastShowSpeed: Boolean = false
    @Volatile private var lastWakeLock: Boolean = false
    @Volatile private var lastAutoFailover: Boolean = false
    @Volatile private var lastAutoSelectMode: Boolean = false
    @Volatile private var lastFailoverContextJson: String? = null
    @Volatile private var lastLocalProxyConfig: LocalProxyConfig = LocalProxySession.DISABLED
    @Volatile private var lastKillSwitchEnabled: Boolean = false
    @Volatile private var lastFailoverSwitchMs: Long = 0L

    @Volatile private var boundWorkerCore: CoreType? = null
    @Volatile private var boundWorker: IVpnEngineWorker? = null
    @Volatile private var workerConnection: ServiceConnection? = null
    @Volatile private var workerBindDeferred: CompletableDeferred<IVpnEngineWorker>? = null

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkDebounceJob: Job? = null
    @Volatile private var lastNetworkHandle: Long = -1L
    private var wakeLockRenewJob: Job? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        if (!ProcessHelper.isMainProcess(this)) {
            VpnIpcBridge.installWorkerRelay(this)
        }
        createNotificationChannel()
        refreshSystemVpnFlags()
    }

    private fun refreshSystemVpnFlags(): Pair<Boolean, Boolean> {
        val alwaysOn = AlwaysOnVpnPolicy.isAlwaysOnCompat(this)
        val lockdown = AlwaysOnVpnPolicy.isLockdownEnabledCompat(this)
        VpnRuntimeState.updateSystemVpnFlags(alwaysOn, lockdown)
        return alwaysOn to lockdown
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            refreshSystemVpnFlags()
            when (intent?.action) {
                ACTION_STOP -> {
                    lastConfigJson = null
                    stopVpnTunnel()
                    START_NOT_STICKY
                }
                ACTION_PAUSE -> {
                    pauseVpnTunnel()
                    START_NOT_STICKY
                }
                ACTION_RESUME -> {
                    resumeFromPauseOrFallback()
                    START_NOT_STICKY
                }
                null, VpnService.SERVICE_INTERFACE, ACTION_BOOT_START -> {
                    handleAlwaysOnOrBootStart(intent?.action ?: "always_on_null")
                    START_STICKY
                }
                ACTION_START -> {
                    handleExplicitStart(intent)
                    START_NOT_STICKY
                }
                else -> {
                    handleAlwaysOnOrBootStart(intent.action ?: "unknown")
                    START_NOT_STICKY
                }
            }
        } catch (t: Throwable) {
            val msg = t.message ?: t::class.java.simpleName
            VpnRuntimeState.appendLog("onStartCommand error: $msg\n${t.stackTraceToString()}", LogSource.APP)
            VpnRuntimeState.updateStatus(VpnStatus.ERROR, error = msg)
            runCatching { stopForegroundCompat() }
            runCatching { stopSelf() }
            START_NOT_STICKY
        }
    }

    private fun handleExplicitStart(intent: Intent) {
        val configJson = VpnIpcPayloadStore.readAndDelete(
            filesDir,
            intent.getStringExtra(EXTRA_CONFIG_FILE),
        ) ?: intent.getStringExtra(EXTRA_CONFIG_JSON)
        val nodeId = intent.getLongExtra(EXTRA_NODE_ID, -1L).takeIf { it > 0L }
        val nodeName = intent.getStringExtra(EXTRA_NODE_NAME) ?: "Vela"
        val coreName = intent.getStringExtra(EXTRA_CORE_TYPE) ?: CoreType.SING_BOX.name
        val coreType = runCatching { CoreType.valueOf(coreName) }.getOrDefault(CoreType.SING_BOX)
        val splitModeName = intent.getStringExtra(EXTRA_SPLIT_MODE)
            ?: SplitTunnelMode.EXCLUDE_SELECTED.name
        val splitMode = runCatching { SplitTunnelMode.valueOf(splitModeName) }
            .getOrDefault(SplitTunnelMode.EXCLUDE_SELECTED)
        val splitApps = intent.getStringArrayListExtra(EXTRA_SPLIT_PACKAGES)?.toSet()
            ?: emptySet()
        val tunnelMode = runCatching {
            TunnelMode.valueOf(intent.getStringExtra(EXTRA_TUNNEL_MODE) ?: TunnelMode.TUN_AND_PROXY.name)
        }.getOrDefault(TunnelMode.TUN_AND_PROXY)
        val ipType = runCatching {
            IpType.valueOf(intent.getStringExtra(EXTRA_IP_TYPE) ?: IpType.IPV4.name)
        }.getOrDefault(IpType.IPV4)
        val showSpeedInNotification = intent.getBooleanExtra(EXTRA_SHOW_SPEED, false)
        val wakeLockEnabled = intent.getBooleanExtra(EXTRA_WAKELOCK, false)
        val autoFailoverEnabled = intent.getBooleanExtra(EXTRA_FAILOVER_ENABLED, false)
        val autoSelectMode = intent.getBooleanExtra(EXTRA_AUTO_SELECT_MODE, false)
        val failoverContextJson = VpnIpcPayloadStore.readAndDelete(
            filesDir,
            intent.getStringExtra(EXTRA_FAILOVER_CONTEXT_FILE),
        ) ?: intent.getStringExtra(EXTRA_FAILOVER_CONTEXT_JSON)
        val preservedCooldowns = VpnIpcPayloadStore.decodeCooldowns(
            intent.getStringExtra(EXTRA_FAILOVER_COOLDOWNS),
        )
        val xrayTunEngine = XrayTunEngine.normalize(intent.getStringExtra(EXTRA_XRAY_TUN_ENGINE))
        val velaTunStack = runCatching {
            VelaTunStackMode.valueOf(
                intent.getStringExtra(EXTRA_VELA_TUN_STACK) ?: VelaTunStackMode.GVISOR.name,
            )
        }.getOrDefault(VelaTunStackMode.GVISOR)
        val killSwitchEnabled = intent.getBooleanExtra(EXTRA_KILL_SWITCH_ENABLED, false)
        val localProxyConfig = intent.getStringExtra(EXTRA_LOCAL_PROXY_JSON)?.let { raw ->
            runCatching {
                localProxyJson.decodeFromString(LocalProxyConfig.serializer(), raw)
            }.getOrNull()
        } ?: LocalProxySession.DISABLED

        // Satisfy startForeground within the 5s FGS window before any early exit.
        createNotificationChannel()
        startForegroundWithType(buildNotification(nodeName, "Подключение..."))

        if (configJson.isNullOrBlank()) {
            VpnRuntimeState.appendLog("Empty VPN configuration", LogSource.APP)
            VpnRuntimeState.updateStatus(
                VpnStatus.ERROR,
                nodeId,
                nodeName,
                coreType,
                "Empty VPN configuration",
            )
            stopForegroundCompat()
            stopSelf()
            return
        }

        saveLastLaunchParams(
            configJson = configJson,
            nodeId = nodeId,
            nodeName = nodeName,
            coreType = coreType,
            splitMode = splitMode,
            splitPackages = splitApps,
            tunnelMode = tunnelMode,
            ipType = ipType,
            showSpeedInNotification = showSpeedInNotification,
            wakeLockEnabled = wakeLockEnabled,
            autoFailoverEnabled = autoFailoverEnabled,
            autoSelectMode = autoSelectMode,
            failoverContextJson = failoverContextJson,
            xrayTunEngine = xrayTunEngine,
            velaTunStack = velaTunStack,
            killSwitchEnabled = killSwitchEnabled,
            localProxyConfig = localProxyConfig,
        )

        startVpnTunnel(
            configJson = configJson,
            nodeId = nodeId,
            nodeName = nodeName,
            coreType = coreType,
            splitMode = splitMode,
            splitPackages = splitApps,
            tunnelMode = tunnelMode,
            ipType = ipType,
            showSpeedInNotification = showSpeedInNotification,
            wakeLockEnabled = wakeLockEnabled,
            autoFailoverEnabled = autoFailoverEnabled,
            autoSelectMode = autoSelectMode,
            failoverContextJson = failoverContextJson,
            xrayTunEngine = xrayTunEngine,
            velaTunStack = velaTunStack,
            preservedCooldowns = preservedCooldowns,
            killSwitchEnabled = killSwitchEnabled,
            localProxyConfig = localProxyConfig,
        )
    }

    private fun handleAlwaysOnOrBootStart(triggerReason: String) {
        val (alwaysOn, lockdown) = refreshSystemVpnFlags()
        createNotificationChannel()
        startForegroundWithType(buildNotification("Vela", "Запуск VPN..."))

        val unlocked = AlwaysOnVpnPolicy.isUserUnlockedCompat(this)
        if (!unlocked) {
            VpnRuntimeState.appendLog(
                "Cold-start ($triggerReason) deferred: user storage locked (Direct Boot)",
                LogSource.APP,
            )
            stopForegroundCompat()
            stopSelf()
            return
        }

        val myGen = stateGeneration.incrementAndGet()
        explicitlyPaused = false
        explicitlyStopped = false
        startJob?.cancel()
        startJob = serviceScope.launch {
            try {
                val ep = entryPoint()
                val prefs = ep.prefsStore()
                val allNodes = ep.subscriptionDao().getSubscriptionsWithNodesOnce().flatMap { it.nodes }
                val rules = ep.routingRuleDao().getEnabledRulesOnce()

                val chainId = prefs.activeChainId
                val chain = chainId?.let { ep.proxyChainDao().findById(it) }
                val entryNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.entryNodeId } }
                val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
                val hasValidChain = chain != null && entryNode != null && exitNode != null

                val decision = AlwaysOnVpnPolicy.planColdStart(
                    isUserUnlocked = unlocked,
                    hasActiveChain = hasValidChain,
                    hasAnyNode = allNodes.isNotEmpty(),
                    isLockdownEnabled = lockdown,
                )
                VpnRuntimeState.appendLog(
                    "Cold-start ($triggerReason, alwaysOn=$alwaysOn, lockdown=$lockdown) -> $decision",
                    LogSource.APP,
                )
                if (myGen != stateGeneration.get()) return@launch

                val prepared: PreparedVpnLaunch? = when (decision) {
                    ColdStartDecision.DEFER_LOCKED -> {
                        stopForegroundCompat()
                        stopSelf()
                        return@launch
                    }
                    ColdStartDecision.START_CHAIN -> {
                        VpnLaunchHelper.prepareChainLaunch(
                            chain = chain!!,
                            entryNode = entryNode!!,
                            exitNode = exitNode!!,
                            prefsStore = prefs,
                            xrayAssetManager = ep.xrayAssetManager(),
                            ruleSetManager = ep.ruleSetManager(),
                            enabledRules = rules,
                            json = ep.json(),
                        )
                    }
                    ColdStartDecision.START_NODE -> {
                        val isAuto = prefs.autoSelectModeEnabled
                        val node = if (isAuto) {
                            ServerNodeListFilter.filterAndSort(
                                nodes = allNodes,
                                sortMode = ServerSortMode.BY_PING,
                                hideUnreachable = false,
                            ).firstOrNull() ?: allNodes.first()
                        } else {
                            val selectedId = prefs.selectedNodeId
                            allNodes.firstOrNull { it.id == selectedId } ?: allNodes.first()
                        }
                        prefs.selectedNodeId = node.id
                        VpnLaunchHelper.prepareNodeLaunch(
                            node = node,
                            prefsStore = prefs,
                            xrayAssetManager = ep.xrayAssetManager(),
                            ruleSetManager = ep.ruleSetManager(),
                            enabledRules = rules,
                            json = ep.json(),
                            allCandidates = allNodes,
                            isAutoSelectMode = isAuto,
                            autoFailoverEnabled = prefs.autoFailoverEnabled,
                        )
                    }
                    ColdStartDecision.BLACKHOLE_NO_SERVER -> {
                        lifecycleMutex.withLock {
                            if (myGen != stateGeneration.get()) return@launch
                            val blackhole = establishBlackholeTun(prefs.ipType)
                            stopWorkerOnlyLocked()
                            if (blackhole != null) {
                                synchronized(tunLock) {
                                    val old = activeTunPfd
                                    activeTunPfd = blackhole
                                    runCatching { old?.close() }
                                }
                            }
                        }
                        VpnRuntimeState.updateStatus(
                            VpnStatus.RECONNECTING_BLOCKED,
                            nodeName = "Vela",
                            error = "Выберите сервер в Vela",
                        )
                        startForegroundWithType(buildSelectServerNotification(lockdownActive = true))
                        return@launch
                    }
                    ColdStartDecision.NOTIFY_AND_STOP_NO_SERVER -> {
                        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
                        val manager = getSystemService(NotificationManager::class.java)
                        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
                        manager?.notify(NOTIFICATION_ID, buildSelectServerNotification(lockdownActive = false))
                        stopSelf()
                        return@launch
                    }
                }

                if (prepared == null || myGen != stateGeneration.get()) return@launch
                saveLastLaunchParams(
                    configJson = prepared.configJson,
                    nodeId = prepared.nodeId,
                    nodeName = prepared.nodeName,
                    coreType = prepared.selection.core,
                    splitMode = prepared.splitMode,
                    splitPackages = prepared.splitPackages,
                    tunnelMode = prepared.tunnelMode,
                    ipType = prepared.ipType,
                    showSpeedInNotification = prepared.showSpeedInNotification,
                    wakeLockEnabled = prepared.wakeLockEnabled,
                    autoFailoverEnabled = prepared.autoFailoverEnabled,
                    autoSelectMode = prepared.isAutoSelectMode,
                    failoverContextJson = prepared.failoverContextJson,
                    xrayTunEngine = prepared.xrayTunEngine,
                    velaTunStack = prepared.velaTunStackMode,
                    killSwitchEnabled = prepared.killSwitchEnabled,
                    localProxyConfig = prepared.localProxyConfig,
                )
                startVpnTunnel(
                    configJson = prepared.configJson,
                    nodeId = prepared.nodeId,
                    nodeName = prepared.nodeName,
                    coreType = prepared.selection.core,
                    splitMode = prepared.splitMode,
                    splitPackages = prepared.splitPackages,
                    tunnelMode = prepared.tunnelMode,
                    ipType = prepared.ipType,
                    showSpeedInNotification = prepared.showSpeedInNotification,
                    wakeLockEnabled = prepared.wakeLockEnabled,
                    autoFailoverEnabled = prepared.autoFailoverEnabled,
                    autoSelectMode = prepared.isAutoSelectMode,
                    failoverContextJson = prepared.failoverContextJson,
                    xrayTunEngine = prepared.xrayTunEngine,
                    velaTunStack = prepared.velaTunStackMode,
                    preservedCooldowns = emptyMap(),
                    killSwitchEnabled = prepared.killSwitchEnabled,
                    localProxyConfig = prepared.localProxyConfig,
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val msg = t.message ?: t::class.java.simpleName
                VpnRuntimeState.appendLog("Cold-start ($triggerReason) error: $msg", LogSource.APP)
                if (lockdown) {
                    lifecycleMutex.withLock {
                        if (myGen == stateGeneration.get()) {
                            val blackhole = establishBlackholeTun(IpType.IPV4)
                            stopWorkerOnlyLocked()
                            if (blackhole != null) {
                                synchronized(tunLock) {
                                    val old = activeTunPfd
                                    activeTunPfd = blackhole
                                    runCatching { old?.close() }
                                }
                            }
                        }
                    }
                    VpnRuntimeState.updateStatus(VpnStatus.RECONNECTING_BLOCKED, error = msg)
                    runCatching { startForegroundWithType(buildKillSwitchNotification("Vela", msg)) }
                } else {
                    VpnRuntimeState.updateStatus(VpnStatus.ERROR, error = msg)
                    stopForegroundCompat()
                    stopSelf()
                }
            }
        }
    }

    private fun saveLastLaunchParams(
        configJson: String,
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        splitMode: SplitTunnelMode,
        splitPackages: Set<String>,
        tunnelMode: TunnelMode,
        ipType: IpType,
        showSpeedInNotification: Boolean,
        wakeLockEnabled: Boolean,
        autoFailoverEnabled: Boolean,
        autoSelectMode: Boolean,
        failoverContextJson: String?,
        xrayTunEngine: XrayTunEngine,
        velaTunStack: VelaTunStackMode,
        killSwitchEnabled: Boolean,
        localProxyConfig: LocalProxyConfig,
    ) {
        lastConfigJson = configJson
        lastNodeId = nodeId
        lastNodeName = nodeName
        lastCoreType = coreType
        lastSplitMode = splitMode
        lastSplitPackages = splitPackages
        lastTunnelMode = tunnelMode
        lastIpType = ipType
        lastShowSpeed = showSpeedInNotification
        lastWakeLock = wakeLockEnabled
        lastAutoFailover = autoFailoverEnabled
        lastAutoSelectMode = autoSelectMode
        lastFailoverContextJson = failoverContextJson
        lastXrayTunEngine = xrayTunEngine
        lastVelaTunStack = velaTunStack
        lastKillSwitchEnabled = killSwitchEnabled
        lastLocalProxyConfig = localProxyConfig
        explicitlyPaused = false
        explicitlyStopped = false
        activeNodeId = nodeId
        activeNodeName = nodeName
        activeCoreType = coreType
    }

    private fun startVpnTunnel(
        configJson: String,
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        splitMode: SplitTunnelMode,
        splitPackages: Set<String>,
        tunnelMode: TunnelMode,
        ipType: IpType,
        showSpeedInNotification: Boolean,
        wakeLockEnabled: Boolean,
        autoFailoverEnabled: Boolean = false,
        autoSelectMode: Boolean = false,
        failoverContextJson: String? = null,
        xrayTunEngine: XrayTunEngine = XrayTunEngine.VELA_TUN,
        velaTunStack: VelaTunStackMode = VelaTunStackMode.GVISOR,
        preservedCooldowns: Map<Long, Long> = emptyMap(),
        killSwitchEnabled: Boolean = false,
        localProxyConfig: LocalProxyConfig = LocalProxySession.DISABLED,
    ) {
        val myGen = stateGeneration.incrementAndGet()
        explicitlyPaused = false
        explicitlyStopped = false
        startJob?.cancel()
        val prevPause = pauseJob
        pauseJob = null
        prevPause?.cancel()

        startJob = serviceScope.launch {
            try {
                prevPause?.join()
                if (myGen != stateGeneration.get()) return@launch
                val holdBlackhole = killSwitchEnabled && !explicitlyStopped && !explicitlyPaused
                lifecycleMutex.withLock {
                    if (myGen != stateGeneration.get()) return@launch
                    if (holdBlackhole) {
                        // Hold a blocking blackhole TUN during core/node switch so no packet escapes unencrypted.
                        val blackhole = establishBlackholeTun(ipType)
                        stopWorkerOnlyLocked()
                        if (blackhole != null) {
                            synchronized(tunLock) {
                                val old = activeTunPfd
                                activeTunPfd = blackhole
                                runCatching { old?.close() }
                            }
                        }
                    } else {
                        cleanupWorkerAndTunLocked()
                    }
                }
                if (myGen != stateGeneration.get()) return@launch

                acquireWakeLockIfEnabled(wakeLockEnabled)
                flushPendingMonthlyTraffic(force = true)
                synchronized(trafficLock) {
                    lastObservedSessionUp = 0L
                    lastObservedSessionDown = 0L
                }
                stallDetector.reset()
                stallProbeJob?.cancel()
                stallProbeJob = null
                killSwitchReconnectJob?.cancel()
                killSwitchReconnectJob = null
                activeStallDetectionEnabled = runCatching { entryPoint().prefsStore().stallDetectionEnabled }
                    .getOrDefault(true)
                activeTunnelMode = tunnelMode
                activeIpType = ipType
                activeSplitMode = splitMode
                activeSplitPackages = splitPackages
                activeShowSpeed = showSpeedInNotification
                activeWakeLock = wakeLockEnabled
                activeCoreType = coreType
                activeXrayTunEngine = xrayTunEngine
                activeVelaTunStack = velaTunStack
                activeKillSwitchEnabled = killSwitchEnabled
                activeLocalProxyConfig = localProxyConfig
                VpnRuntimeState.localProxyConfig = localProxyConfig
                activeNodeId = nodeId
                activeNodeName = nodeName
                activeAutoSelectMode = autoSelectMode
                activeFailoverContext = FailoverRuntimeHelper.decodeContext(failoverContextJson)
                activeAutoFailover = autoFailoverEnabled && activeFailoverContext != null
                lastFailoverSwitchMs = System.currentTimeMillis()
                if (preservedCooldowns.isNotEmpty()) {
                    failoverSelector.importCooldowns(preservedCooldowns)
                } else {
                    failoverSelector.resetAll()
                }
                VpnRuntimeState.updateStatus(VpnStatus.CONNECTING, nodeId, nodeName, coreType)

                val proxyOnly = tunnelMode == TunnelMode.PROXY_ONLY
                val awgTunParams = if (coreType == CoreType.XRAY) {
                    AmneziaWgConfigBuilder.parseTunParams(configJson)
                } else null
                val isAmneziaWg = awgTunParams != null
                VpnRuntimeState.isAmneziaWgDirectL3 = isAmneziaWg

                if (isAmneziaWg && proxyOnly) {
                    handleTunnelErrorLocked(
                        myGen,
                        nodeId,
                        nodeName,
                        coreType,
                        "AmneziaWG работает только в режиме TUN (Proxy Only не поддерживается)",
                    )
                    return@launch
                }

                val effectiveConfigJson = if (isAmneziaWg) {
                    configJson
                } else if (coreType == CoreType.XRAY) {
                    val proxyHost = XrayConfigBuilder.extractProxyHost(configJson)
                    val resolvedIp = if (!proxyHost.isNullOrBlank()) resolveProxyHostIpv4(proxyHost) else null
                    if (!proxyHost.isNullOrBlank() && !resolvedIp.isNullOrBlank()) {
                        VpnRuntimeState.appendLog(
                            "Pre-resolved proxy host $proxyHost -> $resolvedIp",
                            LogSource.XRAY,
                        )
                        XrayConfigBuilder.injectPreResolvedHosts(
                            configJson = configJson,
                            hosts = mapOf(proxyHost to resolvedIp),
                        )
                    } else {
                        configJson
                    }
                } else {
                    VpnRuntimeState.clashApiSecret = ConfigBuilder.extractClashApiSecret(configJson)
                    configJson
                }

                if (myGen != stateGeneration.get()) return@launch
                lastConfigJson = effectiveConfigJson
                activeHasLocalProxy = localProxyConfig.enabled

                var tunDupForWorker: ParcelFileDescriptor? = null
                if (coreType == CoreType.XRAY && !proxyOnly) {
                    val pfd = establishXrayTun(splitMode, splitPackages, ipType, awgTunParams)
                    if (pfd == null) {
                        if (myGen != stateGeneration.get()) return@launch
                        VpnRuntimeState.appendLog("Failed to establish TUN interface", LogSource.APP)
                        handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, "Failed to establish TUN interface")
                        return@launch
                    }
                    if (myGen != stateGeneration.get()) {
                        runCatching { pfd.close() }
                        return@launch
                    }
                    val stored = synchronized(tunLock) {
                        if (myGen != stateGeneration.get()) {
                            false
                        } else {
                            val oldPfd = activeTunPfd
                            activeTunPfd = pfd
                            runCatching { oldPfd?.close() }
                            true
                        }
                    }
                    if (!stored) {
                        runCatching { pfd.close() }
                        return@launch
                    }
                    tunDupForWorker = runCatching { pfd.dup() }.getOrNull()
                    if (tunDupForWorker == null) {
                        handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, "Failed to duplicate TUN fd")
                        return@launch
                    }
                }

                if (myGen != stateGeneration.get()) {
                    runCatching { tunDupForWorker?.close() }
                    return@launch
                }

                val worker = ensureBoundWorker(coreType)
                if (worker == null) {
                    runCatching { tunDupForWorker?.close() }
                    if (myGen != stateGeneration.get()) return@launch
                    handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, "Failed to bind ${coreType.label} worker")
                    return@launch
                }

                val engineKind = when {
                    isAmneziaWg -> AlwaysOnVpnPolicy.ENGINE_KIND_AMNEZIA_WG
                    coreType == CoreType.SING_BOX -> AlwaysOnVpnPolicy.ENGINE_KIND_SING_BOX
                    else -> AlwaysOnVpnPolicy.ENGINE_KIND_VELA_TUN
                }

                val effectiveProxyCfg = localProxyConfig

                val options = buildWorkerOptions(
                    coreType = coreType,
                    splitMode = splitMode,
                    splitPackages = splitPackages,
                    proxyOnly = proxyOnly,
                    ipType = ipType,
                    velaTunStack = velaTunStack,
                    localProxyConfig = effectiveProxyCfg,
                    awgTunParams = awgTunParams,
                )

                val inlineOrFile = packConfigForIpc(effectiveConfigJson, options)
                val hostBridge = createHostBridge(
                    myGen = myGen,
                    nodeId = nodeId,
                    nodeName = nodeName,
                    coreType = coreType,
                    showSpeedInNotification = showSpeedInNotification,
                )

                var transferred = false
                try {
                    worker.startEngine(
                        inlineOrFile,
                        tunDupForWorker,
                        engineKind,
                        options,
                        hostBridge,
                    )
                    transferred = true
                } finally {
                    if (!transferred) {
                        runCatching { tunDupForWorker?.close() }
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (myGen != stateGeneration.get()) return@launch
                val msg = t.message ?: t::class.java.simpleName
                VpnRuntimeState.appendLog("Tunnel launch error: $msg\n${t.stackTraceToString()}", LogSource.APP)
                handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, msg)
            }
        }
    }

    private fun packConfigForIpc(configJson: String, options: Bundle): String {
        val bytes = configJson.toByteArray(Charsets.UTF_8)
        return if (bytes.size > AlwaysOnVpnPolicy.MAX_INLINE_CONFIG_BYTES) {
            val file = VpnIpcPayloadStore.writePayload(filesDir, "wcfg", configJson)
            options.putString(AlwaysOnVpnPolicy.OPT_CONFIG_FILE, file.name)
            ""
        } else {
            configJson
        }
    }

    private fun buildWorkerOptions(
        coreType: CoreType,
        splitMode: SplitTunnelMode,
        splitPackages: Set<String>,
        proxyOnly: Boolean,
        ipType: IpType,
        velaTunStack: VelaTunStackMode,
        localProxyConfig: LocalProxyConfig,
        awgTunParams: AmneziaWgTunParams? = null,
    ): Bundle = Bundle().apply {
        putString(AlwaysOnVpnPolicy.OPT_SPLIT_MODE, splitMode.name)
        putStringArrayList(AlwaysOnVpnPolicy.OPT_SPLIT_PACKAGES, ArrayList(splitPackages))
        putBoolean(AlwaysOnVpnPolicy.OPT_PROXY_ONLY, proxyOnly)
        putString(AlwaysOnVpnPolicy.OPT_IP_TYPE, ipType.name)
        putInt(AlwaysOnVpnPolicy.OPT_MTU, awgTunParams?.mtu ?: DEFAULT_TUN_MTU)
        putString(
            AlwaysOnVpnPolicy.OPT_TUN_ADDRESS,
            awgTunParams?.addresses?.joinToString(",") ?: buildTunAddress(ipType),
        )
        putString(AlwaysOnVpnPolicy.OPT_VELA_TUN_STACK, velaTunStack.stackValue)
        putBoolean(AlwaysOnVpnPolicy.OPT_BLOCK_IPV6, awgTunParams == null && ipType == IpType.IPV4)
        if (awgTunParams != null) {
            putBoolean(AlwaysOnVpnPolicy.OPT_AMNEZIA_WG, true)
            putStringArrayList(AlwaysOnVpnPolicy.OPT_AWG_DNS, ArrayList(awgTunParams.dns))
        }
        if (localProxyConfig.hasSocks) {
            putInt(AlwaysOnVpnPolicy.OPT_SOCKS_PORT, localProxyConfig.socksPort)
            localProxyConfig.username?.let { putString(AlwaysOnVpnPolicy.OPT_SOCKS_USERNAME, it) }
            localProxyConfig.password?.let { putString(AlwaysOnVpnPolicy.OPT_SOCKS_PASSWORD, it) }
        } else if (coreType == CoreType.XRAY) {
            putInt(AlwaysOnVpnPolicy.OPT_SOCKS_PORT, 0)
        }
    }

    private fun createHostBridge(
        myGen: Long,
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        showSpeedInNotification: Boolean,
        isFailoverHotSwap: Boolean = false,
    ): IVpnHostBridge = object : IVpnHostBridge.Stub() {
        override fun protectSocket(socketFd: ParcelFileDescriptor?): Boolean {
            if (socketFd == null) return false
            return socketFd.use { pfd ->
                protect(pfd.fd)
            }
        }

        override fun openTun(spec: TunConfigSpec?): ParcelFileDescriptor? {
            if (spec == null) return null
            if (myGen != stateGeneration.get()) return null
            val lockdown = AlwaysOnVpnPolicy.isLockdownEnabledCompat(this@VelaVpnService)
            val pfd = try {
                PlatformInterfaceWrapper.establishFromSpec(
                    vpnService = this@VelaVpnService,
                    spec = spec,
                    isLockdownEnabled = lockdown,
                )
            } catch (e: PlatformInterfaceWrapper.Companion.SplitTunnelConfigurationException) {
                val msg = e.message ?: PlatformInterfaceWrapper.INCLUDE_ONLY_EMPTY_ERROR
                failClosedSplitErrorGen = myGen
                VpnRuntimeState.appendLog("openTun aborted (fail-closed): $msg", LogSource.APP)
                serviceScope.launch {
                    if (myGen == stateGeneration.get()) {
                        handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, msg)
                    }
                }
                return null
            } ?: return null

            val stored = synchronized(tunLock) {
                if (myGen != stateGeneration.get()) {
                    false
                } else {
                    val old = activeTunPfd
                    activeTunPfd = pfd
                    runCatching { old?.close() }
                    true
                }
            }
            if (!stored) {
                runCatching { pfd.close() }
                return null
            }
            // Return dup() so Binder PARCELABLE_WRITE_RETURN_VALUE closes only the dup, keeping activeTunPfd owned here.
            return runCatching { pfd.dup() }.getOrNull()
        }

        override fun onEngineStarted(version: String?) {
            if (myGen != stateGeneration.get()) return
            killSwitchRetryAttempt = 0
            val ver = version.orEmpty().ifBlank { coreType.label }
            if (!isFailoverHotSwap) registerNetworkCallback()
            VpnRuntimeState.updateStatus(VpnStatus.CONNECTED, nodeId, nodeName, coreType)
            VpnRuntimeState.appendLog("Connected to $nodeName via ${coreType.label} ($ver)", LogSource.APP)
            runCatching { updateNotification(nodeName, "Подключено") }
            if (!isFailoverHotSwap) startFailoverWatchdogIfNeeded()
        }

        override fun onEngineStopped(reason: String?) {
            VpnRuntimeState.appendLog("Engine stopped: ${reason ?: "done"}", LogSource.APP)
        }

        override fun onEngineError(message: String?) {
            val msg = message.orEmpty().ifBlank { "Engine error" }
            if (myGen != stateGeneration.get()) {
                VpnRuntimeState.appendLog("Ignoring stale core error (gen=$myGen): $msg", LogSource.APP)
                return
            }
            if (failClosedSplitErrorGen == myGen) {
                VpnRuntimeState.appendLog("Ignoring follow-up core error after fail-closed split tunneling abort: $msg", LogSource.APP)
                return
            }
            VpnRuntimeState.appendLog("Core error: $msg", LogSource.APP)
            serviceScope.launch {
                handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, msg)
            }
        }

        override fun onEngineLog(line: String?) {
            if (line.isNullOrBlank()) return
            VpnRuntimeState.appendFormattedLog(line)
            VpnRuntimeState.logRelay?.invoke(line)
        }

        override fun onTrafficStats(
            uplinkBytes: Long,
            downlinkBytes: Long,
            uplinkBps: Long,
            downlinkBps: Long,
        ) {
            if (myGen != stateGeneration.get()) return
            val stats = CoreTrafficStats(
                uplinkBytes = uplinkBytes,
                downlinkBytes = downlinkBytes,
                uplinkBps = uplinkBps,
                downlinkBps = downlinkBps,
            )
            VpnRuntimeState.updateTraffic(stats)
            recordSessionTrafficAndCheckStall(stats, myGen)
            if (showSpeedInNotification && VpnRuntimeState.status.value == VpnStatus.CONNECTED) {
                val interactive = runCatching {
                    getSystemService(PowerManager::class.java)?.isInteractive ?: true
                }.getOrDefault(true)
                if (interactive) {
                    runCatching {
                        updateNotification(
                            nodeName,
                            "↓ ${formatRate(stats.downlinkBps)} · ↑ ${formatRate(stats.uplinkBps)}",
                        )
                    }
                }
            }
        }

        override fun onConnectionEvent(
            host: String?,
            port: Int,
            network: String?,
            outbound: String?,
            core: String?,
        ) {
            if (host.isNullOrBlank()) return
            VpnRuntimeState.recordConnection(
                host = host,
                port = port,
                network = network.orEmpty().ifBlank { "tcp" },
                outbound = outbound.orEmpty().ifBlank { "UNKNOWN" },
                core = core.orEmpty().ifBlank { coreType.label },
            )
        }
    }

    private suspend fun ensureBoundWorker(coreType: CoreType): IVpnEngineWorker? {
        val deferred = CompletableDeferred<IVpnEngineWorker>()
        lifecycleMutex.withLock {
            val current = boundWorker
            if (boundWorkerCore == coreType && current != null && current.asBinder().isBinderAlive) {
                return current
            }
            unbindWorkerLocked()

            val workerClass = workerClassFor(coreType)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    // Ignore callbacks from superseded bindings after unbindWorkerLocked().
                    if (workerConnection !== this) return
                    val worker = IVpnEngineWorker.Stub.asInterface(service)
                    if (worker != null) {
                        boundWorker = worker
                        boundWorkerCore = coreType
                        if (!deferred.isCompleted) deferred.complete(worker)
                    } else if (!deferred.isCompleted) {
                        deferred.completeExceptionally(IllegalStateException("Null worker binder for $coreType"))
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    if (workerConnection !== this) return
                    val wasActiveCore = boundWorkerCore == coreType
                    boundWorker = null
                    boundWorkerCore = null
                    if (!deferred.isCompleted) {
                        deferred.completeExceptionally(IllegalStateException("Worker $coreType disconnected during bind"))
                    }
                    if (wasActiveCore && !explicitlyStopped && !explicitlyPaused) {
                        val gen = stateGeneration.get()
                        VpnRuntimeState.appendLog("Worker process ${coreType.label} disconnected unexpectedly", LogSource.APP)
                        serviceScope.launch {
                            handleTunnelErrorLocked(
                                myGen = gen,
                                nodeId = activeNodeId,
                                nodeName = activeNodeName,
                                coreType = coreType,
                                message = "Ядро ${coreType.label} неожиданно завершилось",
                            )
                        }
                    }
                }

                override fun onBindingDied(name: ComponentName?) {
                    onServiceDisconnected(name)
                }
            }

            workerConnection = conn
            workerBindDeferred = deferred
            val intent = Intent(this@VelaVpnService, workerClass)
            val ok = runCatching {
                bindService(intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
            }.getOrDefault(false)
            if (!ok) {
                unbindWorkerLocked()
                return null
            }
        }

        // Await bindService OUTSIDE lifecycleMutex so concurrent start/stop/openTun never stall.
        val result = withTimeoutOrNull(5_000L) {
            runCatching { deferred.await() }.getOrNull()
        }
        lifecycleMutex.withLock {
            if (workerBindDeferred === deferred) {
                workerBindDeferred = null
                if (result == null) {
                    unbindWorkerLocked()
                }
            }
        }
        return result
    }

    private fun recordSessionTrafficAndCheckStall(stats: CoreTrafficStats, myGen: Long) {
        val now = System.currentTimeMillis()
        var shouldFlush = false
        synchronized(trafficLock) {
            if (stats.uplinkBytes < lastObservedSessionUp) {
                lastObservedSessionUp = 0L
            }
            if (stats.downlinkBytes < lastObservedSessionDown) {
                lastObservedSessionDown = 0L
            }
            val dUp = (stats.uplinkBytes - lastObservedSessionUp).coerceAtLeast(0L)
            val dDown = (stats.downlinkBytes - lastObservedSessionDown).coerceAtLeast(0L)
            lastObservedSessionUp = stats.uplinkBytes.coerceAtLeast(0L)
            lastObservedSessionDown = stats.downlinkBytes.coerceAtLeast(0L)
            pendingMonthlyUp += dUp
            pendingMonthlyDown += dDown
            if ((pendingMonthlyUp > 0L || pendingMonthlyDown > 0L) &&
                now - lastMonthlyFlushMs >= MONTHLY_FLUSH_INTERVAL_MS
            ) {
                shouldFlush = true
            }
        }
        if (shouldFlush) {
            flushPendingMonthlyTraffic(force = false)
        }

        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        val isInteractive = pm?.isInteractive ?: true
        val statusNow = VpnRuntimeState.status.value
        val action = stallDetector.onTrafficSample(
            nowMs = now,
            enabled = activeStallDetectionEnabled,
            isConnected = statusNow == VpnStatus.CONNECTED,
            isKillSwitchBlocking = statusNow == VpnStatus.RECONNECTING_BLOCKED,
            isScreenInteractive = isInteractive,
            uplinkBytes = stats.uplinkBytes,
            downlinkBytes = stats.downlinkBytes,
        )
        if (action == StallDetector.StallAction.RUN_PROBE) {
            launchStallProbeSequence(myGen, stats.uplinkBytes, stats.downlinkBytes)
        }
    }

    private fun flushPendingMonthlyTraffic(force: Boolean) {
        val dUp: Long
        val dDown: Long
        val now = System.currentTimeMillis()
        synchronized(trafficLock) {
            if (pendingMonthlyUp <= 0L && pendingMonthlyDown <= 0L) return
            if (!force && now - lastMonthlyFlushMs < MONTHLY_FLUSH_INTERVAL_MS) return
            dUp = pendingMonthlyUp
            dDown = pendingMonthlyDown
            pendingMonthlyUp = 0L
            pendingMonthlyDown = 0L
            lastMonthlyFlushMs = now
        }
        runCatching {
            val prefs = entryPoint().prefsStore()
            val month = com.velavpn.client.data.prefs.AppPrefsStore.currentYearMonth(now)
            val (totalUp, totalDown) = prefs.recordMonthlyTraffic(dUp, dDown, month)
            VpnRuntimeState.updateMonthlyTraffic(month, totalUp, totalDown)
        }
    }

    private fun launchStallProbeSequence(myGen: Long, initialUp: Long, initialDown: Long) {
        if (stallProbeJob?.isActive == true) return
        stallProbeJob = serviceScope.launch {
            stallProbeMutex.withLock {
                if (myGen != stateGeneration.get() || VpnRuntimeState.status.value != VpnStatus.CONNECTED) {
                    return@withLock
                }
                VpnRuntimeState.appendLog(
                    "Stall suspected (uplink advancing, downlink flat); running active probe",
                    LogSource.APP,
                )
                val firstOk = runActiveTunnelProbe()
                val firstAction = stallDetector.recordProbeResult(
                    nowMs = System.currentTimeMillis(),
                    probeSucceeded = firstOk,
                    uplinkBytes = initialUp,
                    downlinkBytes = initialDown,
                )
                if (firstAction == StallDetector.StallAction.NONE) {
                    return@withLock
                }
                if (firstAction == StallDetector.StallAction.SCHEDULE_RETRY_PROBE) {
                    VpnRuntimeState.appendLog(
                        "Stall probe #1 failed; retrying in ${stallDetector.recommendedRetryDelayMs() / 1000L}s",
                        LogSource.APP,
                    )
                    delay(stallDetector.recommendedRetryDelayMs())
                    if (myGen != stateGeneration.get() || VpnRuntimeState.status.value != VpnStatus.CONNECTED) {
                        return@withLock
                    }
                    val secondOk = runActiveTunnelProbe()
                    val secondAction = stallDetector.recordProbeResult(
                        nowMs = System.currentTimeMillis(),
                        probeSucceeded = secondOk,
                        uplinkBytes = lastObservedSessionUp,
                        downlinkBytes = lastObservedSessionDown,
                    )
                    if (secondAction == StallDetector.StallAction.RECOVER_STALL) {
                        recoverFromConfirmedStall(myGen)
                    }
                } else if (firstAction == StallDetector.StallAction.RECOVER_STALL) {
                    recoverFromConfirmedStall(myGen)
                }
            }
        }
    }

    private suspend fun runActiveTunnelProbe(): Boolean {
        if (VpnRuntimeState.isAmneziaWgDirectL3) {
            // Avoid opening a duplicate AWG peer with the active tunnel's own keypair/endpoint.
            return true
        }
        return if (activeCoreType == CoreType.XRAY &&
            !activeHasLocalProxy &&
            !lastConfigJson.isNullOrBlank()
        ) {
            val worker = boundWorker ?: return false
            runCatching {
                worker.measureDelay(lastConfigJson, "https://www.gstatic.com/generate_204") > 0L
            }.getOrDefault(false)
        } else {
            FailoverRuntimeHelper.probeThroughLocalProxy(activeTunnelMode, timeoutMs = 4_000)
        }
    }

    private suspend fun recoverFromConfirmedStall(myGen: Long) {
        if (myGen != stateGeneration.get()) return
        val cooldownSec = stallDetector.currentCooldownRemainingMs(System.currentTimeMillis()) / 1000L
        VpnRuntimeState.appendLog(
            "Stall confirmed (2 failed probes); recovering (autoFailover=$activeAutoFailover, cooldown=${cooldownSec}s)",
            LogSource.APP,
        )
        if (activeAutoFailover && (activeFailoverContext?.candidates?.size ?: 0) > 1) {
            runSingleFailoverProbe("stall_detected", forceSwitch = true)
            return
        }
        val cfg = lastConfigJson ?: return
        startVpnTunnel(
            configJson = cfg,
            nodeId = lastNodeId,
            nodeName = lastNodeName,
            coreType = lastCoreType,
            splitMode = lastSplitMode,
            splitPackages = lastSplitPackages,
            tunnelMode = lastTunnelMode,
            ipType = lastIpType,
            showSpeedInNotification = lastShowSpeed,
            wakeLockEnabled = lastWakeLock,
            autoFailoverEnabled = lastAutoFailover,
            autoSelectMode = lastAutoSelectMode,
            failoverContextJson = lastFailoverContextJson,
            xrayTunEngine = lastXrayTunEngine,
            velaTunStack = lastVelaTunStack,
            killSwitchEnabled = lastKillSwitchEnabled,
            localProxyConfig = lastLocalProxyConfig,
        )
    }

    private fun stopWorkerOnlyLocked() {
        failoverWatchdogJob?.cancel()
        failoverWatchdogJob = null
        unregisterNetworkCallback()
        val worker = boundWorker
        if (worker != null) {
            runCatching { worker.stopEngine() }
        }
    }

    private fun unbindWorkerLocked() {
        workerBindDeferred?.cancel()
        workerBindDeferred = null
        val conn = workerConnection
        workerConnection = null
        boundWorker = null
        boundWorkerCore = null
        if (conn != null) {
            runCatching { unbindService(conn) }
        }
    }

    private fun buildTunAddress(ipType: IpType): String = when (ipType) {
        IpType.IPV4 -> "$DEFAULT_TUN_IPV4/30,$DEFAULT_TUN_IPV6/126"
        IpType.IPV6 -> "$DEFAULT_TUN_IPV6/126"
        IpType.IPV4_IPV6 -> "$DEFAULT_TUN_IPV4/30,$DEFAULT_TUN_IPV6/126"
    }

    private fun resolveProxyHostIpv4(host: String): String? {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || IPV4_LITERAL_REGEX.matches(trimmed) || trimmed.contains(':')) {
            return null
        }
        val now = System.currentTimeMillis()
        val cached = proxyHostDnsCache[trimmed]
        if (cached != null && now - cached.second < proxyHostDnsTtlMs) {
            return cached.first
        }
        return resolveProxyHostIpv4Network(trimmed)?.also { ip ->
            proxyHostDnsCache[trimmed] = ip to now
        }
    }

    private fun resolveProxyHostIpv4Network(trimmed: String): String? {
        return runCatching {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val resolved = if (network != null) {
                runCatching { network.getAllByName(trimmed).toList() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
            } else {
                null
            } ?: InetAddress.getAllByName(trimmed).toList()
            resolved.filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress
        }.onFailure { err ->
            VpnRuntimeState.appendLog("Pre-resolve $trimmed warning: ${err.message}", LogSource.XRAY)
        }.getOrNull()
    }

    private fun establishXrayTun(
        splitMode: SplitTunnelMode,
        splitPackages: Set<String>,
        ipType: IpType = IpType.IPV4,
        awgTunParams: AmneziaWgTunParams? = null,
    ): ParcelFileDescriptor? {
        val lockdown = AlwaysOnVpnPolicy.isLockdownEnabledCompat(this)
        if (awgTunParams != null) {
            val v4Addrs = awgTunParams.addresses.filter { !it.contains(':') }
                .ifEmpty { listOf("10.0.0.2/32") }
            val v6Addrs = awgTunParams.addresses.filter { it.contains(':') }
            val allowV6 = ipType != IpType.IPV4 && v6Addrs.isNotEmpty()
            val awgSpec = TunConfigSpec(
                sessionName = "Vela-AmneziaWG",
                mtu = awgTunParams.mtu,
                autoRoute = true,
                inet4Addresses = v4Addrs,
                inet6Addresses = if (allowV6) v6Addrs else emptyList(),
                inet4Routes = listOf("0.0.0.0/0"),
                inet6Routes = if (allowV6) listOf("::/0") else emptyList(),
                dnsServers = awgTunParams.dns.ifEmpty { listOf("1.1.1.1", "8.8.8.8") },
                splitMode = splitMode.name,
                splitPackages = splitPackages.toList(),
                blockIpv6InIpv4Mode = !allowV6 && ipType == IpType.IPV4,
            )
            return PlatformInterfaceWrapper.establishFromSpec(
                vpnService = this,
                spec = awgSpec,
                isLockdownEnabled = lockdown,
            )
        }
        val spec = when (ipType) {
            IpType.IPV4 -> TunConfigSpec(
                sessionName = "Vela-Xray",
                mtu = DEFAULT_TUN_MTU,
                autoRoute = true,
                inet4Addresses = listOf("$DEFAULT_TUN_IPV4/30"),
                inet4Routes = listOf("0.0.0.0/0"),
                dnsServers = listOf("1.1.1.1", "8.8.8.8"),
                splitMode = splitMode.name,
                splitPackages = splitPackages.toList(),
                blockIpv6InIpv4Mode = true,
            )
            IpType.IPV4_IPV6 -> TunConfigSpec(
                sessionName = "Vela-Xray",
                mtu = DEFAULT_TUN_MTU,
                autoRoute = true,
                inet4Addresses = listOf("$DEFAULT_TUN_IPV4/30"),
                inet6Addresses = listOf("$DEFAULT_TUN_IPV6/126"),
                inet4Routes = listOf("0.0.0.0/0"),
                inet6Routes = listOf("::/0"),
                dnsServers = listOf("1.1.1.1", "8.8.8.8", "2606:4700:4700::1111", "2001:4860:4860::8888"),
                splitMode = splitMode.name,
                splitPackages = splitPackages.toList(),
                blockIpv6InIpv4Mode = false,
            )
            IpType.IPV6 -> TunConfigSpec(
                sessionName = "Vela-Xray",
                mtu = DEFAULT_TUN_MTU,
                autoRoute = true,
                inet6Addresses = listOf("$DEFAULT_TUN_IPV6/126"),
                inet6Routes = listOf("::/0"),
                dnsServers = listOf("2606:4700:4700::1111", "2001:4860:4860::8888"),
                splitMode = splitMode.name,
                splitPackages = splitPackages.toList(),
                blockIpv6InIpv4Mode = false,
            )
        }
        return PlatformInterfaceWrapper.establishFromSpec(
            vpnService = this,
            spec = spec,
            isLockdownEnabled = lockdown,
        )
    }

    private fun establishBlackholeTun(ipType: IpType): ParcelFileDescriptor? = runCatching {
        val lockdown = AlwaysOnVpnPolicy.isLockdownEnabledCompat(this)
        val builder = Builder()
            .setSession("Vela-KillSwitch")
            .setMtu(DEFAULT_TUN_MTU)
            .setUnderlyingNetworks(null)
            .addAddress(DEFAULT_TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            .addAddress(DEFAULT_TUN_IPV6, 126)
            .addRoute("::", 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        AlwaysOnVpnPolicy.applyDisallowedPackageSafely(
            builder = builder,
            packageName = packageName,
            isLockdownEnabled = lockdown,
            log = { msg -> VpnRuntimeState.appendLog(msg, LogSource.APP) },
        )
        val pfd = builder.establish()
        if (pfd != null) {
            VpnRuntimeState.appendLog(
                "Kill Switch blackhole TUN active (fd=${pfd.fd}, ipType=$ipType, lockdown=$lockdown)",
                LogSource.APP,
            )
        }
        pfd
    }.onFailure { err ->
        VpnRuntimeState.appendLog("Kill Switch blackhole TUN failed: ${err.message}", LogSource.APP)
    }.getOrNull()

    private fun registerNetworkCallback() {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        unregisterNetworkCallback()
        val initialActive = cm.activeNetwork
        val initialCaps = initialActive?.let { cm.getNetworkCapabilities(it) }
        lastNetworkHandle = if (initialCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) {
            initialActive.networkHandle
        } else {
            -1L
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                val isNotVpn = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != false
                val active = cm.activeNetwork
                val activeIsNotVpn = active?.let {
                    cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                } == true
                if (!PlatformInterfaceWrapper.isTargetDefaultNetwork(
                        eventHandle = network.networkHandle,
                        activeHandle = active?.networkHandle,
                        isNotVpn = isNotVpn,
                        activeIsNotVpn = activeIsNotVpn,
                    )
                ) {
                    return
                }
                val handle = network.networkHandle
                if (lastNetworkHandle == -1L) {
                    lastNetworkHandle = handle
                    return
                }
                if (handle == lastNetworkHandle) return
                lastNetworkHandle = handle
                proxyHostDnsCache.clear()
                networkDebounceJob?.cancel()
                networkDebounceJob = serviceScope.launch {
                    delay(600L)
                    runCatching { boundWorker?.resetNetwork() }
                    if (activeAutoFailover &&
                        System.currentTimeMillis() - lastFailoverSwitchMs > 3_500L &&
                        VpnRuntimeState.status.value == VpnStatus.CONNECTED
                    ) {
                        delay(900L)
                        runSingleFailoverProbe("network_change")
                    }
                }
            }

            override fun onLost(network: Network) {
                if (network.networkHandle == lastNetworkHandle) {
                    lastNetworkHandle = -1L
                }
                VpnRuntimeState.appendLog("Underlying network lost ($network)", LogSource.APP)
            }
        }
        networkCallback = cb
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(cb)
            } else {
                cm.registerNetworkCallback(request, cb)
            }
        }
    }

    private fun unregisterNetworkCallback() {
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
        lastNetworkHandle = -1L
    }

    private fun acquireWakeLockIfEnabled(enabled: Boolean) {
        if (!enabled) return
        releaseWakeLock()
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            val timeoutMs = 30L * 60L * 1000L
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Vela::TunnelWakeLock").apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
            wakeLock = lock
            wakeLockRenewJob = serviceScope.launch {
                while (isActive && wakeLock === lock) {
                    delay(25L * 60L * 1000L)
                    runCatching {
                        if (wakeLock === lock) lock.acquire(timeoutMs)
                    }
                }
            }
            VpnRuntimeState.appendLog("Acquired PARTIAL_WAKE_LOCK (30m rolling)", LogSource.APP)
        }.onFailure { err ->
            VpnRuntimeState.appendLog("WakeLock acquire warning: ${err.message}", LogSource.APP)
        }
    }

    private fun releaseWakeLock() {
        wakeLockRenewJob?.cancel()
        wakeLockRenewJob = null
        val lock = wakeLock ?: return
        wakeLock = null
        runCatching {
            if (lock.isHeld) {
                lock.release()
                VpnRuntimeState.appendLog("Released PARTIAL_WAKE_LOCK", LogSource.APP)
            }
        }
    }

    private fun startFailoverWatchdogIfNeeded() {
        failoverWatchdogJob?.cancel()
        val ctx = activeFailoverContext ?: return
        if (!activeAutoFailover || ctx.candidates.size <= 1) return
        failoverWatchdogJob = serviceScope.launch {
            VpnRuntimeState.appendLog(
                "Auto-Failover Watchdog active (${ctx.candidates.size} candidates, 45s interactive poll)",
                LogSource.APP,
            )
            while (isActive) {
                delay(45_000L)
                if (VpnRuntimeState.status.value != VpnStatus.CONNECTED) continue
                val pm = getSystemService(POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isInteractive) continue
                runSingleFailoverProbe("periodic")
            }
        }
    }

    private fun hasUnderlyingDeviceInternet(): Boolean = runCatching {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return@runCatching false
        val active = cm.activeNetwork
        val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
        if (activeCaps != null &&
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        ) {
            return@runCatching true
        }
        @Suppress("DEPRECATION")
        cm.allNetworks.any { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@any false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }.getOrDefault(false)

    private suspend fun runSingleFailoverProbe(reason: String, forceSwitch: Boolean = false) {
        failoverMutex.withLock {
            if (!activeAutoFailover || VpnRuntimeState.status.value != VpnStatus.CONNECTED) return
            val ctx = activeFailoverContext ?: return
            val shouldSwitch = if (forceSwitch) {
                true
            } else {
                val probeOk = runActiveTunnelProbe()
                val hasDeviceInternet = hasUnderlyingDeviceInternet()
                val res = failoverSelector.recordProbeResult(probeOk, hasDeviceInternet)
                if (!probeOk) {
                    VpnRuntimeState.appendLog(
                        "Watchdog probe failed ($reason, internet=$hasDeviceInternet, streak=${failoverSelector.failures}/2)",
                        LogSource.APP,
                    )
                }
                res
            }
            if (!shouldSwitch) return

            val next = failoverSelector.markFailedAndPickNext(
                failedNodeId = activeNodeId,
                candidates = FailoverRuntimeHelper.toSelectorCandidates(ctx),
            ) ?: return
            val candidate = ctx.candidates.firstOrNull { it.id == next.id } ?: return
            lastFailoverSwitchMs = System.currentTimeMillis()
            VpnRuntimeState.appendLog(
                "Auto-Failover switching $activeNodeName -> ${candidate.name} ($reason)",
                LogSource.APP,
            )
            val ep = entryPoint()
            val (nextCore, nextRawConfig) = runCatching {
                FailoverRuntimeHelper.buildConfigForCandidate(
                    candidate = candidate,
                    ctx = ctx,
                    xrayAssetManager = ep.xrayAssetManager(),
                    ruleSetManager = ep.ruleSetManager(),
                )
            }.getOrNull() ?: return

            val displayName = if (ctx.isAutoSelectMode) "🚀 Авто | ${candidate.name}" else candidate.name
            val activeCooldowns = failoverSelector.exportCooldowns()
            val canHotSwapXray = nextCore == CoreType.XRAY &&
                activeCoreType == CoreType.XRAY &&
                !AmneziaWgConfigBuilder.isAmneziaWgJson(nextRawConfig) &&
                !AmneziaWgConfigBuilder.isAmneziaWgJson(lastConfigJson.orEmpty()) &&
                activeTunPfd != null &&
                activeTunnelMode != TunnelMode.PROXY_ONLY &&
                boundWorker != null

            if (canHotSwapXray) {
                val expectedGen = stateGeneration.get()
                val effectiveConfig = XrayConfigBuilder.extractProxyHost(nextRawConfig)
                    ?.let { host -> resolveProxyHostIpv4(host)?.let { host to it } }
                    ?.let { (h, ip) -> XrayConfigBuilder.injectPreResolvedHosts(nextRawConfig, mapOf(h to ip)) }
                    ?: nextRawConfig
                val hotGen = stateGeneration.incrementAndGet()
                val tunDup = synchronized(tunLock) {
                    if (expectedGen + 1 != hotGen || !activeAutoFailover || explicitlyStopped || explicitlyPaused) return
                    val pfd = activeTunPfd ?: return
                    runCatching { pfd.dup() }.getOrNull()
                } ?: return
                val worker = boundWorker ?: run {
                    runCatching { tunDup.close() }
                    return
                }
                if (hotGen != stateGeneration.get() || explicitlyStopped || explicitlyPaused) {
                    runCatching { tunDup.close() }
                    return
                }

                val prevNodeId = activeNodeId
                val prevNodeName = activeNodeName
                val prevLastConfig = lastConfigJson
                val prevLastNodeId = lastNodeId
                val prevLastNodeName = lastNodeName

                val engineKind = AlwaysOnVpnPolicy.ENGINE_KIND_VELA_TUN
                val options = buildWorkerOptions(
                    coreType = CoreType.XRAY,
                    splitMode = activeSplitMode,
                    splitPackages = activeSplitPackages,
                    proxyOnly = false,
                    ipType = activeIpType,
                    velaTunStack = activeVelaTunStack,
                    localProxyConfig = activeLocalProxyConfig,
                )
                val inlineOrFile = packConfigForIpc(effectiveConfig, options)
                val hostBridge = createHostBridge(
                    myGen = hotGen,
                    nodeId = candidate.id,
                    nodeName = displayName,
                    coreType = CoreType.XRAY,
                    showSpeedInNotification = activeShowSpeed,
                    isFailoverHotSwap = true,
                )
                runCatching {
                    worker.stopEngine()
                    if (hotGen != stateGeneration.get() || explicitlyStopped || explicitlyPaused) {
                        runCatching { tunDup.close() }
                        return
                    }
                    worker.startEngine(inlineOrFile, tunDup, engineKind, options, hostBridge)
                    activeNodeId = candidate.id
                    activeNodeName = displayName
                    lastConfigJson = effectiveConfig
                    lastNodeId = candidate.id
                    lastNodeName = displayName
                }.onFailure { err ->
                    runCatching { tunDup.close() }
                    activeNodeId = prevNodeId
                    activeNodeName = prevNodeName
                    lastConfigJson = prevLastConfig
                    lastNodeId = prevLastNodeId
                    lastNodeName = prevLastNodeName
                    val msg = err.message ?: err::class.java.simpleName
                    VpnRuntimeState.appendLog("Auto-Failover hot-swap error: $msg", LogSource.APP)
                    handleTunnelErrorLocked(hotGen, candidate.id, displayName, CoreType.XRAY, msg)
                }
            } else {
                startVpnTunnel(
                    configJson = nextRawConfig,
                    nodeId = candidate.id,
                    nodeName = displayName,
                    coreType = nextCore,
                    splitMode = activeSplitMode,
                    splitPackages = activeSplitPackages,
                    tunnelMode = activeTunnelMode,
                    ipType = activeIpType,
                    showSpeedInNotification = activeShowSpeed,
                    wakeLockEnabled = activeWakeLock,
                    autoFailoverEnabled = true,
                    autoSelectMode = ctx.isAutoSelectMode,
                    failoverContextJson = FailoverRuntimeHelper.encodeContext(ctx),
                    xrayTunEngine = activeXrayTunEngine,
                    velaTunStack = activeVelaTunStack,
                    preservedCooldowns = activeCooldowns,
                    killSwitchEnabled = activeKillSwitchEnabled,
                    localProxyConfig = activeLocalProxyConfig,
                )
            }
        }
    }

    private suspend fun handleTunnelErrorLocked(
        myGen: Long,
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        message: String,
    ) {
        val nextStatus = KillSwitchPolicy.nextStatusOnError(
            killSwitchEnabled = activeKillSwitchEnabled || AlwaysOnVpnPolicy.isLockdownEnabledCompat(this),
            explicitlyStopped = explicitlyStopped,
            explicitlyPaused = explicitlyPaused,
        )
        if (nextStatus == VpnStatus.RECONNECTING_BLOCKED) {
            lifecycleMutex.withLock {
                if (myGen != stateGeneration.get()) return
                val blackhole = establishBlackholeTun(activeIpType)
                stopWorkerOnlyLocked()
                unbindWorkerLocked()
                if (blackhole != null) {
                    synchronized(tunLock) {
                        val old = activeTunPfd
                        activeTunPfd = blackhole
                        runCatching { old?.close() }
                    }
                }
            }
            if (myGen != stateGeneration.get()) return
            VpnRuntimeState.updateStatus(VpnStatus.RECONNECTING_BLOCKED, nodeId, nodeName, coreType, message)
            runCatching {
                createNotificationChannel()
                startForegroundWithType(buildKillSwitchNotification(nodeName, message))
            }
            scheduleKillSwitchReconnect(myGen)
            return
        }
        VpnRuntimeState.updateStatus(VpnStatus.ERROR, nodeId, nodeName, coreType, message)
        lifecycleMutex.withLock {
            if (myGen == stateGeneration.get()) cleanupWorkerAndTunLocked()
        }
        if (myGen == stateGeneration.get()) {
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun scheduleKillSwitchReconnect(blockedGen: Long) {
        if (killSwitchReconnectJob?.isActive == true) return
        val cfg = lastConfigJson ?: return
        val delaysMs = longArrayOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L)
        val idx = killSwitchRetryAttempt.coerceIn(0, delaysMs.lastIndex)
        val delayMs = delaysMs[idx]
        killSwitchRetryAttempt = (idx + 1).coerceAtMost(delaysMs.lastIndex)
        killSwitchReconnectJob = serviceScope.launch {
            delay(delayMs)
            if (blockedGen != stateGeneration.get() || explicitlyStopped || explicitlyPaused) return@launch
            if (VpnRuntimeState.status.value != VpnStatus.RECONNECTING_BLOCKED) return@launch
            VpnRuntimeState.appendLog("Kill Switch: retrying tunnel connection (delay=${delayMs / 1000}s)...", LogSource.APP)
            startVpnTunnel(
                configJson = cfg,
                nodeId = lastNodeId,
                nodeName = lastNodeName,
                coreType = lastCoreType,
                splitMode = lastSplitMode,
                splitPackages = lastSplitPackages,
                tunnelMode = lastTunnelMode,
                ipType = lastIpType,
                showSpeedInNotification = lastShowSpeed,
                wakeLockEnabled = lastWakeLock,
                autoFailoverEnabled = lastAutoFailover,
                autoSelectMode = lastAutoSelectMode,
                failoverContextJson = lastFailoverContextJson,
                xrayTunEngine = lastXrayTunEngine,
                velaTunStack = lastVelaTunStack,
                killSwitchEnabled = lastKillSwitchEnabled,
                localProxyConfig = lastLocalProxyConfig,
            )
        }
    }

    private suspend fun cleanupWorkerAndTunLocked() {
        killSwitchReconnectJob?.cancel()
        killSwitchReconnectJob = null
        killSwitchRetryAttempt = 0
        stallProbeJob?.cancel()
        stallProbeJob = null
        stallDetector.reset()
        flushPendingMonthlyTraffic(force = true)
        stopWorkerOnlyLocked()
        unbindWorkerLocked()
        // Strict lifecycle order: stop worker core/tun2socks BEFORE closing host ParcelFileDescriptor
        synchronized(tunLock) {
            runCatching { activeTunPfd?.close() }
            activeTunPfd = null
        }
        VpnRuntimeState.isAmneziaWgDirectL3 = false
        releaseWakeLock()
    }

    private fun pauseVpnTunnel() {
        if (boundWorker == null && lastConfigJson == null && activeTunPfd == null) {
            VpnRuntimeState.appendLog("Ignoring ACTION_PAUSE on inactive service", LogSource.APP)
            stopForegroundCompat()
            stopSelf()
            return
        }
        val myGen = stateGeneration.incrementAndGet()
        explicitlyPaused = true
        explicitlyStopped = false
        startJob?.cancel()
        val prevPause = pauseJob
        prevPause?.cancel()

        val targetNodeId = activeNodeId ?: lastNodeId
        val targetNodeName = activeNodeName.ifBlank { lastNodeName }
        val targetCoreType = if (lastConfigJson != null) lastCoreType else activeCoreType
        activeNodeId = targetNodeId
        activeNodeName = targetNodeName
        activeCoreType = targetCoreType

        VpnRuntimeState.updateStatus(VpnStatus.PAUSED, targetNodeId, targetNodeName, targetCoreType)
        val launched = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                prevPause?.join()
                if (myGen != stateGeneration.get()) return@launch
                lifecycleMutex.withLock {
                    if (myGen != stateGeneration.get()) return@launch
                    cleanupWorkerAndTunLocked()
                }
                if (myGen != stateGeneration.get()) return@launch
                VpnRuntimeState.appendLog("VPN paused", LogSource.APP)
                stopForegroundCompat()
                if (myGen != stateGeneration.get()) return@launch
                runCatching {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildPausedNotification(targetNodeName))
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                VpnRuntimeState.appendLog("Pause error: ${t.message ?: t::class.java.simpleName}", LogSource.APP)
            } finally {
                if (pauseJob === coroutineContext[Job]) {
                    pauseJob = null
                }
            }
        }
        pauseJob = launched
        launched.start()
    }

    private fun resumeFromPauseOrFallback() {
        explicitlyPaused = false
        explicitlyStopped = false
        val cfg = lastConfigJson
        if (cfg.isNullOrBlank()) {
            launchTrampolineAndStop()
            return
        }
        try {
            createNotificationChannel()
            startForegroundWithType(buildNotification(lastNodeName, "Подключение..."))
            startVpnTunnel(
                configJson = cfg,
                nodeId = lastNodeId,
                nodeName = lastNodeName,
                coreType = lastCoreType,
                splitMode = lastSplitMode,
                splitPackages = lastSplitPackages,
                tunnelMode = lastTunnelMode,
                ipType = lastIpType,
                showSpeedInNotification = lastShowSpeed,
                wakeLockEnabled = lastWakeLock,
                autoFailoverEnabled = lastAutoFailover,
                autoSelectMode = lastAutoSelectMode,
                failoverContextJson = lastFailoverContextJson,
                xrayTunEngine = lastXrayTunEngine,
                velaTunStack = lastVelaTunStack,
                killSwitchEnabled = lastKillSwitchEnabled,
                localProxyConfig = lastLocalProxyConfig,
            )
        } catch (t: Throwable) {
            VpnRuntimeState.appendLog(
                "FGS resume restricted (${t::class.java.simpleName}); falling back to trampoline",
                LogSource.APP,
            )
            launchTrampolineAndStop()
        }
    }

    private fun launchTrampolineAndStop() {
        val launched = runCatching {
            val trampoline = Intent(this, WidgetVpnTrampolineActivity::class.java).apply {
                action = ACTION_START_FROM_DB
                putExtra(EXTRA_SKIP_SERVICE_RESUME, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
            }
            startActivity(trampoline)
        }.onFailure { err ->
            VpnRuntimeState.appendLog("Trampoline resume error: ${err.message}", LogSource.APP)
        }.isSuccess
        if (!launched) {
            runCatching {
                getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
            VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED, coreType = activeCoreType)
        }
        stopForegroundCompat()
        stopSelf()
    }

    private fun stopVpnTunnel() {
        val myGen = stateGeneration.incrementAndGet()
        explicitlyStopped = true
        explicitlyPaused = false
        startJob?.cancel()
        val prevPause = pauseJob
        pauseJob = null
        prevPause?.cancel()
        val coreForStatus = if (lastConfigJson != null) lastCoreType else activeCoreType
        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTING, coreType = coreForStatus)
        serviceScope.launch {
            try {
                prevPause?.join()
                if (myGen != stateGeneration.get()) return@launch
                lifecycleMutex.withLock {
                    if (myGen != stateGeneration.get()) return@launch
                    cleanupWorkerAndTunLocked()
                }
                if (myGen != stateGeneration.get()) return@launch
                VpnRuntimeState.appendLog("Disconnected cleanly", LogSource.APP)
                VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED, coreType = coreForStatus)
                stopForegroundCompat()
                runCatching {
                    getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
                }
                stopSelf()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                VpnRuntimeState.appendLog("Stop error: ${t.message ?: t::class.java.simpleName}", LogSource.APP)
                runCatching { stopForegroundCompat() }
                runCatching { stopSelf() }
            }
        }
    }

    override fun onRevoke() {
        VpnRuntimeState.appendLog("VPN permission revoked by system", LogSource.APP)
        stopVpnTunnel()
        super.onRevoke()
    }

    @Volatile private var failClosedSplitErrorGen: Long = -1L

    override fun onDestroy() {
        VpnIpcBridge.stopWorkerHeartbeat()
        startJob?.cancel()
        pauseJob?.cancel()
        pauseJob = null
        failoverWatchdogJob?.cancel()
        killSwitchReconnectJob?.cancel()
        killSwitchReconnectJob = null
        stallProbeJob?.cancel()
        stallProbeJob = null
        flushPendingMonthlyTraffic(force = true)
        unregisterNetworkCallback()
        releaseWakeLock()
        val connToUnbind = workerConnection
        workerBindDeferred?.cancel()
        workerBindDeferred = null
        workerConnection = null
        boundWorker = null
        boundWorkerCore = null
        val pfdToClose = synchronized(tunLock) {
            activeTunPfd.also { activeTunPfd = null }
        }
        // Only unbind the old connection (triggers BaseVpnWorkerService.onUnbind scoped to that binding)
        // instead of racing a newly started service with a stale worker.stopEngine() call.
        if (connToUnbind != null) {
            runCatching { unbindService(connToUnbind) }
        }
        runCatching { pfdToClose?.close() }
        serviceScope.cancel()
        val currentStatus = VpnRuntimeState.status.value
        val coreForStatus = if (lastConfigJson != null) lastCoreType else activeCoreType
        if (currentStatus != VpnStatus.ERROR &&
            currentStatus != VpnStatus.RECONNECTING_BLOCKED &&
            (explicitlyStopped || (!explicitlyPaused && currentStatus != VpnStatus.PAUSED))
        ) {
            VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED, coreType = coreForStatus)
        }
        super.onDestroy()
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        lastNotifKey = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Vela Tunnel",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Active VPN tunnel status and throughput"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    @Volatile private var lastNotifKey: String? = null
    private val cachedContentPendingIntent: PendingIntent by lazy { buildContentPendingIntent() }
    private val cachedPausePendingIntent: PendingIntent by lazy {
        val pauseIntent = Intent(this, VelaVpnService::class.java).apply { action = ACTION_PAUSE }
        PendingIntent.getService(
            this,
            3,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
    private val cachedDisconnectPendingIntent: PendingIntent by lazy {
        val disconnectIntent = Intent(this, VelaVpnService::class.java).apply { action = ACTION_STOP }
        PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun updateNotification(nodeName: String, statusLine: String) {
        val key = "$nodeName|$statusLine"
        if (key == lastNotifKey) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        lastNotifKey = key
        manager.notify(NOTIFICATION_ID, buildNotification(nodeName, statusLine))
    }

    private fun resolveLargeIcon(): Bitmap? = runCatching {
        val raw = BitmapFactory.decodeResource(resources, com.velavpn.client.R.mipmap.ic_launcher_round)
            ?: return@runCatching null
        val targetSize = 192
        val out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = (targetSize.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)) * 1.4f
        val matrix = Matrix().apply {
            postTranslate(-raw.width / 2f, -raw.height / 2f)
            postScale(scale, scale)
            postTranslate(targetSize / 2f, targetSize / 2f)
        }
        canvas.drawBitmap(raw, matrix, null)
        out
    }.getOrNull()

    private fun buildContentPendingIntent(): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = com.velavpn.client.ui.MainIntentResolver.ACTION_OPEN_HOME
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildNotification(nodeName: String, statusLine: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle(nodeName.ifBlank { "Vela" })
            .setContentText(statusLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(cachedContentPendingIntent)
            .addAction(0, "Пауза", cachedPausePendingIntent)
            .addAction(0, "Отключить", cachedDisconnectPendingIntent)
            .build()
    }

    private fun buildKillSwitchNotification(nodeName: String, errorText: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle("Kill Switch: трафик заблокирован")
            .setContentText(errorText.ifBlank { nodeName.ifBlank { "Сбой туннеля" } })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(cachedContentPendingIntent)
            .addAction(0, "Отключить", cachedDisconnectPendingIntent)
            .build()
    }

    private fun buildSelectServerNotification(lockdownActive: Boolean): Notification {
        val text = if (lockdownActive) {
            "Lockdown активен: трафик заблокирован до выбора сервера"
        } else {
            "Нажмите, чтобы выбрать сервер и подключиться"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle("Выберите сервер в Vela")
            .setContentText(text)
            .setOngoing(lockdownActive)
            .setAutoCancel(!lockdownActive)
            .setOnlyAlertOnce(true)
            .setContentIntent(cachedContentPendingIntent)
        if (lockdownActive) {
            builder.addAction(0, "Отключить", cachedDisconnectPendingIntent)
        }
        return builder.build()
    }

    private fun buildPausedNotification(nodeName: String): Notification {
        val resumeIntent = Intent(this, WidgetVpnTrampolineActivity::class.java).apply {
            action = ACTION_RESUME
            putExtra(EXTRA_CORE_TYPE, activeCoreType.name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
        }
        val resumePending = PendingIntent.getActivity(
            this,
            2,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnectIntent = Intent(this, VpnNotificationActionReceiver::class.java).apply {
            action = VpnNotificationActionReceiver.ACTION_DISCONNECT_FROM_NOTIFICATION
        }
        val disconnectPending = PendingIntent.getBroadcast(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle(nodeName.ifBlank { "Vela" })
            .setContentText("На паузе")
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(buildContentPendingIntent())
            .addAction(0, "Возобновить", resumePending)
            .addAction(0, "Отключить", disconnectPending)
            .build()
    }

    companion object {
        const val ACTION_START = "com.velavpn.client.action.START_VPN"
        const val ACTION_BOOT_START = "com.velavpn.client.action.BOOT_START_VPN"
        const val ACTION_START_FROM_DB = "com.velavpn.client.action.START_FROM_DB"
        const val ACTION_STOP = "com.velavpn.client.action.STOP_VPN"
        const val ACTION_PAUSE = "com.velavpn.client.action.PAUSE_VPN"
        const val ACTION_RESUME = "com.velavpn.client.action.RESUME_VPN"
        const val EXTRA_SKIP_SERVICE_RESUME = "extra_skip_service_resume"
        const val EXTRA_CONFIG_JSON = "extra_config_json"
        const val EXTRA_CONFIG_FILE = "extra_config_file"
        const val EXTRA_NODE_ID = "extra_node_id"
        const val EXTRA_NODE_NAME = "extra_node_name"
        const val EXTRA_CORE_TYPE = "extra_core_type"
        const val EXTRA_SPLIT_MODE = "extra_split_mode"
        const val EXTRA_SPLIT_PACKAGES = "extra_split_packages"
        const val EXTRA_TUNNEL_MODE = "extra_tunnel_mode"
        const val EXTRA_IP_TYPE = "extra_ip_type"
        const val EXTRA_SHOW_SPEED = "extra_show_speed"
        const val EXTRA_WAKELOCK = "extra_wakelock"
        const val EXTRA_FAILOVER_ENABLED = "extra_failover_enabled"
        const val EXTRA_AUTO_SELECT_MODE = "extra_auto_select_mode"
        const val EXTRA_FAILOVER_CONTEXT_JSON = "extra_failover_context_json"
        const val EXTRA_FAILOVER_CONTEXT_FILE = "extra_failover_context_file"
        const val EXTRA_FAILOVER_COOLDOWNS = "extra_failover_cooldowns"
        const val EXTRA_XRAY_TUN_ENGINE = "extra_xray_tun_engine"
        const val EXTRA_VELA_TUN_STACK = "extra_vela_tun_stack"
        const val EXTRA_KILL_SWITCH_ENABLED = "extra_kill_switch_enabled"
        const val EXTRA_LOCAL_PROXY_JSON = "extra_local_proxy_json"

        const val DEFAULT_TUN_MTU = 1400
        const val DEFAULT_TUN_IPV4 = "10.0.0.1"
        const val DEFAULT_TUN_IPV6 = "fdfe:dcba:9876::1"
        private const val MONTHLY_FLUSH_INTERVAL_MS = 30_000L
        private const val CHANNEL_ID = "vela_vpn_tunnel"
        const val NOTIFICATION_ID = 2001
        private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        private val localProxyJson = Json { ignoreUnknownKeys = true }

        fun workerClassFor(coreType: CoreType): Class<out BaseVpnWorkerService> = when (coreType) {
            CoreType.SING_BOX -> SingBoxWorkerService::class.java
            CoreType.XRAY -> XrayWorkerService::class.java
        }

        fun startService(
            context: Context,
            coreType: CoreType,
            configJson: String,
            nodeId: Long,
            nodeName: String,
            splitMode: SplitTunnelMode,
            splitPackages: Set<String>,
            tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
            ipType: IpType = IpType.IPV4,
            showSpeedInNotification: Boolean = false,
            wakeLockEnabled: Boolean = false,
            autoFailoverEnabled: Boolean = false,
            isAutoSelectMode: Boolean = false,
            failoverContextJson: String? = null,
            xrayTunEngine: XrayTunEngine = XrayTunEngine.VELA_TUN,
            velaTunStackMode: VelaTunStackMode = VelaTunStackMode.GVISOR,
            failoverCooldowns: Map<Long, Long> = emptyMap(),
            localProxyConfig: LocalProxyConfig = LocalProxySession.DISABLED,
            killSwitchEnabled: Boolean = false,
        ) {
            val configFileName = VpnIpcPayloadStore.writePayload(context.filesDir, "cfg", configJson).name
            val failoverFileName = failoverContextJson?.takeIf { it.isNotBlank() }?.let {
                VpnIpcPayloadStore.writePayload(context.filesDir, "fo", it).name
            }

            val intent = Intent(context, VelaVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CONFIG_FILE, configFileName)
                putExtra(EXTRA_NODE_ID, nodeId)
                putExtra(EXTRA_NODE_NAME, nodeName)
                putExtra(EXTRA_CORE_TYPE, coreType.name)
                putExtra(EXTRA_SPLIT_MODE, splitMode.name)
                putStringArrayListExtra(EXTRA_SPLIT_PACKAGES, ArrayList(splitPackages))
                putExtra(EXTRA_TUNNEL_MODE, tunnelMode.name)
                putExtra(EXTRA_IP_TYPE, ipType.name)
                putExtra(EXTRA_SHOW_SPEED, showSpeedInNotification)
                putExtra(EXTRA_WAKELOCK, wakeLockEnabled)
                putExtra(EXTRA_FAILOVER_ENABLED, autoFailoverEnabled)
                putExtra(EXTRA_AUTO_SELECT_MODE, isAutoSelectMode)
                putExtra(EXTRA_XRAY_TUN_ENGINE, xrayTunEngine.name)
                putExtra(EXTRA_VELA_TUN_STACK, velaTunStackMode.name)
                putExtra(EXTRA_KILL_SWITCH_ENABLED, killSwitchEnabled)
                putExtra(
                    EXTRA_LOCAL_PROXY_JSON,
                    Json.encodeToString(LocalProxyConfig.serializer(), localProxyConfig),
                )
                if (failoverFileName != null) {
                    putExtra(EXTRA_FAILOVER_CONTEXT_FILE, failoverFileName)
                }
                if (failoverCooldowns.isNotEmpty()) {
                    putExtra(EXTRA_FAILOVER_COOLDOWNS, VpnIpcPayloadStore.encodeCooldowns(failoverCooldowns))
                }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopAllServices(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, VelaVpnService::class.java).apply { action = ACTION_STOP },
                )
            }.onFailure {
                runCatching { context.stopService(Intent(context, VelaVpnService::class.java)) }
            }
        }

        fun pauseActiveService(context: Context, activeCore: CoreType? = null) {
            runCatching {
                context.startService(
                    Intent(context, VelaVpnService::class.java).apply { action = ACTION_PAUSE },
                )
            }.onFailure { err ->
                VpnRuntimeState.appendLog("pauseActiveService warning: ${err.message}", LogSource.APP)
            }
        }

        fun pauseAllServices(context: Context) {
            pauseActiveService(context)
        }

        fun resumeServiceOrTrampoline(context: Context, coreType: CoreType? = null) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, VelaVpnService::class.java).apply {
                        action = ACTION_RESUME
                        if (coreType != null) putExtra(EXTRA_CORE_TYPE, coreType.name)
                    },
                )
            } catch (_: Throwable) {
                runCatching {
                    context.startActivity(
                        Intent(context, WidgetVpnTrampolineActivity::class.java).apply {
                            action = ACTION_RESUME
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        },
                    )
                }
            }
        }

        fun formatRate(bytesPerSec: Long): String {
            return when {
                bytesPerSec >= 1024L * 1024L ->
                    String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
                bytesPerSec >= 1024L ->
                    String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
                else -> "$bytesPerSec B/s"
            }
        }
    }
}
