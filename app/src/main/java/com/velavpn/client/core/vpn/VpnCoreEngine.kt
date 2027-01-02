package com.velavpn.client.core.vpn

import android.net.VpnService
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.CoreType
import kotlinx.coroutines.flow.Flow

data class CoreTrafficStats(
    val uplinkBytes: Long = 0L,
    val downlinkBytes: Long = 0L,
    val uplinkBps: Long = 0L,
    val downlinkBps: Long = 0L,
)

interface CoreCallbacks {
    fun onStarted(versionInfo: String)
    fun onStopped(reason: String? = null)
    fun onError(message: String)
    fun onProtectSocket(fd: Int): Boolean
}

interface VpnCoreEngine {
    val coreType: CoreType
    val statsFlow: Flow<CoreTrafficStats>
    val logsFlow: Flow<String>

    suspend fun start(
        tunFd: Int,
        configJson: String,
        callbacks: CoreCallbacks,
    )

    suspend fun stop()

    suspend fun measureDelay(
        configJson: String,
        testUrl: String = "https://www.gstatic.com/generate_204",
    ): Long

    fun onNetworkChanged() = Unit
}

/**
 * Context passed to engines that establish TUN via PlatformInterface (sing-box)
 * vs pre-opened tunFd (Xray / Vela TUN).
 */
interface TunServiceHost {
    val vpnService: VpnService
}

data class CoreSelectionResult(
    val core: CoreType,
    val forcedReason: String? = null,
)

object CoreSelector {

    fun selectCore(
        protocol: ProxyProtocol,
        strategy: CoreStrategy,
        rawFormat: String? = null,
    ): CoreSelectionResult {
        when (rawFormat?.uppercase()) {
            "XRAY" -> return CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (strategy == CoreStrategy.PREFER_SINGBOX) {
                    "Raw Xray/V2Ray JSON requires Xray-core"
                } else null,
            )
            "SING_BOX" -> return CoreSelectionResult(
                core = CoreType.SING_BOX,
                forcedReason = if (strategy == CoreStrategy.PREFER_XRAY) {
                    "Raw sing-box JSON requires sing-box"
                } else null,
            )
        }
        return when (protocol) {
            ProxyProtocol.HYSTERIA2 -> CoreSelectionResult(
                core = CoreType.SING_BOX,
                forcedReason = if (strategy == CoreStrategy.PREFER_XRAY) {
                    "Hysteria 2 forced to sing-box"
                } else null,
            )
            ProxyProtocol.RAW_SINGBOX -> CoreSelectionResult(
                core = CoreType.SING_BOX,
                forcedReason = if (strategy == CoreStrategy.PREFER_XRAY) {
                    "Raw sing-box JSON requires sing-box"
                } else null,
            )
            ProxyProtocol.RAW_XRAY -> CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (strategy == CoreStrategy.PREFER_SINGBOX) {
                    "Raw Xray/V2Ray JSON requires Xray-core"
                } else null,
            )
            ProxyProtocol.VLESS,
            ProxyProtocol.VMESS,
            ProxyProtocol.TROJAN,
            ProxyProtocol.SHADOWSOCKS,
            ProxyProtocol.WIREGUARD -> when (strategy) {
                CoreStrategy.AUTO -> CoreSelectionResult(CoreType.XRAY)
                CoreStrategy.PREFER_XRAY -> CoreSelectionResult(CoreType.XRAY)
                CoreStrategy.PREFER_SINGBOX -> CoreSelectionResult(CoreType.SING_BOX)
            }
        }
    }

    fun selectCore(
        spec: ProxyOutboundSpec,
        strategy: CoreStrategy,
        rawFormat: String? = null,
    ): CoreSelectionResult {
        // sing-box lacks leaf pinSHA256; route pinned insecure Hysteria2 nodes to Xray-core.
        if (spec.protocol == ProxyProtocol.HYSTERIA2 &&
            spec.insecure &&
            !spec.hy2PinSha256.isNullOrBlank()
        ) {
            return CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (strategy == CoreStrategy.PREFER_SINGBOX) {
                    "Pinned Hysteria 2 (pinSHA256) forced to Xray-core"
                } else null,
            )
        }
        return selectCore(spec.protocol, strategy, rawFormat)
    }

    fun selectChainCore(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        strategy: CoreStrategy,
        entryRawFormat: String? = null,
        exitRawFormat: String? = null,
    ): CoreSelectionResult {
        val entryPinnedHy2 = entrySpec.protocol == ProxyProtocol.HYSTERIA2 &&
            entrySpec.insecure && !entrySpec.hy2PinSha256.isNullOrBlank()
        val exitPinnedHy2 = exitSpec.protocol == ProxyProtocol.HYSTERIA2 &&
            exitSpec.insecure && !exitSpec.hy2PinSha256.isNullOrBlank()
        val entryNeedsSingBox = (entrySpec.protocol == ProxyProtocol.HYSTERIA2 && !entryPinnedHy2) ||
            entrySpec.protocol == ProxyProtocol.RAW_SINGBOX ||
            entryRawFormat.equals("SING_BOX", ignoreCase = true)
        val exitNeedsSingBox = (exitSpec.protocol == ProxyProtocol.HYSTERIA2 && !exitPinnedHy2) ||
            exitSpec.protocol == ProxyProtocol.RAW_SINGBOX ||
            exitRawFormat.equals("SING_BOX", ignoreCase = true)
        if (entryPinnedHy2 || exitPinnedHy2) {
            if (entryNeedsSingBox || exitNeedsSingBox) {
                throw IllegalArgumentException(
                    "Цепочка сочетает pinned Hysteria 2 (pinSHA256, требует Xray) и узел, требующий sing-box"
                )
            }
            return CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (strategy == CoreStrategy.PREFER_SINGBOX) {
                    "Chain uses pinned Hysteria 2 (pinSHA256, forced to Xray-core)"
                } else null,
            )
        }
        if (entryNeedsSingBox || exitNeedsSingBox) {
            return CoreSelectionResult(
                core = CoreType.SING_BOX,
                forcedReason = if (strategy == CoreStrategy.PREFER_XRAY) {
                    "Chain uses Hysteria 2 / sing-box JSON (forced to sing-box)"
                } else null,
            )
        }
        val entryNeedsXray = entrySpec.protocol == ProxyProtocol.RAW_XRAY ||
            entryRawFormat.equals("XRAY", ignoreCase = true)
        val exitNeedsXray = exitSpec.protocol == ProxyProtocol.RAW_XRAY ||
            exitRawFormat.equals("XRAY", ignoreCase = true)
        if (entryNeedsXray || exitNeedsXray) {
            return CoreSelectionResult(
                core = CoreType.XRAY,
                forcedReason = if (strategy == CoreStrategy.PREFER_SINGBOX) {
                    "Chain uses Raw Xray JSON (forced to Xray-core)"
                } else null,
            )
        }
        return when (strategy) {
            CoreStrategy.AUTO, CoreStrategy.PREFER_XRAY -> CoreSelectionResult(CoreType.XRAY)
            CoreStrategy.PREFER_SINGBOX -> CoreSelectionResult(CoreType.SING_BOX)
        }
    }
}
