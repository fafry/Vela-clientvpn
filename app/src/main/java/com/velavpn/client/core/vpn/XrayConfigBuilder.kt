package com.velavpn.client.core.vpn

import com.velavpn.client.core.nativebridge.RustCoreBridge
import com.velavpn.client.core.nativebridge.RustCoreBridge.NativeCallOutcome
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.DnsMode
import com.velavpn.client.data.prefs.DnsPreset
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class XrayBuildOptions(
    val socksPort: Int = 0,
    val httpPort: Int = 0,
    val enableSocksInbound: Boolean = false,
    val enableHttpInbound: Boolean = false,
    val socksUsername: String? = null,
    val socksPassword: String? = null,
    val httpUsername: String? = null,
    val httpPassword: String? = null,
    val preset: RoutingPreset = RoutingPreset.ALL_VPN,
    val bypassCountryCode: String = "ru",
    val dnsMode: DnsMode = DnsMode.DOH,
    val dnsPreset: DnsPreset = DnsPreset.DEFAULT,
    val fakeDnsEnabled: Boolean = false,
    val tlsFragmentEnabled: Boolean = false,
    val fragmentPackets: String = "tlshello",
    val fragmentLength: String = "10-20",
    val fragmentInterval: String = "10-20",
    val customRules: List<RoutingRuleEntity> = emptyList(),
    val geoFilesAvailable: Boolean = true,
    val preResolvedHosts: Map<String, String> = emptyMap(),
    val routingProfilesEnabled: Boolean = true,
    val muxEnabled: Boolean = false,
    val ipType: IpType = IpType.IPV4,
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val blockQuicEnabled: Boolean = false,
    val applyRoutingToRawJson: Boolean = false,
)

object XrayConfigBuilder {

    private val UTILITY_PROTOCOLS = setOf("direct", "freedom", "blackhole", "dns")
    private const val DNS_OUT_TAG = "dns-out"
    private const val DNS_INTERNAL_TAG = "dns-internal"
    private const val FALLBACK_DNS = "https://1.1.1.1/dns-query"
    private val DNS_URI_SCHEMES = setOf(
        "https", "h2c", "tcp", "udp",
    )
    private val EXPLICIT_PRIVATE_CIDRS = listOf(
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "fc00::/7",
        "fe80::/10",
    )
    private val IPV4_LITERAL_RE = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")

    private fun isValidXrayDnsAddress(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty()) return false
        // Reject localhost and *+local schemes to prevent direct ISP/TSPU DNS leaks.
        if (value.equals("localhost", ignoreCase = true)) return false
        if (value.equals("fakedns", ignoreCase = true)) return true
        if (IPV4_LITERAL_RE.matches(value)) return true
        if (value.contains(':') && value.none { it.isWhitespace() } &&
            (value.contains("::") || value.count { it == ':' } >= 2)
        ) return true
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return scheme in DNS_URI_SCHEMES && !uri.host.isNullOrBlank()
    }

    private fun isAllowedPreservedInbound(obj: JsonObject, options: XrayBuildOptions): Boolean {
        val proto = protocolOf(obj)
        if (proto != "dokodemo-door") return false
        val listen = (obj["listen"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (listen != "127.0.0.1" && listen != "::1") return false
        val port = (obj["port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        return port != options.socksPort && port != options.httpPort
    }

    fun stripUntrustedInbounds(
        configJson: String,
        options: XrayBuildOptions = XrayBuildOptions(),
    ): String = runCatching {
        val root = json.parseToJsonElement(configJson).jsonObject.toMutableMap()
        val allowedTags = buildSet {
            if (options.enableSocksInbound) add("socks-in")
            if (options.enableHttpInbound) add("http-in")
        }
        val existing = (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val filtered = existing.filter { obj ->
            tagOf(obj) in allowedTags || isAllowedPreservedInbound(obj, options)
        }
        root["inbounds"] = JsonArray(filtered)
        json.encodeToString(JsonObject(root))
    }.getOrDefault(configJson)

    fun stripGeoRulesFromJson(configJson: String): String = runCatching {
        val root = json.parseToJsonElement(configJson).jsonObject
        val mutable = root.toMutableMap()
        stripGeoRulesFromConfig(mutable)
        json.encodeToString(JsonObject(mutable))
    }.getOrDefault(configJson)

    fun isMuxSupported(spec: ProxyOutboundSpec): Boolean {
        if (spec.protocol == ProxyProtocol.HYSTERIA2) return false
        if (spec.protocol == ProxyProtocol.VLESS && !spec.flow.isNullOrBlank()) return false
        return spec.protocol in setOf(
            ProxyProtocol.VLESS,
            ProxyProtocol.VMESS,
            ProxyProtocol.TROJAN,
            ProxyProtocol.SHADOWSOCKS,
            ProxyProtocol.RAW_XRAY,
        )
    }

    fun isMuxSupportedRawOutbound(obj: JsonObject): Boolean {
        val proto = protocolOf(obj)
        if (proto == "hysteria2" || proto == "hysteria") return false
        val settings = obj["settings"] as? JsonObject ?: return true
        val vnext = (settings["vnext"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return true
        val users = (vnext["users"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return true
        val flow = (users["flow"] as? JsonPrimitive)?.contentOrNull
        return flow.isNullOrBlank()
    }

    private fun muxObject(): JsonObject = buildJsonObject {
        put("enabled", true)
        put("concurrency", 8)
        put("xudpConcurrency", 16)
        put("xudpProxyUDP443", "reject")
    }

    private val STRIPPED_META_KEYS = setOf(
        "remarks",
        "remark",
        "id",
        "name",
        "ps",
        "title",
        "description",
        "version",
        "sub",
        "group",
        "__meta__",
    )

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun buildXrayConfigJson(
        spec: ProxyOutboundSpec,
        options: XrayBuildOptions = XrayBuildOptions(),
    ): String {
        when (val outcome = RustCoreBridge.buildXrayConfigOutcome(spec, options)) {
            is NativeCallOutcome.Success -> {
                val cfg = outcome.value
                if (!cfg.isNullOrBlank()) {
                    val cleaned = if (spec.protocol == ProxyProtocol.RAW_XRAY) stripUntrustedInbounds(cfg, options) else cfg
                    return if (!options.geoFilesAvailable) stripGeoRulesFromJson(cleaned) else cleaned
                }
            }
            is NativeCallOutcome.Failure -> throw IllegalArgumentException(outcome.error)
            null -> Unit
        }
        if (spec.protocol == ProxyProtocol.RAW_XRAY) {
            val raw = spec.rawFullConfigJson
            if (!raw.isNullOrBlank()) {
                val normalized = normalizeRawXrayConfig(raw, options)
                return if (!options.geoFilesAvailable) stripGeoRulesFromJson(normalized) else normalized
            }
        }
        val built = json.encodeToString(buildStandardConfig(spec, options))
        return if (!options.geoFilesAvailable) stripGeoRulesFromJson(built) else built
    }

    fun buildXrayChainConfigJson(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: XrayBuildOptions = XrayBuildOptions(),
    ): String {
        when (val outcome = RustCoreBridge.buildXrayChainConfigOutcome(entrySpec, exitSpec, options)) {
            is NativeCallOutcome.Success -> {
                val cfg = outcome.value
                if (!cfg.isNullOrBlank()) {
                    return if (!options.geoFilesAvailable) stripGeoRulesFromJson(cfg) else cfg
                }
            }
            is NativeCallOutcome.Failure -> throw IllegalArgumentException(outcome.error)
            null -> Unit
        }
        val entryRaw = if (entrySpec.protocol == ProxyProtocol.RAW_XRAY && !entrySpec.rawFullConfigJson.isNullOrBlank()) {
            val parsed = runCatching { json.parseToJsonElement(entrySpec.rawFullConfigJson) }.getOrNull()
            val arr = (parsed as? JsonObject)?.get("outbounds") as? JsonArray ?: (parsed as? JsonArray)?.let {
                (it.firstOrNull() as? JsonObject)?.get("outbounds") as? JsonArray
            }
            arr?.mapNotNull { it as? JsonObject }?.firstOrNull { protocolOf(it) !in UTILITY_PROTOCOLS }
        } else null
        val exitRaw = if (exitSpec.protocol == ProxyProtocol.RAW_XRAY && !exitSpec.rawFullConfigJson.isNullOrBlank()) {
            val parsed = runCatching { json.parseToJsonElement(exitSpec.rawFullConfigJson) }.getOrNull()
            val arr = (parsed as? JsonObject)?.get("outbounds") as? JsonArray ?: (parsed as? JsonArray)?.let {
                (it.firstOrNull() as? JsonObject)?.get("outbounds") as? JsonArray
            }
            arr?.mapNotNull { it as? JsonObject }?.firstOrNull { protocolOf(it) !in UTILITY_PROTOCOLS }
        } else null

        val entryMap = (entryRaw?.let(::validateAndSanitizeRawTlsSettings) ?: proxyOutbound(entrySpec, options)).toMutableMap()
        entryMap["tag"] = JsonPrimitive("entry-proxy")
        if (!entrySpec.flow.isNullOrBlank() && entrySpec.protocol == ProxyProtocol.VLESS) {
            entryMap.remove("mux")
        }
        if (entrySpec.protocol != ProxyProtocol.WIREGUARD) {
            val entrySs = (entryMap["streamSettings"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val entrySockopt = (entrySs["sockopt"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            entrySockopt.putIfAbsent("tcpNoDelay", JsonPrimitive(true))
            entrySockopt.putIfAbsent("tcpKeepAliveInterval", JsonPrimitive(15))
            if (options.tlsFragmentEnabled &&
                (entrySpec.tlsEnabled || !entrySpec.sni.isNullOrBlank() || !entrySpec.realityPublicKey.isNullOrBlank())
            ) {
                entrySockopt["dialerProxy"] = JsonPrimitive("fragment")
            }
            entrySs["sockopt"] = JsonObject(entrySockopt)
            entryMap["streamSettings"] = JsonObject(entrySs)
        }

        val exitMap = (exitRaw?.let(::validateAndSanitizeRawTlsSettings) ?: proxyOutbound(exitSpec, options)).toMutableMap()
        exitMap["tag"] = JsonPrimitive("proxy")
        if (!exitSpec.flow.isNullOrBlank() && exitSpec.protocol == ProxyProtocol.VLESS) {
            exitMap.remove("mux")
        }
        if (exitSpec.protocol != ProxyProtocol.WIREGUARD) {
            val ss = (exitMap["streamSettings"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val sockopt = (ss["sockopt"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            sockopt["dialerProxy"] = JsonPrimitive("entry-proxy")
            ss["sockopt"] = JsonObject(sockopt)
            exitMap["streamSettings"] = JsonObject(ss)
        }

        val base = buildStandardConfig(entrySpec, options).toMutableMap()
        val outboundsList = buildList {
            add(JsonObject(exitMap))
            add(JsonObject(entryMap))
            add(dnsOutbound())
            add(directOutbound())
            add(blockOutbound())
            if (options.tlsFragmentEnabled) add(fragmentOutbound(options))
        }
        base["outbounds"] = JsonArray(outboundsList)
        val built = json.encodeToString(JsonObject(base))
        return if (!options.geoFilesAvailable) stripGeoRulesFromJson(built) else built
    }

    fun ensureSocksInboundForFallback(
        configJson: String,
        socksPort: Int = 10808,
        socksUsername: String? = null,
        socksPassword: String? = null,
    ): String = runCatching {
        val root = json.parseToJsonElement(configJson).jsonObject.toMutableMap()
        val inbounds = (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val hasSocksTagOrPort = inbounds.any { obj ->
            val port = (obj["port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            tagOf(obj) == "socks-in" || port == socksPort
        }
        if (hasSocksTagOrPort) return configJson
        val updated = listOf(
            socksInbound(
                XrayBuildOptions(
                    socksPort = socksPort,
                    enableSocksInbound = true,
                    socksUsername = socksUsername,
                    socksPassword = socksPassword,
                ),
            ),
        ) + inbounds
        root["inbounds"] = JsonArray(updated)
        json.encodeToString(JsonObject(root))
    }.getOrDefault(configJson)

    fun injectPreResolvedHosts(
        configJson: String,
        hosts: Map<String, String>,
    ): String {
        if (hosts.isEmpty()) return configJson
        return runCatching {
            val root = json.parseToJsonElement(configJson).jsonObject.toMutableMap()
            val dnsMap = (root["dns"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            val mergedHosts = (dnsMap["hosts"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
            hosts.forEach { (host, ip) ->
                if (host.isNotBlank() && ip.isNotBlank()) {
                    mergedHosts[host.trim()] = JsonPrimitive(ip.trim())
                }
            }
            if (mergedHosts.isNotEmpty()) dnsMap["hosts"] = JsonObject(mergedHosts)
            root["dns"] = JsonObject(dnsMap)
            json.encodeToString(JsonObject(root))
        }.getOrDefault(configJson)
    }

    fun extractProxyHost(rawJson: String): String? = runCatching {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val outbounds = root["outbounds"] as? JsonArray ?: return@runCatching null
        val candidates = outbounds.mapNotNull { it as? JsonObject }
            .filter { protocolOf(it) !in UTILITY_PROTOCOLS }
        (candidates.firstOrNull { tagOf(it) == "entry-proxy" } ?: candidates.firstOrNull())
            ?.let { outboundAddress(it) }
    }.getOrNull()

    private fun protocolOf(obj: JsonObject): String =
        (obj["protocol"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()

    private fun tagOf(obj: JsonObject): String =
        (obj["tag"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun outboundAddress(obj: JsonObject): String? {
        val settings = obj["settings"] as? JsonObject ?: return null
        fun firstAddress(arr: JsonElement?): String? {
            val first = (arr as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
            return (first["address"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        return firstAddress(settings["vnext"])
            ?: firstAddress(settings["servers"])
            ?: (settings["address"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun dnsOutbound(): JsonObject = buildJsonObject {
        put("protocol", "dns")
        put("tag", DNS_OUT_TAG)
    }

    private fun dnsRoutingRule(): JsonObject = buildJsonObject {
        put("type", "field")
        put("inboundTag", buildJsonArray { add(JsonPrimitive("socks-in")); add(JsonPrimitive("tun-in")) })
        put("port", 53)
        put("outboundTag", DNS_OUT_TAG)
    }

    private fun dnsInternalRoutingRule(proxyTag: String): JsonObject = buildJsonObject {
        put("type", "field")
        put("inboundTag", buildJsonArray { add(JsonPrimitive(DNS_INTERNAL_TAG)) })
        put("outboundTag", proxyTag)
    }

    private fun quicBlockRule(): JsonObject = buildJsonObject {
        put("type", "field")
        put("network", "udp")
        put("port", 443)
        put("outboundTag", "block")
    }

    private fun isDnsInternalRule(obj: JsonObject): Boolean {
        val tags = (obj["inboundTag"] as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        return DNS_INTERNAL_TAG in tags
    }

    private fun isQuicBlockRule(obj: JsonObject): Boolean {
        val tag = (obj["outboundTag"] as? JsonPrimitive)?.contentOrNull ?: return false
        if (tag != "block") return false
        val isUdp = (obj["network"] as? JsonPrimitive)?.contentOrNull?.trim()?.equals("udp", ignoreCase = true) == true
        val is443 = (obj["port"] as? JsonPrimitive)?.contentOrNull?.trim() == "443"
        return isUdp && is443
    }

    private fun primaryProxyTag(root: Map<String, JsonElement>): String {
        val outbounds = (root["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        return outbounds.firstOrNull { protocolOf(it) !in UTILITY_PROTOCOLS }
            ?.let(::tagOf)
            ?.takeIf { it.isNotEmpty() }
            ?: "proxy"
    }

    private fun isDns53Rule(obj: JsonObject): Boolean {
        val tags = (obj["inboundTag"] as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if ("socks-in" !in tags && "tun-in" !in tags) return false
        val port = obj["port"]
        val portStr = when (port) {
            is JsonPrimitive -> port.contentOrNull
            is JsonArray -> port.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
            else -> null
        }
        return portStr?.trim() == "53"
    }

    fun normalizeRawXrayConfig(
        raw: String,
        options: XrayBuildOptions = XrayBuildOptions(),
    ): String {
        RustCoreBridge.normalizeXrayJsonOrNull(raw, options)?.let {
            val cleaned = stripUntrustedInbounds(it, options)
            return if (!options.geoFilesAvailable) stripGeoRulesFromJson(cleaned) else cleaned
        }
        val root = json.parseToJsonElement(raw).jsonObject.toMutableMap()

        // 1. Strip subscription metadata keys unsupported by Xray-core.
        for (metaKey in STRIPPED_META_KEYS) {
            root.remove(metaKey)
        }

        // 2. Replace pre-existing inbounds with clean local loopback SOCKS5 (+ optional HTTP),
        //    only preserving loopback-bound dokodemo-door (e.g. local dns-in).
        val existingInbounds = (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val preservedInbounds = existingInbounds.filter { obj ->
            isAllowedPreservedInbound(obj, options)
        }
        val cleanInbounds = buildList {
            if (options.enableSocksInbound) add(socksInbound(options))
            if (options.enableHttpInbound) add(httpInbound(options))
            addAll(preservedInbounds)
        }
        root["inbounds"] = JsonArray(cleanInbounds)

        // 3. Keep proxy outbound(s) first so default traffic routes through proxy; ensure dns-out & direct exist.
        val existingOutbounds = (root["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val proxyOutbounds = existingOutbounds
            .filter { protocolOf(it) !in UTILITY_PROTOCOLS }
            .map(::validateAndSanitizeRawTlsSettings)
            .toMutableList()
        val utilityOutbounds = existingOutbounds.filter { protocolOf(it) in UTILITY_PROTOCOLS }
        if (options.muxEnabled && proxyOutbounds.isNotEmpty()) {
            val first = proxyOutbounds[0]
            if (isMuxSupportedRawOutbound(first)) {
                proxyOutbounds[0] = JsonObject(first.toMutableMap().apply { put("mux", muxObject()) })
            }
        }
        val orderedOutbounds = buildList {
            addAll(proxyOutbounds)
            addAll(utilityOutbounds)
        }.toMutableList()
        if (orderedOutbounds.none { tagOf(it) == DNS_OUT_TAG }) {
            val insertIdx = proxyOutbounds.size.coerceAtMost(orderedOutbounds.size)
            orderedOutbounds.add(insertIdx, dnsOutbound())
        }
        if (orderedOutbounds.none { tagOf(it) == "direct" }) {
            orderedOutbounds.add(directOutbound())
        }
        if (orderedOutbounds.none { tagOf(it) == "block" }) {
            orderedOutbounds.add(blockOutbound())
        }
        root["outbounds"] = JsonArray(orderedOutbounds)

        // 4. Ensure info access logs, traffic statistics, and policy counters are enabled.
        val logMap = (root["log"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        logMap["loglevel"] = JsonPrimitive("info")
        root["log"] = JsonObject(logMap)

        if (root["stats"] == null) root["stats"] = buildJsonObject {}
        val policy = (root["policy"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val system = (policy["system"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        system["statsOutboundUplink"] = JsonPrimitive(true)
        system["statsOutboundDownlink"] = JsonPrimitive(true)
        policy["system"] = JsonObject(system)
        root["policy"] = JsonObject(policy)

        // 5. Normalize DNS section: no localhost loops, TCP/DoH remote servers, UseIPv4, preserve + merge hosts.
        root["dns"] = normalizeDnsObject(root["dns"] as? JsonObject, options)

        // 6. If geoip.dat / geosite.dat are absent, strip geoip:/geosite: matchers so Xray starts cleanly.
        if (!options.geoFilesAvailable) {
            stripGeoRulesFromConfig(root)
        }

        // 6a. Optional Vela routing overlay on top of raw Xray JSON.
        if (options.applyRoutingToRawJson) {
            val proxyTagForOverlay = primaryProxyTag(root)
            val overlay = buildVelaOverlayRulesXray(options, proxyTagForOverlay)
            if (overlay.isNotEmpty()) {
                val rObj = (root["routing"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
                val existingRules = (rObj["rules"] as? JsonArray)?.toList().orEmpty()
                rObj["rules"] = JsonArray(overlay + existingRules)
                root["routing"] = JsonObject(rObj)
            }
        }

        // 7. Guarantee DNS interception & internal DNS rules are FIRST in routing.rules,
        //    domainStrategy is IPIfNonMatch (not AsIs), QUIC/IPv6 block rules sit before catch-all,
        //    and catch-all proxy exists.
        val proxyTag = primaryProxyTag(root)
        val firstProxyIsHy2 = proxyOutbounds.firstOrNull()?.let {
            val p = protocolOf(it)
            p == "hysteria2" || p == "hysteria"
        } ?: false
        val routingObj = (root["routing"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val currentStrategy = (routingObj["domainStrategy"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (currentStrategy.isEmpty() || currentStrategy.equals("AsIs", ignoreCase = true)) {
            routingObj["domainStrategy"] = JsonPrimitive("IPIfNonMatch")
        }
        val rules = (routingObj["rules"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.toMutableList()
            ?: mutableListOf()
        rules.removeAll { isDns53Rule(it) || isDnsInternalRule(it) }
        rules.add(0, dnsRoutingRule())
        rules.add(1, dnsInternalRoutingRule(proxyTag))
        val insertIdx = rules.indexOfFirst { isCatchAllProxyRule(it, proxyTag) }.takeIf { it >= 0 } ?: rules.size
        var pos = insertIdx
        if (options.blockQuicEnabled && !firstProxyIsHy2 && rules.none { isQuicBlockRule(it) }) {
            rules.add(pos, quicBlockRule())
            pos++
        }
        if (options.ipType == IpType.IPV4 && rules.none { isIpv6BlockRule(it) }) {
            rules.add(pos, ipv6BlockRule())
        }
        if (rules.none { isCatchAllProxyRule(it, proxyTag) }) {
            rules.add(
                buildJsonObject {
                    put("type", "field")
                    put("port", "0-65535")
                    put("outboundTag", proxyTag)
                },
            )
        }
        routingObj["rules"] = JsonArray(rules)
        root["routing"] = JsonObject(routingObj)

        return json.encodeToString(JsonObject(root))
    }

    private fun buildVelaOverlayRulesXray(
        options: XrayBuildOptions,
        proxyTag: String = "proxy",
    ): List<JsonObject> = buildList {
        options.customRules
            .filter { it.enabled && it.pattern.isNotBlank() }
            .forEach { rule ->
                val base = customRule(rule)
                val ob = (base["outboundTag"] as? JsonPrimitive)?.contentOrNull
                if (ob == "proxy" && proxyTag != "proxy") {
                    add(JsonObject(base.toMutableMap().apply { put("outboundTag", JsonPrimitive(proxyTag)) }))
                } else {
                    add(base)
                }
            }
        if (options.routingProfilesEnabled) {
            when (options.preset) {
                RoutingPreset.BYPASS_LOCAL_AND_COUNTRY -> {
                    if (options.geoFilesAvailable) {
                        add(
                            buildJsonObject {
                                put("type", "field")
                                put("ip", buildJsonArray { add(JsonPrimitive("geoip:private")) })
                                put("outboundTag", "direct")
                            },
                        )
                        val cc = options.bypassCountryCode.trim()
                        if (cc.isNotEmpty()) {
                            add(
                                buildJsonObject {
                                    put("type", "field")
                                    put("domain", buildJsonArray { add(JsonPrimitive("geosite:$cc")) })
                                    put("outboundTag", "direct")
                                },
                            )
                            add(
                                buildJsonObject {
                                    put("type", "field")
                                    put("ip", buildJsonArray { add(JsonPrimitive("geoip:$cc")) })
                                    put("outboundTag", "direct")
                                },
                            )
                        }
                    } else {
                        add(
                            buildJsonObject {
                                put("type", "field")
                                put("ip", buildJsonArray { EXPLICIT_PRIVATE_CIDRS.forEach { add(JsonPrimitive(it)) } })
                                put("outboundTag", "direct")
                            },
                        )
                    }
                }
                RoutingPreset.ADBLOCK -> {
                    if (options.geoFilesAvailable) {
                        add(
                            buildJsonObject {
                                put("type", "field")
                                put("domain", buildJsonArray { add(JsonPrimitive("geosite:category-ads-all")) })
                                put("outboundTag", "block")
                            },
                        )
                    }
                }
                RoutingPreset.ALL_VPN -> Unit
            }
        }
    }

    private fun ipv6BlockRule(): JsonObject = buildJsonObject {
        put("type", "field")
        put("ip", buildJsonArray { add(JsonPrimitive("::/0")) })
        put("outboundTag", "block")
    }

    private fun isIpv6BlockRule(obj: JsonObject): Boolean {
        val tag = (obj["outboundTag"] as? JsonPrimitive)?.contentOrNull ?: return false
        if (tag != "block") return false
        val ips = obj["ip"] as? JsonArray ?: return false
        return ips.any { (it as? JsonPrimitive)?.contentOrNull == "::/0" }
    }

    private fun isCatchAllProxyRule(obj: JsonObject, proxyTag: String = "proxy"): Boolean {
        val tag = (obj["outboundTag"] as? JsonPrimitive)?.contentOrNull ?: return false
        if (tag != proxyTag) return false
        val port = (obj["port"] as? JsonPrimitive)?.contentOrNull?.trim()
        val network = (obj["network"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        return port == "0-65535" || network == "tcp,udp" || network == "udp,tcp"
    }

    private fun normalizeDnsObject(
        existing: JsonObject?,
        options: XrayBuildOptions,
    ): JsonObject {
        val dnsMap = existing?.toMutableMap() ?: mutableMapOf()
        // Strip clientIp to prevent EDNS Client Subnet geo-leaks in raw configs.
        dnsMap.remove("clientIp")
        dnsMap["tag"] = JsonPrimitive(DNS_INTERNAL_TAG)
        dnsMap["servers"] = dnsServersArray(options)
        dnsMap["queryStrategy"] = JsonPrimitive(options.ipType.xrayQueryStrategy)

        val mergedHosts = (dnsMap["hosts"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        options.preResolvedHosts.forEach { (host, ip) ->
            if (host.isNotBlank() && ip.isNotBlank()) {
                mergedHosts[host.trim()] = JsonPrimitive(ip.trim())
            }
        }
        if (mergedHosts.isNotEmpty()) {
            dnsMap["hosts"] = JsonObject(mergedHosts)
        } else {
            dnsMap.remove("hosts")
        }
        return JsonObject(dnsMap)
    }

    private fun dnsServersArray(options: XrayBuildOptions): JsonArray = buildJsonArray {
        if (options.fakeDnsEnabled) add(JsonPrimitive("fakedns"))
        val presetUrl = options.dnsPreset.xrayUrl.takeIf { it.isNotBlank() }
        if (presetUrl != null) {
            add(JsonPrimitive(presetUrl))
        } else {
            val custom = options.customDnsUrl.trim()
            val shouldUseCustom = options.customDnsEnabled || options.dnsPreset == DnsPreset.CUSTOM
            val customValid = shouldUseCustom && custom.isNotEmpty() && isValidXrayDnsAddress(custom)
            if (shouldUseCustom && custom.isNotEmpty() && !customValid) {
                VpnRuntimeState.appendLog("Custom DNS '$custom' is invalid; using $FALLBACK_DNS", LogSource.XRAY)
            }
            if (customValid) {
                add(JsonPrimitive(custom))
            } else {
                add(JsonPrimitive(FALLBACK_DNS))
            }
        }
        add(JsonPrimitive("tcp://8.8.8.8"))
    }

    private fun stripGeoRulesFromConfig(root: MutableMap<String, JsonElement>) {
        val routingObj = root["routing"] as? JsonObject
        if (routingObj != null) {
            val mutableRouting = routingObj.toMutableMap()
            val rules = routingObj["rules"] as? JsonArray
            if (rules != null) {
                val filteredRules = rules.mapNotNull { sanitizeRoutingRule(it) }
                mutableRouting["rules"] = JsonArray(filteredRules)
            }
            root["routing"] = JsonObject(mutableRouting)
        }

        val dnsObj = root["dns"] as? JsonObject
        val servers = dnsObj?.get("servers") as? JsonArray
        if (dnsObj != null && servers != null) {
            val sanitized = mutableListOf<JsonElement>()
            for (elem in servers) {
                val srv = elem as? JsonObject
                val domains = srv?.get("domains") as? JsonArray
                if (srv == null || domains == null) {
                    sanitized.add(elem)
                    continue
                }
                val nonGeo = domains.filterNot { isGeoRuleToken(it) }
                if (nonGeo.isEmpty() && domains.isNotEmpty()) {
                    continue
                } else if (nonGeo.size != domains.size) {
                    val copy = srv.toMutableMap()
                    copy["domains"] = JsonArray(nonGeo)
                    sanitized.add(JsonObject(copy))
                } else {
                    sanitized.add(elem)
                }
            }
            val dnsCopy = dnsObj.toMutableMap()
            if (sanitized.isEmpty() && servers.isNotEmpty()) {
                sanitized.add(JsonPrimitive(FALLBACK_DNS))
                sanitized.add(JsonPrimitive("tcp://8.8.8.8"))
            }
            dnsCopy["servers"] = JsonArray(sanitized)
            root["dns"] = JsonObject(dnsCopy)
        }
    }

    private fun sanitizeRoutingRule(elem: JsonElement): JsonElement? {
        val rule = elem as? JsonObject ?: return elem
        val mutable = rule.toMutableMap()
        var strippedAny = false
        val hadAddrMatcher = listOf("domain", "domains", "ip").any { k ->
            (rule[k] as? JsonArray)?.isNotEmpty() == true
        }

        for (key in listOf("domain", "domains", "ip")) {
            val arr = rule[key] as? JsonArray ?: continue
            val remaining = arr.filterNot { isGeoRuleToken(it) }
            if (remaining.size != arr.size) {
                strippedAny = true
                if (remaining.isEmpty()) {
                    mutable.remove(key)
                } else {
                    mutable[key] = JsonArray(remaining)
                }
            }
        }

        if (!strippedAny) return elem

        val hasRemainingAddrMatcher = listOf("domain", "domains", "ip").any { k ->
            (mutable[k] as? JsonArray)?.isNotEmpty() == true
        }
        if (hasRemainingAddrMatcher) return JsonObject(mutable)

        // Never turn a stripped geo rule (e.g. {"domain":["geosite:ru"],"network":"tcp,udp","outboundTag":"direct"})
        // into a broad catch-all rule that leaks all traffic direct.
        if (hadAddrMatcher) {
            val hasSpecificNonAddr = listOf("source", "user", "protocol", "attrs").any { k ->
                val v = mutable[k] ?: return@any false
                when (v) {
                    is JsonArray -> v.isNotEmpty()
                    is JsonPrimitive -> !v.contentOrNull.isNullOrBlank()
                    else -> true
                }
            }
            if (!hasSpecificNonAddr) return null
        }
        return JsonObject(mutable)
    }

    private fun isGeoRuleToken(elem: JsonElement): Boolean {
        val s = (elem as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: return false
        return s.startsWith("geoip:") || s.startsWith("geosite:") || s.startsWith("ext:")
    }

    private fun buildStandardConfig(spec: ProxyOutboundSpec, options: XrayBuildOptions): JsonObject =
        buildJsonObject {
            put("log", buildJsonObject { put("loglevel", "info") })
            put("stats", buildJsonObject {})
            put(
                "policy",
                buildJsonObject {
                    put(
                        "system",
                        buildJsonObject {
                            put("statsOutboundUplink", true)
                            put("statsOutboundDownlink", true)
                        },
                    )
                },
            )
            put("dns", buildDns(options))
            put("inbounds", buildJsonArray {
                if (options.enableSocksInbound) add(socksInbound(options))
                if (options.enableHttpInbound) add(httpInbound(options))
            })
            put("outbounds", buildJsonArray {
                add(proxyOutbound(spec, options))
                add(dnsOutbound())
                add(directOutbound())
                add(blockOutbound())
                if (options.tlsFragmentEnabled) add(fragmentOutbound(options))
            })
            put("routing", buildRouting(options, spec.protocol == ProxyProtocol.HYSTERIA2))
        }

    private fun socksInbound(options: XrayBuildOptions): JsonObject = buildJsonObject {
        val port = if (options.socksPort > 0) options.socksPort else 10808
        val user = options.socksUsername?.trim()?.takeIf { it.isNotEmpty() }
        val pass = options.socksPassword?.trim()?.takeIf { it.isNotEmpty() }
        put("tag", "socks-in")
        put("listen", "127.0.0.1")
        put("port", port)
        put("protocol", "socks")
        put(
            "settings",
            buildJsonObject {
                if (user != null && pass != null) {
                    put("auth", "password")
                    put(
                        "accounts",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("user", user)
                                    put("pass", pass)
                                },
                            )
                        },
                    )
                } else {
                    put("auth", "noauth")
                }
                put("udp", true)
            },
        )
        put("sniffing", sniffing())
    }

    private fun httpInbound(options: XrayBuildOptions): JsonObject = buildJsonObject {
        val port = if (options.httpPort > 0) options.httpPort else 10809
        val user = options.httpUsername?.trim()?.takeIf { it.isNotEmpty() }
        val pass = options.httpPassword?.trim()?.takeIf { it.isNotEmpty() }
        put("tag", "http-in")
        put("listen", "127.0.0.1")
        put("port", port)
        put("protocol", "http")
        if (user != null && pass != null) {
            put(
                "settings",
                buildJsonObject {
                    put(
                        "accounts",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("user", user)
                                    put("pass", pass)
                                },
                            )
                        },
                    )
                },
            )
        }
        put("sniffing", sniffing())
    }

    private fun sniffing(): JsonObject = buildJsonObject {
        put("enabled", true)
        put(
            "destOverride",
            buildJsonArray {
                add(JsonPrimitive("http"))
                add(JsonPrimitive("tls"))
                add(JsonPrimitive("quic"))
                add(JsonPrimitive("fakedns"))
            },
        )
    }

    private fun buildDns(options: XrayBuildOptions): JsonObject = buildJsonObject {
        put("tag", DNS_INTERNAL_TAG)
        put("servers", dnsServersArray(options))
        put("queryStrategy", options.ipType.xrayQueryStrategy)
        if (options.preResolvedHosts.isNotEmpty()) {
            put(
                "hosts",
                buildJsonObject {
                    options.preResolvedHosts.forEach { (host, ip) ->
                        if (host.isNotBlank() && ip.isNotBlank()) put(host.trim(), ip.trim())
                    }
                },
            )
        }
    }

    private fun proxyOutbound(spec: ProxyOutboundSpec, options: XrayBuildOptions): JsonObject =
        buildJsonObject {
            put("protocol", spec.protocol.name.lowercase())
            put("tag", "proxy")
            put("settings", proxySettings(spec))
            if (spec.protocol != ProxyProtocol.WIREGUARD) {
                put("streamSettings", streamSettings(spec, options))
            }
            if (options.muxEnabled && isMuxSupported(spec)) {
                put("mux", muxObject())
            }
        }

    private fun proxySettings(spec: ProxyOutboundSpec): JsonObject = buildJsonObject {
        when (spec.protocol) {
            ProxyProtocol.VLESS -> put(
                "vnext",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("address", spec.host)
                            put("port", spec.port)
                            put(
                                "users",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("id", spec.uuidOrPassword)
                                            put("encryption", "none")
                                            if (!spec.flow.isNullOrBlank()) put("flow", spec.flow)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            ProxyProtocol.VMESS -> put(
                "vnext",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("address", spec.host)
                            put("port", spec.port)
                            put(
                                "users",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("id", spec.uuidOrPassword)
                                            put("alterId", spec.vmessAlterId)
                                            put("security", spec.vmessSecurity)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
            ProxyProtocol.TROJAN -> put(
                "servers",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("address", spec.host)
                            put("port", spec.port)
                            put("password", spec.uuidOrPassword)
                        },
                    )
                },
            )
            ProxyProtocol.SHADOWSOCKS -> put(
                "servers",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("address", spec.host)
                            put("port", spec.port)
                            put("method", spec.ssMethod?.takeIf { it.isNotBlank() } ?: "aes-256-gcm")
                            put("password", spec.uuidOrPassword)
                        },
                    )
                },
            )
            ProxyProtocol.WIREGUARD -> {
                val endpoint = if (spec.host.contains(':') && !spec.host.startsWith('[')) {
                    "[${spec.host}]:${spec.port}"
                } else {
                    "${spec.host}:${spec.port}"
                }
                val addrs = spec.wgAddress.ifEmpty { listOf("10.0.0.2/32") }
                val allowed = spec.wgAllowedIps.ifEmpty { listOf("0.0.0.0/0", "::/0") }
                put("secretKey", spec.uuidOrPassword)
                put("address", buildJsonArray { addrs.forEach { add(JsonPrimitive(it)) } })
                put(
                    "peers",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("publicKey", spec.wgPublicKey.orEmpty())
                                if (!spec.wgPreSharedKey.isNullOrBlank()) {
                                    put("preSharedKey", spec.wgPreSharedKey)
                                }
                                put("endpoint", endpoint)
                                spec.wgKeepAlive?.takeIf { it > 0 }?.let { put("keepAlive", it) }
                                put("allowedIPs", buildJsonArray { allowed.forEach { add(JsonPrimitive(it)) } })
                            },
                        )
                    },
                )
                put("mtu", spec.wgMtu ?: 1420)
                put("noKernelTun", true)
                if (spec.wgReserved.size == 3) {
                    put("reserved", buildJsonArray { spec.wgReserved.forEach { add(JsonPrimitive(it)) } })
                }
            }
            else -> {}
        }
    }

    private fun validateAndSanitizeRawTlsSettings(outbound: JsonObject): JsonObject {
        val ss = outbound["streamSettings"] as? JsonObject ?: return outbound
        val tls = ss["tlsSettings"] as? JsonObject ?: return outbound
        val allowInsecure = (tls["allowInsecure"] as? JsonPrimitive)?.contentOrNull?.let {
            it.equals("true", ignoreCase = true) || it == "1"
        } ?: false
        if (!allowInsecure) return outbound

        val hasPcs = (tls["pinnedPeerCertSha256"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        val hasVcn = (tls["verifyPeerCertByName"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        if (!hasPcs && !hasVcn) {
            throw IllegalArgumentException(
                "Узел использует allowInsecure=true без pinnedPeerCertSha256/verifyPeerCertByName, что не поддерживается в Xray 26.3.27 (после 01.06.2026).",
            )
        }
        val cleanTls = tls.toMutableMap().apply { remove("allowInsecure") }
        val cleanSs = ss.toMutableMap().apply { put("tlsSettings", JsonObject(cleanTls)) }
        return JsonObject(outbound.toMutableMap().apply { put("streamSettings", JsonObject(cleanSs)) })
    }

    private fun streamSettings(spec: ProxyOutboundSpec, options: XrayBuildOptions): JsonObject =
        buildJsonObject {
            put("network", mapNetwork(spec.network))
            val reality = !spec.realityPublicKey.isNullOrBlank()
            put("security", when {
                reality -> "reality"
                spec.tlsEnabled -> "tls"
                else -> "none"
            })
            if (reality) {
                put(
                    "realitySettings",
                    buildJsonObject {
                        put("serverName", spec.sni?.takeIf { it.isNotBlank() } ?: spec.host)
                        put("fingerprint", spec.fingerprint?.takeIf { it.isNotBlank() } ?: "chrome")
                        put("publicKey", spec.realityPublicKey)
                        put("shortId", spec.realityShortId ?: "")
                        put("spiderX", spec.realitySpiderX ?: "/")
                    },
                )
            }
            if (spec.tlsEnabled && !reality) {
                val pcs = spec.pinnedPeerCertSha256?.trim()?.takeIf { it.isNotEmpty() }
                val vcn = spec.verifyPeerCertByName?.trim()?.takeIf { it.isNotEmpty() }
                if (spec.insecure && pcs == null && vcn == null) {
                    throw IllegalArgumentException(
                        "Узел требует allowInsecure=true без пиннинга сертификата (pcs/vcn), что не поддерживается в Xray 26.3.27 (после 01.06.2026). Укажите pinnedPeerCertSha256/verifyPeerCertByName или используйте sing-box.",
                    )
                }
                put(
                    "tlsSettings",
                    buildJsonObject {
                        put("serverName", spec.sni?.takeIf { it.isNotBlank() } ?: spec.host)
                        if (pcs != null) put("pinnedPeerCertSha256", pcs)
                        if (vcn != null) put("verifyPeerCertByName", vcn)
                        if (spec.alpn.isNotEmpty()) {
                            put(
                                "alpn",
                                buildJsonArray { spec.alpn.forEach { add(JsonPrimitive(it)) } },
                            )
                        }
                        if (!spec.fingerprint.isNullOrBlank()) put("fingerprint", spec.fingerprint)
                    },
                )
            }
            when (mapNetwork(spec.network)) {
                "ws" -> put(
                    "wsSettings",
                    buildJsonObject {
                        if (!spec.transportPath.isNullOrBlank()) put("path", spec.transportPath)
                        if (!spec.transportHost.isNullOrBlank()) put("host", spec.transportHost)
                    },
                )
                "grpc" -> put(
                    "grpcSettings",
                    buildJsonObject {
                        if (!spec.grpcServiceName.isNullOrBlank()) put("serviceName", spec.grpcServiceName)
                        if (!spec.grpcAuthority.isNullOrBlank()) put("authority", spec.grpcAuthority)
                    },
                )
                "httpupgrade" -> put(
                    "httpupgradeSettings",
                    buildJsonObject {
                        if (!spec.transportPath.isNullOrBlank()) put("path", spec.transportPath)
                        if (!spec.transportHost.isNullOrBlank()) put("host", spec.transportHost)
                    },
                )
                "xhttp" -> put(
                    "xhttpSettings",
                    buildJsonObject {
                        if (!spec.transportPath.isNullOrBlank()) put("path", spec.transportPath)
                        if (!spec.transportHost.isNullOrBlank()) put("host", spec.transportHost)
                        if (!spec.xhttpMode.isNullOrBlank()) put("mode", spec.xhttpMode)
                        val extra = runCatching {
                            json.parseToJsonElement(spec.xhttpExtraJson ?: "") as? JsonObject
                        }.getOrNull()
                        if (extra != null) put("extra", extra)
                    },
                )
                else -> {}
            }
            put(
                "sockopt",
                buildJsonObject {
                    put("tcpNoDelay", true)
                    put("tcpKeepAliveInterval", 15)
                    if (options.tlsFragmentEnabled &&
                        (spec.tlsEnabled || !spec.sni.isNullOrBlank() || !spec.realityPublicKey.isNullOrBlank())
                    ) {
                        put("dialerProxy", "fragment")
                    }
                },
            )
        }

    private fun mapNetwork(network: String): String = when (network.trim().lowercase()) {
        "tcp" -> "raw"
        "splithttp" -> "xhttp"
        "ws", "grpc", "httpupgrade", "xhttp" -> network.trim().lowercase()
        else -> "raw"
    }

    private fun directOutbound(): JsonObject = buildJsonObject {
        put("protocol", "freedom")
        put("tag", "direct")
    }

    private fun blockOutbound(): JsonObject = buildJsonObject {
        put("protocol", "blackhole")
        put("tag", "block")
    }

    private fun fragmentOutbound(options: XrayBuildOptions): JsonObject = buildJsonObject {
        put("protocol", "freedom")
        put("tag", "fragment")
        put(
            "settings",
            buildJsonObject {
                put(
                    "fragment",
                    buildJsonObject {
                        put("packets", options.fragmentPackets)
                        put("length", options.fragmentLength)
                        put("interval", options.fragmentInterval)
                    },
                )
                put("domainStrategy", "AsIs")
            },
        )
    }

    private fun buildRouting(options: XrayBuildOptions, isHysteria2: Boolean = false): JsonObject = buildJsonObject {
        put("domainStrategy", "IPIfNonMatch")
        put(
            "rules",
            buildJsonArray {
                add(dnsRoutingRule())
                add(dnsInternalRoutingRule("proxy"))
                if (options.blockQuicEnabled && !isHysteria2) {
                    add(quicBlockRule())
                }
                if (options.routingProfilesEnabled) {
                    options.customRules
                        .filter { it.enabled && it.pattern.isNotBlank() }
                        .forEach { add(customRule(it)) }
                }
                val isAllVpn = !options.routingProfilesEnabled || options.preset == RoutingPreset.ALL_VPN
                if (isAllVpn) {
                    // Explicit private CIDRs avoid loading geoip.dat / geosite.dat in ALL_VPN mode.
                    add(
                        buildJsonObject {
                            put("type", "field")
                            put("ip", buildJsonArray { EXPLICIT_PRIVATE_CIDRS.forEach { add(JsonPrimitive(it)) } })
                            put("outboundTag", "direct")
                        },
                    )
                } else {
                    add(
                        buildJsonObject {
                            put("type", "field")
                            put("ip", buildJsonArray { add(JsonPrimitive("geoip:private")) })
                            put("outboundTag", "direct")
                        },
                    )
                }
                if (options.routingProfilesEnabled && options.preset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY) {
                    add(
                        buildJsonObject {
                            put("type", "field")
                            put(
                                "domain",
                                buildJsonArray { add(JsonPrimitive("geosite:${options.bypassCountryCode}")) },
                            )
                            put("outboundTag", "direct")
                        },
                    )
                    add(
                        buildJsonObject {
                            put("type", "field")
                            put(
                                "ip",
                                buildJsonArray { add(JsonPrimitive("geoip:${options.bypassCountryCode}")) },
                            )
                            put("outboundTag", "direct")
                        },
                    )
                }
                if (options.routingProfilesEnabled && options.preset == RoutingPreset.ADBLOCK) {
                    add(
                        buildJsonObject {
                            put("type", "field")
                            put(
                                "domain",
                                buildJsonArray { add(JsonPrimitive("geosite:category-ads-all")) },
                            )
                            put("outboundTag", "block")
                        },
                    )
                }
                if (options.ipType == IpType.IPV4) {
                    add(ipv6BlockRule())
                }
                add(
                    buildJsonObject {
                        put("type", "field")
                        put("port", "0-65535")
                        put("outboundTag", "proxy")
                    },
                )
            },
        )
    }

    private fun customRule(rule: RoutingRuleEntity): JsonObject {
        val matchType = runCatching { RoutingMatchType.valueOf(rule.matchType) }
            .getOrDefault(RoutingMatchType.DOMAIN_SUFFIX)
        val action = runCatching { RoutingAction.valueOf(rule.action) }
            .getOrDefault(RoutingAction.DIRECT)
        val tag = when (action) {
            RoutingAction.PROXY -> "proxy"
            RoutingAction.DIRECT -> "direct"
            RoutingAction.BLOCK -> "block"
        }
        val pattern = rule.pattern.trim()
        val lower = pattern.lowercase()
        val fieldKey = when {
            lower.startsWith("geoip:") -> "ip"
            matchType == RoutingMatchType.IP_CIDR -> "ip"
            else -> "domain"
        }
        val fieldValues = when {
            lower.startsWith("geoip:") -> listOf(pattern)
            lower.startsWith("geosite:") || lower.startsWith("domain:") || lower.startsWith("full:") || lower.startsWith("regexp:") -> listOf(pattern)
            matchType == RoutingMatchType.DOMAIN_SUFFIX -> listOf("domain:$pattern")
            matchType == RoutingMatchType.DOMAIN_KEYWORD -> listOf("keyword:$pattern")
            RoutingMatchType.IP_CIDR == matchType -> listOf(pattern)
            else -> listOf(pattern)
        }
        return buildJsonObject {
            put("type", "field")
            put(
                fieldKey,
                buildJsonArray { fieldValues.forEach { add(JsonPrimitive(it)) } },
            )
            put("outboundTag", tag)
        }
    }
}