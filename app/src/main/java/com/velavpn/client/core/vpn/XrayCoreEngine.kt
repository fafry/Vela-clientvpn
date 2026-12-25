package com.velavpn.client.core.vpn

import android.content.Context
import android.os.ParcelFileDescriptor
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.IpType
import com.v2ray.ang.service.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

class XrayCoreEngine(
    private val context: Context,
    private val assetManager: XrayAssetManager,
    private val socksPort: Int = 10808,
    private val mtu: Int = TProxyService.DEFAULT_TUN_MTU,
    private val proxyOnly: Boolean = false,
    private val ipType: IpType = IpType.IPV4,
    private val socksUsername: String? = null,
    private val socksPassword: String? = null,
    private val hostBridge: IVpnHostBridge? = null,
) : VpnCoreEngine {

    /**
     * Protects an outbound socket fd via [IVpnHostBridge] using [ParcelFileDescriptor.fromFd]
     * (duplicating the fd so Go/native code retains ownership of its original socket).
     */
    fun protectSocket(fd: Int): Boolean {
        if (fd < 0) return false
        val host = hostBridge ?: return false
        return runCatching {
            ParcelFileDescriptor.fromFd(fd).use { pfd ->
                host.protectSocket(pfd)
            }
        }.onFailure { err ->
            emitLog("protectSocket IPC warning for fd=$fd: ${err::class.java.simpleName}: ${err.message}")
        }.getOrDefault(false)
    }

    override val coreType: CoreType = CoreType.XRAY

    @Volatile
    private var engineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _statsFlow = MutableStateFlow(CoreTrafficStats())

    private fun ensureScope(): CoroutineScope {
        val current = engineScope
        return if (current.isActive) {
            current
        } else {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).also { engineScope = it }
        }
    }
    override val statsFlow: Flow<CoreTrafficStats> = _statsFlow.asStateFlow()

    private val _logsFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val logsFlow: Flow<String> = _logsFlow.asSharedFlow()

    @Volatile
    private var controller: CoreController? = null
    private var statsJob: Job? = null

    init {
        runCatching { System.loadLibrary("gojni") }.onFailure { err ->
            emitLog("System.loadLibrary(\"gojni\") warning: ${err::class.java.simpleName}: ${err.message}")
        }
    }

    override suspend fun start(
        tunFd: Int,
        configJson: String,
        callbacks: CoreCallbacks,
    ) = withContext(Dispatchers.IO) {
        stop()

        if (!proxyOnly && tunFd < 0) {
            callbacks.onError("Invalid TUN fd for Xray + hev-socks5-tunnel")
            return@withContext
        }

        try {
            val hasGeo = assetManager.hasGeoAssets()
            val assetDir = assetManager.assetDir
            if (!hasGeo) {
                emitLog("geoip.dat / geosite.dat missing; sanitizing geo rules in config")
            }

            Libv2ray.initCoreEnv(assetDir.absolutePath, "")

            val handler = object : CoreCallbackHandler {
                override fun startup(): Long = 0L

                override fun shutdown(): Long {
                    callbacks.onStopped("Xray core shut down")
                    return 0L
                }

                override fun onEmitStatus(status: Long, msg: String): Long {
                    if (msg.isNotBlank()) emitLog(msg)
                    return 0L
                }
            }

            val ctrl = Libv2ray.newCoreController(handler)
            // Step 1 of lifecycle: Start Xray with local SOCKS5 inbound (127.0.0.1:10808)
            ctrl.startLoop(configJson, 0)
            controller = ctrl

            // Step 2 of lifecycle: Start hev-socks5-tunnel over tunFd unless running Proxy-only mode.
            if (!proxyOnly && tunFd >= 0) {
                val ipv4 = if (ipType == IpType.IPV4 || ipType == IpType.IPV4_IPV6) TProxyService.DEFAULT_TUN_IPV4 else null
                // Pass dummy IPv6 even in IPV4 mode so trapped ::/0 packets reach Xray's ::/0 -> block rule cleanly.
                val ipv6 = TProxyService.DEFAULT_TUN_IPV6
                val tunStarted = TProxyService.start(
                    context = context,
                    tunFd = tunFd,
                    socksHost = "127.0.0.1",
                    socksPort = socksPort,
                    mtu = mtu,
                    ipv4 = ipv4,
                    ipv6 = ipv6,
                    username = socksUsername,
                    password = socksPassword,
                )
                if (!tunStarted) {
                    throw IllegalStateException("Failed to start hev-socks5-tunnel (check libhev-socks5-tunnel.so)")
                }
            } else {
                emitLog("Proxy-only mode active (SOCKS5 127.0.0.1:$socksPort, no TUN)")
            }

            startStatsPolling(ctrl)
            val version = runCatching { Libv2ray.checkVersionX() }.getOrDefault("Xray-core")
            emitLog("Started $version")
            callbacks.onStarted(version)
        } catch (t: Throwable) {
            emitLog("Xray start error: ${t::class.java.simpleName}: ${t.message}")
            stop()
            callbacks.onError(t.message ?: "${t::class.java.simpleName}: Xray start failed")
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        statsJob?.cancel()
        statsJob = null

        // Strict shutdown order: 1) stop hev-socks5-tunnel -> 2) stop Xray
        runCatching { TProxyService.stop() }
        runCatching { controller?.stopLoop() }
        controller = null
        _statsFlow.value = CoreTrafficStats()
        engineScope.cancel()
    }

    override suspend fun measureDelay(configJson: String, testUrl: String): Long = withContext(Dispatchers.IO) {
        runCatching {
            val assetDir = assetManager.ensureGeoAssetsCopied()
            Libv2ray.initCoreEnv(assetDir.absolutePath, "")
            Libv2ray.measureOutboundDelay(configJson, testUrl)
        }.onFailure { err ->
            emitLog("measureOutboundDelay error: ${err::class.java.simpleName}: ${err.message}")
        }.getOrDefault(-1L)
    }

    private fun startStatsPolling(ctrl: CoreController) {
        statsJob?.cancel()
        statsJob = ensureScope().launch {
            var totalUp = 0L
            var totalDown = 0L
            var lastTProxyUp = 0L
            var lastTProxyDown = 0L
            var useXrayStats = true
            var emptyXrayTicks = 0
            while (isActive && controller != null && ctrl.isRunning) {
                delay(1000L)
                val upBps: Long
                val downBps: Long
                if (useXrayStats) {
                    // queryAllOutboundTrafficStats() resets counters on read -> values equal per-second delta bytes
                    val raw = runCatching { ctrl.queryAllOutboundTrafficStats() }.getOrDefault("")
                    val (deltaUp, deltaDown) = parseXrayStats(raw)
                    if (deltaUp > 0L || deltaDown > 0L) {
                        emptyXrayTicks = 0
                        totalUp += deltaUp
                        totalDown += deltaDown
                        upBps = deltaUp
                        downBps = deltaDown
                        // Keep TProxy baseline synchronized so any future switch never produces a spike.
                        if (!proxyOnly) {
                            runCatching { TProxyService.getStatsOrNull() }.getOrNull()?.let {
                                lastTProxyUp = it.first
                                lastTProxyDown = it.second
                            }
                        }
                    } else {
                        emptyXrayTicks++
                        // Switch to TProxy counters only when Xray stats API appears unavailable/empty for 3+ ticks
                        // and TProxy actually reports traffic advancing.
                        val tStats = if (!proxyOnly) runCatching { TProxyService.getStatsOrNull() }.getOrNull() else null
                        if (tStats != null && emptyXrayTicks >= 3 && (tStats.first > lastTProxyUp || tStats.second > lastTProxyDown)) {
                            useXrayStats = false
                            val tUpDelta = (tStats.first - lastTProxyUp).coerceAtLeast(0L)
                            val tDownDelta = (tStats.second - lastTProxyDown).coerceAtLeast(0L)
                            lastTProxyUp = tStats.first
                            lastTProxyDown = tStats.second
                            totalUp += tUpDelta
                            totalDown += tDownDelta
                            upBps = tUpDelta
                            downBps = tDownDelta
                        } else {
                            upBps = 0L
                            downBps = 0L
                        }
                    }
                } else {
                    val tStats = if (!proxyOnly) runCatching { TProxyService.getStatsOrNull() }.getOrNull() else null
                    if (tStats != null) {
                        val tUpDelta = (tStats.first - lastTProxyUp).coerceAtLeast(0L)
                        val tDownDelta = (tStats.second - lastTProxyDown).coerceAtLeast(0L)
                        lastTProxyUp = tStats.first
                        lastTProxyDown = tStats.second
                        totalUp += tUpDelta
                        totalDown += tDownDelta
                        upBps = tUpDelta
                        downBps = tDownDelta
                    } else {
                        upBps = 0L
                        downBps = 0L
                    }
                }
                _statsFlow.value = CoreTrafficStats(
                    uplinkBytes = totalUp,
                    downlinkBytes = totalDown,
                    uplinkBps = upBps,
                    downlinkBps = downBps,
                )
            }
        }
    }

    private fun parseXrayStats(raw: String): Pair<Long, Long> {
        if (raw.isBlank()) return 0L to 0L
        var up = 0L
        var down = 0L
        for (entry in raw.split(';')) {
            if (entry.isBlank()) continue
            val parts = entry.split(',')
            if (parts.size < 3) continue
            val tag = parts[0]
            if (tag == "direct" || tag == "block") continue
            val direction = parts[1]
            val value = parts[2].toLongOrNull() ?: continue
            if (direction == "uplink") up += value
            else if (direction == "downlink") down += value
        }
        return up to down
    }

    private fun emitLog(msg: String) {
        VpnRuntimeState.appendLog(msg, LogSource.XRAY)
        _logsFlow.tryEmit("${LogSource.XRAY.tag} $msg")
    }
}
