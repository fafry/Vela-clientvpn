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
import com.velavpn.client.data.prefs.TunnelMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI

data class BuildConfigOptions(
    val preset: RoutingPreset = RoutingPreset.ALL_VPN,
    val bypassCountryCode: String = "ru",
    val dnsMode: DnsMode = DnsMode.DOH,
    val dnsPreset: DnsPreset = DnsPreset.DEFAULT,
    val fakeIpEnabled: Boolean = false,
    val hy2DefaultUpMbps: Int = 50,
    val hy2DefaultDownMbps: Int = 150,
    val customRules: List<RoutingRuleEntity> = emptyList(),
    val ruleSetPaths: Map<String, String> = emptyMap(),
    val tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
    val routingProfilesEnabled: Boolean = true,
    val muxEnabled: Boolean = false,
    val ipType: IpType = IpType.IPV4,
    val customDnsEnabled: Boolean = false,
    val customDnsUrl: String = "",
    val blockQuicEnabled: Boolean = false,
    val socksPort: Int = 0,
    val httpPort: Int = 0,
    val enableSocksInbound: Boolean = false,
    val enableHttpInbound: Boolean = false,
    val localProxyUsername: String? = null,
    val localProxyPassword: String? = null,
    val applyRoutingToRawJson: Boolean = false,
)

object ConfigBuilder {

    private const val PROXY_TAG = "proxy-out"
    private const val DIRECT_TAG = "direct-out"
    private const val BLOCK_TAG = "block-out"
    private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun isMuxSupported(spec: ProxyOutboundSpec): Boolean {
        if (spec.protocol == ProxyProtocol.HYSTERIA2) return false
        if (spec.protocol == ProxyProtocol.VLESS && !spec.flow.isNullOrBlank()) return false
        return spec.protocol in setOf(
            ProxyProtocol.VLESS,
            ProxyProtocol.VMESS,
            ProxyProtocol.TROJAN,
            ProxyProtocol.SHADOWSOCKS,
        )
    }

    private data class ParsedDnsTarget(
        val type: String,
        val host: String,
        val port: Int,
        val path: String?,
    )

    private fun parseCustomDns(rawUrl: String): ParsedDnsTarget? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when (scheme) {
            "https" -> ParsedDnsTarget(
                type = "https",
                host = host,
                port = uri.port.takeIf { it > 0 } ?: 443,
                path = uri.rawPath?.takeIf { it.isNotBlank() } ?: "/dns-query",
            )
            "tls" -> ParsedDnsTarget(
                type = "tls",
                host = host,
                port = uri.port.takeIf { it > 0 } ?: 853,
                path = null,
            )
            "quic" -> ParsedDnsTarget(
                type = "quic",
                host = host,
                port = uri.port.takeIf { it > 0 } ?: 853,
                path = null,
            )
            else -> null
        }
    }

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun buildSingBoxConfigJson(
        spec: ProxyOutboundSpec,
        options: BuildConfigOptions = BuildConfigOptions(),
    ): String {
        when (val outcome = RustCoreBridge.buildSingBoxConfigOutcome(spec, options)) {
            is NativeCallOutcome.Success -> {
                val cfg = outcome.value
                if (!cfg.isNullOrBlank()) {
                    return ensureClashApiSecret(ensureLoopbackProxies(cfg, options))
                }
            }
            is NativeCallOutcome.Failure -> throw IllegalArgumentException(outcome.error)
            null -> Unit
        }
        if (spec.protocol == ProxyProtocol.RAW_SINGBOX && !spec.rawFullConfigJson.isNullOrBlank()) {
            val raw = spec.rawFullConfigJson!!
            val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: throw IllegalArgumentException("Invalid sing-box configuration JSON")
            val hardened = parsed.toMutableMap().apply {
                // Always replace inbounds and clash_api with safe loopback-only values.
                put("inbounds", buildSafeInbounds(options))
            }.let(::JsonObject)
            val enriched = injectClashApiIntoExperimental(hardened).let { obj ->
                val withOverlay = if (options.applyRoutingToRawJson) applyVelaOverlayToRawSingBox(obj, options) else obj
                if (options.ipType == IpType.IPV4) ensureRawIpv6Block(withOverlay) else withOverlay
            }
            return json.encodeToString(enriched)
        }

        val effectivePreset = if (options.routingProfilesEnabled) options.preset else RoutingPreset.ALL_VPN
        val country = options.bypassCountryCode.trim().lowercase().ifBlank { "ru" }
        val ruleSets = buildList {
            if (effectivePreset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY) {
                add("geosite-$country"); add("geoip-$country")
            }
            if (effectivePreset == RoutingPreset.ADBLOCK) {
                add("geosite-category-ads-all")
            }
            if (options.routingProfilesEnabled) {
                options.customRules
                    .filter { it.enabled && it.pattern.isNotBlank() && isGeoRuleSetPattern(it.pattern) }
                    .forEach { add(geoRuleSetTag(it.pattern)) }
            }
        }.distinct()
        val customRemoteDns = when (options.dnsPreset) {
            DnsPreset.CLOUDFLARE_DOH,
            DnsPreset.GOOGLE_DOH,
            DnsPreset.QUAD9_DOH,
            DnsPreset.ADGUARD_DOH,
            DnsPreset.CLOUDFLARE_DOQ,
            DnsPreset.ADGUARD_DOQ -> parseCustomDns(options.dnsPreset.singBoxUrl)
            DnsPreset.CUSTOM -> parseCustomDns(options.customDnsUrl)
            DnsPreset.DEFAULT -> if (options.customDnsEnabled) parseCustomDns(options.customDnsUrl) else null
        }
        if ((options.customDnsEnabled || options.dnsPreset == DnsPreset.CUSTOM) &&
            options.customDnsUrl.isNotBlank() &&
            customRemoteDns == null
        ) {
            VpnRuntimeState.appendLog(
                "Custom DNS URL '${options.customDnsUrl.trim()}' is not supported by sing-box; falling back to default DNS",
                LogSource.SING_BOX,
            )
        }

        return json.encodeToString(
            buildJsonObject {
                putJsonObject("log") {
                    put("level", "info")
                    put("timestamp", true)
                }
                putJsonObject("dns") {
                    val localDnsServer = if (effectivePreset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY && country == "ru") {
                        "77.88.8.8"
                    } else {
                        "1.1.1.1"
                    }
                    putJsonArray("servers") {
                        add(
                            buildJsonObject {
                                put("tag", "local-dns")
                                put("type", "udp")
                                put("server", localDnsServer)
                                put("server_port", 53)
                                put("detour", DIRECT_TAG)
                            }
                        )
                        add(
                            buildJsonObject {
                                put("tag", "remote-dns")
                                if (customRemoteDns != null) {
                                    put("type", customRemoteDns.type)
                                    put("server", customRemoteDns.host)
                                    put("server_port", customRemoteDns.port)
                                    if (!customRemoteDns.path.isNullOrBlank()) {
                                        put("path", customRemoteDns.path)
                                    }
                                    val isIp = IPV4_LITERAL.matches(customRemoteDns.host) || customRemoteDns.host.contains(':')
                                    if (!isIp) {
                                        put("domain_resolver", "local-dns")
                                    }
                                } else {
                                    put("type", if (options.dnsMode == DnsMode.DOH) "https" else "tls")
                                    put("server", "1.1.1.1")
                                    put("server_port", if (options.dnsMode == DnsMode.DOH) 443 else 853)
                                }
                                put("detour", PROXY_TAG)
                            }
                        )
                        if (options.fakeIpEnabled) {
                            add(
                                buildJsonObject {
                                    put("tag", "fakeip-dns")
                                    put("type", "fakeip")
                                    put("inet4_range", "198.18.0.0/15")
                                    if (options.ipType != IpType.IPV4) {
                                        put("inet6_range", "fc00::/18")
                                    }
                                }
                            )
                        }
                    }
                    putJsonArray("rules") {
                        if (effectivePreset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY) {
                            add(
                                buildJsonObject {
                                    put("rule_set", JsonArray(listOf(JsonPrimitive("geosite-$country"))))
                                    put("server", "local-dns")
                                }
                            )
                        }
                        if (effectivePreset == RoutingPreset.ADBLOCK) {
                            add(
                                buildJsonObject {
                                    put("rule_set", JsonArray(listOf(JsonPrimitive("geosite-category-ads-all"))))
                                    put("server", "remote-dns")
                                }
                            )
                        }
                        if (options.fakeIpEnabled) {
                            add(
                                buildJsonObject {
                                    putJsonArray("query_type") { add(JsonPrimitive("A")); add(JsonPrimitive("AAAA")) }
                                    put("server", "fakeip-dns")
                                }
                            )
                        }
                    }
                    put("final", "remote-dns")
                    put("strategy", options.ipType.singBoxStrategy)
                    put("independent_cache", true)
                }
                put("inbounds", buildSafeInbounds(options))
                if (spec.protocol == ProxyProtocol.WIREGUARD) {
                    putJsonArray("endpoints") {
                        add(buildWireGuardEndpoint(spec, PROXY_TAG, detour = null))
                    }
                    putJsonArray("outbounds") {
                        add(buildJsonObject { put("type", "direct"); put("tag", DIRECT_TAG) })
                        add(buildJsonObject { put("type", "block"); put("tag", BLOCK_TAG) })
                    }
                } else {
                    putJsonArray("outbounds") {
                        add(buildProxyOutbound(spec, options))
                        add(buildJsonObject { put("type", "direct"); put("tag", DIRECT_TAG) })
                        add(buildJsonObject { put("type", "block"); put("tag", BLOCK_TAG) })
                    }
                }
                putJsonObject("route") {
                    putJsonArray("rules") {
                        add(buildJsonObject { put("action", "sniff") })
                        add(buildJsonObject { put("protocol", "dns"); put("action", "hijack-dns") })
                        if (options.ipType == IpType.IPV4) {
                            add(
                                buildJsonObject {
                                    putJsonArray("ip_cidr") { add(JsonPrimitive("::/0")) }
                                    put("action", "reject")
                                },
                            )
                        }
                        if (options.blockQuicEnabled && spec.protocol != ProxyProtocol.HYSTERIA2) {
                            add(
                                buildJsonObject {
                                    put("network", "udp")
                                    put("port", 443)
                                    put("action", "reject")
                                },
                            )
                        }
                        add(buildJsonObject { put("ip_is_private", true); put("outbound", DIRECT_TAG) })
                        if (options.routingProfilesEnabled) {
                            options.customRules
                                .filter { it.enabled && it.pattern.isNotBlank() }
                                .forEach { add(customRule(it)) }
                        }
                        if (effectivePreset == RoutingPreset.BYPASS_LOCAL_AND_COUNTRY) {
                            add(
                                buildJsonObject {
                                    putJsonArray("rule_set") {
                                        add(JsonPrimitive("geosite-$country"))
                                        add(JsonPrimitive("geoip-$country"))
                                    }
                                    put("outbound", DIRECT_TAG)
                                }
                            )
                        }
                        if (effectivePreset == RoutingPreset.ADBLOCK) {
                            add(
                                buildJsonObject {
                                    putJsonArray("rule_set") {
                                        add(JsonPrimitive("geosite-category-ads-all"))
                                    }
                                    put("action", "reject")
                                }
                            )
                        }
                    }
                    if (ruleSets.isNotEmpty()) {
                        putJsonArray("rule_set") {
                            ruleSets.forEach { tag ->
                                add(
                                    buildJsonObject {
                                        put("tag", tag)
                                        val path = options.ruleSetPaths[tag]
                                        if (!path.isNullOrBlank() && !path.startsWith("http")) {
                                            put("type", "local")
                                            put("path", path)
                                        } else {
                                            put("type", "remote")
                                            val defaultUrl = if (tag.startsWith("geoip-")) {
                                                "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/$tag.srs"
                                            } else {
                                                "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/$tag.srs"
                                            }
                                            put("url", if (path.isNullOrBlank()) defaultUrl else path)
                                            put("download_detour", DIRECT_TAG)
                                        }
                                        put("format", "binary")
                                    }
                                )
                            }
                        }
                    }
                    put("final", PROXY_TAG)
                    put("auto_detect_interface", true)
                    put("default_domain_resolver", "local-dns")
                }
                putJsonObject("experimental") {
                    putJsonObject("clash_api") {
                        put("external_controller", "127.0.0.1:9090")
                        put("secret", generateClashApiSecret())
                    }
                }
            }
        )
    }

    fun generateClashApiSecret(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun extractClashApiSecret(configJson: String): String? = runCatching {
        val root = json.parseToJsonElement(configJson).jsonObject
        val exp = root["experimental"] as? JsonObject ?: return@runCatching null
        val clashApi = exp["clash_api"] as? JsonObject ?: return@runCatching null
        (clashApi["secret"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun ensureClashApiSecret(rawJson: String): String = runCatching {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val enriched = injectClashApiIntoExperimental(root)
        json.encodeToString(enriched)
    }.getOrDefault(rawJson)

    private fun buildSafeInbounds(options: BuildConfigOptions): JsonArray = buildJsonArray {
        if (options.tunnelMode != TunnelMode.PROXY_ONLY) {
            add(
                buildJsonObject {
                    put("type", "tun")
                    put("tag", "tun-in")
                    putJsonArray("address") {
                        if (options.ipType == IpType.IPV4 || options.ipType == IpType.IPV4_IPV6) {
                            add(JsonPrimitive("172.19.0.1/30"))
                        }
                        if (options.ipType == IpType.IPV6 || options.ipType == IpType.IPV4_IPV6) {
                            add(JsonPrimitive("fdfe:dcba:9876::1/126"))
                        }
                    }
                    put("mtu", 1400)
                    put("auto_route", true)
                    put("strict_route", true)
                    put("stack", "mixed")
                }
            )
        }
        val user = options.localProxyUsername?.trim()?.takeIf { it.isNotEmpty() }
        val pass = options.localProxyPassword?.trim()?.takeIf { it.isNotEmpty() }
        if (options.enableSocksInbound) {
            val port = if (options.socksPort > 0) options.socksPort else 10808
            add(
                buildJsonObject {
                    put("type", "socks")
                    put("tag", "socks-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", port)
                    if (user != null && pass != null) {
                        putJsonArray("users") {
                            add(
                                buildJsonObject {
                                    put("username", user)
                                    put("password", pass)
                                },
                            )
                        }
                    }
                }
            )
        }
        if (options.enableHttpInbound) {
            val port = if (options.httpPort > 0) options.httpPort else 10809
            add(
                buildJsonObject {
                    put("type", "http")
                    put("tag", "http-in")
                    put("listen", "127.0.0.1")
                    put("listen_port", port)
                    if (user != null && pass != null) {
                        putJsonArray("users") {
                            add(
                                buildJsonObject {
                                    put("username", user)
                                    put("password", pass)
                                },
                            )
                        }
                    }
                }
            )
        }
    }

    private fun injectClashApiIntoExperimental(root: JsonObject): JsonObject {
        val map = root.toMutableMap()
        val exp = (map["experimental"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        exp["clash_api"] = buildJsonObject {
            put("external_controller", "127.0.0.1:9090")
            put("secret", generateClashApiSecret())
        }
        map["experimental"] = JsonObject(exp)
        return JsonObject(map)
    }

    private fun applyVelaOverlayToRawSingBox(
        root: JsonObject,
        options: BuildConfigOptions,
    ): JsonObject {
        val map = root.toMutableMap()
        val country = options.bypassCountryCode.trim().lowercase().ifBlank { "ru" }
        val utilityTypes = setOf("direct", "block", "dns", "selector", "urltest")
        val outbounds = (map["outbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.toMutableList()
            ?: mutableListOf()
        val proxyTag = outbounds
            .firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull?.lowercase() !in utilityTypes }
            ?.let { (it["tag"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> t.isNotEmpty() } }
            ?: PROXY_TAG
        val directTag = outbounds
            .firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull.equals("direct", ignoreCase = true) }
            ?.let { (it["tag"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { t -> t.isNotEmpty() } }
            ?: DIRECT_TAG
        if (outbounds.none { (it["tag"] as? JsonPrimitive)?.contentOrNull == directTag }) {
            outbounds.add(buildJsonObject { put("type", "direct"); put("tag", directTag) })
        }
        if (outbounds.none { (it["type"] as? JsonPrimitive)?.contentOrNull.equals("block", ignoreCase = true) }) {
            outbounds.add(buildJsonObject { put("type", "block"); put("tag", BLOCK_TAG) })
        }
        map["outbounds"] = JsonArray(outbounds)

        val overlayRules = mutableListOf<JsonObject>()
        val neededRuleSets = linkedSetOf<String>()
        options.customRules
            .filter { it.enabled && it.pattern.isNotBlank() }
            .forEach { rule ->
                if (isGeoRuleSetPattern(rule.pattern)) {
                    neededRuleSets.add(geoRuleSetTag(rule.pattern))
                }
                val r = customRule(rule).toMutableMap()
                val ob = (r["outbound"] as? JsonPrimitive)?.contentOrNull
                if (ob == PROXY_TAG) r["outbound"] = JsonPrimitive(proxyTag)
                if (ob == DIRECT_TAG) r["outbound"] = JsonPrimitive(directTag)
                overlayRules.add(JsonObject(r))
            }
        if (options.routingProfilesEnabled) {
            when (options.preset) {
                RoutingPreset.BYPASS_LOCAL_AND_COUNTRY -> {
                    val gs = "geosite-$country"
                    val gi = "geoip-$country"
                    neededRuleSets.add(gs)
                    neededRuleSets.add(gi)
                    overlayRules.add(buildJsonObject { put("ip_is_private", true); put("outbound", directTag) })
                    overlayRules.add(
                        buildJsonObject {
                            putJsonArray("rule_set") { add(JsonPrimitive(gs)); add(JsonPrimitive(gi)) }
                            put("outbound", directTag)
                        },
                    )
                }
                RoutingPreset.ADBLOCK -> {
                    val ads = "geosite-category-ads-all"
                    neededRuleSets.add(ads)
                    overlayRules.add(
                        buildJsonObject {
                            putJsonArray("rule_set") { add(JsonPrimitive(ads)) }
                            put("action", "reject")
                        },
                    )
                }
                RoutingPreset.ALL_VPN -> Unit
            }
        }
        if (overlayRules.isEmpty() && neededRuleSets.isEmpty()) return root

        val route = (map["route"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        if (overlayRules.isNotEmpty()) {
            val rules = (route["rules"] as? JsonArray)?.toMutableList() ?: mutableListOf()
            var insertAt = 0
            rules.forEachIndexed { idx, elem ->
                val obj = elem as? JsonObject ?: return@forEachIndexed
                val action = (obj["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val proto = (obj["protocol"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (action.equals("sniff", ignoreCase = true) ||
                    action.equals("hijack-dns", ignoreCase = true) ||
                    proto.equals("dns", ignoreCase = true)
                ) {
                    insertAt = idx + 1
                }
            }
            overlayRules.forEachIndexed { offset, ruleObj ->
                rules.add(insertAt + offset, ruleObj)
            }
            route["rules"] = JsonArray(rules)
        }
        if (neededRuleSets.isNotEmpty()) {
            val ruleSets = (route["rule_set"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.toMutableList()
                ?: mutableListOf()
            neededRuleSets.forEach { tag ->
                if (ruleSets.none { (it["tag"] as? JsonPrimitive)?.contentOrNull == tag }) {
                    val path = options.ruleSetPaths[tag]
                    ruleSets.add(
                        buildJsonObject {
                            put("tag", tag)
                            if (!path.isNullOrBlank() && !path.startsWith("http")) {
                                put("type", "local")
                                put("path", path)
                            } else {
                                put("type", "remote")
                                val defaultUrl = if (tag.startsWith("geoip-")) {
                                    "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/$tag.srs"
                                } else {
                                    "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/$tag.srs"
                                }
                                put("url", if (path.isNullOrBlank()) defaultUrl else path)
                                put("download_detour", directTag)
                            }
                            put("format", "binary")
                        },
                    )
                }
            }
            route["rule_set"] = JsonArray(ruleSets)
        }
        map["route"] = JsonObject(route)
        return JsonObject(map)
    }

    private fun ensureRawIpv6Block(root: JsonObject): JsonObject {
        val map = root.toMutableMap()
        val route = (map["route"] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val rules = (route["rules"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        val alreadyBlocked = rules.any { elem ->
            val obj = elem as? JsonObject ?: return@any false
            val action = (obj["action"] as? JsonPrimitive)?.contentOrNull
            val outbound = (obj["outbound"] as? JsonPrimitive)?.contentOrNull
            val blocks = action.equals("reject", ignoreCase = true) ||
                outbound.equals(BLOCK_TAG, ignoreCase = true) ||
                outbound.equals("block", ignoreCase = true)
            val hasV6All = (obj["ip_cidr"] as? JsonArray)?.any {
                (it as? JsonPrimitive)?.contentOrNull == "::/0"
            } == true
            blocks && hasV6All
        }
        if (!alreadyBlocked) {
            var insertAt = 0
            rules.forEachIndexed { idx, elem ->
                val obj = elem as? JsonObject ?: return@forEachIndexed
                val action = (obj["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val proto = (obj["protocol"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (action.equals("sniff", ignoreCase = true) ||
                    action.equals("hijack-dns", ignoreCase = true) ||
                    proto.equals("dns", ignoreCase = true)
                ) {
                    insertAt = idx + 1
                }
            }
            rules.add(
                insertAt,
                buildJsonObject {
                    putJsonArray("ip_cidr") { add(JsonPrimitive("::/0")) }
                    put("action", "reject")
                },
            )
        }
        route["rules"] = JsonArray(rules)
        map["route"] = JsonObject(route)
        return JsonObject(map)
    }

    internal fun ensureLoopbackProxies(
        rawJson: String,
        options: BuildConfigOptions = BuildConfigOptions(),
    ): String {
        if (!options.enableSocksInbound && !options.enableHttpInbound) return rawJson
        return runCatching {
            val root = json.parseToJsonElement(rawJson).jsonObject.toMutableMap()
            val inbounds = (root["inbounds"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val socksPort = if (options.socksPort > 0) options.socksPort else 10808
            val httpPort = if (options.httpPort > 0) options.httpPort else 10809
            val user = options.localProxyUsername?.trim()?.takeIf { it.isNotEmpty() }
            val pass = options.localProxyPassword?.trim()?.takeIf { it.isNotEmpty() }
            val hasSocks = !options.enableSocksInbound || inbounds.any { obj ->
                val tag = (obj["tag"] as? JsonPrimitive)?.contentOrNull
                val port = (obj["listen_port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                tag == "socks-in" || port == socksPort
            }
            val hasHttp = !options.enableHttpInbound || inbounds.any { obj ->
                val tag = (obj["tag"] as? JsonPrimitive)?.contentOrNull
                val port = (obj["listen_port"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                tag == "http-in" || port == httpPort
            }
            if (hasSocks && hasHttp) return rawJson
            root["inbounds"] = buildJsonArray {
                inbounds.forEach { add(it) }
                if (!hasSocks) {
                    add(
                        buildJsonObject {
                            put("type", "socks")
                            put("tag", "socks-in")
                            put("listen", "127.0.0.1")
                            put("listen_port", socksPort)
                            if (user != null && pass != null) {
                                putJsonArray("users") {
                                    add(buildJsonObject { put("username", user); put("password", pass) })
                                }
                            }
                        },
                    )
                }
                if (!hasHttp) {
                    add(
                        buildJsonObject {
                            put("type", "http")
                            put("tag", "http-in")
                            put("listen", "127.0.0.1")
                            put("listen_port", httpPort)
                            if (user != null && pass != null) {
                                putJsonArray("users") {
                                    add(buildJsonObject { put("username", user); put("password", pass) })
                                }
                            }
                        },
                    )
                }
            }
            json.encodeToString(JsonObject(root))
        }.getOrDefault(rawJson)
    }

    private fun extractRawSingBoxProxyOutbound(rawJson: String): JsonObject? = runCatching {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val outbounds = root["outbounds"] as? JsonArray ?: return@runCatching null
        val utilityTypes = setOf("direct", "block", "dns", "selector", "urltest")
        outbounds.mapNotNull { it as? JsonObject }
            .firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull?.lowercase() !in utilityTypes }
    }.getOrNull()

    private fun isGeoRuleSetPattern(pattern: String): Boolean {
        val p = pattern.trim().lowercase()
        return p.startsWith("geosite:") || p.startsWith("geoip:")
    }

    private fun geoRuleSetTag(pattern: String): String =
        pattern.trim().lowercase().replaceFirst(':', '-')

    private fun customRule(rule: RoutingRuleEntity): JsonObject {
        val matchType = runCatching {
            RoutingMatchType.valueOf(rule.matchType.trim().uppercase())
        }.getOrDefault(RoutingMatchType.DOMAIN_SUFFIX)
        val action = runCatching {
            RoutingAction.valueOf(rule.action.trim().uppercase())
        }.getOrDefault(RoutingAction.DIRECT)
        val pattern = rule.pattern.trim()
        return buildJsonObject {
            if (isGeoRuleSetPattern(pattern)) {
                putJsonArray("rule_set") { add(JsonPrimitive(geoRuleSetTag(pattern)) as JsonElement) }
            } else {
                val key = when (matchType) {
                    RoutingMatchType.DOMAIN_SUFFIX -> "domain_suffix"
                    RoutingMatchType.DOMAIN_KEYWORD -> "domain_keyword"
                    RoutingMatchType.IP_CIDR -> "ip_cidr"
                }
                putJsonArray(key) { add(JsonPrimitive(pattern) as JsonElement) }
            }
            when (action) {
                RoutingAction.PROXY -> put("outbound", PROXY_TAG)
                RoutingAction.DIRECT -> put("outbound", DIRECT_TAG)
                RoutingAction.BLOCK -> put("action", "reject")
            }
        }
    }

    fun buildSingBoxChainConfigJson(
        entrySpec: ProxyOutboundSpec,
        exitSpec: ProxyOutboundSpec,
        options: BuildConfigOptions = BuildConfigOptions(),
    ): String {
        when (val outcome = RustCoreBridge.buildSingBoxChainConfigOutcome(entrySpec, exitSpec, options)) {
            is NativeCallOutcome.Success -> {
                val cfg = outcome.value
                if (!cfg.isNullOrBlank()) {
                    return ensureClashApiSecret(ensureLoopbackProxies(cfg, options))
                }
            }
            is NativeCallOutcome.Failure -> throw IllegalArgumentException(outcome.error)
            null -> Unit
        }
        val shellSpec = if (exitSpec.protocol == ProxyProtocol.RAW_SINGBOX) {
            exitSpec.copy(protocol = ProxyProtocol.VLESS, rawFullConfigJson = null)
        } else {
            exitSpec
        }
        val baseJson = buildSingBoxConfigJson(shellSpec, options)
        val root = json.parseToJsonElement(baseJson).jsonObject.toMutableMap()
        val endpoints = mutableListOf<JsonObject>()
        val outbounds = mutableListOf<JsonObject>()

        if (exitSpec.protocol == ProxyProtocol.WIREGUARD) {
            endpoints.add(buildWireGuardEndpoint(exitSpec, PROXY_TAG, detour = "entry-proxy"))
        } else {
            val exitBase = if (exitSpec.protocol == ProxyProtocol.RAW_SINGBOX) {
                exitSpec.rawFullConfigJson?.let(::extractRawSingBoxProxyOutbound) ?: buildProxyOutbound(exitSpec, options)
            } else {
                buildProxyOutbound(exitSpec, options)
            }
            val exitObj = exitBase.toMutableMap().apply {
                put("tag", JsonPrimitive(PROXY_TAG))
                put("detour", JsonPrimitive("entry-proxy"))
            }
            outbounds.add(JsonObject(exitObj))
        }

        if (entrySpec.protocol == ProxyProtocol.WIREGUARD) {
            endpoints.add(buildWireGuardEndpoint(entrySpec, "entry-proxy", detour = null))
        } else {
            val entryBase = if (entrySpec.protocol == ProxyProtocol.RAW_SINGBOX) {
                entrySpec.rawFullConfigJson?.let(::extractRawSingBoxProxyOutbound) ?: buildProxyOutbound(entrySpec, options)
            } else {
                buildProxyOutbound(entrySpec, options)
            }
            val entryObj = entryBase.toMutableMap().apply {
                put("tag", JsonPrimitive("entry-proxy"))
                remove("detour")
            }
            outbounds.add(JsonObject(entryObj))
        }

        outbounds.add(buildJsonObject { put("type", "direct"); put("tag", DIRECT_TAG) })
        outbounds.add(buildJsonObject { put("type", "block"); put("tag", BLOCK_TAG) })

        if (endpoints.isEmpty()) {
            root.remove("endpoints")
        } else {
            root["endpoints"] = JsonArray(endpoints)
        }
        root["outbounds"] = JsonArray(outbounds)
        return json.encodeToString(JsonObject(root))
    }

    private fun buildWireGuardEndpoint(
        spec: ProxyOutboundSpec,
        tag: String,
        detour: String?,
    ): JsonObject = buildJsonObject {
        val addrs = spec.wgAddress.ifEmpty { listOf("10.0.0.2/32") }
        val allowed = spec.wgAllowedIps.ifEmpty { listOf("0.0.0.0/0", "::/0") }
        put("type", "wireguard")
        put("tag", tag)
        put("address", buildJsonArray { addrs.forEach { add(JsonPrimitive(it)) } })
        put("private_key", spec.uuidOrPassword)
        put("mtu", spec.wgMtu ?: 1420)
        putJsonArray("peers") {
            add(
                buildJsonObject {
                    put("address", spec.host)
                    put("port", spec.port)
                    put("public_key", spec.wgPublicKey.orEmpty())
                    if (!spec.wgPreSharedKey.isNullOrBlank()) {
                        put("pre_shared_key", spec.wgPreSharedKey.trim())
                    }
                    put("allowed_ips", buildJsonArray { allowed.forEach { add(JsonPrimitive(it)) } })
                    spec.wgKeepAlive?.takeIf { it > 0 }?.let {
                        put("persistent_keepalive_interval", it)
                    }
                    if (spec.wgReserved.size == 3) {
                        put("reserved", buildJsonArray { spec.wgReserved.forEach { add(JsonPrimitive(it)) } })
                    }
                },
            )
        }
        if (!detour.isNullOrBlank()) {
            put("detour", detour)
        }
    }

    private fun buildProxyOutbound(
        spec: ProxyOutboundSpec,
        options: BuildConfigOptions,
    ): JsonObject {
        val attachMultiplex = options.muxEnabled && isMuxSupported(spec)
        return when (spec.protocol) {
            ProxyProtocol.VLESS -> buildJsonObject {
                put("type", "vless"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("uuid", spec.uuidOrPassword)
                if (!spec.flow.isNullOrBlank()) put("flow", spec.flow)
                putTls(spec)
                putTransport(spec)
                if (attachMultiplex) putMultiplex()
            }
            ProxyProtocol.HYSTERIA2 -> buildJsonObject {
                put("type", "hysteria2"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("password", spec.uuidOrPassword)
                put("up_mbps", spec.hy2UpMbps ?: options.hy2DefaultUpMbps)
                put("down_mbps", spec.hy2DownMbps ?: options.hy2DefaultDownMbps)
                if (!spec.hy2PortHopping.isNullOrBlank()) {
                    putJsonArray("server_ports") {
                        spec.hy2PortHopping.split(',', ';').map { it.trim().replace('-', ':') }
                            .filter { it.isNotEmpty() }
                            .forEach { add(JsonPrimitive(it)) }
                    }
                }
                if (!spec.hy2ObfsType.isNullOrBlank()) {
                    putJsonObject("obfs") {
                        put("type", spec.hy2ObfsType)
                        put("password", spec.hy2ObfsPassword ?: "")
                    }
                }
                putTls(spec)
            }
            ProxyProtocol.TROJAN -> buildJsonObject {
                put("type", "trojan"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("password", spec.uuidOrPassword)
                putTls(spec)
                putTransport(spec)
                if (attachMultiplex) putMultiplex()
            }
            ProxyProtocol.VMESS -> buildJsonObject {
                put("type", "vmess"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("uuid", spec.uuidOrPassword)
                put("security", spec.vmessSecurity)
                put("alter_id", spec.vmessAlterId)
                putTls(spec)
                putTransport(spec)
                if (attachMultiplex) putMultiplex()
            }
            ProxyProtocol.SHADOWSOCKS -> buildJsonObject {
                put("type", "shadowsocks"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("method", spec.ssMethod ?: "aes-256-gcm")
                put("password", spec.uuidOrPassword)
                if (attachMultiplex) putMultiplex()
            }
            ProxyProtocol.WIREGUARD -> buildJsonObject {
                val addrs = spec.wgAddress.ifEmpty { listOf("10.0.0.2/32") }
                put("type", "wireguard"); put("tag", PROXY_TAG)
                put("server", spec.host); put("server_port", spec.port)
                put("local_address", buildJsonArray { addrs.forEach { add(JsonPrimitive(it)) } })
                put("private_key", spec.uuidOrPassword)
                put("peer_public_key", spec.wgPublicKey.orEmpty())
                if (!spec.wgPreSharedKey.isNullOrBlank()) put("pre_shared_key", spec.wgPreSharedKey)
                put("mtu", spec.wgMtu ?: 1420)
                spec.wgKeepAlive?.takeIf { it > 0 }?.let { put("persistent_keepalive_interval", it) }
                if (spec.wgReserved.size == 3) {
                    put("reserved", buildJsonArray { spec.wgReserved.forEach { add(JsonPrimitive(it)) } })
                }
            }
            ProxyProtocol.RAW_SINGBOX, ProxyProtocol.RAW_XRAY -> buildJsonObject {
                put("type", "block"); put("tag", PROXY_TAG)
            }
        }
    }

    private fun JsonObjectBuilder.putMultiplex() {
        putJsonObject("multiplex") {
            put("enabled", true)
            put("protocol", "h2mux")
            put("max_connections", 4)
        }
    }

    private fun JsonObjectBuilder.putTls(spec: ProxyOutboundSpec) {
        if (spec.protocol == ProxyProtocol.HYSTERIA2 &&
            spec.insecure &&
            !spec.hy2PinSha256.isNullOrBlank()
        ) {
            throw IllegalArgumentException(
                "sing-box не поддерживает leaf-пиннинг сертификата pinSHA256. Используйте ядро Xray."
            )
        }
        val hasReality = !spec.realityPublicKey.isNullOrBlank()
        if (!spec.tlsEnabled && !hasReality) return
        putJsonObject("tls") {
            put("enabled", true)
            if (!spec.sni.isNullOrBlank()) put("server_name", spec.sni)
            if (spec.insecure) put("insecure", true)
            if (!spec.alpn.isEmpty()) {
                putJsonArray("alpn") { spec.alpn.forEach { add(JsonPrimitive(it)) } }
            }
            if (!spec.fingerprint.isNullOrBlank()) {
                putJsonObject("utls") {
                    put("enabled", true)
                    put("fingerprint", spec.fingerprint)
                }
            }
            if (!spec.realityPublicKey.isNullOrBlank()) {
                putJsonObject("reality") {
                    put("enabled", true)
                    put("public_key", spec.realityPublicKey)
                    put("short_id", spec.realityShortId ?: "")
                }
            }
        }
    }

    private fun JsonObjectBuilder.putTransport(spec: ProxyOutboundSpec) {
        when (spec.network.trim().lowercase()) {
            "ws" -> putJsonObject("transport") {
                put("type", "ws")
                put("path", spec.transportPath ?: "/")
                if (!spec.transportHost.isNullOrBlank()) {
                    putJsonObject("headers") { put("Host", spec.transportHost) }
                }
            }
            "grpc" -> putJsonObject("transport") {
                put("type", "grpc")
                put("service_name", spec.grpcServiceName ?: "")
            }
            "xhttp" -> putJsonObject("transport") {
                put("type", "xhttp")
                put("mode", spec.xhttpMode?.trim()?.takeIf { it.isNotEmpty() } ?: "auto")
                put("path", spec.transportPath ?: "/")
                if (!spec.transportHost.isNullOrBlank()) put("host", spec.transportHost)
            }
            "httpupgrade" -> putJsonObject("transport") {
                put("type", "httpupgrade")
                put("path", spec.transportPath ?: "/")
                if (!spec.transportHost.isNullOrBlank()) put("host", spec.transportHost)
            }
            else -> Unit
        }
    }
}