package com.velavpn.client

import com.velavpn.client.core.backup.BackupChainDto
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupRoutingRuleDto
import com.velavpn.client.core.backup.BackupSubscriptionDto
import com.velavpn.client.core.backup.BackupTunnelSettingsDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.AutoFailoverSelector
import com.velavpn.client.core.vpn.CoreTrafficStats
import com.velavpn.client.core.vpn.VelaTunCoreEngine
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.prefs.CoreStrategy
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.SplitTunnelMode
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.components.SettingsValueFormatter
import com.velavpn.client.widget.VpnWidgetFormatter
import com.velavpn.client.widget.WidgetVisualState
import java.net.Proxy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VelaFeaturesTest {

    private val json = Json { ignoreUnknownKeys = true }

    // ------------------------------------------------------------------
    // 1. AutoFailoverSelector
    // ------------------------------------------------------------------

    private fun node(id: Long, name: String, latency: Int?, order: Int = id.toInt()) =
        AutoFailoverSelector.CandidateNode(id, name, latency, order)

    @Test
    fun `pickBestInitial selects lowest positive latency and ignores cooled down nodes`() {
        val selector = AutoFailoverSelector()
        val now = 1_000_000L

        val candidates = listOf(
            node(1L, "slow", 300),
            node(2L, "best", 40),
            node(3L, "mid", 120),
            node(4L, "unknown", null),
            node(5L, "broken", -1)
        )

        val best = selector.pickBestInitial(candidates, now)
        assertEquals(2L, best?.id)

        // Cool down the best node -> next fastest is used.
        selector.markFailedAndPickNext(2L, candidates, now)
        val second = selector.pickBestInitial(candidates, now)
        assertEquals(3L, second?.id)

        // Cooldown expires -> original best is eligible again.
        val afterCooldown = selector.pickBestInitial(candidates, now + 11 * 60_000L)
        assertEquals(2L, afterCooldown?.id)
    }

    @Test
    fun `recordProbeResult ignores failures when device itself has no internet`() {
        val selector = AutoFailoverSelector()

        assertFalse(selector.recordProbeResult(false, false))
        assertFalse(selector.recordProbeResult(false, false))
        assertFalse(selector.recordProbeResult(false, false))

        assertEquals(0, selector.failures)
    }

    @Test
    fun `recordProbeResult triggers failover after two consecutive failures`() {
        val selector = AutoFailoverSelector()

        assertFalse(selector.recordProbeResult(false, true))
        assertTrue(selector.recordProbeResult(false, true))
        assertEquals(2, selector.failures)
    }

    @Test
    fun `recordProbeResult resets streak on success`() {
        val selector = AutoFailoverSelector()

        assertFalse(selector.recordProbeResult(false, true))
        assertEquals(1, selector.failures)

        assertFalse(selector.recordProbeResult(true, true))
        assertEquals(0, selector.failures)

        assertFalse(selector.recordProbeResult(false, true))
        assertEquals(1, selector.failures)
        assertTrue(selector.recordProbeResult(false, true))
        assertEquals(2, selector.failures)
    }

    @Test
    fun `markFailedAndPickNext puts node on ten minute cooldown and picks next fastest`() {
        val selector = AutoFailoverSelector()
        val now = 5_000_000L
        val candidates = listOf(
            node(10L, "fast", 50),
            node(20L, "slower", 90),
            node(30L, "slowest", 200)
        )

        val next = selector.markFailedAndPickNext(10L, candidates, now)
        assertEquals(20L, next?.id)

        assertTrue(selector.isInCooldown(10L, now + 9 * 60_000L))
        assertFalse(selector.isInCooldown(10L, now + 11 * 60_000L))
        assertEquals(0, selector.failures)
    }

    // ------------------------------------------------------------------
    // 2. Backup / Restore
    // ------------------------------------------------------------------

    @Test
    fun `encode and decode backup round-trips every field`() {
        val dto = VelaBackupDto(
            schemaVersion = 3,
            appName = "Vela",
            exportedAtMs = 1_700_000_000_000L,
            includeSubscriptionUrls = false,
            subscriptions = listOf(
                BackupSubscriptionDto(
                    url = "https://example.com/sub.txt",
                    title = "Example",
                    updateIntervalHours = 6,
                    isEncrypted = true,
                    isManualGroup = true
                )
            ),
            routingRules = listOf(
                BackupRoutingRuleDto(
                    pattern = "*.ads.com",
                    matchType = "DOMAIN_SUFFIX",
                    action = "REJECT",
                    enabled = false
                )
            ),
            splitTunnelMode = "EXCLUDE_SELECTED",
            splitTunnelPackages = listOf("com.app.one", "com.app.two"),
            tunnelSettings = BackupTunnelSettingsDto(
                tunnelMode = "TUN_ONLY",
                routingProfilesEnabled = false,
                showSpeedInNotification = true,
                wakeLockEnabled = true,
                tlsFragmentEnabled = true,
                tlsFragmentPackets = "4-8",
                tlsFragmentLength = "20-40",
                tlsFragmentInterval = "30-50",
                muxEnabled = true,
                ipType = "IPV6",
                customDnsEnabled = true,
                customDnsUrl = "https://dns.example.com/dns-query",
                autoFailoverEnabled = false
            ),
            chains = listOf(BackupChainDto("Chain A", "entry|a:443", "exit|b:443")),
            favoriteNodeKeys = listOf("Node|host:443", "Other|host2:8443"),
            routingPreset = "ALL_PROXY",
            bypassCountryCode = "de",
            geoSource = "V2FLY",
            updateViaVpnEnabled = false
        )

        val encoded = BackupCodec.encodeBackup(dto, json)
        val decoded = BackupCodec.decodeBackup(encoded, json)

        assertTrue(decoded.isSuccess)
        val restored = decoded.getOrThrow()
        assertEquals(dto.schemaVersion, restored.schemaVersion)
        assertEquals(dto.appName, restored.appName)
        assertEquals(dto.exportedAtMs, restored.exportedAtMs)
        assertEquals(dto.includeSubscriptionUrls, restored.includeSubscriptionUrls)
        assertEquals(dto.subscriptions, restored.subscriptions)
        assertEquals(dto.routingRules, restored.routingRules)
        assertEquals(dto.splitTunnelMode, restored.splitTunnelMode)
        assertEquals(dto.splitTunnelPackages, restored.splitTunnelPackages)
        assertEquals(dto.tunnelSettings, restored.tunnelSettings)
        assertEquals(dto.chains, restored.chains)
        assertEquals(dto.favoriteNodeKeys, restored.favoriteNodeKeys)
        assertEquals(dto.routingPreset, restored.routingPreset)
        assertEquals(dto.bypassCountryCode, restored.bypassCountryCode)
        assertEquals(dto.geoSource, restored.geoSource)
        assertEquals(dto.updateViaVpnEnabled, restored.updateViaVpnEnabled)
    }

    @Test
    fun `decodeBackup rejects blank input and unsupported schema version`() {
        assertTrue(BackupCodec.decodeBackup("", json).isFailure)
        assertTrue(BackupCodec.decodeBackup("   ", json).isFailure)

        val invalid = BackupCodec.encodeBackup(
            VelaBackupDto(schemaVersion = 99),
            json
        )
        val result = BackupCodec.decodeBackup(invalid, json)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `filter helpers deduplicate case-insensitively in merge mode`() {
        val existingUrls = setOf("HTTPS://Example.com/Sub.txt?tok=AbC")
        val incomingSubs = listOf(
            BackupSubscriptionDto("https://example.com/Sub.txt?tok=AbC", "dup"),
            BackupSubscriptionDto("https://example.com/sub.txt?tok=AbC", "diff_path_case"),
            BackupSubscriptionDto("https://other.com/sub.txt", "new"),
            BackupSubscriptionDto("   ", "blank")
        )
        val subs = BackupCodec.filterNewSubscriptions(existingUrls, incomingSubs)
        assertEquals(2, subs.size)
        assertEquals("diff_path_case", subs[0].title)
        assertEquals("new", subs[1].title)

        val existingRules = listOf(
            com.velavpn.client.data.db.RoutingRuleEntity(
                id = 1L,
                pattern = "  Ads.example.com ",
                matchType = "domain_suffix"
            )
        )
        val incomingRules = listOf(
            BackupRoutingRuleDto("ads.EXAMPLE.COM", "DOMAIN_SUFFIX", "REJECT"),
            BackupRoutingRuleDto("clean.example.com", "DOMAIN_SUFFIX", "DIRECT"),
            BackupRoutingRuleDto("", "DOMAIN_SUFFIX", "DIRECT")
        )
        val rules = BackupCodec.filterNewRoutingRules(existingRules, incomingRules)
        assertEquals(1, rules.size)
        assertEquals("clean.example.com", rules[0].pattern)

        val existingChains = setOf(BackupCodec.chainSignature("Chain A", "entry|a:443", "exit|b:443"))
        val incomingChains = listOf(
            BackupChainDto("chain a", "entry|a:443", "exit|b:443"),
            BackupChainDto("chain b", "entry|c:443", "exit|d:443"),
            BackupChainDto("", "entry|e:443", "exit|f:443")
        )
        val chains = BackupCodec.filterNewChains(existingChains, incomingChains)
        assertEquals(1, chains.size)
        assertEquals("chain b", chains[0].name)
    }

    private fun testServerEntity(id: Long, name: String, host: String, port: Int) = ServerNodeEntity(
        id = id,
        subscriptionId = 1L,
        name = name,
        flagEmoji = "\uD83C\uDDE9\uD83C\uDDEA",
        countryCode = "DE",
        protocol = "VLESS",
        host = host,
        port = port,
        outboundSpecJson = "{}",
        rawUri = "vless://test",
    )

    @Test
    fun `resolveNodeIdByKey prefers exact key and falls back to host port`() {
        val nodes = listOf(
            testServerEntity(1L, "Old Name", "Node.Example.com", 443),
            testServerEntity(2L, "Renamed", "Node2.Example.com", 443),
            testServerEntity(3L, "Other", "Other.com", 8443)
        )

        // Exact "name|host:port" match wins.
        assertEquals(
            1L,
            BackupCodec.resolveNodeIdByKey("Old Name|node.example.com:443", nodes)
        )
        // Name changed -> host:port fallback still resolves.
        assertEquals(
            2L,
            BackupCodec.resolveNodeIdByKey("New Name|node2.example.com:443", nodes)
        )
        assertNull(BackupCodec.resolveNodeIdByKey("", nodes))
        assertNull(BackupCodec.resolveNodeIdByKey("Whatever|missing.host:1234", nodes))
    }

    // ------------------------------------------------------------------
    // 3. VPN-aware OkHttp proxy & atomic geo DB
    // ------------------------------------------------------------------

    @Test
    fun `resolveProxy returns null when vpn disconnected or feature disabled`() {
        assertNull(
            VpnProxyClientFactory.resolveProxy(
                isVpnConnected = false,
                updateViaVpnEnabled = true,
                tunnelMode = TunnelMode.TUN_AND_PROXY
            )
        )
        assertNull(
            VpnProxyClientFactory.resolveProxy(
                isVpnConnected = true,
                updateViaVpnEnabled = false,
                tunnelMode = TunnelMode.TUN_AND_PROXY
            )
        )
    }

    @Test
    fun `resolveProxy maps tunnel modes to local proxy endpoints`() {
        val http = VpnProxyClientFactory.resolveProxy(
            isVpnConnected = true,
            updateViaVpnEnabled = true,
            tunnelMode = TunnelMode.TUN_AND_PROXY
        )
        assertEquals(Proxy.Type.HTTP, http?.type())
        assertEquals("127.0.0.1", (http?.address() as java.net.InetSocketAddress).hostString)
        assertEquals(10809, (http?.address() as java.net.InetSocketAddress).port)

        val httpInTunOnly = VpnProxyClientFactory.resolveProxy(
            isVpnConnected = true,
            updateViaVpnEnabled = true,
            tunnelMode = TunnelMode.TUN_ONLY
        )
        assertEquals(Proxy.Type.HTTP, httpInTunOnly?.type())
        assertEquals("127.0.0.1", (httpInTunOnly?.address() as java.net.InetSocketAddress).hostString)
        assertEquals(10809, (httpInTunOnly?.address() as java.net.InetSocketAddress).port)

        val candidates = VpnProxyClientFactory.resolveProxyCandidates(
            isVpnConnected = true,
            updateViaVpnEnabled = true,
        )
        assertEquals(2, candidates.size)
        assertEquals(Proxy.Type.HTTP, candidates[0].type())
        assertEquals(10809, (candidates[0].address() as java.net.InetSocketAddress).port)
        assertEquals(Proxy.Type.SOCKS, candidates[1].type())
        assertEquals(10808, (candidates[1].address() as java.net.InetSocketAddress).port)
    }

    @Test
    fun `selectClient configures proxy when active and keeps base client when bypassed`() {
        val base = okhttp3.OkHttpClient()

        val bypassed = VpnProxyClientFactory.selectClient(
            baseClient = base,
            isVpnConnected = false,
            updateViaVpnEnabled = true,
            tunnelMode = TunnelMode.TUN_AND_PROXY
        )
        assertSame(base, bypassed)

        val active = VpnProxyClientFactory.selectClient(
            baseClient = base,
            isVpnConnected = true,
            updateViaVpnEnabled = true,
            tunnelMode = TunnelMode.TUN_AND_PROXY
        )
        assertNotSame(base, active)
        val proxy = active.proxy
        assertEquals(Proxy.Type.HTTP, proxy?.type())
        assertEquals(10809, (proxy?.address() as java.net.InetSocketAddress).port)
    }

    @Test
    fun `isValidGeoFileBytes enforces the ten kilobyte minimum`() {
        assertFalse(XrayAssetManager.isValidGeoFileBytes(0L))
        assertFalse(XrayAssetManager.isValidGeoFileBytes(1L))
        assertFalse(XrayAssetManager.isValidGeoFileBytes(10_240L))
        assertTrue(XrayAssetManager.isValidGeoFileBytes(10_241L))
        assertTrue(XrayAssetManager.isValidGeoFileBytes(50L * 1024L))
    }

    @Test
    fun `resolveUrls covers all geo sources and custom fallback`() {
        val runet = XrayAssetManager.resolveUrls(GeoSource.RUNETFREEDOM, "", "")
        assertTrue(runet.first.contains("runetfreedom"))
        assertTrue(runet.second.contains("runetfreedom"))

        val loyal = XrayAssetManager.resolveUrls(GeoSource.LOYALSOLDIER, "", "")
        assertTrue(loyal.first.contains("Loyalsoldier"))

        val v2fly = XrayAssetManager.resolveUrls(GeoSource.V2FLY, "", "")
        assertTrue(v2fly.first.contains("v2fly"))

        val custom = XrayAssetManager.resolveUrls(
            GeoSource.CUSTOM,
            "https://custom.example.com/geoip.dat",
            "https://custom.example.com/geosite.dat",
        )
        assertEquals("https://custom.example.com/geoip.dat", custom.first)
        assertEquals("https://custom.example.com/geosite.dat", custom.second)

        val fallback = XrayAssetManager.resolveUrls(GeoSource.CUSTOM, "", "   ")
        assertEquals(runet, fallback)
    }

    @Test
    fun `vpnRuntimeState transitions cleanly between Connected Paused and Disconnected`() {
        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
        VpnRuntimeState.updateStatus(
            newStatus = VpnStatus.CONNECTED,
            nodeId = 77L,
            nodeName = "🇩🇪 Frankfurt",
            coreType = CoreType.XRAY,
        )
        VpnRuntimeState.updateTraffic(CoreTrafficStats(uplinkBps = 1024L, downlinkBps = 2048L))
        assertEquals(VpnStatus.CONNECTED, VpnRuntimeState.status.value)
        assertEquals(77L, VpnRuntimeState.activeNodeId.value)
        assertEquals("🇩🇪 Frankfurt", VpnRuntimeState.activeNodeName.value)
        assertEquals(CoreType.XRAY, VpnRuntimeState.activeCore.value)
        assertTrue(VpnRuntimeState.connectedSinceMs.value != null)
        assertEquals(2048L, VpnRuntimeState.rxBytesPerSec.value)

        VpnRuntimeState.updateStatus(VpnStatus.PAUSED)
        assertEquals(VpnStatus.PAUSED, VpnRuntimeState.status.value)
        assertEquals(77L, VpnRuntimeState.activeNodeId.value)
        assertEquals("🇩🇪 Frankfurt", VpnRuntimeState.activeNodeName.value)
        assertEquals(CoreType.XRAY, VpnRuntimeState.activeCore.value)
        assertNull(VpnRuntimeState.connectedSinceMs.value)
        assertEquals(0L, VpnRuntimeState.rxBytesPerSec.value)
        assertEquals(0L, VpnRuntimeState.txBytesPerSec.value)

        val pausedWidget = VpnWidgetFormatter.format(
            status = VpnStatus.PAUSED,
            nodeFlag = "🇩🇪",
            nodeName = "Frankfurt",
            latencyMs = 45,
            lastError = null,
        )
        assertEquals("На паузе", pausedWidget.statusText)
        assertEquals(WidgetVisualState.IDLE, pausedWidget.state)

        VpnRuntimeState.updateStatus(VpnStatus.CONNECTED)
        assertEquals(VpnStatus.CONNECTED, VpnRuntimeState.status.value)
        assertTrue(VpnRuntimeState.connectedSinceMs.value != null)

        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
        assertEquals(VpnStatus.DISCONNECTED, VpnRuntimeState.status.value)
        assertNull(VpnRuntimeState.connectedSinceMs.value)
        assertNull(VpnRuntimeState.activeCore.value)
    }

    @Test
    fun `settingsValueFormatter formats all right-hand summary labels`() {
        assertEquals("Выкл", SettingsValueFormatter.splitTunnelValue(SplitTunnelMode.EXCLUDE_SELECTED, 0))
        assertEquals("Исключено: 5", SettingsValueFormatter.splitTunnelValue(SplitTunnelMode.EXCLUDE_SELECTED, 5))
        assertEquals("Только: 3", SettingsValueFormatter.splitTunnelValue(SplitTunnelMode.INCLUDE_ONLY_SELECTED, 3))

        assertEquals("Авто", SettingsValueFormatter.coreStrategyValue(CoreStrategy.AUTO))
        assertEquals("Xray", SettingsValueFormatter.coreStrategyValue(CoreStrategy.PREFER_XRAY))
        assertEquals("sing-box", SettingsValueFormatter.coreStrategyValue(CoreStrategy.PREFER_SINGBOX))

        assertEquals("Авто", SettingsValueFormatter.providersAutoValue(true))
        assertEquals("Вручную", SettingsValueFormatter.providersAutoValue(false))

        assertEquals("Real-Delay", SettingsValueFormatter.pingModeValue(PingMode.URL_TEST))
        assertEquals("TCP", SettingsValueFormatter.pingModeValue(PingMode.TCP))

        assertEquals("runetfreedom", SettingsValueFormatter.geoSourceValue(GeoSource.RUNETFREEDOM))
        assertEquals("Loyalsoldier", SettingsValueFormatter.geoSourceValue(GeoSource.LOYALSOLDIER))
        assertEquals("v2fly", SettingsValueFormatter.geoSourceValue(GeoSource.V2FLY))
        assertEquals("Custom", SettingsValueFormatter.geoSourceValue(GeoSource.CUSTOM))
    }

    @Test
    fun `velaTun parseTargetHostPort and xray tun-in fallback helpers work`() {
        assertEquals("example.com" to 443, VelaTunCoreEngine.parseTargetHostPort("example.com:443"))
        assertEquals("2001:db8::1" to 443, VelaTunCoreEngine.parseTargetHostPort("[2001:db8::1]:443"))
        assertEquals("1.1.1.1" to 53, VelaTunCoreEngine.parseTargetHostPort("1.1.1.1:53"))
        assertEquals("bare.example" to 0, VelaTunCoreEngine.parseTargetHostPort("bare.example"))

        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "VelaTUN-Node",
            host = "198.51.100.10",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            flow = "xtls-rprx-vision",
            tlsEnabled = true,
            sni = "example.com",
        )
        val tunOnlyJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = spec,
            options = XrayBuildOptions(
                enableSocksInbound = false,
                enableHttpInbound = false,
                muxEnabled = true,
            ),
        )
        val parsed = Json.parseToJsonElement(tunOnlyJson).jsonObject
        assertEquals(0, parsed["inbounds"]!!.jsonArray.size)
        val r0 = parsed["routing"]!!.jsonObject["rules"]!!.jsonArray[0].jsonObject
        val inboundTags = r0["inboundTag"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue("socks-in" in inboundTags && "tun-in" in inboundTags)
        assertEquals("dns-out", r0["outboundTag"]!!.jsonPrimitive.content)
        assertNull(parsed["outbounds"]!!.jsonArray[0].jsonObject["mux"])

        val fallbackJson = XrayConfigBuilder.ensureSocksInboundForFallback(tunOnlyJson)
        val fbInbounds = Json.parseToJsonElement(fallbackJson).jsonObject["inbounds"]!!.jsonArray
        assertTrue(fbInbounds.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "socks-in" })
    }

    @Test
    fun `parseTargetHostPort handles bare ipv6 and validates port range`() {
        assertEquals("2001:db8::1" to 0, VelaTunCoreEngine.parseTargetHostPort("2001:db8::1"))
        assertEquals("example.com" to 0, VelaTunCoreEngine.parseTargetHostPort("example.com:70000"))
        assertEquals("example.com" to 0, VelaTunCoreEngine.parseTargetHostPort("example.com:0"))
    }

    @Test
    fun `singBox tunOnly keeps both socks and http loopback inbounds and raw chain preserves real outbounds`() {
        val vless = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Entry",
            host = "entry.example.com",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = true,
            sni = "entry.example.com",
        )
        val sbTunOnly = com.velavpn.client.core.vpn.ConfigBuilder.buildSingBoxConfigJson(
            spec = vless,
            options = com.velavpn.client.core.vpn.BuildConfigOptions(
                tunnelMode = TunnelMode.TUN_ONLY,
                socksPort = 10808,
                httpPort = 10809,
                enableSocksInbound = true,
                enableHttpInbound = true,
            ),
        )
        val inbounds = json.parseToJsonElement(sbTunOnly).jsonObject["inbounds"]!!.jsonArray
        assertTrue(
            inbounds.any {
                val o = it.jsonObject
                o["tag"]?.jsonPrimitive?.content == "socks-in" &&
                    o["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    o["listen_port"]?.jsonPrimitive?.content == "10808"
            },
        )
        assertTrue(
            inbounds.any {
                val o = it.jsonObject
                o["tag"]?.jsonPrimitive?.content == "http-in" &&
                    o["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    o["listen_port"]?.jsonPrimitive?.content == "10809"
            },
        )

        val rawEntry = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "RawEntry",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "",
            rawFullConfigJson = """{"outbounds":[{"type":"trojan","tag":"orig","server":"1.2.3.4","server_port":443,"password":"pw"}]}""",
        )
        val rawChain = com.velavpn.client.core.vpn.ConfigBuilder.buildSingBoxChainConfigJson(
            entrySpec = rawEntry,
            exitSpec = vless,
        )
        val outbounds = json.parseToJsonElement(rawChain).jsonObject["outbounds"]!!.jsonArray
        val entryOut = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "entry-proxy" }.jsonObject
        assertEquals("trojan", entryOut["type"]?.jsonPrimitive?.content)
        val exitOut = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "proxy-out" }.jsonObject
        assertEquals("entry-proxy", exitOut["detour"]?.jsonPrimitive?.content)
    }

    @Test
    fun `xray strips geo rules when assets missing validates custom dns and keeps fragment on chain entry`() {
        val vless = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Node",
            host = "node.example.com",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = true,
            sni = "node.example.com",
        )
        val noGeoJson = XrayConfigBuilder.buildXrayConfigJson(
            spec = vless,
            options = XrayBuildOptions(
                preset = com.velavpn.client.data.prefs.RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
                bypassCountryCode = "ru",
                geoFilesAvailable = false,
                customDnsEnabled = true,
                customDnsUrl = "not a valid dns url",
            ),
        )
        assertFalse(noGeoJson.contains("geoip:"))
        assertFalse(noGeoJson.contains("geosite:"))
        val dnsServers = json.parseToJsonElement(noGeoJson).jsonObject["dns"]!!.jsonObject["servers"]!!.jsonArray
        assertEquals("https://1.1.1.1/dns-query", dnsServers[0].jsonPrimitive.content)

        val chainJson = XrayConfigBuilder.buildXrayChainConfigJson(
            entrySpec = vless,
            exitSpec = vless.copy(name = "Exit", host = "exit.example.com"),
            options = XrayBuildOptions(tlsFragmentEnabled = true, geoFilesAvailable = false),
        )
        val chainOutbounds = json.parseToJsonElement(chainJson).jsonObject["outbounds"]!!.jsonArray
        val entryOut = chainOutbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "entry-proxy" }.jsonObject
        val exitOut = chainOutbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "proxy" }.jsonObject
        assertEquals(
            "fragment",
            entryOut["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content,
        )
        assertEquals(
            "entry-proxy",
            exitOut["streamSettings"]!!.jsonObject["sockopt"]!!.jsonObject["dialerProxy"]!!.jsonPrimitive.content,
        )
    }
}