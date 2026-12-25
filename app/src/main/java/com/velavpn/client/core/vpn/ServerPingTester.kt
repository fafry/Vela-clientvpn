package com.velavpn.client.core.vpn

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.ServerSortMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.Libv2ray
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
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
        val configJson = runCatching {
            XrayConfigBuilder.buildXrayConfigJson(
                spec = spec,
                options = XrayBuildOptions(
                    enableHttpInbound = false,
                    geoFilesAvailable = hasGeo,
                ),
            )
        }.getOrNull() ?: return null

        val safeTimeoutMs = timeoutMs.coerceAtLeast(250).toLong()
        return withTimeoutOrNull(safeTimeoutMs) {
            suspendCancellableCoroutine { cont ->
                val done = AtomicBoolean(false)
                val future = nativeProbeExecutor.submit {
                    val delayResult: Int? = try {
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
                    if (done.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(delayResult)
                    }
                }
                cont.invokeOnCancellation {
                    done.set(true)
                    future.cancel(true)
                }
            }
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
                    } catch (_: Throwable) {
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
                    } catch (_: Throwable) {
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
        private val nativeProbeExecutor: ExecutorService = daemonExecutor("vela-ping-xray", 4)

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
            if (expectedDcid != null && expectedDcid.isNotEmpty() && dcidLen == expectedDcid.size) {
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
            val md = MessageDigest.getInstance("SHA-256")
            md.update(password.toByteArray(Charsets.UTF_8))
            md.update(salt)
            return md.digest()
        }
    }
}
