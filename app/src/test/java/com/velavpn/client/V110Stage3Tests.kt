package com.velavpn.client

import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.update.AvailableUpdate
import com.velavpn.client.core.update.GitHubAssetDto
import com.velavpn.client.core.update.UpdateChecker
import com.velavpn.client.core.update.UpdateDownloader
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.ServerPingTester
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.MessageDigest
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis

class V110Stage3Tests {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun t05_hy2_quic_probe_echo_and_silent_timeout() = runBlocking {
        val hy2Spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.HYSTERIA2,
            name = "HY2 Test",
            host = "127.0.0.1",
            port = 443,
            uuidOrPassword = "pw",
        )
        assertTrue(ServerPingTester.isStatelessPingSupported(hy2Spec))

        // 1. Local UDP responder returning a valid QUIC Version Negotiation packet.
        val echoServer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val echoPort = echoServer.localPort
        val serverThread = thread(isDaemon = true) {
            try {
                val buf = ByteArray(2048)
                val req = DatagramPacket(buf, buf.size)
                echoServer.soTimeout = 3000
                echoServer.receive(req)
                val dcidLen = req.data[5].toInt() and 0xFF
                val scidLenOff = 6 + dcidLen
                val scidLen = req.data[scidLenOff].toInt() and 0xFF
                val clientScid = req.data.copyOfRange(scidLenOff + 1, scidLenOff + 1 + scidLen)

                // QUIC Version Negotiation: 0x80 | version=0x00000000 | dcid=clientScid | scid=len0 | v1
                val reply = ByteArray(7 + clientScid.size + 4)
                var i = 0
                reply[i++] = 0x80.toByte()
                reply[i++] = 0; reply[i++] = 0; reply[i++] = 0; reply[i++] = 0
                reply[i++] = clientScid.size.toByte()
                System.arraycopy(clientScid, 0, reply, i, clientScid.size)
                i += clientScid.size
                reply[i++] = 0
                reply[i++] = 0; reply[i++] = 0; reply[i++] = 0; reply[i++] = 1
                echoServer.send(DatagramPacket(reply, reply.size, req.address, req.port))
            } catch (_: Throwable) {
            } finally {
                echoServer.close()
            }
        }

        val tester = ServerPingTester(xrayAssetManager = FakeXrayAssetManager.noop())
        val rtt = tester.quicProbeMs("127.0.0.1", echoPort, timeoutMs = 1500)
        serverThread.join(1000)
        assertNotNull("Expected positive RTT from QUIC Version Negotiation echo", rtt)
        assertTrue("Expected RTT >= 1ms, got $rtt", rtt!! >= 1)

        // 2. Silent UDP socket -> returns null after timeout.
        val silentSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val silentPort = silentSocket.localPort
        try {
            val missed = tester.quicProbeMs("127.0.0.1", silentPort, timeoutMs = 250)
            assertNull("Silent UDP port must time out with null", missed)
        } finally {
            silentSocket.close()
        }

        // 3. Cancellation interrupts blocked UDP probe rapidly (<500ms).
        val cancelSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val cancelPort = cancelSocket.localPort
        try {
            val elapsed = measureTimeMillis {
                val job = async {
                    tester.quicProbeMs("127.0.0.1", cancelPort, timeoutMs = 5000)
                }
                delay(80L)
                job.cancel()
                runCatching { job.await() }
            }
            assertTrue("Cancellation should stop UDP probe quickly (<500ms), took ${elapsed}ms", elapsed < 500L)
        } finally {
            cancelSocket.close()
        }

        // 4. Salamander obfuscation round-trip.
        val probe = ServerPingTester.buildQuicProbePacket(byteArrayOf(1, 2, 3, 4), byteArrayOf(5, 6, 7, 8))
        val obfs = ServerPingTester.applySalamander(probe, "secret-pass")
        val plain = ServerPingTester.stripSalamander(obfs, obfs.size, "secret-pass")
        assertNotNull(plain)
        assertTrue(probe.contentEquals(plain!!))
    }

    @Test
    fun t05_tcp_ping_cancellation_releases_socket_quickly() = runBlocking {
        val tester = ServerPingTester(xrayAssetManager = FakeXrayAssetManager.noop())
        // Use TEST-NET-1 (192.0.2.1, RFC 5737) which drops SYNs silently, simulating a stalled TCP peer.
        val elapsed = measureTimeMillis {
            val job = async {
                tester.tcpPingMs("192.0.2.1", 443, timeoutMs = 5000)
            }
            delay(80L)
            job.cancel()
            runCatching { job.await() }
        }
        assertTrue("TCP ping cancellation should return promptly (<500ms), took ${elapsed}ms", elapsed < 500L)
    }

    @Test
    fun t06_raw_json_routing_overlay_kotlin_fallback() {
        val rule = RoutingRuleEntity(
            id = 1L,
            pattern = "example.org",
            matchType = RoutingMatchType.DOMAIN_SUFFIX.name,
            action = RoutingAction.DIRECT.name,
            enabled = true,
        )

        val rawXray = """
            {
              "outbounds": [
                { "protocol": "trojan", "tag": "custom-p", "settings": { "servers": [{ "address": "1.2.3.4", "port": 443, "password": "pw" }] } }
              ],
              "routing": {
                "rules": [
                  { "type": "field", "domain": ["domain:provider.example"], "outboundTag": "custom-p" }
                ]
              }
            }
        """.trimIndent()
        val xrSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_XRAY,
            name = "Raw Xray",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "pw",
            rawFullConfigJson = rawXray,
        )
        val xrOff = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                xrSpec,
                XrayBuildOptions(customRules = listOf(rule), preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY, applyRoutingToRawJson = false),
            ),
        ).jsonObject
        val xrOffRules = xrOff["routing"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(xrOffRules.none { it.jsonObject["domain"]?.toString()?.contains("example.org") == true })

        val xrOn = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                xrSpec,
                XrayBuildOptions(customRules = listOf(rule), preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY, applyRoutingToRawJson = true),
            ),
        ).jsonObject
        val xrOnRules = xrOn["routing"]!!.jsonObject["rules"]!!.jsonArray
        assertTrue(xrOnRules[2].jsonObject["domain"].toString().contains("example.org"))
        assertTrue(xrOnRules.any { it.jsonObject["domain"]?.toString()?.contains("provider.example") == true })
        assertTrue(xrOn["outbounds"]!!.jsonArray.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "direct" })
        assertTrue(xrOn["outbounds"]!!.jsonArray.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "block" })

        val rawSb = """
            {
              "outbounds": [
                { "type": "trojan", "tag": "my-proxy", "server": "1.2.3.4", "server_port": 443, "password": "pw" }
              ],
              "route": {
                "rules": [
                  { "action": "sniff" },
                  { "protocol": "dns", "action": "hijack-dns" },
                  { "domain_suffix": ["provider.example"], "outbound": "my-proxy" }
                ]
              }
            }
        """.trimIndent()
        val sbSpec = ProxyOutboundSpec(
            protocol = ProxyProtocol.RAW_SINGBOX,
            name = "Raw SB",
            host = "1.2.3.4",
            port = 443,
            uuidOrPassword = "pw",
            rawFullConfigJson = rawSb,
        )
        val sbOff = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                sbSpec,
                BuildConfigOptions(customRules = listOf(rule), preset = RoutingPreset.ADBLOCK, applyRoutingToRawJson = false),
            ),
        ).jsonObject
        assertTrue(sbOff["route"]!!.jsonObject["rules"]!!.jsonArray.none { it.jsonObject["domain_suffix"]?.toString()?.contains("example.org") == true })
        assertNull(sbOff["route"]!!.jsonObject["rule_set"])

        val sbOn = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                sbSpec,
                BuildConfigOptions(customRules = listOf(rule), preset = RoutingPreset.ADBLOCK, applyRoutingToRawJson = true),
            ),
        ).jsonObject
        val sbOnRules = sbOn["route"]!!.jsonObject["rules"]!!.jsonArray
        val overlayIdx = sbOnRules.indexOfFirst { it.jsonObject["domain_suffix"]?.toString()?.contains("example.org") == true }
        val providerIdx = sbOnRules.indexOfFirst { it.jsonObject["domain_suffix"]?.toString()?.contains("provider.example") == true }
        assertTrue("overlay rule must exist", overlayIdx >= 0)
        assertTrue("provider rule must be preserved", providerIdx >= 0)
        assertTrue("overlay rule must precede provider rule", overlayIdx < providerIdx)
        assertTrue(sbOn["route"]!!.jsonObject["rule_set"]!!.jsonArray.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "geosite-category-ads-all" })
    }

    @Test
    fun t10_semver_abi_selection_and_sha256_fail_closed() = runBlocking {
        // SemVer
        assertTrue(UpdateChecker.isNewerVersion("v1.1.0", "1.0.1"))
        assertTrue(UpdateChecker.isNewerVersion("1.2.0", "1.1.9"))
        assertFalse(UpdateChecker.isNewerVersion("v1.1.0", "1.1.0"))
        assertFalse(UpdateChecker.isNewerVersion("v1.0.0", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("v1.1.0-rc.1", "1.1.0"))
        assertTrue(UpdateChecker.isNewerVersion("v1.2.0-beta.1", "1.1.0"))

        // ABI asset selection
        val assets = listOf(
            GitHubAssetDto("vela-arm64-v8a.apk", "https://example.com/arm64.apk", 100L),
            GitHubAssetDto("vela-armeabi-v7a.apk", "https://example.com/v7a.apk", 90L),
            GitHubAssetDto("vela-universal.apk", "https://example.com/uni.apk", 150L),
            GitHubAssetDto("SHA256SUMS.txt", "https://example.com/SHA256SUMS.txt", 120L),
        )
        assertEquals("vela-arm64-v8a.apk", UpdateChecker.selectApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))?.name)
        assertEquals("vela-armeabi-v7a.apk", UpdateChecker.selectApkAsset(assets, listOf("armeabi-v7a"))?.name)
        assertEquals("vela-universal.apk", UpdateChecker.selectApkAsset(assets, listOf("x86_64"))?.name)

        // SHA256SUMS parser
        val apkBytes = "fake-apk-payload-v110".toByteArray(Charsets.UTF_8)
        val validSha = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }
        val sumsText = "$validSha  ./vela-arm64-v8a.apk\n0000000000000000000000000000000000000000000000000000000000000000 *other.apk\n"
        val parsed = UpdateDownloader.parseSha256Sums(sumsText)
        assertEquals(validSha, parsed["vela-arm64-v8a.apk"])
        assertEquals("0".repeat(64), parsed["other.apk"])

        val server = MockWebServer()
        server.start()
        val tempCache = createTempDirCompat("vela-upd-test")
        try {
            val client = OkHttpClient()
            val downloader = UpdateDownloader(prefsStore = FakePrefsHelper.noop(), sharedOkHttpClient = client)

            // 1. Missing checksumAssetUrl -> fail-closed
            val noSums = AvailableUpdate("1.1.0", "Vela 1.1.0", "", "", "vela-arm64-v8a.apk", server.url("/a.apk").toString(), apkBytes.size.toLong(), null)
            assertTrue(downloader.downloadAndVerify(noSums, tempCache, clientOverride = client, allowInsecureForTest = true).isFailure)

            // 2. Hash mismatch -> fail-closed and file deleted
            server.enqueue(MockResponse().setBody("${"f".repeat(64)}  vela-arm64-v8a.apk\n"))
            server.enqueue(MockResponse().setBody(String(apkBytes, Charsets.UTF_8)))
            val mismatch = noSums.copy(checksumAssetUrl = server.url("/SHA256SUMS.txt").toString())
            val badRes = downloader.downloadAndVerify(mismatch, tempCache, clientOverride = client, allowInsecureForTest = true)
            assertTrue(badRes.isFailure)
            assertEquals(0, File(tempCache, UpdateDownloader.UPDATES_DIR_NAME).listFiles()?.size ?: 0)

            // 3. Valid hash -> succeeds and stores APK in cacheDir/updates/
            server.enqueue(MockResponse().setBody("$validSha  vela-arm64-v8a.apk\n"))
            server.enqueue(MockResponse().setBody(String(apkBytes, Charsets.UTF_8)))
            val okRes = downloader.downloadAndVerify(mismatch, tempCache, clientOverride = client, allowInsecureForTest = true)
            assertTrue("Expected success for matching SHA-256: ${okRes.exceptionOrNull()}", okRes.isSuccess)
            val (file, sha) = okRes.getOrThrow()
            assertEquals(validSha, sha)
            assertTrue(file.exists() && file.parentFile?.name == UpdateDownloader.UPDATES_DIR_NAME)
        } finally {
            tempCache.deleteRecursively()
            server.shutdown()
        }
    }

    private fun createTempDirCompat(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}

private object FakeXrayAssetManager {
    fun noop(): com.velavpn.client.core.vpn.XrayAssetManager {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, com.velavpn.client.core.vpn.XrayAssetManager::class.java) as com.velavpn.client.core.vpn.XrayAssetManager
    }
}

private object FakePrefsHelper {
    fun noop(): com.velavpn.client.data.prefs.AppPrefsStore {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, com.velavpn.client.data.prefs.AppPrefsStore::class.java) as com.velavpn.client.data.prefs.AppPrefsStore
    }
}
