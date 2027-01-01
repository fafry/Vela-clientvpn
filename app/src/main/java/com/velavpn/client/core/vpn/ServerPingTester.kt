package com.velavpn.client.core.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.ServerSortMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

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

/**
 * Abstraction for measuring Xray outbound delay without loading Go runtimes in the UI process.
 */
interface XrayDelayClient {
    suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long
}

internal object NoopXrayDelayClient : XrayDelayClient {
    override suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long = -1L
}

/**
 * Reusable binding session contract for [BoundXrayDelayClient] so batch reuse,
 * timeouts, error recovery, and idle unbinding are unit-testable without Android Framework.
 */
internal interface XrayWorkerBindingHandle {
    val isAlive: Boolean
    fun measureDelayBlocking(configJson: String, testUrl: String): Long
    fun unbind()
}

internal interface XrayWorkerConnector {
    suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle?
}

/**
 * Reusable AIDL client that binds once to [XrayWorkerService] (`:xray`) for a batch of
 * pings, limits concurrent Binder calls, retries once on [DeadObjectException], and
 * unbinds automatically after an idle period once all in-flight calls complete.
 */
internal class BoundXrayDelayClient(
    private val connector: XrayWorkerConnector,
    private val bindTimeoutMs: Long = DEFAULT_BIND_TIMEOUT_MS,
    private val idleUnbindDelayMs: Long = DEFAULT_IDLE_UNBIND_DELAY_MS,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val idleScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : XrayDelayClient {

    constructor(
        context: Context,
        bindTimeoutMs: Long = DEFAULT_BIND_TIMEOUT_MS,
        idleUnbindDelayMs: Long = DEFAULT_IDLE_UNBIND_DELAY_MS,
    ) : this(
        connector = AndroidXrayWorkerConnector(context.applicationContext),
        bindTimeoutMs = bindTimeoutMs,
        idleUnbindDelayMs = idleUnbindDelayMs,
    )

    private val stateMutex = Mutex()
    private val callSemaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
    private var activeCalls: Int = 0
    private var cachedHandle: XrayWorkerBindingHandle? = null
    private var idleUnbindJob: Job? = null

    override suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long {
        if (configJson.isBlank()) return -1L
        val safeTimeoutMs = timeoutMs.coerceAtLeast(250).toLong()

        stateMutex.withLock {
            idleUnbindJob?.cancel()
            idleUnbindJob = null
            activeCalls += 1
        }

        try {
            return callSemaphore.withPermit {
                withTimeoutOrNull(safeTimeoutMs + bindTimeoutMs) {
                    executeWithSingleReconnect(configJson, testUrl, safeTimeoutMs)
                } ?: -1L
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            stateMutex.withLock {
                activeCalls = (activeCalls - 1).coerceAtLeast(0)
                if (activeCalls == 0 && cachedHandle != null) {
                    idleUnbindJob?.cancel()
                    idleUnbindJob = idleScope.launch {
                        delay(idleUnbindDelayMs)
                        unbindIfIdle()
                    }
                }
            }
        }
    }

    private suspend fun executeWithSingleReconnect(
        configJson: String,
        testUrl: String,
        timeoutMs: Long,
    ): Long {
        var attempt = 0
        while (attempt < 2) {
            attempt += 1
            val handle = acquireHandle() ?: return -1L
            try {
                return withTimeoutOrNull(timeoutMs) {
                    withContext(Dispatchers.IO) {
                        handle.measureDelayBlocking(configJson, testUrl)
                    }
                } ?: -1L
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeadObjectException) {
                invalidateHandle(handle)
                VpnRuntimeState.appendLog(
                    "Xray ping worker died (attempt $attempt): ${e.message}",
                    LogSource.XRAY,
                )
                if (attempt >= 2) return -1L
            } catch (e: RemoteException) {
                VpnRuntimeState.appendLog(
                    "Xray ping AIDL error: ${e::class.java.simpleName}: ${e.message}",
                    LogSource.XRAY,
                )
                return -1L
            } catch (e: Exception) {
                VpnRuntimeState.appendLog(
                    "Xray ping failed: ${e::class.java.simpleName}: ${e.message}",
                    LogSource.XRAY,
                )
                return -1L
            }
        }
        return -1L
    }

    private suspend fun acquireHandle(): XrayWorkerBindingHandle? = stateMutex.withLock {
        val current = cachedHandle
        if (current != null && current.isAlive) {
            return@withLock current
        }
        if (current != null) {
            runCatching { current.unbind() }
            cachedHandle = null
        }
        val bound = connector.bind(bindTimeoutMs) ?: return@withLock null
        cachedHandle = bound
        bound
    }

    private suspend fun invalidateHandle(expected: XrayWorkerBindingHandle) = stateMutex.withLock {
        if (cachedHandle === expected) {
            cachedHandle = null
        }
        runCatching { expected.unbind() }
    }

    suspend fun unbindIfIdle() = stateMutex.withLock {
        if (activeCalls == 0) {
            val handle = cachedHandle
            cachedHandle = null
            idleUnbindJob?.cancel()
            idleUnbindJob = null
            if (handle != null) {
                runCatching { handle.unbind() }
            }
        }
    }

    companion object {
        const val DEFAULT_BIND_TIMEOUT_MS = 5_000L
        const val DEFAULT_IDLE_UNBIND_DELAY_MS = 10_000L
        const val DEFAULT_MAX_CONCURRENCY = 4
    }
}

private class AndroidXrayWorkerConnector(
    private val appContext: Context,
) : XrayWorkerConnector {

    override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle? {
        val deferred = CompletableDeferred<IVpnEngineWorker>()
        val unbindOnce = AtomicBoolean(false)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val worker = IVpnEngineWorker.Stub.asInterface(service)
                if (worker != null) {
                    if (!deferred.isCompleted) deferred.complete(worker)
                } else if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException("Null XrayWorkerService binder"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException("XrayWorkerService disconnected during bind"))
                }
            }

            override fun onBindingDied(name: ComponentName?) {
                onServiceDisconnected(name)
            }
        }

        val intent = Intent(appContext, XrayWorkerService::class.java)
        val bound = try {
            appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnRuntimeState.appendLog(
                "Failed to bind XrayWorkerService for ping: ${e::class.java.simpleName}: ${e.message}",
                LogSource.XRAY,
            )
            false
        }
        if (!bound) {
            if (unbindOnce.compareAndSet(false, true)) {
                runCatching { appContext.unbindService(conn) }
            }
            return null
        }

        val worker = try {
            withTimeoutOrNull(timeoutMs) {
                deferred.await()
            }
        } catch (e: CancellationException) {
            if (unbindOnce.compareAndSet(false, true)) {
                runCatching { appContext.unbindService(conn) }
            }
            throw e
        } catch (e: Exception) {
            VpnRuntimeState.appendLog(
                "XrayWorkerService bind error: ${e::class.java.simpleName}: ${e.message}",
                LogSource.XRAY,
            )
            null
        }

        if (worker == null) {
            if (unbindOnce.compareAndSet(false, true)) {
                runCatching { appContext.unbindService(conn) }
            }
            return null
        }

        return object : XrayWorkerBindingHandle {
            override val isAlive: Boolean
                get() = runCatching { worker.asBinder().isBinderAlive }.getOrDefault(false)

            override fun measureDelayBlocking(configJson: String, testUrl: String): Long =
                worker.measureDelay(configJson, testUrl)

            override fun unbind() {
                if (unbindOnce.compareAndSet(false, true)) {
                    runCatching { appContext.unbindService(conn) }
                }
            }
        }
    }
}

@Singleton
class ServerPingTester internal constructor(
    private val xrayAssetManager: XrayAssetManager,
    private val delayClient: XrayDelayClient,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        xrayAssetManager: XrayAssetManager,
    ) : this(
        xrayAssetManager = xrayAssetManager,
        delayClient = BoundXrayDelayClient(context),
    )

    internal constructor(xrayAssetManager: XrayAssetManager) : this(
        xrayAssetManager = xrayAssetManager,
        delayClient = NoopXrayDelayClient,
    )

    suspend fun measureNodeDelayMs(
        spec: ProxyOutboundSpec,
        mode: PingMode,
        rawFormat: String? = null,
        testUrl: String = DEFAULT_TEST_URL,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): Int? = withContext(Dispatchers.IO) {
        if (spec.protocol == ProxyProtocol.WIREGUARD) {
            if (spec.hasAmneziaWgParams) {
                val awgJson = AmneziaWgConfigBuilder.buildJson(spec).getOrNull() ?: return@withContext null
                val safeTimeoutMs = timeoutMs.coerceAtLeast(250)
                return@withContext try {
                    val delayMs = delayClient.measureDelay(awgJson, AmneziaWgConfigBuilder.PROBE_URL, safeTimeoutMs)
                    if (delayMs > 0L) delayMs.toInt() else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    VpnRuntimeState.appendLog(
                        "AmneziaWG ping failed for ${spec.name}: ${e::class.java.simpleName}: ${e.message}",
                        LogSource.XRAY,
                    )
                    null
                }
            }
            // WireGuard uses UDP: never fall back to a meaningless TCP ping on the UDP endpoint port.
            return@withContext measureXrayOutboundDelay(spec, testUrl, timeoutMs)
        }
        if (spec.protocol == ProxyProtocol.HYSTERIA2) {
            val obfsPassword = spec.hy2ObfsPassword
                ?.takeIf { spec.hy2ObfsType.equals("salamander", ignoreCase = true) && it.isNotBlank() }
            return@withContext quicProbeMs(
                host = spec.host,
                port = spec.port,
                timeoutMs = timeoutMs,
                salamanderPassword = obfsPassword,
            )
        }
        when (mode) {
            PingMode.TCP -> tcpPingMs(spec.host, spec.port, timeoutMs)
            PingMode.URL_TEST -> {
                val isSingBoxOnly = spec.protocol == ProxyProtocol.RAW_SINGBOX ||
                    rawFormat.equals("SING_BOX", ignoreCase = true)
                if (isSingBoxOnly) {
                    // libbox exposes urlTest only for a running CommandServer group, not stateless configs.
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
        val configJson = try {
            XrayConfigBuilder.buildXrayConfigJson(
                spec = spec,
                options = XrayBuildOptions(
                    enableHttpInbound = false,
                    geoFilesAvailable = hasGeo,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }

        val safeTimeoutMs = timeoutMs.coerceAtLeast(250)
        return try {
            val delayMs = delayClient.measureDelay(configJson, testUrl, safeTimeoutMs)
            if (delayMs > 0L) delayMs.toInt() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VpnRuntimeState.appendLog(
                "Real-Delay failed for ${spec.name}: ${e::class.java.simpleName}: ${e.message}",
                LogSource.XRAY,
            )
            null
        }
    }

    internal suspend fun tcpPingMs(
        host: String,
        port: Int,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    ): Int? {
        if (host.isBlank() || port !in 1..65535) return null
        val safeTimeoutMs = timeoutMs.coerceAtLeast(100)
        return withTimeoutOrNull(safeTimeoutMs.toLong()) {
            suspendCancellableCoroutine { cont ->
                val socket = Socket()
                val done = AtomicBoolean(false)
                val future = socketProbeExecutor.submit {
                    val rtt: Int? = try {
                        val startNs = System.nanoTime()
                        socket.connect(InetSocketAddress(host, port), safeTimeoutMs)
                        ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    } catch (_: Exception) {
                        null
                    } finally {
                        runCatching { socket.close() }
                    }
                    if (done.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(rtt)
                    }
                }
                cont.invokeOnCancellation {
                    done.set(true)
                    runCatching { socket.close() }
                    future.cancel(true)
                }
            }
        }
    }

    internal suspend fun quicProbeMs(
        host: String,
        port: Int,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        salamanderPassword: String? = null,
    ): Int? {
        if (host.isBlank() || port !in 1..65535) return null
        val safeTimeoutMs = timeoutMs.coerceAtLeast(100)
        return withTimeoutOrNull(safeTimeoutMs.toLong()) {
            suspendCancellableCoroutine { cont ->
                val socket = runCatching { DatagramSocket() }.getOrNull()
                if (socket == null) {
                    cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                val done = AtomicBoolean(false)
                val future = socketProbeExecutor.submit {
                    val rtt: Int? = try {
                        socket.soTimeout = safeTimeoutMs
                        val address = InetAddress.getByName(host)
                        val dcid = ByteArray(8).also(rng::nextBytes)
                        val scid = ByteArray(8).also(rng::nextBytes)
                        val rawProbe = buildQuicProbePacket(scid = scid, dcid = dcid)
                        val payload = if (!salamanderPassword.isNullOrBlank()) {
                            applySalamander(rawProbe, salamanderPassword)
                        } else {
                            rawProbe
                        }
                        val outPacket = DatagramPacket(payload, payload.size, address, port)
                        val recvBuf = ByteArray(2048)
                        val inPacket = DatagramPacket(recvBuf, recvBuf.size)
                        val startNs = System.nanoTime()
                        socket.send(outPacket)
                        var matched = false
                        val deadlineNs = startNs + safeTimeoutMs * 1_000_000L
                        while (!done.get()) {
                            val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                            if (remainingMs <= 0) break
                            socket.soTimeout = remainingMs
                            socket.receive(inPacket)
                            val candidate = if (!salamanderPassword.isNullOrBlank()) {
                                stripSalamander(inPacket.data, inPacket.length, salamanderPassword)
                            } else {
                                inPacket.data.copyOf(inPacket.length)
                            }
                            if (candidate != null && isValidQuicResponse(candidate, candidate.size, expectedDcid = scid)) {
                                matched = true
                                break
                            }
                        }
                        if (matched) {
                            ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                        } else {
                            null
                        }
                    } catch (_: Exception) {
                        null
                    } finally {
                        runCatching { socket.close() }
                    }
                    if (done.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(rtt)
                    }
                }
                cont.invokeOnCancellation {
                    done.set(true)
                    runCatching { socket.close() }
                    future.cancel(true)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
        const val DEFAULT_TIMEOUT_MS = 4000
        private const val QUIC_MIN_INITIAL_BYTES = 1200
        // RFC 9000 §6 / §15 GREASE version (0x?a?a?a?a) triggers Version Negotiation without full TLS handshake.
        internal const val QUIC_GREASE_VERSION = 0x1a2a3a4a
        private const val SALAMANDER_SALT_LEN = 8
        private val rng = SecureRandom()

        private fun daemonExecutor(prefix: String, threads: Int): ExecutorService {
            val counter = AtomicInteger(1)
            return Executors.newFixedThreadPool(threads) { runnable ->
                Thread(runnable, "$prefix-${counter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            }
        }

        private val socketProbeExecutor: ExecutorService = daemonExecutor("vela-ping-sock", 8)

        fun isStatelessPingSupported(spec: ProxyOutboundSpec): Boolean = true

        /**
         * Builds a minimal 1200-byte QUIC Long Header packet (RFC 9000 §14.1, §17.2)
         * using a reserved GREASE version so QUIC/Hysteria 2 servers reply with
         * Version Negotiation without allocating session state.
         */
        internal fun buildQuicProbePacket(
            scid: ByteArray,
            dcid: ByteArray,
            version: Int = QUIC_GREASE_VERSION,
        ): ByteArray {
            require(scid.size in 0..20 && dcid.size in 0..20) { "QUIC CID length must be 0..20" }
            val minLen = (7 + dcid.size + scid.size).coerceAtLeast(QUIC_MIN_INITIAL_BYTES)
            val pkt = ByteArray(minLen)
            var i = 0
            // Long Header (0x80) | Fixed Bit (0x40) | Initial type (0x00)
            pkt[i++] = 0xC0.toByte()
            pkt[i++] = ((version ushr 24) and 0xFF).toByte()
            pkt[i++] = ((version ushr 16) and 0xFF).toByte()
            pkt[i++] = ((version ushr 8) and 0xFF).toByte()
            pkt[i++] = (version and 0xFF).toByte()
            pkt[i++] = dcid.size.toByte()
            System.arraycopy(dcid, 0, pkt, i, dcid.size)
            i += dcid.size
            pkt[i++] = scid.size.toByte()
            System.arraycopy(scid, 0, pkt, i, scid.size)
            return pkt
        }

        /**
         * Validates that a UDP datagram looks like a QUIC Version Negotiation, Retry,
         * or Initial/Handshake response packet.
         */
        internal fun isValidQuicResponse(
            packet: ByteArray,
            length: Int = packet.size,
            expectedDcid: ByteArray? = null,
        ): Boolean {
            if (length < 7 || packet.size < length) return false
            val first = packet[0].toInt() and 0xFF
            // Must be a QUIC Long Header packet (MSB = 1)
            if ((first and 0x80) == 0) return false
            val version = ((packet[1].toInt() and 0xFF) shl 24) or
                ((packet[2].toInt() and 0xFF) shl 16) or
                ((packet[3].toInt() and 0xFF) shl 8) or
                (packet[4].toInt() and 0xFF)
            val dcidLen = packet[5].toInt() and 0xFF
            if (dcidLen > 20 || 6 + dcidLen + 1 > length) return false
            if (expectedDcid != null && expectedDcid.isNotEmpty()) {
                if (dcidLen != expectedDcid.size) return false
                for (idx in expectedDcid.indices) {
                    if (packet[6 + idx] != expectedDcid[idx]) return false
                }
            }
            val scidLenOffset = 6 + dcidLen
            val scidLen = packet[scidLenOffset].toInt() and 0xFF
            if (scidLen > 20 || scidLenOffset + 1 + scidLen > length) return false
            val isVersionNegotiation = version == 0
            val hasFixedBit = (first and 0x40) != 0
            return isVersionNegotiation || hasFixedBit
        }

        internal fun applySalamander(payload: ByteArray, password: String): ByteArray {
            val salt = ByteArray(SALAMANDER_SALT_LEN).also(rng::nextBytes)
            val key = salamanderKey(password, salt)
            val out = ByteArray(SALAMANDER_SALT_LEN + payload.size)
            System.arraycopy(salt, 0, out, 0, SALAMANDER_SALT_LEN)
            for (i in payload.indices) {
                out[SALAMANDER_SALT_LEN + i] = (payload[i].toInt() xor key[i % key.size].toInt()).toByte()
            }
            return out
        }

        internal fun stripSalamander(data: ByteArray, length: Int, password: String): ByteArray? {
            if (length <= SALAMANDER_SALT_LEN || data.size < length) return null
            val salt = data.copyOfRange(0, SALAMANDER_SALT_LEN)
            val key = salamanderKey(password, salt)
            val plainLen = length - SALAMANDER_SALT_LEN
            val out = ByteArray(plainLen)
            for (i in 0 until plainLen) {
                out[i] = (data[SALAMANDER_SALT_LEN + i].toInt() xor key[i % key.size].toInt()).toByte()
            }
            return out
        }

        private fun salamanderKey(password: String, salt: ByteArray): ByteArray {
            // Hysteria 2 Salamander derives its XOR keystream using BLAKE2b-256(password || salt).
            val input = password.toByteArray(Charsets.UTF_8) + salt
            return blake2b256(input)
        }

        // RFC 7693 BLAKE2b-256 (unkeyed, digest length = 32 bytes).
        internal fun blake2b256(input: ByteArray): ByteArray {
            val iv = longArrayOf(
                0x6a09e667f3bcc908L, -0x4498517a7b3558c5L, // 0xbb67ae8584caa73b
                0x3c6ef372fe94f82bL, -0x5ab00ac5a0e2c90fL, // 0xa54ff53a5f1d36f1
                0x510e527fade682d1L, -0x64fa9773d4c193e1L, // 0x9b05688c2b3e6c1f
                0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L,
            )
            val sigma = arrayOf(
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
                intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
                intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
                intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
                intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
                intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
                intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
                intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
                intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
                intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
                intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
                intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            )

            val h = iv.copyOf()
            // Parameter block: digest length = 32 (0x20), key length = 0, fanout = 1, depth = 1.
            h[0] = h[0] xor 0x01010020L

            val v = LongArray(16)
            val m = LongArray(16)

            fun compress(block: ByteArray, offset: Int, bytesCompressed: Long, last: Boolean) {
                for (i in 0 until 8) {
                    v[i] = h[i]
                    v[i + 8] = iv[i]
                }
                v[12] = v[12] xor bytesCompressed
                if (last) v[14] = v[14] xor -1L

                for (i in 0 until 16) {
                    val base = offset + i * 8
                    m[i] = (block[base].toLong() and 0xffL) or
                        ((block[base + 1].toLong() and 0xffL) shl 8) or
                        ((block[base + 2].toLong() and 0xffL) shl 16) or
                        ((block[base + 3].toLong() and 0xffL) shl 24) or
                        ((block[base + 4].toLong() and 0xffL) shl 32) or
                        ((block[base + 5].toLong() and 0xffL) shl 40) or
                        ((block[base + 6].toLong() and 0xffL) shl 48) or
                        ((block[base + 7].toLong() and 0xffL) shl 56)
                }

                fun mix(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
                    v[a] = v[a] + v[b] + x
                    v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
                    v[c] = v[c] + v[d]
                    v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
                    v[a] = v[a] + v[b] + y
                    v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
                    v[c] = v[c] + v[d]
                    v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
                }

                for (r in 0 until 12) {
                    val s = sigma[r]
                    mix(0, 4, 8, 12, m[s[0]], m[s[1]])
                    mix(1, 5, 9, 13, m[s[2]], m[s[3]])
                    mix(2, 6, 10, 14, m[s[4]], m[s[5]])
                    mix(3, 7, 11, 15, m[s[6]], m[s[7]])
                    mix(0, 5, 10, 15, m[s[8]], m[s[9]])
                    mix(1, 6, 11, 12, m[s[10]], m[s[11]])
                    mix(2, 7, 8, 13, m[s[12]], m[s[13]])
                    mix(3, 4, 9, 14, m[s[14]], m[s[15]])
                }

                for (i in 0 until 8) {
                    h[i] = h[i] xor v[i] xor v[i + 8]
                }
            }

            var pos = 0
            while (input.size - pos > 128) {
                compress(input, pos, (pos + 128).toLong(), false)
                pos += 128
            }
            val lastBlock = ByteArray(128)
            val rem = input.size - pos
            if (rem > 0) {
                System.arraycopy(input, pos, lastBlock, 0, rem)
            }
            compress(lastBlock, 0, input.size.toLong(), true)

            val out = ByteArray(32)
            for (i in 0 until 4) {
                val word = h[i]
                val base = i * 8
                for (b in 0 until 8) {
                    out[base + b] = ((word ushr (b * 8)) and 0xffL).toByte()
                }
            }
            return out
        }
    }
}
