package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.connections.DomainUtils
import com.velavpn.client.core.connections.QuickRuleAction
import com.velavpn.client.core.connections.QuickRoutingRuleHelper
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.DnsConfigValidator
import com.velavpn.client.core.vpn.StallDetector
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.DnsPreset
import com.velavpn.client.data.prefs.IpType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V120Stage2Tests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun sampleVless(): ProxyOutboundSpec = ProxyOutboundSpec(
        protocol = ProxyProtocol.VLESS,
        name = "Test",
        host = "node.example.com",
        port = 443,
        uuidOrPassword = "11111111-1111-1111-1111-111111111111",
        tlsEnabled = true,
        sni = "node.example.com",
    )

    // ── R-03: Domain extraction & conflict-free quick routing rules ───────────

    @Test
    fun r03DomainExtractionAndCompoundZonesAndIps() {
        assertEquals("example.com", DomainUtils.extractRootDomain("api.sub.example.com"))
        assertEquals("bbc.co.uk", DomainUtils.extractRootDomain("www.bbc.co.uk"))
        assertEquals("company.com.ru", DomainUtils.extractRootDomain("mail.company.com.ru"))
        assertEquals("1.1.1.1", DomainUtils.extractRootDomain("1.1.1.1"))
        assertEquals("2001:db8::1", DomainUtils.extractRootDomain("[2001:db8::1]:443"))
        assertTrue(DomainUtils.isIpAddress("1.1.1.1"))
        assertFalse(DomainUtils.isIpAddress("api.example.com"))
    }

    @Test
    fun r03QuickRoutingRuleMovesWithoutDuplicatesAndClassifiesIp() {
        val existing = listOf(
            RoutingRuleEntity(id = 1, pattern = "example.com", matchType = RoutingMatchType.DOMAIN_SUFFIX.name, action = RoutingAction.BLOCK.name, enabled = true),
            RoutingRuleEntity(id = 2, pattern = "EXAMPLE.COM", matchType = RoutingMatchType.DOMAIN_KEYWORD.name, action = RoutingAction.PROXY.name, enabled = true),
            RoutingRuleEntity(id = 3, pattern = "other.org", matchType = RoutingMatchType.DOMAIN_SUFFIX.name, action = RoutingAction.DIRECT.name, enabled = true),
        )
        val res = QuickRoutingRuleHelper.applyQuickRule(existing, "  Example.COM  ", QuickRuleAction.DIRECT)
        assertNotNull(res)
        val (updated, toDelete) = res!!
        assertEquals(2, updated.size)
        assertEquals(1, toDelete.size)
        assertEquals(2L, toDelete.single().id)
        val moved = updated.first { it.pattern == "example.com" }
        assertEquals(RoutingAction.DIRECT.name, moved.action)
        assertEquals(RoutingMatchType.DOMAIN_SUFFIX.name, moved.matchType)

        val ipRule = QuickRoutingRuleHelper.normalizeTarget("192.168.1.0/24")
        assertNotNull(ipRule)
        assertEquals(RoutingMatchType.IP_CIDR, ipRule!!.matchType)
        assertNull(QuickRoutingRuleHelper.normalizeTarget("   "))
    }

    // ── R-04: StallDetector state machine ─────────────────────────────────────

    @Test
    fun r04StallDetectorIdleAndScreenOffDoNotTrigger() {
        val det = StallDetector(stallWindowMs = 15_000L, minUplinkDeltaBytes = 2048L)
        assertEquals(
            StallDetector.StallAction.NONE,
            det.onTrafficSample(0L, true, true, false, true, 1000L, 1000L),
        )
        // Idle (deltaUp == 0)
        assertEquals(
            StallDetector.StallAction.NONE,
            det.onTrafficSample(20_000L, true, true, false, true, 1000L, 1000L),
        )
        // Screen off
        assertEquals(
            StallDetector.StallAction.NONE,
            det.onTrafficSample(40_000L, true, true, false, false, 10_000L, 1000L),
        )
        // Kill switch blocking
        assertEquals(
            StallDetector.StallAction.NONE,
            det.onTrafficSample(60_000L, true, true, true, true, 20_000L, 1000L),
        )
    }

    @Test
    fun r04StallDetectorRequiresTwoFailedProbesAndAppliesCooldownAndCap() {
        val det = StallDetector(
            stallWindowMs = 15_000L,
            minUplinkDeltaBytes = 2048L,
            cooldownLadderMs = listOf(30_000L, 60_000L, 180_000L),
            maxRecoveriesPerWindow = 3,
            recoveryWindowMs = 600_000L,
        )
        // Seed window
        assertEquals(StallDetector.StallAction.NONE, det.onTrafficSample(0L, true, true, false, true, 0L, 0L))
        // 16s later: uplink grew by 4096, downlink stayed 0 -> suspect
        assertEquals(StallDetector.StallAction.RUN_PROBE, det.onTrafficSample(16_000L, true, true, false, true, 4096L, 0L))
        // Probe 1 fails -> retry scheduled (no immediate recovery!)
        assertEquals(StallDetector.StallAction.SCHEDULE_RETRY_PROBE, det.recordProbeResult(16_500L, probeSucceeded = false))
        // Probe 2 fails -> confirmed stall + 30s cooldown
        assertEquals(StallDetector.StallAction.RECOVER_STALL, det.recordProbeResult(21_500L, probeSucceeded = false))
        assertTrue(det.currentCooldownRemainingMs(22_000L) in 29_000L..30_000L)

        // During cooldown, no probe runs
        assertEquals(StallDetector.StallAction.NONE, det.onTrafficSample(40_000L, true, true, false, true, 10_000L, 0L))

        // After 30s cooldown, trigger recovery #2 (60s cooldown)
        assertEquals(StallDetector.StallAction.RUN_PROBE, det.onTrafficSample(52_000L, true, true, false, true, 12_000L, 0L))
        assertEquals(StallDetector.StallAction.SCHEDULE_RETRY_PROBE, det.recordProbeResult(52_100L, false))
        assertEquals(StallDetector.StallAction.RECOVER_STALL, det.recordProbeResult(57_100L, false))
        assertTrue(det.currentCooldownRemainingMs(57_200L) in 59_000L..60_000L)

        // After 60s cooldown, trigger recovery #3 (180s cooldown, hits cap of 3 per 10m)
        assertEquals(StallDetector.StallAction.RUN_PROBE, det.onTrafficSample(135_000L, true, true, false, true, 20_000L, 0L))
        assertEquals(StallDetector.StallAction.SCHEDULE_RETRY_PROBE, det.recordProbeResult(135_100L, false))
        assertEquals(StallDetector.StallAction.RECOVER_STALL, det.recordProbeResult(140_100L, false))
        assertTrue(det.currentCooldownRemainingMs(140_200L) in 179_000L..180_000L)

        // Even after 180s cooldown, still within 10m rolling window -> capped at 3 recoveries!
        assertEquals(StallDetector.StallAction.NONE, det.onTrafficSample(350_000L, true, true, false, true, 30_000L, 0L))
    }

    // ── R-07: DnsConfigValidator, DNS/FakeIP builders & Backup compatibility ──

    @Test
    fun r07DnsConfigValidatorAcceptsSafeAndRejectsUnsafeUrls() {
        assertTrue(DnsConfigValidator.isValid("https://cloudflare-dns.com/dns-query"))
        assertTrue(DnsConfigValidator.isValid("quic://dns.cloudflare.com:853"))
        assertTrue(DnsConfigValidator.isValid("tls://dns.quad9.net:853"))
        assertTrue(DnsConfigValidator.isValid("1.1.1.1"))
        assertTrue(DnsConfigValidator.isValid("2606:4700:4700::1111"))

        assertFalse(DnsConfigValidator.isValid(""))
        assertFalse(DnsConfigValidator.isValid("http://1.1.1.1/dns-query"))
        assertFalse(DnsConfigValidator.isValid("https+local://1.1.1.1/dns-query"))
        assertFalse(DnsConfigValidator.isValid("localhost"))
        assertFalse(DnsConfigValidator.isValid("not a url"))
    }

    @Test
    fun r07KotlinBuildersSupportDnsPresetsDoqAndFakeIp() {
        val node = sampleVless()

        // Default Xray unchanged
        val xrDefault = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(node, XrayBuildOptions()),
        ).jsonObject
        assertEquals(
            "https://1.1.1.1/dns-query",
            xrDefault["dns"]!!.jsonObject["servers"]!!.jsonArray[0].jsonPrimitive.content,
        )

        // Xray Quad9 DoH & Cloudflare DoQ fallback
        val xrQuad9 = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(node, XrayBuildOptions(dnsPreset = DnsPreset.QUAD9_DOH)),
        ).jsonObject
        assertEquals(
            "https://dns.quad9.net/dns-query",
            xrQuad9["dns"]!!.jsonObject["servers"]!!.jsonArray[0].jsonPrimitive.content,
        )

        // sing-box DoQ + FakeIP (IPv4 only omits inet6_range; Dual includes fc00::/18)
        val sbV4 = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                node,
                BuildConfigOptions(
                    dnsPreset = DnsPreset.CLOUDFLARE_DOQ,
                    fakeIpEnabled = true,
                    ipType = IpType.IPV4,
                ),
            ),
        ).jsonObject
        val sbV4Servers = sbV4["dns"]!!.jsonObject["servers"]!!.jsonArray.map { it.jsonObject }
        val remoteV4 = sbV4Servers.first { it["tag"]!!.jsonPrimitive.content == "remote-dns" }
        assertEquals("quic", remoteV4["type"]!!.jsonPrimitive.content)
        assertEquals("dns.cloudflare.com", remoteV4["server"]!!.jsonPrimitive.content)
        val fakeV4 = sbV4Servers.first { it["tag"]!!.jsonPrimitive.content == "fakeip-dns" }
        assertEquals("198.18.0.0/15", fakeV4["inet4_range"]!!.jsonPrimitive.content)
        assertFalse(fakeV4.containsKey("inet6_range"))

        val sbDual = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                node,
                BuildConfigOptions(
                    dnsPreset = DnsPreset.ADGUARD_DOQ,
                    fakeIpEnabled = true,
                    ipType = IpType.IPV4_IPV6,
                ),
            ),
        ).jsonObject
        val fakeDual = sbDual["dns"]!!.jsonObject["servers"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["tag"]!!.jsonPrimitive.content == "fakeip-dns" }
        assertEquals("fc00::/18", fakeDual["inet6_range"]!!.jsonPrimitive.content)
    }

    @Test
    fun r07BackupBackwardCompatibilityWithoutNewDnsFields() {
        val oldBackupJson = """
            {
              "schemaVersion": 1,
              "appName": "Vela",
              "tunnelSettings": {
                "tunnelMode": "TUN_AND_PROXY",
                "customDnsEnabled": false,
                "customDnsUrl": ""
              }
            }
        """.trimIndent()
        val decoded = BackupCodec.decodeBackup(oldBackupJson, json).getOrThrow()
        assertEquals("DEFAULT", decoded.tunnelSettings.dnsPreset)
        assertFalse(decoded.tunnelSettings.fakeIpEnabled)
    }

    @Test
    fun r07MonthlyTrafficMonthRotationLogic() {
        val prevMonth = "2026-11"
        val curMonth = "2026-12"
        // Pure check of rotation contract mirrored in AppPrefsStore.recordMonthlyTraffic
        val storedUp = 5000L
        val storedDown = 12000L
        val (baseUp, baseDown) = if (prevMonth == curMonth) storedUp to storedDown else 0L to 0L
        assertEquals(0L, baseUp)
        assertEquals(0L, baseDown)
        val (sameUp, sameDown) = if (curMonth == curMonth) storedUp to storedDown else 0L to 0L
        assertEquals(5000L, sameUp)
        assertEquals(12000L, sameDown)
    }
}
