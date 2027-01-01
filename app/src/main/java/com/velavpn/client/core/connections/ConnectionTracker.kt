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

    private data class GroupKey(
        val hostLower: String,
        val port: Int,
        val networkLower: String,
        val outboundLower: String,
    )

    private val lock = Any()
    private val idGen = AtomicLong(0L)
    private val groupedMap = LinkedHashMap<GroupKey, ConnectionEvent>(maxSize.coerceAtLeast(16), 0.75f, false)
    private val rawDeque = ArrayDeque<ConnectionEvent>(maxSize.coerceAtLeast(16))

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
            if (_groupByDomain.value == enabled) return
            _groupByDomain.value = enabled
            if (enabled) {
                groupedMap.clear()
                for (ev in rawDeque.asReversed()) {
                    val key = GroupKey(
                        hostLower = ev.host.lowercase(),
                        port = ev.port,
                        networkLower = ev.network.trim().lowercase(),
                        outboundLower = ev.outbound.lowercase(),
                    )
                    val prev = groupedMap.remove(key)
                    groupedMap[key] = if (prev != null) {
                        prev.copy(
                            rawTag = ev.rawTag.ifBlank { prev.rawTag },
                            core = ev.core,
                            timestamp = maxOf(prev.timestamp, ev.timestamp),
                            hitCount = prev.hitCount + ev.hitCount,
                        )
                    } else {
                        ev
                    }
                }
                trimGroupedLocked()
                _events.value = groupedSnapshotLocked()
            } else {
                rawDeque.clear()
                for (ev in groupedMap.values) {
                    rawDeque.addFirst(ev)
                }
                while (rawDeque.size > maxSize) rawDeque.removeLast()
                _events.value = ArrayList(rawDeque)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            groupedMap.clear()
            rawDeque.clear()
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
            if (_groupByDomain.value) {
                val key = GroupKey(
                    hostLower = cleanHost.lowercase(),
                    port = port,
                    networkLower = network.trim().lowercase(),
                    outboundLower = outbound.lowercase(),
                )
                val existing = groupedMap.remove(key)
                val entry = if (existing != null) {
                    existing.copy(
                        port = port,
                        network = network,
                        rawTag = rawTag.ifBlank { existing.rawTag },
                        core = core,
                        timestamp = timestamp,
                        hitCount = existing.hitCount + 1,
                    )
                } else {
                    newEvent(cleanHost, port, network, outbound, rawTag, core, timestamp)
                }
                // Re-insert at tail (newest) for O(1) LRU promotion.
                groupedMap[key] = entry
                trimGroupedLocked()
                _events.value = groupedSnapshotLocked()
            } else {
                rawDeque.addFirst(newEvent(cleanHost, port, network, outbound, rawTag, core, timestamp))
                while (rawDeque.size > maxSize) {
                    rawDeque.removeLast()
                }
                _events.value = ArrayList(rawDeque)
            }
        }
    }

    private fun trimGroupedLocked() {
        val it = groupedMap.entries.iterator()
        while (groupedMap.size > maxSize && it.hasNext()) {
            it.next()
            it.remove()
        }
    }

    private fun groupedSnapshotLocked(): List<ConnectionEvent> {
        val list = ArrayList<ConnectionEvent>(groupedMap.size)
        for (ev in groupedMap.values) {
            list.add(ev)
        }
        list.reverse()
        return list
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
