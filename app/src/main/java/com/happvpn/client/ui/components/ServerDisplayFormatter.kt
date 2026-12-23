package com.happvpn.client.ui.components

object ServerDisplayFormatter {

    private const val FALLBACK_FLAG = "🌐"
    private const val ELLIPSIS = "…"
    private const val EM_DASH = "—"

    private const val REGIONAL_INDICATOR_START = 0x1F1E6
    private const val REGIONAL_INDICATOR_END = 0x1F1FF

    /**
     * Strips one or more leading Unicode regional indicator flag pairs (e.g. 🇩🇪 or 🇩🇪 🇩🇪)
     * and any spaces / zero-width / variation selector characters following them.
     *
     * Implemented with a plain code point loop (no regex) so behaviour is identical
     * on every JVM and Android API level: surrogate pairs are decoded into full
     * Unicode code points by [Character.codePointAt].
     *
     * If stripping produces an empty/blank string, falls back to `name.trim()`.
     */
    fun stripLeadingFlagEmoji(name: String): String {
        val source = name.trim()
        val len = source.length
        var index = 0

        while (index < len) {
            val cp1 = Character.codePointAt(source, index)
            val step1 = Character.charCount(cp1)
            if (cp1 < REGIONAL_INDICATOR_START || cp1 > REGIONAL_INDICATOR_END) break

            val next = index + step1
            if (next >= len) break

            val cp2 = Character.codePointAt(source, next)
            val step2 = Character.charCount(cp2)
            if (cp2 < REGIONAL_INDICATOR_START || cp2 > REGIONAL_INDICATOR_END) break

            // Consumed one flag pair.
            index = next + step2

            // Skip trailing whitespace / invisible characters after the pair.
            while (index < len) {
                val cp = Character.codePointAt(source, index)
                val step = Character.charCount(cp)
                if (isSkippable(cp)) {
                    index += step
                } else {
                    break
                }
            }
        }

        val stripped = source.substring(index).trim()
        return if (stripped.isBlank()) source else stripped
    }

    private fun isSkippable(cp: Int): Boolean {
        return Character.isWhitespace(cp) ||
            cp == 0x00A0 || // no-break space
            cp == 0xFE0F || // variation selector-16
            cp == 0x200B || // zero width space
            cp == 0x200D    // zero width joiner
    }

    /**
     * Combines an explicit flag icon/emoji with a cleaned node name so the flag is never duplicated.
     * If the cleaned name is blank or equals the flag, returns just the flag.
     */
    fun formatNodeWithFlag(flagEmoji: String, name: String): String {
        val flag = if (flagEmoji.isBlank()) FALLBACK_FLAG else flagEmoji.trim()
        val cleaned = stripLeadingFlagEmoji(name)
        return if (cleaned.isBlank() || cleaned == flag) flag else "$flag $cleaned"
    }

    /**
     * Formats a long HWID string into a single-line middle-ellipsized string,
     * e.g. "9297acad…0002141".
     */
    fun formatHwidMiddleEllipsis(hwid: String, head: Int = 8, tail: Int = 7): String {
        val trimmed = hwid.trim()
        val safeHead = head.coerceAtLeast(0)
        val safeTail = tail.coerceAtLeast(0)
        if (trimmed.length <= safeHead + safeTail + 1) return trimmed
        val headPart = trimmed.substring(0, safeHead)
        val tailPart = trimmed.substring(trimmed.length - safeTail)
        return "$headPart$ELLIPSIS$tailPart"
    }

    /**
     * Formats latency ms for display: null or <= 0 -> "—", otherwise "${latencyMs}ms".
     */
    fun formatLatency(latencyMs: Int?): String {
        if (latencyMs == null || latencyMs <= 0) return EM_DASH
        return "${latencyMs}ms"
    }
}
