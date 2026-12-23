package com.happvpn.client.widget

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.core.content.ContextCompat
import com.happvpn.client.core.vpn.AppVpnService
import com.happvpn.client.core.vpn.LogSource
import com.happvpn.client.core.vpn.RuleSetManager
import com.happvpn.client.core.vpn.ServerNodeListFilter
import com.happvpn.client.core.vpn.VpnIpcBridge
import com.happvpn.client.core.vpn.VpnLaunchHelper
import com.happvpn.client.core.vpn.VpnRuntimeState
import com.happvpn.client.core.vpn.VpnStatus
import com.happvpn.client.core.vpn.XrayAssetManager
import com.happvpn.client.data.prefs.CoreType
import com.happvpn.client.data.db.ProxyChainDao
import com.happvpn.client.data.db.RoutingRuleDao
import com.happvpn.client.data.db.ServerNodeDao
import com.happvpn.client.data.db.SubscriptionDao
import com.happvpn.client.data.prefs.AppPrefsStore
import com.happvpn.client.data.prefs.ServerSortMode
import com.happvpn.client.data.prefs.TunnelMode
import com.happvpn.client.ui.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject

/**
 * Invisible trampoline Activity used when VPN permission or Android 14/15 FGS start allowance
 * prevents direct service launch from the home-screen widget BroadcastReceiver.
 */
@AndroidEntryPoint
class WidgetVpnTrampolineActivity : ComponentActivity() {

    @Inject lateinit var prefsStore: AppPrefsStore
    @Inject lateinit var serverNodeDao: ServerNodeDao
    @Inject lateinit var proxyChainDao: ProxyChainDao
    @Inject lateinit var subscriptionDao: SubscriptionDao
    @Inject lateinit var routingRuleDao: RoutingRuleDao
    @Inject lateinit var xrayAssetManager: XrayAssetManager
    @Inject lateinit var ruleSetManager: RuleSetManager
    @Inject lateinit var json: Json

    private val prepareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            dispatchActionAndFinish()
        } else {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (prefsStore.tunnelMode != TunnelMode.PROXY_ONLY) {
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    prepareLauncher.launch(prepareIntent)
                    return
                }
            }
            dispatchActionAndFinish()
        } catch (t: Throwable) {
            VpnRuntimeState.appendLog(
                "Trampoline onCreate error: ${t::class.java.simpleName}: ${t.message}",
                LogSource.APP,
            )
            finish()
        }
    }

    private fun dispatchActionAndFinish() {
        val skipResume = intent?.getBooleanExtra(AppVpnService.EXTRA_SKIP_SERVICE_RESUME, false) == true
        if (shouldAttemptServiceResume(intent?.action, skipResume)) {
            val coreName = intent?.getStringExtra(AppVpnService.EXTRA_CORE_TYPE)
                ?: VpnIpcBridge.loadPersistedState(this)?.coreType
            val coreType = coreName?.let { runCatching { CoreType.valueOf(it) }.getOrNull() }
                ?: VpnRuntimeState.activeCore.value
            if (coreType != null) {
                val resumed = runCatching {
                    ContextCompat.startForegroundService(
                        applicationContext,
                        Intent(applicationContext, AppVpnService.serviceClassFor(coreType)).apply {
                            action = AppVpnService.ACTION_RESUME
                        },
                    )
                }.isSuccess
                if (resumed) {
                    VpnWidgetUpdater.updateAllAsync(applicationContext)
                    finish()
                    return
                }
            }
        }
        launchSelectedNodeAndFinish()
    }

    companion object {
        internal fun shouldAttemptServiceResume(
            action: String?,
            skipServiceResume: Boolean,
        ): Boolean = action == AppVpnService.ACTION_RESUME && !skipServiceResume
    }

    private fun launchSelectedNodeAndFinish() {
        lifecycleScope.launch {
            try {
                val allNodes = withContext(Dispatchers.IO) {
                    subscriptionDao.getSubscriptionsWithNodesOnce().flatMap { it.nodes }
                }
                val rules = withContext(Dispatchers.IO) {
                    routingRuleDao.getEnabledRulesOnce()
                }
                val chainId = prefsStore.activeChainId
                if (chainId != null) {
                    val chain = withContext(Dispatchers.IO) { proxyChainDao.findById(chainId) }
                    val entryNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.entryNodeId } }
                    val exitNode = chain?.let { c -> allNodes.firstOrNull { it.id == c.exitNodeId } }
                    if (chain != null && entryNode != null && exitNode != null) {
                        withContext(Dispatchers.IO) {
                            VpnLaunchHelper.buildAndStartChain(
                                context = applicationContext,
                                chain = chain,
                                entryNode = entryNode,
                                exitNode = exitNode,
                                prefsStore = prefsStore,
                                xrayAssetManager = xrayAssetManager,
                                ruleSetManager = ruleSetManager,
                                enabledRules = rules,
                                json = json,
                            )
                        }
                        VpnWidgetUpdater.updateAll(applicationContext)
                        finish()
                        return@launch
                    }
                }

                val isAuto = prefsStore.autoSelectModeEnabled
                val node = withContext(Dispatchers.IO) {
                    if (isAuto && allNodes.isNotEmpty()) {
                        ServerNodeListFilter.filterAndSort(
                            nodes = allNodes,
                            sortMode = ServerSortMode.BY_PING,
                            hideUnreachable = false,
                        ).firstOrNull() ?: allNodes.firstOrNull()
                    } else {
                        val selId = prefsStore.selectedNodeId
                        allNodes.firstOrNull { it.id == selId } ?: allNodes.firstOrNull()
                    }
                }
                if (node == null) {
                    startActivity(
                        Intent(this@WidgetVpnTrampolineActivity, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        }
                    )
                    finish()
                    return@launch
                }
                prefsStore.selectedNodeId = node.id
                withContext(Dispatchers.IO) {
                    VpnLaunchHelper.buildAndStartNode(
                        context = applicationContext,
                        node = node,
                        prefsStore = prefsStore,
                        xrayAssetManager = xrayAssetManager,
                        ruleSetManager = ruleSetManager,
                        enabledRules = rules,
                        json = json,
                        allCandidates = allNodes,
                        isAutoSelectMode = isAuto,
                        autoFailoverEnabled = prefsStore.autoFailoverEnabled,
                    )
                }
                VpnWidgetUpdater.updateAll(applicationContext)
            } catch (t: Throwable) {
                val msg = t.message ?: t::class.java.simpleName
                VpnRuntimeState.appendLog("Trampoline start failed: $msg", LogSource.APP)
                VpnRuntimeState.updateStatus(VpnStatus.ERROR, error = msg)
                VpnWidgetUpdater.updateAllAsync(applicationContext)
            } finally {
                finish()
            }
        }
    }
}
