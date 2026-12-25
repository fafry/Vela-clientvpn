package com.velavpn.client.core.vpn

import android.os.Bundle
import com.velavpn.client.data.prefs.SplitTunnelMode

/**
 * Isolated `:singbox` worker process hosting sing-box (`libbox.so`).
 * NEVER loads `libvelatunjni.so` or `libgojni.so`.
 */
class SingBoxWorkerService : BaseVpnWorkerService() {

    override fun createEngine(
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
    ): VpnCoreEngine {
        val splitMode = runCatching {
            SplitTunnelMode.valueOf(
                options.getString(AlwaysOnVpnPolicy.OPT_SPLIT_MODE)
                    ?: SplitTunnelMode.EXCLUDE_SELECTED.name,
            )
        }.getOrDefault(SplitTunnelMode.EXCLUDE_SELECTED)
        val splitPackages = options.getStringArrayList(AlwaysOnVpnPolicy.OPT_SPLIT_PACKAGES)
            ?.toSet()
            ?: emptySet()

        return SingBoxCoreEngine(
            context = applicationContext,
            splitMode = splitMode,
            splitPackages = splitPackages,
            hostBridge = host,
        )
    }
}
