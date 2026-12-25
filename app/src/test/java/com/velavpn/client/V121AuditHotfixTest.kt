package com.velavpn.client

import android.content.pm.PackageManager
import com.google.zxing.common.BitMatrix
import com.velavpn.client.core.connections.ConnectionEvent
import com.velavpn.client.core.connections.ConnectionLogBuffer
import com.velavpn.client.core.connections.QuickRoutingRuleHelper
import com.velavpn.client.core.connections.SingBoxConnectionsPoller
import com.velavpn.client.core.subscription.QrCodeCodec
import com.velavpn.client.core.subscription.SubscriptionDecryptor
import com.velavpn.client.core.vpn.PlatformInterfaceWrapper
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnIpcPayloadStore
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.SplitTunnelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import kotlin.io.path.createTempDirectory

class V121AuditHotfixTest {

    private val ownPkg = "com.velavpn.client"
    private val json = Json { ignoreUnknownKeys = true }

    // ── [P1-1] Fail-closed Split Tunneling INCLUDE_ONLY_SELECTED ──────────────

    @Test
    fun p11IncludeOnlyEmptyListFailsClosedWithoutDisallowingSelf() {
        val disallowed = mutableListOf<String>()
        val allowed = mutableListOf<String>()
        var threw = false
        try {
            PlatformInterfaceWrapper.applySplitTunnelPolicy(
                splitMode = SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                splitPackages = emptyList(),
                extraExcludePackages = listOf("com.extra.app"),
                ownPackageName = ownPkg,
                addAllowed = { allowed.add(it) },
                addDisallowed = { disallowed.add(it); true },
                log = {},
            )
        } catch (e: PlatformInterfaceWrapper.Companion.SplitTunnelConfigurationException) {
            threw = true
            assertEquals(PlatformInterfaceWrapper.INCLUDE_ONLY_EMPTY_ERROR, e.message)
        }
        assertTrue(threw)
        assertTrue(allowed.isEmpty())
        assertTrue(disallowed.isEmpty())
    }

    @Test
    fun p11IncludeOnlyAllMissingThrowsNameNotFoundFailClosed() {
        val disallowed = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var threw = false
        try {
            PlatformInterfaceWrapper.applySplitTunnelPolicy(
                splitMode = SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                splitPackages = listOf("com.missing.one", "com.missing.two"),
                extraExcludePackages = emptyList(),
                ownPackageName = ownPkg,
                addAllowed = { throw PackageManager.NameNotFoundException(it) },
                addDisallowed = { disallowed.add(it); true },
                log = { logs.add(it) },
            )
        } catch (e: PlatformInterfaceWrapper.Companion.SplitTunnelConfigurationException) {
            threw = true
            assertEquals(PlatformInterfaceWrapper.INCLUDE_ONLY_EMPTY_ERROR, e.message)
        }
        assertTrue(threw)
        assertTrue(disallowed.isEmpty())
    }

    @Test
    fun p11IncludeOnlyPartialMatchAppliesInstalledAndLogsMissing() {
        val allowed = mutableListOf<String>()
        val disallowed = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val installed = setOf("com.installed.app")

        PlatformInterfaceWrapper.applySplitTunnelPolicy(
            splitMode = SplitTunnelMode.INCLUDE_ONLY_SELECTED,
            splitPackages = listOf("com.installed.app", "com.missing.app"),
            extraExcludePackages = listOf("com.ignored.extra"),
            ownPackageName = ownPkg,
            addAllowed = { pkg ->
                if (pkg !in installed) throw PackageManager.NameNotFoundException(pkg)
                allowed.add(pkg)
            },
            addDisallowed = { disallowed.add(it); true },
            log = { logs.add(it) },
        )

        assertEquals(listOf("com.installed.app"), allowed)
        assertTrue(disallowed.isEmpty())
        assertTrue(logs.any { it.contains("com.missing.app") })
    }

    @Test
    fun p11IncludeOnlySkipsOwnPackageWithWarning() {
        val allowed = mutableListOf<String>()
        val logs = mutableListOf<String>()

        // Self-only list fails closed after skipping ownPkg
        var threw = false
        try {
            PlatformInterfaceWrapper.applySplitTunnelPolicy(
                splitMode = SplitTunnelMode.INCLUDE_ONLY_SELECTED,
                splitPackages = listOf(ownPkg),
                extraExcludePackages = emptyList(),
                ownPackageName = ownPkg,
                addAllowed = { allowed.add(it) },
                addDisallowed = { error("Must never disallow in INCLUDE_ONLY_SELECTED") },
                log = { logs.add(it) },
            )
        } catch (_: PlatformInterfaceWrapper.Companion.SplitTunnelConfigurationException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(allowed.isEmpty())
        assertTrue(logs.any { it.contains("skipping own package") && it.contains(ownPkg) })

        // Self + valid app skips self and applies valid app
        logs.clear()
        PlatformInterfaceWrapper.applySplitTunnelPolicy(
            splitMode = SplitTunnelMode.INCLUDE_ONLY_SELECTED,
            splitPackages = listOf(ownPkg, "com.browser.app"),
            extraExcludePackages = emptyList(),
            ownPackageName = ownPkg,
            addAllowed = { allowed.add(it) },
            addDisallowed = { error("Must never disallow in INCLUDE_ONLY_SELECTED") },
            log = { logs.add(it) },
        )
        assertEquals(listOf("com.browser.app"), allowed)
        assertTrue(logs.any { it.contains("skipping own package") })
    }

    // ── [P1-2 + P2-7] Safe atomic VpnIpcPayloadStore ──────────────────────────

    @Test
    fun p12IpcPayloadStoreRoundTripTraversalPrefixLimitsAndTmpCleanup() {
        val baseDir = createTempDirectory("vela_ipc_v121").toFile()
        try {
            // Round-trip returns safe file name matching prefix_<uuid>.json
            val payload = """{"outbound":"test"}"""
            val cfgFile = VpnIpcPayloadStore.writePayload(baseDir, "cfg", payload)
            assertTrue(VpnIpcPayloadStore.isSafePayloadFileName(cfgFile.name))
            assertTrue(cfgFile.name.startsWith("cfg_"))
            assertFalse(cfgFile.name.contains('/'))
            assertFalse(cfgFile.name.contains('\\'))
            assertEquals(payload, VpnIpcPayloadStore.readAndDelete(baseDir, cfgFile.name))
            assertFalse(cfgFile.exists())

            // Allowed prefixes fo and wcfg
            val foFile = VpnIpcPayloadStore.writePayload(baseDir, "fo", "{}")
            val wcfgFile = VpnIpcPayloadStore.writePayload(baseDir, "wcfg", "{}")
            assertEquals("{}", VpnIpcPayloadStore.readAndDelete(baseDir, foFile.name))
            assertEquals("{}", VpnIpcPayloadStore.readAndDelete(baseDir, wcfgFile.name))

            // Disallowed prefix rejected on write and read
            var badPrefixThrew = false
            try {
                VpnIpcPayloadStore.writePayload(baseDir, "evil", "{}")
            } catch (_: IllegalArgumentException) {
                badPrefixThrew = true
            }
            assertTrue(badPrefixThrew)
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "evil_1234.json"))
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "runtime_state.json"))

            // Path traversal rejected without touching files outside ipc/
            val outsideFile = File(baseDir, "prefs.xml").apply { writeText("secret") }
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "../prefs.xml"))
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "/etc/hosts"))
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "cfg_..abc.json"))
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "cfg_a/b.json"))
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, "cfg_a\\b.json"))
            assertTrue(outsideFile.exists())

            // Exceeding maxBytes rejected on write
            var overLimitThrew = false
            try {
                VpnIpcPayloadStore.writePayload(baseDir, "cfg", "123456789", maxBytes = 8)
            } catch (_: IllegalArgumentException) {
                overLimitThrew = true
            }
            assertTrue(overLimitThrew)

            // Exceeding maxBytes rejected and cleaned on read
            val ipcDir = File(baseDir, VpnIpcPayloadStore.DIR_NAME).apply { mkdirs() }
            val oversized = File(ipcDir, "cfg_11111111-2222-3333-4444-555555555555.json").apply {
                writeText("0123456789abcdef")
            }
            assertNull(VpnIpcPayloadStore.readAndDelete(baseDir, oversized.name, maxBytes = 8))
            assertFalse(oversized.exists())

            // Cleanup deletes stale payload and orphan .tmp, preserves fresh files and runtime_state.json
            val now = System.currentTimeMillis()
            val oldTime = now - 10L * 60_000L
            val staleTmp = File(ipcDir, "cfg_orphan.json.tmp").apply {
                writeText("partial")
                setLastModified(oldTime)
            }
            val staleJson = File(ipcDir, "cfg_old.json").apply {
                writeText("{}")
                setLastModified(oldTime)
            }
            val runtimeState = File(ipcDir, "runtime_state.json").apply {
                writeText("{}")
                setLastModified(oldTime)
            }
            val freshTmp = File(ipcDir, "cfg_fresh.json.tmp").apply {
                writeText("active")
                setLastModified(now)
            }
            VpnIpcPayloadStore.cleanupStalePayloads(ipcDir, nowMs = now, maxAgeMs = 5L * 60_000L)
            assertFalse(staleTmp.exists())
            assertFalse(staleJson.exists())
            assertTrue(runtimeState.exists())
            assertTrue(freshTmp.exists())
        } finally {
            baseDir.deleteRecursively()
        }
    }

    // ── [P2-1 + P2-5] QrCodeCodec limits & downsampling ───────────────────────

    @Test
    fun p21QrCodeCodecPayloadLimitDownsamplingAndCorruptInput() {
        assertEquals(4096, QrCodeCodec.MAX_QR_DECODE_PAYLOAD_BYTES)
        assertTrue(QrCodeCodec.isPayloadWithinDecodeLimit("a".repeat(4096)))
        assertFalse(QrCodeCodec.isPayloadWithinDecodeLimit("a".repeat(4097)))
        // Multi-byte UTF-8 check: 2049 Cyrillic chars = 4098 UTF-8 bytes > 4096
        assertFalse(QrCodeCodec.isPayloadWithinDecodeLimit("я".repeat(2049)))

        // 8000x6000 -> inSampleSize 8 -> decoded dims 1000x750 <= 1600
        val sample = QrCodeCodec.calculateInSampleSize(8000, 6000, maxDimPx = QrCodeCodec.MAX_GALLERY_DIMENSION_PX)
        assertEquals(8, sample)
        assertTrue(8000 / sample <= QrCodeCodec.MAX_GALLERY_DIMENSION_PX)
        assertTrue(6000 / sample <= QrCodeCodec.MAX_GALLERY_DIMENSION_PX)

        // Dimension guard rejects > 1600x1600 and invalid sizes
        assertTrue(QrCodeCodec.validateDecodeDimensions(1600, 1600))
        assertFalse(QrCodeCodec.validateDecodeDimensions(1601, 1600))
        assertFalse(QrCodeCodec.validateDecodeDimensions(0, 100))
        assertFalse(QrCodeCodec.validateDecodeDimensions(-10, 100))
        assertFalse(QrCodeCodec.validateDecodeDimensions(Int.MAX_VALUE, 2))

        // Empty/corrupt BitMatrix returns null cleanly without throwing
        assertNull(QrCodeCodec.decodeBitMatrix(BitMatrix(32, 32)))
        assertNull(QrCodeCodec.decodeBitMatrix(BitMatrix(2000, 2000)))
    }

    // ── [P2-2 + P2-6] SingBoxConnectionsPoller cancellation & generation ──────

    @Test
    fun p22ConnectionsPollerCancelsInFlightCallAndDropsStaleEvents() = runBlocking {
        val server = MockWebServer()
        val reqCount = AtomicInteger(0)
        val firstRequestStarted = CountDownLatch(1)
        val allowFirstResponse = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = reqCount.incrementAndGet()
                return if (n == 1) {
                    firstRequestStarted.countDown()
                    allowFirstResponse.await(2, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(200).setBody(
                        """{"connections":[{"id":"stale-1","metadata":{"network":"tcp","host":"stale.example.com","destinationPort":"443"},"chains":["proxy-out"]}]}""",
                    )
                } else {
                    MockResponse().setResponseCode(200).setBody(
                        """{"connections":[{"id":"fresh-1","metadata":{"network":"tcp","host":"fresh.example.com","destinationPort":"443"},"chains":["proxy-out"]}]}""",
                    )
                }
            }
        }
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val events = CopyOnWriteArrayList<ConnectionEvent>()
            val poller = SingBoxConnectionsPoller(
                okHttpClient = OkHttpClient(),
                endpointUrl = server.url("/connections").toString(),
                pollIntervalMs = 5_000L,
                readTimeoutMs = 5_000L,
                eventSink = { events.add(it) },
            )

            // Generation 1: block mid-flight, then stop & immediately start generation 2
            poller.start(scope)
            assertTrue("First request should start", firstRequestStarted.await(3, TimeUnit.SECONDS))
            poller.stop()
            allowFirstResponse.countDown()

            poller.start(scope)
            val deadline = System.currentTimeMillis() + 3_000L
            while (events.none { it.host == "fresh.example.com" } && System.currentTimeMillis() < deadline) {
                delay(25L)
            }
            poller.stop()
            delay(100L)

            assertTrue("Expected fresh event from gen 2", events.any { it.host == "fresh.example.com" })
            assertTrue("Stale event from cancelled gen 1 must not be emitted", events.none { it.host == "stale.example.com" })
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    // ── [P2-3] Strict QuickRoutingRuleHelper validation ───────────────────────

    @Test
    fun p23QuickRoutingRuleHelperValidatesIpCidrAndDomainStrictly() {
        // Valid IPv4 / IPv6
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("1.2.3.4", RoutingMatchType.IP_CIDR),
            QuickRoutingRuleHelper.normalizeTarget("1.2.3.4"),
        )
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("2001:db8::1", RoutingMatchType.IP_CIDR),
            QuickRoutingRuleHelper.normalizeTarget("2001:DB8::1"),
        )
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("::1", RoutingMatchType.IP_CIDR),
            QuickRoutingRuleHelper.normalizeTarget("::1"),
        )

        // Valid CIDRs
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("192.168.1.0/24", RoutingMatchType.IP_CIDR),
            QuickRoutingRuleHelper.normalizeTarget("192.168.1.0/24"),
        )
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("2001:db8::/32", RoutingMatchType.IP_CIDR),
            QuickRoutingRuleHelper.normalizeTarget("2001:db8::/32"),
        )

        // Invalid CIDRs & family mismatches
        assertNull(QuickRoutingRuleHelper.normalizeTarget("1.2.3.4/33"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("2001:db8::/129"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("1.2.3.4/-1"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("1.2.3.4/128"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("notip/24"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("1.2.3.4/24/32"))

        // Valid ASCII & IDN domains
        assertEquals(
            QuickRoutingRuleHelper.NormalizedTarget("example.com", RoutingMatchType.DOMAIN_SUFFIX),
            QuickRoutingRuleHelper.normalizeTarget("  EXAMPLE.COM "),
        )
        val idn = QuickRoutingRuleHelper.normalizeTarget("пример.рф")
        assertNotNull(idn)
        assertEquals(RoutingMatchType.DOMAIN_SUFFIX, idn!!.matchType)
        assertTrue(idn.pattern.startsWith("xn--"))

        // Malformed strings rejected
        assertNull(QuickRoutingRuleHelper.normalizeTarget(""))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("   "))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("bad domain"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("http://a.com/x"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("..evil"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget(".evil.com"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("evil..com"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("999.999.999.999"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("a".repeat(64) + ".com"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget(("a".repeat(50) + ".").repeat(6) + "com"))
        assertNull(QuickRoutingRuleHelper.normalizeTarget("bad\n.com"))
    }

    // ── [P2-4] VpnIpcBridge sessionGeneration, requestId & retry logic ────────

    @Test
    fun p24IpcBridgeHandlesColdStartStaleBroadcastsAndDeadWorker() = runBlocking {
        // Stale sessionGeneration rejected
        assertFalse(
            VpnIpcBridge.shouldAcceptIncomingStatus(
                incomingStatus = VpnStatus.DISCONNECTED,
                incomingCore = CoreType.XRAY,
                incomingSessionGen = 4L,
                currentSessionGen = 5L,
                incomingRequestId = 0L,
                expectedRequestId = 0L,
                currentStatus = VpnStatus.CONNECTED,
                activeCore = CoreType.XRAY,
            ),
        )
        // Wrong requestId rejected
        assertFalse(
            VpnIpcBridge.shouldAcceptIncomingStatus(
                incomingStatus = VpnStatus.CONNECTED,
                incomingCore = CoreType.SING_BOX,
                incomingSessionGen = 5L,
                currentSessionGen = 5L,
                incomingRequestId = 99L,
                expectedRequestId = 100L,
                currentStatus = VpnStatus.CONNECTED,
                activeCore = CoreType.SING_BOX,
            ),
        )
        // Current sessionGeneration & matching requestId accepted
        assertTrue(
            VpnIpcBridge.shouldAcceptIncomingStatus(
                incomingStatus = VpnStatus.CONNECTED,
                incomingCore = CoreType.SING_BOX,
                incomingSessionGen = 5L,
                currentSessionGen = 5L,
                incomingRequestId = 100L,
                expectedRequestId = 100L,
                currentStatus = VpnStatus.CONNECTED,
                activeCore = CoreType.SING_BOX,
            ),
        )

        // Slow cold start: attempt 1 times out, attempt 2 succeeds -> do NOT reset
        val sentReqs = mutableListOf<Long>()
        val shouldResetColdStart = VpnIpcBridge.verifyStateWithRetries(
            hydratedStatus = VpnStatus.CONNECTED,
            retryTimeoutsMs = longArrayOf(10L, 10L),
            sendQuery = { sentReqs.add(it) },
            awaitReply = { _, _ -> sentReqs.size == 2 },
            isWorkerAlive = { false },
        )
        assertEquals(2, sentReqs.size)
        assertFalse(shouldResetColdStart)

        // Dead worker after exhausting both attempts -> reset to DISCONNECTED
        val shouldResetDead = VpnIpcBridge.verifyStateWithRetries(
            hydratedStatus = VpnStatus.CONNECTED,
            retryTimeoutsMs = longArrayOf(10L, 10L),
            sendQuery = {},
            awaitReply = { _, _ -> false },
            isWorkerAlive = { false },
        )
        assertTrue(shouldResetDead)

        // Timeouts with live :vpn process -> keep CONNECTED
        val shouldResetAlive = VpnIpcBridge.verifyStateWithRetries(
            hydratedStatus = VpnStatus.CONNECTED,
            retryTimeoutsMs = longArrayOf(10L, 10L),
            sendQuery = {},
            awaitReply = { _, _ -> false },
            isWorkerAlive = { true },
        )
        assertFalse(shouldResetAlive)

        // Backward compat for v1.0.x–v1.2.0 persisted JSON without new fields
        val legacyJson = """{"status":"CONNECTED","nodeId":7,"nodeName":"FI","coreType":"SING_BOX"}"""
        val decoded = json.decodeFromString(VpnIpcBridge.PersistedRuntimeState.serializer(), legacyJson)
        assertEquals(0L, decoded.sessionGeneration)
        assertEquals(0L, decoded.lastHeartbeatAtMs)
    }

    // ── [P2-8] ConnectionTracker grouping by host + outbound + network + port ─

    @Test
    fun p28ConnectionTrackerKeepsDistinctPortsAndNetworks() {
        val buffer = ConnectionLogBuffer(maxSize = 50)
        buffer.record("example.com", 53, "UDP", "PROXY", "proxy-out", "sing-box")
        buffer.record("example.com", 443, "TCP", "PROXY", "proxy-out", "sing-box")
        buffer.record("example.com", 443, "UDP", "PROXY", "proxy-out", "sing-box")
        buffer.record("example.com", 443, "TCP", "PROXY", "proxy-out", "sing-box")

        val events = buffer.events.value
        assertEquals(3, events.size)

        val tcp443 = events.first { it.port == 443 && it.network == "TCP" }
        val udp443 = events.first { it.port == 443 && it.network == "UDP" }
        val udp53 = events.first { it.port == 53 && it.network == "UDP" }
        assertEquals(2, tcp443.hitCount)
        assertEquals(1, udp443.hitCount)
        assertEquals(1, udp53.hitCount)
    }

    // ── [P2-9] SubscriptionDecryptor deterministic test vectors ───────────────

    @Test
    fun p29SubscriptionDecryptorDeterministicVectors() {
        val key = "v121-high-entropy-test-key-0123456789abcdef"
        val expectedPlain = "vless://11111111-2222-3333-4444-555555555555@example.com:443#Vela"
        val vectorB64 =
            "AAECAwQFBgcICQoLSY/+bjqWJmwpYAvnEwuyTYpZ5apSMZdY10/Wh991NTf75c7gyXJkD3nJ6CWrs/fvdOzJG/2NQWR3VH8nDpU5mWUxkWuI6dhBMnnI9jf+cLtO"

        // Successful decryption (direct envelope and myvpn://crypt/ wrapper)
        assertEquals(expectedPlain, SubscriptionDecryptor.decryptPayload("AES256GCM:$vectorB64", key))
        assertEquals(expectedPlain, SubscriptionDecryptor.decryptReference("myvpn://crypt/AES256GCM:$vectorB64", key))

        // myvpn://crypt/base64: passthrough
        val plainB64 = Base64.getEncoder().encodeToString(expectedPlain.toByteArray(Charsets.UTF_8))
        assertEquals(expectedPlain, SubscriptionDecryptor.decryptReference("myvpn://crypt/base64:$plainB64"))

        // Wrong key fails with AEADBadTagException
        var wrongKeyFailed = false
        try {
            SubscriptionDecryptor.decryptPayload("AES256GCM:$vectorB64", "wrong-key-value-0000000000000000")
        } catch (_: AEADBadTagException) {
            wrongKeyFailed = true
        }
        assertTrue(wrongKeyFailed)

        // Single flipped byte in ciphertext/tag fails with AEADBadTagException
        val tamperedBytes = Base64.getDecoder().decode(vectorB64)
        tamperedBytes[tamperedBytes.lastIndex] = (tamperedBytes.last().toInt() xor 0x01).toByte()
        val tamperedB64 = Base64.getEncoder().encodeToString(tamperedBytes)
        var tamperFailed = false
        try {
            SubscriptionDecryptor.decryptPayload("AES256GCM:$tamperedB64", key)
        } catch (_: AEADBadTagException) {
            tamperFailed = true
        }
        assertTrue(tamperFailed)

        // Corrupt Base64 fails with IllegalArgumentException
        var corruptB64Failed = false
        try {
            SubscriptionDecryptor.decryptPayload("AES256GCM:!!!not-base64!!!", key)
        } catch (_: IllegalArgumentException) {
            corruptB64Failed = true
        }
        assertTrue(corruptB64Failed)
    }
}
