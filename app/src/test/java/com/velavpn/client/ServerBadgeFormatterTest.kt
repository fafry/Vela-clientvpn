package com.velavpn.client

import com.velavpn.client.core.vpn.ServerListFilter
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.ui.components.ServerBadgeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerBadgeFormatterTest {

    @Test
    fun finlandEmojiFlag_extractsFlagAndCodeWithoutDuplicate() {
        val result = ServerBadgeFormatter.resolve("🇫🇮 Финляндия GAMING")
        assertEquals("🇫🇮", result.flagEmoji)
        assertEquals("FI", result.countryCode)
        assertEquals("Финляндия GAMING", result.cleanTitle)
    }

    @Test
    fun germanyRussianName_generatesFlagAndIsoCode() {
        val result = ServerBadgeFormatter.resolve("Германия")
        assertEquals("🇩🇪", result.flagEmoji)
        assertEquals("DE", result.countryCode)
        assertEquals("Германия", result.cleanTitle)
    }

    @Test
    fun franceRussianName_generatesFlagAndIsoCode() {
        val result = ServerBadgeFormatter.resolve("Франция")
        assertEquals("🇫🇷", result.flagEmoji)
        assertEquals("FR", result.countryCode)
        assertEquals("Франция", result.cleanTitle)
    }

    @Test
    fun customNodeWithoutCountry_returnsNullFlagAndFallbackCode() {
        val result = ServerBadgeFormatter.resolve("Custom Node 1")
        assertNull(result.flagEmoji)
        assertNull(result.countryCode)
        assertEquals("CU", result.fallbackCode)
        assertEquals("Custom Node 1", result.cleanTitle)
    }

    @Test
    fun emptyAndSymbolOnlyStrings_returnSafeFallbackWithoutCrash() {
        val empty = ServerBadgeFormatter.resolve("")
        assertNull(empty.flagEmoji)
        assertNull(empty.countryCode)
        assertEquals("XX", empty.fallbackCode)
        assertEquals("Server", empty.cleanTitle)

        val spaces = ServerBadgeFormatter.resolve("   \t  ")
        assertNull(spaces.flagEmoji)
        assertEquals("XX", spaces.fallbackCode)
        assertEquals("Server", spaces.cleanTitle)

        val symbols = ServerBadgeFormatter.resolve("!!! --- ★")
        assertNull(symbols.flagEmoji)
        assertEquals("XX", symbols.fallbackCode)
        assertEquals("!!! --- ★", symbols.cleanTitle)
    }

    @Test
    fun isoPrefixAndPopularDictionary_resolveFlagEmoji() {
        val fiPrefix = ServerBadgeFormatter.resolve("FI-Helsinki")
        assertEquals("🇫🇮", fiPrefix.flagEmoji)
        assertEquals("FI", fiPrefix.countryCode)

        val dePrefix = ServerBadgeFormatter.resolve("DE Frankfurt")
        assertEquals("🇩🇪", dePrefix.flagEmoji)
        assertEquals("DE", dePrefix.countryCode)

        val myVps = ServerBadgeFormatter.resolve("My Custom VPS")
        assertNull(myVps.flagEmoji)
        assertEquals("MY", myVps.fallbackCode)

        assertEquals("🇪🇸", ServerBadgeFormatter.resolve("Испания").flagEmoji)
        assertEquals("🇳🇱", ServerBadgeFormatter.resolve("Нидерланды").flagEmoji)
        assertEquals("🇺🇸", ServerBadgeFormatter.resolve("США").flagEmoji)
        assertEquals("🇸🇪", ServerBadgeFormatter.resolve("Швеция").flagEmoji)
        assertEquals("🇬🇧", ServerBadgeFormatter.resolve("Великобритания").flagEmoji)
        assertEquals("🇯🇵", ServerBadgeFormatter.resolve("Япония").flagEmoji)
        assertEquals("🇹🇷", ServerBadgeFormatter.resolve("Турция").flagEmoji)
        assertEquals("🇵🇱", ServerBadgeFormatter.resolve("Польша").flagEmoji)
        assertEquals("🇰🇿", ServerBadgeFormatter.resolve("Казахстан").flagEmoji)
        assertEquals("🇸🇬", ServerBadgeFormatter.resolve("Сингапур").flagEmoji)
        assertEquals("🇨🇦", ServerBadgeFormatter.resolve("Канада").flagEmoji)
        assertEquals("🇨🇭", ServerBadgeFormatter.resolve("Швейцария").flagEmoji)
        assertEquals("🇦🇹", ServerBadgeFormatter.resolve("Австрия").flagEmoji)
        assertEquals("🇨🇿", ServerBadgeFormatter.resolve("Чехия").flagEmoji)
        assertEquals("🇱🇻", ServerBadgeFormatter.resolve("Латвия").flagEmoji)
        assertEquals("🇪🇪", ServerBadgeFormatter.resolve("Эстония").flagEmoji)
        assertEquals("🇱🇹", ServerBadgeFormatter.resolve("Литва").flagEmoji)
        assertEquals("🇷🇺", ServerBadgeFormatter.resolve("Россия").flagEmoji)
        assertEquals("🇭🇰", ServerBadgeFormatter.resolve("Гонконг").flagEmoji)
    }

    @Test
    fun serverListFilter_matchesByOriginalNameCountryAndIsoCode() {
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
        assertTrue(ServerListFilter.matchesQuery(node, "🇫🇮"))
        assertFalse(ServerListFilter.matchesQuery(node, "DE"))
    }
}
