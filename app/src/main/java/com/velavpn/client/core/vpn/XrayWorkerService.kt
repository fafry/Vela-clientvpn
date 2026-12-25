package com.velavpn.client.core.vpn

import android.os.Bundle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Isolated `:xray` worker process hosting Xray-core via `vela-tun.aar` (`libvelatunjni.so`).
 * NEVER loads `libbox.so`.
 */
class XrayWorkerService : BaseVpnWorkerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface XrayWorkerEntryPoint {
        fun xrayAssetManager(): XrayAssetManager
    }

    private val statelessDelaySemaphore = Semaphore(4)

    @Volatile
    private var statelessProbeEngine: VelaTunCoreEngine? = null

    private fun resolveAssetManager(): XrayAssetManager =
        EntryPointAccessors.fromApplication(applicationContext, XrayWorkerEntryPoint::class.java)
            .xrayAssetManager()

    private fun getOrCreateProbeEngine(): VelaTunCoreEngine {
        statelessProbeEngine?.let { return it }
        return synchronized(this) {
            statelessProbeEngine ?: VelaTunCoreEngine(
                context = applicationContext,
                assetManager = resolveAssetManager(),
                mtu = VelaVpnService.DEFAULT_TUN_MTU,
                tunAddress = "${VelaVpnService.DEFAULT_TUN_IPV4}/30,${VelaVpnService.DEFAULT_TUN_IPV6}/126",
            ).also { statelessProbeEngine = it }
        }
    }

    override fun createEngine(
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
    ): VpnCoreEngine {
        val mtu = options.getInt(AlwaysOnVpnPolicy.OPT_MTU, VelaVpnService.DEFAULT_TUN_MTU)
        val proxyOnly = options.getBoolean(AlwaysOnVpnPolicy.OPT_PROXY_ONLY, false)
        val isAwg = engineKind == AlwaysOnVpnPolicy.ENGINE_KIND_AMNEZIA_WG ||
            options.getBoolean(AlwaysOnVpnPolicy.OPT_AMNEZIA_WG, false)
        return VelaTunCoreEngine(
            context = applicationContext,
            assetManager = resolveAssetManager(),
            stackMode = options.getString(AlwaysOnVpnPolicy.OPT_VELA_TUN_STACK) ?: "gvisor",
            mtu = mtu,
            tunAddress = options.getString(AlwaysOnVpnPolicy.OPT_TUN_ADDRESS)
                ?: "${VelaVpnService.DEFAULT_TUN_IPV4}/30,${VelaVpnService.DEFAULT_TUN_IPV6}/126",
            blockIpv6 = options.getBoolean(AlwaysOnVpnPolicy.OPT_BLOCK_IPV6, false),
            proxyOnly = proxyOnly,
            amneziaWg = isAwg,
            hostBridge = host,
            onConnectionEventRelay = { net, targetHost, port, outbound ->
                runCatching {
                    host.onConnectionEvent(targetHost, port, net, outbound, "VelaTUN")
                }
            },
        )
    }

    override suspend fun measureDelayStateless(
        configJson: String,
        testUrl: String,
    ): Long = statelessDelaySemaphore.withPermit {
        val engine = activeEngine ?: getOrCreateProbeEngine()
        engine.measureDelay(configJson, testUrl)
    }

    override fun onDestroy() {
        statelessProbeEngine = null
        super.onDestroy()
    }
}
