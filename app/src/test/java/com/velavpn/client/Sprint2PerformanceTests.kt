package com.velavpn.client

import com.velavpn.client.core.connections.ConnectionLogBuffer
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VpnRuntimeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Sprint2PerformanceTests {

    @Test
    fun connectionLogBufferDeduplicatesPromotesAndEvictsInOrder() {
        val buf = ConnectionLogBuffer(maxSize = 3)
        buf.record("a.example", 443, "tcp", "PROXY", "proxy", "Xray", timestamp = 1L)
        buf.record("b.example", 443, "tcp", "DIRECT", "direct", "Xray", timestamp = 2L)
        buf.record("c.example", 443, "tcp", "PROXY", "proxy", "Xray", timestamp = 3L)

        // Duplicate A (case-insensitive) should promote to head and increment hitCount.
        buf.record("A.EXAMPLE", 443, "TCP", "proxy", "proxy", "Xray", timestamp = 4L)
        var items = buf.events.value
        assertEquals(listOf("a.example", "c.example", "b.example"), items.map { it.host })
        assertEquals(2, items.first().hitCount)

        // Adding D must evict oldest (b.example).
        buf.record("d.example", 443, "tcp", "PROXY", "proxy", "Xray", timestamp = 5L)
        items = buf.events.value
        assertEquals(listOf("d.example", "a.example", "c.example"), items.map { it.host })

        // Switching to ungrouped keeps recent events and stops merging duplicates.
        buf.setGroupByDomain(false)
        buf.record("d.example", 443, "tcp", "PROXY", "proxy", "Xray", timestamp = 6L)
        items = buf.events.value
        assertEquals(3, items.size)
        assertEquals("d.example", items[0].host)
        assertEquals("d.example", items[1].host)
    }

    @Test
    fun vpnRuntimeStateSkipsRingRetentionWhenLogRelayIsActive() {
        VpnRuntimeState.clearLogs()
        val relayed = mutableListOf<String>()
        val prevRelay = VpnRuntimeState.logRelay
        try {
            VpnRuntimeState.logRelay = { relayed.add(it) }
            VpnRuntimeState.appendLog("relay-only line", LogSource.APP)
            assertEquals(1, relayed.size)
            assertTrue(relayed[0].contains("relay-only line"))
            assertTrue(VpnRuntimeState.logs.value.isEmpty())

            VpnRuntimeState.logRelay = null
            VpnRuntimeState.appendLog("ui line", LogSource.APP)
            assertEquals(1, VpnRuntimeState.logs.value.size)
            assertTrue(VpnRuntimeState.logs.value[0].contains("ui line"))
        } finally {
            VpnRuntimeState.logRelay = prevRelay
            VpnRuntimeState.clearLogs()
        }
    }
}
