package com.velavpn.client.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.data.prefs.VelaTunStackMode
import com.velavpn.client.data.prefs.XrayTunEngine
import com.velavpn.client.ui.MainActivity
import com.velavpn.client.widget.WidgetVpnTrampolineActivity
import com.v2ray.ang.service.TProxyService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class SingBoxVpnService : AppVpnService()
class XrayVpnService : AppVpnService()

open class AppVpnService : VpnService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface VpnServiceEntryPoint {
        fun xrayAssetManager(): XrayAssetManager
        fun ruleSetManager(): RuleSetManager
    }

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
    private var statsCollectorJob: Job? = null
    private var failoverWatchdogJob: Job? = null
    private val failoverMutex = Mutex()
    private val lifecycleMutex = Mutex()
    private val stateGeneration = AtomicLong(0L)
    @Volatile private var explicitlyPaused: Boolean = false
    @Volatile private var explicitlyStopped: Boolean = false
    private val failoverSelector = AutoFailoverSelector()
    @Volatile private var activeFailoverContext: FailoverContextPayload? = null
    @Volatile private var activeAutoFailover: Boolean = false
    @Volatile private var activeAutoSelectMode: Boolean = false
    private val cachedLargeIcon by lazy { resolveLargeIcon() }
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
    @Volatile private var activeEngine: VpnCoreEngine? = null
    @Volatile private var xrayTunPfd: ParcelFileDescriptor? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkDebounceJob: Job? = null
    @Volatile private var lastNetworkHandle: Long = -1L
    private var wakeLockRenewJob: Job? = null
    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

    private fun resolveXrayAssetManager(): XrayAssetManager {
        return EntryPointAccessors.fromApplication(
            applicationContext,
            VpnServiceEntryPoint::class.java,
        ).xrayAssetManager()
    }

    private fun resolveRuleSetManager(): RuleSetManager {
        return EntryPointAccessors.fromApplication(
            applicationContext,
            VpnServiceEntryPoint::class.java,
        ).ruleSetManager()
    }

    override fun onCreate() {
        super.onCreate()
        if (!ProcessHelper.isMainProcess(this)) {
            VpnIpcBridge.installWorkerRelay(this)
        }
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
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
                else -> {
                    val configJson = VpnIpcPayloadStore.readAndDelete(
                        intent?.getStringExtra(EXTRA_CONFIG_FILE),
                    ) ?: intent?.getStringExtra(EXTRA_CONFIG_JSON)
                    val nodeId = intent?.getLongExtra(EXTRA_NODE_ID, -1L)?.takeIf { it > 0L }
                    val nodeName = intent?.getStringExtra(EXTRA_NODE_NAME) ?: "Vela"
                    val coreName = intent?.getStringExtra(EXTRA_CORE_TYPE) ?: CoreType.SING_BOX.name
                    val coreType = runCatching { CoreType.valueOf(coreName) }.getOrDefault(CoreType.SING_BOX)
                    val splitModeName = intent?.getStringExtra(EXTRA_SPLIT_MODE)
                        ?: SplitTunnelMode.EXCLUDE_SELECTED.name
                    val splitMode = runCatching { SplitTunnelMode.valueOf(splitModeName) }
                        .getOrDefault(SplitTunnelMode.EXCLUDE_SELECTED)
                    val splitApps = intent?.getStringArrayListExtra(EXTRA_SPLIT_PACKAGES)?.toSet()
                        ?: emptySet()
                    val tunnelMode = runCatching {
                        TunnelMode.valueOf(intent?.getStringExtra(EXTRA_TUNNEL_MODE) ?: TunnelMode.TUN_AND_PROXY.name)
                    }.getOrDefault(TunnelMode.TUN_AND_PROXY)
                    val ipType = runCatching {
                        IpType.valueOf(intent?.getStringExtra(EXTRA_IP_TYPE) ?: IpType.IPV4.name)
                    }.getOrDefault(IpType.IPV4)
                    val showSpeedInNotification = intent?.getBooleanExtra(EXTRA_SHOW_SPEED, false) ?: false
                    val wakeLockEnabled = intent?.getBooleanExtra(EXTRA_WAKELOCK, false) ?: false
                    val autoFailoverEnabled = intent?.getBooleanExtra(EXTRA_FAILOVER_ENABLED, false) ?: false
                    val autoSelectMode = intent?.getBooleanExtra(EXTRA_AUTO_SELECT_MODE, false) ?: false
                    val failoverContextJson = VpnIpcPayloadStore.readAndDelete(
                        intent?.getStringExtra(EXTRA_FAILOVER_CONTEXT_FILE),
                    ) ?: intent?.getStringExtra(EXTRA_FAILOVER_CONTEXT_JSON)
                    val preservedCooldowns = VpnIpcPayloadStore.decodeCooldowns(
                        intent?.getStringExtra(EXTRA_FAILOVER_COOLDOWNS),
                    )
                    val xrayTunEngine = runCatching {
                        XrayTunEngine.valueOf(
                            intent?.getStringExtra(EXTRA_XRAY_TUN_ENGINE) ?: XrayTunEngine.VELA_TUN.name,
                        )
                    }.getOrDefault(XrayTunEngine.VELA_TUN)
                    val velaTunStack = runCatching {
                        VelaTunStackMode.valueOf(
                            intent?.getStringExtra(EXTRA_VELA_TUN_STACK) ?: VelaTunStackMode.GVISOR.name,
                        )
                    }.getOrDefault(VelaTunStackMode.GVISOR)
                    val killSwitchEnabled = intent?.getBooleanExtra(EXTRA_KILL_SWITCH_ENABLED, false) ?: false
                    val localProxyConfig = intent?.getStringExtra(EXTRA_LOCAL_PROXY_JSON)?.let { raw ->
                        runCatching {
                            kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                                .decodeFromString(LocalProxyConfig.serializer(), raw)
                        }.getOrNull()
                    } ?: LocalProxySession.DISABLED

                    // Always satisfy startForeground within the 5s FGS window before any early exit.
                    createNotificationChannel()
                    startForegroundWithType(buildNotification(nodeName, "Подключение..."))

                    if (configJson.isNullOrBlank()) {
                        if (intent?.action == ACTION_START) {
                            VpnRuntimeState.appendLog("Empty VPN configuration", LogSource.APP)
                            VpnRuntimeState.updateStatus(
                                VpnStatus.ERROR,
                                nodeId,
                                nodeName,
                                coreType,
                                "Empty VPN configuration",
                            )
                        } else {
                            VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
                        }
                        stopForegroundCompat()
                        stopSelf()
                        return START_NOT_STICKY
                    }

                    lastConfigJson = configJson
                    lastNodeId = nodeId
                    lastNodeName = nodeName
                    lastCoreType = coreType
                    lastSplitMode = splitMode
                    lastSplitPackages = splitApps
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
                lifecycleMutex.withLock {
                    if (myGen != stateGeneration.get()) return@launch
                    if (killSwitchEnabled && !explicitlyStopped && !explicitlyPaused) {
                        // Hold a blocking blackhole TUN during node switch/restart so no packet escapes unencrypted.
                        val blackhole = establishBlackholeTun(ipType)
                        stopEngineOnlyLocked()
                        if (blackhole != null) {
                            val old = xrayTunPfd
                            xrayTunPfd = blackhole
                            runCatching { old?.close() }
                        }
                    } else {
                        cleanupEngineAndTunLocked()
                    }
                }
                if (myGen != stateGeneration.get()) return@launch
                acquireWakeLockIfEnabled(wakeLockEnabled)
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
                val useVelaTun = coreType == CoreType.XRAY && !proxyOnly && xrayTunEngine == XrayTunEngine.VELA_TUN

                val effectiveConfigJson = if (coreType == CoreType.XRAY) {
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

                val tunAddress = buildTunAddress(ipType)

                activeHasLocalProxy = localProxyConfig.enabled

                val tunFd = if (coreType == CoreType.XRAY && !proxyOnly) {
                    val pfd = establishXrayTun(splitMode, splitPackages, ipType)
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
                    val stored = lifecycleMutex.withLock {
                        if (myGen != stateGeneration.get()) {
                            false
                        } else {
                            // Atomically replace any previous blackhole/tunnel fd without a leak gap.
                            val oldPfd = xrayTunPfd
                            xrayTunPfd = pfd
                            runCatching { oldPfd?.close() }
                            true
                        }
                    }
                    if (!stored) {
                        runCatching { pfd.close() }
                        return@launch
                    }
                    pfd.fd
                } else {
                    -1
                }

                if (myGen != stateGeneration.get()) return@launch

                if (coreType == CoreType.XRAY && useVelaTun) {
                    launchXrayVelaTunWithFallback(
                        tunFd = tunFd,
                        effectiveConfigJson = effectiveConfigJson,
                        nodeId = nodeId,
                        nodeName = nodeName,
                        proxyOnly = proxyOnly,
                        showSpeedInNotification = showSpeedInNotification,
                        velaTunStack = velaTunStack,
                        tunAddress = tunAddress,
                        ipType = ipType,
                        myGen = myGen,
                    )
                    return@launch
                }

                val engine: VpnCoreEngine = when (coreType) {
                    CoreType.XRAY -> {
                        val socksCfg = if (localProxyConfig.hasSocks) localProxyConfig else LocalProxySession.ensureSocksForFallback(localProxyConfig)
                        activeLocalProxyConfig = socksCfg
                        VpnRuntimeState.localProxyConfig = socksCfg
                        XrayCoreEngine(
                            context = this@AppVpnService,
                            assetManager = resolveXrayAssetManager(),
                            socksPort = socksCfg.socksPort,
                            mtu = TProxyService.DEFAULT_TUN_MTU,
                            proxyOnly = proxyOnly,
                            ipType = ipType,
                            socksUsername = socksCfg.username,
                            socksPassword = socksCfg.password,
                        )
                    }
                    CoreType.SING_BOX -> SingBoxCoreEngine(
                        vpnService = this@AppVpnService,
                        context = this@AppVpnService,
                        splitMode = splitMode,
                        splitPackages = splitPackages,
                    )
                }
                val engineStored = lifecycleMutex.withLock {
                    if (myGen != stateGeneration.get()) {
                        false
                    } else {
                        activeEngine = engine
                        true
                    }
                }
                if (!engineStored) return@launch

                attachStatsCollector(engine, nodeName, showSpeedInNotification)

                engine.start(
                    tunFd = tunFd,
                    configJson = effectiveConfigJson,
                    callbacks = buildCoreCallbacks(nodeId, nodeName, coreType, myGen = myGen),
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (myGen != stateGeneration.get()) return@launch
                val msg = t.message ?: t::class.java.simpleName
                VpnRuntimeState.appendLog("Tunnel launch error: $msg\n${t.stackTraceToString()}", LogSource.APP)
                handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, msg)
            }
        }
    }

    private fun buildTunAddress(ipType: IpType): String = when (ipType) {
        // Use 10.0.0.1/30 (never 10.0.0.2/30!) so sing-tun System/Mixed inet4NextAddress (10.0.0.2)
        // is a valid unicast IP instead of the /30 broadcast address (10.0.0.3).
        // Include dummy IPv6 address in IPV4 mode to match establishXrayTun's trapped ::/0 route.
        IpType.IPV4 -> "${TProxyService.DEFAULT_TUN_IPV4}/30,fdfe:dcba:9876::1/126"
        IpType.IPV6 -> "fdfe:dcba:9876::1/126"
        IpType.IPV4_IPV6 -> "${TProxyService.DEFAULT_TUN_IPV4}/30,fdfe:dcba:9876::1/126"
    }

    private fun attachStatsCollector(
        engine: VpnCoreEngine,
        nodeName: String,
        showSpeedInNotification: Boolean,
    ) {
        statsCollectorJob?.cancel()
        statsCollectorJob = serviceScope.launch {
            engine.statsFlow.collectLatest { stats ->
                VpnRuntimeState.updateTraffic(stats)
                if (showSpeedInNotification && VpnRuntimeState.status.value == VpnStatus.CONNECTED) {
                    runCatching {
                        updateNotification(
                            nodeName,
                            "↓ ${formatRate(stats.downlinkBps)} · ↑ ${formatRate(stats.uplinkBps)}",
                        )
                    }
                }
            }
        }
    }

    private fun buildCoreCallbacks(
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        myGen: Long,
        isFailoverHotSwap: Boolean = false,
    ): CoreCallbacks = object : CoreCallbacks {
        override fun onStarted(versionInfo: String) {
            if (myGen != stateGeneration.get()) return
            if (!isFailoverHotSwap) registerNetworkCallback()
            VpnRuntimeState.updateStatus(VpnStatus.CONNECTED, nodeId, nodeName, coreType)
            VpnRuntimeState.appendLog(
                "Connected to $nodeName via ${coreType.label} ($versionInfo)",
                LogSource.APP,
            )
            runCatching { updateNotification(nodeName, "Подключено") }
            if (!isFailoverHotSwap) startFailoverWatchdogIfNeeded()
        }

        override fun onStopped(reason: String?) {
            VpnRuntimeState.appendLog("Engine stopped: ${reason ?: "done"}", LogSource.APP)
        }

        override fun onError(message: String) {
            if (myGen != stateGeneration.get()) {
                VpnRuntimeState.appendLog("Ignoring stale core error (gen=$myGen): $message", LogSource.APP)
                return
            }
            VpnRuntimeState.appendLog("Core error: $message", LogSource.APP)
            serviceScope.launch {
                handleTunnelErrorLocked(myGen, nodeId, nodeName, coreType, message)
            }
        }

        override fun onProtectSocket(fd: Int): Boolean = protect(fd)
    }

    private suspend fun launchXrayVelaTunWithFallback(
        tunFd: Int,
        effectiveConfigJson: String,
        nodeId: Long?,
        nodeName: String,
        proxyOnly: Boolean,
        showSpeedInNotification: Boolean,
        velaTunStack: VelaTunStackMode,
        tunAddress: String = TProxyService.DEFAULT_TUN_IPV4,
        ipType: IpType = IpType.IPV4,
        myGen: Long,
        isFailoverHotSwap: Boolean = false,
        holdingLifecycleLock: Boolean = false,
    ) {
        val velaEngine = VelaTunCoreEngine(
            vpnService = this@AppVpnService,
            assetManager = resolveXrayAssetManager(),
            stackMode = velaTunStack.stackValue,
            mtu = TProxyService.DEFAULT_TUN_MTU,
            tunAddress = tunAddress,
            blockIpv6 = ipType == IpType.IPV4,
            onConnectionEventRelay = { net, host, port, out ->
                VpnRuntimeState.recordConnection(host, port, net, out, core = "VelaTUN")
            },
        )
        val storedVela = if (holdingLifecycleLock) {
            if (myGen != stateGeneration.get()) {
                false
            } else {
                activeEngine = velaEngine
                true
            }
        } else {
            lifecycleMutex.withLock {
                if (myGen != stateGeneration.get()) {
                    false
                } else {
                    activeEngine = velaEngine
                    true
                }
            }
        }
        if (!storedVela) return
        attachStatsCollector(velaEngine, nodeName, showSpeedInNotification)

        val normalCallbacks = buildCoreCallbacks(nodeId, nodeName, CoreType.XRAY, myGen, isFailoverHotSwap)
        var started = false
        var startFailure: String? = null

        val guardCallbacks = object : CoreCallbacks {
            override fun onStarted(versionInfo: String) {
                started = true
                normalCallbacks.onStarted(versionInfo)
            }

            override fun onStopped(reason: String?) {
                normalCallbacks.onStopped(reason)
            }

            override fun onError(message: String) {
                if (!started) {
                    startFailure = message
                } else {
                    normalCallbacks.onError(message)
                }
            }

            override fun onProtectSocket(fd: Int): Boolean = normalCallbacks.onProtectSocket(fd)
        }

        velaEngine.start(tunFd = tunFd, configJson = effectiveConfigJson, callbacks = guardCallbacks)
        if (started || myGen != stateGeneration.get()) return

        val reason = startFailure ?: "VelaTUN failed to start"
        VpnRuntimeState.appendLog(
            "Vela TUN fallback triggered ($reason); switching to hev-socks5-tunnel",
            LogSource.APP,
        )
        statsCollectorJob?.cancel()
        statsCollectorJob = null
        runCatching { velaEngine.stop() }
        if (myGen != stateGeneration.get()) return

        val fallbackProxyCfg = LocalProxySession.ensureSocksForFallback(activeLocalProxyConfig)
        val fallbackConfig = XrayConfigBuilder.ensureSocksInboundForFallback(
            configJson = effectiveConfigJson,
            socksPort = fallbackProxyCfg.socksPort,
            socksUsername = fallbackProxyCfg.username,
            socksPassword = fallbackProxyCfg.password,
        )
        activeLocalProxyConfig = fallbackProxyCfg
        VpnRuntimeState.localProxyConfig = fallbackProxyCfg
        activeHasLocalProxy = true
        lastConfigJson = fallbackConfig

        val fallbackEngine = XrayCoreEngine(
            context = this@AppVpnService,
            assetManager = resolveXrayAssetManager(),
            socksPort = fallbackProxyCfg.socksPort,
            mtu = TProxyService.DEFAULT_TUN_MTU,
            proxyOnly = proxyOnly,
            ipType = ipType,
            socksUsername = fallbackProxyCfg.username,
            socksPassword = fallbackProxyCfg.password,
        )
        val storedFallback = if (holdingLifecycleLock) {
            if (myGen != stateGeneration.get()) {
                false
            } else {
                activeEngine = fallbackEngine
                true
            }
        } else {
            lifecycleMutex.withLock {
                if (myGen != stateGeneration.get()) {
                    false
                } else {
                    activeEngine = fallbackEngine
                    true
                }
            }
        }
        if (!storedFallback) return
        attachStatsCollector(fallbackEngine, nodeName, showSpeedInNotification)
        fallbackEngine.start(tunFd = tunFd, configJson = fallbackConfig, callbacks = normalCallbacks)
    }

    private val proxyHostDnsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private val proxyHostDnsTtlMs = 15L * 60L * 1000L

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
    ): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("Vela-Xray")
            .setMtu(TProxyService.DEFAULT_TUN_MTU)
            .setUnderlyingNetworks(null)

        when (ipType) {
            IpType.IPV4 -> {
                builder.addDnsServer("1.1.1.1")
                builder.addDnsServer("8.8.8.8")
                builder.addAddress(TProxyService.DEFAULT_TUN_IPV4, 30)
                builder.addRoute("0.0.0.0", 0)
                // Trap IPv6 into TUN so Android cannot leak IPv6 past the VPN; VelaTUN/Xray immediately rejects ::/0.
                builder.addAddress("fdfe:dcba:9876::1", 126)
                builder.addRoute("::", 0)
            }
            IpType.IPV4_IPV6 -> {
                builder.addDnsServer("1.1.1.1")
                builder.addDnsServer("8.8.8.8")
                builder.addDnsServer("2606:4700:4700::1111")
                builder.addDnsServer("2001:4860:4860::8888")
                builder.addAddress(TProxyService.DEFAULT_TUN_IPV4, 30)
                builder.addAddress("fdfe:dcba:9876::1", 126)
                builder.addRoute("0.0.0.0", 0)
                builder.addRoute("::", 0)
            }
            IpType.IPV6 -> {
                builder.addDnsServer("2606:4700:4700::1111")
                builder.addDnsServer("2001:4860:4860::8888")
                builder.addAddress("fdfe:dcba:9876::1", 126)
                builder.addRoute("::", 0)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val cleanPackages = splitPackages.filter { it.isNotBlank() && it != packageName }.toSet()
        var allowedApplied = false
        if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED && cleanPackages.isNotEmpty()) {
            var addedCount = 0
            for (pkg in cleanPackages) {
                if (runCatching { builder.addAllowedApplication(pkg) }.isSuccess) {
                    addedCount++
                }
            }
            allowedApplied = addedCount > 0
            if (!allowedApplied) {
                VpnRuntimeState.appendLog(
                    "SplitTunnelMode.INCLUDE_ONLY_SELECTED: none of ${cleanPackages.size} selected apps installed; falling back to excluding Vela only",
                    LogSource.APP,
                )
            }
        } else if (splitMode == SplitTunnelMode.INCLUDE_ONLY_SELECTED) {
            VpnRuntimeState.appendLog(
                "SplitTunnelMode.INCLUDE_ONLY_SELECTED has no selected apps; falling back to excluding Vela only",
                LogSource.APP,
            )
        }
        if (!allowedApplied) {
            // Mandatory exclusion of our own app so Xray outbound sockets never loop into TUN.
            runCatching { builder.addDisallowedApplication(packageName) }
            if (splitMode != SplitTunnelMode.INCLUDE_ONLY_SELECTED) {
                for (pkg in cleanPackages) {
                    runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
        }
        return runCatching { builder.establish() }.onFailure { err ->
            VpnRuntimeState.appendLog("VpnService.Builder.establish error: ${err.message}", LogSource.APP)
        }.getOrNull()
    }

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
                    runCatching { activeEngine?.onNetworkChanged() }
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

    private suspend fun runSingleFailoverProbe(reason: String) {
        failoverMutex.withLock {
            if (!activeAutoFailover || VpnRuntimeState.status.value != VpnStatus.CONNECTED) return
            val ctx = activeFailoverContext ?: return
            val probeOk = if (activeCoreType == CoreType.XRAY &&
                activeEngine is VelaTunCoreEngine &&
                !activeHasLocalProxy &&
                !lastConfigJson.isNullOrBlank()
            ) {
                (activeEngine as VelaTunCoreEngine).measureDelay(
                    lastConfigJson!!,
                    "https://www.gstatic.com/generate_204",
                ) > 0L
            } else {
                FailoverRuntimeHelper.probeThroughLocalProxy(activeTunnelMode, timeoutMs = 4000)
            }
            val hasDeviceInternet = hasUnderlyingDeviceInternet()
            val shouldSwitch = failoverSelector.recordProbeResult(probeOk, hasDeviceInternet)
            if (!probeOk) {
                VpnRuntimeState.appendLog(
                    "Watchdog probe failed ($reason, internet=$hasDeviceInternet, streak=${failoverSelector.failures}/2)",
                    LogSource.APP,
                )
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
            val (nextCore, nextRawConfig) = runCatching {
                FailoverRuntimeHelper.buildConfigForCandidate(
                    candidate = candidate,
                    ctx = ctx,
                    xrayAssetManager = resolveXrayAssetManager(),
                    ruleSetManager = resolveRuleSetManager(),
                )
            }.getOrNull() ?: return

            val displayName = if (ctx.isAutoSelectMode) "🚀 Авто | ${candidate.name}" else candidate.name
            val canHotSwapXray = nextCore == CoreType.XRAY &&
                activeCoreType == CoreType.XRAY &&
                xrayTunPfd != null &&
                activeTunnelMode != TunnelMode.PROXY_ONLY

            if (canHotSwapXray) {
                val expectedGen = stateGeneration.get()
                // Pre-resolve DNS before locking lifecycleMutex so ACTION_STOP/PAUSE isn't blocked.
                val effectiveConfig = XrayConfigBuilder.extractProxyHost(nextRawConfig)
                    ?.let { host -> resolveProxyHostIpv4(host)?.let { host to it } }
                    ?.let { (h, ip) -> XrayConfigBuilder.injectPreResolvedHosts(nextRawConfig, mapOf(h to ip)) }
                    ?: nextRawConfig

                lifecycleMutex.withLock {
                    if (expectedGen != stateGeneration.get() || !activeAutoFailover) return
                    val pfd = xrayTunPfd ?: return
                    val hotGen = stateGeneration.incrementAndGet()

                    statsCollectorJob?.cancel()
                    statsCollectorJob = null
                    runCatching { activeEngine?.stop() }

                    activeNodeId = candidate.id
                    activeNodeName = displayName
                    lastConfigJson = effectiveConfig
                    lastNodeId = candidate.id
                    lastNodeName = displayName
                    activeHasLocalProxy = activeXrayTunEngine != XrayTunEngine.VELA_TUN ||
                        effectiveConfig.contains("\"socks-in\"")

                    if (activeXrayTunEngine == XrayTunEngine.VELA_TUN) {
                        launchXrayVelaTunWithFallback(
                            tunFd = pfd.fd,
                            effectiveConfigJson = effectiveConfig,
                            nodeId = candidate.id,
                            nodeName = displayName,
                            proxyOnly = false,
                            showSpeedInNotification = activeShowSpeed,
                            velaTunStack = activeVelaTunStack,
                            tunAddress = buildTunAddress(activeIpType),
                            ipType = activeIpType,
                            myGen = hotGen,
                            isFailoverHotSwap = true,
                            holdingLifecycleLock = true,
                        )
                    } else {
                        val hotProxyCfg = LocalProxySession.ensureSocksForFallback(activeLocalProxyConfig)
                        activeLocalProxyConfig = hotProxyCfg
                        VpnRuntimeState.localProxyConfig = hotProxyCfg
                        val newEngine = XrayCoreEngine(
                            context = this@AppVpnService,
                            assetManager = resolveXrayAssetManager(),
                            socksPort = hotProxyCfg.socksPort,
                            mtu = TProxyService.DEFAULT_TUN_MTU,
                            proxyOnly = false,
                            ipType = activeIpType,
                            socksUsername = hotProxyCfg.username,
                            socksPassword = hotProxyCfg.password,
                        )
                        activeEngine = newEngine
                        attachStatsCollector(newEngine, displayName, activeShowSpeed)
                        newEngine.start(
                            tunFd = pfd.fd,
                            configJson = effectiveConfig,
                            callbacks = buildCoreCallbacks(
                                candidate.id,
                                displayName,
                                CoreType.XRAY,
                                myGen = hotGen,
                                isFailoverHotSwap = true,
                            ),
                        )
                    }
                }
            } else {
                val activeCooldowns = failoverSelector.exportCooldowns()
                runCatching {
                    startService(
                        context = this@AppVpnService,
                        coreType = nextCore,
                        configJson = nextRawConfig,
                        nodeId = candidate.id,
                        nodeName = displayName,
                        splitMode = activeSplitMode,
                        splitPackages = activeSplitPackages,
                        tunnelMode = activeTunnelMode,
                        ipType = activeIpType,
                        showSpeedInNotification = activeShowSpeed,
                        wakeLockEnabled = activeWakeLock,
                        autoFailoverEnabled = true,
                        isAutoSelectMode = ctx.isAutoSelectMode,
                        failoverContextJson = FailoverRuntimeHelper.encodeContext(ctx),
                        xrayTunEngine = activeXrayTunEngine,
                        velaTunStackMode = activeVelaTunStack,
                        failoverCooldowns = activeCooldowns,
                        localProxyConfig = activeLocalProxyConfig,
                        killSwitchEnabled = activeKillSwitchEnabled,
                    )
                }.onFailure { err ->
                    VpnRuntimeState.appendLog(
                        "Auto-Failover background FGS blocked: ${err.message}",
                        LogSource.APP,
                    )
                }
            }
        }
    }

    /**
     * Establishes a blocking blackhole TUN interface capturing all IPv4/IPv6 traffic
     * (`0.0.0.0/0` and `::/0`) without forwarding packets.
     *
     * Vela's own package is excluded via `addDisallowedApplication(packageName)` so
     * reconnect / Auto-Failover attempts can still reach proxy servers.
     */
    private fun establishBlackholeTun(ipType: IpType): ParcelFileDescriptor? = runCatching {
        val builder = Builder()
            .setSession("Vela-KillSwitch")
            .setMtu(TProxyService.DEFAULT_TUN_MTU)
            .setUnderlyingNetworks(null)
            .addAddress(TProxyService.DEFAULT_TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        runCatching { builder.addDisallowedApplication(packageName) }
        val pfd = builder.establish()
        if (pfd != null) {
            VpnRuntimeState.appendLog("Kill Switch blackhole TUN active (fd=${pfd.fd}, ipType=$ipType)", LogSource.APP)
        }
        pfd
    }.onFailure { err ->
        VpnRuntimeState.appendLog("Kill Switch blackhole TUN failed: ${err.message}", LogSource.APP)
    }.getOrNull()

    private suspend fun stopEngineOnlyLocked() {
        failoverWatchdogJob?.cancel()
        failoverWatchdogJob = null
        unregisterNetworkCallback()
        statsCollectorJob?.cancel()
        statsCollectorJob = null
        runCatching { activeEngine?.stop() }
        activeEngine = null
    }

    private suspend fun handleTunnelErrorLocked(
        myGen: Long,
        nodeId: Long?,
        nodeName: String,
        coreType: CoreType,
        message: String,
    ) {
        val nextStatus = KillSwitchPolicy.nextStatusOnError(
            killSwitchEnabled = activeKillSwitchEnabled,
            explicitlyStopped = explicitlyStopped,
            explicitlyPaused = explicitlyPaused,
        )
        if (nextStatus == VpnStatus.RECONNECTING_BLOCKED) {
            lifecycleMutex.withLock {
                if (myGen != stateGeneration.get()) return
                val blackhole = establishBlackholeTun(activeIpType)
                stopEngineOnlyLocked()
                if (blackhole != null) {
                    val old = xrayTunPfd
                    xrayTunPfd = blackhole
                    runCatching { old?.close() }
                }
            }
            if (myGen != stateGeneration.get()) return
            VpnRuntimeState.updateStatus(VpnStatus.RECONNECTING_BLOCKED, nodeId, nodeName, coreType, message)
            runCatching {
                createNotificationChannel()
                startForegroundWithType(buildKillSwitchNotification(nodeName, message))
            }
            return
        }
        VpnRuntimeState.updateStatus(VpnStatus.ERROR, nodeId, nodeName, coreType, message)
        lifecycleMutex.withLock {
            if (myGen == stateGeneration.get()) cleanupEngineAndTunLocked()
        }
        if (myGen == stateGeneration.get()) {
            stopForegroundCompat()
            stopSelf()
        }
    }

    private suspend fun cleanupEngineAndTun() {
        lifecycleMutex.withLock { cleanupEngineAndTunLocked() }
    }

    private suspend fun cleanupEngineAndTunLocked() {
        stopEngineOnlyLocked()
        // Strict lifecycle order: stop core/tun2socks BEFORE closing ParcelFileDescriptor
        runCatching { xrayTunPfd?.close() }
        xrayTunPfd = null
        releaseWakeLock()
    }

    private fun pauseVpnTunnel() {
        if (activeEngine == null && lastConfigJson == null && xrayTunPfd == null) {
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
                    cleanupEngineAndTunLocked()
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
                    cleanupEngineAndTunLocked()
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

    override fun onDestroy() {
        startJob?.cancel()
        pauseJob?.cancel()
        pauseJob = null
        statsCollectorJob?.cancel()
        failoverWatchdogJob?.cancel()
        unregisterNetworkCallback()
        releaseWakeLock()
        runCatching {
            runBlocking {
                withTimeoutOrNull(1_500L) {
                    withContext(Dispatchers.IO) {
                        runCatching { activeEngine?.stop() }
                        activeEngine = null
                        runCatching { xrayTunPfd?.close() }
                        xrayTunPfd = null
                    }
                }
            }
        }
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

    private fun updateNotification(nodeName: String, statusLine: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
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
        val pauseIntent = Intent(this, this::class.java).apply {
            action = ACTION_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this,
            3,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val disconnectIntent = Intent(this, this::class.java).apply {
            action = ACTION_STOP
        }
        val disconnectPending = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle(nodeName.ifBlank { "Vela" })
            .setContentText(statusLine)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(buildContentPendingIntent())
            .addAction(0, "Пауза", pausePending)
            .addAction(0, "Отключить", disconnectPending)
            .build()
    }

    private fun buildKillSwitchNotification(nodeName: String, errorText: String): Notification {
        val disconnectIntent = Intent(this, this::class.java).apply {
            action = ACTION_STOP
        }
        val disconnectPending = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.velavpn.client.R.drawable.ic_vela_notification)
            .setLargeIcon(cachedLargeIcon)
            .setContentTitle("Kill Switch: трафик заблокирован")
            .setContentText(errorText.ifBlank { nodeName.ifBlank { "Сбой туннеля" } })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(buildContentPendingIntent())
            .addAction(0, "Отключить", disconnectPending)
            .build()
    }

    private fun buildPausedNotification(nodeName: String): Notification {
        // Launch trampoline activity so resume never hits Android 10-15 FGS/BAL restrictions after process death.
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
        private const val CHANNEL_ID = "vela_vpn_tunnel"
        const val NOTIFICATION_ID = 2001
        private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        fun serviceClassFor(coreType: CoreType): Class<out AppVpnService> = when (coreType) {
            CoreType.SING_BOX -> SingBoxVpnService::class.java
            CoreType.XRAY -> XrayVpnService::class.java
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
            val otherClass = when (coreType) {
                CoreType.SING_BOX -> XrayVpnService::class.java
                CoreType.XRAY -> SingBoxVpnService::class.java
            }
            runCatching { context.stopService(Intent(context, otherClass)) }

            val configFilePath = VpnIpcPayloadStore.writePayload(context.filesDir, "cfg", configJson).absolutePath
            val failoverFilePath = failoverContextJson?.takeIf { it.isNotBlank() }?.let {
                VpnIpcPayloadStore.writePayload(context.filesDir, "fo", it).absolutePath
            }

            val intent = Intent(context, serviceClassFor(coreType)).apply {
                action = ACTION_START
                putExtra(EXTRA_CONFIG_FILE, configFilePath)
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
                    kotlinx.serialization.json.Json.encodeToString(LocalProxyConfig.serializer(), localProxyConfig),
                )
                if (failoverFilePath != null) {
                    putExtra(EXTRA_FAILOVER_CONTEXT_FILE, failoverFilePath)
                }
                if (failoverCooldowns.isNotEmpty()) {
                    putExtra(EXTRA_FAILOVER_COOLDOWNS, VpnIpcPayloadStore.encodeCooldowns(failoverCooldowns))
                }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopAllServices(context: Context) {
            for (svcClass in listOf(SingBoxVpnService::class.java, XrayVpnService::class.java)) {
                runCatching {
                    context.startService(
                        Intent(context, svcClass).apply { action = ACTION_STOP }
                    )
                }.onFailure {
                    runCatching { context.stopService(Intent(context, svcClass)) }
                }
            }
        }

        fun pauseActiveService(context: Context, activeCore: CoreType? = null) {
            val resolvedCore = activeCore
                ?: VpnRuntimeState.activeCore.value
                ?: VpnIpcBridge.loadPersistedState(context)?.coreType?.let {
                    runCatching { CoreType.valueOf(it) }.getOrNull()
                }
            if (resolvedCore == null) {
                VpnRuntimeState.appendLog("pauseActiveService: no active core found", LogSource.APP)
                return
            }
            val svcClass = serviceClassFor(resolvedCore)
            runCatching {
                context.startService(
                    Intent(context, svcClass).apply { action = ACTION_PAUSE }
                )
            }.onFailure { err ->
                VpnRuntimeState.appendLog("pauseActiveService warning: ${err.message}", LogSource.APP)
            }
        }

        fun pauseAllServices(context: Context) {
            pauseActiveService(context)
        }

        fun resumeServiceOrTrampoline(context: Context, coreType: CoreType) {
            val svcClass = serviceClassFor(coreType)
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, svcClass).apply { action = ACTION_RESUME },
                )
            } catch (_: Throwable) {
                runCatching {
                    context.startActivity(
                        Intent(context, WidgetVpnTrampolineActivity::class.java).apply {
                            action = ACTION_RESUME
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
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
