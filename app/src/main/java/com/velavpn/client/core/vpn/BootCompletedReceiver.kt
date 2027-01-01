package com.velavpn.client.core.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.TunnelMode
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Starts [VelaVpnService] after reboot (or app update) when the user enabled
 * `autoStartOnBoot`. Android system Always-On VPN takes precedence when active.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface BootReceiverEntryPoint {
        fun prefsStore(): AppPrefsStore
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appCtx = context.applicationContext
        val unlocked = AlwaysOnVpnPolicy.isUserUnlockedCompat(appCtx)
        if (!unlocked) {
            VpnRuntimeState.appendLog("BootCompletedReceiver: user locked (Direct Boot), skipping start", LogSource.APP)
            return
        }

        val pendingResult = goAsync()
        Thread({
            try {
                val prefs = runCatching {
                    EntryPointAccessors.fromApplication(appCtx, BootReceiverEntryPoint::class.java).prefsStore()
                }.getOrNull() ?: return@Thread

                val vpnPrepared = prefs.tunnelMode == TunnelMode.PROXY_ONLY || VpnService.prepare(appCtx) == null
                val alreadyRunning = isVpnAlreadyRunning(appCtx)

                if (!AlwaysOnVpnPolicy.shouldAutoStartOnBoot(
                        action = action,
                        autoStartOnBoot = prefs.autoStartOnBoot,
                        isUserUnlocked = unlocked,
                        vpnPermissionPrepared = vpnPrepared,
                        isServiceAlreadyRunning = alreadyRunning,
                    )
                ) {
                    return@Thread
                }

                runCatching {
                    val startIntent = Intent(appCtx, VelaVpnService::class.java).apply {
                        this.action = VelaVpnService.ACTION_BOOT_START
                    }
                    ContextCompat.startForegroundService(appCtx, startIntent)
                    VpnRuntimeState.appendLog("BootCompletedReceiver: requested VelaVpnService start ($action)", LogSource.APP)
                }.onFailure { err ->
                    VpnRuntimeState.appendLog(
                        "BootCompletedReceiver: failed to start VelaVpnService (${err::class.java.simpleName}: ${err.message})",
                        LogSource.APP,
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }, "vela-boot-receiver").start()
    }

    private fun isVpnAlreadyRunning(context: Context): Boolean {
        val runtime = VpnRuntimeState.status.value
        if (runtime == VpnStatus.CONNECTED ||
            runtime == VpnStatus.CONNECTING ||
            runtime == VpnStatus.RECONNECTING_BLOCKED
        ) {
            return true
        }
        val persisted = VpnIpcBridge.loadPersistedState(context)?.status
            ?.let { runCatching { VpnStatus.valueOf(it) }.getOrNull() }
        if (persisted == VpnStatus.CONNECTED ||
            persisted == VpnStatus.CONNECTING ||
            persisted == VpnStatus.RECONNECTING_BLOCKED
        ) {
            return VpnIpcBridge.isVpnHostProcessAlive(context)
        }
        return false
    }
}
