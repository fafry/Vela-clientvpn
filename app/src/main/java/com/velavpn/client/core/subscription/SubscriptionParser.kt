package com.velavpn.client.core.subscription

import com.velavpn.client.core.nativebridge.RustCoreBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder

/* ------------------------------------------------------------------ */
/* Country flags                                                       */
/* ------------------------------------------------------------------ */

object CountryFlagResolver {

    private const val RI_START = 0x1F1E6
    private const val RI_END = 0x1F1FF

    private val TAG_MAP: List<Pair<List<String>, String>> = listOf(
        listOf("DE", "DEU", "GERMANY", "DEUTSCHLAND", "FRANKFURT", "BERLIN", "MUNICH", "HAMBURG", "ГЕРМАН", "ФРАНКФУРТ", "БЕРЛИН", "МЮНХЕН") to "DE",
        listOf("NL", "NLD", "NETHERLANDS", "NETHERLAND", "HOLLAND", "AMSTERDAM", "ROTTERDAM", "НИДЕРЛАНД", "ГОЛЛАНД", "АМСТЕРДАМ") to "NL",
        listOf("US", "USA", "UNITED STATES", "AMERICA", "NEW YORK", "LOS ANGELES", "MIAMI", "CHICAGO", "DALLAS", "SEATTLE", "ASHBURN", "SILICON", "США", "АМЕРИК", "ШТАТ", "НЬЮ", "МАЙАМИ", "ЧИКАГО") to "US",
        listOf("FI", "FIN", "FINLAND", "HELSINKI", "ФИНЛЯНД", "ХЕЛЬСИНК", "ФИНСК") to "FI",
        listOf("GB", "GBR", "UK", "UNITED KINGDOM", "BRITAIN", "ENGLAND", "LONDON", "MANCHESTER", "ВЕЛИКОБРИТАН", "БРИТАН", "АНГЛИ", "ЛОНДОН") to "GB",
        listOf("RU", "RUS", "RUSSIA", "MOSCOW", "SAINT PETERSBURG", "РОССИ", "МОСКВ", "ПИТЕР", "ПЕТЕРБУРГ", "НОВОСИБИРСК") to "RU",
        listOf("FR", "FRA", "FRANCE", "PARIS", "LYON", "MARSEILLE", "ФРАНЦ", "ПАРИЖ") to "FR",
        listOf("JP", "JPN", "JAPAN", "TOKYO", "OSAKA", "ЯПОНИ", "ТОКИО", "ОСАК") to "JP",
        listOf("SG", "SGP", "SINGAPORE", "СИНГАПУР") to "SG",
        listOf("PL", "POL", "POLAND", "WARSAW", "WARSZAWA", "KRAKOW", "ПОЛЬШ", "ВАРШАВ", "КРАКОВ") to "PL",
        listOf("TR", "TUR", "TURKEY", "TURKIYE", "ISTANBUL", "ANKARA", "ТУРЦИ", "СТАМБУЛ", "АНКАР") to "TR",
        listOf("KZ", "KAZ", "KAZAKHSTAN", "ALMATY", "ASTANA", "КАЗАХСТАН", "АЛМАТ", "АСТАН") to "KZ",
        listOf("EE", "EST", "ESTONIA", "TALLINN", "ЭСТОНИ", "ТАЛЛИН") to "EE",
        listOf("LV", "LVA", "LATVIA", "RIGA", "ЛАТВИ", "РИГА") to "LV",
        listOf("LT", "LTU", "LITHUANIA", "VILNIUS", "ЛИТВ", "ВИЛЬНЮС") to "LT",
        listOf("SE", "SWE", "SWEDEN", "STOCKHOLM", "ШВЕЦИ", "ШВЕД", "СТОКГОЛЬМ") to "SE",
        listOf("CH", "CHE", "SWITZERLAND", "ZURICH", "GENEVA", "ШВЕЙЦАР", "ЦЮРИХ", "ЖЕНЕВ") to "CH",
        listOf("CA", "CAN", "CANADA", "TORONTO", "VANCOUVER", "MONTREAL", "КАНАД", "ТОРОНТО", "ВАНКУВЕР", "МОНРЕАЛ") to "CA",
        listOf("HK", "HKG", "HONG KONG", "HONGKONG", "ГОНКОНГ") to "HK",
        listOf("AE", "ARE", "UAE", "UNITED ARAB EMIRATES", "DUBAI", "ABU DHABI", "ОАЭ", "ЭМИРАТ", "ДУБАЙ") to "AE",
        listOf("NO", "NOR", "NORWAY", "OSLO", "НОРВЕГ", "ОСЛО") to "NO",
        listOf("DK", "DNK", "DENMARK", "COPENHAGEN", "ДАНИ", "КОПЕНГАГЕН") to "DK",
        listOf("ES", "ESP", "SPAIN", "MADRID", "BARCELONA", "ИСПАНИ", "МАДРИД", "БАРСЕЛОН") to "ES",
        listOf("IT", "ITA", "ITALY", "MILAN", "MILANO", "ROME", "ROMA", "ИТАЛИ", "МИЛАН", "РИМ") to "IT",
        listOf("AT", "AUT", "AUSTRIA", "VIENNA", "WIEN", "АВСТРИ", "ВЕНА", "ВЕНЫ") to "AT",
        listOf("CZ", "CZE", "CZECH", "CZECHIA", "PRAGUE", "ЧЕХИ", "ПРАГ") to "CZ",
        listOf("UA", "UKR", "UKRAINE", "KYIV", "KIEV", "УКРАИН", "КИЕВ") to "UA",
        listOf("BY", "BLR", "BELARUS", "MINSK", "БЕЛАРУС", "БЕЛОРУС", "МИНСК") to "BY",
        listOf("MD", "MDA", "MOLDOVA", "CHISINAU", "МОЛДОВ", "КИШИН") to "MD",
        listOf("RO", "ROU", "ROMANIA", "BUCHAREST", "РУМЫН", "БУХАРЕСТ") to "RO",
        listOf("BG", "BGR", "BULGARIA", "SOFIA", "БОЛГАР", "СОФИЯ") to "BG",
        listOf("RS", "SRB", "SERBIA", "BELGRADE", "СЕРБИ", "БЕЛГРАД") to "RS",
        listOf("IL", "ISR", "ISRAEL", "TEL AVIV", "ИЗРАИЛ", "ТЕЛЬ") to "IL",
        listOf("KR", "KOR", "KOREA", "SEOUL", "КОРЕ", "СЕУЛ") to "KR",
        listOf("TW", "TWN", "TAIWAN", "TAIPEI", "ТАЙВАН", "ТАЙБ") to "TW",
        listOf("BR", "BRA", "BRAZIL", "SAO PAULO", "БРАЗИЛ") to "BR",
        listOf("IN", "IND", "INDIA", "MUMBAI", "DELHI", "ИНДИ", "МУМБА", "ДЕЛИ") to "IN",
        listOf("AU", "AUS", "AUSTRALIA", "SYDNEY", "MELBOURNE", "АВСТРАЛИ", "СИДНЕ", "МЕЛЬБУРН") to "AU",
        listOf("IE", "IRL", "IRELAND", "DUBLIN", "ИРЛАНД", "ДУБЛИН") to "IE",
        listOf("PT", "PRT", "PORTUGAL", "LISBON", "ПОРТУГАЛ", "ЛИССАБОН") to "PT",
        listOf("GR", "GRC", "GREECE", "ATHENS", "ГРЕЦИ", "АФИН") to "GR",
        listOf("HU", "HUN", "HUNGARY", "BUDAPEST", "ВЕНГР", "БУДАПЕШТ") to "HU",
        listOf("GE", "GEO", "GEORGIA", "TBILISI", "ГРУЗИ", "ТБИЛИС") to "GE",
        listOf("AM", "ARM", "ARMENIA", "YEREVAN", "АРМЕНИ", "ЕРЕВАН") to "AM",
    )

    private val FALLBACK = "\uD83C\uDF10" to "XX"

    fun resolve(nodeName: String): Pair<String, String> {
        RustCoreBridge.resolveCountryFlagOrNull(nodeName)?.let { return it }
        emojiPair(nodeName)?.let { return it }

        val upper = nodeName.uppercase()
        val tokens = upper.split(Regex("[^\\p{L}0-9]+")).filter { it.isNotEmpty() }

        for ((tags, code) in TAG_MAP) {
            if (tags.any { it.length >= 4 && upper.contains(it) }) {
                return flagFor(code)
            }
        }
        for ((tags, code) in TAG_MAP) {
            if (tags.any { it.length < 4 && tokens.contains(it) }) {
                return flagFor(code)
            }
        }
        return FALLBACK
    }

    private fun emojiPair(text: String): Pair<String, String>? {
        val cps = text.codePoints().toArray()
        for (i in 0 until cps.size - 1) {
            val a = cps[i]
            val b = cps[i + 1]
            if (a in RI_START..RI_END && b in RI_START..RI_END) {
                val c1 = ('A'.code + (a - RI_START)).toChar()
                val c2 = ('A'.code + (b - RI_START)).toChar()
                return flagFor("$c1$c2")
            }
        }
        return null
    }

    private fun flagFor(code: String): Pair<String, String> {
        val upper = code.uppercase()
        val flag = buildString {
            for (c in upper) {
                if (c in 'A'..'Z') {
                    append(String(Character.toChars(RI_START + (c.code - 'A'.code))))
                }
            }
        }
        return flag to upper
    }
}

/* ------------------------------------------------------------------ */
/* Header parser                                                       */
/* ------------------------------------------------------------------ */

object SubscriptionHeaderParser {

    private const val DEFAULT_INTERVAL = 12
    private const val MAX_INTERVAL = 720

    private data class UserinfoValues(
        val upload: Long,
        val download: Long,
        val total: Long,
        val expire: Long,
    )

    fun parseHeaders(
        rawHeaders: Map<String, String>,
        fallbackTitle: String? = null,
    ): SubscriptionMeta {
        RustCoreBridge.parseSubscriptionHeadersOrNull(rawHeaders, fallbackTitle)?.let { return it }
        val headers: Map<String, String> = rawHeaders.entries.associate { (k, v) ->
            k.trim().lowercase() to v
        }

        val userinfo = headers["subscription-userinfo"]?.let(::parseUserinfo)
        val interval = headers["profile-update-interval"]?.trim()?.toIntOrNull()
            ?.coerceIn(1, MAX_INTERVAL)
            ?: DEFAULT_INTERVAL

        val title = decodeHeader(headers["profile-title"])?.takeIf { it.isNotBlank() }
            ?: fallbackTitle?.takeIf { it.isNotBlank() }

        return SubscriptionMeta(
            title = title,
            uploadBytes = userinfo?.upload ?: 0L,
            downloadBytes = userinfo?.download ?: 0L,
            totalBytes = userinfo?.total ?: 0L,
            expireEpochSec = userinfo?.expire ?: 0L,
            updateIntervalHours = interval,
            supportUrl = headers["support-url"]?.trim()?.takeIf { it.isNotBlank() },
            webPageUrl = headers["profile-web-page-url"]?.trim()?.takeIf { it.isNotBlank() },
            announce = decodeHeader(headers["announce"])?.takeIf { it.isNotBlank() },
            isEncrypted = false,
        )
    }

    private fun parseUserinfo(raw: String): UserinfoValues? {
        val map = HashMap<String, String>()
        for (part in raw.split(';', ' ', '\t', '\n', '\r')) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val key = part.substring(0, idx).trim().lowercase()
            val value = part.substring(idx + 1).trim()
            if (key.isNotEmpty()) map[key] = value
        }
        if (map.isEmpty()) return null
        return UserinfoValues(
            upload = map["upload"]?.toLongOrNull() ?: 0L,
            download = map["download"]?.toLongOrNull() ?: 0L,
            total = map["total"]?.toLongOrNull() ?: 0L,
            expire = map["expire"]?.toLongOrNull() ?: 0L,
        )
    }

    internal fun decodeHeader(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim()
        if (value.startsWith("base64:", ignoreCase = true)) {
            val payload = value.substring(7).trim()
            val decoded = runCatching {
                String(SubscriptionDecryptor.decodeBase64Flexible(payload), Charsets.UTF_8)
            }.getOrNull()
            return decoded?.takeIf { it.isNotBlank() } ?: payload
        }
        if (value.contains('%')) {
            return runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }
        return value
    }
}

/* ------------------------------------------------------------------ */
/* Proxy URI & Subscription Body Parser                                */
/* ------------------------------------------------------------------ */

object ProxyUriParser {

    private const val DEFAULT_PORT = 443
    private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

    fun detectJsonConfigFormat(rawJson: String): ProxyProtocol? {
        val elem = runCatching { jsonParser.parseToJsonElement(rawJson) }.getOrNull() ?: return null
        val obj = when (elem) {
            is JsonObject -> elem
            is JsonArray -> elem.firstOrNull() as? JsonObject ?: return null
            else -> return null
        }
        val outbounds = obj["outbounds"] as? JsonArray
        if (outbounds != null) {
            for (item in outbounds) {
                val ob = item as? JsonObject ?: continue
                if (ob.containsKey("protocol")) return ProxyProtocol.RAW_XRAY
                if (ob.containsKey("type")) return ProxyProtocol.RAW_SINGBOX
            }
        }
        val inbounds = obj["inbounds"] as? JsonArray
        if (inbounds != null) {
            for (item in inbounds) {
                val ib = item as? JsonObject ?: continue
                if (ib.containsKey("protocol")) return ProxyProtocol.RAW_XRAY
                if (ib.containsKey("type")) return ProxyProtocol.RAW_SINGBOX
            }
        }
        val routing = obj["routing"] as? JsonObject
        if (routing != null && (routing.containsKey("domainStrategy") || routing.containsKey("rules"))) {
            return ProxyProtocol.RAW_XRAY
        }
        if (obj.containsKey("route") || obj.containsKey("dns") || obj.containsKey("log")) {
            return ProxyProtocol.RAW_SINGBOX
        }
        return null
    }

    fun detectBodyFormat(rawBody: String): String {
        RustCoreBridge.detectBodyFormatOrNull(rawBody)?.let { return it }
        val t = rawBody.replace("\uFEFF", "").trim()
        if (t.isEmpty()) return "empty"
        if (t.startsWith("happ://crypt", ignoreCase = true)) return "happ-encrypted"
        if (t.startsWith("AES256GCM:", ignoreCase = true)) return "aes-encrypted"
        if (t.startsWith("<!DOCTYPE", ignoreCase = true) || t.startsWith("<html", ignoreCase = true)) return "html"
        if (hasWireGuardConfBlock(t)) return "wireguard-conf"
        if (t.startsWith("{") || t.startsWith("[")) {
            return when (detectJsonConfigFormat(t)) {
                ProxyProtocol.RAW_XRAY -> "xray-json"
                ProxyProtocol.RAW_SINGBOX -> "singbox-json"
                else -> "json"
            }
        }
        if (Regex("(?m)^proxies\\s*:").containsMatchIn(t)) return "clash-yaml"
        if (t.contains("://")) return "plain-uris"
        val b64 = decodeBase64Text(t)
        if (!b64.isNullOrBlank()) {
            val bt = b64.trim()
            return when {
                bt.startsWith("happ://crypt", ignoreCase = true) -> "happ-encrypted"
                bt.startsWith("{") || bt.startsWith("[") -> when (detectJsonConfigFormat(bt)) {
                    ProxyProtocol.RAW_XRAY -> "base64-xray-json"
                    else -> "base64-singbox-json"
                }
                Regex("(?m)^proxies\\s*:").containsMatchIn(bt) -> "base64-clash-yaml"
                bt.contains("://") -> "base64-uris"
                else -> "base64-text"
            }
        }
        return "unknown"
    }

    fun parseSubscriptionBody(
        rawBody: String,
        headers: Map<String, String> = emptyMap(),
        fallbackTitle: String? = null,
        decryptionKey: String? = null,
    ): ParsedSubscription {
        val trimmedInput = rawBody.replace("\uFEFF", "").trim()
        val wasEncrypted = trimmedInput.startsWith("AES256GCM:", ignoreCase = true)
        val decrypted = SubscriptionDecryptor.decryptPayload(trimmedInput, decryptionKey)
            .replace("\uFEFF", "")
            .trim()

        val baseMeta = SubscriptionHeaderParser.parseHeaders(headers, fallbackTitle)
            .copy(isEncrypted = wasEncrypted)

        // RustCoreBridge's NativeProxySpecDto currently omits WireGuard/AmneziaWG fields;
        // bypass the fast path when WG/AWG content is detected (including base64 payloads).
        val maybeDecodedForWg = if (
            !decrypted.startsWith("{") &&
            !decrypted.startsWith("[") &&
            !decrypted.contains("://") &&
            !decrypted.startsWith("happ://crypt", ignoreCase = true)
        ) {
            decodeBase64Text(decrypted)?.replace("\uFEFF", "")?.trim()
        } else {
            null
        }
        val hasWgContent = containsWireGuardContent(decrypted) ||
            (maybeDecodedForWg != null && containsWireGuardContent(maybeDecodedForWg))
        if (!hasWgContent) {
            RustCoreBridge.parseSubscriptionBodyOrNull(decrypted, baseMeta)?.let { nativeParsed ->
                if (nativeParsed.nodes.isNotEmpty() ||
                    nativeParsed.meta.isEncrypted ||
                    decrypted.startsWith("happ://crypt", ignoreCase = true)
                ) {
                    return nativeParsed
                }
            }
        }

        if (decrypted.isEmpty() || decrypted.startsWith("happ://crypt", ignoreCase = true)) {
            return ParsedSubscription(meta = baseMeta, nodes = emptyList())
        }

        val effectiveText = if (
            !decrypted.startsWith("{") &&
            !decrypted.startsWith("[") &&
            !decrypted.contains("://") &&
            !Regex("(?m)^proxies\\s*:").containsMatchIn(decrypted)
        ) {
            decodeBase64Text(decrypted)?.replace("\uFEFF", "")?.trim() ?: decrypted
        } else {
            decrypted
        }

        if (hasWireGuardConfBlock(effectiveText)) {
            val wgNodes = parseWireGuardConf(effectiveText)
            if (wgNodes.isNotEmpty()) {
                return ParsedSubscription(meta = baseMeta, nodes = wgNodes)
            }
        }

        if (effectiveText.startsWith("{") || effectiveText.startsWith("[")) {
            val jsonNodes = parseSingBoxJsonNodes(effectiveText)
            if (jsonNodes.isNotEmpty()) {
                return ParsedSubscription(meta = baseMeta, nodes = jsonNodes)
            }
        }

        if (Regex("(?m)^proxies\\s*:").containsMatchIn(effectiveText)) {
            val yamlNodes = parseClashYamlNodes(effectiveText)
            if (yamlNodes.isNotEmpty()) {
                return ParsedSubscription(meta = baseMeta, nodes = yamlNodes)
            }
        }

        val nodes = effectiveText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .mapNotNull { parseUri(it) }

        return ParsedSubscription(meta = baseMeta, nodes = nodes)
    }

    fun parseUri(rawUri: String): ProxyOutboundSpec? {
        val native = RustCoreBridge.parseUriOutcome(rawUri)
        if (native is RustCoreBridge.NativeCallOutcome.Success) {
            return native.value
        }
        val uri = rawUri.trim()
        if (uri.isEmpty() || !uri.contains("://")) return null

        val (body, fragment) = splitFragment(uri)
        val scheme = body.substringBefore("://").lowercase()
        val payload = body.substringAfter("://")

        return when (scheme) {
            "vless" -> parseVless(payload, fragment, uri)
            "hy2", "hysteria2" -> parseHysteria2(payload, fragment, uri)
            "trojan" -> parseTrojan(payload, fragment, uri)
            "vmess" -> parseVmess(payload, fragment, uri)
            "ss" -> parseShadowsocks(payload, fragment, uri)
            "wg", "wireguard", "amneziawg", "awg" -> parseWireGuardUri(payload, fragment, uri)
            else -> null
        }
    }

    /* ---------------- wireguard / amneziawg ---------------- */

    private const val DEFAULT_WG_PORT = 51820

    private val WG_URI_SCHEME_RE = Regex("(?i)\\b(?:wg|wireguard|awg|amneziawg)://")

    internal fun containsWireGuardContent(text: String): Boolean {
        if (text.isBlank()) return false
        if (hasWireGuardConfBlock(text)) return true
        if (WG_URI_SCHEME_RE.containsMatchIn(text)) return true
        if ((text.startsWith("{") || text.startsWith("[")) &&
            text.contains("wireguard", ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    internal fun hasWireGuardConfBlock(text: String): Boolean {
        var hasIface = false
        var hasPeer = false
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.equals("[Interface]", ignoreCase = true)) hasIface = true
            else if (t.equals("[Peer]", ignoreCase = true)) hasPeer = true
            if (hasIface && hasPeer) return true
        }
        return false
    }

    internal fun decodeWgKey(raw: String): String? {
        val trimmed = raw.trim().replace(' ', '+')
        if (trimmed.isEmpty()) return null
        val bytes = runCatching { SubscriptionDecryptor.decodeBase64Flexible(trimmed) }.getOrNull() ?: return null
        if (bytes.size != 32) return null
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    private fun splitCsvList(raw: String?): List<String> =
        raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun normalizeWgAddresses(raw: List<String>): List<String> =
        raw.mapNotNull { item ->
            val s = item.trim()
            when {
                s.isEmpty() -> null
                s.contains('/') -> s
                s.contains(':') -> "$s/128"
                else -> "$s/32"
            }
        }

    private fun parseWgReserved(raw: String?): List<Int> {
        val parts = splitCsvList(raw).mapNotNull { it.toIntOrNull() }.filter { it in 0..255 }
        return if (parts.size == 3) parts else emptyList()
    }

    private fun parseWgMtu(raw: String?): Int? {
        val v = raw?.trim()?.toIntOrNull() ?: return null
        return if (v in 576..9000) v else null
    }

    private fun parseWgKeepAlive(raw: String?): Int? {
        val v = raw?.trim()?.toIntOrNull() ?: return null
        return if (v in 0..65535) v else null
    }

    private fun parseAwgU32(raw: String?): Long? {
        val v = raw?.trim()?.toLongOrNull() ?: return null
        return if (v in 0L..0xFFFF_FFFFL) v else null
    }

    private fun isValidAwgJunkBounds(jmin: Int?, jmax: Int?): Boolean = when {
        jmin != null && jmax != null -> jmin >= 0 && jmax >= jmin
        jmin != null -> jmin >= 0
        jmax != null -> jmax >= 0
        else -> true
    }

    private fun parseWireGuardUri(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val (authority, rawQuery) = splitQuery(payload)
        val q = rawQuery.entries.associate { (k, v) -> k.trim().lowercase() to v }
        fun get(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { k -> q[k]?.takeIf { it.isNotBlank() } }

        val (rawPriv, endpointRaw) = if (authority.contains('@')) {
            val at = authority.lastIndexOf('@')
            if (at <= 0) return null
            urlDecode(authority.substring(0, at)) to authority.substring(at + 1)
        } else {
            val privQ = get("privatekey", "secretkey", "private_key") ?: return null
            privQ to authority
        }

        val privateKey = decodeWgKey(rawPriv) ?: return null
        val publicKey = decodeWgKey(get("publickey", "pk", "peer_public_key", "peerpublickey") ?: return null) ?: return null
        val pskRaw = get("presharedkey", "psk", "pre_shared_key")
        val psk = if (pskRaw != null) decodeWgKey(pskRaw) ?: return null else null

        val (host, port) = parseHostPort(endpointRaw, DEFAULT_WG_PORT)
        if (host.isBlank() || port !in 1..65535) return null

        val rawMtu = get("mtu")
        val mtu = if (rawMtu != null) parseWgMtu(rawMtu) ?: return null else null

        val wgJmin = get("jmin")?.trim()?.toIntOrNull()
        val wgJmax = get("jmax")?.trim()?.toIntOrNull()
        if (!isValidAwgJunkBounds(wgJmin, wgJmax)) return null

        val addresses = normalizeWgAddresses(splitCsvList(get("address", "ip")))
            .ifEmpty { listOf("10.0.0.2/32") }
        val allowedIps = splitCsvList(get("allowedips", "allowed_ips"))
            .ifEmpty { listOf("0.0.0.0/0", "::/0") }
        val dns = splitCsvList(get("dns"))
        val name = fragment?.let(::urlDecode)?.takeIf { it.isNotBlank() } ?: "$host:$port"

        val base = ProxyOutboundSpec(
            protocol = ProxyProtocol.WIREGUARD,
            name = name,
            host = host,
            port = port,
            uuidOrPassword = privateKey,
            network = "udp",
            wgPublicKey = publicKey,
            wgPreSharedKey = psk,
            wgAddress = addresses,
            wgDns = dns,
            wgAllowedIps = allowedIps,
            wgMtu = mtu,
            wgKeepAlive = parseWgKeepAlive(get("keepalive", "persistentkeepalive")),
            wgReserved = parseWgReserved(get("reserved")),
            wgJc = get("jc")?.trim()?.toIntOrNull(),
            wgJmin = wgJmin,
            wgJmax = wgJmax,
            wgS1 = get("s1")?.trim()?.toIntOrNull(),
            wgS2 = get("s2")?.trim()?.toIntOrNull(),
            wgH1 = parseAwgU32(get("h1")),
            wgH2 = parseAwgU32(get("h2")),
            wgH3 = parseAwgU32(get("h3")),
            wgH4 = parseAwgU32(get("h4")),
            rawUri = rawUri,
        )
        val (flag, country) = CountryFlagResolver.resolve(name)
        return base.copy(
            flagEmoji = flag,
            countryCode = country,
            displayProtocol = if (base.hasAmneziaWgParams) "AWG" else "WIREGUARD",
        )
    }

    internal fun parseWireGuardConf(raw: String): List<ProxyOutboundSpec> {
        var section = ""
        val iface = HashMap<String, String>()
        val peers = ArrayList<HashMap<String, String>>()
        var currentPeer: HashMap<String, String>? = null

        for (rawLine in raw.replace("\uFEFF", "").lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#') || line.startsWith(';')) continue
            if (line.startsWith('[') && line.endsWith(']')) {
                currentPeer?.takeIf { it.isNotEmpty() }?.let(peers::add)
                currentPeer = null
                section = when (line.substring(1, line.length - 1).trim().lowercase()) {
                    "interface" -> "interface"
                    "peer" -> {
                        currentPeer = HashMap()
                        "peer"
                    }
                    else -> ""
                }
                continue
            }
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val rawVal = line.substring(eq + 1).trim()
            val valStr = rawVal.substringBefore(" #").trim()
            if (key.isEmpty() || valStr.isEmpty()) continue
            when (section) {
                "interface" -> iface[key] = valStr
                "peer" -> currentPeer?.set(key, valStr)
            }
        }
        currentPeer?.takeIf { it.isNotEmpty() }?.let(peers::add)

        val privateKey = iface["privatekey"]?.let(::decodeWgKey) ?: return emptyList()
        val mtu = iface["mtu"]?.let { parseWgMtu(it) ?: return emptyList() }
        val wgJmin = iface["jmin"]?.toIntOrNull()
        val wgJmax = iface["jmax"]?.toIntOrNull()
        if (!isValidAwgJunkBounds(wgJmin, wgJmax)) return emptyList()

        val addresses = normalizeWgAddresses(splitCsvList(iface["address"]))
            .ifEmpty { listOf("10.0.0.2/32") }
        val dns = splitCsvList(iface["dns"])
        val reserved = parseWgReserved(iface["reserved"])
        val wgJc = iface["jc"]?.toIntOrNull()
        val wgS1 = iface["s1"]?.toIntOrNull()
        val wgS2 = iface["s2"]?.toIntOrNull()
        val wgH1 = parseAwgU32(iface["h1"])
        val wgH2 = parseAwgU32(iface["h2"])
        val wgH3 = parseAwgU32(iface["h3"])
        val wgH4 = parseAwgU32(iface["h4"])

        val result = ArrayList<ProxyOutboundSpec>(peers.size)
        for ((idx, peer) in peers.withIndex()) {
            val publicKey = peer["publickey"]?.let(::decodeWgKey) ?: continue
            val pskRaw = peer["presharedkey"]
            val psk = if (pskRaw != null) decodeWgKey(pskRaw) ?: continue else null
            val endpoint = peer["endpoint"] ?: continue
            val (host, port) = parseHostPort(endpoint, DEFAULT_WG_PORT)
            if (host.isBlank() || port !in 1..65535) continue
            val allowedIps = splitCsvList(peer["allowedips"]).ifEmpty { listOf("0.0.0.0/0", "::/0") }
            val keepAlive = parseWgKeepAlive(peer["persistentkeepalive"])
            val name = if (idx == 0) "WG $host:$port" else "WG ${idx + 1} $host:$port"
            val base = ProxyOutboundSpec(
                protocol = ProxyProtocol.WIREGUARD,
                name = name,
                host = host,
                port = port,
                uuidOrPassword = privateKey,
                network = "udp",
                wgPublicKey = publicKey,
                wgPreSharedKey = psk,
                wgAddress = addresses,
                wgDns = dns,
                wgAllowedIps = allowedIps,
                wgMtu = mtu,
                wgKeepAlive = keepAlive,
                wgReserved = reserved,
                wgJc = wgJc,
                wgJmin = wgJmin,
                wgJmax = wgJmax,
                wgS1 = wgS1,
                wgS2 = wgS2,
                wgH1 = wgH1,
                wgH2 = wgH2,
                wgH3 = wgH3,
                wgH4 = wgH4,
                rawUri = raw.trim(),
            )
            val (flag, country) = CountryFlagResolver.resolve(name)
            result.add(
                base.copy(
                    flagEmoji = flag,
                    countryCode = country,
                    displayProtocol = if (base.hasAmneziaWgParams) "AWG" else "WIREGUARD",
                ),
            )
        }
        return result
    }

    /* ---------------- vless ---------------- */

    private fun parseVless(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val (authority, query) = splitQuery(payload)
        val at = authority.lastIndexOf('@')
        if (at <= 0) return null
        val uuid = urlDecode(authority.substring(0, at))
        val (host, port) = parseHostPort(authority.substring(at + 1))
        if (host.isEmpty()) return null

        val network = (query["type"] ?: query["network"] ?: "tcp").lowercase()
        val security = (query["security"] ?: "none").lowercase()
        val insecure = isTruthy(query["allowInsecure"]) || isTruthy(query["insecure"])

        return build(
            protocol = ProxyProtocol.VLESS,
            name = displayName(fragment, "$host:$port"),
            host = host,
            port = port,
            uuidOrPassword = uuid,
            flow = query["flow"]?.takeIf { it.isNotBlank() },
            network = network,
            tlsEnabled = security != "none" && security.isNotEmpty(),
            sni = query["sni"] ?: query["serverName"],
            insecure = insecure,
            pinnedPeerCertSha256 = (query["pcs"] ?: query["pinnedPeerCertSha256"])?.takeIf { it.isNotBlank() },
            verifyPeerCertByName = (query["vcn"] ?: query["verifyPeerCertByName"])?.takeIf { it.isNotBlank() },
            fingerprint = query["fp"] ?: query["fingerprint"],
            alpn = parseAlpn(query["alpn"]),
            realityPublicKey = query["pbk"] ?: query["publicKey"],
            realityShortId = query["sid"] ?: query["shortId"],
            realitySpiderX = query["spx"]?.takeIf { it.isNotBlank() },
            transportPath = query["path"],
            transportHost = query["host"],
            grpcServiceName = query["serviceName"],
            grpcAuthority = query["authority"]?.takeIf { it.isNotBlank() },
            xhttpMode = query["mode"]?.takeIf { it.isNotBlank() },
            xhttpExtraJson = query["extra"]?.takeIf { it.isNotBlank() },
            rawUri = rawUri,
        )
    }

    /* ---------------- hysteria2 ---------------- */

    private fun parseHysteria2(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val (authority, query) = splitQuery(payload)
        val at = authority.lastIndexOf('@')
        if (at <= 0) return null
        val password = urlDecode(authority.substring(0, at))
        val (host, port) = parseHostPort(authority.substring(at + 1))
        if (host.isEmpty()) return null

        return build(
            protocol = ProxyProtocol.HYSTERIA2,
            name = displayName(fragment, "$host:$port"),
            host = host,
            port = port,
            uuidOrPassword = password,
            tlsEnabled = true,
            sni = query["sni"] ?: host,
            insecure = isTruthy(query["insecure"]) || isTruthy(query["allowInsecure"]),
            alpn = parseAlpn(query["alpn"]),
            hy2ObfsType = query["obfs"]?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) },
            hy2ObfsPassword = query["obfs-password"] ?: query["obfsPassword"],
            hy2UpMbps = parseMbps(query["up"] ?: query["upmbps"]),
            hy2DownMbps = parseMbps(query["down"] ?: query["downmbps"]),
            hy2PortHopping = query["mport"]?.takeIf { it.isNotBlank() },
            hy2PinSha256 = (query["pinSHA256"] ?: query["pinsha256"])?.takeIf { it.isNotBlank() },
            rawUri = rawUri,
        )
    }

    /* ---------------- trojan ---------------- */

    private fun parseTrojan(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val (authority, query) = splitQuery(payload)
        val at = authority.lastIndexOf('@')
        if (at <= 0) return null
        val password = urlDecode(authority.substring(0, at))
        val (host, port) = parseHostPort(authority.substring(at + 1))
        if (host.isEmpty()) return null

        val security = query["security"]?.lowercase()
        val tlsEnabled = security != "none"

        return build(
            protocol = ProxyProtocol.TROJAN,
            name = displayName(fragment, "$host:$port"),
            host = host,
            port = port,
            uuidOrPassword = password,
            network = (query["type"] ?: query["network"] ?: "tcp").lowercase(),
            tlsEnabled = tlsEnabled,
            sni = query["sni"] ?: query["serverName"] ?: host,
            insecure = isTruthy(query["allowInsecure"]) || isTruthy(query["insecure"]),
            pinnedPeerCertSha256 = (query["pcs"] ?: query["pinnedPeerCertSha256"])?.takeIf { it.isNotBlank() },
            verifyPeerCertByName = (query["vcn"] ?: query["verifyPeerCertByName"])?.takeIf { it.isNotBlank() },
            fingerprint = query["fp"] ?: query["fingerprint"],
            alpn = parseAlpn(query["alpn"]),
            transportPath = query["path"],
            transportHost = query["host"],
            grpcServiceName = query["serviceName"],
            rawUri = rawUri,
        )
    }

    /* ---------------- vmess ---------------- */

    private fun parseVmess(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return null
        val jsonText = if (trimmed.startsWith("{")) trimmed else decodeBase64Text(trimmed) ?: return null
        val obj = runCatching { jsonParser.parseToJsonElement(jsonText).jsonObject }.getOrNull() ?: return null

        val host = obj["add"].safeString()?.trim().orEmpty()
        if (host.isEmpty()) return null
        val port = obj["port"].safeInt()
            ?: obj["port"].safeString()?.toIntOrNull()
            ?: DEFAULT_PORT
        val uuid = obj["id"].safeString() ?: return null
        val alterId = obj["aid"].safeInt()
            ?: obj["aid"].safeString()?.toIntOrNull()
            ?: 0
        val net = (obj["net"].safeString() ?: "tcp").lowercase()
        val tls = obj["tls"].safeString()?.lowercase()
        val tlsEnabled = tls == "tls" || tls == "1" || tls == "true"
        val nodeName = obj["ps"].safeString() ?: fragment ?: "$host:$port"
        val insecureRaw = obj["allowInsecure"].safeString()?.lowercase()
            ?: obj["insecure"].safeString()?.lowercase()
        val insecure = insecureRaw == "1" || insecureRaw == "true" || insecureRaw == "yes"
        val grpcService = obj["serviceName"].safeString()?.takeIf { it.isNotBlank() }
            ?: obj["grpcServiceName"].safeString()?.takeIf { it.isNotBlank() }
            ?: if (net == "grpc") obj["path"].safeString()?.takeIf { it.isNotBlank() } else null

        return build(
            protocol = ProxyProtocol.VMESS,
            name = displayName(nodeName, "$host:$port"),
            host = host,
            port = port,
            uuidOrPassword = uuid,
            network = net,
            tlsEnabled = tlsEnabled,
            sni = obj["sni"].safeString()?.takeIf { it.isNotBlank() },
            insecure = insecure,
            pinnedPeerCertSha256 = (obj["pcs"] ?: obj["pinnedPeerCertSha256"]).safeString()?.takeIf { it.isNotBlank() },
            verifyPeerCertByName = (obj["vcn"] ?: obj["verifyPeerCertByName"]).safeString()?.takeIf { it.isNotBlank() },
            fingerprint = obj["fp"].safeString()?.takeIf { it.isNotBlank() },
            alpn = parseAlpnElement(obj["alpn"]),
            transportPath = obj["path"].safeString()?.takeIf { it.isNotBlank() },
            transportHost = obj["host"].safeString()?.takeIf { it.isNotBlank() },
            grpcServiceName = grpcService,
            vmessAlterId = alterId,
            vmessSecurity = obj["scy"].safeString() ?: "auto",
            vmessHeaderType = obj["type"].safeString()?.takeIf { it.isNotBlank() },
            rawUri = rawUri,
        )
    }

    /* ---------------- shadowsocks ---------------- */

    private fun parseShadowsocks(payload: String, fragment: String?, rawUri: String): ProxyOutboundSpec? {
        val cleaned = payload.substringBefore('?').trim()
        if (cleaned.isEmpty()) return null

        val at = cleaned.lastIndexOf('@')
        if (at > 0) {
            val userInfo = cleaned.substring(0, at)
            val (host, port) = parseHostPort(cleaned.substring(at + 1), defaultPort = 8388)
            if (host.isEmpty()) return null
            val creds = if (userInfo.contains(':')) {
                userInfo.split(':', limit = 2)
            } else {
                decodeBase64Text(userInfo)?.split(':', limit = 2)
            } ?: return null
            if (creds.size < 2) return null
            return buildSs(creds[0], urlDecode(creds[1]), host, port, fragment, rawUri)
        }

        val decoded = decodeBase64Text(cleaned) ?: return null
        val at2 = decoded.lastIndexOf('@')
        if (at2 <= 0) return null
        val userInfo = decoded.substring(0, at2)
        val (host, port) = parseHostPort(decoded.substring(at2 + 1), defaultPort = 8388)
        if (host.isEmpty() || !userInfo.contains(':')) return null
        val creds = userInfo.split(':', limit = 2)
        return buildSs(creds[0], creds[1], host, port, fragment, rawUri)
    }

    private fun buildSs(
        method: String,
        password: String,
        host: String,
        port: Int,
        fragment: String?,
        rawUri: String,
    ): ProxyOutboundSpec = build(
        protocol = ProxyProtocol.SHADOWSOCKS,
        name = displayName(fragment, "$host:$port"),
        host = host,
        port = port,
        uuidOrPassword = password,
        ssMethod = method.ifBlank { "aes-256-gcm" },
        rawUri = rawUri,
    )

    /* ---------------- raw sing-box JSON import ---------------- */

    private fun parseSingBoxJsonNodes(rawJson: String): List<ProxyOutboundSpec> {
        val rootElem = runCatching { jsonParser.parseToJsonElement(rawJson) }.getOrNull()
            ?: return emptyList()

        if (rootElem is JsonArray) {
            return rootElem.flatMap { item ->
                val obj = item as? JsonObject ?: return@flatMap emptyList()
                val singleJson = obj.toString()
                extractOutboundsFromSingBoxObj(obj, singleJson)
            }
        }

        val root = rootElem as? JsonObject ?: return emptyList()
        return extractOutboundsFromSingBoxObj(root, rawJson)
    }

    private fun extractOutboundsFromSingBoxObj(
        root: JsonObject,
        fullJson: String,
    ): List<ProxyOutboundSpec> {
        val detectedProtocol = detectJsonConfigFormat(fullJson) ?: ProxyProtocol.RAW_SINGBOX
        val topName = listOf("remarks", "remark", "name", "ps", "title", "description")
            .firstNotNullOfOrNull { key ->
                root[key].safeString()?.trim()?.takeIf { it.isNotEmpty() }
            }
        val outbounds = root["outbounds"] as? JsonArray ?: emptyList<JsonElement>()

        val result = mutableListOf<ProxyOutboundSpec>()
        if (detectedProtocol == ProxyProtocol.RAW_XRAY) {
            val ignoredXray = setOf("direct", "freedom", "blackhole", "dns")
            val primary = outbounds.mapNotNull { it as? JsonObject }.firstOrNull { ob ->
                val proto = ob["protocol"].safeString()?.lowercase().orEmpty()
                proto.isNotEmpty() && proto !in ignoredXray
            }
            if (primary != null) {
                val rawProto = primary["protocol"].safeString()?.lowercase().orEmpty()
                val displayProto = normalizeProtocolBadge(rawProto)
                val settings = primary["settings"] as? JsonObject
                val vnextFirst = (settings?.get("vnext") as? JsonArray)?.firstOrNull() as? JsonObject
                val srvFirst = (settings?.get("servers") as? JsonArray)?.firstOrNull() as? JsonObject
                val host = vnextFirst?.get("address").safeString()
                    ?: srvFirst?.get("address").safeString()
                    ?: settings?.get("address").safeString()
                    ?: "127.0.0.1"
                val port = vnextFirst?.get("port").safeInt()
                    ?: srvFirst?.get("port").safeInt()
                    ?: settings?.get("port").safeInt()
                    ?: DEFAULT_PORT
                val tagFallback = primary["tag"].safeString()?.trim()?.takeIf { it.isNotEmpty() }
                val nodeName = topName ?: tagFallback ?: "$host:$port"
                val (flag, country) = CountryFlagResolver.resolve(nodeName)
                result.add(
                    ProxyOutboundSpec(
                        protocol = ProxyProtocol.RAW_XRAY,
                        name = nodeName,
                        host = host,
                        port = port,
                        uuidOrPassword = "",
                        rawFullConfigJson = fullJson,
                        flagEmoji = flag,
                        countryCode = country,
                        displayProtocol = displayProto,
                    )
                )
            }
        } else {
            val ignoredSing = setOf("direct", "freedom", "block", "blackhole", "dns", "selector", "urltest")
            val candidates = outbounds.mapNotNull { it as? JsonObject }.filter { ob ->
                val type = ob["type"].safeString()?.lowercase().orEmpty()
                type.isNotEmpty() && type !in ignoredSing
            }
            val selected = if (topName != null) candidates.take(1) else candidates
            for (obj in selected) {
                val type = obj["type"].safeString()?.lowercase().orEmpty()
                val displayProto = normalizeProtocolBadge(type)
                val server = obj["server"].safeString() ?: "127.0.0.1"
                val port = obj["server_port"].safeInt() ?: DEFAULT_PORT
                val tagFallback = obj["tag"].safeString()?.trim()?.takeIf { it.isNotEmpty() }
                val nodeName = topName ?: tagFallback ?: type.uppercase()
                val (flag, country) = CountryFlagResolver.resolve(nodeName)
                result.add(
                    ProxyOutboundSpec(
                        protocol = ProxyProtocol.RAW_SINGBOX,
                        name = nodeName,
                        host = server,
                        port = port,
                        uuidOrPassword = "",
                        rawFullConfigJson = fullJson,
                        flagEmoji = flag,
                        countryCode = country,
                        displayProtocol = displayProto,
                    )
                )
            }
        }
        if (result.isEmpty()) {
            val fallbackName = topName
                ?: if (detectedProtocol == ProxyProtocol.RAW_XRAY) "Xray JSON Profile" else "sing-box Profile"
            val (flag, country) = CountryFlagResolver.resolve(fallbackName)
            result.add(
                ProxyOutboundSpec(
                    protocol = detectedProtocol,
                    name = fallbackName,
                    host = "127.0.0.1",
                    port = DEFAULT_PORT,
                    uuidOrPassword = "",
                    rawFullConfigJson = fullJson,
                    flagEmoji = flag,
                    countryCode = country,
                )
            )
        }
        return result
    }

    private fun splitTopLevelQuoted(input: String, delimiter: Char): List<String> {
        val parts = mutableListOf<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var braceDepth = 0
        for (ch in input) {
            if (escaped) {
                sb.append(ch)
                escaped = false
                continue
            }
            if (ch == '\\' && quote != null) {
                sb.append(ch)
                escaped = true
                continue
            }
            if (quote != null) {
                sb.append(ch)
                if (ch == quote) quote = null
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    quote = ch
                    sb.append(ch)
                }
                '{', '[' -> {
                    braceDepth++
                    sb.append(ch)
                }
                '}', ']' -> {
                    if (braceDepth > 0) braceDepth--
                    sb.append(ch)
                }
                delimiter -> {
                    if (braceDepth == 0) {
                        parts.add(sb.toString())
                        sb.clear()
                    } else {
                        sb.append(ch)
                    }
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) parts.add(sb.toString())
        return parts
    }

    private fun normalizeProtocolBadge(rawProto: String): String = when (rawProto.lowercase()) {
        "vless" -> "VLESS"
        "vmess" -> "VMESS"
        "trojan" -> "TROJAN"
        "shadowsocks", "ss" -> "SHADOWSOCKS"
        "hysteria", "hysteria2", "hy2" -> "HYSTERIA2"
        else -> rawProto.uppercase().ifBlank { "PROXY" }
    }

    /* ---------------- Clash / Mihomo YAML fallback ---------------- */

    private fun parseClashYamlNodes(yaml: String): List<ProxyOutboundSpec> {
        val lines = yaml.lines()
        val startIdx = lines.indexOfFirst { it.trim().startsWith("proxies:") }
        if (startIdx < 0) return emptyList()

        val items = mutableListOf<Map<String, String>>()
        var current: MutableMap<String, String>? = null

        for (i in (startIdx + 1) until lines.size) {
            val rawLine = lines[i]
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            // Stop when next top-level YAML key starts (no leading whitespace)
            if (!rawLine[0].isWhitespace() && trimmed.endsWith(":")) break

            if (trimmed.startsWith("- ")) {
                current?.let { if (it.isNotEmpty()) items.add(it) }
                current = linkedMapOf()
                val rest = trimmed.substring(2).trim()
                if (rest.startsWith("{") && rest.endsWith("}")) {
                    splitTopLevelQuoted(rest.substring(1, rest.length - 1), ',').forEach { pair ->
                        val eq = pair.indexOf(':')
                        if (eq > 0) {
                            current!![pair.substring(0, eq).trim().trim('"', '\'').lowercase()] =
                                pair.substring(eq + 1).trim().trim('"', '\'')
                        }
                    }
                    items.add(current!!)
                    current = null
                    continue
                }
                val eq = rest.indexOf(':')
                if (eq > 0) {
                    current!![rest.substring(0, eq).trim().lowercase()] =
                        rest.substring(eq + 1).trim().trim('"', '\'')
                }
            } else if (current != null) {
                val eq = trimmed.indexOf(':')
                if (eq > 0) {
                    val key = trimmed.substring(0, eq).trim().lowercase()
                    val valPart = trimmed.substring(eq + 1).trim().trim('"', '\'')
                    if (key.isNotEmpty() && valPart.isNotEmpty()) {
                        current[key] = valPart
                    }
                }
            }
        }
        current?.let { if (it.isNotEmpty()) items.add(it) }

        return items.mapNotNull { m ->
            val type = m["type"]?.lowercase() ?: return@mapNotNull null
            val server = m["server"] ?: return@mapNotNull null
            val port = m["port"]?.toIntOrNull() ?: DEFAULT_PORT
            val name = m["name"] ?: "$server:$port"
            when (type) {
                "vless" -> build(
                    protocol = ProxyProtocol.VLESS,
                    name = name,
                    host = server,
                    port = port,
                    uuidOrPassword = m["uuid"] ?: return@mapNotNull null,
                    flow = m["flow"]?.takeIf { it.isNotBlank() },
                    network = m["network"] ?: "tcp",
                    tlsEnabled = isTruthy(m["tls"]) || !m["public-key"].isNullOrBlank(),
                    sni = m["servername"] ?: m["sni"],
                    insecure = isTruthy(m["skip-cert-verify"]),
                    fingerprint = m["client-fingerprint"],
                    realityPublicKey = m["public-key"],
                    realityShortId = m["short-id"],
                    transportPath = m["path"],
                    transportHost = m["host"],
                    grpcServiceName = m["grpc-service-name"],
                )
                "hysteria2" -> build(
                    protocol = ProxyProtocol.HYSTERIA2,
                    name = name,
                    host = server,
                    port = port,
                    uuidOrPassword = m["password"] ?: m["auth"] ?: return@mapNotNull null,
                    tlsEnabled = true,
                    sni = m["sni"] ?: server,
                    insecure = isTruthy(m["skip-cert-verify"]),
                    hy2ObfsType = m["obfs"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) },
                    hy2ObfsPassword = m["obfs-password"],
                    hy2UpMbps = parseMbps(m["up"]),
                    hy2DownMbps = parseMbps(m["down"]),
                )
                "trojan" -> build(
                    protocol = ProxyProtocol.TROJAN,
                    name = name,
                    host = server,
                    port = port,
                    uuidOrPassword = m["password"] ?: return@mapNotNull null,
                    network = m["network"] ?: "tcp",
                    tlsEnabled = true,
                    sni = m["sni"] ?: server,
                    insecure = isTruthy(m["skip-cert-verify"]),
                    fingerprint = m["client-fingerprint"],
                )
                "vmess" -> build(
                    protocol = ProxyProtocol.VMESS,
                    name = name,
                    host = server,
                    port = port,
                    uuidOrPassword = m["uuid"] ?: return@mapNotNull null,
                    network = m["network"] ?: "tcp",
                    tlsEnabled = isTruthy(m["tls"]),
                    sni = m["servername"] ?: m["sni"],
                    vmessAlterId = m["alterid"]?.toIntOrNull() ?: 0,
                    vmessSecurity = m["cipher"] ?: "auto",
                )
                "ss" -> build(
                    protocol = ProxyProtocol.SHADOWSOCKS,
                    name = name,
                    host = server,
                    port = port,
                    uuidOrPassword = m["password"] ?: return@mapNotNull null,
                    ssMethod = m["cipher"] ?: "aes-256-gcm",
                )
                else -> null
            }
        }
    }

    /* ---------------- shared helpers ---------------- */

    private fun build(
        protocol: ProxyProtocol,
        name: String,
        host: String,
        port: Int,
        uuidOrPassword: String,
        flow: String? = null,
        network: String = "tcp",
        tlsEnabled: Boolean = false,
        sni: String? = null,
        insecure: Boolean = false,
        pinnedPeerCertSha256: String? = null,
        verifyPeerCertByName: String? = null,
        fingerprint: String? = null,
        alpn: List<String> = emptyList(),
        realityPublicKey: String? = null,
        realityShortId: String? = null,
        realitySpiderX: String? = null,
        transportPath: String? = null,
        transportHost: String? = null,
        grpcServiceName: String? = null,
        grpcAuthority: String? = null,
        xhttpMode: String? = null,
        xhttpExtraJson: String? = null,
        hy2ObfsType: String? = null,
        hy2ObfsPassword: String? = null,
        hy2UpMbps: Int? = null,
        hy2DownMbps: Int? = null,
        hy2PortHopping: String? = null,
        hy2PinSha256: String? = null,
        ssMethod: String? = null,
        vmessAlterId: Int = 0,
        vmessSecurity: String = "auto",
        vmessHeaderType: String? = null,
        rawUri: String = "",
    ): ProxyOutboundSpec {
        val (flag, country) = CountryFlagResolver.resolve(name)
        return ProxyOutboundSpec(
            protocol = protocol,
            name = name,
            host = host,
            port = port,
            uuidOrPassword = uuidOrPassword,
            flow = flow,
            network = network,
            tlsEnabled = tlsEnabled,
            sni = sni,
            insecure = insecure,
            pinnedPeerCertSha256 = pinnedPeerCertSha256,
            verifyPeerCertByName = verifyPeerCertByName,
            fingerprint = fingerprint,
            alpn = alpn,
            realityPublicKey = realityPublicKey,
            realityShortId = realityShortId,
            realitySpiderX = realitySpiderX,
            transportPath = transportPath,
            transportHost = transportHost,
            grpcServiceName = grpcServiceName,
            grpcAuthority = grpcAuthority,
            xhttpMode = xhttpMode,
            xhttpExtraJson = xhttpExtraJson,
            hy2ObfsType = hy2ObfsType,
            hy2ObfsPassword = hy2ObfsPassword,
            hy2UpMbps = hy2UpMbps,
            hy2DownMbps = hy2DownMbps,
            hy2PortHopping = hy2PortHopping,
            hy2PinSha256 = hy2PinSha256,
            ssMethod = ssMethod,
            vmessAlterId = vmessAlterId,
            vmessSecurity = vmessSecurity,
            vmessHeaderType = vmessHeaderType,
            rawUri = rawUri,
            flagEmoji = flag,
            countryCode = country,
        )
    }

    private fun decodeBase64Text(raw: String): String? = runCatching {
        String(SubscriptionDecryptor.decodeBase64Flexible(raw), Charsets.UTF_8)
    }.getOrNull()

    private fun displayName(fragment: String?, fallback: String): String {
        val decoded = fragment?.takeIf { it.isNotBlank() }?.let { urlDecode(it) }?.trim()
        return if (!decoded.isNullOrBlank()) decoded else fallback.ifBlank { "Server" }
    }

    internal fun urlDecode(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)

    private fun JsonElement?.safeString(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.safeInt(): Int? = (this as? JsonPrimitive)?.intOrNull

    private fun splitFragment(raw: String): Pair<String, String?> {
        val idx = raw.indexOf('#')
        if (idx < 0) return raw to null
        return raw.substring(0, idx) to raw.substring(idx + 1)
    }

    private fun splitQuery(raw: String): Pair<String, Map<String, String>> {
        val idx = raw.indexOf('?')
        if (idx < 0) return raw to emptyMap()
        val query = raw.substring(idx + 1)
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            if (eq <= 0) {
                map[pair] = ""
            } else {
                map[pair.substring(0, eq)] = urlDecode(pair.substring(eq + 1))
            }
        }
        return raw.substring(0, idx) to map
    }

    internal fun parseHostPort(raw: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int> {
        val value = raw.trim().trimEnd('/')
        if (value.isEmpty()) return "" to defaultPort
        if (value.startsWith("[")) {
            val end = value.indexOf(']')
            if (end > 0) {
                val host = value.substring(1, end)
                val rest = value.substring(end + 1)
                val port = if (rest.startsWith(":")) {
                    rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: defaultPort
                } else {
                    defaultPort
                }
                return host to port
            }
            return value.trim('[', ']') to defaultPort
        }
        // Unbracketed IPv6 literal (multiple colons) must not be split at the last colon.
        val colonCount = value.count { it == ':' }
        if (colonCount > 1) {
            return value to defaultPort
        }
        if (colonCount == 1) {
            val idx = value.indexOf(':')
            val host = value.substring(0, idx)
            val portStr = value.substring(idx + 1)
            val port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: defaultPort
            return host to port
        }
        return value to defaultPort
    }

    private fun parseMbps(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val digits = raw.filter { it.isDigit() }
        return digits.toIntOrNull()?.takeIf { it > 0 }
    }

    private fun parseAlpn(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseAlpnElement(elem: JsonElement?): List<String> {
        if (elem == null) return emptyList()
        return when (elem) {
            is JsonArray -> elem.mapNotNull { it.safeString()?.trim() }.filter { it.isNotEmpty() }
            else -> parseAlpn(elem.safeString())
        }
    }

    private fun isTruthy(raw: String?): Boolean {
        val v = raw?.trim()?.lowercase() ?: return false
        return v == "1" || v == "true" || v == "yes"
    }
}
