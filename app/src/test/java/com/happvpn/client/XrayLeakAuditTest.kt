package com.happvpn.client

import com.happvpn.client.core.subscription.ProxyOutboundSpec
import com.happvpn.client.core.subscription.ProxyProtocol
import com.happvpn.client.core.vpn.BuildConfigOptions
import com.happvpn.client.core.vpn.ConfigBuilder
import com.happvpn.client.core.vpn.XrayBuildOptions
import com.happvpn.client.core.vpn.XrayConfigBuilder
import com.happvpn.client.data.prefs.IpType
import com.happvpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayLeakAuditTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun realitySpec() = ProxyOutboundSpec(
        protocol = ProxyProtocol.VLESS,
        name = "DE Reality",
        host = "198.51.100.10",
        port = 443,
        uuidOrPassword = "b831381d-6324-4d53-ad4f-8cda48b30811",
        flow = "xtls-rprx-vision",
        network = "tcp",
        tlsEnabled = true,
        sni = "www.microsoft.com",
        fingerprint = "chrome",
        realityPublicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
        realityShortId = "01",
    )

    private fun hy2Spec() = ProxyOutboundSpec(
        protocol = ProxyProtocol.HYSTERIA2,
        name = "NL Hy2",
        host = "203.0.113.5",
        port = 8443,
        uuidOrPassword = "hy2-password",
        tlsEnabled = true,
        sni = "hy2.example.com",
    )

    @Test
    fun allVpnXrayConfigHasNoLeakRulesNoGeoAndCorrectDnsAndSockopt() {
        val outJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = realitySpec(),
            options = XrayBuildOptions(
                preset = RoutingPreset.ALL_VPN,
                bypassCountryCode = "ru",
                ipType = IpType.IPV4,
                geoFilesAvailable = true,
            ),
        )
        println("=== XRAY JSON ALL_VPN ===\n$outJson")

        val root = json.parseToJsonElement(outJson).jsonObject
        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals("proxy", outbounds[0]["tag"]!!.jsonPrimitive.content)

        val sockopt = outbounds[0]["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject
        assertTrue(sockopt["tcpNoDelay"]!!.jsonPrimitive.boolean)
        assertEquals(15, sockopt["tcpKeepAliveInterval"]!!.jsonPrimitive.int)

        assertFalse("ALL_VPN must not reference geoip:", outJson.contains("geoip:"))
        assertFalse("ALL_VPN must not reference geosite:", outJson.contains("geosite:"))

        val dns = root["dns"]!!.jsonObject
        assertEquals("dns-internal", dns["tag"]!!.jsonPrimitive.content)
        assertEquals("UseIPv4", dns["queryStrategy"]!!.jsonPrimitive.content)
        val dnsServers = dns["servers"]!!.jsonArray.map { it.jsonPrimitive.content.lowercase() }
        assertTrue(dnsServers.isNotEmpty())
        assertTrue(dnsServers.none { it.contains("+local") || it == "localhost" })

        val rules = root["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertEquals("dns-out", rules[0]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals(53, rules[0]["port"]!!.jsonPrimitive.int)
        assertEquals("proxy", rules[1]["outboundTag"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("dns-internal"),
            rules[1]["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        rules.filter { it["outboundTag"]?.jsonPrimitive?.content == "direct" }.forEach { directRule ->
            val hasIp = directRule["ip"]?.jsonArray?.isNotEmpty() == true
            val hasDomain = directRule["domain"]?.jsonArray?.isNotEmpty() == true
            assertTrue("Broad direct rule without ip/domain found: $directRule", hasIp || hasDomain)
        }
    }

    @Test
    fun bypassCountryXrayConfigAndRawSanitizePreventDirectLeak() {
        val bypassJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = realitySpec(),
            options = XrayBuildOptions(
                preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
                bypassCountryCode = "ru",
                ipType = IpType.IPV4,
                geoFilesAvailable = true,
            ),
        )
        println("=== XRAY JSON BYPASS_LOCAL_AND_COUNTRY ===\n$bypassJson")

        val bypassRoot = json.parseToJsonElement(bypassJson).jsonObject
        assertEquals("proxy", bypassRoot["outbounds"]!!.jsonArray[0].jsonObject["tag"]!!.jsonPrimitive.content)
        val bypassRules = bypassRoot["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        bypassRules.filter { it["outboundTag"]?.jsonPrimitive?.content == "direct" }.forEach { directRule ->
            val hasIp = directRule["ip"]?.jsonArray?.isNotEmpty() == true
            val hasDomain = directRule["domain"]?.jsonArray?.isNotEmpty() == true
            assertTrue("Broad direct rule found: $directRule", hasIp || hasDomain)
        }

        val rawLeak = """
            {
              "dns": {
                "servers": [
                  { "address": "77.88.8.8", "domains": ["geosite:ru"] }
                ]
              },
              "outbounds": [
                { "protocol": "vless", "tag": "proxy", "settings": {} }
              ],
              "routing": {
                "rules": [
                  { "type": "field", "domain": ["geosite:ru"], "network": "tcp,udp", "outboundTag": "direct" },
                  { "type": "field", "port": "0-65535", "outboundTag": "proxy" }
                ]
              }
            }
        """.trimIndent()
        val normalized = json.parseToJsonElement(
            XrayConfigBuilder.normalizeRawXrayConfig(
                rawLeak,
                XrayBuildOptions(
                    geoFilesAvailable = false,
                    ipType = IpType.IPV4,
                    customDnsEnabled = true,
                    customDnsUrl = "https+local://1.1.1.1/dns-query",
                ),
            ),
        ).jsonObject

        assertNotNull(normalized["outbounds"]!!.jsonArray.firstOrNull { it.jsonObject["tag"]?.jsonPrimitive?.content == "block" })
        val normRules = normalized["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(normRules.none { it["outboundTag"]?.jsonPrimitive?.content == "direct" })
        val ipv6Idx = normRules.indexOfFirst {
            it["outboundTag"]?.jsonPrimitive?.content == "block" &&
                it["ip"]?.jsonArray?.any { ip -> ip.jsonPrimitive.content == "::/0" } == true
        }
        val catchAllIdx = normRules.indexOfFirst {
            it["outboundTag"]?.jsonPrimitive?.content == "proxy" &&
                it["port"]?.jsonPrimitive?.content == "0-65535"
        }
        assertTrue("ipv6 block rule must precede catch-all proxy rule", ipv6Idx in 0 until catchAllIdx)

        val normServers = normalized["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(normServers.isNotEmpty())
        assertTrue(normServers.none { it.contains("+local") || it.contains("77.88.8.8") })

        val strippedOnly = json.parseToJsonElement(
            XrayConfigBuilder.stripGeoRulesFromJson(
                """{"dns":{"servers":[{"address":"77.88.8.8","domains":["geosite:ru"]}]},"routing":{"rules":[]}}""",
            ),
        ).jsonObject
        val strippedServers = strippedOnly["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("stripGeoRulesFromJson must never emit empty dns.servers", strippedServers.isNotEmpty())
    }

    @Test
    fun blockQuicRuleAppliesToVlessAndSkipsHysteria2() {
        val vlessOn = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                spec = realitySpec(),
                options = XrayBuildOptions(blockQuicEnabled = true),
            ),
        ).jsonObject
        val vlessOnRules = vlessOn["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            vlessOnRules.any {
                it["network"]?.jsonPrimitive?.content == "udp" &&
                    it["port"]?.jsonPrimitive?.int == 443 &&
                    it["outboundTag"]?.jsonPrimitive?.content == "block"
            },
        )

        val vlessOff = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                spec = realitySpec(),
                options = XrayBuildOptions(blockQuicEnabled = false),
            ),
        ).jsonObject
        val vlessOffRules = vlessOff["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            vlessOffRules.none {
                it["network"]?.jsonPrimitive?.content == "udp" &&
                    it["port"]?.jsonPrimitive?.int == 443 &&
                    it["outboundTag"]?.jsonPrimitive?.content == "block"
            },
        )

        val hy2Xray = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                spec = hy2Spec(),
                options = XrayBuildOptions(blockQuicEnabled = true),
            ),
        ).jsonObject
        val hy2XrayRules = hy2Xray["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            hy2XrayRules.none {
                it["network"]?.jsonPrimitive?.content == "udp" &&
                    it["port"]?.jsonPrimitive?.int == 443 &&
                    it["outboundTag"]?.jsonPrimitive?.content == "block"
            },
        )

        val hy2SingBox = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                spec = hy2Spec(),
                options = BuildConfigOptions(blockQuicEnabled = true),
            ),
        ).jsonObject
        val hy2SbRules = hy2SingBox["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            hy2SbRules.none {
                it["network"]?.jsonPrimitive?.content == "udp" &&
                    it["port"]?.jsonPrimitive?.int == 443 &&
                    it["action"]?.jsonPrimitive?.content == "reject"
            },
        )
    }
}
