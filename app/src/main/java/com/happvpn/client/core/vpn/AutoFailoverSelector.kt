package com.happvpn.client.core.vpn

import com.happvpn.client.data.prefs.TunnelMode
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Chooses the best candidate node, tracks probe failures and keeps
 * failed nodes on cooldown so we do not flap back to a broken server.
 */
class AutoFailoverSelector(
    val cooldownDurationMs: Long = 10 * 60_000L,
    val failureThreshold: Int = 2
) {

    data class CandidateNode(
        val id: Long,
        val name: String,
        val latencyMs: Int?,
        val sortOrder: Int
    )

    private val cooldownUntilMs: MutableMap<Long, Long> = mutableMapOf()
    private var consecutiveFailures: Int = 0

    /** Number of consecutive probe failures currently recorded. */
    @get:Synchronized
    val failures: Int get() = consecutiveFailures

    /** Snapshot of active cooldowns (read-only), useful for diagnostics/tests. */
    @get:Synchronized
    val activeCooldowns: Map<Long, Long>
        get() = cooldownUntilMs.toMap()

    /**
     * Best node that is not currently in cooldown.
     * Positive latency wins (ascending), then unknown latency, then non-positive latency.
     */
    @Synchronized
    fun pickBestInitial(
        candidates: List<CandidateNode>,
        nowMs: Long = System.currentTimeMillis()
    ): CandidateNode? {
        if (candidates.isEmpty()) return null
        return candidates
            .filterNot { isInCooldown(it.id, nowMs) }
            .minWithOrNull(comparator)
    }

    /**
     * @return true when the device should fail over to another node.
     */
    @Synchronized
    fun recordProbeResult(probeSucceeded: Boolean, hasDeviceInternet: Boolean): Boolean {
        if (probeSucceeded) {
            consecutiveFailures = 0
            return false
        }
        if (!hasDeviceInternet) {
            // Device itself lost Wi-Fi/cellular: not the server's fault.
            return false
        }
        consecutiveFailures++
        return consecutiveFailures >= failureThreshold
    }

    /**
     * Puts the failed node on cooldown, resets the failure counter and
     * returns the next usable node (excluding the failed one).
     */
    @Synchronized
    fun markFailedAndPickNext(
        failedNodeId: Long?,
        candidates: List<CandidateNode>,
        nowMs: Long = System.currentTimeMillis()
    ): CandidateNode? {
        if (failedNodeId != null) {
            cooldownUntilMs[failedNodeId] = nowMs + cooldownDurationMs
        }
        consecutiveFailures = 0

        val pool = candidates.filterNot { it.id == failedNodeId }
        val available = pool.filterNot { isInCooldown(it.id, nowMs) }
        if (available.isNotEmpty()) return available.minWithOrNull(comparator)

        // Everything is cooled down: drop expired entries; if still empty, clear all.
        cooldownUntilMs.entries.removeIf { it.value <= nowMs }
        val secondTry = pool.filterNot { isInCooldown(it.id, nowMs) }
        if (secondTry.isNotEmpty()) return secondTry.minWithOrNull(comparator)

        cooldownUntilMs.clear()
        return pool.minWithOrNull(comparator)
    }

    @Synchronized
    fun isInCooldown(nodeId: Long, nowMs: Long = System.currentTimeMillis()): Boolean =
        (cooldownUntilMs[nodeId] ?: 0L) > nowMs

    @Synchronized
    fun exportCooldowns(nowMs: Long = System.currentTimeMillis()): Map<Long, Long> =
        cooldownUntilMs.filterValues { it > nowMs }.toMap()

    @Synchronized
    fun importCooldowns(cooldowns: Map<Long, Long>, nowMs: Long = System.currentTimeMillis()) {
        cooldownUntilMs.clear()
        cooldowns.forEach { (id, untilMs) ->
            if (untilMs > nowMs) cooldownUntilMs[id] = untilMs
        }
        consecutiveFailures = 0
    }

    @Synchronized
    fun resetAll() {
        cooldownUntilMs.clear()
        consecutiveFailures = 0
    }

    private val comparator = Comparator<CandidateNode> { a, b ->
        val cmp = latencyRank(a.latencyMs).compareTo(latencyRank(b.latencyMs))
        if (cmp != 0) cmp else a.sortOrder.compareTo(b.sortOrder)
    }

    private fun latencyRank(latencyMs: Int?): Int = when {
        latencyMs == null -> Int.MAX_VALUE - 1
        latencyMs > 0 -> latencyMs
        else -> Int.MAX_VALUE
    }
}

/**
 * Pure helper deciding whether subscription/database updates should go
 * through the local VPN proxy ("Обновлять подписки и базы через VPN").
 */
object VpnProxyClientFactory {

    const val SOCKS_PORT = 10808
    const val HTTP_PORT = 10809

    /** Loopback HTTP CONNECT proxy (remote DNS inside VPN core). */
    fun resolveHttpProxy(
        isVpnConnected: Boolean,
        updateViaVpnEnabled: Boolean,
        httpPort: Int = HTTP_PORT,
    ): Proxy? = if (isVpnConnected && updateViaVpnEnabled) {
        Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", httpPort))
    } else null

    /** Loopback SOCKS5 proxy fallback. */
    fun resolveSocksProxy(
        isVpnConnected: Boolean,
        updateViaVpnEnabled: Boolean,
        socksPort: Int = SOCKS_PORT,
    ): Proxy? = if (isVpnConnected && updateViaVpnEnabled) {
        Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
    } else null

    /** Ordered candidates: HTTP 10809 first, then SOCKS5 10808 as fallback. */
    fun resolveProxyCandidates(
        isVpnConnected: Boolean,
        updateViaVpnEnabled: Boolean,
        socksPort: Int = SOCKS_PORT,
        httpPort: Int = HTTP_PORT,
        tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
    ): List<Proxy> {
        if (!isVpnConnected || !updateViaVpnEnabled) return emptyList()
        // Both PROXY_ONLY and TUN modes expose loopback HTTP (10809) and SOCKS5 (10808);
        // prefer HTTP CONNECT (remote DNS inside core) with SOCKS5 fallback.
        return when (tunnelMode) {
            TunnelMode.PROXY_ONLY,
            TunnelMode.TUN_ONLY,
            TunnelMode.TUN_AND_PROXY -> listOfNotNull(
                resolveHttpProxy(true, true, httpPort),
                resolveSocksProxy(true, true, socksPort),
            )
        }
    }

    fun resolveProxy(
        isVpnConnected: Boolean,
        updateViaVpnEnabled: Boolean,
        tunnelMode: TunnelMode,
        socksPort: Int = SOCKS_PORT,
        httpPort: Int = HTTP_PORT,
    ): Proxy? = resolveProxyCandidates(
        isVpnConnected = isVpnConnected,
        updateViaVpnEnabled = updateViaVpnEnabled,
        socksPort = socksPort,
        httpPort = httpPort,
        tunnelMode = tunnelMode,
    ).firstOrNull()

    fun selectClient(
        baseClient: okhttp3.OkHttpClient,
        isVpnConnected: Boolean,
        updateViaVpnEnabled: Boolean,
        tunnelMode: TunnelMode,
        socksPort: Int = SOCKS_PORT,
        httpPort: Int = HTTP_PORT,
    ): okhttp3.OkHttpClient {
        val proxy = resolveProxy(
            isVpnConnected = isVpnConnected,
            updateViaVpnEnabled = updateViaVpnEnabled,
            tunnelMode = tunnelMode,
            socksPort = socksPort,
            httpPort = httpPort
        ) ?: return baseClient
        return baseClient.newBuilder().proxy(proxy).build()
    }
}