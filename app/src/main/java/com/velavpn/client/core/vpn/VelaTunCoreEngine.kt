package com.velavpn.client.core.vpn

import android.app.ActivityManager
import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.velavpn.client.core.connections.ConnectionTracker
import com.velavpn.client.core.connections.classifyOutboundTag
import com.velavpn.client.data.prefs.CoreType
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
import velatun.PlatformCallback
import velatun.VelaEngine
import velatun.Velatun
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * In-process direct TUN engine backed by `vela-tun.aar` (Xray-core + sing-tun/gVisor).
 */
class VelaTunCoreEngine(
    private val context: Context,
    private val assetManager: XrayAssetManager,
    private val stackMode: String = "gvisor",
    private val mtu: Int = 1400,
    private val tunAddress: String = "10.0.0.1/30,fdfe:dcba:9876::1/126",
    private val blockIpv6: Boolean = false,
    private val proxyOnly: Boolean = false,
    private val amneziaWg: Boolean = false,
    private val vpnService: VpnService? = null,
    private val hostBridge: IVpnHostBridge? = null,
    private val onConnectionEventRelay: ((network: String, host: String, port: Int, outbound: String) -> Unit)? = null,
) : VpnCoreEngine {

    override val coreType: CoreType = CoreType.XRAY

    @Volatile
    private var engineScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = ReentrantLock()

    private fun ensureScope(): CoroutineScope {
        val current = engineScope
        return if (current.isActive) {
            current
        } else {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).also { engineScope = it }
        }
    }

    private var engine: VelaEngine? = null
    private var loadError: String? = null
    private var statsJob: Job? = null
    @Volatile
    private var resetJob: Job? = null

    private val _statsFlow = MutableStateFlow(CoreTrafficStats())
    override val statsFlow: Flow<CoreTrafficStats> = _statsFlow.asStateFlow()

    private val _logsFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val logsFlow: Flow<String> = _logsFlow.asSharedFlow()

    @Volatile
    private var callbacksForProtect: CoreCallbacks = NoopCoreCallbacks

    private val platformCallback = object : PlatformCallback {
        override fun protect(fd: Int): Boolean {
            if (fd < 0) return false
            val host = hostBridge
            if (host != null) {
                return runCatching {
                    // Use fromFd() (dup), never adoptFd(), so Go keeps ownership of its socket fd.
                    ParcelFileDescriptor.fromFd(fd).use { pfd ->
                        host.protectSocket(pfd)
                    }
                }.onFailure { err ->
                    emitLog("protectSocket IPC warning for fd=$fd: ${err::class.java.simpleName}: ${err.message}")
                }.getOrDefault(false)
            }
            val protectedByService = vpnService?.let { svc ->
                runCatching { svc.protect(fd) }.getOrDefault(false)
            } ?: false
            if (protectedByService) return true
            return runCatching { callbacksForProtect.onProtectSocket(fd) }.getOrDefault(false)
        }

        override fun onLog(level: String?, message: String?) {
            if (message.isNullOrBlank()) return
            emitLog(message, level)
        }

        override fun onConnectionEvent(network: String?, target: String?, outbound: String?) {
            if (target.isNullOrBlank()) return
            val (host, port) = parseTargetHostPort(target)
            if (host.isBlank()) return
            val net = network.orEmpty().ifBlank { "tcp" }
            val relay = onConnectionEventRelay
            if (relay != null) {
                val rawOutbound = outbound?.trim().orEmpty().ifBlank { "UNKNOWN" }
                runCatching { relay.invoke(net, host, port, rawOutbound) }
            } else {
                val (normOut, rawTag) = normalizeConnectionRouting(outbound)
                runCatching {
                    ConnectionTracker.record(
                        host = host,
                        port = port,
                        network = net,
                        outbound = normOut,
                        rawTag = rawTag,
                        core = "VelaTUN",
                    )
                }
            }
        }
    }

    override suspend fun start(
        tunFd: Int,
        configJson: String,
        callbacks: CoreCallbacks,
    ) = withContext(Dispatchers.IO) {
        callbacksForProtect = callbacks
        stopInternal()

        if (amneziaWg) {
            if (proxyOnly || tunFd < 0) {
                callbacks.onError("AmneziaWG работает только в режиме TUN (Proxy Only не поддерживается)")
                return@withContext
            }
            try {
                val core = engineOrThrow()
                val memLimitMb = resolveGoMemoryLimitMb(context)
                core.initEnvForDelay(assetManager.assetDir.absolutePath, memLimitMb)
                core.setCallback(platformCallback)
                core.startAmneziaWG(configJson, tunFd, platformCallback)
                startStatsPolling(core)
                val label = "AmneziaWG · Direct L3"
                emitLog("Started $label (native amneziawg-go)")
                callbacks.onStarted(label)
            } catch (t: Throwable) {
                val reason = "${t::class.java.simpleName}: ${t.message ?: "AmneziaWG start failed"}"
                emitLog("AmneziaWG start error: $reason")
                stopInternal()
                callbacks.onError(reason)
            }
            return@withContext
        }

        if (!proxyOnly && tunFd < 0) {
            callbacks.onError("Invalid TUN fd for Vela TUN")
            return@withContext
        }

        try {
            val core = engineOrThrow()
            val assetDir = runCatching { assetManager.ensureGeoAssetsCopied() }
                .getOrElse { err ->
                    emitLog("Geo asset prep warning: ${err::class.java.simpleName}: ${err.message}")
                    assetManager.assetDir
                }

            // debug.SetMemoryLimit is process-global and governs the entire Go runtime
            // in the :xray process (Xray-core + gVisor + sing-tun).
            val memLimitMb = resolveGoMemoryLimitMb(context)
            core.initRuntime(assetDir.absolutePath, memLimitMb)
            core.setCallback(platformCallback)
            core.setBlockIpv6(blockIpv6)
            if (proxyOnly) {
                core.startProxyOnly(configJson, platformCallback)
            } else {
                core.start(configJson, tunFd, mtu, tunAddress, stackMode, platformCallback)
            }

            startStatsPolling(core)

            val version = runCatching { core.version }.getOrDefault("VelaTUN")
            val modeLabel = if (proxyOnly) "proxy-only" else "stack=$stackMode"
            emitLog("Started $version ($modeLabel)")
            callbacks.onStarted(version)
        } catch (t: Throwable) {
            val reason = "${t::class.java.simpleName}: ${t.message ?: "VelaTUN start failed"}"
            emitLog("VelaTUN start error: $reason")
            stopInternal()
            callbacks.onError(reason)
        }
    }

    override suspend fun stop() {
        stopInternal()
        engineScope.cancel()
    }

    override fun onNetworkChanged() {
        val current = engine ?: return
        // Run off the caller thread (e.g. ConnectivityManager / main) because Go's
        // ResetNetwork acquires lifecycleMu and may re-resolve an AmneziaWG hostname.
        val existing = resetJob
        if (existing != null && existing.isActive) return
        resetJob = ensureScope().launch {
            emitLog("Network changed, resetting VelaTUN stack sockets")
            runCatching { current.resetNetwork() }
                .onFailure { err -> emitLog("ResetNetwork warning: ${err.message}") }
        }
    }

    private suspend fun stopInternal() = withContext(Dispatchers.IO) {
        lifecycleLock.withLock {
            resetJob?.cancel()
            resetJob = null
            statsJob?.cancel()
            statsJob = null
            runCatching { engine?.stop() }
                .onFailure { err ->
                    emitLog("VelaEngine.stop() warning: ${err::class.java.simpleName}: ${err.message}")
                }
            _statsFlow.value = CoreTrafficStats()
        }
    }

    override suspend fun measureDelay(configJson: String, testUrl: String): Long = withContext(Dispatchers.IO) {
        runCatching {
            val core = engineOrThrow()
            val assetDir = runCatching { assetManager.ensureGeoAssetsCopied() }
                .getOrElse { assetManager.assetDir }
            val memLimitMb = resolveGoMemoryLimitMb(context)
            core.initEnvForDelay(assetDir.absolutePath, memLimitMb)
            if (testUrl == AmneziaWgConfigBuilder.PROBE_URL || AmneziaWgConfigBuilder.isAmneziaWgJson(configJson)) {
                core.measureDelayAmneziaWG(configJson, 4500).toLong()
            } else {
                core.measureDelay(configJson, testUrl, 5000).toLong()
            }
        }.onFailure { err ->
            emitLog("measureDelay warning: ${err::class.java.simpleName}: ${err.message}")
        }.getOrDefault(-1L)
    }

    private fun engineOrThrow(): VelaEngine = lifecycleLock.withLock {
        engine?.let { return@withLock it }
        loadError?.let { throw IllegalStateException(it) }

        val created = runCatching {
            Velatun.touch()
            VelaEngine()
        }.recoverCatching {
            System.loadLibrary("velatunjni")
            Velatun.touch()
            VelaEngine()
        }.getOrElse { err ->
            val msg = "libvelatunjni.so unavailable (${err::class.java.simpleName}: ${err.message ?: "unsupported ABI"})"
            loadError = msg
            emitLog(msg)
            throw IllegalStateException(msg, err)
        }

        engine = created
        created
    }

    private fun startStatsPolling(core: VelaEngine) {
        statsJob?.cancel()
        statsJob = ensureScope().launch {
            var lastUp = 0L
            var lastDown = 0L
            while (isActive) {
                delay(1000L)
                val up = runCatching { core.uplinkBytes }.getOrDefault(lastUp)
                val down = runCatching { core.downlinkBytes }.getOrDefault(lastDown)
                val upBps = (up - lastUp).coerceAtLeast(0L)
                val downBps = (down - lastDown).coerceAtLeast(0L)
                lastUp = up
                lastDown = down
                _statsFlow.value = CoreTrafficStats(
                    uplinkBytes = up,
                    downlinkBytes = down,
                    uplinkBps = upBps,
                    downlinkBps = downBps,
                )
            }
        }
    }

    private fun emitLog(message: String, level: String? = null) {
        val line = if (level.isNullOrBlank()) message else "[$level] $message"
        VpnRuntimeState.appendLog(line, LogSource.XRAY)
        if (_logsFlow.subscriptionCount.value > 0) {
            _logsFlow.tryEmit("${LogSource.XRAY.tag} $line")
        }
    }

    companion object {
        const val MIN_GO_MEMORY_LIMIT_MB = 96
        const val MAX_GO_MEMORY_LIMIT_MB = 256
        private const val GIB = 1024L * 1024L * 1024L

        /**
         * Computes the soft memory limit (in MiB, bounded to 96..256 MiB) passed to
         * Go's `debug.SetMemoryLimit`.
         *
         * Note: `debug.SetMemoryLimit` applies to the **entire Go runtime** inside the
         * `:xray` process (Xray-core + gVisor + sing-tun), not just a single connection.
         */
        @JvmStatic
        fun computeGoMemoryLimitMb(memoryClassMb: Int, totalMemBytes: Long): Int {
            val recommended = when {
                (totalMemBytes in 1L..(2L * GIB)) || memoryClassMb in 1..128 -> 96
                (totalMemBytes in 1L..(4L * GIB)) || memoryClassMb in 1..192 -> 128
                (totalMemBytes in 1L..(6L * GIB)) || memoryClassMb in 1..256 -> 192
                totalMemBytes > 6L * GIB || memoryClassMb > 256 -> 256
                else -> 128
            }
            return recommended.coerceIn(MIN_GO_MEMORY_LIMIT_MB, MAX_GO_MEMORY_LIMIT_MB)
        }

        @JvmStatic
        fun resolveGoMemoryLimitMb(context: Context): Int {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return 128
            val memInfo = ActivityManager.MemoryInfo()
            runCatching { am.getMemoryInfo(memInfo) }
            val memClass = runCatching { am.memoryClass }.getOrDefault(0)
            return computeGoMemoryLimitMb(memClass, memInfo.totalMem)
        }

        @JvmStatic
        fun normalizeConnectionRouting(outbound: String?): Pair<String, String> {
            val trimmed = outbound?.trim().orEmpty()
            return if (
                trimmed.isEmpty() ||
                trimmed.equals("tun-in", ignoreCase = true) ||
                trimmed.equals("unknown", ignoreCase = true) ||
                trimmed.equals("Inbound: tun-in", ignoreCase = true)
            ) {
                "UNKNOWN" to "Inbound: tun-in"
            } else {
                classifyOutboundTag(trimmed) to trimmed
            }
        }

        @JvmStatic
        fun probeVersionOrNull(): String? = runCatching {
            Velatun.touch()
            VelaEngine().version
        }.getOrNull()

        @JvmStatic
        fun parseTargetHostPort(target: String): Pair<String, Int> {
            val raw = target.trim()
            if (raw.isEmpty()) return "" to 0
            if (raw.startsWith('[')) {
                val close = raw.indexOf(']')
                if (close > 0) {
                    val host = raw.substring(1, close)
                    val rest = raw.substring(close + 1)
                    val port = if (rest.startsWith(':')) {
                        rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: 0
                    } else {
                        0
                    }
                    return host to port
                }
                return raw to 0
            }
            if (raw.count { it == ':' } > 1) {
                return raw to 0
            }
            val lastColon = raw.lastIndexOf(':')
            if (lastColon > 0 && lastColon < raw.length - 1) {
                val port = raw.substring(lastColon + 1).toIntOrNull()
                if (port != null) {
                    return raw.substring(0, lastColon) to if (port in 1..65535) port else 0
                }
            }
            return raw to 0
        }
    }

    private object NoopCoreCallbacks : CoreCallbacks {
        override fun onStarted(versionInfo: String) = Unit
        override fun onStopped(reason: String?) = Unit
        override fun onError(message: String) = Unit
        override fun onProtectSocket(fd: Int): Boolean = false
    }
}
