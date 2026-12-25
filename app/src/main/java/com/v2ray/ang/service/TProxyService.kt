package com.v2ray.ang.service

import android.content.Context
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VpnRuntimeState
import java.io.File

/**
 * JNI host matching prebuilt libhev-socks5-tunnel.so (JNI_OnLoad binds to com/v2ray/ang/service/TProxyService).
 */
object TProxyService {

    const val DEFAULT_TUN_IPV4 = "10.0.0.1"
    const val DEFAULT_TUN_IPV6 = "fdfe:dcba:9876::1"
    const val DEFAULT_TUN_MTU = 1400

    @Volatile
    private var libraryLoaded = false

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyStartService(configPath: String, fd: Int): Boolean

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyStopService(): Boolean

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyIsRunning(): Boolean

    @JvmStatic
    @Suppress("FunctionName")
    private external fun TProxyGetStats(): LongArray?

    /**
     * Pure YAML emitter for hev-socks5-tunnel. Supports optional IPv6 for dual-stack / IPv6 modes.
     */
    fun buildHevTunnelYaml(
        socksHost: String = "127.0.0.1",
        socksPort: Int = 10808,
        mtu: Int = DEFAULT_TUN_MTU,
        ipv4: String? = DEFAULT_TUN_IPV4,
        ipv6: String? = null,
        username: String? = null,
        password: String? = null,
    ): String = buildString {
        appendLine("tunnel:")
        appendLine("  mtu: $mtu")
        if (!ipv4.isNullOrBlank()) {
            appendLine("  ipv4: $ipv4")
        }
        if (!ipv6.isNullOrBlank()) {
            appendLine("  ipv6: '$ipv6'")
        }
        appendLine("socks5:")
        appendLine("  port: $socksPort")
        appendLine("  address: $socksHost")
        appendLine("  udp: 'udp'")
        if (!username.isNullOrBlank() && !password.isNullOrBlank()) {
            appendLine("  username: '${escapeYamlSingleQuoted(username)}'")
            appendLine("  password: '${escapeYamlSingleQuoted(password)}'")
        }
        appendLine("misc:")
        appendLine("  tcp-read-write-timeout: 300000")
        appendLine("  udp-read-write-timeout: 60000")
        appendLine("  log-level: warn")
    }

    private fun escapeYamlSingleQuoted(value: String): String =
        value.replace("'", "''")

    @Synchronized
    private fun ensureLoaded(): Boolean {
        if (libraryLoaded) return true
        return runCatching {
            System.loadLibrary("hev-socks5-tunnel")
            libraryLoaded = true
            true
        }.onFailure { err ->
            VpnRuntimeState.appendLog("Failed to load libhev-socks5-tunnel.so: ${err.message}", LogSource.TUN2SOCKS)
        }.getOrDefault(false)
    }

    fun start(
        context: Context,
        tunFd: Int,
        socksHost: String = "127.0.0.1",
        socksPort: Int = 10808,
        mtu: Int = DEFAULT_TUN_MTU,
        ipv4: String? = DEFAULT_TUN_IPV4,
        ipv6: String? = null,
        username: String? = null,
        password: String? = null,
    ): Boolean {
        if (!ensureLoaded()) return false
        val yaml = buildHevTunnelYaml(
            socksHost = socksHost,
            socksPort = socksPort,
            mtu = mtu,
            ipv4 = ipv4,
            ipv6 = ipv6,
            username = username,
            password = password,
        )
        val cfgFile = File(context.filesDir, "hev-socks5-tunnel.yaml").apply {
            writeText(yaml, Charsets.UTF_8)
        }
        val authLabel = if (!username.isNullOrBlank() && !password.isNullOrBlank()) "auth=on" else "auth=off"
        VpnRuntimeState.appendLog(
            "Starting hev-socks5-tunnel (fd=$tunFd, ipv4=${ipv4 ?: "none"}, ipv6=${ipv6 ?: "none"}, mtu=$mtu -> $socksHost:$socksPort, $authLabel)",
            LogSource.TUN2SOCKS,
        )
        return runCatching {
            TProxyStartService(cfgFile.absolutePath, tunFd)
        }.onFailure { err ->
            VpnRuntimeState.appendLog("TProxyStartService failed: ${err.message}", LogSource.TUN2SOCKS)
        }.getOrDefault(false)
    }

    fun stop() {
        if (!libraryLoaded) return
        runCatching {
            if (TProxyIsRunning()) {
                TProxyStopService()
                VpnRuntimeState.appendLog("Stopped hev-socks5-tunnel", LogSource.TUN2SOCKS)
            }
        }.onFailure { err ->
            VpnRuntimeState.appendLog("TProxyStopService warning: ${err.message}", LogSource.TUN2SOCKS)
        }
    }

    fun getStatsOrNull(): Pair<Long, Long>? {
        if (!libraryLoaded) return null
        return runCatching {
            val arr = TProxyGetStats() ?: return null
            // hev-socks5-tunnel stats array: [tx_packets, tx_bytes, rx_packets, rx_bytes]
            if (arr.size >= 4) arr[1] to arr[3] else null
        }.getOrNull()
    }
}
