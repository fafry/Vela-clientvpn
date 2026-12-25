package com.velavpn.client

import com.velavpn.client.core.connections.ClashConnectionsParser
import com.velavpn.client.core.connections.ConnectionLogBuffer
import com.velavpn.client.core.connections.DomainUtils
import com.velavpn.client.core.connections.SingBoxConnectionLogParser
import com.velavpn.client.core.connections.XrayAccessLogParser
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.widget.VpnWidgetFormatter
import com.velavpn.client.widget.WidgetVisualState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsAndWidgetTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun xrayAccessLogParserHandlesTcpUdpIpAndIgnoresLoopback() {
        val tcpProxy = XrayAccessLogParser.parse(
            "2026/12/07 21:00:00 from 127.0.0.1:51234 accepted tcp:youtube.com:443 [socks-in -> proxy]"
        )!!
        assertEquals("youtube.com", tcpProxy.host)
        assertEquals(443, tcpProxy.port)
        assertEquals("TCP", tcpProxy.network)
        assertEquals("PROXY", tcpProxy.outbound)
        assertEquals("Xray", tcpProxy.core)

        val udpDns = XrayAccessLogParser.parse(
            "[21:00:00] [Xray] accepted udp:1.1.1.1:53 [socks-in >> dns-out]"
        )!!
        assertEquals("1.1.1.1", udpDns.host)
        assertEquals(53, udpDns.port)
        assertEquals("UDP", udpDns.network)
        assertEquals("DNS", udpDns.outbound)

        assertEquals(
            "DIRECT",
            XrayAccessLogParser.parse("2026/12/07 21:00:00 accepted tcp:api.sberbank.ru:443 [socks-in -> direct]")!!.outbound,
        )

        // Liberty VPN proxy tags ending in "-direct" must still classify as PROXY
        assertEquals(
            "PROXY",
            XrayAccessLogParser.parse(
                "2026/12/07 21:00:00 accepted tcp:example.com:443 [socks-in -> proxy-ankpwsqenz-liberty-nodes-online-direct]"
            )!!.outbound,
        )

        assertEquals(
            "BLOCK",
            XrayAccessLogParser.parse("2026/12/07 21:00:00 rejected tcp:ads.example.com:443 [socks-in -> block]")!!.outbound,
        )

        assertNull(
            XrayAccessLogParser.parse("2026/12/07 21:00:00 accepted tcp:127.0.0.1:10808 [socks-in -> direct]")
        )
    }

    @Test
    fun clashApiConnectionsParserAndSingBoxLogFallback() {
        val clashJson = """
            {
              "connections": [
                {
                  "id": "c1",
                  "metadata": {"network": "tcp", "host": "youtube.com", "destinationIP": "142.250.1.1", "destinationPort": "443"},
                  "chains": ["proxy-out"]
                },
                {
                  "id": "c2",
                  "metadata": {"network": "udp", "host": "", "destinationIP": "1.1.1.1", "destinationPort": "53"},
                  "chains": ["dns-out"]
                },
                {
                  "id": "c3",
                  "metadata": {"network": "tcp", "host": "127.0.0.1", "destinationIP": "127.0.0.1", "destinationPort": "9090"},
                  "chains": ["direct-out"]
                }
              ]
            }
        """.trimIndent()

        val parsed = ClashConnectionsParser.parseConnectionsWithIds(clashJson)
        assertEquals(2, parsed.size)

        val (id1, ev1) = parsed[0]
        assertEquals("c1", id1)
        assertEquals("youtube.com", ev1.host)
        assertEquals(443, ev1.port)
        assertEquals("TCP", ev1.network)
        assertEquals("PROXY", ev1.outbound)

        val (id2, ev2) = parsed[1]
        assertEquals("c2", id2)
        assertEquals("1.1.1.1", ev2.host)
        assertEquals(53, ev2.port)
        assertEquals("UDP", ev2.network)
        assertEquals("DNS", ev2.outbound)

        val sbProxy = SingBoxConnectionLogParser.parse(
            "[21:00:00] [sing-box] INFO[0005] outbound/vless[proxy-out]: outbound connection to google.com:443"
        )!!
        assertEquals("google.com", sbProxy.host)
        assertEquals(443, sbProxy.port)
        assertEquals("PROXY", sbProxy.outbound)

        val sbDirect = SingBoxConnectionLogParser.parse(
            "INFO[0009] outbound/direct[direct-out]: outbound connection to 10.0.0.1:80"
        )!!
        assertEquals("10.0.0.1", sbDirect.host)
        assertEquals(80, sbDirect.port)
        assertEquals("DIRECT", sbDirect.outbound)
    }

    @Test
    fun domainUtilsExtractsRootDomainsAndPreservesIps() {
        assertEquals("sberbank.ru", DomainUtils.extractRootDomain("api.sberbank.ru"))
        assertEquals("test.co.uk", DomainUtils.extractRootDomain("sub.test.co.uk"))
        assertEquals("company.com.ru", DomainUtils.extractRootDomain("mail.company.com.ru"))
        assertEquals("1.1.1.1", DomainUtils.extractRootDomain("1.1.1.1"))
        assertEquals("2001:db8::1", DomainUtils.extractRootDomain("[2001:db8::1]:443"))
    }

    @Test
    fun connectionTrackerGroupsDeduplicatesCapsAt300AndSupportsPause() {
        val buffer = ConnectionLogBuffer(maxSize = 300)

        buffer.record("youtube.com", 443, "TCP", "PROXY", "proxy", "Xray")
        buffer.record("youtube.com", 443, "TCP", "PROXY", "proxy", "Xray")

        assertEquals(1, buffer.events.value.size)
        assertEquals("youtube.com", buffer.events.value[0].host)
        assertEquals(2, buffer.events.value[0].hitCount)

        for (i in 1..350) {
            buffer.record("domain$i.example.com", 443, "TCP", "PROXY", "proxy", "Xray")
        }
        assertEquals(300, buffer.events.value.size)

        buffer.setPaused(true)
        buffer.record("paused.example.com", 443, "TCP", "PROXY", "proxy", "Xray")
        assertTrue(buffer.events.value.none { it.host == "paused.example.com" })
    }

    @Test
    fun vpnWidgetFormatterFormatsAllStates() {
        val connected = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTED,
            nodeFlag = "🇩🇪",
            nodeName = "Германия #1",
            latencyMs = 58,
            lastError = null,
        )
        assertEquals("🇩🇪 Германия #1", connected.serverTitle)
        assertEquals("Подключено · 58 мс", connected.statusText)
        assertEquals(WidgetVisualState.CONNECTED, connected.state)

        val connecting = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTING,
            nodeFlag = "🇩🇪",
            nodeName = "Германия #1",
            latencyMs = null,
            lastError = null,
        )
        assertEquals("Подключение...", connecting.statusText)
        assertEquals(WidgetVisualState.CONNECTING, connecting.state)

        val error = VpnWidgetFormatter.format(
            status = VpnStatus.ERROR,
            nodeFlag = "🇩🇪",
            nodeName = "Германия #1",
            latencyMs = null,
            lastError = "Timeout",
        )
        assertEquals("Ошибка: Timeout", error.statusText)
        assertEquals(WidgetVisualState.ERROR, error.state)

        val idle = VpnWidgetFormatter.format(
            status = VpnStatus.DISCONNECTED,
            nodeFlag = null,
            nodeName = null,
            latencyMs = null,
            lastError = null,
        )
        assertEquals("🌐 Сервер не выбран", idle.serverTitle)
        assertEquals("Отключено", idle.statusText)
        assertEquals(WidgetVisualState.IDLE, idle.state)
    }

    @Test
    fun vpnWidgetFormatterDeduplicatesFlagsForNodesAutoAndChains() {
        val singleFlag = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTED,
            nodeFlag = "🇩🇪",
            nodeName = "🇩🇪 Германия",
            latencyMs = 42,
            lastError = null,
        )
        assertEquals("🇩🇪 Германия", singleFlag.serverTitle)

        val doubleFlag = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTED,
            nodeFlag = "🇩🇪",
            nodeName = "🇩🇪 🇩🇪 Германия",
            latencyMs = null,
            lastError = null,
        )
        assertEquals("🇩🇪 Германия", doubleFlag.serverTitle)

        val autoTitle = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTED,
            nodeFlag = "🇩🇪",
            nodeName = "🚀 Авто | 🇩🇪 Германия",
            latencyMs = null,
            lastError = null,
        )
        assertEquals("🚀 Авто | 🇩🇪 Германия", autoTitle.serverTitle)

        val chainTitle = VpnWidgetFormatter.format(
            status = VpnStatus.CONNECTED,
            nodeFlag = "🇷🇺",
            nodeName = "🇷🇺 → 🇩🇪 Германия",
            latencyMs = null,
            lastError = null,
        )
        assertEquals("🇷🇺 → 🇩🇪 Германия", chainTitle.serverTitle)
    }

    @Test
    fun xrayInfoLogAndSingBoxClashApiAreInjected() {
        val vless = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Test",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "uuid",
        )
        val xrayRoot = json.parseToJsonElement(XrayConfigBuilder.buildXrayConfigJson(vless)).jsonObject
        assertEquals("info", xrayRoot["log"]!!.jsonObject["loglevel"]!!.jsonPrimitive.content)

        val sbRoot = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(vless)).jsonObject
        assertEquals(
            "127.0.0.1:9090",
            sbRoot["experimental"]!!.jsonObject["clash_api"]!!.jsonObject["external_controller"]!!.jsonPrimitive.content,
        )
    }
}
