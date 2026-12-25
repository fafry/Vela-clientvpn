package com.velavpn.client.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.velavpn.client.core.vpn.AppVpnService
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.RuleSetManager
import com.velavpn.client.core.vpn.ServerNodeListFilter
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnLaunchHelper
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.data.db.ProxyChainDao
import com.velavpn.client.data.db.RoutingRuleDao
import com.velavpn.client.data.db.ServerNodeDao
import com.velavpn.client.data.db.SubscriptionDao
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.ServerSortMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

class VpnWidgetProvider : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ProviderEntryPoint {
        fun prefsStore(): AppPrefsStore
        fun serverNodeDao(): ServerNodeDao
        fun proxyChainDao(): ProxyChainDao
        fun subscriptionDao(): SubscriptionDao
        fun routingRuleDao(): RoutingRuleDao
        fun xrayAssetManager(): XrayAssetManager
        fun ruleSetManager(): RuleSetManager
        fun json(): Json
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        VpnWidgetUpdater.updateAllAsync(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE_VPN) {
            val pendingResult = goAsync()
            val appCtx = context.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    handleToggleVpn(appCtx)
                } catch (t: Throwable) {
                    VpnRuntimeState.appendLog(
                        "Widget toggle error: ${t::class.java.simpleName}: ${t.message}",
                        LogSource.APP,
                    )
                    runCatching { launchTrampoline(appCtx) }
                } finally {
                    VpnWidgetUpdater.updateAll(appCtx)
                    pendingResult.finish()
                }
            }
        }
    }

    private suspend fun handleToggleVpn(context: Context) {
        if (VpnRuntimeState.status.value == VpnStatus.DISCONNECTED) {
            VpnIpcBridge.hydrateFromPersistedState(context)
            VpnIpcBridge.requestStateSync(context)
        }
        val current = VpnRuntimeState.status.value
        if (current == VpnStatus.CONNECTED || current == VpnStatus.CONNECTING || current == VpnStatus.RECONNECTING_BLOCKED) {
            AppVpnService.stopAllServices(context)
            return
        }

        val ep = EntryPointAccessors.fromApplication(context, ProviderEntryPoint::class.java)
        val prefs = ep.prefsStore()

        if (prefs.tunnelMode != TunnelMode.PROXY_ONLY && VpnService.prepare(context) != null) {
            launchTrampoline(context)
            return
        }

        if (current == VpnStatus.PAUSED) {
            val pausedCore = VpnRuntimeState.activeCore.value
            if (pausedCore != null) {
                AppVpnService.resumeServiceOrTrampoline(context, pausedCore)
                return
            }
        }

        val allNodes = ep.subscriptionDao().getSubscriptionsWithNodesOnce().flatMap { it.nodes }
        if (allNodes.isEmpty()) {
            val openMain = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            runCatching { context.startActivity(openMain) }
            return
        }

        val enabledRules = ep.routingRuleDao().getEnabledRulesOnce()

        try {
            val chainId = prefs.activeChainId
            if (chainId != null) {
                val chain = ep.proxyChainDao().findById(chainId)
                val entryNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.entryNodeId } }
                val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
                if (chain != null && entryNode != null && exitNode != null) {
                    VpnLaunchHelper.buildAndStartChain(
                        context = context,
                        chain = chain,
                        entryNode = entryNode,
                        exitNode = exitNode,
                        prefsStore = prefs,
                        xrayAssetManager = ep.xrayAssetManager(),
                        ruleSetManager = ep.ruleSetManager(),
                        enabledRules = enabledRules,
                        json = ep.json(),
                    )
                    return
                }
            }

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

            VpnLaunchHelper.buildAndStartNode(
                context = context,
                node = node,
                prefsStore = prefs,
                xrayAssetManager = ep.xrayAssetManager(),
                ruleSetManager = ep.ruleSetManager(),
                enabledRules = enabledRules,
                json = ep.json(),
                allCandidates = allNodes,
                isAutoSelectMode = isAuto,
                autoFailoverEnabled = prefs.autoFailoverEnabled,
            )
        } catch (t: Throwable) {
            // Catch ForegroundServiceStartNotAllowedException or other FGS start restrictions on Android 14/15.
            VpnRuntimeState.appendLog(
                "Widget direct FGS fallback to trampoline: ${t::class.java.simpleName}: ${t.message}",
                LogSource.APP,
            )
            launchTrampoline(context)
        }
    }

    private fun launchTrampoline(context: Context) {
        val intent = Intent(context, WidgetVpnTrampolineActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
        }
        runCatching { context.startActivity(intent) }
    }

    companion object {
        const val ACTION_TOGGLE_VPN = "com.velavpn.client.widget.ACTION_TOGGLE_VPN"
    }
}
