package com.velavpn.client

import android.os.DeadObjectException
import android.os.RemoteException
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupTunnelSettingsDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.vpn.BoundXrayDelayClient
import com.velavpn.client.core.vpn.ServerPingTester
import com.velavpn.client.core.vpn.XrayDelayClient
import com.velavpn.client.core.vpn.XrayWorkerBindingHandle
import com.velavpn.client.core.vpn.XrayWorkerConnector
import com.velavpn.client.data.prefs.PingMode
import com.velavpn.client.data.prefs.XrayTunEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class V130DecommissionTests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun legacyXrayTunEngineValuesNormalizeToVelaTun() {
        val legacyValues = listOf(
            null,
            "",
            "   ",
            "HEV_SOCKS5",
            "hev-socks5-tunnel",
            "libv2ray",
            "XRAY_HEV",
            "VELA_TUN",
            "unknown_future_engine",
        )
        for (raw in legacyValues) {
            assertEquals(
                "Expected '$raw' to normalize to VELA_TUN",
                XrayTunEngine.VELA_TUN,
                XrayTunEngine.normalize(raw),
            )
        }
        assertEquals(listOf(XrayTunEngine.VELA_TUN), XrayTunEngine.entries)
    }

    @Test
    fun legacyBackupDtoNormalizesHevSocks5AndLibv2rayToVelaTun() {
        for (legacyEngine in listOf("HEV_SOCKS5", "hev-socks5-tunnel", "libv2ray", "XRAY_HEV")) {
            val dto = VelaBackupDto(
                schemaVersion = 1,
                appName = "Vela",
                tunnelSettings = BackupTunnelSettingsDto(
                    xrayTunEngine = legacyEngine,
                    velaTunStackMode = "GVISOR",
                ),
            )
            val encoded = BackupCodec.encodeBackup(dto, json)
            assertTrue(encoded.contains(legacyEngine))

            val decoded = BackupCodec.decodeBackup(encoded, json)
            assertTrue("Backup decode failed for $legacyEngine: ${decoded.exceptionOrNull()}", decoded.isSuccess)
            val restored = decoded.getOrThrow()
            assertEquals(
                "Backup with '$legacyEngine' must normalize to VELA_TUN",
                "VELA_TUN",
                restored.tunnelSettings.xrayTunEngine,
            )
            assertEquals("GVISOR", restored.tunnelSettings.velaTunStackMode)
        }
    }

    @Test
    fun boundXrayDelayClientReusesSingleBindingForBatchAndUnbindsWhenIdle() = runBlocking {
        val bindCount = AtomicInteger(0)
        val unbindCount = AtomicInteger(0)
        val callCount = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob())
        try {
            val connector = object : XrayWorkerConnector {
                override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle {
                    bindCount.incrementAndGet()
                    return object : XrayWorkerBindingHandle {
                        @Volatile
                        override var isAlive: Boolean = true

                        override fun measureDelayBlocking(configJson: String, testUrl: String): Long {
                            val n = callCount.incrementAndGet()
                            return 20L + n
                        }

                        override fun unbind() {
                            isAlive = false
                            unbindCount.incrementAndGet()
                        }
                    }
                }
            }

            val client = BoundXrayDelayClient(
                connector = connector,
                bindTimeoutMs = 1_000L,
                idleUnbindDelayMs = 80L,
                maxConcurrency = 4,
                idleScope = scope,
            )

            val results = (1..50).map { idx ->
                async {
                    client.measureDelay("""{"tag":"node-$idx"}""", "https://example.com/204", 2_000)
                }
            }.awaitAll()

            assertEquals(50, results.size)
            assertTrue("All 50 results must be positive", results.all { it > 0L })
            assertEquals("Batch of 50 pings must bind only once", 1, bindCount.get())
            assertEquals(50, callCount.get())
            assertEquals("Must stay bound during active batch", 0, unbindCount.get())

            delay(250L)
            assertEquals("Must unbind once after idle delay", 1, unbindCount.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun boundXrayDelayClientHandlesDeadObjectRetryRemoteExceptionCancellationAndErrors() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            // 1. DeadObjectException triggers one reconnect retry (when not stubbed by android.jar).
            val deadObjStubbed = try {
                DeadObjectException("test")
                false
            } catch (_: RuntimeException) {
                true
            }
            if (!deadObjStubbed) {
                val bindAttempts = AtomicInteger(0)
                val deadConnector = object : XrayWorkerConnector {
                    override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle {
                        val attempt = bindAttempts.incrementAndGet()
                        return object : XrayWorkerBindingHandle {
                            override val isAlive: Boolean = true
                            override fun measureDelayBlocking(configJson: String, testUrl: String): Long {
                                if (attempt == 1) throw DeadObjectException("worker died")
                                return 77L
                            }

                            override fun unbind() = Unit
                        }
                    }
                }
                val retryClient = BoundXrayDelayClient(
                    connector = deadConnector,
                    idleUnbindDelayMs = 5_000L,
                    idleScope = scope,
                )
                assertEquals(77L, retryClient.measureDelay("""{"outbounds":[]}""", "https://example.com", 2_000))
                assertEquals(2, bindAttempts.get())
                retryClient.unbindIfIdle()
            }

            // 2. RemoteException returns -1L cleanly (when not stubbed by android.jar).
            val remoteStubbed = try {
                RemoteException("test")
                false
            } catch (_: RuntimeException) {
                true
            }
            if (!remoteStubbed) {
                val remoteConnector = object : XrayWorkerConnector {
                    override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle = object : XrayWorkerBindingHandle {
                        override val isAlive: Boolean = true
                        override fun measureDelayBlocking(configJson: String, testUrl: String): Long =
                            throw RemoteException("ipc boom")

                        override fun unbind() = Unit
                    }
                }
                val remoteClient = BoundXrayDelayClient(
                    connector = remoteConnector,
                    idleUnbindDelayMs = 5_000L,
                    idleScope = scope,
                )
                assertEquals(-1L, remoteClient.measureDelay("""{"outbounds":[]}""", "https://example.com", 2_000))
                remoteClient.unbindIfIdle()
            }

            // 3. CancellationException must propagate, never be swallowed.
            val cancelConnector = object : XrayWorkerConnector {
                override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle = object : XrayWorkerBindingHandle {
                    override val isAlive: Boolean = true
                    override fun measureDelayBlocking(configJson: String, testUrl: String): Long =
                        throw CancellationException("cancelled")

                    override fun unbind() = Unit
                }
            }
            val cancelClient = BoundXrayDelayClient(
                connector = cancelConnector,
                idleUnbindDelayMs = 5_000L,
                idleScope = scope,
            )
            var cancelled = false
            try {
                cancelClient.measureDelay("""{"outbounds":[]}""", "https://example.com", 2_000)
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("CancellationException must propagate", cancelled)
            cancelClient.unbindIfIdle()

            // 4. java.lang.Error must NOT be swallowed.
            val errorConnector = object : XrayWorkerConnector {
                override suspend fun bind(timeoutMs: Long): XrayWorkerBindingHandle = object : XrayWorkerBindingHandle {
                    override val isAlive: Boolean = true
                    override fun measureDelayBlocking(configJson: String, testUrl: String): Long =
                        throw AssertionError("fatal jvm error")

                    override fun unbind() = Unit
                }
            }
            val errorClient = BoundXrayDelayClient(
                connector = errorConnector,
                idleUnbindDelayMs = 5_000L,
                idleScope = scope,
            )
            var errorPropagated = false
            try {
                errorClient.measureDelay("""{"outbounds":[]}""", "https://example.com", 2_000)
            } catch (_: AssertionError) {
                errorPropagated = true
            }
            assertTrue("Error must propagate out of BoundXrayDelayClient", errorPropagated)
            errorClient.unbindIfIdle()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun serverPingTesterUsesInjectedAidlClientForXrayUrlTest() = runBlocking {
        var capturedConfig: String? = null
        var capturedUrl: String? = null
        val fakeClient = object : XrayDelayClient {
            override suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long {
                capturedConfig = configJson
                capturedUrl = testUrl
                return 142L
            }
        }
        val tester = ServerPingTester(
            xrayAssetManager = fakeXrayAssetManager(),
            delayClient = fakeClient,
        )
        val spec = ProxyOutboundSpec(
            protocol = ProxyProtocol.VLESS,
            name = "Test-VLESS",
            host = "example.com",
            port = 443,
            uuidOrPassword = "11111111-1111-1111-1111-111111111111",
        )
        val delayMs = tester.measureNodeDelayMs(spec, PingMode.URL_TEST, testUrl = "https://www.gstatic.com/generate_204")
        assertEquals(142, delayMs)
        assertTrue(!capturedConfig.isNullOrBlank() && capturedConfig!!.contains("example.com"))
        assertEquals("https://www.gstatic.com/generate_204", capturedUrl)

        val failingTester = ServerPingTester(
            xrayAssetManager = fakeXrayAssetManager(),
            delayClient = object : XrayDelayClient {
                override suspend fun measureDelay(configJson: String, testUrl: String, timeoutMs: Int): Long = -1L
            },
        )
        assertNull(failingTester.measureNodeDelayMs(spec, PingMode.URL_TEST))
    }

    @Test
    fun manifestBuildGradleProguardAndServerPingTesterHaveNoLegacyReferences() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repo root")

        val manifest = File(repoRoot, "app/src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        val gradle = File(repoRoot, "app/build.gradle.kts").readText(Charsets.UTF_8)
        val proguard = File(repoRoot, "app/proguard-rules.pro").readText(Charsets.UTF_8)
        val pingTester = File(repoRoot, "app/src/main/java/com/velavpn/client/core/vpn/ServerPingTester.kt")
            .readText(Charsets.UTF_8)

        val forbidden = listOf(
            "libv2ray",
            "Libv2ray",
            "libgojni",
            "TProxyService",
            "XrayCoreEngine",
            "hev-socks5-tunnel",
        )
        for (token in forbidden) {
            assertFalse("AndroidManifest.xml must not reference $token", manifest.contains(token))
            assertFalse("app/build.gradle.kts must not reference $token", gradle.contains(token))
            assertFalse("app/proguard-rules.pro must not reference $token", proguard.contains(token))
            assertFalse("ServerPingTester.kt must not reference $token", pingTester.contains(token))
        }
        assertFalse(
            "ServerPingTester.kt must not load velatunjni directly in UI process",
            pingTester.contains("System.loadLibrary"),
        )
        assertFalse(
            "ServerPingTester.kt must not import velatun bindings in UI process",
            pingTester.contains("import velatun."),
        )
        assertFalse(
            "Legacy libhev-socks5-tunnel.so must be deleted (arm64-v8a)",
            File(repoRoot, "app/src/main/jniLibs/arm64-v8a/libhev-socks5-tunnel.so").exists(),
        )
        assertFalse(
            "Legacy libhev-socks5-tunnel.so must be deleted (armeabi-v7a)",
            File(repoRoot, "app/src/main/jniLibs/armeabi-v7a/libhev-socks5-tunnel.so").exists(),
        )
        assertFalse(
            "Legacy XrayCoreEngine.kt must be deleted",
            File(repoRoot, "app/src/main/java/com/velavpn/client/core/vpn/XrayCoreEngine.kt").exists(),
        )
        assertFalse(
            "Legacy TProxyService.kt must be deleted",
            File(repoRoot, "app/src/main/java/com/v2ray/ang/service/TProxyService.kt").exists(),
        )
    }

    private fun fakeXrayAssetManager(): com.velavpn.client.core.vpn.XrayAssetManager {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, com.velavpn.client.core.vpn.XrayAssetManager::class.java)
            as com.velavpn.client.core.vpn.XrayAssetManager
    }
}
