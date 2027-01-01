package com.velavpn.client.core.vpn

import com.velavpn.client.core.connections.ConnectionTracker
import com.velavpn.client.data.prefs.CoreType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class VpnStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    PAUSED,
    DISCONNECTING,
    /** Kill Switch holds a blocking blackhole TUN until reconnect succeeds or user stops VPN. */
    RECONNECTING_BLOCKED,
    ERROR,
}

object KillSwitchPolicy {
    /**
     * Pure state transition helper for soft Kill Switch behavior on core error.
     */
    fun nextStatusOnError(
        killSwitchEnabled: Boolean,
        explicitlyStopped: Boolean,
        explicitlyPaused: Boolean,
    ): VpnStatus = if (killSwitchEnabled && !explicitlyStopped && !explicitlyPaused) {
        VpnStatus.RECONNECTING_BLOCKED
    } else {
        VpnStatus.ERROR
    }

    /**
     * Explicit stop (`ACTION_STOP` / `onRevoke()`) always releases the blocking TUN immediately.
     */
    fun nextStatusOnExplicitStop(): VpnStatus = VpnStatus.DISCONNECTED
}

enum class LogSource(val tag: String) {
    SING_BOX("[sing-box]"),
    XRAY("[Xray]"),
    TUN2SOCKS("[tun2socks]"),
    APP("[app]"),
}

object VpnRuntimeState {
    private const val MAX_LOGS = 400

    private val _status = MutableStateFlow(VpnStatus.DISCONNECTED)
    val status: StateFlow<VpnStatus> = _status.asStateFlow()

    private val _activeCore = MutableStateFlow<CoreType?>(null)
    val activeCore: StateFlow<CoreType?> = _activeCore.asStateFlow()

    private val _connectedSinceMs = MutableStateFlow<Long?>(null)
    val connectedSinceMs: StateFlow<Long?> = _connectedSinceMs.asStateFlow()

    private val _activeNodeId = MutableStateFlow<Long?>(null)
    val activeNodeId: StateFlow<Long?> = _activeNodeId.asStateFlow()

    private val _activeNodeName = MutableStateFlow<String?>(null)
    val activeNodeName: StateFlow<String?> = _activeNodeName.asStateFlow()

    private val _rxBytesPerSec = MutableStateFlow(0L)
    val rxBytesPerSec: StateFlow<Long> = _rxBytesPerSec.asStateFlow()

    private val _txBytesPerSec = MutableStateFlow(0L)
    val txBytesPerSec: StateFlow<Long> = _txBytesPerSec.asStateFlow()

    private val _totalRxBytes = MutableStateFlow(0L)
    val totalRxBytes: StateFlow<Long> = _totalRxBytes.asStateFlow()

    private val _totalTxBytes = MutableStateFlow(0L)
    val totalTxBytes: StateFlow<Long> = _totalTxBytes.asStateFlow()

    private val _monthlyTrafficMonth = MutableStateFlow("")
    val monthlyTrafficMonth: StateFlow<String> = _monthlyTrafficMonth.asStateFlow()

    private val _monthlyRxBytes = MutableStateFlow(0L)
    val monthlyRxBytes: StateFlow<Long> = _monthlyRxBytes.asStateFlow()

    private val _monthlyTxBytes = MutableStateFlow(0L)
    val monthlyTxBytes: StateFlow<Long> = _monthlyTxBytes.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _lastCrashText = MutableStateFlow<String?>(null)
    val lastCrashText: StateFlow<String?> = _lastCrashText.asStateFlow()

    private val _isKillSwitchBlocking = MutableStateFlow(false)
    val isKillSwitchBlocking: StateFlow<Boolean> = _isKillSwitchBlocking.asStateFlow()

    private val _isAlwaysOn = MutableStateFlow(false)
    val isAlwaysOn: StateFlow<Boolean> = _isAlwaysOn.asStateFlow()

    private val _isLockdownEnabled = MutableStateFlow(false)
    val isLockdownEnabled: StateFlow<Boolean> = _isLockdownEnabled.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    @Volatile
    var clashApiSecret: String? = null

    @Volatile
    var isAmneziaWgDirectL3: Boolean = false

    @Volatile
    var localProxyConfig: LocalProxyConfig? = null

    @Volatile
    var statusRelay: ((VpnStatus, Long?, String?, CoreType?, String?) -> Unit)? = null

    @Volatile
    var trafficRelay: ((CoreTrafficStats) -> Unit)? = null

    @Volatile
    var logRelay: ((String) -> Unit)? = null

    @Volatile
    var connectionRelay: ((host: String, port: Int, network: String, outbound: String, core: String) -> Unit)? = null

    fun recordConnection(
        host: String,
        port: Int,
        network: String,
        outbound: String,
        core: String = "VelaTUN",
    ) {
        val (normOutbound, normRawTag) = VelaTunCoreEngine.normalizeConnectionRouting(outbound)
        val relay = connectionRelay
        if (relay != null) {
            relay.invoke(host, port, network, normOutbound, core)
        } else {
            ConnectionTracker.record(
                host = host,
                port = port,
                network = network,
                outbound = normOutbound,
                rawTag = normRawTag,
                core = core,
            )
        }
    }

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun setLastCrash(text: String?) {
        _lastCrashText.value = text?.takeIf { it.isNotBlank() }
    }

    fun updateSystemVpnFlags(alwaysOn: Boolean, lockdownEnabled: Boolean) {
        _isAlwaysOn.value = alwaysOn
        _isLockdownEnabled.value = lockdownEnabled
    }

    fun updateMonthlyTraffic(month: String, uplinkBytes: Long, downlinkBytes: Long) {
        _monthlyTrafficMonth.value = month
        _monthlyTxBytes.value = uplinkBytes.coerceAtLeast(0L)
        _monthlyRxBytes.value = downlinkBytes.coerceAtLeast(0L)
    }

    fun updateStatus(
        newStatus: VpnStatus,
        nodeId: Long? = _activeNodeId.value,
        nodeName: String? = _activeNodeName.value,
        coreType: CoreType? = _activeCore.value,
        error: String? = null,
    ) {
        _status.value = newStatus
        _isKillSwitchBlocking.value = newStatus == VpnStatus.RECONNECTING_BLOCKED
        if (nodeId != null) _activeNodeId.value = nodeId
        if (nodeName != null) _activeNodeName.value = nodeName
        if (coreType != null) _activeCore.value = coreType
        _lastError.value = error
        when (newStatus) {
            VpnStatus.CONNECTED -> if (_connectedSinceMs.value == null) {
                _connectedSinceMs.value = System.currentTimeMillis()
            }
            VpnStatus.RECONNECTING_BLOCKED -> {
                _connectedSinceMs.value = null
                _rxBytesPerSec.value = 0L
                _txBytesPerSec.value = 0L
                _totalRxBytes.value = 0L
                _totalTxBytes.value = 0L
                clashApiSecret = null
                localProxyConfig = null
            }
            VpnStatus.PAUSED -> {
                _connectedSinceMs.value = null
                _rxBytesPerSec.value = 0L
                _txBytesPerSec.value = 0L
                _totalRxBytes.value = 0L
                _totalTxBytes.value = 0L
            }
            VpnStatus.DISCONNECTED, VpnStatus.ERROR -> {
                _connectedSinceMs.value = null
                _rxBytesPerSec.value = 0L
                _txBytesPerSec.value = 0L
                _totalRxBytes.value = 0L
                _totalTxBytes.value = 0L
                if (newStatus == VpnStatus.DISCONNECTED) {
                    _activeCore.value = null
                }
                clashApiSecret = null
                localProxyConfig = null
            }
            else -> Unit
        }
        statusRelay?.invoke(newStatus, nodeId, nodeName, coreType, error)
    }

    fun updateTraffic(stats: CoreTrafficStats) {
        _rxBytesPerSec.value = stats.downlinkBps.coerceAtLeast(0L)
        _txBytesPerSec.value = stats.uplinkBps.coerceAtLeast(0L)
        _totalRxBytes.value = stats.downlinkBytes.coerceAtLeast(0L)
        _totalTxBytes.value = stats.uplinkBytes.coerceAtLeast(0L)
        trafficRelay?.invoke(stats)
    }

    fun updateSpeed(rxBps: Long, txBps: Long) {
        _rxBytesPerSec.value = rxBps.coerceAtLeast(0L)
        _txBytesPerSec.value = txBps.coerceAtLeast(0L)
    }

    private val logsLock = Any()
    private val logsRing = ArrayDeque<String>(MAX_LOGS)

    fun appendLog(message: String, source: LogSource = LogSource.APP) {
        val stamp = synchronized(timeFormat) { timeFormat.format(Date()) }
        val prefixed = if (
            message.startsWith("[sing-box]") ||
            message.startsWith("[Xray]") ||
            message.startsWith("[tun2socks]") ||
            message.startsWith("[app]")
        ) {
            "[$stamp] $message"
        } else {
            "[$stamp] ${source.tag} $message"
        }
        val relay = logRelay
        if (relay != null) {
            relay.invoke(prefixed)
        } else {
            appendFormattedLog(prefixed)
        }
    }

    fun appendFormattedLog(prefixed: String) {
        // Relay-only processes (:xray, :singbox, :vpn) forward directly without retaining 400-line copies.
        if (logRelay != null) return
        val snapshot = synchronized(logsLock) {
            if (logsRing.size >= MAX_LOGS) {
                logsRing.removeFirst()
            }
            logsRing.addLast(prefixed)
            ArrayList(logsRing)
        }
        _logs.value = snapshot
    }

    fun clearLogs() {
        synchronized(logsLock) {
            logsRing.clear()
        }
        _logs.value = emptyList()
    }
}
