package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.vpn.AppBypassPacks
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.BypassPackId
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.CoreSelector
import com.velavpn.client.core.vpn.InstalledAppDescriptor
import com.velavpn.client.core.vpn.RealIpParser
import com.velavpn.client.core.vpn.ServerNodeListFilter
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.DnsMode
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.RoutingPreset
import com.velavpn.client.data.prefs.ServerSortMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiCoreTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun coreSelectorRespectsAutoAndManualOverridesAndForcesHy2ToSingBox() {
        // AUTO mode
        assertEquals(CoreType.SING_BOX, CoreSelector.selectCore(ProxyProtocol.HYSTERIA2, CoreStrategy.AUTO).core)
        assertEquals(CoreType.SING_BOX, CoreSelector.selectCore(ProxyProtocol.RAW_SINGBOX, CoreStrategy.AUTO).core)
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(ProxyProtocol.VLESS, CoreStrategy.AUTO).core)
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(ProxyProtocol.VMESS, CoreStrategy.AUTO).core)
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(ProxyProtocol.TROJAN, CoreStrategy.AUTO).core)
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(ProxyProtocol.SHADOWSOCKS, CoreStrategy.AUTO).core)
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(ProxyProtocol.RAW_XRAY, CoreStrategy.AUTO).core)

        // PREFER_XRAY must still force Hysteria 2 and RAW_SINGBOX to sing-box with reason
        val hy2Forced = CoreSelector.selectCore(ProxyProtocol.HYSTERIA2, CoreStrategy.PREFER_XRAY)
        assertEquals(CoreType.SING_BOX, hy2Forced.core)
        assertNotNull(hy2Forced.forcedReason)

        val vlessAuto = CoreSelector.selectCore(ProxyProtocol.VLESS, CoreStrategy.PREFER_XRAY)
        assertEquals(CoreType.XRAY, vlessAuto.core)
        assertNull(vlessAuto.forcedReason)

        // PREFER_SINGBOX uses sing-box for standard protocols, forces RAW_XRAY to Xray
        assertEquals(CoreType.SING_BOX, CoreSelector.selectCore(ProxyProtocol.VLESS, CoreStrategy.PREFER_SINGBOX).core)
        val rawXrayForced = CoreSelector.selectCore(ProxyProtocol.RAW_XRAY, CoreStrategy.PREFER_SINGBOX)
        assertEquals(CoreType.XRAY, rawXrayForced.core)
        assertNotNull(rawXrayForced.forcedReason)
    }

    @Test
    fun parseVlessXhttpGrpcRealityAndHy2AdvancedParamsAndJsonAutoDetection() {
        val xhttpUri =
            "vless://11111111-1111-1111-1111-111111111111@x.example.com:443?type=xhttp&mode=packet-up&extra=%7B%22scMaxEachPostBytes%22%3A1000000%7D&security=reality&pbk=PBK123&sid=a1b2&spx=%2Fsp&fp=chrome&sni=cdn.example.com#US-XHTTP"
        val xhttp = ProxyUriParser.parseUri(xhttpUri)!!
        assertEquals(ProxyProtocol.VLESS, xhttp.protocol)
        assertEquals("xhttp", xhttp.network)
        assertEquals("packet-up", xhttp.xhttpMode)
        assertEquals("""{"scMaxEachPostBytes":1000000}""", xhttp.xhttpExtraJson)
        assertEquals("/sp", xhttp.realitySpiderX)
        assertEquals("PBK123", xhttp.realityPublicKey)

        val grpcUri =
            "vless://22222222-2222-2222-2222-222222222222@g.example.com:443?type=grpc&serviceName=gun&authority=grpc.auth&security=tls&sni=g.example.com#DE-gRPC"
        val grpc = ProxyUriParser.parseUri(grpcUri)!!
        assertEquals("gun", grpc.grpcServiceName)
        assertEquals("grpc.auth", grpc.grpcAuthority)

        val hy2Uri =
            "hy2://pw@hy.example.com:443?obfs=salamander&obfs-password=obfsPw&upmbps=80&downmbps=300&mport=20000-20500&pinSHA256=deadbeef&insecure=1&sni=hy.example.com#NL-Hy2"
        val hy2 = ProxyUriParser.parseUri(hy2Uri)!!
        assertEquals(ProxyProtocol.HYSTERIA2, hy2.protocol)
        assertEquals(80, hy2.hy2UpMbps)
        assertEquals(300, hy2.hy2DownMbps)
        assertEquals("20000-20500", hy2.hy2PortHopping)
        assertEquals("deadbeef", hy2.hy2PinSha256)

        // Verify ConfigBuilder renders Hysteria 2 Brutal limits + port hopping + obfs
        val sbJson = ConfigBuilder.buildSingBoxConfigJson(
            hy2,
            BuildConfigOptions(hy2DefaultUpMbps = 40, hy2DefaultDownMbps = 120),
        )
        val sbRoot = json.parseToJsonElement(sbJson).jsonObject
        val hyOut = sbRoot["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("hysteria2", hyOut["type"]!!.jsonPrimitive.content)
        assertEquals(80, hyOut["up_mbps"]!!.jsonPrimitive.int)
        assertEquals(300, hyOut["down_mbps"]!!.jsonPrimitive.int)
        assertEquals("20000:20500", hyOut["server_ports"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("salamander", hyOut["obfs"]!!.jsonObject["type"]!!.jsonPrimitive.content)

        // Auto-detect Xray vs sing-box raw JSON
        val rawXray = """{"routing":{"domainStrategy":"IPIfNonMatch"},"outbounds":[{"protocol":"vless","tag":"US-Xray","settings":{"vnext":[{"address":"1.2.3.4","port":443}]}}]}"""
        val rawSing = """{"route":{"final":"proxy-out"},"outbounds":[{"type":"vless","tag":"DE-Sing","server":"5.6.7.8","server_port":443}]}"""
        assertEquals(ProxyProtocol.RAW_XRAY, ProxyUriParser.detectJsonConfigFormat(rawXray))
        assertEquals(ProxyProtocol.RAW_SINGBOX, ProxyUriParser.detectJsonConfigFormat(rawSing))

        val parsedXraySub = ProxyUriParser.parseSubscriptionBody(rawXray)
        assertEquals(ProxyProtocol.RAW_XRAY, parsedXraySub.nodes.single().protocol)
        val parsedSingSub = ProxyUriParser.parseSubscriptionBody(rawSing)
        assertEquals(ProxyProtocol.RAW_SINGBOX, parsedSingSub.nodes.single().protocol)
    }

    @Test
    fun xrayConfigBuilderBuildsTlsFragmentRoutingDnsAndStats() {
        val vlessTls = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "TLS Fragment Node",
            host = "v.example.com",
            port = 443,
            uuidOrPassword = "uuid-vless",
            network = "xhttp",
            tlsEnabled = true,
            sni = "cdn.example.com",
            fingerprint = "chrome",
            transportPath = "/xhttp",
            xhttpMode = "packet-up",
            xhttpExtraJson = """{"noSSEHeader":false}""",
        )

        val customRules = listOf(
            RoutingRuleEntity(1, "internal.corp", RoutingMatchType.DOMAIN_SUFFIX.name, RoutingAction.DIRECT.name, true),
            RoutingRuleEntity(2, "tracker", RoutingMatchType.DOMAIN_KEYWORD.name, RoutingAction.BLOCK.name, true),
            RoutingRuleEntity(3, "1.1.1.1/32", RoutingMatchType.IP_CIDR.name, RoutingAction.PROXY.name, true),
        )

        val xrayJson = XrayConfigBuilder.buildXrayConfigJson(
            vlessTls,
            XrayBuildOptions(
                socksPort = 10808,
                httpPort = 10809,
                enableSocksInbound = true,
                enableHttpInbound = true,
                preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
                bypassCountryCode = "ru",
                dnsMode = DnsMode.DOH,
                fakeDnsEnabled = true,
                tlsFragmentEnabled = true,
                fragmentPackets = "tlshello",
                fragmentLength = "10-20",
                fragmentInterval = "10-20",
                customRules = customRules,
            ),
        )

        val root = json.parseToJsonElement(xrayJson).jsonObject
        assertTrue(root.containsKey("stats"))
        assertTrue(root["policy"]!!.jsonObject["system"]!!.jsonObject["statsOutboundUplink"]!!.jsonPrimitive.boolean)

        val inbounds = root["inbounds"]!!.jsonArray.map { it.jsonObject }
        val socks = inbounds.first { it["protocol"]!!.jsonPrimitive.content == "socks" }
        assertEquals(10808, socks["port"]!!.jsonPrimitive.int)
        assertTrue(socks["settings"]!!.jsonObject["udp"]!!.jsonPrimitive.boolean)

        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        val proxy = outbounds.first { it["tag"]!!.jsonPrimitive.content == "proxy" }
        val stream = proxy["streamSettings"]!!.jsonObject
        assertEquals("xhttp", stream["network"]!!.jsonPrimitive.content)
        assertEquals("fragment", stream["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content)
        assertEquals("packet-up", stream["xhttpSettings"]!!.jsonObject["mode"]!!.jsonPrimitive.content)

        val fragmentOut = outbounds.first { it["tag"]!!.jsonPrimitive.content == "fragment" }
        val fragSettings = fragmentOut["settings"]!!.jsonObject["fragment"]!!.jsonObject
        assertEquals("tlshello", fragSettings["packets"]!!.jsonPrimitive.content)
        assertEquals("10-20", fragSettings["length"]!!.jsonPrimitive.content)

        val routingStr = root["routing"]!!.toString()
        assertTrue(routingStr.contains("geoip:private"))
        assertTrue(routingStr.contains("geosite:ru"))
        assertTrue(routingStr.contains("domain:internal.corp"))
        assertTrue(routingStr.contains("keyword:tracker"))
        assertTrue(routingStr.contains("1.1.1.1/32"))

        // RAW_XRAY pass-through preserves outbound & ensures socks inbound on 10808
        val rawSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_XRAY,
            name = "Raw",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = """{"outbounds":[{"protocol":"vmess","tag":"proxy"}]}""",
        )
        val rawBuilt = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                rawSpec,
                XrayBuildOptions(socksPort = 10808, enableSocksInbound = true),
            ),
        ).jsonObject
        assertTrue(rawBuilt["inbounds"]!!.jsonArray.any {
            it.jsonObject["protocol"]!!.jsonPrimitive.content == "socks" &&
                it.jsonObject["port"]!!.jsonPrimitive.int == 10808
        })
        assertTrue(rawBuilt.containsKey("stats"))
    }

    @Test
    fun parseLibertyVpnXrayJsonArrayExtractsRemarksFlagsRealProtocolAndHostPort() {
        val libertyArray = """
            [
              {
                "remarks": "⚡ 🇩🇪 Германия",
                "outbounds": [
                  {
                    "tag": "proxy-ankpwsqenz-liberty-nodes-online-direct",
                    "protocol": "vless",
                    "settings": {
                      "vnext": [{"address": "de.liberty.example", "port": 8443}]
                    }
                  },
                  {"tag": "direct", "protocol": "freedom"},
                  {"tag": "block", "protocol": "blackhole"}
                ]
              },
              {
                "remarks": "💳 США New York #2",
                "outbounds": [
                  {"tag": "direct", "protocol": "freedom"},
                  {
                    "tag": "proxy-liberty-us",
                    "protocol": "vmess",
                    "settings": {
                      "vnext": [{"address": "us.liberty.example", "port": 2083}]
                    }
                  },
                  {"tag": "fragment", "protocol": "freedom"}
                ]
              },
              {
                "name": "🎮 Финляндия",
                "outbounds": [
                  {
                    "tag": "proxy-liberty-fi",
                    "protocol": "trojan",
                    "settings": {
                      "servers": [{"address": "fi.liberty.example", "port": 443}]
                    }
                  }
                ]
              }
            ]
        """.trimIndent()

        val parsed = ProxyUriParser.parseSubscriptionBody(libertyArray)
        assertEquals(3, parsed.nodes.size)

        val n1 = parsed.nodes[0]
        assertEquals("⚡ 🇩🇪 Германия", n1.name)
        assertEquals("🇩🇪", n1.flagEmoji)
        assertEquals("DE", n1.countryCode)
        assertEquals(ProxyProtocol.RAW_XRAY, n1.protocol)
        assertEquals("VLESS", n1.displayProtocol)
        assertEquals("de.liberty.example", n1.host)
        assertEquals(8443, n1.port)

        val n2 = parsed.nodes[1]
        assertEquals("💳 США New York #2", n2.name)
        assertEquals("🇺🇸", n2.flagEmoji)
        assertEquals("US", n2.countryCode)
        assertEquals("VMESS", n2.displayProtocol)
        assertEquals("us.liberty.example", n2.host)
        assertEquals(2083, n2.port)

        val n3 = parsed.nodes[2]
        assertEquals("🎮 Финляндия", n3.name)
        assertEquals("🇫🇮", n3.flagEmoji)
        assertEquals("FI", n3.countryCode)
        assertEquals("TROJAN", n3.displayProtocol)
        assertEquals("fi.liberty.example", n3.host)
        assertEquals(443, n3.port)
    }

    @Test
    fun xrayNormalizerStripsMetaEnsuresSocks10808PreservesOutboundsAndSanitizesMissingGeo() {
        val rawLiberty = """
            {
              "remarks": "⚡ 🇩🇪 Германия",
              "id": "node-1",
              "name": "Internal Name",
              "inbounds": [
                {"tag": "old-socks", "protocol": "socks", "listen": "0.0.0.0", "port": 1080},
                {"tag": "dns-in", "protocol": "dokodemo-door", "listen": "127.0.0.1", "port": 5353}
              ],
              "dns": {
                "servers": [
                  {"address": "localhost", "domains": ["geosite:cn"]},
                  "https://dns.google/dns-query"
                ]
              },
              "outbounds": [
                {
                  "tag": "proxy-ankpwsqenz-liberty-nodes-online-direct",
                  "protocol": "vless",
                  "streamSettings": {
                    "network": "tcp",
                    "sockopt": {"dialerProxy": "fragment"}
                  }
                },
                {"tag": "fragment", "protocol": "freedom"},
                {"tag": "direct", "protocol": "freedom"}
              ],
              "routing": {
                "domainStrategy": "AsIs",
                "rules": [
                  {"type": "field", "domain": ["geosite:category-ads-all"], "outboundTag": "block"},
                  {"type": "field", "ip": ["geoip:private", "10.0.0.0/8"], "outboundTag": "direct"}
                ]
              }
            }
        """.trimIndent()

        val noGeoJson = XrayConfigBuilder.normalizeRawXrayConfig(
            raw = rawLiberty,
            options = XrayBuildOptions(socksPort = 10808, enableSocksInbound = true, geoFilesAvailable = false),
        )
        val noGeoRoot = json.parseToJsonElement(noGeoJson).jsonObject

        // Meta keys stripped
        assertEquals(false, noGeoRoot.containsKey("remarks"))
        assertEquals(false, noGeoRoot.containsKey("id"))
        assertEquals(false, noGeoRoot.containsKey("name"))

        // Clean socks inbound on 127.0.0.1:10808 with udp=true & sniffing enabled
        val inbounds = noGeoRoot["inbounds"]!!.jsonArray.map { it.jsonObject }
        val socks = inbounds.first { it["protocol"]!!.jsonPrimitive.content == "socks" }
        assertEquals("127.0.0.1", socks["listen"]!!.jsonPrimitive.content)
        assertEquals(10808, socks["port"]!!.jsonPrimitive.int)
        assertTrue(socks["settings"]!!.jsonObject["udp"]!!.jsonPrimitive.boolean)
        assertTrue(socks["sniffing"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)
        // Old conflicting socks on 1080 replaced, custom dokodemo-door kept
        assertEquals(1, inbounds.count { it["protocol"]!!.jsonPrimitive.content == "socks" })
        assertTrue(inbounds.any { it["protocol"]!!.jsonPrimitive.content == "dokodemo-door" })

        // Outbounds (including dialerProxy=fragment & fragment) preserved + dns-out added after proxy + block ensured
        val outbounds = noGeoRoot["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals(5, outbounds.size)
        val proxyOut = outbounds.first { it["tag"]!!.jsonPrimitive.content.startsWith("proxy-") }
        assertEquals("fragment", proxyOut["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content)
        assertTrue(outbounds.any { it["protocol"]!!.jsonPrimitive.content == "dns" && it["tag"]!!.jsonPrimitive.content == "dns-out" })
        assertTrue(outbounds.any { it["protocol"]!!.jsonPrimitive.content == "blackhole" && it["tag"]!!.jsonPrimitive.content == "block" })

        // Stats + policy.system enabled
        assertTrue(noGeoRoot.containsKey("stats"))
        assertTrue(noGeoRoot["policy"]!!.jsonObject["system"]!!.jsonObject["statsOutboundDownlink"]!!.jsonPrimitive.boolean)

        // Geo rules stripped cleanly without leaving catch-all empty rules; DNS rules stay first
        val noGeoStr = noGeoJson
        assertEquals(false, noGeoStr.contains("geosite:"))
        assertEquals(false, noGeoStr.contains("geoip:"))
        val remainingRules = noGeoRoot["routing"]!!.jsonObject["rules"]!!.jsonArray
        assertEquals(5, remainingRules.size)
        assertEquals("dns-out", remainingRules[0].jsonObject["outboundTag"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("dns-internal"),
            remainingRules[1].jsonObject["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(proxyOut["tag"]!!.jsonPrimitive.content, remainingRules[1].jsonObject["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("10.0.0.0/8", remainingRules[2].jsonObject["ip"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("block", remainingRules[3].jsonObject["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("::/0", remainingRules[3].jsonObject["ip"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals(proxyOut["tag"]!!.jsonPrimitive.content, remainingRules[4].jsonObject["outboundTag"]!!.jsonPrimitive.content)
        assertEquals("0-65535", remainingRules[4].jsonObject["port"]!!.jsonPrimitive.content)

        val remainingDnsServers = noGeoRoot["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertEquals(2, remainingDnsServers.size)

        // With geoFilesAvailable = true, geo rules remain intact
        val withGeoJson = XrayConfigBuilder.normalizeRawXrayConfig(
            raw = rawLiberty,
            options = XrayBuildOptions(socksPort = 10808, enableSocksInbound = true, geoFilesAvailable = true),
        )
        assertTrue(withGeoJson.contains("geosite:category-ads-all"))
        assertTrue(withGeoJson.contains("geoip:private"))
    }

    @Test
    fun hevTunnelYamlIncludesUdpRelayAndMatchesIpv4MtuWithoutMappedDns() {
        val yaml = com.v2ray.ang.service.TProxyService.buildHevTunnelYaml(
            socksHost = "127.0.0.1",
            socksPort = 10808,
            mtu = 1500,
            ipv4 = "10.0.0.2",
        )

        assertTrue("hev tunnel must relay udp", yaml.contains("udp: 'udp'"))
        assertTrue("mtu must match", yaml.contains("mtu: 1500"))
        assertTrue("ipv4 must match", yaml.contains("ipv4: 10.0.0.2"))
        assertTrue("socks port must match", yaml.contains("port: 10808"))
        assertTrue("socks address must match", yaml.contains("address: 127.0.0.1"))
        assertFalse("mapped-dns must not be present", yaml.contains("mapped-dns"))
        assertFalse("ipv6 must not be present", yaml.contains("ipv6"))
    }

    @Test
    fun xrayNormalizerConfiguresSocksInDnsOutRule53UseIpv4NoLocalhostAndPreResolvedHosts() {
        val raw = """
            {
              "dns": { "servers": ["localhost", "8.8.8.8"] },
              "outbounds": [
                {
                  "protocol": "vless",
                  "tag": "proxy-liberty",
                  "settings": { "vnext": [ { "address": "de1.liberty-nodes.online", "port": 443 } ] }
                },
                { "protocol": "freedom", "tag": "direct" }
              ]
            }
        """.trimIndent()

        assertEquals("de1.liberty-nodes.online", XrayConfigBuilder.extractProxyHost(raw))

        val normalized = XrayConfigBuilder.normalizeRawXrayConfig(
            raw = raw,
            options = XrayBuildOptions(
                socksPort = 10808,
                enableSocksInbound = true,
                preResolvedHosts = mapOf("de1.liberty-nodes.online" to "185.10.20.30"),
            ),
        )
        val root = json.parseToJsonElement(normalized).jsonObject

        // socks-in inbound
        val socksIn = root["inbounds"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["tag"]?.jsonPrimitive?.content == "socks-in" }
        assertNotNull("socks-in inbound must exist", socksIn)
        assertEquals("127.0.0.1", socksIn!!["listen"]!!.jsonPrimitive.content)
        assertEquals(10808, socksIn["port"]!!.jsonPrimitive.int)
        assertTrue(socksIn["settings"]!!.jsonObject["udp"]!!.jsonPrimitive.boolean)
        assertTrue(socksIn["sniffing"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)

        // outbounds: proxy first, dns-out present
        val outbounds = root["outbounds"]!!.jsonArray.map { it.jsonObject }
        assertEquals("proxy-liberty", outbounds[0]["tag"]!!.jsonPrimitive.content)
        assertTrue(
            outbounds.any {
                it["protocol"]?.jsonPrimitive?.content == "dns" &&
                    it["tag"]?.jsonPrimitive?.content == "dns-out"
            }
        )

        // routing rule[0]: socks-in port 53 -> dns-out
        val firstRule = root["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        assertEquals("dns-out", firstRule["outboundTag"]!!.jsonPrimitive.content)
        assertEquals(53, firstRule["port"]!!.jsonPrimitive.int)
        assertTrue(
            firstRule["inboundTag"]!!.jsonArray.any { it.jsonPrimitive.content == "socks-in" }
        )

        // dns settings: UseIPv4, no localhost, DoH+TCP, pre-resolved hosts
        val dns = root["dns"]!!.jsonObject
        assertEquals("UseIPv4", dns["queryStrategy"]!!.jsonPrimitive.content)
        val servers = dns["servers"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(servers.contains("https://1.1.1.1/dns-query"))
        assertTrue(servers.contains("tcp://8.8.8.8"))
        assertFalse(servers.contains("localhost"))
        assertEquals(
            "185.10.20.30",
            dns["hosts"]!!.jsonObject["de1.liberty-nodes.online"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun singBoxConfigBuilderUsesDirectIpRemoteDnsAndIpv4OnlyTun() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Sing DNS Check",
            host = "203.0.113.10",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
        )
        val root = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(spec)).jsonObject

        val tun = root["inbounds"]!!.jsonArray.map { it.jsonObject }
            .first { it["type"]?.jsonPrimitive?.content == "tun" }
        val addresses = tun["address"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("172.19.0.1/30"), addresses)
        assertTrue(addresses.none { it.startsWith("fdfe:") })

        val dns = root["dns"]!!.jsonObject
        assertEquals("ipv4_only", dns["strategy"]!!.jsonPrimitive.content)
        val remoteDns = dns["servers"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["tag"]?.jsonPrimitive?.content == "remote-dns" }
        assertNotNull(remoteDns)
        assertEquals("1.1.1.1", remoteDns!!["server"]!!.jsonPrimitive.content)
        assertFalse(remoteDns.containsKey("domain_resolver"))

        val hijack = root["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull {
                it["protocol"]?.jsonPrimitive?.content == "dns" &&
                    it["action"]?.jsonPrimitive?.content == "hijack-dns"
            }
        assertNotNull(hijack)
    }

    @Test
    fun splitTunnelingQuickPacksFilterAndToggle() {
        val banks = listOf("ru.sberbankmobile", "com.idamob.tinkoff.android")
        val ruService = "ru.rostel"
        val systemApps = listOf("com.android.settings", "com.miui.securitycenter")
        val excludedGoogle = listOf(
            "com.android.chrome",
            "com.google.android.youtube",
            "com.google.android.apps.bard",
            "com.google.android.googlequicksearchbox",
        )
        val userOther = listOf("org.telegram.messenger", "com.whatsapp")

        val installed = (banks + ruService + userOther).map {
            InstalledAppDescriptor(packageName = it, isSystem = false)
        } + (systemApps + excludedGoogle).map {
            InstalledAppDescriptor(packageName = it, isSystem = true)
        }

        val bankInstalled = AppBypassPacks.installedPackagesForPack(BypassPackId.RU_BANKS, installed)
        assertEquals(banks.toSet(), bankInstalled)

        val systemInstalled = AppBypassPacks.installedPackagesForPack(BypassPackId.SYSTEM_APPS, installed)
        assertEquals(systemApps.toSet(), systemInstalled)
        excludedGoogle.forEach { forbidden ->
            assertFalse("SYSTEM_APPS must exclude $forbidden", forbidden in systemInstalled)
        }

        // First tap adds pack, second tap removes pack, keeping unrelated selected packages
        val baseSelected = setOf("org.telegram.messenger")
        val afterEnable = AppBypassPacks.togglePackSelection(baseSelected, systemInstalled)
        assertEquals(setOf("org.telegram.messenger") + systemApps, afterEnable)
        assertEquals(2 to 2, AppBypassPacks.selectedCountInPack(systemInstalled, afterEnable))

        val afterDisable = AppBypassPacks.togglePackSelection(afterEnable, systemInstalled)
        assertEquals(baseSelected, afterDisable)
        assertEquals(0 to 2, AppBypassPacks.selectedCountInPack(systemInstalled, afterDisable))
    }

    @Test
    fun realDelaySortAndHideUnreachableFiltersNodes() {
        fun node(id: Long, sortOrder: Int, latency: Int?) = ServerNodeEntity(
            id = id,
            subscriptionId = 1L,
            name = "Node-$id",
            flagEmoji = "🇩🇪",
            countryCode = "DE",
            protocol = "VLESS",
            host = "1.2.3.4",
            port = 443,
            outboundSpecJson = "{}",
            rawUri = "",
            latencyMs = latency,
            sortOrder = sortOrder,
        )

        val nodes = listOf(
            node(1L, sortOrder = 0, latency = -1),
            node(2L, sortOrder = 1, latency = 120),
            node(3L, sortOrder = 2, latency = null),
            node(4L, sortOrder = 3, latency = 45),
        )

        val sortedAll = ServerNodeListFilter.filterAndSort(
            nodes = nodes,
            sortMode = ServerSortMode.BY_PING,
            hideUnreachable = false,
        ).map { it.id }
        assertEquals(listOf(4L, 2L, 3L, 1L), sortedAll)

        val hiddenUnreachable = ServerNodeListFilter.filterAndSort(
            nodes = nodes,
            sortMode = ServerSortMode.BY_PING,
            hideUnreachable = true,
        ).map { it.id }
        assertEquals(listOf(4L, 2L, 3L), hiddenUnreachable)
    }

    @Test
    fun muxSafetyGuardIpTypeAndCustomDnsInXrayAndSingBox() {
        val vmessSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VMESS,
            name = "VMess Mux",
            host = "v.example.com",
            port = 443,
            uuidOrPassword = "uuid",
        )
        val vlessVisionSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "VLESS Vision",
            host = "v.example.com",
            port = 443,
            uuidOrPassword = "uuid",
            flow = "xtls-rprx-vision",
        )
        val hy2Spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.HYSTERIA2,
            name = "Hy2",
            host = "h.example.com",
            port = 443,
            uuidOrPassword = "pw",
        )

        // Mux applies ONLY to compatible nodes (never VLESS flow / Hysteria 2)
        val vmessXray = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(vmessSpec, XrayBuildOptions(muxEnabled = true))
        ).jsonObject
        assertTrue(vmessXray["outbounds"]!!.jsonArray[0].jsonObject["mux"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean)

        val visionXray = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(vlessVisionSpec, XrayBuildOptions(muxEnabled = true))
        ).jsonObject
        assertNull(visionXray["outbounds"]!!.jsonArray[0].jsonObject["mux"])

        val vmessSb = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(vmessSpec, BuildConfigOptions(muxEnabled = true))
        ).jsonObject
        assertTrue(
            vmessSb["outbounds"]!!.jsonArray[0].jsonObject["multiplex"]!!.jsonObject["enabled"]!!.jsonPrimitive.boolean
        )

        val visionSb = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(vlessVisionSpec, BuildConfigOptions(muxEnabled = true))
        ).jsonObject
        assertNull(visionSb["outbounds"]!!.jsonArray[0].jsonObject["multiplex"])

        val hy2Sb = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(hy2Spec, BuildConfigOptions(muxEnabled = true))
        ).jsonObject
        assertNull(hy2Sb["outbounds"]!!.jsonArray[0].jsonObject["multiplex"])

        // IpType IPv4+IPv6 + Custom DoH DNS
        val quad9 = "https://dns.quad9.net/dns-query"
        val xrayDual = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                vmessSpec,
                XrayBuildOptions(
                    ipType = IpType.IPV4_IPV6,
                    customDnsEnabled = true,
                    customDnsUrl = quad9,
                ),
            )
        ).jsonObject
        assertEquals("UseIP", xrayDual["dns"]!!.jsonObject["queryStrategy"]!!.jsonPrimitive.content)
        assertEquals(quad9, xrayDual["dns"]!!.jsonObject["servers"]!!.jsonArray[0].jsonPrimitive.content)

        val sbDual = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                vmessSpec,
                BuildConfigOptions(
                    ipType = IpType.IPV4_IPV6,
                    customDnsEnabled = true,
                    customDnsUrl = quad9,
                ),
            )
        ).jsonObject
        assertEquals("prefer_ipv4", sbDual["dns"]!!.jsonObject["strategy"]!!.jsonPrimitive.content)
        val tunAddrs = sbDual["inbounds"]!!.jsonArray[0].jsonObject["address"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertTrue(tunAddrs.any { it.startsWith("172.19.") })
        assertTrue(tunAddrs.any { it.startsWith("fdfe:") })
        val remoteDns = sbDual["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
            .first { it["tag"]!!.jsonPrimitive.content == "remote-dns" }
        assertEquals("dns.quad9.net", remoteDns["server"]!!.jsonPrimitive.content)
        assertEquals("/dns-query", remoteDns["path"]!!.jsonPrimitive.content)
    }

    @Test
    fun realIpCheckerParsesIpWhoIsIpApiCoAndIpSb() {
        val whois = RealIpParser.parseIpWhoIs(
            """{"success":true,"ip":"198.51.100.42","country":"Germany","country_code":"DE","city":"Frankfurt","connection":{"asn":24940,"org":"Hetzner Online GmbH"}}""",
            responseTimeMs = 142L,
            viaVpn = true,
        )!!
        assertEquals("198.51.100.42", whois.ip)
        assertEquals("Germany", whois.country)
        assertEquals("DE", whois.countryCode)
        assertEquals("🇩🇪", whois.flagEmoji)
        assertEquals("Frankfurt", whois.city)
        assertTrue(whois.providerOrAsn.contains("Hetzner"))
        assertEquals(142L, whois.responseTimeMs)
        assertTrue(whois.viaVpn)

        val ipapi = RealIpParser.parseIpApiCo(
            """{"ip":"203.0.113.10","country_name":"Netherlands","country_code":"NL","city":"Amsterdam","org":"HostSailor Ltd","asn":"AS60117"}""",
            responseTimeMs = 95L,
            viaVpn = false,
        )!!
        assertEquals("203.0.113.10", ipapi.ip)
        assertEquals("🇳🇱", ipapi.flagEmoji)
        assertEquals("Amsterdam", ipapi.city)
        assertFalse(ipapi.viaVpn)

        val ipsb = RealIpParser.parseIpSb(
            """{"ip":"192.0.2.77","country":"Finland","country_code":"FI","city":"Helsinki","isp":"Hetzner","asn":24940}""",
            responseTimeMs = 88L,
            viaVpn = true,
        )!!
        assertEquals("192.0.2.77", ipsb.ip)
        assertEquals("🇫🇮", ipsb.flagEmoji)
        assertEquals("Helsinki", ipsb.city)
        assertTrue(ipsb.viaVpn)
    }
}
