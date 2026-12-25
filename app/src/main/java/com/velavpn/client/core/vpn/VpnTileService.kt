package com.velavpn.client.core.vpn

import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.velavpn.client.data.db.ProxyChainDao
import com.velavpn.client.data.db.RoutingRuleDao
import com.velavpn.client.data.db.SubscriptionDao
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.data.prefs.TunnelMode
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject

@AndroidEntryPoint
class VpnTileService : TileService() {

    @Inject lateinit var prefsStore: AppPrefsStore
    @Inject lateinit var subscriptionDao: SubscriptionDao
    @Inject lateinit var proxyChainDao: ProxyChainDao
    @Inject lateinit var routingRuleDao: RoutingRuleDao
    @Inject lateinit var ruleSetManager: RuleSetManager
    @Inject lateinit var xrayAssetManager: XrayAssetManager
    @Inject lateinit var json: Json

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        if (VpnRuntimeState.status.value == VpnStatus.DISCONNECTED) {
            VpnIpcBridge.hydrateFromPersistedState(this)
            VpnIpcBridge.requestStateSync(this)
        }
        collectJob?.cancel()
        collectJob = scope.launch(Dispatchers.Main.immediate) {
            VpnRuntimeState.status.collect { status ->
                val tile = qsTile ?: return@collect
                when (status) {
                    VpnStatus.CONNECTED -> {
                        tile.state = Tile.STATE_ACTIVE
                        tile.label = VpnRuntimeState.activeNodeName.value ?: "Vela On"
                    }
                    VpnStatus.PAUSED -> {
                        tile.state = Tile.STATE_INACTIVE
                        tile.label = "На паузе"
                    }
                    VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> {
                        tile.state = Tile.STATE_UNAVAILABLE
                        tile.label = "Vela..."
                    }
                    VpnStatus.RECONNECTING_BLOCKED -> {
                        tile.state = Tile.STATE_ACTIVE
                        tile.label = "Kill Switch"
                    }
                    VpnStatus.DISCONNECTED, VpnStatus.ERROR -> {
                        tile.state = Tile.STATE_INACTIVE
                        tile.label = getString(com.velavpn.client.R.string.tile_label)
                    }
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (VpnRuntimeState.status.value == VpnStatus.DISCONNECTED) {
            VpnIpcBridge.hydrateFromPersistedState(this)
            VpnIpcBridge.requestStateSync(this)
        }
        val current = VpnRuntimeState.status.value
        if (current == VpnStatus.CONNECTED || current == VpnStatus.CONNECTING || current == VpnStatus.RECONNECTING_BLOCKED) {
            AppVpnService.stopAllServices(this)
            return
        }

        if (prefsStore.tunnelMode != TunnelMode.PROXY_ONLY && VpnService.prepare(this) != null) {
            openTrampolineAndCollapse()
            return
        }

        if (current == VpnStatus.PAUSED) {
            val pausedCore = VpnRuntimeState.activeCore.value
            if (pausedCore != null) {
                AppVpnService.resumeServiceOrTrampoline(this, pausedCore)
                return
            }
        }

        scope.launch {
            runCatching {
                val allNodes = subscriptionDao.getSubscriptionsWithNodesOnce().flatMap { it.nodes }
                if (allNodes.isEmpty()) return@launch
                val customRules = routingRuleDao.getEnabledRulesOnce()

                val chainId = prefsStore.activeChainId
                if (chainId != null) {
                    val chain = proxyChainDao.findById(chainId)
                    val entryNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.entryNodeId } }
                    val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
                    if (chain != null && entryNode != null && exitNode != null) {
                        VpnLaunchHelper.buildAndStartChain(
                            context = this@VpnTileService,
                            chain = chain,
                            entryNode = entryNode,
                            exitNode = exitNode,
                            prefsStore = prefsStore,
                            xrayAssetManager = xrayAssetManager,
                            ruleSetManager = ruleSetManager,
                            enabledRules = customRules,
                            json = json,
                        )
                        return@launch
                    }
                }

                val isAuto = prefsStore.autoSelectModeEnabled
                val node = if (isAuto) {
                    ServerNodeListFilter.filterAndSort(
                        nodes = allNodes,
                        sortMode = ServerSortMode.BY_PING,
                        hideUnreachable = false,
                    ).firstOrNull() ?: allNodes.first()
                } else {
                    val selectedId = prefsStore.selectedNodeId
                    allNodes.firstOrNull { it.id == selectedId } ?: allNodes.first()
                }
                prefsStore.selectedNodeId = node.id

                VpnLaunchHelper.buildAndStartNode(
                    context = this@VpnTileService,
                    node = node,
                    prefsStore = prefsStore,
                    xrayAssetManager = xrayAssetManager,
                    ruleSetManager = ruleSetManager,
                    enabledRules = customRules,
                    json = json,
                    allCandidates = allNodes,
                    isAutoSelectMode = isAuto,
                    autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                )
            }.onFailure { err ->
                VpnRuntimeState.appendLog("Tile start error (${err::class.java.simpleName}): ${err.message}", LogSource.APP)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                    err is android.app.ForegroundServiceStartNotAllowedException
                ) {
                    openTrampolineAndCollapse()
                }
            }
        }
    }

    private fun openTrampolineAndCollapse() {
        runCatching {
            val intent = android.content.Intent(this, com.velavpn.client.widget.WidgetVpnTrampolineActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = android.app.PendingIntent.getActivity(
                    this,
                    3001,
                    intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pending)
            } else {
                startActivityAndCollapseLegacy(intent)
            }
        }.onFailure { err ->
            VpnRuntimeState.appendLog("Tile trampoline launch error: ${err.message}", LogSource.APP)
        }
    }

    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startActivityAndCollapseLegacy(intent: android.content.Intent) {
        startActivityAndCollapse(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
