package com.velavpn.client.ui.components

/**
 * Monochrome two-letter badge code and clean server title with emoji flags removed.
 */
data class BadgeInfo(
    val code: String,
    val cleanTitle: String,
)

/**
 * Converts server node names/metadata containing Unicode flag emojis or country names
 * into monochrome 2-character codes (`FI`, `DE`, `FR`, `ES`, ...) and clean titles.
 * Never mutates persisted DB or URI names — used purely for display and search matching.
 */
object ServerBadgeFormatter {

    private const val REGIONAL_INDICATOR_START = 0x1F1E6
    private const val REGIONAL_INDICATOR_END = 0x1F1FF
    private const val FALLBACK_CODE = "XX"
    private const val FALLBACK_TITLE = "Server"

    /**
     * Stems and full country/city names (>= 4 chars) matched as case-insensitive substrings.
     */
    private val COUNTRY_STEM_TO_ISO: List<Pair<String, String>> = listOf(
        // Popular European & neighboring countries
        "финлянд" to "FI", "finland" to "FI", "helsinki" to "FI", "хельсинк" to "FI",
        "герман" to "DE", "german" to "DE", "deutsch" to "DE", "frankfurt" to "DE", "франкфурт" to "DE", "berlin" to "DE", "берлин" to "DE", "münchen" to "DE", "munich" to "DE",
        "франц" to "FR", "france" to "FR", "paris" to "FR", "париж" to "FR",
        "испан" to "ES", "spain" to "ES", "madrid" to "ES", "мадрид" to "ES", "barcelona" to "ES", "барселон" to "ES",
        "нидерланд" to "NL", "голланд" to "NL", "netherland" to "NL", "holland" to "NL", "amsterdam" to "NL", "амстердам" to "NL",
        "швеци" to "SE", "sweden" to "SE", "stockholm" to "SE", "стокгольм" to "SE",
        "великобритан" to "GB", "англ" to "GB", "united kingdom" to "GB", "britain" to "GB", "london" to "GB", "лондон" to "GB",
        "польш" to "PL", "poland" to "PL", "warsaw" to "PL", "варшав" to "PL",
        "швейцар" to "CH", "switzer" to "CH", "zurich" to "CH", "цюрих" to "CH", "geneva" to "CH", "женев" to "CH",
        "австри" to "AT", "austria" to "AT", "vienna" to "AT", "вена" to "AT",
        "итал" to "IT", "italy" to "IT", "milan" to "IT", "милан" to "IT", "rome" to "IT",
        "чехи" to "CZ", "czech" to "CZ", "prague" to "CZ", "праг" to "CZ",
        "турци" to "TR", "turkey" to "TR", "türkiye" to "TR", "istanbul" to "TR", "стамбул" to "TR",
        "росси" to "RU", "russia" to "RU", "moscow" to "RU", "москв" to "RU", "петербург" to "RU", "питер" to "RU",
        "казахстан" to "KZ", "kazakh" to "KZ", "almaty" to "KZ", "алматы" to "KZ", "astana" to "KZ", "астан" to "KZ",
        "латви" to "LV", "latvia" to "LV", "riga" to "LV", "рига" to "LV",
        "литв" to "LT", "lithuan" to "LT", "vilnius" to "LT", "вильнюс" to "LT",
        "эстон" to "EE", "estonia" to "EE", "tallinn" to "EE", "таллин" to "EE",
        "норвег" to "NO", "norway" to "NO", "oslo" to "NO", "осло" to "NO",
        "дани" to "DK", "denmark" to "DK", "copenhagen" to "DK", "копенгаген" to "DK",
        "ирланд" to "IE", "ireland" to "IE", "dublin" to "IE", "дублин" to "IE",
        "румын" to "RO", "romania" to "RO", "bucharest" to "RO", "бухарест" to "RO",
        "болгар" to "BG", "bulgar" to "BG", "sofia" to "BG", "софи" to "BG",
        "венгр" to "HU", "hungar" to "HU", "budapest" to "HU", "будапешт" to "HU",
        "бельг" to "BE", "belgi" to "BE", "brussels" to "BE", "брюссел" to "BE",
        "португал" to "PT", "portugal" to "PT", "lisbon" to "PT", "лиссабон" to "PT",
        "серби" to "RS", "serbia" to "RS", "belgrade" to "RS", "белград" to "RS",
        "молдов" to "MD", "moldova" to "MD", "кишинев" to "MD",
        "украин" to "UA", "ukrain" to "UA", "kyiv" to "UA", "kiev" to "UA", "киев" to "UA",
        "беларус" to "BY", "belarus" to "BY", "minsk" to "BY", "минск" to "BY",
        "армен" to "AM", "armenia" to "AM", "yerevan" to "AM", "ереван" to "AM",
        "грузи" to "GE", "georgia" to "GE", "tbilisi" to "GE", "тбилис" to "GE",
        "кипр" to "CY", "cyprus" to "CY",
        "люксембург" to "LU", "luxemb" to "LU",
        "словак" to "SK", "slovak" to "SK",
        "словен" to "SI", "sloven" to "SI",
        "греци" to "GR", "greece" to "GR", "athens" to "GR",
        "хорват" to "HR", "croat" to "HR",
        "исланд" to "IS", "iceland" to "IS",
        // Americas, Asia, Middle East, Oceania
        "united states" to "US", "america" to "US", "америк" to "US", "new york" to "US", "los angeles" to "US", "miami" to "US", "dallas" to "US", "seattle" to "US", "chicago" to "US", "ашберн" to "US", "ashburn" to "US",
        "канад" to "CA", "canada" to "CA", "toronto" to "CA", "торонто" to "CA",
        "япон" to "JP", "japan" to "JP", "tokyo" to "JP", "токио" to "JP",
        "сингапур" to "SG", "singapore" to "SG",
        "гонконг" to "HK", "hong kong" to "HK", "hongkong" to "HK",
        "коре" to "KR", "korea" to "KR", "seoul" to "KR", "сеул" to "KR",
        "тайван" to "TW", "taiwan" to "TW",
        "израил" to "IL", "israel" to "IL", "tel aviv" to "IL",
        "дубай" to "AE", "dubai" to "AE", "emirates" to "AE", "эмират" to "AE",
        "австрал" to "AU", "austral" to "AU", "sydney" to "AU", "сидней" to "AU",
        "бразил" to "BR", "brazil" to "BR",
        "инди" to "IN", "india" to "IN", "mumbai" to "IN", "мумбай" to "IN",
        "мексик" to "MX", "mexic" to "MX",
        "аргентин" to "AR", "argentin" to "AR",
        "вьетнам" to "VN", "vietnam" to "VN",
        "таиланд" to "TH", "thailand" to "TH",
        "малайз" to "MY", "malays" to "MY",
        "индонез" to "ID", "indones" to "ID",
    )

    /**
     * Exact short word aliases (matched only as standalone tokens so "Custom" never hits "us").
     */
    private val SHORT_TOKEN_TO_ISO: Map<String, String> = mapOf(
        "сша" to "US",
        "usa" to "US",
        "us" to "US",
        "uk" to "GB",
        "gb" to "GB",
        "оаэ" to "AE",
        "uae" to "AE",
        "ae" to "AE",
        "рф" to "RU",
        "fi" to "FI",
        "de" to "DE",
        "fr" to "FR",
        "es" to "ES",
        "nl" to "NL",
        "se" to "SE",
        "pl" to "PL",
        "ch" to "CH",
        "at" to "AT",
        "it" to "IT",
        "cz" to "CZ",
        "tr" to "TR",
        "ru" to "RU",
        "kz" to "KZ",
        "lv" to "LV",
        "lt" to "LT",
        "ee" to "EE",
        "no" to "NO",
        "dk" to "DK",
        "ie" to "IE",
        "ro" to "RO",
        "bg" to "BG",
        "hu" to "HU",
        "be" to "BE",
        "pt" to "PT",
        "rs" to "RS",
        "md" to "MD",
        "ua" to "UA",
        "by" to "BY",
        "am" to "AM",
        "ge" to "GE",
        "cy" to "CY",
        "lu" to "LU",
        "sk" to "SK",
        "si" to "SI",
        "gr" to "GR",
        "hr" to "HR",
        "is" to "IS",
        "ca" to "CA",
        "jp" to "JP",
        "sg" to "SG",
        "hk" to "HK",
        "kr" to "KR",
        "tw" to "TW",
        "il" to "IL",
        "au" to "AU",
        "br" to "BR",
        "in" to "IN",
        "mx" to "MX",
        "ar" to "AR",
        "vn" to "VN",
        "th" to "TH",
        "my" to "MY",
        "id" to "ID",
    )

    fun resolve(
        name: String,
        countryCode: String? = null,
        flagEmoji: String? = null,
    ): BadgeInfo {
        val (flagFromName, strippedTitle) = extractAndStripFlags(name)
        val cleanTitle = strippedTitle.ifBlank { FALLBACK_TITLE }

        // 1. Flag pair directly inside the node name (highest priority, e.g. "🇫🇮 Финляндия GAMING")
        if (flagFromName != null) {
            return BadgeInfo(code = flagFromName, cleanTitle = cleanTitle)
        }

        // 2. Explicit valid 2-letter countryCode (excluding placeholder XX / ZZ)
        val normalizedCountry = normalizeIsoCode(countryCode)
        if (normalizedCountry != null) {
            return BadgeInfo(code = normalizedCountry, cleanTitle = cleanTitle)
        }

        // 3. Flag pair in the separate flagEmoji field
        val flagFromField = flagEmoji?.let { extractFirstFlagIso(it) }
        if (flagFromField != null) {
            return BadgeInfo(code = flagFromField, cleanTitle = cleanTitle)
        }

        // 4. Country name / city dictionary lookup (RU & EN)
        val dictCode = lookupCountryCode(cleanTitle)
        if (dictCode != null) {
            return BadgeInfo(code = dictCode, cleanTitle = cleanTitle)
        }

        // 5. Fallback: first 2 letters/digits from cleaned title in uppercase (max 2 chars)
        val initials = extractFallbackInitials(strippedTitle)
        return BadgeInfo(
            code = initials ?: FALLBACK_CODE,
            cleanTitle = cleanTitle,
        )
    }

    /**
     * Convenience helper that resolves only the 2-character badge code for a name/country pair.
     */
    fun codeOnly(
        name: String,
        countryCode: String? = null,
        flagEmoji: String? = null,
    ): String = resolve(name, countryCode, flagEmoji).code

    private fun extractFirstFlagIso(text: String): String? {
        var i = 0
        val len = text.length
        while (i < len) {
            val cp1 = Character.codePointAt(text, i)
            val s1 = Character.charCount(cp1)
            val next = i + s1
            if (cp1 in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END && next < len) {
                val cp2 = Character.codePointAt(text, next)
                if (cp2 in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END) {
                    val c1 = ('A'.code + (cp1 - REGIONAL_INDICATOR_START)).toChar()
                    val c2 = ('A'.code + (cp2 - REGIONAL_INDICATOR_START)).toChar()
                    return "$c1$c2"
                }
            }
            i = next
        }
        return null
    }

    /**
     * Removes all Unicode regional indicator flag pairs and invisible joiners/VS16,
     * returning the ISO code of the first encountered flag pair and the collapsed clean string.
     */
    private fun extractAndStripFlags(raw: String): Pair<String?, String> {
        if (raw.isEmpty()) return null to ""
        var firstCode: String? = null
        val sb = StringBuilder(raw.length)
        var i = 0
        val len = raw.length
        while (i < len) {
            val cp1 = Character.codePointAt(raw, i)
            val s1 = Character.charCount(cp1)
            val next = i + s1

            if (cp1 in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END && next < len) {
                val cp2 = Character.codePointAt(raw, next)
                val s2 = Character.charCount(cp2)
                if (cp2 in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END) {
                    if (firstCode == null) {
                        val c1 = ('A'.code + (cp1 - REGIONAL_INDICATOR_START)).toChar()
                        val c2 = ('A'.code + (cp2 - REGIONAL_INDICATOR_START)).toChar()
                        firstCode = "$c1$c2"
                    }
                    i = next + s2
                    continue
                }
            }

            // Skip stray variation selectors / zero-width chars left next to emojis
            if (cp1 == 0xFE0F || cp1 == 0x200B || cp1 == 0x200D) {
                i = next
                continue
            }

            if (cp1 == 0x00A0 || Character.isWhitespace(cp1)) {
                if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') {
                    sb.append(' ')
                }
            } else {
                sb.appendCodePoint(cp1)
            }
            i = next
        }
        return firstCode to sb.toString().trim()
    }

    private fun normalizeIsoCode(raw: String?): String? {
        val code = raw?.trim()?.uppercase().orEmpty()
        if (code.length != 2) return null
        if (code == "XX" || code == "ZZ") return null
        return if (code.all { it in 'A'..'Z' }) code else null
    }

    private fun lookupCountryCode(text: String): String? {
        val lower = text.lowercase()
        for ((stem, iso) in COUNTRY_STEM_TO_ISO) {
            if (lower.contains(stem)) return iso
        }
        val tokens = lower.split(Regex("[^\\p{L}\\p{N}]+"))
        for (token in tokens) {
            if (token.isEmpty()) continue
            SHORT_TOKEN_TO_ISO[token]?.let { return it }
        }
        return null
    }

    private fun extractFallbackInitials(text: String): String? {
        val sb = StringBuilder(2)
        var i = 0
        while (i < text.length && sb.length < 2) {
            val cp = Character.codePointAt(text, i)
            if (Character.isLetterOrDigit(cp)) {
                sb.appendCodePoint(Character.toUpperCase(cp))
            }
            i += Character.charCount(cp)
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }
}
