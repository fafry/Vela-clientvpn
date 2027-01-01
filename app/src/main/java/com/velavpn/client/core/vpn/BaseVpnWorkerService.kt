package com.velavpn.client.core.vpn

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstract base bound service hosting a single isolated Go VPN runtime
 * (`:xray` or `:singbox`) without holding BIND_VPN_SERVICE.
 */
abstract class BaseVpnWorkerService : Service() {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val msg = throwable.message ?: throwable::class.java.simpleName
        notifyHostError("Worker crash prevented: $msg")
    }

    protected val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    protected val lifecycleMutex = Mutex()
    protected val generation = AtomicLong(0L)

    @Volatile protected var activeHost: IVpnHostBridge? = null
    @Volatile protected var activeEngine: VpnCoreEngine? = null
    private data class PendingTun(val gen: Long, val pfd: ParcelFileDescriptor?)

    @Volatile protected var workerTunPfd: ParcelFileDescriptor? = null
    private val pendingTunPfd = AtomicReference<PendingTun?>()
    @Volatile private var lastStats: CoreTrafficStats = CoreTrafficStats()
    private var startJob: Job? = null
    private var statsJob: Job? = null

    protected abstract fun createEngine(
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
    ): VpnCoreEngine

    protected open suspend fun launchEngine(
        myGen: Long,
        configJson: String,
        tunFd: Int,
        engineKind: String,
        options: Bundle,
        host: IVpnHostBridge,
        callbacks: CoreCallbacks,
    ) {
        val engine = createEngine(engineKind, options, host)
        val stored = lifecycleMutex.withLock {
            if (myGen != generation.get()) false else {
                activeEngine = engine
                true
            }
        }
        if (!stored) return
        attachStatsCollector(engine, host)
        engine.start(tunFd = tunFd, configJson = configJson, callbacks = callbacks)
    }

    protected open suspend fun measureDelayStateless(
        configJson: String,
        testUrl: String,
    ): Long = -1L

    private val binder = object : IVpnEngineWorker.Stub() {
        override fun startEngine(
            configJson: String?,
            tunFdOrNull: ParcelFileDescriptor?,
            engineKind: String?,
            options: Bundle?,
            host: IVpnHostBridge?,
        ) {
            if (host == null) {
                runCatching { tunFdOrNull?.close() }
                return
            }
            val safeOptions = options ?: Bundle()
            val safeKind = engineKind.orEmpty()
            val resolvedConfig = configJson?.takeIf { it.isNotBlank() }
                ?: VpnIpcPayloadStore.readAndDelete(
                    filesDir,
                    safeOptions.getString(AlwaysOnVpnPolicy.OPT_CONFIG_FILE),
                ).orEmpty()

            activeHost = host
            val myGen = generation.incrementAndGet()
            // Replace and close any previously queued PFD synchronously so rapid restarts never leak FDs.
            pendingTunPfd.getAndSet(PendingTun(myGen, tunFdOrNull))?.pfd?.let { prev ->
                runCatching { prev.close() }
            }
            startJob?.cancel()
            startJob = workerScope.launch {
                try {
                    // Claim ONLY the FD tagged with myGen so an older cancelled coroutine can never steal a newer FD.
                    var claimedTun: ParcelFileDescriptor? = null
                    while (true) {
                        val cur = pendingTunPfd.get() ?: break
                        if (cur.gen != myGen) break
                        if (pendingTunPfd.compareAndSet(cur, null)) {
                            claimedTun = cur.pfd
                            break
                        }
                    }
                    if (myGen != generation.get()) {
                        runCatching { claimedTun?.close() }
                        return@launch
                    }
                    if (resolvedConfig.isBlank()) {
                        runCatching { claimedTun?.close() }
                        notifyHostError("Empty VPN configuration in worker")
                        return@launch
                    }

                    lifecycleMutex.withLock {
                        if (myGen != generation.get()) {
                            runCatching { claimedTun?.close() }
                            return@launch
                        }
                        stopEngineAndCloseTunLocked()
                        workerTunPfd = claimedTun
                    }

                    val tunFd = workerTunPfd?.fd ?: -1
                    val callbacks = buildCallbacks(myGen, host)
                    launchEngine(
                        myGen = myGen,
                        configJson = resolvedConfig,
                        tunFd = tunFd,
                        engineKind = safeKind,
                        options = safeOptions,
                        host = host,
                        callbacks = callbacks,
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (myGen == generation.get()) {
                        val msg = t.message ?: t::class.java.simpleName
                        notifyHostError(msg)
                    }
                }
            }
        }

        override fun stopEngine() {
            val myGen = generation.incrementAndGet()
            pendingTunPfd.getAndSet(null)?.pfd?.let { prev ->
                runCatching { prev.close() }
            }
            startJob?.cancel()
            runBlocking {
                withTimeoutOrNull(2_500L) {
                    lifecycleMutex.withLock {
                        if (myGen == generation.get()) {
                            stopEngineAndCloseTunLocked()
                        }
                    }
                }
            }
        }

        override fun resetNetwork() {
            workerScope.launch {
                runCatching { activeEngine?.onNetworkChanged() }
            }
        }

        override fun queryStats() {
            val host = activeHost ?: return
            val s = lastStats
            runCatching {
                host.onTrafficStats(s.uplinkBytes, s.downlinkBytes, s.uplinkBps, s.downlinkBps)
            }
        }

        override fun measureDelay(configJson: String?, testUrl: String?): Long {
            val cfg = configJson?.takeIf { it.isNotBlank() } ?: return -1L
            val url = testUrl?.takeIf { it.isNotBlank() } ?: "https://www.gstatic.com/generate_204"
            val engine = activeEngine
            return runBlocking {
                withTimeoutOrNull(5_500L) {
                    withContext(Dispatchers.IO) {
                        try {
                            if (engine != null) {
                                engine.measureDelay(cfg, url)
                            } else {
                                measureDelayStateless(cfg, url)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            -1L
                        }
                    }
                } ?: -1L
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        VpnRuntimeState.logRelay = { line ->
            val host = activeHost
            if (host != null) {
                runCatching { host.onEngineLog(line) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        workerScope.launch {
            lifecycleMutex.withLock { stopEngineAndCloseTunLocked() }
        }
        return false
    }

    override fun onDestroy() {
        generation.incrementAndGet()
        pendingTunPfd.getAndSet(null)?.pfd?.let { prev ->
            runCatching { prev.close() }
        }
        startJob?.cancel()
        statsJob?.cancel()
        statsJob = null
        runBlocking {
            withTimeoutOrNull(1_500L) {
                withContext(Dispatchers.IO) {
                    runCatching { activeEngine?.stop() }
                    activeEngine = null
                    runCatching { workerTunPfd?.close() }
                    workerTunPfd = null
                }
            }
        }
        VpnRuntimeState.logRelay = null
        activeHost = null
        workerScope.cancel()
        super.onDestroy()
    }

    protected fun attachStatsCollector(engine: VpnCoreEngine, host: IVpnHostBridge) {
        statsJob?.cancel()
        statsJob = workerScope.launch {
            engine.statsFlow.collectLatest { stats ->
                lastStats = stats
                runCatching {
                    host.onTrafficStats(
                        stats.uplinkBytes,
                        stats.downlinkBytes,
                        stats.uplinkBps,
                        stats.downlinkBps,
                    )
                }
            }
        }
    }

    protected fun cancelStatsCollector() {
        statsJob?.cancel()
        statsJob = null
    }

    protected suspend fun stopEngineAndCloseTunLocked() {
        statsJob?.cancel()
        statsJob = null
        runCatching { activeEngine?.stop() }
        activeEngine = null
        // Strict lifecycle order: stop core/tun2socks BEFORE closing ParcelFileDescriptor
        runCatching { workerTunPfd?.close() }
        workerTunPfd = null
        lastStats = CoreTrafficStats()
    }

    protected fun buildCallbacks(myGen: Long, host: IVpnHostBridge): CoreCallbacks = object : CoreCallbacks {
        override fun onStarted(versionInfo: String) {
            if (myGen != generation.get()) return
            runCatching { host.onEngineStarted(versionInfo) }
        }

        override fun onStopped(reason: String?) {
            if (myGen != generation.get()) return
            runCatching { host.onEngineStopped(reason) }
        }

        override fun onError(message: String) {
            if (myGen != generation.get()) return
            runCatching { host.onEngineError(message) }
        }

        override fun onProtectSocket(fd: Int): Boolean {
            if (fd < 0) return false
            return runCatching {
                // Use fromFd() (dup), never adoptFd(), so Go keeps ownership of its socket fd.
                ParcelFileDescriptor.fromFd(fd).use { pfd ->
                    host.protectSocket(pfd)
                }
            }.getOrDefault(false)
        }
    }

    protected fun notifyHostError(message: String) {
        val host = activeHost ?: return
        runCatching { host.onEngineError(message) }
    }
}
