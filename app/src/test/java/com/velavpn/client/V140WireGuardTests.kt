package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupManualNodeDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.diagnostics.DiagnosticReportSanitizer
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.core.subscription.NodeSharePayload
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.subscription.QrCodeCodec
import com.velavpn.client.core.subscription.WireGuardConfCodec
import com.velavpn.client.core.subscription.resolveSharePayload
import com.velavpn.client.core.vpn.AmneziaWgConfigBuilder
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.ServerListFilter
import com.velavpn.client.core.vpn.ServerPingTester
import com.velavpn.client.core.vpn.ServerProtocolFilter
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.core.vpn.XrayDelayClient
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.PingMode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V140WireGuardTests {

    private val privKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
    private val pubKey = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI="
    private val psk = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM="
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun validWgConf(): String = """
        [Interface]
        PrivateKey = $privKey
        Address = 10.10.0.2/32, fd00:10::2/128
        DNS = 1.1.1.1, 8.8.8.8
        MTU = 1380

        [Peer]
        PublicKey = $pubKey
        PresharedKey = $psk
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = wg.example.com:51820
        PersistentKeepalive = 25
    """.trimIndent()

    private fun validAwgConf(): String = """
        [Interface]
        PrivateKey = $privKey
        Address = 10.8.1.2/32
        DNS = 1.1.1.1
        MTU = 1360
        Jc = 4
        Jmin = 40
        Jmax = 70
        S1 = 15
        S2 = 25
        H1 = 123456789
        H2 = 223456789
        H3 = 323456789
        H4 = 3000000000

        [Peer]
        PublicKey = $pubKey
        PresharedKey = $psk
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = awg.example.com:51821
        PersistentKeepalive = 20
    """.trimIndent()

    @Test
    fun confImportValidatesLimitsBinaryAndRequiredFields() {
        val wgRes = WireGuardConfCodec.parseConfStrict(validWgConf(), "de-frankfurt.conf")
        assertTrue(wgRes.isSuccess)
        val wg = wgRes.getOrThrow().single()
        assertEquals("de-frankfurt", wg.name)
        assertEquals("WIREGUARD", wg.displayProtocol)
        assertFalse(wg.hasAmneziaWgParams)
        assertEquals(1380, wg.wgMtu)
        assertEquals(25, wg.wgKeepAlive)
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), wg.wgDns)

        val awgRes = WireGuardConfCodec.parseConfStrict(validAwgConf(), "amnezia-nl.conf")
        assertTrue(awgRes.isSuccess)
        val awg = awgRes.getOrThrow().single()
        assertEquals("amnezia-nl", awg.name)
        assertEquals("AWG", awg.displayProtocol)
        assertTrue(awg.hasAmneziaWgParams)
        assertEquals(4, awg.wgJc)
        assertEquals(15, awg.wgS1)
        assertEquals(25, awg.wgS2)
        assertEquals(123456789L, awg.wgH1)
        assertEquals(3000000000L, awg.wgH4)

        // > 64 KB rejected
        val oversized = validWgConf() + "\n# " + "a".repeat(WireGuardConfCodec.MAX_CONF_BYTES)
        assertTrue(WireGuardConfCodec.parseConfStrict(oversized, "big.conf").isFailure)
        assertTrue(WireGuardConfCodec.decodeConfBytes(ByteArray(WireGuardConfCodec.MAX_CONF_BYTES + 1) { 'a'.code.toByte() }).isFailure)

        // Binary rejected
        assertTrue(WireGuardConfCodec.decodeConfBytes(byteArrayOf(0, 1, 2, 3)).isFailure)

        // Missing PrivateKey rejected
        val noPriv = validWgConf().lines().filterNot { it.startsWith("PrivateKey") }.joinToString("\n")
        assertTrue(WireGuardConfCodec.parseConfStrict(noPriv).isFailure)

        // Missing Endpoint rejected
        val noEndpoint = validWgConf().lines().filterNot { it.startsWith("Endpoint") }.joinToString("\n")
        assertTrue(WireGuardConfCodec.parseConfStrict(noEndpoint).isFailure)

        // Missing PublicKey rejected
        val noPub = validWgConf().lines().filterNot { it.startsWith("PublicKey") }.joinToString("\n")
        assertTrue(WireGuardConfCodec.parseConfStrict(noPub).isFailure)
    }

    @Test
    fun exportConfRoundTripsThroughParserAndQrCodec() {
        val original = WireGuardConfCodec.parseConfStrict(validAwgConf(), "awg-home.conf").getOrThrow().single()
        val exported = WireGuardConfCodec.exportConf(original)
        assertTrue(exported.contains("[Interface]"))
        assertTrue(exported.contains("[Peer]"))
        assertTrue(exported.contains("Jc = 4"))
        assertTrue(exported.contains("H4 = 3000000000"))

        val reparsed = WireGuardConfCodec.parseConfStrict(exported).getOrThrow().single()
        assertEquals(original.uuidOrPassword, reparsed.uuidOrPassword)
        assertEquals(original.wgPublicKey, reparsed.wgPublicKey)
        assertEquals(original.wgPreSharedKey, reparsed.wgPreSharedKey)
        assertEquals(original.host, reparsed.host)
        assertEquals(original.port, reparsed.port)
        assertEquals(original.wgMtu, reparsed.wgMtu)
        assertEquals(original.wgKeepAlive, reparsed.wgKeepAlive)
        assertEquals(original.wgJc, reparsed.wgJc)
        assertEquals(original.wgS1, reparsed.wgS1)
        assertEquals(original.wgH4, reparsed.wgH4)

        val nodeEntity = ServerNodeEntity(
            id = 1L,
            subscriptionId = 1L,
            name = original.name,
            flagEmoji = original.flagEmoji,
            countryCode = original.countryCode,
            protocol = "AWG",
            host = original.host,
            port = original.port,
            outboundSpecJson = json.encodeToString(original),
            rawUri = "awg://$privKey@awg.example.com:51821?publickey=$pubKey",
        )
        val payload = resolveSharePayload(nodeEntity)
        assertTrue(payload is NodeSharePayload.Ready)
        val ready = payload as NodeSharePayload.Ready
        assertTrue(ready.isWireGuardConf)
        assertTrue(ready.containsPrivateKey)
        assertTrue(ready.uri.contains("[Interface]"))
        assertTrue(ready.uri.contains("[Peer]"))

        val matrix = QrCodeCodec.encodeToBitMatrix(ready.uri, 512).getOrThrow()
        val decoded = QrCodeCodec.decodeBitMatrix(matrix)
        assertEquals(ready.uri, decoded)
    }

    @Test
    fun deepLinkRecognizesAllWgAndAwgSchemesAndRawConf() {
        assertTrue(DeepLinkParser.parseInput("wg://$privKey@wg.example.com:51820?publickey=$pubKey") is ImportInput.DirectLinks)
        assertTrue(DeepLinkParser.parseInput("wireguard://$privKey@wg.example.com:51820?publickey=$pubKey") is ImportInput.DirectLinks)
        assertTrue(DeepLinkParser.parseInput("amneziawg://$privKey@wg.example.com:51821?publickey=$pubKey") is ImportInput.DirectLinks)
        assertTrue(DeepLinkParser.parseInput("awg://$privKey@wg.example.com:51821?publickey=$pubKey&jc=3") is ImportInput.DirectLinks)
        assertTrue(DeepLinkParser.parseInput(validWgConf()) is ImportInput.DirectLinks)

        val awgSpec = ProxyUriParser.parseUri("awg://$privKey@wg.example.com:51821?publickey=$pubKey&jc=3&jmin=10&jmax=50")
        assertNotNull(awgSpec)
        assertEquals("AWG", awgSpec!!.displayProtocol)
    }

    @Test
    fun serverListFilterSupportsWgAndAwgChips() {
        val wgNode = ServerNodeEntity(1, 1, "WG-DE", "🇩🇪", "DE", "WIREGUARD", "wg.example", 51820, "{}", "")
        val awgNode = ServerNodeEntity(2, 1, "AWG-NL", "🇳🇱", "NL", "AWG", "awg.example", 51821, "{}", "")
        val vlessNode = ServerNodeEntity(3, 1, "VLESS-FI", "🇫🇮", "FI", "VLESS", "vless.example", 443, "{}", "")
        val all = listOf(wgNode, awgNode, vlessNode)

        val counts = ServerListFilter.countByFilter(all, emptySet())
        assertEquals(1, counts[ServerProtocolFilter.WG])
        assertEquals(1, counts[ServerProtocolFilter.AWG])
        assertEquals(listOf(wgNode), ServerListFilter.filterAndSort(all, protocolFilter = ServerProtocolFilter.WG))
        assertEquals(listOf(awgNode), ServerListFilter.filterAndSort(all, protocolFilter = ServerProtocolFilter.AWG))
    }

    @Test
    fun sanitizerRedactsAllWireGuardKeysAndUris() {
        val raw = """
            wg://$privKey@wg.example.com:51820?publickey=$pubKey
            wireguard://$privKey@wg.example.com:51820?publickey=$pubKey
            awg://$privKey@awg.example.com:51821?publickey=$pubKey&jc=4
            PrivateKey = $privKey
            PresharedKey = $psk
            private_key=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
            preshared_key=fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210
            {"secretKey":"$privKey","pre_shared_key":"$psk","presharedKey":"$psk"}
            ok=true
        """.trimIndent()
        val clean = DiagnosticReportSanitizer.sanitize(raw)
        assertFalse(clean.contains(privKey))
        assertFalse(clean.contains(pubKey))
        assertFalse(clean.contains(psk))
        assertFalse(clean.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(clean.contains("fedcba9876543210fedcba9876543210"))
        assertTrue(clean.contains("private_key=<REDACTED>"))
        assertTrue(clean.contains("preshared_key=<REDACTED>"))
        assertTrue(clean.contains("wg://<REDACTED>"))
        assertTrue(clean.contains("wireguard://<REDACTED>"))
        assertTrue(clean.contains("awg://<REDACTED>"))
        assertTrue(clean.contains("ok=true"))
    }

    @Test
    fun amneziaWgConfigBuilderValidatesAndSerializesForNativeEngine() {
        val awgSpec = WireGuardConfCodec.parseConfStrict(validAwgConf(), "awg-native.conf").getOrThrow().single()
        val builtJson = AmneziaWgConfigBuilder.buildJson(awgSpec).getOrThrow()
        assertTrue(AmneziaWgConfigBuilder.isAmneziaWgJson(builtJson))
        val tunParams = AmneziaWgConfigBuilder.parseTunParams(builtJson)
        assertNotNull(tunParams)
        assertEquals(1360, tunParams!!.mtu)
        assertEquals(listOf("10.8.1.2/32"), tunParams.addresses)
        assertEquals(listOf("1.1.1.1"), tunParams.dns)

        val root = json.parseToJsonElement(builtJson).jsonObject
        assertEquals("awg.example.com:51821", root["endpoint"]!!.jsonPrimitive.content)
        assertEquals("4", root["jc"]!!.jsonPrimitive.content)
        assertEquals("40", root["jmin"]!!.jsonPrimitive.content)
        assertEquals("70", root["jmax"]!!.jsonPrimitive.content)
        assertEquals("15", root["s1"]!!.jsonPrimitive.content)
        assertEquals("25", root["s2"]!!.jsonPrimitive.content)
        assertEquals("3000000000", root["h4"]!!.jsonPrimitive.content)

        // Reject invalid AWG params without leaking secret keys
        val badSpecs = listOf(
            awgSpec.copy(wgJc = -1),
            awgSpec.copy(wgJmin = 80, wgJmax = 40),
            awgSpec.copy(wgJc = 2, wgJmin = 0, wgJmax = 0),
            awgSpec.copy(wgH1 = 123456789L, wgH2 = 123456789L),
            awgSpec.copy(wgH1 = 2L),
        )
        for (bad in badSpecs) {
            val res = AmneziaWgConfigBuilder.validate(bad)
            assertTrue("Expected failure for $bad", res.isFailure)
            assertFalse(res.exceptionOrNull()!!.message.orEmpty().contains(privKey))
            assertFalse(res.exceptionOrNull()!!.message.orEmpty().contains(psk))
        }
    }

    @Test
    fun pingTesterUsesXrayDelayForWgAndHandshakeProbeForAwg() = runTest {
        val recordedCalls = mutableListOf<Pair<String, String>>()
        val fakeClient = object : XrayDelayClient {
            override suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long {
                recordedCalls.add(configJson to testUrl)
                return if (testUrl == AmneziaWgConfigBuilder.PROBE_URL) 54L else 87L
            }
        }
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val fakeAssets = alloc.invoke(unsafe, XrayAssetManager::class.java) as XrayAssetManager
        val tester = ServerPingTester(xrayAssetManager = fakeAssets, delayClient = fakeClient)

        val wgSpec = WireGuardConfCodec.parseConfStrict(validWgConf()).getOrThrow().single()
        assertTrue(ServerPingTester.isStatelessPingSupported(wgSpec))
        // Even with PingMode.TCP, WG MUST use BoundXrayDelayClient (:xray measureDelay), not TCP ping!
        val wgDelay = tester.measureNodeDelayMs(wgSpec, PingMode.TCP)
        assertEquals(87, wgDelay)
        assertEquals(1, recordedCalls.size)
        assertTrue(
            recordedCalls[0].first.contains("\"protocol\": \"wireguard\"") ||
                recordedCalls[0].first.contains("\"protocol\":\"wireguard\""),
        )

        val awgSpec = WireGuardConfCodec.parseConfStrict(validAwgConf()).getOrThrow().single()
        assertTrue(ServerPingTester.isStatelessPingSupported(awgSpec))
        val awgDelay = tester.measureNodeDelayMs(awgSpec, PingMode.URL_TEST)
        assertEquals(54, awgDelay)
        assertEquals(2, recordedCalls.size)
        assertEquals(AmneziaWgConfigBuilder.PROBE_URL, recordedCalls[1].second)
        assertTrue(AmneziaWgConfigBuilder.isAmneziaWgJson(recordedCalls[1].first))
    }

    @Test
    fun singBoxChainConfigPlacesWireGuardInEndpoints() {
        val wgEntry = WireGuardConfCodec.parseConfStrict(validWgConf()).getOrThrow().single()
        val vlessExit = ProxyUriParser.parseUri("vless://11111111-1111-1111-1111-111111111111@exit.example.com:443?security=tls&sni=exit.example.com#Exit")!!
        val sbJson = ConfigBuilder.buildSingBoxChainConfigJson(wgEntry, vlessExit, BuildConfigOptions())
        val root = json.parseToJsonElement(sbJson).jsonObject
        val eps = root["endpoints"]!!.jsonArray
        assertEquals(1, eps.size)
        assertEquals("entry-proxy", eps[0].jsonObject["tag"]!!.jsonPrimitive.content)
        assertEquals("wireguard", eps[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(root["outbounds"]!!.jsonArray.all { it.jsonObject["type"]!!.jsonPrimitive.content != "wireguard" })
    }

    @Test
    fun backupRoundTripAndLegacyCompatibility() {
        val awgSpec = WireGuardConfCodec.parseConfStrict(validAwgConf(), "awg-backup.conf").getOrThrow().single()
        val dto = VelaBackupDto(
            schemaVersion = 1,
            appName = "Vela",
            manualNodes = listOf(
                BackupManualNodeDto(
                    groupTitle = "WireGuard / AWG",
                    name = awgSpec.name,
                    flagEmoji = awgSpec.flagEmoji,
                    countryCode = awgSpec.countryCode,
                    protocol = "AWG",
                    host = awgSpec.host,
                    port = awgSpec.port,
                    outboundSpecJson = json.encodeToString(awgSpec),
                    rawUri = WireGuardConfCodec.exportConf(awgSpec),
                ),
            ),
        )
        val encoded = BackupCodec.encodeBackup(dto, json)
        val decoded = BackupCodec.decodeBackup(encoded, json).getOrThrow()
        assertEquals(1, decoded.manualNodes.size)
        val restoredSpec = json.decodeFromString(ProxyOutboundSpec.serializer(), decoded.manualNodes[0].outboundSpecJson)
        assertEquals(ProxyProtocol.WIREGUARD, restoredSpec.protocol)
        assertEquals(awgSpec.wgJc, restoredSpec.wgJc)
        assertEquals(awgSpec.wgH4, restoredSpec.wgH4)
        assertEquals(awgSpec.wgPreSharedKey, restoredSpec.wgPreSharedKey)

        // Legacy v1.0.x–v1.3.0 backup JSON without WG fields or newer tunnelSettings fields
        val legacyBackupJson = """
            {
              "schemaVersion": 1,
              "appName": "Vela",
              "manualNodes": [
                {
                  "name": "Old VLESS",
                  "protocol": "VLESS",
                  "host": "old.example.com",
                  "port": 443,
                  "outboundSpecJson": "{\"protocol\":\"VLESS\",\"name\":\"Old VLESS\",\"host\":\"old.example.com\",\"port\":443,\"uuidOrPassword\":\"11111111-1111-1111-1111-111111111111\"}"
                }
              ]
            }
        """.trimIndent()
        val legacyDecoded = BackupCodec.decodeBackup(legacyBackupJson, json).getOrThrow()
        assertEquals(1, legacyDecoded.manualNodes.size)
        val legacySpec = json.decodeFromString(ProxyOutboundSpec.serializer(), legacyDecoded.manualNodes[0].outboundSpecJson)
        assertEquals(ProxyProtocol.VLESS, legacySpec.protocol)
        assertFalse(legacySpec.hasAmneziaWgParams)
    }
}
