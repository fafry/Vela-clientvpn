package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.subscription.SubscriptionCleanupPlanner
import com.velavpn.client.core.vpn.VelaVpnService
import com.velavpn.client.core.vpn.AutoFailoverSelector
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.VpnIpcPayloadStore
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.ProxyChainEntity
import com.velavpn.client.data.prefs.IpType
import com.velavpn.client.data.prefs.RoutingPreset
import com.velavpn.client.ui.screens.copyYPlaneTightly
import com.velavpn.client.widget.WidgetVpnTrampolineActivity
import com.v2ray.ang.service.TProxyService
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.path.createTempDirectory

class ReleaseReadinessFixesTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Test
    fun backupCodecRejectsEmptyAndForeignJson() {
        assertTrue(BackupCodec.decodeBackup("{}", json).isFailure)
        assertTrue(
            BackupCodec.decodeBackup("""{"appName":"Other","schemaVersion":1}""", json).isFailure,
        )
        assertTrue(
            BackupCodec.decodeBackup("""{"appName":"Vela"}""", json).isFailure,
        )
        assertTrue(
            BackupCodec.decodeBackup("""{"appName":"Vela","schemaVersion":99}""", json).isFailure,
        )

        val encoded = BackupCodec.encodeBackup(VelaBackupDto(schemaVersion = 1, appName = "Vela"), json)
        val decoded = BackupCodec.decodeBackup(encoded, json)
        assertTrue(decoded.isSuccess)
    }

    @Test
    fun subscriptionCleanupPlannerRemovesAffectedChainsAndDanglingPrefs() {
        val chains = listOf(
            ProxyChainEntity(id = 1L, name = "c1", entryNodeId = 10L, exitNodeId = 20L),
            ProxyChainEntity(id = 2L, name = "c2", entryNodeId = 20L, exitNodeId = 11L),
            ProxyChainEntity(id = 3L, name = "c3", entryNodeId = 20L, exitNodeId = 21L),
        )

        val result = SubscriptionCleanupPlanner.plan(
            removedNodeIds = setOf(10L, 11L),
            existingChains = chains,
            selectedNodeId = 10L,
            activeChainId = 2L,
            favoriteNodeIds = setOf(10L, 20L),
        )

        assertEquals(setOf(1L, 2L), result.removedChainIds)
        assertNull(result.nextSelectedNodeId)
        assertNull(result.nextActiveChainId)
        assertEquals(setOf(20L), result.nextFavoriteNodeIds)

        val untouched = SubscriptionCleanupPlanner.plan(
            removedNodeIds = setOf(99L),
            existingChains = chains,
            selectedNodeId = 10L,
            activeChainId = 2L,
            favoriteNodeIds = setOf(10L, 20L),
        )

        assertTrue(untouched.removedChainIds.isEmpty())
        assertEquals(10L, untouched.nextSelectedNodeId)
        assertEquals(2L, untouched.nextActiveChainId)
        assertEquals(setOf(10L, 20L), untouched.nextFavoriteNodeIds)
    }

    @Test
    fun ipcPayloadStoreWritesReadsDeletesAndEncodesCooldowns() {
        val dir = createTempDirectory("vela_ipc_test").toFile()
        try {
            val payload = """{"cfg":"${"x".repeat(120_000)}"}"""
            assertTrue(payload.length > 100_000)

            val file = VpnIpcPayloadStore.writePayload(dir, "cfg", payload)
            assertTrue(file.exists())

            assertEquals(payload, VpnIpcPayloadStore.readAndDelete(file.absolutePath))
            assertFalse(file.exists())
            assertNull(VpnIpcPayloadStore.readAndDelete(file.absolutePath))

            val cooldowns = mapOf(1L to 1_000L, 2L to 2_000L)
            val encoded = VpnIpcPayloadStore.encodeCooldowns(cooldowns)
            assertEquals(cooldowns, VpnIpcPayloadStore.decodeCooldowns(encoded))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun autoFailoverSelectorPreservesCooldownsAcrossExportImport() {
        val now = 1_000_000L
        val candidates = listOf(
            AutoFailoverSelector.CandidateNode(1L, "fast-broken", latencyMs = 20, sortOrder = 0),
            AutoFailoverSelector.CandidateNode(2L, "backup", latencyMs = 80, sortOrder = 1),
        )

        val selectorA = AutoFailoverSelector()
        selectorA.markFailedAndPickNext(failedNodeId = 1L, candidates = candidates, nowMs = now)

        val exported = selectorA.exportCooldowns(nowMs = now)
        val selectorB = AutoFailoverSelector()
        selectorB.importCooldowns(exported, nowMs = now)

        assertTrue(selectorB.isInCooldown(1L, now))
        assertEquals(2L, selectorB.pickBestInitial(candidates, now)?.id)
    }

    @Test
    fun hevTunnelYamlSupportsIpv4Ipv6AndDualStack() {
        val dualStack = TProxyService.buildHevTunnelYaml(
            ipv4 = "10.0.0.2",
            ipv6 = "fdfe:dcba:9876::1",
        )
        assertTrue(dualStack.contains("ipv4: 10.0.0.2"))
        assertTrue(dualStack.contains("ipv6: 'fdfe:dcba:9876::1'"))

        val v6Only = TProxyService.buildHevTunnelYaml(
            ipv4 = null,
            ipv6 = "fdfe:dcba:9876::1",
        )
        assertFalse(v6Only.contains("ipv4:"))
        assertTrue(v6Only.contains("ipv6: 'fdfe:dcba:9876::1'"))
    }

    @Test
    fun rawSingBoxConfigExposesLoopbackProxies() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "Raw",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = """{"outbounds":[{"type":"trojan","tag":"p","server":"1.2.3.4","server_port":443,"password":"pw"}]}""",
        )
        val built = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            BuildConfigOptions(
                socksPort = 10808,
                httpPort = 10809,
                enableSocksInbound = true,
                enableHttpInbound = true,
            ),
        )
        val root = json.parseToJsonElement(built).jsonObject
        val inbounds = root["inbounds"]!!.jsonArray
        val tags = inbounds.map { it.jsonObject["tag"]!!.jsonPrimitive.content }

        assertTrue(tags.contains("socks-in"))
        assertTrue(tags.contains("http-in"))

        val socks = inbounds.first { it.jsonObject["tag"]!!.jsonPrimitive.content == "socks-in" }.jsonObject
        assertEquals("127.0.0.1", socks["listen"]!!.jsonPrimitive.content)
        assertEquals(10808, socks["listen_port"]!!.jsonPrimitive.int)

        val http = inbounds.first { it.jsonObject["tag"]!!.jsonPrimitive.content == "http-in" }.jsonObject
        assertEquals("127.0.0.1", http["listen"]!!.jsonPrimitive.content)
        assertEquals(10809, http["listen_port"]!!.jsonPrimitive.int)

        val secret = root["experimental"]!!.jsonObject["clash_api"]!!.jsonObject["secret"]!!.jsonPrimitive.content
        assertTrue(secret.isNotBlank())
    }

    @Test
    fun ipv4ModeBlocksIpv6AndPreventsDirectOrRussianDnsLeak() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "EU",
            host = "eu.example.com",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = true,
            sni = "eu.example.com",
        )

        // Xray standard config in IPV4 mode
        val xrayJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = spec,
            options = XrayBuildOptions(ipType = IpType.IPV4, preset = RoutingPreset.ALL_VPN),
        )
        val xrayRoot = json.parseToJsonElement(xrayJson).jsonObject
        val xrayDns = xrayRoot["dns"]!!.jsonObject
        assertEquals("UseIPv4", xrayDns["queryStrategy"]!!.jsonPrimitive.content)
        val xrayDnsServers = xrayDns["servers"]!!.jsonArray.map { it.toString().lowercase() }
        assertTrue(xrayDnsServers.none { it.contains("localhost") })
        assertTrue(xrayDnsServers.none { it.contains("77.88.8.8") })
        assertNull(xrayDns["clientIp"])
        val xrayRules = xrayRoot["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            xrayRules.any { r ->
                r["outboundTag"]?.jsonPrimitive?.content == "block" &&
                    r["ip"]?.jsonArray?.any { it.jsonPrimitive.content == "::/0" } == true
            },
        )
        assertEquals("IPIfNonMatch", xrayRoot["routing"]!!.jsonObject["domainStrategy"]!!.jsonPrimitive.content)

        // Raw Xray config strips clientIp and enforces IPIfNonMatch + ::/0 block
        val rawXray = """
            {
              "dns": { "clientIp": "77.88.8.8", "servers": ["localhost"] },
              "outbounds": [{ "protocol": "vless", "tag": "p", "settings": {} }],
              "routing": { "domainStrategy": "AsIs", "rules": [] }
            }
        """.trimIndent()
        val normalizedRaw = json.parseToJsonElement(
            XrayConfigBuilder.normalizeRawXrayConfig(rawXray, XrayBuildOptions(ipType = IpType.IPV4)),
        ).jsonObject
        assertNull(normalizedRaw["dns"]!!.jsonObject["clientIp"])
        assertEquals("UseIPv4", normalizedRaw["dns"]!!.jsonObject["queryStrategy"]!!.jsonPrimitive.content)
        assertEquals("IPIfNonMatch", normalizedRaw["routing"]!!.jsonObject["domainStrategy"]!!.jsonPrimitive.content)

        // sing-box config in ALL_VPN + IPV4 mode
        val sbJson = ConfigBuilder.buildSingBoxConfigJson(
            spec = spec,
            options = BuildConfigOptions(
                ipType = IpType.IPV4,
                preset = RoutingPreset.ALL_VPN,
                bypassCountryCode = "ru",
            ),
        )
        val sbRoot = json.parseToJsonElement(sbJson).jsonObject
        val sbDns = sbRoot["dns"]!!.jsonObject
        assertEquals("ipv4_only", sbDns["strategy"]!!.jsonPrimitive.content)
        assertEquals("remote-dns", sbDns["final"]!!.jsonPrimitive.content)
        val sbServers = sbDns["servers"]!!.jsonArray.map { it.jsonObject }
        val localDns = sbServers.first { it["tag"]!!.jsonPrimitive.content == "local-dns" }
        assertEquals("1.1.1.1", localDns["server"]!!.jsonPrimitive.content)
        val remoteDns = sbServers.first { it["tag"]!!.jsonPrimitive.content == "remote-dns" }
        assertEquals("proxy-out", remoteDns["detour"]!!.jsonPrimitive.content)
        val sbRules = sbRoot["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            sbRules.any { r ->
                r["action"]?.jsonPrimitive?.content == "reject" &&
                    r["ip_cidr"]?.jsonArray?.any { it.jsonPrimitive.content == "::/0" } == true
            },
        )
    }

    @Test
    fun tlsFragmentAttachesForVlessRealityWithoutTlsFlag() {
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Reality",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = false,
            sni = null,
            realityPublicKey = "abcdef1234567890",
        )
        val xrayJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = spec,
            options = XrayBuildOptions(tlsFragmentEnabled = true),
        )
        val root = json.parseToJsonElement(xrayJson).jsonObject
        val proxy = root["outbounds"]!!.jsonArray.first().jsonObject
        val dialerProxy = proxy["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content
        assertEquals("fragment", dialerProxy)
    }

    @Test
    fun stripGeoRulesAlsoSanitizesDnsServerDomains() {
        val raw = """
            {
              "dns": {
                "servers": [
                  { "address": "223.5.5.5", "domains": ["geosite:ru", "example.com"] },
                  { "address": "77.88.8.8", "domains": ["geosite:category-ru"] },
                  "https://1.1.1.1/dns-query"
                ]
              },
              "routing": { "rules": [] }
            }
        """.trimIndent()
        val stripped = json.parseToJsonElement(XrayConfigBuilder.stripGeoRulesFromJson(raw)).jsonObject
        val servers = stripped["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertEquals(2, servers.size)
        val firstDomains = servers[0].jsonObject["domains"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("example.com"), firstDomains)
        assertEquals("https://1.1.1.1/dns-query", servers[1].jsonPrimitive.content)
    }

    @Test
    fun parserHandlesQuotedInlineClashYamlAndVmessInsecureGrpc() {
        val yaml = """
            proxies:
              - { name: "DE, Frankfurt", type: vless, server: de.example.com, port: 443, uuid: 11111111-1111-1111-1111-111111111111, tls: true }
        """.trimIndent()
        val parsedYaml = ProxyUriParser.parseSubscriptionBody(yaml)
        assertEquals(1, parsedYaml.nodes.size)
        assertEquals("DE, Frankfurt", parsedYaml.nodes[0].name)
        assertEquals("de.example.com", parsedYaml.nodes[0].host)

        val vmessJson = """
            {"v":"2","ps":"VMess-gRPC","add":"vm.example.com","port":"443","id":"11111111-1111-1111-1111-111111111111","aid":"0","net":"grpc","tls":"tls","allowInsecure":1,"serviceName":"vela-grpc"}
        """.trimIndent()
        val b64 = Base64.getEncoder().encodeToString(vmessJson.toByteArray(Charsets.UTF_8))
        val parsedVmess = ProxyUriParser.parseSubscriptionBody("vmess://$b64")
        assertEquals(1, parsedVmess.nodes.size)
        val node = parsedVmess.nodes[0]
        assertTrue(node.insecure)
        assertEquals("vela-grpc", node.grpcServiceName)
    }

    @Test
    fun trampolineResumeGuardPreventsLoopWhenSkipFlagSet() {
        assertTrue(
            WidgetVpnTrampolineActivity.shouldAttemptServiceResume(
                action = VelaVpnService.ACTION_RESUME,
                skipServiceResume = false,
            ),
        )
        assertFalse(
            WidgetVpnTrampolineActivity.shouldAttemptServiceResume(
                action = VelaVpnService.ACTION_RESUME,
                skipServiceResume = true,
            ),
        )
        assertFalse(
            WidgetVpnTrampolineActivity.shouldAttemptServiceResume(
                action = VelaVpnService.ACTION_START_FROM_DB,
                skipServiceResume = true,
            ),
        )
        assertFalse(
            WidgetVpnTrampolineActivity.shouldAttemptServiceResume(
                action = VelaVpnService.ACTION_START_FROM_DB,
                skipServiceResume = false,
            ),
        )
    }

    @Test
    fun copyYPlaneTightlyHandlesRowStrideWithoutTrailingPaddingAndPixelStride() {
        // 4x2 image with rowStride=6, NO trailing padding on last row (size = 6 + 4 = 10)
        val noTrailPad = byteArrayOf(
            1, 2, 3, 4, 99, 99,
            5, 6, 7, 8,
        )
        val tight = copyYPlaneTightly(
            data = noTrailPad,
            width = 4,
            height = 2,
            rowStride = 6,
            pixelStride = 1,
        )
        assertEquals(8, tight.size)
        assertTrue(tight.contentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))

        // 3x2 image with pixelStride=2, rowStride=8, shortened final row (size = 8 + 5 = 13)
        val strided = byteArrayOf(
            10, 0, 20, 0, 30, 0, 99, 99,
            40, 0, 50, 0, 60,
        )
        val tightStrided = copyYPlaneTightly(
            data = strided,
            width = 3,
            height = 2,
            rowStride = 8,
            pixelStride = 2,
        )
        assertEquals(6, tightStrided.size)
        assertTrue(tightStrided.contentEquals(byteArrayOf(10, 20, 30, 40, 50, 60)))
    }

    @Test
    fun singBoxRealityWithoutTlsFlagAndRawIpv6BlockAndPortAwareLoopback() {
        val realitySpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "RealitySB",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = false,
            sni = "example.com",
            realityPublicKey = "abcdef1234567890",
            realityShortId = "01",
        )
        val sbRoot = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(realitySpec)).jsonObject
        val proxyTls = sbRoot["outbounds"]!!.jsonArray.first().jsonObject["tls"]!!.jsonObject
        assertTrue(proxyTls["enabled"]!!.jsonPrimitive.boolean)
        assertEquals("abcdef1234567890", proxyTls["reality"]!!.jsonObject["public_key"]!!.jsonPrimitive.content)

        val rawSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "RawIpv4",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = """{"outbounds":[{"type":"trojan","tag":"p","server":"1.2.3.4","server_port":443,"password":"pw"}],"route":{"rules":[]}}""",
        )
        val rawBuilt = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(rawSpec, BuildConfigOptions(ipType = IpType.IPV4)),
        ).jsonObject
        val rawRules = rawBuilt["route"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            rawRules.any { r ->
                r["action"]?.jsonPrimitive?.content == "reject" &&
                    r["ip_cidr"]?.jsonArray?.any { it.jsonPrimitive.content == "::/0" } == true
            },
        )

        val customTagInbounds = """
            {
              "inbounds": [
                {"type":"socks","tag":"custom-socks","listen":"127.0.0.1","listen_port":10808},
                {"type":"http","tag":"custom-http","listen":"127.0.0.1","listen_port":10809}
              ]
            }
        """.trimIndent()
        val ensured = json.parseToJsonElement(ConfigBuilder.ensureLoopbackProxies(customTagInbounds)).jsonObject
        assertEquals(2, ensured["inbounds"]!!.jsonArray.size)
    }
}
