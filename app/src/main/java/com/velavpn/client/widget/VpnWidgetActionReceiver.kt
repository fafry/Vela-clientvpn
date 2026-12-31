package com.velavpn.client.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VpnRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Non-exported receiver for widget button taps so external apps cannot
 * forge ACTION_TOGGLE_VPN intents to silently toggle or disable the VPN.
 */
class VpnWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != VpnWidgetProvider.ACTION_TOGGLE_VPN) return
        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                VpnWidgetProvider.handleToggleVpn(appCtx)
            } catch (t: Throwable) {
                VpnRuntimeState.appendLog(
                    "Widget toggle error: ${t::class.java.simpleName}: ${t.message}",
                    LogSource.APP,
                )
                runCatching { VpnWidgetProvider.launchTrampoline(appCtx) }
            } finally {
                VpnWidgetUpdater.updateAll(appCtx)
                pendingResult.finish()
            }
        }
    }
}
