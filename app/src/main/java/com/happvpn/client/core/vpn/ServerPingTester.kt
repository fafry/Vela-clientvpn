package com.happvpn.client.core.vpn

import com.happvpn.client.core.subscription.ProxyOutboundSpec
import com.happvpn.client.core.subscription.ProxyProtocol
import com.happvpn.client.data.db.ServerNodeEntity
import com.happvpn.client.data.prefs.PingMode
import com.happvpn.client.data.prefs.ServerSortMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.Libv2ray
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton

object ServerNodeListFilter {

    fun filterAndSort(
        nodes: List<ServerNodeEntity>,
        sortMode: ServerSortMode,
        hideUnreachable: Boolean,
    ): List<ServerNodeEntity> {
        val visible = if (hideUnreachable) {
            nodes.filter { it.latencyMs == null || it.latencyMs > 0 }
        } else {
            nodes
        }
        return when (sortMode) {
            ServerSortMode.SUBSCRIPTION_ORDER -> visible.sortedBy { it.sortOrder }
            ServerSortMode.BY_PING -> visible.sortedWith(
                compareBy<ServerNodeEntity>(
                    { node ->
                        val ms = node.latencyMs
                        when {
                            ms != null && ms > 0 -> 0
                            ms == null -> 1
                            else -> 2
                        }
                    },
                    { node ->
                        val ms = node.latencyMs
                        if (ms != null && ms > 0) ms else Int.MAX_VALUE
                    },
                    { it.sortOrder },
                )
            )
        }
    }
}

@Singleton
class ServerPingTester @Inject constructor(
    private val xrayAssetManager: XrayAssetManager,
) {
    suspend fun measureNodeDelayMs(
        spec: ProxyOutboundSpec,
        mode: PingMode,
        rawFormat: String? = null,
        testUrl: String = DEFAULT_TEST_URL,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): Int? = withContext(Dispatchers.IO) {
        if (!isStatelessPingSupported(spec)) {
            // Hysteria 2 runs over UDP/QUIC; TCP connect always fails (-1) and falsely marks working nodes unreachable.
            VpnRuntimeState.appendLog(
                "Ping skipped for ${spec.name}: Hysteria 2 uses UDP/QUIC (status remains unknown)",
                LogSource.SING_BOX,
            )
            return@withContext null
        }
        when (mode) {
            PingMode.TCP -> tcpPingMs(spec.host, spec.port, timeoutMs)
            PingMode.URL_TEST -> {
                val isSingBoxOnly = spec.protocol == ProxyProtocol.RAW_SINGBOX ||
                    rawFormat.equals("SING_BOX", ignoreCase = true)
                if (isSingBoxOnly) {
                    // libbox 2.1.6 exposes urlTest only for a running CommandServer group, not stateless configs.
                    VpnRuntimeState.appendLog(
                        "Real-Delay fallback to TCP for sing-box node ${spec.name} (${spec.host}:${spec.port})",
                        LogSource.SING_BOX,
                    )
                    tcpPingMs(spec.host, spec.port, timeoutMs)
                } else {
                    measureXrayOutboundDelay(spec, testUrl, timeoutMs)
                }
            }
        }
    }

    suspend fun measureLatencyMs(
        host: String,
        port: Int,
        mode: PingMode,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): Int? = withContext(Dispatchers.IO) {
        tcpPingMs(host, port, timeoutMs)
    }

    private suspend fun measureXrayOutboundDelay(
        spec: ProxyOutboundSpec,
        testUrl: String,
        timeoutMs: Int,
    ): Int? {
        val hasGeo = runCatching { xrayAssetManager.hasGeoAssets() }.getOrDefault(false)
        val configJson = runCatching {
            XrayConfigBuilder.buildXrayConfigJson(
                spec = spec,
                options = XrayBuildOptions(
                    enableHttpInbound = false,
                    geoFilesAvailable = hasGeo,
                ),
            )
        }.getOrNull() ?: return null

        val result = withTimeoutOrNull(timeoutMs.toLong()) {
            try {
                System.loadLibrary("gojni")
                val assetDir = xrayAssetManager.ensureGeoAssetsCopied()
                Libv2ray.initCoreEnv(assetDir.absolutePath, "")
                val delayMs = Libv2ray.measureOutboundDelay(configJson, testUrl)
                if (delayMs > 0L) delayMs.toInt() else null
            } catch (t: Throwable) {
                VpnRuntimeState.appendLog(
                    "Real-Delay failed for ${spec.name}: ${t::class.java.simpleName}: ${t.message}",
                    LogSource.XRAY,
                )
                null
            }
        }
        return result
    }

    private fun tcpPingMs(host: String, port: Int, timeoutMs: Int): Int? {
        if (host.isBlank() || port <= 0) return null
        val startNs = System.nanoTime()
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
        const val DEFAULT_TIMEOUT_MS = 4000

        fun isStatelessPingSupported(spec: ProxyOutboundSpec): Boolean =
            spec.protocol != ProxyProtocol.HYSTERIA2
    }
}
