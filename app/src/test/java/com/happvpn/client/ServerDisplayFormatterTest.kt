package com.happvpn.client

import com.happvpn.client.ui.components.ServerDisplayFormatter
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerDisplayFormatterTest {

    @Test
    fun stripLeadingFlagEmoji_singleFlagWithSpace() {
        assertEquals("⚡ Германия", ServerDisplayFormatter.stripLeadingFlagEmoji("🇩🇪 ⚡ Германия"))
    }

    @Test
    fun stripLeadingFlagEmoji_duplicateLeadingFlags() {
        assertEquals("⚡ Германия", ServerDisplayFormatter.stripLeadingFlagEmoji("🇩🇪 🇩🇪 ⚡ Германия"))
    }

    @Test
    fun stripLeadingFlagEmoji_adjacentDuplicateFlagsWithoutSpace() {
        assertEquals("USA Fast", ServerDisplayFormatter.stripLeadingFlagEmoji("🇺🇸🇺🇸 USA Fast"))
    }

    @Test
    fun stripLeadingFlagEmoji_nonFlagLeadingEmojiStays() {
        assertEquals("⚡ Германия", ServerDisplayFormatter.stripLeadingFlagEmoji("⚡ Германия"))
    }

    @Test
    fun stripLeadingFlagEmoji_flagOnlyFallsBackToTrimmedFlag() {
        assertEquals("🇩🇪", ServerDisplayFormatter.stripLeadingFlagEmoji("🇩🇪"))
    }

    @Test
    fun stripLeadingFlagEmoji_blankString() {
        assertEquals("", ServerDisplayFormatter.stripLeadingFlagEmoji("   "))
    }

    @Test
    fun formatNodeWithFlag_doesNotDuplicateFlag() {
        assertEquals("🇩🇪 ⚡ Германия", ServerDisplayFormatter.formatNodeWithFlag("🇩🇪", "🇩🇪 ⚡ Германия"))
    }

    @Test
    fun formatNodeWithFlag_blankFlagUsesGlobe() {
        assertEquals("🌐 NL", ServerDisplayFormatter.formatNodeWithFlag("", "🇳🇱 NL"))
    }

    @Test
    fun formatNodeWithFlag_flagOnlyNameDoesNotDuplicate() {
        assertEquals("🇩🇪", ServerDisplayFormatter.formatNodeWithFlag("🇩🇪", "🇩🇪"))
    }

    @Test
    fun formatHwidMiddleEllipsis_longHwid() {
        assertEquals(
            "9297acad…0002141",
            ServerDisplayFormatter.formatHwidMiddleEllipsis("9297acad1234567890abcdef0002141")
        )
    }

    @Test
    fun formatHwidMiddleEllipsis_shortHwidUnchanged() {
        assertEquals("short-id", ServerDisplayFormatter.formatHwidMiddleEllipsis("short-id"))
    }

    @Test
    fun formatLatency_nullAndNonPositiveReturnEmDash() {
        assertEquals("—", ServerDisplayFormatter.formatLatency(null))
        assertEquals("—", ServerDisplayFormatter.formatLatency(0))
    }

    @Test
    fun formatLatency_positiveValueGetsMsSuffix() {
        assertEquals("82ms", ServerDisplayFormatter.formatLatency(82))
    }
}
