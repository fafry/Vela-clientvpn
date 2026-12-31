package com.velavpn.client.core.vpn

import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Process
import androidx.core.content.ContextCompat
import com.velavpn.client.core.connections.ConnectionTracker
import com.velavpn.client.core.connections.SingBoxConnectionLogParser
import com.velavpn.client.core.connections.XrayAccessLogParser
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.widget.VpnWidgetUpdater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong

object ProcessHelper {
    fun currentProcessName(context: Context? = null): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { Application.getProcessName() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it.trim() }
        }
        runCatching {
            FileInputStream("/proc/self/cmdline").use { fis ->
                val buf = ByteArray(256)
                val read = fis.read(buf)
                if (read > 0) {
                    var end = 0
                    while (end < read && buf[end].toInt() != 0) end++
                    val name = String(buf, 0, end, StandardCharsets.UTF_8).trim()
                    if (name.isNotBlank()) return name
                }
            }
        }
        return context?.packageName.orEmpty()
    }

    fun isMainProcess(context: Context): Boolean {
        val proc = currentProcessName(context)
        return proc.isBlank() || (!proc.contains(":"))
    }
}

/**
 * Lightweight broadcast bridge syncing VPN state, traffic, and core logs
 * from the isolated :vpn / :singbox / :xray service processes into the main UI process.
 *
 * Uses monotonic [sessionGeneration], per-query [requestId], and periodic heartbeat
 * timestamps so stale broadcasts or slow cold starts never clobber valid runtime state.
 */
object VpnIpcBridge {
    private const val ACTION_IPC_STATUS = "com.velavpn.client.ipc.VPN_STATUS"
    private const val ACTION_IPC_TRAFFIC = "com.velavpn.client.ipc.VPN_TRAFFIC"
    private const val ACTION_IPC_LOG = "com.velavpn.client.ipc.VPN_LOG"
    private const val ACTION_IPC_CONN = "com.velavpn.client.ipc.VPN_CONN"
    const val ACTION_QUERY_STATE = "com.velavpn.client.ipc.QUERY_STATE"
    const val ACTION_STATE_SNAPSHOT = "com.velavpn.client.ipc.STATE_SNAPSHOT"

    private const val EXTRA_STATUS = "status"
    private const val EXTRA_NODE_ID = "node_id"
    private const val EXTRA_NODE_NAME = "node_name"
    private const val EXTRA_CORE_TYPE = "core_type"
    private const val EXTRA_ERROR = "error"
    private const val EXTRA_CLASH_SECRET = "clash_api_secret"
    private const val EXTRA_LOCAL_PROXY_JSON = "local_proxy_json"
    private const val EXTRA_KILL_SWITCH_BLOCKING = "kill_switch_blocking"
    private const val EXTRA_IS_ALWAYS_ON = "is_always_on"
    private const val EXTRA_IS_LOCKDOWN_ENABLED = "is_lockdown_enabled"
    const val EXTRA_SESSION_GENERATION = "session_generation"
    const val EXTRA_REQUEST_ID = "request_id"
    const val EXTRA_HEARTBEAT_AT_MS = "last_heartbeat_at_ms"

    private const val EXTRA_UP_BYTES = "up_bytes"
    private const val EXTRA_DOWN_BYTES = "down_bytes"
    private const val EXTRA_UP_BPS = "up_bps"
    private const val EXTRA_DOWN_BPS = "down_bps"
    private const val EXTRA_MONTHLY_MONTH = "monthly_month"
    private const val EXTRA_MONTHLY_UP = "monthly_up"
    private const val EXTRA_MONTHLY_DOWN = "monthly_down"

    private const val EXTRA_LOG_LINE = "log_line"
    private const val EXTRA_CONN_HOST = "conn_host"
    private const val EXTRA_CONN_PORT = "conn_port"
    private const val EXTRA_CONN_NET = "conn_net"
    private const val EXTRA_CONN_OUT = "conn_out"
    private const val EXTRA_CONN_CORE = "conn_core"

    private const val STATE_FILE_NAME = "runtime_state.json"
    private const val HEARTBEAT_INTERVAL_MS = 15_000L
    val DEFAULT_VERIFY_TIMEOUTS_MS: LongArray = longArrayOf(750L, 1250L)

    @Serializable
    data class PersistedRuntimeState(
        val status: String,
        val nodeId: Long? = null,
        val nodeName: String? = null,
        val coreType: String? = null,
        val error: String? = null,
        val clashApiSecret: String? = null,
        val localProxyConfig: LocalProxyConfig? = null,
        val isKillSwitchBlocking: Boolean = false,
        val isAlwaysOn: Boolean = false,
        val isLockdownEnabled: Boolean = false,
        val updatedAtMs: Long = 0L,
        val sessionGeneration: Long = 0L,
        val lastHeartbeatAtMs: Long = 0L,
    )

    private val stateJson = Json { ignoreUnknownKeys = true }
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val workerSessionGen = AtomicLong(0L)
    private val observedSessionGen = AtomicLong(0L)
    private val requestIdGen = AtomicLong(0L)
    private val activeRequestId = AtomicLong(0L)
    private val lastHeartbeatAtMs = AtomicLong(0L)

    @Volatile
    private var pendingSnapshotReply: CompletableDeferred<Boolean>? = null

    @Volatile
    private var heartbeatJob: Job? = null

    private fun stateFile(context: Context): File =
        File(File(context.filesDir, "ipc").apply { mkdirs() }, STATE_FILE_NAME)

    internal fun nextWorkerSessionGeneration(context: Context): Long {
        val persistedGen = loadPersistedState(context)?.sessionGeneration ?: 0L
        return workerSessionGen.updateAndGet { current ->
            maxOf(current, persistedGen) + 1L
        }
    }

    internal fun currentWorkerSessionGeneration(): Long = workerSessionGen.get()

    internal fun currentLastHeartbeatMs(): Long = lastHeartbeatAtMs.get()

    fun persistState(
        context: Context,
        status: VpnStatus,
        nodeId: Long?,
        nodeName: String?,
        coreType: CoreType?,
        error: String?,
        clashApiSecret: String?,
        localProxyConfig: LocalProxyConfig? = VpnRuntimeState.localProxyConfig,
        isAlwaysOn: Boolean = VpnRuntimeState.isAlwaysOn.value,
        isLockdownEnabled: Boolean = VpnRuntimeState.isLockdownEnabled.value,
        sessionGeneration: Long = workerSessionGen.get().coerceAtLeast(observedSessionGen.get()),
        heartbeatMs: Long = lastHeartbeatAtMs.get(),
    ) {
        runCatching {
            val target = stateFile(context)
            val tmp = File(target.parentFile, "$STATE_FILE_NAME.${Process.myPid()}.${Thread.currentThread().id}.${System.nanoTime()}.tmp")
            val now = System.currentTimeMillis()
            val effectiveHeartbeat = if (heartbeatMs > 0L) heartbeatMs else now
            val payload = PersistedRuntimeState(
                status = status.name,
                nodeId = nodeId,
                nodeName = nodeName,
                coreType = coreType?.name,
                error = error,
                clashApiSecret = clashApiSecret,
                localProxyConfig = localProxyConfig,
                isKillSwitchBlocking = status == VpnStatus.RECONNECTING_BLOCKED,
                isAlwaysOn = isAlwaysOn,
                isLockdownEnabled = isLockdownEnabled,
                updatedAtMs = now,
                sessionGeneration = sessionGeneration,
                lastHeartbeatAtMs = effectiveHeartbeat,
            )
            tmp.writeText(stateJson.encodeToString(payload), StandardCharsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun loadPersistedState(context: Context): PersistedRuntimeState? = runCatching {
        val file = stateFile(context)
        if (!file.exists() || file.length() == 0L) return@runCatching null
        stateJson.decodeFromString<PersistedRuntimeState>(file.readText(StandardCharsets.UTF_8))
    }.getOrNull()

    fun hydrateFromPersistedState(context: Context) {
        val persisted = loadPersistedState(context) ?: return
        val status = runCatching { VpnStatus.valueOf(persisted.status) }.getOrNull() ?: return
        val coreType = persisted.coreType?.let { runCatching { CoreType.valueOf(it) }.getOrNull() }
        if (persisted.sessionGeneration > 0L) {
            observedSessionGen.updateAndGet { maxOf(it, persisted.sessionGeneration) }
        }
        if (persisted.lastHeartbeatAtMs > 0L) {
            lastHeartbeatAtMs.updateAndGet { maxOf(it, persisted.lastHeartbeatAtMs) }
        }
        if (!persisted.clashApiSecret.isNullOrBlank()) {
            VpnRuntimeState.clashApiSecret = persisted.clashApiSecret
        }
        if (persisted.localProxyConfig != null) {
            VpnRuntimeState.localProxyConfig = persisted.localProxyConfig
        }
        VpnRuntimeState.updateSystemVpnFlags(
            alwaysOn = persisted.isAlwaysOn,
            lockdownEnabled = persisted.isLockdownEnabled,
        )
        val current = VpnRuntimeState.status.value
        // Only hydrate when main process is still in initial DISCONNECTED state.
        if (current == VpnStatus.DISCONNECTED &&
            (status == VpnStatus.CONNECTED ||
                status == VpnStatus.CONNECTING ||
                status == VpnStatus.PAUSED ||
                status == VpnStatus.RECONNECTING_BLOCKED)
        ) {
            VpnRuntimeState.updateStatus(status, persisted.nodeId, persisted.nodeName, coreType, persisted.error)
        }
    }

    internal fun isVpnHostProcessAlive(context: Context): Boolean {
        val pkg = context.packageName
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        return runCatching {
            am.runningAppProcesses?.any { proc ->
                val name = proc.processName.orEmpty()
                name == "$pkg:vpn" || name == "$pkg:xray" || name == "$pkg:singbox"
            } == true
        }.getOrDefault(false)
    }

    private fun isAnyWorkerProcessAlive(context: Context): Boolean = isVpnHostProcessAlive(context)

    /**
     * Evaluates whether an incoming status/snapshot broadcast should be accepted.
     * Drops replies with mismatched [requestId] or older [sessionGeneration].
     */
    internal fun shouldAcceptIncomingStatus(
        incomingStatus: VpnStatus,
        incomingCore: CoreType?,
        incomingSessionGen: Long,
        currentSessionGen: Long,
        incomingRequestId: Long,
        expectedRequestId: Long,
        currentStatus: VpnStatus,
        activeCore: CoreType?,
    ): Boolean {
        if (incomingRequestId != 0L && expectedRequestId != 0L && incomingRequestId != expectedRequestId) {
            return false
        }
        if (incomingSessionGen > 0L && currentSessionGen > 0L && incomingSessionGen < currentSessionGen) {
            return false
        }
        return !shouldIgnoreStaleStatus(
            incomingStatus = incomingStatus,
            incomingCore = incomingCore,
            currentStatus = currentStatus,
            activeCore = activeCore,
        )
    }

    /**
     * Determines whether a hydrated CONNECTED/CONNECTING state should be reset to DISCONNECTED.
     * Never resets unless every retry attempt timed out AND the worker process is confirmed absent.
     */
    internal fun shouldResetHydratedToDisconnected(
        hydratedStatus: VpnStatus,
        receivedValidReply: Boolean,
        allAttemptsTimedOut: Boolean,
        workerProcessAlive: Boolean,
    ): Boolean {
        if (hydratedStatus != VpnStatus.CONNECTED && hydratedStatus != VpnStatus.CONNECTING) {
            return false
        }
        if (receivedValidReply) return false
        return allAttemptsTimedOut && !workerProcessAlive
    }

    /**
     * Pure retry loop for state hydration verification, extracted for deterministic unit tests.
     * Returns `true` if state should be reset to DISCONNECTED, `false` to preserve it.
     */
    internal suspend fun verifyStateWithRetries(
        hydratedStatus: VpnStatus,
        retryTimeoutsMs: LongArray = DEFAULT_VERIFY_TIMEOUTS_MS,
        sendQuery: (requestId: Long) -> Unit,
        awaitReply: suspend (requestId: Long, timeoutMs: Long) -> Boolean,
        isWorkerAlive: () -> Boolean,
        nextReqId: () -> Long = { requestIdGen.incrementAndGet() },
    ): Boolean {
        if (hydratedStatus != VpnStatus.CONNECTED && hydratedStatus != VpnStatus.CONNECTING) {
            return false
        }
        var gotReply = false
        for (timeoutMs in retryTimeoutsMs) {
            val reqId = nextReqId()
            sendQuery(reqId)
            if (awaitReply(reqId, timeoutMs)) {
                gotReply = true
                break
            }
        }
        return shouldResetHydratedToDisconnected(
            hydratedStatus = hydratedStatus,
            receivedValidReply = gotReply,
            allAttemptsTimedOut = !gotReply,
            workerProcessAlive = if (gotReply) true else isWorkerAlive(),
        )
    }

    private fun verifyHydratedStateAsync(
        context: Context,
        retryTimeoutsMs: LongArray = DEFAULT_VERIFY_TIMEOUTS_MS,
    ) {
        val ctx = context.applicationContext
        val statusAfterHydrate = VpnRuntimeState.status.value
        if (statusAfterHydrate != VpnStatus.CONNECTED && statusAfterHydrate != VpnStatus.CONNECTING) {
            return
        }
        syncScope.launch {
            val shouldReset = verifyStateWithRetries(
                hydratedStatus = statusAfterHydrate,
                retryTimeoutsMs = retryTimeoutsMs,
                sendQuery = { reqId ->
                    val deferred = CompletableDeferred<Boolean>()
                    activeRequestId.set(reqId)
                    pendingSnapshotReply = deferred
                    requestStateSync(ctx, reqId)
                },
                awaitReply = { _, timeoutMs ->
                    val deferred = pendingSnapshotReply
                    val ok = deferred != null && (withTimeoutOrNull(timeoutMs) { deferred.await() } == true)
                    if (ok) {
                        pendingSnapshotReply = null
                    }
                    ok
                },
                isWorkerAlive = { isAnyWorkerProcessAlive(ctx) },
            )
            pendingSnapshotReply = null
            activeRequestId.set(0L)
            if (!shouldReset) return@launch
            val current = VpnRuntimeState.status.value
            if (current != VpnStatus.CONNECTED && current != VpnStatus.CONNECTING) return@launch
            val nextGen = observedSessionGen.incrementAndGet()
            persistState(
                ctx,
                VpnStatus.DISCONNECTED,
                null,
                null,
                null,
                null,
                null,
                sessionGeneration = nextGen,
            )
            VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
            VpnWidgetUpdater.updateAllAsync(ctx)
        }
    }

    fun requestStateSync(context: Context, requestId: Long = requestIdGen.incrementAndGet()) {
        runCatching {
            val intent = Intent(ACTION_QUERY_STATE).apply {
                setPackage(context.packageName)
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            context.sendBroadcast(intent)
        }
    }

    fun stopWorkerHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun startOrMaintainWorkerHeartbeat(
        ctx: Context,
        status: VpnStatus,
        sendSnapshot: (Long) -> Unit,
    ) {
        val active = status == VpnStatus.CONNECTED ||
            status == VpnStatus.CONNECTING ||
            status == VpnStatus.PAUSED ||
            status == VpnStatus.RECONNECTING_BLOCKED
        if (!active) {
            stopWorkerHeartbeat()
            return
        }
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = syncScope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                val current = VpnRuntimeState.status.value
                if (current == VpnStatus.DISCONNECTED || current == VpnStatus.ERROR) {
                    break
                }
                val now = System.currentTimeMillis()
                lastHeartbeatAtMs.set(now)
                persistState(
                    context = ctx,
                    status = current,
                    nodeId = VpnRuntimeState.activeNodeId.value,
                    nodeName = VpnRuntimeState.activeNodeName.value,
                    coreType = VpnRuntimeState.activeCore.value,
                    error = VpnRuntimeState.lastError.value,
                    clashApiSecret = VpnRuntimeState.clashApiSecret,
                    sessionGeneration = workerSessionGen.get(),
                    heartbeatMs = now,
                )
                sendSnapshot(0L)
            }
        }
    }

    @Volatile
    private var receiverRegistered = false
    @Volatile
    private var workerQueryReceiverRegistered = false

    fun installWorkerRelay(appContext: Context) {
        val ctx = appContext.applicationContext
        val seedGen = loadPersistedState(ctx)?.sessionGeneration ?: 0L
        workerSessionGen.updateAndGet { maxOf(it, seedGen) }

        val sendStatusBroadcast: (String, VpnStatus, Long?, String?, CoreType?, String?, Long, Long) -> Unit =
            { action, status, nodeId, nodeName, coreType, error, sessionGen, requestId ->
                val proxyCfg = VpnRuntimeState.localProxyConfig
                val alwaysOn = VpnRuntimeState.isAlwaysOn.value
                val lockdown = VpnRuntimeState.isLockdownEnabled.value
                val hb = System.currentTimeMillis()
                lastHeartbeatAtMs.set(hb)
                persistState(
                    ctx,
                    status,
                    nodeId,
                    nodeName,
                    coreType,
                    error,
                    VpnRuntimeState.clashApiSecret,
                    proxyCfg,
                    isAlwaysOn = alwaysOn,
                    isLockdownEnabled = lockdown,
                    sessionGeneration = sessionGen,
                    heartbeatMs = hb,
                )
                runCatching {
                    val intent = Intent(action).apply {
                        setPackage(ctx.packageName)
                        putExtra(EXTRA_STATUS, status.name)
                        putExtra(EXTRA_SESSION_GENERATION, sessionGen)
                        putExtra(EXTRA_HEARTBEAT_AT_MS, hb)
                        if (requestId != 0L) putExtra(EXTRA_REQUEST_ID, requestId)
                        if (nodeId != null) putExtra(EXTRA_NODE_ID, nodeId)
                        if (nodeName != null) putExtra(EXTRA_NODE_NAME, nodeName)
                        if (coreType != null) putExtra(EXTRA_CORE_TYPE, coreType.name)
                        if (error != null) putExtra(EXTRA_ERROR, error)
                        putExtra(EXTRA_KILL_SWITCH_BLOCKING, status == VpnStatus.RECONNECTING_BLOCKED)
                        putExtra(EXTRA_IS_ALWAYS_ON, alwaysOn)
                        putExtra(EXTRA_IS_LOCKDOWN_ENABLED, lockdown)
                        VpnRuntimeState.clashApiSecret?.let { putExtra(EXTRA_CLASH_SECRET, it) }
                        if (proxyCfg != null) {
                            putExtra(EXTRA_LOCAL_PROXY_JSON, stateJson.encodeToString(proxyCfg))
                        }
                    }
                    ctx.sendBroadcast(intent)
                }
            }

        val sendHeartbeatSnapshot: (Long) -> Unit = { reqId ->
            val current = VpnRuntimeState.status.value
            val gen = workerSessionGen.get().coerceAtLeast(1L)
            sendStatusBroadcast(
                ACTION_STATE_SNAPSHOT,
                current,
                VpnRuntimeState.activeNodeId.value,
                VpnRuntimeState.activeNodeName.value,
                VpnRuntimeState.activeCore.value,
                VpnRuntimeState.lastError.value,
                gen,
                reqId,
            )
        }

        val broadcastStatus: (VpnStatus, Long?, String?, CoreType?, String?) -> Unit =
            { status, nodeId, nodeName, coreType, error ->
                val gen = if (status == VpnStatus.CONNECTING || workerSessionGen.get() == 0L) {
                    nextWorkerSessionGeneration(ctx)
                } else {
                    workerSessionGen.get()
                }
                sendStatusBroadcast(
                    ACTION_IPC_STATUS,
                    status,
                    nodeId,
                    nodeName,
                    coreType,
                    error,
                    gen,
                    0L,
                )
                startOrMaintainWorkerHeartbeat(ctx, status, sendHeartbeatSnapshot)
            }
        VpnRuntimeState.statusRelay = broadcastStatus
        if (!workerQueryReceiverRegistered) {
            val queryFilter = IntentFilter(ACTION_QUERY_STATE)
            val queryReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action != ACTION_QUERY_STATE) return
                    val current = VpnRuntimeState.status.value
                    // Only respond if this worker process owns an active/paused/connecting session.
                    if (current != VpnStatus.DISCONNECTED) {
                        val reqId = intent.getLongExtra(EXTRA_REQUEST_ID, 0L)
                        val gen = workerSessionGen.get().let { if (it > 0L) it else nextWorkerSessionGeneration(ctx) }
                        sendStatusBroadcast(
                            ACTION_STATE_SNAPSHOT,
                            current,
                            VpnRuntimeState.activeNodeId.value,
                            VpnRuntimeState.activeNodeName.value,
                            VpnRuntimeState.activeCore.value,
                            VpnRuntimeState.lastError.value,
                            gen,
                            reqId,
                        )
                    }
                }
            }
            ContextCompat.registerReceiver(ctx, queryReceiver, queryFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            workerQueryReceiverRegistered = true
        }
        VpnRuntimeState.trafficRelay = { stats ->
            runCatching {
                val intent = Intent(ACTION_IPC_TRAFFIC).apply {
                    setPackage(ctx.packageName)
                    putExtra(EXTRA_UP_BYTES, stats.uplinkBytes)
                    putExtra(EXTRA_DOWN_BYTES, stats.downlinkBytes)
                    putExtra(EXTRA_UP_BPS, stats.uplinkBps)
                    putExtra(EXTRA_DOWN_BPS, stats.downlinkBps)
                    putExtra(EXTRA_MONTHLY_MONTH, VpnRuntimeState.monthlyTrafficMonth.value)
                    putExtra(EXTRA_MONTHLY_UP, VpnRuntimeState.monthlyTxBytes.value)
                    putExtra(EXTRA_MONTHLY_DOWN, VpnRuntimeState.monthlyRxBytes.value)
                }
                ctx.sendBroadcast(intent)
            }
        }
        VpnRuntimeState.logRelay = { formattedLine ->
            runCatching {
                val intent = Intent(ACTION_IPC_LOG).apply {
                    setPackage(ctx.packageName)
                    putExtra(EXTRA_LOG_LINE, formattedLine)
                }
                ctx.sendBroadcast(intent)
            }
        }
        VpnRuntimeState.connectionRelay = { host, port, network, outbound, core ->
            runCatching {
                val intent = Intent(ACTION_IPC_CONN).apply {
                    setPackage(ctx.packageName)
                    putExtra(EXTRA_CONN_HOST, host)
                    putExtra(EXTRA_CONN_PORT, port)
                    putExtra(EXTRA_CONN_NET, network)
                    putExtra(EXTRA_CONN_OUT, outbound)
                    putExtra(EXTRA_CONN_CORE, core)
                }
                ctx.sendBroadcast(intent)
            }
        }
    }

    fun registerMainProcessReceiver(appContext: Context) {
        if (receiverRegistered) return
        val ctx = appContext.applicationContext
        val filter = IntentFilter().apply {
            addAction(ACTION_IPC_STATUS)
            addAction(ACTION_STATE_SNAPSHOT)
            addAction(ACTION_IPC_TRAFFIC)
            addAction(ACTION_IPC_LOG)
            addAction(ACTION_IPC_CONN)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    ACTION_IPC_STATUS, ACTION_STATE_SNAPSHOT -> {
                        val isSnapshot = intent.action == ACTION_STATE_SNAPSHOT
                        val statusName = intent.getStringExtra(EXTRA_STATUS) ?: return
                        val status = runCatching { VpnStatus.valueOf(statusName) }.getOrNull() ?: return
                        val nodeId = if (intent.hasExtra(EXTRA_NODE_ID)) intent.getLongExtra(EXTRA_NODE_ID, -1L) else null
                        val nodeName = intent.getStringExtra(EXTRA_NODE_NAME)
                        val coreType = intent.getStringExtra(EXTRA_CORE_TYPE)
                            ?.let { runCatching { CoreType.valueOf(it) }.getOrNull() }
                        val error = intent.getStringExtra(EXTRA_ERROR)
                        val incomingGen = intent.getLongExtra(EXTRA_SESSION_GENERATION, 0L)
                        val incomingReqId = intent.getLongExtra(EXTRA_REQUEST_ID, 0L)
                        val incomingHb = intent.getLongExtra(EXTRA_HEARTBEAT_AT_MS, 0L)
                        val expectedReqId = if (isSnapshot) activeRequestId.get() else 0L

                        if (!shouldAcceptIncomingStatus(
                                incomingStatus = status,
                                incomingCore = coreType,
                                incomingSessionGen = incomingGen,
                                currentSessionGen = observedSessionGen.get(),
                                incomingRequestId = incomingReqId,
                                expectedRequestId = expectedReqId,
                                currentStatus = VpnRuntimeState.status.value,
                                activeCore = VpnRuntimeState.activeCore.value,
                            )
                        ) {
                            VpnRuntimeState.appendLog(
                                "[IPC] Ignored stale status=$status (gen=$incomingGen/${observedSessionGen.get()}, req=$incomingReqId/$expectedReqId, core=$coreType)",
                                LogSource.APP,
                            )
                            return
                        }

                        if (incomingGen > 0L) {
                            observedSessionGen.updateAndGet { maxOf(it, incomingGen) }
                        }
                        if (incomingHb > 0L) {
                            lastHeartbeatAtMs.updateAndGet { maxOf(it, incomingHb) }
                        }
                        pendingSnapshotReply?.complete(true)

                        if (intent.hasExtra(EXTRA_IS_ALWAYS_ON) || intent.hasExtra(EXTRA_IS_LOCKDOWN_ENABLED)) {
                            VpnRuntimeState.updateSystemVpnFlags(
                                alwaysOn = intent.getBooleanExtra(EXTRA_IS_ALWAYS_ON, VpnRuntimeState.isAlwaysOn.value),
                                lockdownEnabled = intent.getBooleanExtra(EXTRA_IS_LOCKDOWN_ENABLED, VpnRuntimeState.isLockdownEnabled.value),
                            )
                        }
                        if (intent.hasExtra(EXTRA_CLASH_SECRET)) {
                            VpnRuntimeState.clashApiSecret = intent.getStringExtra(EXTRA_CLASH_SECRET)
                        }
                        if (intent.hasExtra(EXTRA_LOCAL_PROXY_JSON)) {
                            VpnRuntimeState.localProxyConfig = runCatching {
                                intent.getStringExtra(EXTRA_LOCAL_PROXY_JSON)?.let {
                                    stateJson.decodeFromString<LocalProxyConfig>(it)
                                }
                            }.getOrNull()
                        } else if (status == VpnStatus.DISCONNECTED || status == VpnStatus.ERROR || status == VpnStatus.RECONNECTING_BLOCKED) {
                            VpnRuntimeState.localProxyConfig = null
                        }
                        VpnRuntimeState.updateStatus(status, nodeId, nodeName, coreType, error)
                        VpnWidgetUpdater.updateAllAsync(ctx)
                    }
                    ACTION_IPC_TRAFFIC -> {
                        VpnRuntimeState.updateTraffic(
                            CoreTrafficStats(
                                uplinkBytes = intent.getLongExtra(EXTRA_UP_BYTES, 0L),
                                downlinkBytes = intent.getLongExtra(EXTRA_DOWN_BYTES, 0L),
                                uplinkBps = intent.getLongExtra(EXTRA_UP_BPS, 0L),
                                downlinkBps = intent.getLongExtra(EXTRA_DOWN_BPS, 0L),
                            )
                        )
                        val m = intent.getStringExtra(EXTRA_MONTHLY_MONTH).orEmpty()
                        if (m.isNotEmpty()) {
                            VpnRuntimeState.updateMonthlyTraffic(
                                month = m,
                                uplinkBytes = intent.getLongExtra(EXTRA_MONTHLY_UP, 0L),
                                downlinkBytes = intent.getLongExtra(EXTRA_MONTHLY_DOWN, 0L),
                            )
                        }
                    }
                    ACTION_IPC_LOG -> {
                        val line = intent.getStringExtra(EXTRA_LOG_LINE) ?: return
                        VpnRuntimeState.appendFormattedLog(line)
                        when {
                            line.contains("[Xray]") -> XrayAccessLogParser.parse(line)?.let {
                                ConnectionTracker.record(it)
                            }
                            line.contains("[sing-box]") -> SingBoxConnectionLogParser.parse(line)?.let {
                                ConnectionTracker.record(it)
                            }
                        }
                    }
                    ACTION_IPC_CONN -> {
                        val host = intent.getStringExtra(EXTRA_CONN_HOST) ?: return
                        val port = intent.getIntExtra(EXTRA_CONN_PORT, 0)
                        val net = intent.getStringExtra(EXTRA_CONN_NET) ?: "tcp"
                        val (out, rawTag) = VelaTunCoreEngine.normalizeConnectionRouting(
                            intent.getStringExtra(EXTRA_CONN_OUT),
                        )
                        val core = intent.getStringExtra(EXTRA_CONN_CORE) ?: "VelaTUN"
                        ConnectionTracker.record(
                            host = host,
                            port = port,
                            network = net,
                            outbound = out,
                            rawTag = rawTag,
                            core = core,
                        )
                    }
                }
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        hydrateFromPersistedState(ctx)
        verifyHydratedStateAsync(ctx)
    }

    /**
     * Ignores stale DISCONNECTED/ERROR broadcasts from an inactive service process
     * (e.g. during Xray <-> sing-box core switch) so active CONNECTING/CONNECTED/PAUSED
     * state is not overwritten.
     */
    internal fun shouldIgnoreStaleStatus(
        incomingStatus: VpnStatus,
        incomingCore: CoreType?,
        currentStatus: VpnStatus,
        activeCore: CoreType?,
    ): Boolean {
        if (incomingStatus != VpnStatus.DISCONNECTED && incomingStatus != VpnStatus.ERROR) return false
        val currentActive = currentStatus == VpnStatus.CONNECTING ||
            currentStatus == VpnStatus.CONNECTED ||
            currentStatus == VpnStatus.PAUSED ||
            currentStatus == VpnStatus.RECONNECTING_BLOCKED
        val fromOtherCore = incomingCore != null && activeCore != null && incomingCore != activeCore
        return currentActive && fromOtherCore
    }
}
