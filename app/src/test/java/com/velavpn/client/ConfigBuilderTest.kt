package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.DnsMode
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigBuilderTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun buildVlessRealityWithDohAndFakeIp() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "DE Reality",
            host = "198.51.100.10",
            port = 443,
            uuidOrPassword = "b831381d-6324-4d53-ad4f-8cda48b30811",
            flow = "xtls-rprx-vision",
            tlsEnabled = true,
            sni = "www.microsoft.com",
            fingerprint = "chrome",
            realityPublicKey = "pbk-value",
            realityShortId = "abcd",
        )

        val outJson = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(
                preset = RoutingPreset.ALL_VPN,
                dnsMode = DnsMode.DOH,
                fakeIpEnabled = true,
            ),
        )

        val root = json.parseToJsonElement(outJson).jsonObject
        val dns = root["dns"]!!.jsonObject
        val servers = dns["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(servers.any { it["tag"]!!.jsonPrimitive.content == "remote-dns" && it["type"]!!.jsonPrimitive.content == "https" })
        assertTrue(servers.any { it["tag"]!!.jsonPrimitive.content == "fakeip-dns" && it["type"]!!.jsonPrimitive.content == "fakeip" })

        val outbounds = root["outbounds"]!!.jsonArray
        val proxy = outbounds[0].jsonObject
        assertEquals("vless", proxy["type"]!!.jsonPrimitive.content)
        assertEquals("proxy-out", proxy["tag"]!!.jsonPrimitive.content)
        assertEquals("xtls-rprx-vision", proxy["flow"]!!.jsonPrimitive.content)
        val tls = proxy["tls"]!!.jsonObject
        assertEquals("pbk-value", tls["reality"]!!.jsonObject["public_key"]!!.jsonPrimitive.content)
    }

    @Test
    fun buildHysteria2WithCountryBypassAdblockCustomRulesAndDot() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.HYSTERIA2,
            name = "NL Hy2",
            host = "203.0.113.5",
            port = 8443,
            uuidOrPassword = "hy2-password",
            tlsEnabled = true,
            sni = "hy2.example.com",
            hy2ObfsType = "salamander",
            hy2ObfsPassword = "obfs-secret",
            hy2UpMbps = 100,
            hy2DownMbps = 300,
        )

        val rules = listOf(
            RoutingRuleEntity(1, "corp.internal", RoutingMatchType.DOMAIN_SUFFIX.name, RoutingAction.DIRECT.name, true),
            RoutingRuleEntity(2, "ads.bad", RoutingMatchType.DOMAIN_KEYWORD.name, RoutingAction.BLOCK.name, true),
            RoutingRuleEntity(3, "8.8.4.4/32", RoutingMatchType.IP_CIDR.name, RoutingAction.PROXY.name, true),
        )

        val cfg = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(
                preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
                bypassCountryCode = "ru",
                dnsMode = DnsMode.DOT,
                fakeIpEnabled = false,
                customRules = rules,
                ruleSetPaths = mapOf(
                    "geosite-ru" to "/data/user/0/com.velavpn.client/files/rulesets/geosite-ru.srs",
                    "geoip-ru" to "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-ru.srs",
                ),
            ),
        )

        val root = json.parseToJsonElement(cfg).jsonObject
        val dnsServers = root["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        assertTrue(dnsServers.any { it["tag"]!!.jsonPrimitive.content == "remote-dns" && it["type"]!!.jsonPrimitive.content == "tls" })

        val proxy = root["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("hysteria2", proxy["type"]!!.jsonPrimitive.content)
        assertEquals(100, proxy["up_mbps"]!!.jsonPrimitive.int)
        assertEquals("salamander", proxy["obfs"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        val route = root["route"]!!.jsonObject
        val ruleSets = route["rule_set"]!!.jsonArray.map { it.jsonObject }
        assertEquals("local", ruleSets.first { it["tag"]!!.jsonPrimitive.content == "geosite-ru" }["type"]!!.jsonPrimitive.content)
        assertEquals("remote", ruleSets.first { it["tag"]!!.jsonPrimitive.content == "geoip-ru" }["type"]!!.jsonPrimitive.content)

        val routeRulesText = route["rules"]!!.toString()
        assertTrue(routeRulesText.contains("corp.internal"))
        assertTrue(routeRulesText.contains("8.8.4.4/32"))
        assertTrue(routeRulesText.contains("geosite-ru"))

        val adCfg = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(preset = RoutingPreset.ADBLOCK),
        )
        assertTrue(adCfg.contains("geosite-category-ads-all"))
    }

    @Test
    fun buildTrojanVmessShadowsocksAndRawPassthrough() {
        val ss = ProxyOutboundSpec(
            protocol = ProxyProtocol.SHADOWSOCKS,
            name = "SS",
            host = "1.2.3.4",
            port = 8388,
            uuidOrPassword = "pass",
            ssMethod = "aes-256-gcm",
        )
        val ssRoot = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(ss)).jsonObject
        val ssOut = ssRoot["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("shadowsocks", ssOut["type"]!!.jsonPrimitive.content)
        assertEquals("aes-256-gcm", ssOut["method"]!!.jsonPrimitive.content)

        val vmess = ProxyOutboundSpec(
            protocol = ProxyProtocol.VMESS,
            name = "VM",
            host = "vm.example.com",
            port = 443,
            uuidOrPassword = "uuid-vm",
            network = "ws",
            tlsEnabled = true,
            sni = "vm.example.com",
            transportPath = "/ws",
        )
        val vmRoot = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(vmess)).jsonObject
        val vmOut = vmRoot["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("vmess", vmOut["type"]!!.jsonPrimitive.content)
        assertEquals("ws", vmOut["transport"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(vmOut["tls"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)

        val raw = """{"log":{"level":"warn"},"outbounds":[{"type":"vless","tag":"custom"}]}"""
        val rawSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "Raw",
            host = "127.0.0.1",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = raw,
        )
        val builtRaw = ConfigBuilder.buildSingBoxConfigJson(rawSpec)
        assertTrue(builtRaw.contains("\"custom\""))
    }

    @Test
    fun securityHardeningAndRegionalLocalDns() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Test",
            host = "198.51.100.1",
            port = 443,
            uuidOrPassword = "uuid",
            network = "xhttp",
            xhttpMode = "packet-up",
            tlsEnabled = true,
        )
        val ruAllVpnCfg = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(preset = RoutingPreset.ALL_VPN, bypassCountryCode = "ru"),
        )
        val ruAllVpnRoot = json.parseToJsonElement(ruAllVpnCfg).jsonObject
        val ruAllVpnLocalDns = ruAllVpnRoot["dns"]!!.jsonObject["servers"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tag"]!!.jsonPrimitive.content == "local-dns" }
        assertEquals("1.1.1.1", ruAllVpnLocalDns["server"]!!.jsonPrimitive.content)

        val ruCfg = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY, bypassCountryCode = "ru"),
        )
        val ruRoot = json.parseToJsonElement(ruCfg).jsonObject
        val clashApi = ruRoot["experimental"]!!.jsonObject["clash_api"]!!.jsonObject
        val secret = clashApi["secret"]!!.jsonPrimitive.content
        assertTrue(secret.length >= 16)
        assertEquals(secret, ConfigBuilder.extractClashApiSecret(ruCfg))
        val ruLocalDns = ruRoot["dns"]!!.jsonObject["servers"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tag"]!!.jsonPrimitive.content == "local-dns" }
        assertEquals("77.88.8.8", ruLocalDns["server"]!!.jsonPrimitive.content)
        val proxyOut = ruRoot["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("packet-up", proxyOut["transport"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val usCfg = ConfigBuilder.buildSingBoxConfigJson(spec, BuildConfigOptions(bypassCountryCode = "us"))
        val usRoot = json.parseToJsonElement(usCfg).jsonObject
        val usLocalDns = usRoot["dns"]!!.jsonObject["servers"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tag"]!!.jsonPrimitive.content == "local-dns" }
        assertEquals("1.1.1.1", usLocalDns["server"]!!.jsonPrimitive.content)

        val nested = "myvpn://add/myvpn://add/myvpn://add/myvpn://add/myvpn://add/https://example.com"
        val parsed = com.velavpn.client.core.subscription.DeepLinkParser.parseInput(nested)
        assertTrue(parsed is com.velavpn.client.core.subscription.ImportInput.Unknown)

        val rawXray = """
            {
              "inbounds": [
                {"tag": "socks-in", "protocol": "socks", "port": 10808},
                {"tag": "dns-in", "protocol": "dokodemo-door", "listen": "127.0.0.1", "port": 5353},
                {"tag": "evil-in", "protocol": "dokodemo-door", "listen": "0.0.0.0", "port": 9999}
              ],
              "outbounds": [{"protocol": "freedom", "tag": "direct"}]
            }
        """.trimIndent()
        val cleaned = com.velavpn.client.core.vpn.XrayConfigBuilder.stripUntrustedInbounds(
            rawXray,
            com.velavpn.client.core.vpn.XrayBuildOptions(
                socksPort = 10808,
                enableSocksInbound = true,
            ),
        )
        assertTrue(cleaned.contains("socks-in"))
        assertTrue(cleaned.contains("dns-in"))
        assertTrue(!cleaned.contains("evil-in"))
    }
}
