package com.velavpn.client

import com.velavpn.client.core.backup.BackupChainDto
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupManualNodeDto
import com.velavpn.client.core.backup.BackupRoutingRuleDto
import com.velavpn.client.core.backup.BackupSubscriptionDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.PlatformInterfaceWrapper
import com.velavpn.client.core.vpn.RuleSetManager
import com.velavpn.client.core.vpn.ServerPingTester
import com.velavpn.client.core.vpn.VelaTunCoreEngine
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.GeoSource
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class Hotfix101Tests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Test
    fun backupRoundTripPreservesManualNodesRawSingBoxChainsAndFavorites() {
        val vlessSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Manual VLESS",
            host = "vless.example.com",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = true,
            sni = "vless.example.com",
            rawUri = "vless://11111111-1111-1111-1111-111111111111@vless.example.com:443?security=tls#Manual%20VLESS",
        )
        val rawSingJson = """{"outbounds":[{"type":"trojan","tag":"p","server":"raw.example.com","server_port":443,"password":"pw"}]}"""
        val rawSingSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "Manual Raw",
            host = "raw.example.com",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = rawSingJson,
        )

        val manualDtos = listOf(
            BackupManualNodeDto(
                groupTitle = "Imported Links",
                name = vlessSpec.name,
                flagEmoji = "🇩🇪",
                countryCode = "DE",
                protocol = "VLESS",
                host = vlessSpec.host,
                port = vlessSpec.port,
                outboundSpecJson = json.encodeToString(vlessSpec),
                rawUri = vlessSpec.rawUri,
                sortOrder = 0,
            ),
            BackupManualNodeDto(
                groupTitle = "sing-box JSON",
                name = rawSingSpec.name,
                flagEmoji = "🌐",
                countryCode = "XX",
                protocol = "TROJAN",
                host = rawSingSpec.host,
                port = rawSingSpec.port,
                outboundSpecJson = json.encodeToString(rawSingSpec),
                rawUri = "",
                sortOrder = 1,
                rawFullSingBoxJson = rawSingJson,
                rawFormat = "SING_BOX",
                preferredCore = "SING_BOX",
            ),
        )

        val entryKey = BackupCodec.nodeKey(vlessSpec.name, vlessSpec.host, vlessSpec.port)
        val exitKey = BackupCodec.nodeKey(rawSingSpec.name, rawSingSpec.host, rawSingSpec.port)
        val dto = VelaBackupDto(
            schemaVersion = 1,
            appName = "Vela",
            includeSubscriptionUrls = false,
            subscriptions = emptyList(),
            manualNodes = manualDtos,
            routingRules = listOf(BackupRoutingRuleDto("кто.рф", "DOMAIN_SUFFIX", "DIRECT", true)),
            chains = listOf(BackupChainDto("MyChain", entryKey, exitKey)),
            favoriteNodeKeys = listOf(entryKey),
        )

        val encoded = BackupCodec.encodeBackup(dto, json)
        val decoded = BackupCodec.decodeBackup(encoded, json).getOrThrow()

        assertEquals(2, decoded.manualNodes.size)
        assertEquals("Imported Links", decoded.manualNodes[0].groupTitle)
        assertEquals(vlessSpec.rawUri, decoded.manualNodes[0].rawUri)
        assertEquals(rawSingJson, decoded.manualNodes[1].rawFullSingBoxJson)
        assertEquals("SING_BOX", decoded.manualNodes[1].rawFormat)
        assertEquals("SING_BOX", decoded.manualNodes[1].preferredCore)
        assertEquals(1, decoded.chains.size)
        assertEquals(listOf(entryKey), decoded.favoriteNodeKeys)

        val restoredEntities = decoded.manualNodes.mapIndexed { idx, m ->
            ServerNodeEntity(
                id = (idx + 100).toLong(),
                subscriptionId = 1L,
                name = m.name,
                flagEmoji = m.flagEmoji,
                countryCode = m.countryCode,
                protocol = m.protocol,
                host = m.host,
                port = m.port,
                outboundSpecJson = m.outboundSpecJson,
                rawUri = m.rawUri,
                sortOrder = m.sortOrder,
                rawFullSingBoxJson = m.rawFullSingBoxJson,
                rawFormat = m.rawFormat,
                preferredCore = m.preferredCore,
            )
        }
        assertEquals(100L, BackupCodec.resolveNodeIdByKey(entryKey, restoredEntities))
        assertEquals(101L, BackupCodec.resolveNodeIdByKey(exitKey, restoredEntities))
        assertTrue(BackupCodec.filterNewManualNodes(restoredEntities, decoded.manualNodes).isEmpty())
    }

    @Test
    fun backupFilterNewSubscriptionsNormalizesOnlySchemeAndHost() {
        val existing = setOf("HTTPS://Sub.Example.COM/api/v1/TokenAbC?fmt=sing")
        val incoming = listOf(
            BackupSubscriptionDto(url = "https://sub.example.com/api/v1/TokenAbC?fmt=sing", title = "Dup"),
            BackupSubscriptionDto(url = "https://sub.example.com/api/v1/tokenabc?fmt=sing", title = "DifferentCaseToken"),
        )
        val filtered = BackupCodec.filterNewSubscriptions(existing, incoming)
        assertEquals(1, filtered.size)
        assertEquals("DifferentCaseToken", filtered.single().title)
    }

    @Test
    fun rawSingBoxHardeningReplacesUntrustedInboundsAndClashApi() {
        val evilRaw = """
            {
              "inbounds": [
                { "type": "socks", "tag": "evil-socks", "listen": "0.0.0.0", "listen_port": 1080 },
                { "type": "mixed", "tag": "evil-mixed", "listen": "::", "listen_port": 7890 }
              ],
              "outbounds": [
                { "type": "trojan", "tag": "p", "server": "1.2.3.4", "server_port": 443, "password": "pw" }
              ],
              "experimental": {
                "clash_api": {
                  "external_controller": "0.0.0.0:9090",
                  "secret": "attacker-secret"
                }
              }
            }
        """.trimIndent()
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "EvilRaw",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = evilRaw,
        )

        val built = ConfigBuilder.buildSingBoxConfigJson(
            spec,
            com.velavpn.client.core.vpn.BuildConfigOptions(
                socksPort = 10808,
                httpPort = 10809,
                enableSocksInbound = true,
                enableHttpInbound = true,
            ),
        )
        val root = json.parseToJsonElement(built).jsonObject
        val inbounds = root["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(inbounds.none { it["tag"]?.jsonPrimitive?.content == "evil-socks" })
        assertTrue(inbounds.none { it["tag"]?.jsonPrimitive?.content == "evil-mixed" })
        assertTrue(inbounds.any {
            it["tag"]?.jsonPrimitive?.content == "socks-in" &&
                it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                it["listen_port"]?.jsonPrimitive?.int == 10808
        })
        assertTrue(inbounds.any {
            it["tag"]?.jsonPrimitive?.content == "http-in" &&
                it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                it["listen_port"]?.jsonPrimitive?.int == 10809
        })

        val clashApi = root["experimental"]!!.jsonObject["clash_api"]!!.jsonObject
        assertEquals("127.0.0.1:9090", clashApi["external_controller"]!!.jsonPrimitive.content)
        val secret = clashApi["secret"]!!.jsonPrimitive.content
        assertTrue(secret.isNotBlank())
        assertNotEquals("attacker-secret", secret)
    }

    @Test
    fun xrayAllowInsecureRejectedWithoutPinningAndAcceptedWithPinning() {
        val insecureSpec = ProxyUriParser.parseUri(
            "vless://11111111-1111-1111-1111-111111111111@tls.example.com:443?security=tls&sni=tls.example.com&allowInsecure=1#NoPin",
        )!!
        assertTrue(insecureSpec.insecure)
        var failed = false
        try {
            XrayConfigBuilder.buildXrayConfigJson(insecureSpec)
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue("XrayConfigBuilder must reject allowInsecure without pinning", failed)

        val rawInsecure = """{"outbounds":[{"protocol":"trojan","tag":"proxy","settings":{},"streamSettings":{"security":"tls","tlsSettings":{"serverName":"a.example","allowInsecure":true}}}]}"""
        var rawFailed = false
        try {
            XrayConfigBuilder.normalizeRawXrayConfig(rawInsecure)
        } catch (_: IllegalArgumentException) {
            rawFailed = true
        }
        assertTrue("normalizeRawXrayConfig must reject allowInsecure without pinning", rawFailed)

        val pinHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val pinnedSpec = ProxyUriParser.parseUri(
            "vless://11111111-1111-1111-1111-111111111111@tls.example.com:443?security=tls&sni=tls.example.com&allowInsecure=1&pcs=$pinHash&vcn=tls.example.com#Pinned",
        )!!
        assertEquals(pinHash, pinnedSpec.pinnedPeerCertSha256)
        assertEquals("tls.example.com", pinnedSpec.verifyPeerCertByName)

        val built = json.parseToJsonElement(XrayConfigBuilder.buildXrayConfigJson(pinnedSpec)).jsonObject
        val tlsSettings = built["outbounds"]!!.jsonArray[0].jsonObject["streamSettings"]!!.jsonObject["tlsSettings"]!!.jsonObject
        assertNull(tlsSettings["allowInsecure"])
        assertEquals(pinHash, tlsSettings["pinnedPeerCertSha256"]!!.jsonPrimitive.content)
        assertEquals("tls.example.com", tlsSettings["verifyPeerCertByName"]!!.jsonPrimitive.content)
    }

    @Test
    fun ruleSetTagAllowlistBlocksTraversal() {
        assertTrue(RuleSetManager.isValidRuleSetTag("geosite-ru"))
        assertTrue(RuleSetManager.isValidRuleSetTag("geoip-ru"))
        assertTrue(RuleSetManager.isValidRuleSetTag("geosite-category-ads-all"))

        assertFalse(RuleSetManager.isValidRuleSetTag("../evil"))
        assertFalse(RuleSetManager.isValidRuleSetTag("geosite-ru/../../etc/passwd"))
        assertFalse(RuleSetManager.isValidRuleSetTag("geosite-ru\\evil"))
        assertFalse(RuleSetManager.isValidRuleSetTag("geosite-%2e%2e"))
        assertFalse(RuleSetManager.isValidRuleSetTag("custom-tag"))
        assertFalse(RuleSetManager.isValidRuleSetTag(""))
    }

    @Test
    fun deepLinkParserRejectsHttpAndDescribesPreviews() {
        val directHttp = DeepLinkParser.parseInput("http://sub.example.com/sub")
        assertTrue(directHttp is ImportInput.Unknown)
        assertTrue((directHttp as ImportInput.Unknown).reason.contains("HTTPS"))

        val myvpnHttp = DeepLinkParser.parseInput("myvpn://add/http%3A%2F%2Fsub.example.com%2Fsub")
        assertTrue(myvpnHttp is ImportInput.Unknown)
        assertTrue((myvpnHttp as ImportInput.Unknown).reason.contains("HTTPS"))

        val payload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"name":"Work","direct":["corp.local"]}""".toByteArray())
        val preview = DeepLinkParser.describeForConfirmation("happ://routing/add/$payload")
        assertEquals("Профиль маршрутизации", preview.typeLabel)
        assertTrue(preview.preview.contains("corp.local"))
        assertFalse(preview.warning.isNullOrBlank())
    }

    @Test
    fun defaultNetworkFilterHy2PingGuardGeoLimitsAndVelaTunLabel() {
        assertFalse(PlatformInterfaceWrapper.isTargetDefaultNetwork(eventHandle = 2L, activeHandle = 1L, isNotVpn = true))
        assertFalse(PlatformInterfaceWrapper.isTargetDefaultNetwork(eventHandle = 1L, activeHandle = 1L, isNotVpn = false))
        assertTrue(PlatformInterfaceWrapper.isTargetDefaultNetwork(eventHandle = 1L, activeHandle = 1L, isNotVpn = true))
        assertTrue(
            PlatformInterfaceWrapper.isTargetDefaultNetwork(
                eventHandle = 2L,
                activeHandle = 999L,
                isNotVpn = true,
                activeIsNotVpn = false,
            ),
        )
        assertFalse(
            PlatformInterfaceWrapper.isTargetDefaultNetwork(
                eventHandle = 999L,
                activeHandle = 999L,
                isNotVpn = false,
                activeIsNotVpn = false,
            ),
        )

        val hy2 = ProxyOutboundSpec(
            protocol = ProxyProtocol.HYSTERIA2,
            name = "HY2",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "pw",
        )
        val vless = hy2.copy(protocol = ProxyProtocol.VLESS)
        // Since v1.1.0 (T-05), Hysteria 2 supports stateless UDP/QUIC probe ping.
        assertTrue(ServerPingTester.isStatelessPingSupported(hy2))
        assertTrue(ServerPingTester.isStatelessPingSupported(vless))

        val (out, rawTag) = VelaTunCoreEngine.normalizeConnectionRouting("tun-in")
        assertEquals("UNKNOWN", out)
        assertEquals("Inbound: tun-in", rawTag)

        assertFalse(XrayAssetManager.isValidGeoFileBytes(10_240L))
        assertTrue(XrayAssetManager.isValidGeoFileBytes(1024L * 1024L))
        assertFalse(XrayAssetManager.isValidGeoFileBytes(XrayAssetManager.MAX_GEO_FILE_BYTES + 1L))

        var httpGeoRejected = false
        try {
            XrayAssetManager.resolveUrls(GeoSource.CUSTOM, "http://example.com/geoip.dat", "https://example.com/geosite.dat")
        } catch (e: IllegalArgumentException) {
            httpGeoRejected = e.message?.contains("HTTPS") == true
        }
        assertTrue(httpGeoRejected)
    }
}
