package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.CoreTrafficStats
import com.velavpn.client.core.vpn.IpCheckEndpoint
import com.velavpn.client.core.vpn.RealIpChecker
import com.velavpn.client.core.vpn.RealIpParser
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.MainViewModel
import com.velavpn.client.ui.VpnToggleAction
import com.velavpn.client.widget.VpnWidgetFormatter
import com.velavpn.client.widget.WidgetVisualState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class RegressionFixesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
    }

    @Test
    fun connectedPausedConnectedAndPausedDisconnectedTransitions() {
        VpnRuntimeState.updateStatus(
            newStatus = VpnStatus.CONNECTED,
            nodeId = 42L,
            nodeName = "DE-1",
            coreType = CoreType.XRAY,
        )
        VpnRuntimeState.updateTraffic(
            CoreTrafficStats(
                uplinkBytes = 1200L,
                downlinkBytes = 4800L,
                uplinkBps = 100L,
                downlinkBps = 400L,
            ),
        )
        assertEquals(VpnStatus.CONNECTED, VpnRuntimeState.status.value)
        assertEquals(CoreType.XRAY, VpnRuntimeState.activeCore.value)
        assertNotNull(VpnRuntimeState.connectedSinceMs.value)

        VpnRuntimeState.updateStatus(VpnStatus.PAUSED)
        assertEquals(VpnStatus.PAUSED, VpnRuntimeState.status.value)
        assertEquals(CoreType.XRAY, VpnRuntimeState.activeCore.value)
        assertEquals("DE-1", VpnRuntimeState.activeNodeName.value)
        assertNull(VpnRuntimeState.connectedSinceMs.value)
        assertEquals(0L, VpnRuntimeState.rxBytesPerSec.value)
        assertEquals(0L, VpnRuntimeState.txBytesPerSec.value)

        val pausedWidget = VpnWidgetFormatter.format(
            status = VpnStatus.PAUSED,
            nodeFlag = "🇩🇪",
            nodeName = VpnRuntimeState.activeNodeName.value,
            latencyMs = 42,
            lastError = null,
        )
        assertEquals("🇩🇪 DE-1", pausedWidget.serverTitle)
        assertEquals("На паузе", pausedWidget.statusText)
        assertEquals(WidgetVisualState.IDLE, pausedWidget.state)

        VpnRuntimeState.updateStatus(VpnStatus.CONNECTED)
        assertEquals(VpnStatus.CONNECTED, VpnRuntimeState.status.value)
        assertNotNull(VpnRuntimeState.connectedSinceMs.value)

        VpnRuntimeState.updateStatus(VpnStatus.PAUSED)
        assertEquals(VpnStatus.PAUSED, VpnRuntimeState.status.value)

        VpnRuntimeState.updateStatus(VpnStatus.DISCONNECTED)
        assertEquals(VpnStatus.DISCONNECTED, VpnRuntimeState.status.value)
        assertNull(VpnRuntimeState.activeCore.value)
    }

    @Test
    fun mainViewModelResolveToggleActionHandlesAllStates() {
        assertEquals(VpnToggleAction.STOP, MainViewModel.resolveToggleAction(VpnStatus.CONNECTED))
        assertEquals(VpnToggleAction.STOP, MainViewModel.resolveToggleAction(VpnStatus.CONNECTING))
        assertEquals(VpnToggleAction.RESUME, MainViewModel.resolveToggleAction(VpnStatus.PAUSED))
        assertEquals(VpnToggleAction.START, MainViewModel.resolveToggleAction(VpnStatus.DISCONNECTED))
        assertEquals(VpnToggleAction.START, MainViewModel.resolveToggleAction(VpnStatus.ERROR))
        assertEquals(VpnToggleAction.NONE, MainViewModel.resolveToggleAction(VpnStatus.DISCONNECTING))
    }

    @Test
    fun ipcBridgeIgnoresOnlyStaleTerminalBroadcastsFromOtherCore() {
        assertTrue(
            VpnIpcBridge.shouldIgnoreStaleStatus(
                incomingStatus = VpnStatus.DISCONNECTED,
                incomingCore = CoreType.XRAY,
                currentStatus = VpnStatus.CONNECTING,
                activeCore = CoreType.SING_BOX,
            ),
        )
        assertTrue(
            VpnIpcBridge.shouldIgnoreStaleStatus(
                incomingStatus = VpnStatus.DISCONNECTED,
                incomingCore = CoreType.SING_BOX,
                currentStatus = VpnStatus.PAUSED,
                activeCore = CoreType.XRAY,
            ),
        )
        assertFalse(
            VpnIpcBridge.shouldIgnoreStaleStatus(
                incomingStatus = VpnStatus.DISCONNECTED,
                incomingCore = CoreType.XRAY,
                currentStatus = VpnStatus.PAUSED,
                activeCore = CoreType.XRAY,
            ),
        )
        assertFalse(
            VpnIpcBridge.shouldIgnoreStaleStatus(
                incomingStatus = VpnStatus.PAUSED,
                incomingCore = CoreType.SING_BOX,
                currentStatus = VpnStatus.CONNECTED,
                activeCore = CoreType.XRAY,
            ),
        )
    }

    @Test
    fun xrayDefaultAndSingBoxTunOnlyAlwaysExposeLoopbackSocksAndHttp() {
        val vless = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Test",
            host = "198.51.100.10",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
            tlsEnabled = true,
            sni = "test.example.com",
        )

        val xrayRoot = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                vless,
                XrayBuildOptions(
                    socksPort = 10808,
                    httpPort = 10809,
                    enableSocksInbound = true,
                    enableHttpInbound = true,
                ),
            ),
        ).jsonObject
        val xrayInbounds = xrayRoot["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            xrayInbounds.any {
                it["tag"]?.jsonPrimitive?.content == "socks-in" &&
                    it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    it["port"]?.jsonPrimitive?.int == 10808
            },
        )
        assertTrue(
            xrayInbounds.any {
                it["tag"]?.jsonPrimitive?.content == "http-in" &&
                    it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    it["port"]?.jsonPrimitive?.int == 10809
            },
        )

        val sbRoot = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                vless,
                BuildConfigOptions(
                    tunnelMode = TunnelMode.TUN_ONLY,
                    socksPort = 10808,
                    httpPort = 10809,
                    enableSocksInbound = true,
                    enableHttpInbound = true,
                ),
            ),
        ).jsonObject
        val sbInbounds = sbRoot["inbounds"]!!.jsonArray.map { it.jsonObject }
        assertTrue(
            sbInbounds.any {
                it["tag"]?.jsonPrimitive?.content == "socks-in" &&
                    it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    it["listen_port"]?.jsonPrimitive?.int == 10808
            },
        )
        assertTrue(
            sbInbounds.any {
                it["tag"]?.jsonPrimitive?.content == "http-in" &&
                    it["listen"]?.jsonPrimitive?.content == "127.0.0.1" &&
                    it["listen_port"]?.jsonPrimitive?.int == 10809
            },
        )
    }

    @Test
    fun realIpParserSupportsIpifyIfconfigMeAndPlainIp() {
        val ipify = RealIpParser.parseIpify("""{"ip":"203.0.113.7"}""", 50L, true)
        assertNotNull(ipify)
        assertEquals("203.0.113.7", ipify!!.ip)
        assertTrue(ipify.viaVpn)

        val ifconfig = RealIpParser.parseIfconfigMe(
            """{"ip_addr":"198.51.100.9","country_code":"DE","city":"Berlin"}""",
            60L,
            true,
        )
        assertNotNull(ifconfig)
        assertEquals("198.51.100.9", ifconfig!!.ip)
        assertEquals("DE", ifconfig.countryCode)
        assertEquals("Berlin", ifconfig.city)

        val plain = RealIpParser.parsePlainIp("192.0.2.55\n", 40L, false)
        assertNotNull(plain)
        assertEquals("192.0.2.55", plain!!.ip)
        assertFalse(plain.viaVpn)

        assertNull(RealIpParser.parsePlainIp("not-an-ip", 40L, false))
    }

    @Test
    fun realIpCheckerUsesHttpProxyWithFallbackWhenViaVpnTrueAndDirectWhenFalse() = runBlocking {
        val checker = RealIpChecker(OkHttpClient())

        // 1. viaVpn = true routes through loopback HTTP proxy, falling back past a closed port.
        val deadPort = closedLoopbackPort()
        val proxyRequestLine = AtomicReference<String?>(null)
        val proxyServer = createLoopbackServer()
        val proxyThread = serveFixedJson(proxyServer, """{"ip":"198.51.100.42"}""", proxyRequestLine)
        try {
            val result = checker.checkPublicIpWithTargets(
                viaVpn = true,
                endpoints = listOf(IpCheckEndpoint("http://example.invalid/ip", RealIpParser::parseIpify)),
                proxyCandidates = listOf(
                    Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", deadPort)),
                    Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyServer.localPort)),
                ),
            )
            val info = result.getOrThrow()
            assertEquals("198.51.100.42", info.ip)
            assertTrue(info.viaVpn)
            val req = proxyRequestLine.get()
            assertNotNull(req)
            assertTrue("Expected proxy absolute-URI request, got: $req", req!!.startsWith("GET http://example.invalid/ip"))
        } finally {
            proxyServer.close()
            proxyThread.join(2_000L)
        }

        // 2. viaVpn = false ignores proxyCandidates and hits origin directly with Proxy.NO_PROXY.
        val directRequestLine = AtomicReference<String?>(null)
        val directServer = createLoopbackServer()
        val directThread = serveFixedJson(directServer, """{"ip":"203.0.113.10"}""", directRequestLine)
        try {
            val result = checker.checkPublicIpWithTargets(
                viaVpn = false,
                endpoints = listOf(IpCheckEndpoint("http://127.0.0.1:${directServer.localPort}/ip", RealIpParser::parseIpify)),
                proxyCandidates = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", deadPort))),
            )
            val info = result.getOrThrow()
            assertEquals("203.0.113.10", info.ip)
            assertFalse(info.viaVpn)
            val req = directRequestLine.get()
            assertNotNull(req)
            assertTrue("Expected origin-form direct request, got: $req", req!!.startsWith("GET /ip"))
        } finally {
            directServer.close()
            directThread.join(2_000L)
        }
    }

    private fun closedLoopbackPort(): Int = ServerSocket().use { s ->
        s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        s.localPort
    }

    private fun createLoopbackServer(): ServerSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
    }

    private fun serveFixedJson(
        server: ServerSocket,
        body: String,
        requestLineSink: AtomicReference<String?>,
    ): Thread = thread(isDaemon = true) {
        val payload = body.toByteArray(StandardCharsets.UTF_8)
        while (!server.isClosed) {
            val conn = runCatching { server.accept() }.getOrNull() ?: return@thread
            runCatching {
                conn.use { socket ->
                    socket.soTimeout = 4_000
                    val reader = socket.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    val first = reader.readLine()
                    if (first != null) requestLineSink.set(first)
                    var line = first
                    while (line != null && line.isNotEmpty()) {
                        line = reader.readLine()
                    }
                    val headers = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = socket.getOutputStream()
                    out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                    out.write(payload)
                    out.flush()
                }
            }
        }
    }
}
