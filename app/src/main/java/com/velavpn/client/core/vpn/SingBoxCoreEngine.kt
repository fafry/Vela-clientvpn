package com.velavpn.client.core.vpn

import android.content.Context
import android.net.TrafficStats
import android.net.VpnService
import android.os.Process
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.SplitTunnelMode
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

class SingBoxCoreEngine(
    private val context: Context,
    private val splitMode: SplitTunnelMode,
    private val splitPackages: Set<String>,
    private val vpnService: VpnService? = null,
    private val hostBridge: IVpnHostBridge? = null,
) : VpnCoreEngine {

    override val coreType: CoreType = CoreType.SING_BOX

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

    @Volatile private var commandServer: CommandServer? = null
    @Volatile private var platformInterface: PlatformInterfaceWrapper? = null
    @Volatile private var activeClashApiSecret: String? = null
    private var statsJob: Job? = null
    @Volatile private var initialized = false

    private fun ensureSetup() {
        if (initialized) return
        val baseDir = File(context.filesDir, "singbox").apply { mkdirs() }
        val workDir = File(baseDir, "work").apply { mkdirs() }
        val tempDir = File(context.cacheDir, "singbox_tmp").apply { mkdirs() }
        runCatching {
            System.loadLibrary("box")
        }.onFailure { err ->
            emitLog("System.loadLibrary(\"box\") warning: ${err::class.java.simpleName}: ${err.message}")
        }
        runCatching {
            Libbox.setup(
                SetupOptions().apply {
                    basePath = baseDir.absolutePath
                    workingPath = workDir.absolutePath
                    tempPath = tempDir.absolutePath
                    fixAndroidStack = true
                }
            )
            initialized = true
        }.onFailure { err ->
            emitLog("Libbox.setup warning: ${err::class.java.simpleName}: ${err.message}")
        }
    }

    override suspend fun start(
        tunFd: Int,
        configJson: String,
        callbacks: CoreCallbacks,
    ) = withContext(Dispatchers.IO) {
        stop()
        ensureSetup()

        try {
            Libbox.checkConfig(configJson)
            // Extract clash_api secret inside :singbox worker directly because VpnRuntimeState.clashApiSecret lives in :vpn/:main.
            activeClashApiSecret = extractClashApiSecret(configJson)
            val wrapper = PlatformInterfaceWrapper(
                context = context,
                splitMode = splitMode,
                splitPackages = splitPackages,
                vpnService = vpnService,
                hostBridge = hostBridge,
            )
            platformInterface = wrapper

            val handler = object : CommandServerHandler {
                override fun getSystemProxyStatus(): SystemProxyStatus {
                    return SystemProxyStatus().apply {
                        available = false
                        enabled = false
                    }
                }

                override fun serviceReload() {
                    emitLog("serviceReload requested")
                }

                override fun serviceStop() {
                    callbacks.onStopped("Stopped by sing-box core")
                }

                override fun setSystemProxyEnabled(enabled: Boolean) = Unit

                override fun writeDebugMessage(message: String) {
                    emitLog(message)
                }
            }

            val server = Libbox.newCommandServer(handler, wrapper)
            server.start()
            server.startOrReloadService(configJson, OverrideOptions())
            commandServer = server

            startTrafficPolling()
            val ver = runCatching { Libbox.version() }.getOrDefault("1.12")
            emitLog("Started sing-box $ver")
            callbacks.onStarted("sing-box $ver")
        } catch (t: Throwable) {
            emitLog("Start error: ${t.message}")
            stop()
            callbacks.onError(t.message ?: "sing-box start failed")
        }
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        statsJob?.cancel()
        statsJob = null
        runCatching { commandServer?.closeService() }
        runCatching { commandServer?.close() }
        commandServer = null
        activeClashApiSecret = null
        platformInterface?.closeTunDescriptor()
        platformInterface = null
        _statsFlow.value = CoreTrafficStats()
        engineScope.cancel()
    }

    override suspend fun measureDelay(configJson: String, testUrl: String): Long = withContext(Dispatchers.IO) {
        val localProxy = VpnRuntimeState.localProxyConfig
        if (localProxy != null && localProxy.hasHttp) {
            return@withContext measureDelayViaHttpProxy(localProxy, testUrl)
        }
        if (localProxy != null && localProxy.hasSocks && !localProxy.hasAuth) {
            return@withContext measureDelayViaUnauthSocks(localProxy.socksPort, testUrl)
        }
        // Fallback for TUN_ONLY or authenticated SOCKS-only sessions: ask sing-box Clash API directly.
        queryClashApiDelay(testUrl)
    }

    private fun measureDelayViaHttpProxy(cfg: LocalProxyConfig, testUrl: String): Long {
        val start = System.nanoTime()
        return runCatching {
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", cfg.httpPort))
            val conn = (URL(testUrl).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
                instanceFollowRedirects = false
                if (cfg.hasAuth) {
                    val raw = "${cfg.username}:${cfg.password}".toByteArray(Charsets.UTF_8)
                    val encoded = Base64.getEncoder().encodeToString(raw)
                    setRequestProperty("Proxy-Authorization", "Basic $encoded")
                }
            }
            try {
                val code = conn.responseCode
                if (code in 200..399) {
                    ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                } else {
                    -1L
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(-1L)
    }

    private fun measureDelayViaUnauthSocks(socksPort: Int, testUrl: String): Long {
        val start = System.nanoTime()
        return runCatching {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
            val conn = (URL(testUrl).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                requestMethod = "GET"
                instanceFollowRedirects = false
            }
            try {
                val code = conn.responseCode
                if (code in 200..399) {
                    ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
                } else {
                    -1L
                }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(-1L)
    }

    private fun queryClashApiDelay(testUrl: String): Long = runCatching {
        val encodedUrl = URLEncoder.encode(testUrl, "UTF-8")
        // ConfigBuilder uses PROXY_TAG = "proxy-out"; fall back to "proxy" for raw sing-box configs.
        val secret = activeClashApiSecret ?: VpnRuntimeState.clashApiSecret
        for (tag in listOf("proxy-out", "proxy")) {
            val endpoint = "http://127.0.0.1:9090/proxies/$tag/delay?timeout=3000&url=$encodedUrl"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
                requestMethod = "GET"
                secret?.takeIf { it.isNotBlank() }?.let {
                    setRequestProperty("Authorization", "Bearer $it")
                }
            }
            try {
                if (conn.responseCode == 404) continue
                if (conn.responseCode !in 200..299) return@runCatching -1L
                val body = BoundedHttpReader.readHttpUrlConnectionTextLimited(
                    connection = conn,
                    maxBytes = BoundedHttpReader.CLASH_API_MAX_BYTES,
                    label = "clash-api/delay",
                )
                return@runCatching Json.parseToJsonElement(body).jsonObject["delay"]?.jsonPrimitive?.intOrNull
                    ?.takeIf { it > 0 }?.toLong() ?: -1L
            } finally {
                conn.disconnect()
            }
        }
        -1L
    }.getOrDefault(-1L)

    override fun onNetworkChanged() {
        emitLog("Network changed, resetting sing-box sockets")
        runCatching { commandServer?.resetNetwork() }
    }

    private fun queryClashApiTotals(): Pair<Long, Long>? = runCatching {
        val secret = activeClashApiSecret ?: VpnRuntimeState.clashApiSecret
        val conn = (URL("http://127.0.0.1:9090/connections").openConnection() as HttpURLConnection).apply {
            connectTimeout = 800
            readTimeout = 800
            requestMethod = "GET"
            secret?.takeIf { it.isNotBlank() }?.let {
                setRequestProperty("Authorization", "Bearer $it")
            }
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            readClashApiTotals(conn)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    companion object {
        internal fun readClashApiTotals(connection: HttpURLConnection): Pair<Long, Long>? {
            val body = BoundedHttpReader.readHttpUrlConnectionTextLimited(
                connection = connection,
                maxBytes = BoundedHttpReader.CLASH_API_MAX_BYTES,
                label = "clash-api/connections",
            )
            return parseClashApiTotals(body)
        }

        internal fun parseClashApiTotals(body: String): Pair<Long, Long>? = runCatching {
            val obj = Json.parseToJsonElement(body).jsonObject
            val up = obj["uploadTotal"]?.jsonPrimitive?.longOrNull ?: return@runCatching null
            val down = obj["downloadTotal"]?.jsonPrimitive?.longOrNull ?: return@runCatching null
            up.coerceAtLeast(0L) to down.coerceAtLeast(0L)
        }.getOrNull()

        internal fun extractClashApiSecret(configJson: String): String? = runCatching {
            val root = Json.parseToJsonElement(configJson).jsonObject
            val experimental = root["experimental"]?.jsonObject ?: return@runCatching null
            val clash = experimental["clash_api"]?.jsonObject ?: return@runCatching null
            clash["secret"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun startTrafficPolling() {
        statsJob?.cancel()
        statsJob = ensureScope().launch {
            val uid = Process.myUid()
            var baseUp = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
            var baseDown = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            var prevUp = 0L
            var prevDown = 0L
            var lastSampleNanos = System.nanoTime()
            var clashActive = false
            while (isActive && commandServer != null) {
                delay(1000L)
                val nowNanos = System.nanoTime()
                val elapsedMs = ((nowNanos - lastSampleNanos) / 1_000_000L).coerceAtLeast(100L)
                lastSampleNanos = nowNanos
                val clash = queryClashApiTotals()
                val totalUp: Long
                val totalDown: Long
                val upBps: Long
                val downBps: Long
                if (clash != null) {
                    clashActive = true
                    totalUp = clash.first
                    totalDown = clash.second
                    upBps = (((totalUp - prevUp).coerceAtLeast(0L)) * 1000.0 / elapsedMs).toLong()
                    downBps = (((totalDown - prevDown).coerceAtLeast(0L)) * 1000.0 / elapsedMs).toLong()
                } else if (!clashActive) {
                    val nowTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
                    val nowRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
                    totalUp = (nowTx - baseUp).coerceAtLeast(0L)
                    totalDown = (nowRx - baseDown).coerceAtLeast(0L)
                    upBps = (((totalUp - prevUp).coerceAtLeast(0L)) * 1000.0 / elapsedMs).toLong()
                    downBps = (((totalDown - prevDown).coerceAtLeast(0L)) * 1000.0 / elapsedMs).toLong()
                } else {
                    totalUp = prevUp
                    totalDown = prevDown
                    upBps = 0L
                    downBps = 0L
                }
                val stats = CoreTrafficStats(
                    uplinkBytes = totalUp,
                    downlinkBytes = totalDown,
                    uplinkBps = upBps,
                    downlinkBps = downBps,
                )
                prevUp = totalUp
                prevDown = totalDown
                _statsFlow.value = stats
            }
        }
    }

    private fun emitLog(msg: String) {
        VpnRuntimeState.appendLog(msg, LogSource.SING_BOX)
        if (_logsFlow.subscriptionCount.value > 0) {
            _logsFlow.tryEmit("${LogSource.SING_BOX.tag} $msg")
        }
    }
}
