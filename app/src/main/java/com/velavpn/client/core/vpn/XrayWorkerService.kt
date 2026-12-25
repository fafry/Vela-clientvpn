package com.velavpn.client.core.vpn

import android.os.Bundle
import com.v2ray.ang.service.TProxyService
import com.velavpn.client.data.prefs.IpType
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.sync.withLock

/**
 * Isolated `:xray` worker process hosting Xray-core (`libvelatunjni.so` or `libgojni.so`
 * + `libhev-socks5-tunnel.so`). NEVER loads `libbox.so`.
 */
class XrayWorkerService : BaseVpnWorkerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface XrayWorkerEntryPoint {
        fun xrayAssetManager(): XrayAssetManager
    }

    private fun resolveAssetManager(): XrayAssetManager =
        EntryPointAccessors.fromApplication(applicationContext, XrayWorkerEntryPoint::class.java)
            .xrayAssetManager()

    override fun createEngine(
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
    ): VpnCoreEngine {
        val mtu = options.getInt(AlwaysOnVpnPolicy.OPT_MTU, TProxyService.DEFAULT_TUN_MTU)
        return if (engineKind == AlwaysOnVpnPolicy.ENGINE_KIND_VELA_TUN) {
            VelaTunCoreEngine(
                context = applicationContext,
                assetManager = resolveAssetManager(),
                stackMode = options.getString(AlwaysOnVpnPolicy.OPT_VELA_TUN_STACK) ?: "gvisor",
                mtu = mtu,
                tunAddress = options.getString(AlwaysOnVpnPolicy.OPT_TUN_ADDRESS)
                    ?: "${TProxyService.DEFAULT_TUN_IPV4}/30,fdfe:dcba:9876::1/126",
                blockIpv6 = options.getBoolean(AlwaysOnVpnPolicy.OPT_BLOCK_IPV6, false),
                hostBridge = host,
                onConnectionEventRelay = { net, targetHost, port, outbound ->
                    runCatching {
                        host.onConnectionEvent(targetHost, port, net, outbound, "VelaTUN")
                    }
                },
            )
        } else {
            val ipType = runCatching {
                IpType.valueOf(options.getString(AlwaysOnVpnPolicy.OPT_IP_TYPE) ?: IpType.IPV4.name)
            }.getOrDefault(IpType.IPV4)
            XrayCoreEngine(
                context = applicationContext,
                assetManager = resolveAssetManager(),
                socksPort = options.getInt(AlwaysOnVpnPolicy.OPT_SOCKS_PORT, 10808),
                mtu = mtu,
                proxyOnly = options.getBoolean(AlwaysOnVpnPolicy.OPT_PROXY_ONLY, false),
                ipType = ipType,
                socksUsername = options.getString(AlwaysOnVpnPolicy.OPT_SOCKS_USERNAME),
                socksPassword = options.getString(AlwaysOnVpnPolicy.OPT_SOCKS_PASSWORD),
                hostBridge = host,
            )
        }
    }

    override suspend fun launchEngine(
        myGen: Long,
        configJson: String,
        tunFd: Int,
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
        callbacks: CoreCallbacks,
    ) {
        if (engineKind != AlwaysOnVpnPolicy.ENGINE_KIND_VELA_TUN) {
            super.launchEngine(myGen, configJson, tunFd, engineKind, options, host, callbacks)
            return
        }

        val velaEngine = createEngine(AlwaysOnVpnPolicy.ENGINE_KIND_VELA_TUN, options, host)
        val stored = lifecycleMutex.withLock {
            if (myGen != generation.get()) false else {
                activeEngine = velaEngine
                true
            }
        }
        if (!stored) return
        attachStatsCollector(velaEngine, host)

        var started = false
        var startFailure: String? = null
        val guardCallbacks = object : CoreCallbacks {
            override fun onStarted(versionInfo: String) {
                started = true
                callbacks.onStarted(versionInfo)
            }

            override fun onStopped(reason: String?) {
                callbacks.onStopped(reason)
            }

            override fun onError(message: String) {
                if (!started) {
                    startFailure = message
                } else {
                    callbacks.onError(message)
                }
            }

            override fun onProtectSocket(fd: Int): Boolean = callbacks.onProtectSocket(fd)
        }

        velaEngine.start(tunFd = tunFd, configJson = configJson, callbacks = guardCallbacks)
        if (started || myGen != generation.get()) return

        val reason = startFailure ?: "VelaTUN failed to start"
        runCatching {
            host.onEngineLog("[app] Vela TUN fallback triggered ($reason); switching to hev-socks5-tunnel")
        }
        cancelStatsCollector()
        runCatching { velaEngine.stop() }
        if (myGen != generation.get()) return

        val socksPort = options.getInt(AlwaysOnVpnPolicy.OPT_SOCKS_PORT, 0)
        val socksUser = options.getString(AlwaysOnVpnPolicy.OPT_SOCKS_USERNAME)
        val socksPass = options.getString(AlwaysOnVpnPolicy.OPT_SOCKS_PASSWORD)
        val baseProxyCfg = if (socksPort in 1024..65535 && !socksUser.isNullOrBlank() && !socksPass.isNullOrBlank()) {
            LocalProxyConfig(
                enabled = true,
                shareMode = false,
                socksPort = socksPort,
                httpPort = 0,
                username = socksUser,
                password = socksPass,
            )
        } else {
            LocalProxySession.DISABLED
        }
        val fallbackProxyCfg = LocalProxySession.ensureSocksForFallback(baseProxyCfg)
        val fallbackConfig = XrayConfigBuilder.ensureSocksInboundForFallback(
            configJson = configJson,
            socksPort = fallbackProxyCfg.socksPort,
            socksUsername = fallbackProxyCfg.username,
            socksPassword = fallbackProxyCfg.password,
        )
        val fallbackOptions = Bundle(options).apply {
            putInt(AlwaysOnVpnPolicy.OPT_SOCKS_PORT, fallbackProxyCfg.socksPort)
            putString(AlwaysOnVpnPolicy.OPT_SOCKS_USERNAME, fallbackProxyCfg.username)
            putString(AlwaysOnVpnPolicy.OPT_SOCKS_PASSWORD, fallbackProxyCfg.password)
        }
        val fallbackEngine = createEngine(AlwaysOnVpnPolicy.ENGINE_KIND_XRAY_HEV, fallbackOptions, host)
        val storedFallback = lifecycleMutex.withLock {
            if (myGen != generation.get()) false else {
                activeEngine = fallbackEngine
                true
            }
        }
        if (!storedFallback) return
        attachStatsCollector(fallbackEngine, host)
        fallbackEngine.start(tunFd = tunFd, configJson = fallbackConfig, callbacks = callbacks)
    }
}
