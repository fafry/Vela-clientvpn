package com.velavpn.client

import com.velavpn.client.core.vpn.ServerListFilter
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.ui.components.BadgeInfo
import com.velavpn.client.ui.components.ServerBadgeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerBadgeFormatterTest {

    @Test
    fun finlandEmojiFlag_convertsToFiCodeAndStripsFlag() {
        val result = ServerBadgeFormatter.resolve("🇫🇮 Финляндия GAMING")
        assertEquals(BadgeInfo(code = "FI", cleanTitle = "Финляндия GAMING"), result)
    }

    @Test
    fun germanRussianName_resolvesDeCodeWithoutChangingTitle() {
        val result = ServerBadgeFormatter.resolve("Германия")
        assertEquals(BadgeInfo(code = "DE", cleanTitle = "Германия"), result)
    }

    @Test
    fun customNodeWithoutCountry_usesFirstTwoAlphanumericUppercase() {
        val result = ServerBadgeFormatter.resolve("Custom Node 1")
        assertEquals(BadgeInfo(code = "CU", cleanTitle = "Custom Node 1"), result)
    }

    @Test
    fun emptyAndSymbolOnlyStrings_returnSafeFallbackWithoutCrash() {
        val empty = ServerBadgeFormatter.resolve("")
        assertEquals("XX", empty.code)
        assertEquals("Server", empty.cleanTitle)

        val spaces = ServerBadgeFormatter.resolve("   \t  ")
        assertEquals("XX", spaces.code)
        assertEquals("Server", spaces.cleanTitle)

        val symbols = ServerBadgeFormatter.resolve("!!! --- ★")
        assertEquals("XX", symbols.code)
        assertEquals("!!! --- ★", symbols.cleanTitle)
    }

    @Test
    fun popularFlagsAndCountryDictionary_resolveIsoCodes() {
        assertEquals(BadgeInfo("DE", "Берлин"), ServerBadgeFormatter.resolve("🇩🇪   Берлин"))
        assertEquals(BadgeInfo("FR", "Париж"), ServerBadgeFormatter.resolve("🇫🇷 Париж"))
        assertEquals(BadgeInfo("ES", "Мадрид"), ServerBadgeFormatter.resolve("🇪🇸 Мадрид"))
        assertEquals("NL", ServerBadgeFormatter.codeOnly("Нидерланды 2"))
        assertEquals("US", ServerBadgeFormatter.codeOnly("США Fast"))
        assertEquals("SE", ServerBadgeFormatter.codeOnly("Швеция"))
        assertEquals("MY", ServerBadgeFormatter.codeOnly("My VPS"))
        assertEquals("GA", ServerBadgeFormatter.codeOnly("Gaming"))
    }

    @Test
    fun explicitCountryCode_usedWhenNoFlagInName() {
        val result = ServerBadgeFormatter.resolve(name = "Ultra Node", countryCode = "fr")
        assertEquals(BadgeInfo("FR", "Ultra Node"), result)
    }

    @Test
    fun serverListFilter_matchesByTwoLetterBadgeCodeAndOriginalName() {
        val node = ServerNodeEntity(
            id = 1L,
            subscriptionId = 1L,
            name = "🇫🇮 Финляндия GAMING",
            flagEmoji = "🇫🇮",
            countryCode = "XX",
            protocol = "VLESS",
            host = "fi.example.com",
            port = 443,
            outboundSpecJson = "{}",
            rawUri = "vless://example",
            latencyMs = 120,
            sortOrder = 0,
        )
        assertTrue(ServerListFilter.matchesQuery(node, "FI"))
        assertTrue(ServerListFilter.matchesQuery(node, "fi"))
        assertTrue(ServerListFilter.matchesQuery(node, "Финляндия"))
        assertTrue(ServerListFilter.matchesQuery(node, "GAMING"))
        assertFalse(ServerListFilter.matchesQuery(node, "DE"))
    }
}
