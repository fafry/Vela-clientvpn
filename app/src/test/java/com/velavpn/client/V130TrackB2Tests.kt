package com.velavpn.client

import com.velavpn.client.core.diagnostics.DiagnosticReportSanitizer
import com.velavpn.client.core.subscription.DeepLinkParser
import com.velavpn.client.core.subscription.ImportInput
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.ProxyUriParser
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.CoreSelector
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.CoreType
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

class V130TrackB2Tests {

    private val privKey = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
    private val pubKey = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI="
    private val psk = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM="

    @Test
    fun parseWireGuardUriAndGenerateXrayAndSingBoxConfigs() {
        val uri = "wg://$privKey@wg.example.com:51820?publickey=$pubKey&presharedkey=$psk&address=10.0.0.2/32,fd00::2/128&allowedips=0.0.0.0/0,::/0&mtu=1280&keepalive=25&reserved=1,2,3#WG-Test"
        assertTrue(DeepLinkParser.parseInput(uri) is ImportInput.DirectLinks)

        val spec = ProxyUriParser.parseUri(uri)
        assertNotNull("wg:// URI must parse", spec)
        spec!!
        assertEquals(ProxyProtocol.WIREGUARD, spec.protocol)
        assertEquals("WIREGUARD", spec.displayProtocol)
        assertFalse(spec.hasAmneziaWgParams)
        assertEquals(privKey, spec.uuidOrPassword)
        assertEquals(pubKey, spec.wgPublicKey)
        assertEquals(psk, spec.wgPreSharedKey)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), spec.wgAddress)
        assertEquals(1280, spec.wgMtu)
        assertEquals(25, spec.wgKeepAlive)
        assertEquals(listOf(1, 2, 3), spec.wgReserved)

        // Core selection supports both Xray (default) and sing-box
        assertEquals(CoreType.XRAY, CoreSelector.selectCore(spec, CoreStrategy.AUTO).core)
        assertEquals(CoreType.SING_BOX, CoreSelector.selectCore(spec, CoreStrategy.PREFER_SINGBOX).core)

        // Mux is disabled for WireGuard in both builders
        assertFalse(XrayConfigBuilder.isMuxSupported(spec))
        assertFalse(ConfigBuilder.isMuxSupported(spec))

        // Xray JSON: native wireguard, noKernelTun=true, NO streamSettings, NO mux
        val xrayJson = XrayConfigBuilder.buildXrayConfigJson(spec, XrayBuildOptions(muxEnabled = true))
        val xrayRoot = Json.parseToJsonElement(xrayJson).jsonObject
        val xOut = xrayRoot["outbounds"]!!.jsonArray[0].jsonObject
        assertEquals("wireguard", xOut["protocol"]!!.jsonPrimitive.content)
        assertNull("WireGuard outbound must not have streamSettings", xOut["streamSettings"])
        assertNull("WireGuard outbound must not have mux", xOut["mux"])
        val xSet = xOut["settings"]!!.jsonObject
        assertTrue(xSet["noKernelTun"]!!.jsonPrimitive.boolean)
        assertEquals(1280, xSet["mtu"]!!.jsonPrimitive.int)
        assertEquals(privKey, xSet["secretKey"]!!.jsonPrimitive.content)
        assertEquals(pubKey, xSet["peers"]!!.jsonArray[0].jsonObject["publicKey"]!!.jsonPrimitive.content)
        assertEquals(psk, xSet["peers"]!!.jsonArray[0].jsonObject["preSharedKey"]!!.jsonPrimitive.content)
        assertEquals("wg.example.com:51820", xSet["peers"]!!.jsonArray[0].jsonObject["endpoint"]!!.jsonPrimitive.content)

        // sing-box JSON: WireGuard endpoint (sing-box 1.11+), NO legacy outbound, NO multiplex
        val sbJson = ConfigBuilder.buildSingBoxConfigJson(spec, BuildConfigOptions(muxEnabled = true))
        val sbRoot = Json.parseToJsonElement(sbJson).jsonObject
        assertTrue(sbRoot["outbounds"]!!.jsonArray.all { it.jsonObject["type"]!!.jsonPrimitive.content != "wireguard" })
        val sEp = sbRoot["endpoints"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tag"]?.jsonPrimitive?.content == "proxy-out" }
        assertEquals("wireguard", sEp["type"]!!.jsonPrimitive.content)
        assertNull("WireGuard endpoint must not have multiplex", sEp["multiplex"])
        assertEquals(privKey, sEp["private_key"]!!.jsonPrimitive.content)
        assertEquals(1280, sEp["mtu"]!!.jsonPrimitive.int)
        val sPeer = sEp["peers"]!!.jsonArray[0].jsonObject
        assertEquals("wg.example.com", sPeer["address"]!!.jsonPrimitive.content)
        assertEquals(51820, sPeer["port"]!!.jsonPrimitive.int)
        assertEquals(pubKey, sPeer["public_key"]!!.jsonPrimitive.content)
        assertEquals(psk, sPeer["pre_shared_key"]!!.jsonPrimitive.content)
        assertEquals(25, sPeer["persistent_keepalive_interval"]!!.jsonPrimitive.int)
    }

    @Test
    fun parseAmneziaWgConfPreservesObfuscationParamsAndRejectsInvalidInput() {
        val conf = """
            [Interface]
            PrivateKey = $privKey
            Address = 10.8.1.2/32, fd00:8::2/128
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
            Endpoint = 1.2.3.4:51821
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 20
        """.trimIndent()

        assertTrue(ProxyUriParser.hasWireGuardConfBlock(conf))
        assertTrue(DeepLinkParser.parseInput(conf) is ImportInput.DirectLinks)
        assertEquals("wireguard-conf", ProxyUriParser.detectBodyFormat(conf))

        val parsed = ProxyUriParser.parseWireGuardConf(conf)
        assertEquals(1, parsed.size)
        val awg = parsed.single()
        assertEquals(ProxyProtocol.WIREGUARD, awg.protocol)
        assertEquals("AWG", awg.displayProtocol)
        assertTrue(awg.hasAmneziaWgParams)
        assertEquals(4, awg.wgJc)
        assertEquals(40, awg.wgJmin)
        assertEquals(70, awg.wgJmax)
        assertEquals(15, awg.wgS1)
        assertEquals(25, awg.wgS2)
        assertEquals(123456789L, awg.wgH1)
        assertEquals(3000000000L, awg.wgH4)

        // Invalid key / MTU / Jmin > Jmax must be rejected
        assertNull(ProxyUriParser.parseUri("wg://not_a_key@wg.example.com:51820?publickey=$pubKey"))
        assertNull(ProxyUriParser.parseUri("wg://$privKey@wg.example.com:51820?publickey=$pubKey&mtu=200"))
        assertNull(ProxyUriParser.parseUri("wg://$privKey@wg.example.com:51820?publickey=$pubKey&jmin=80&jmax=40"))
    }

    @Test
    fun diagnosticSanitizerRedactsWireGuardUrisAndKeys() {
        val raw = """
            Import: wg://$privKey@wg.example.com:51820?publickey=$pubKey&presharedkey=$psk#Node
            AWG: amneziawg://$privKey@1.2.3.4:51821?publickey=$pubKey
            PrivateKey = $privKey
            PresharedKey = $psk
            PublicKey = $pubKey
            Status: OK
        """.trimIndent()
        val clean = DiagnosticReportSanitizer.sanitize(raw)
        assertFalse(clean.contains(privKey))
        assertFalse(clean.contains(pubKey))
        assertFalse(clean.contains(psk))
        assertTrue(clean.contains("wg://<REDACTED>"))
        assertTrue(clean.contains("amneziawg://<REDACTED>"))
        assertTrue(clean.contains("Status: OK"))
    }
}
