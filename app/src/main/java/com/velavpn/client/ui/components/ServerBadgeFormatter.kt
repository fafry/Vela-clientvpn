package com.velavpn.client.ui.components

/**
 * Display badge metadata for a VPN server row or card.
 * - [flagEmoji]: Unicode flag emoji (e.g. "🇫🇮") when country is known, or `null` otherwise.
 * - [countryCode]: 2-letter uppercase ISO code (e.g. "FI") when country is known, or `null`.
 * - [fallbackCode]: 1–2 uppercase alphanumeric characters (or "XX") shown when [flagEmoji] is `null`.
 * - [cleanTitle]: Server title with flag emojis and redundant whitespace removed (DB/URI `name` stays untouched).
 */
data class BadgeInfo(
    val flagEmoji: String?,
    val countryCode: String?,
    val fallbackCode: String,
    val cleanTitle: String,
) {
    /** Convenience code for search/compatibility consumers: ISO country code if known, else [fallbackCode]. */
    val code: String
        get() = countryCode ?: fallbackCode
}

/**
 * Extracts or resolves country flags (Unicode Regional Indicator pairs) and clean titles
 * from server names and metadata without ever mutating persisted DB/URI names.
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
     * Exact uppercase 2-letter ISO codes accepted as prefixes (`FI-`, `DE `, `MY_`, ...)
     * or standalone uppercase tokens (`FI`, `DE`, `MY`, ...).
     * Never matches mixed-case or lowercase English words like `"My"`, `"in"`, `"no"`, `"be"`.
     */
    private val UPPERCASE_ISO_CODES: Map<String, String> = mapOf(
        "FI" to "FI", "DE" to "DE", "FR" to "FR", "ES" to "ES", "NL" to "NL",
        "US" to "US", "SE" to "SE", "GB" to "GB", "UK" to "GB", "JP" to "JP",
        "TR" to "TR", "PL" to "PL", "KZ" to "KZ", "SG" to "SG", "CA" to "CA",
        "CH" to "CH", "AT" to "AT", "CZ" to "CZ", "LV" to "LV", "EE" to "EE",
        "LT" to "LT", "RU" to "RU", "HK" to "HK", "NO" to "NO", "DK" to "DK",
        "IE" to "IE", "RO" to "RO", "BG" to "BG", "HU" to "HU", "BE" to "BE",
        "PT" to "PT", "RS" to "RS", "MD" to "MD", "UA" to "UA", "BY" to "BY",
        "AM" to "AM", "GE" to "GE", "CY" to "CY", "LU" to "LU", "SK" to "SK",
        "SI" to "SI", "GR" to "GR", "HR" to "HR", "IS" to "IS", "IT" to "IT",
        "KR" to "KR", "TW" to "TW", "IL" to "IL", "AE" to "AE", "AU" to "AU",
        "BR" to "BR", "IN" to "IN", "MX" to "MX", "AR" to "AR", "VN" to "VN",
        "TH" to "TH", "MY" to "MY", "ID" to "ID",
    )

    /**
     * Case-insensitive standalone token aliases (unambiguous abbreviations only).
     */
    private val SHORT_TOKEN_TO_ISO: Map<String, String> = mapOf(
        "сша" to "US",
        "usa" to "US",
        "оаэ" to "AE",
        "uae" to "AE",
        "рф" to "RU",
    )

    private val LEADING_ISO_PREFIX_REGEX = Regex("^([A-Z]{2})(?:[\\s\\-_:·|]+|$)")

    fun resolve(
        name: String,
        countryCode: String? = null,
        flagEmoji: String? = null,
    ): BadgeInfo {
        val (flagIsoFromName, strippedTitle) = extractAndStripFlags(name)
        val cleanTitle = strippedTitle.ifBlank { FALLBACK_TITLE }
        val fallbackCode = extractFallbackInitials(strippedTitle) ?: FALLBACK_CODE

        // 1. Flag pair directly inside the node name (highest priority, e.g. "🇫🇮 Финляндия GAMING")
        if (flagIsoFromName != null) {
            return BadgeInfo(
                flagEmoji = isoToFlagEmoji(flagIsoFromName),
                countryCode = flagIsoFromName,
                fallbackCode = fallbackCode,
                cleanTitle = cleanTitle,
            )
        }

        // 2. Explicit valid 2-letter countryCode (excluding placeholder XX / ZZ)
        val explicitIso = normalizeIsoCode(countryCode)
        if (explicitIso != null) {
            return BadgeInfo(
                flagEmoji = isoToFlagEmoji(explicitIso),
                countryCode = explicitIso,
                fallbackCode = fallbackCode,
                cleanTitle = cleanTitle,
            )
        }

        // 3. Flag pair in the separate flagEmoji field
        val fieldIso = flagEmoji?.let { extractFirstFlagIso(it) }
        if (fieldIso != null) {
            return BadgeInfo(
                flagEmoji = isoToFlagEmoji(fieldIso),
                countryCode = fieldIso,
                fallbackCode = fallbackCode,
                cleanTitle = cleanTitle,
            )
        }

        // 4. Leading ISO prefix like "FI-", "DE ", "FR_" (checked against known ISO map)
        val prefixIso = extractLeadingIsoPrefix(cleanTitle)
        if (prefixIso != null) {
            return BadgeInfo(
                flagEmoji = isoToFlagEmoji(prefixIso),
                countryCode = prefixIso,
                fallbackCode = fallbackCode,
                cleanTitle = cleanTitle,
            )
        }

        // 5. Country name / city dictionary lookup (RU & EN)
        val dictIso = lookupCountryCode(cleanTitle)
        if (dictIso != null) {
            return BadgeInfo(
                flagEmoji = isoToFlagEmoji(dictIso),
                countryCode = dictIso,
                fallbackCode = fallbackCode,
                cleanTitle = cleanTitle,
            )
        }

        // 6. Unknown country -> no emoji flag, crisp 2-char alphanumeric fallback code
        return BadgeInfo(
            flagEmoji = null,
            countryCode = null,
            fallbackCode = fallbackCode,
            cleanTitle = cleanTitle,
        )
    }

    /**
     * Convenience helper returning the 2-letter ISO code when known, else fallbackCode.
     */
    fun codeOnly(
        name: String,
        countryCode: String? = null,
        flagEmoji: String? = null,
    ): String = resolve(name, countryCode, flagEmoji).code

    /**
     * Converts a 2-letter uppercase ISO 3166-1 alpha-2 code (e.g. "FI") into a Unicode flag emoji ("🇫🇮").
     */
    fun isoToFlagEmoji(isoCode: String): String? {
        val code = isoCode.trim().uppercase()
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return null
        val cp1 = REGIONAL_INDICATOR_START + (code[0] - 'A')
        val cp2 = REGIONAL_INDICATOR_START + (code[1] - 'A')
        return String(Character.toChars(cp1)) + String(Character.toChars(cp2))
    }

    private fun extractLeadingIsoPrefix(text: String): String? {
        val m = LEADING_ISO_PREFIX_REGEX.find(text) ?: return null
        return UPPERCASE_ISO_CODES[m.groupValues[1]]
    }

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
        val normalized = if (code == "UK") "GB" else code
        return if (normalized.all { it in 'A'..'Z' }) normalized else null
    }

    private fun lookupCountryCode(text: String): String? {
        val lower = text.lowercase()
        for ((stem, iso) in COUNTRY_STEM_TO_ISO) {
            if (lower.contains(stem)) return iso
        }
        val rawTokens = text.split(Regex("[^\\p{L}\\p{N}]+"))
        for (token in rawTokens) {
            if (token.isEmpty()) continue
            SHORT_TOKEN_TO_ISO[token.lowercase()]?.let { return it }
            UPPERCASE_ISO_CODES[token]?.let { return it }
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
