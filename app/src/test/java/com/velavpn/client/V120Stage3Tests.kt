package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.subscription.QrCodeCodec
import com.velavpn.client.core.vpn.ServerListFilter
import com.velavpn.client.core.vpn.ServerProtocolFilter
import com.velavpn.client.core.vpn.ServerSortOrder
import com.velavpn.client.core.vpn.SplitTunnelPresets
import com.velavpn.client.data.db.ServerNodeEntity
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V120Stage3Tests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun node(
        id: Long,
        subId: Long = 1L,
        name: String,
        host: String = "host$id.example.com",
        protocol: String = "VLESS",
        latencyMs: Int? = null,
        sortOrder: Int = id.toInt(),
        country: String = "DE",
    ): ServerNodeEntity = ServerNodeEntity(
        id = id,
        subscriptionId = subId,
        name = name,
        host = host,
        port = 443,
        protocol = protocol,
        latencyMs = latencyMs,
        sortOrder = sortOrder,
        countryCode = country,
        flagEmoji = "",
        rawUri = "",
        outboundSpecJson = "{}",
    )

    // ── R-05: SplitTunnelPresets ──────────────────────────────────────────────

    @Test
    fun r05SplitTunnelPresetsAddsOnlyInstalledAndAvoidsDuplicates() {
        val installed = setOf(
            "ru.sberbankmobile",
            "ru.rostel",
            "com.example.unrelated",
        )
        val already = setOf("ru.sberbankmobile", "com.custom.app")
        val res = SplitTunnelPresets.applyRuBanksAndGov(already, installed)

        assertEquals(2, res.matchedInstalledCount)
        assertEquals(1, res.addedCount)
        assertEquals(
            setOf("ru.sberbankmobile", "ru.rostel", "com.custom.app"),
            res.selectedPackages,
        )
        assertFalse("ru.alfabank.mobile.android" in res.selectedPackages)
        assertTrue(SplitTunnelPresets.clearAll().isEmpty())
    }

    // ── R-05: ServerListFilter ────────────────────────────────────────────────

    @Test
    fun r05ServerListFilterSearchProtocolSortAndFavoritesFirst() {
        val nodes = listOf(
            node(1, subId = 10, name = "Alpha", host = "alpha.net", protocol = "VLESS", latencyMs = 120, sortOrder = 3),
            node(2, subId = 10, name = "Gamma", host = "gamma.io", protocol = "HYSTERIA2", latencyMs = 45, sortOrder = 1),
            node(3, subId = 20, name = "Beta", host = "beta.org", protocol = "RAW_XRAY", latencyMs = -1, sortOrder = 2),
            node(4, subId = 20, name = "Delta", host = "delta.de", protocol = "VLESS", latencyMs = null, sortOrder = 4),
        )
        val subTitles = mapOf(10L to "Main Sub", 20L to "Backup Sub")
        val favs = setOf(4L)

        // Search by subscription title
        val bySub = ServerListFilter.filterAndSort(nodes, query = "backup", subscriptionTitleBySubId = subTitles)
        assertEquals(listOf(3L, 4L), bySub.map { it.id })

        // Search by host
        val byHost = ServerListFilter.filterAndSort(nodes, query = "gamma.io")
        assertEquals(listOf(2L), byHost.map { it.id })

        // Filter by protocol
        assertEquals(listOf(2L), ServerListFilter.filterAndSort(nodes, protocolFilter = ServerProtocolFilter.HY2).map { it.id })
        assertEquals(listOf(3L), ServerListFilter.filterAndSort(nodes, protocolFilter = ServerProtocolFilter.RAW).map { it.id })
        assertEquals(listOf(4L), ServerListFilter.filterAndSort(nodes, protocolFilter = ServerProtocolFilter.FAVORITES, favoriteIds = favs).map { it.id })

        // Sort PING_ASC: valid > 0 ascending, null next, <= 0 last
        val byPing = ServerListFilter.filterAndSort(nodes, sortOrder = ServerSortOrder.PING_ASC)
        assertEquals(listOf(2L, 1L, 4L, 3L), byPing.map { it.id })

        // Favorites first + NAME_ASC
        val favFirstName = ServerListFilter.filterAndSort(
            nodes,
            sortOrder = ServerSortOrder.NAME_ASC,
            favoritesFirst = true,
            favoriteIds = favs,
        )
        assertEquals(listOf(4L, 1L, 3L, 2L), favFirstName.map { it.id })

        val counts = ServerListFilter.countByFilter(nodes, favs)
        assertEquals(2, counts[ServerProtocolFilter.VLESS])
        assertEquals(1, counts[ServerProtocolFilter.HY2])
        assertEquals(1, counts[ServerProtocolFilter.RAW])
        assertEquals(1, counts[ServerProtocolFilter.FAVORITES])
    }

    // ── R-05: BackupManager Split Tunneling round-trip & backward compat ──────

    @Test
    fun r05BackupRoundTripsSplitTunnelAndHandlesLegacyBackup() {
        val dto = VelaBackupDto(
            splitTunnelMode = "INCLUDE_ONLY_SELECTED",
            splitTunnelPackages = listOf("ru.sberbankmobile", "ru.rostel"),
        )
        val encoded = BackupCodec.encodeBackup(dto, json)
        val decoded = BackupCodec.decodeBackup(encoded, json).getOrThrow()
        assertEquals("INCLUDE_ONLY_SELECTED", decoded.splitTunnelMode)
        assertEquals(listOf("ru.sberbankmobile", "ru.rostel"), decoded.splitTunnelPackages)

        val legacyJson = """{"schemaVersion":1,"appName":"Vela"}"""
        val legacyDecoded = BackupCodec.decodeBackup(legacyJson, json).getOrThrow()
        assertEquals("EXCLUDE_SELECTED", legacyDecoded.splitTunnelMode)
        assertTrue(legacyDecoded.splitTunnelPackages.isEmpty())
    }

    // ── R-06: QrCodeCodec BitMatrix round-trip & safety limits ────────────────

    @Test
    fun r06QrCodeCodecRoundTripsVlessAndHy2AndEnforcesLimits() {
        val vless = "vless://11111111-2222-3333-4444-555555555555@node.example.com:443?security=reality&pbk=PUBKEY&sid=01#DE"
        val hy2 = "hy2://secret@hy2.example.com:8443/?sni=hy2.example.com&obfs=salamander&obfs-password=pw#FI"

        for (payload in listOf(vless, hy2)) {
            val matrix = QrCodeCodec.encodeToBitMatrix(payload, sizePx = 512).getOrThrow()
            val decoded = QrCodeCodec.decodeBitMatrix(matrix)
            assertEquals(payload, decoded)
        }

        // Empty payload fails gracefully
        assertTrue(QrCodeCodec.encodeToBitMatrix("   ").isFailure)

        // Payload > 2200 UTF-8 bytes fails gracefully without throwing WriterException
        val hugePayload = "vless://" + "a".repeat(QrCodeCodec.MAX_QR_PAYLOAD_BYTES + 10)
        val overflow = QrCodeCodec.encodeToBitMatrix(hugePayload)
        assertTrue(overflow.isFailure)
        assertTrue(overflow.exceptionOrNull()?.message?.contains("2200") == true)

        // Downsampling guard against OOM
        assertEquals(1, QrCodeCodec.calculateInSampleSize(1200, 900, maxDimPx = 1600))
        assertEquals(2, QrCodeCodec.calculateInSampleSize(3200, 1800, maxDimPx = 1600))
        assertEquals(4, QrCodeCodec.calculateInSampleSize(4000, 6000, maxDimPx = 1600))
    }
}
