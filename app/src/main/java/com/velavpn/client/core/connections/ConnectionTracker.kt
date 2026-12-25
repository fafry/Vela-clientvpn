package com.velavpn.client.core.connections

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

const val MAX_CONNECTION_EVENTS = 300

@Immutable
data class ConnectionEvent(
    val id: Long,
    val host: String,
    val port: Int,
    val network: String,
    val outbound: String,
    val rawTag: String,
    val core: String,
    val timestamp: Long,
    val hitCount: Int = 1,
)

class ConnectionLogBuffer(private val maxSize: Int = MAX_CONNECTION_EVENTS) {

    private val lock = Any()
    private val idGen = AtomicLong(0L)

    private val _events = MutableStateFlow<List<ConnectionEvent>>(emptyList())
    val events: StateFlow<List<ConnectionEvent>> = _events.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _groupByDomain = MutableStateFlow(true)
    val groupByDomain: StateFlow<Boolean> = _groupByDomain.asStateFlow()

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
    }

    fun setGroupByDomain(enabled: Boolean) {
        synchronized(lock) {
            _groupByDomain.value = enabled
        }
    }

    fun clear() {
        synchronized(lock) {
            _events.value = emptyList()
        }
    }

    fun record(
        host: String,
        port: Int,
        network: String,
        outbound: String,
        rawTag: String,
        core: String,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        if (_isPaused.value) return
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || isLoopbackHost(cleanHost)) return

        synchronized(lock) {
            val current = _events.value
            val next = if (_groupByDomain.value) {
                val lowerHost = cleanHost.lowercase()
                val lowerOutbound = outbound.lowercase()
                val lowerNetwork = network.trim().lowercase()
                val existing = current.firstOrNull {
                    it.host.lowercase() == lowerHost &&
                        it.outbound.lowercase() == lowerOutbound &&
                        it.network.trim().lowercase() == lowerNetwork &&
                        it.port == port
                }
                if (existing != null) {
                    val merged = existing.copy(
                        port = port,
                        network = network,
                        rawTag = rawTag.ifBlank { existing.rawTag },
                        core = core,
                        timestamp = timestamp,
                        hitCount = existing.hitCount + 1,
                    )
                    listOf(merged) + current.filter { it !== existing }
                } else {
                    listOf(newEvent(cleanHost, port, network, outbound, rawTag, core, timestamp)) + current
                }
            } else {
                listOf(newEvent(cleanHost, port, network, outbound, rawTag, core, timestamp)) + current
            }
            _events.value = next.take(maxSize)
        }
    }

    fun record(event: ConnectionEvent) {
        record(
            host = event.host,
            port = event.port,
            network = event.network,
            outbound = event.outbound,
            rawTag = event.rawTag,
            core = event.core,
            timestamp = event.timestamp,
        )
    }

    private fun newEvent(
        host: String,
        port: Int,
        network: String,
        outbound: String,
        rawTag: String,
        core: String,
        timestamp: Long,
    ): ConnectionEvent = ConnectionEvent(
        id = idGen.incrementAndGet(),
        host = host,
        port = port,
        network = network,
        outbound = outbound,
        rawTag = rawTag,
        core = core,
        timestamp = timestamp,
    )
}

object ConnectionTracker {
    private val buffer = ConnectionLogBuffer(MAX_CONNECTION_EVENTS)

    val events: StateFlow<List<ConnectionEvent>> get() = buffer.events
    val isPaused: StateFlow<Boolean> get() = buffer.isPaused
    val groupByDomain: StateFlow<Boolean> get() = buffer.groupByDomain

    fun setPaused(paused: Boolean) = buffer.setPaused(paused)
    fun setGroupByDomain(enabled: Boolean) = buffer.setGroupByDomain(enabled)
    fun clear() = buffer.clear()

    fun record(
        host: String,
        port: Int,
        network: String,
        outbound: String,
        rawTag: String,
        core: String,
        timestamp: Long = System.currentTimeMillis(),
    ) = buffer.record(host, port, network, outbound, rawTag, core, timestamp)

    fun record(event: ConnectionEvent) = buffer.record(event)
}
