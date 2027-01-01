package com.velavpn.client.core.vpn

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.velavpn.client.widget.VpnWidgetUpdater

/**
 * Handles background-safe notification actions while the VPN service is paused
 * (when PendingIntent.getService is blocked by Android 8-15 background limits).
 */
class VpnNotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DISCONNECT_FROM_NOTIFICATION) return
        val appCtx = context.applicationContext
        runCatching { appCtx.stopService(Intent(appCtx, VelaVpnService::class.java)) }
        runCatching {
            appCtx.getSystemService(NotificationManager::class.java)
                ?.cancel(VelaVpnService.NOTIFICATION_ID)
        }
        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
        VpnIpcBridge.persistState(
            context = appCtx,
            status = VpnStatus.DISCONNECTED,
            nodeId = null,
            nodeName = null,
            coreType = null,
            error = null,
            clashApiSecret = null,
            localProxyConfig = null,
        )
        VpnWidgetUpdater.updateAllAsync(appCtx)
    }

    companion object {
        const val ACTION_DISCONNECT_FROM_NOTIFICATION =
            "com.velavpn.client.action.DISCONNECT_FROM_NOTIFICATION"
    }
}
