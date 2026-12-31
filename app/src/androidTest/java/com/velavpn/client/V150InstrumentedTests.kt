package com.velavpn.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.service.quicksettings.TileService
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.QrCodeCodec
import com.velavpn.client.core.vpn.SingBoxWorkerService
import com.velavpn.client.core.vpn.VelaVpnService
import com.velavpn.client.core.vpn.VpnIpcPayloadStore
import com.velavpn.client.core.vpn.XrayWorkerService
import com.velavpn.client.data.db.AppDatabase
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.db.ServerNodeEntity
import com.velavpn.client.data.db.SubscriptionEntity
import com.velavpn.client.ui.MainActivity
import com.velavpn.client.ui.components.BadgeInfo
import com.velavpn.client.ui.components.VelaGroupedCard
import com.velavpn.client.ui.components.VelaServerFlagBadge
import com.velavpn.client.ui.components.VelaSwitch
import com.velavpn.client.ui.theme.VelaColors
import com.velavpn.client.ui.theme.VelaTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Instrumented Android tests for v1.5.0 Track C.
 * Designed to run on x86_64 emulators without loading arm64 native .so libraries
 * and without requiring live internet connectivity.
 */
@RunWith(AndroidJUnit4::class)
class V150InstrumentedTests {

    @get:Rule
    val composeRule = createComposeRule()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Suppress("DEPRECATION")
    private fun getServiceInfo(pkg: PackageManager, cls: Class<*>) =
        pkg.getServiceInfo(ComponentName(context(), cls), PackageManager.GET_META_DATA)

    // 1. Manifest & process isolation (PackageManager)
    @Test
    @Suppress("DEPRECATION")
    fun manifestAndProcessIsolationMatchSpecification() {
        val ctx = context()
        val pm = ctx.packageManager
        val pkgName = ctx.packageName

        // MainActivity resolves ACTION_QS_TILE_PREFERENCES
        val qsIntent = Intent(TileService.ACTION_QS_TILE_PREFERENCES).apply {
            setPackage(pkgName)
        }
        val resolved = pm.resolveActivity(qsIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertNotNull("MainActivity must resolve ACTION_QS_TILE_PREFERENCES", resolved)
        assertEquals(MainActivity::class.java.name, resolved!!.activityInfo.name)

        // VelaVpnService runs in :vpn, requires BIND_VPN_SERVICE, and supports Always-On
        val vpnInfo = getServiceInfo(pm, VelaVpnService::class.java)
        assertEquals("$pkgName:vpn", vpnInfo.processName)
        assertEquals("android.permission.BIND_VPN_SERVICE", vpnInfo.permission)
        assertNotNull("VelaVpnService metadata must be present", vpnInfo.metaData)
        assertTrue(
            "VelaVpnService must declare SUPPORTS_ALWAYS_ON=true",
            vpnInfo.metaData.getBoolean("android.net.VpnService.SUPPORTS_ALWAYS_ON", false),
        )

        // Worker services run in isolated processes
        val xrayInfo = getServiceInfo(pm, XrayWorkerService::class.java)
        assertEquals("$pkgName:xray", xrayInfo.processName)

        val singBoxInfo = getServiceInfo(pm, SingBoxWorkerService::class.java)
        assertEquals("$pkgName:singbox", singBoxInfo.processName)
    }

    // 2. VpnIpcPayloadStore on real Android filesystem (context.filesDir)
    @Test
    fun vpnIpcPayloadStoreRoundTripAndSecurityChecksOnFilesDir() {
        val testBase = File(context().filesDir, "ipc_android_test_${UUID.randomUUID()}")
        try {
            val prefixes = listOf("cfg", "fo", "wcfg")
            for (prefix in prefixes) {
                val payload = """{"prefix":"$prefix","ts":12345,"ok":true}"""
                val written = VpnIpcPayloadStore.writePayload(testBase, prefix, payload)
                assertTrue("Written file must exist: ${written.name}", written.exists())
                assertTrue(written.name.startsWith("${prefix}_"))
                assertTrue(written.name.endsWith(".json"))

                // No leftover .tmp file after atomic rename
                val ipcDir = File(testBase, VpnIpcPayloadStore.DIR_NAME)
                val tmpFiles = ipcDir.listFiles { f -> f.name.endsWith(".tmp") }.orEmpty()
                assertTrue("No .tmp files should remain after writePayload", tmpFiles.isEmpty())

                // readAndDelete returns exact content and deletes the payload file
                val readBack = VpnIpcPayloadStore.readAndDelete(testBase, written.name)
                assertEquals(payload, readBack)
                assertFalse("Payload file must be deleted after readAndDelete", written.exists())
                assertNull("Second readAndDelete must return null", VpnIpcPayloadStore.readAndDelete(testBase, written.name))
            }

            // Path traversal and disallowed names are rejected
            assertNull(VpnIpcPayloadStore.readAndDelete(testBase, "../prefs.xml"))
            assertNull(VpnIpcPayloadStore.readAndDelete(testBase, "../../shared_prefs/secret.xml"))
            assertNull(VpnIpcPayloadStore.readAndDelete(testBase, "/etc/hosts"))
            assertNull(VpnIpcPayloadStore.readAndDelete(testBase, "cfg_../evil.json"))
            assertNull(VpnIpcPayloadStore.readAndDelete(testBase, "bad_1234.json"))
            assertFalse(VpnIpcPayloadStore.isSafePayloadFileName("evil_1234.json"))

            var prefixRejected = false
            try {
                VpnIpcPayloadStore.writePayload(testBase, "bad", "{}")
            } catch (_: IllegalArgumentException) {
                prefixRejected = true
            }
            assertTrue("Disallowed prefix must throw IllegalArgumentException", prefixRejected)
        } finally {
            testBase.deleteRecursively()
        }
    }

    // 3. Room in-memory DB: ServerNode (WireGuard + AmneziaWG) and routing_rules
    @Test
    fun roomPersistsAmneziaWgServerNodeAndRoutingRules() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val subId = db.subscriptionDao().insert(
                SubscriptionEntity(
                    url = "https://example.invalid/sub",
                    title = "Test Sub",
                ),
            )

            val awgSpec = ProxyOutboundSpec(
                protocol = ProxyProtocol.WIREGUARD,
                name = "AWG Test",
                host = "awg.example.com",
                port = 51821,
                uuidOrPassword = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
                network = "udp",
                wgPublicKey = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=",
                wgPreSharedKey = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMDAwM=",
                wgAddress = listOf("10.8.1.2/32"),
                wgDns = listOf("1.1.1.1"),
                wgAllowedIps = listOf("0.0.0.0/0", "::/0"),
                wgMtu = 1360,
                wgKeepAlive = 20,
                wgJc = 4,
                wgJmin = 40,
                wgJmax = 70,
                wgS1 = 15,
                wgS2 = 25,
                wgH1 = 123456789L,
                wgH2 = 223456789L,
                wgH3 = 323456789L,
                wgH4 = 3000000000L,
            )

            val nodeId = db.serverNodeDao().insert(
                ServerNodeEntity(
                    subscriptionId = subId,
                    name = "AWG Test",
                    flagEmoji = "🇩🇪",
                    countryCode = "DE",
                    protocol = "AWG",
                    host = "awg.example.com",
                    port = 51821,
                    outboundSpecJson = json.encodeToString(awgSpec),
                    rawUri = "amneziawg://example",
                ),
            )

            val loaded = db.serverNodeDao().findById(nodeId)
            assertNotNull(loaded)
            val decoded = json.decodeFromString<ProxyOutboundSpec>(loaded!!.outboundSpecJson)
            assertEquals(4, decoded.wgJc)
            assertEquals(40, decoded.wgJmin)
            assertEquals(70, decoded.wgJmax)
            assertEquals(15, decoded.wgS1)
            assertEquals(25, decoded.wgS2)
            assertEquals(123456789L, decoded.wgH1)
            assertEquals(223456789L, decoded.wgH2)
            assertEquals(323456789L, decoded.wgH3)
            assertEquals(3000000000L, decoded.wgH4)

            // @Update AmneziaWG fields
            val updatedSpec = decoded.copy(wgJc = 6, wgS1 = 30, wgH4 = 3500000000L)
            db.serverNodeDao().update(
                loaded.copy(
                    name = "AWG Updated",
                    outboundSpecJson = json.encodeToString(updatedSpec),
                ),
            )
            val reloaded = db.serverNodeDao().findById(nodeId)
            assertNotNull(reloaded)
            assertEquals("AWG Updated", reloaded!!.name)
            val reloadedSpec = json.decodeFromString<ProxyOutboundSpec>(reloaded.outboundSpecJson)
            assertEquals(6, reloadedSpec.wgJc)
            assertEquals(30, reloadedSpec.wgS1)
            assertEquals(3500000000L, reloadedSpec.wgH4)

            // routing_rules insert and query
            val ruleId = db.routingRuleDao().insert(
                RoutingRuleEntity(
                    pattern = "example.org",
                    matchType = RoutingMatchType.DOMAIN_SUFFIX.name,
                    action = RoutingAction.DIRECT.name,
                    enabled = true,
                ),
            )
            val rules = db.routingRuleDao().getEnabledRulesOnce()
            assertEquals(1, rules.size)
            assertEquals(ruleId, rules.single().id)
            assertEquals("example.org", rules.single().pattern)
            assertEquals(RoutingAction.DIRECT.name, rules.single().action)
        } finally {
            db.close()
        }
    }

    // 4. QrCodeCodec round-trip on real android.graphics.Bitmap
    @Test
    fun qrCodeCodecRoundTripsRealBitmaps() {
        val payloads = listOf(
            "vless://11111111-1111-1111-1111-111111111111@vpn.example.com:443?encryption=none&security=reality&sni=example.com#DE-Test",
            """
            [Interface]
            PrivateKey = AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=
            Address = 10.10.0.2/32
            DNS = 1.1.1.1

            [Peer]
            PublicKey = AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI=
            Endpoint = wg.example.com:51820
            AllowedIPs = 0.0.0.0/0
            """.trimIndent(),
            "vela://routing?data=eyJydWxlcyI6W3sicGF0dGVybiI6ImV4YW1wbGUuY29tIiwiYWN0aW9uIjoiRElSRUNUIn1dfQ",
        )

        for (payload in payloads) {
            val encodeResult = QrCodeCodec.encodeToBitmap(payload, sizePx = 512)
            assertTrue("QR encode failed for payload prefix=${payload.take(16)}", encodeResult.isSuccess)
            val bitmap: Bitmap = encodeResult.getOrThrow()
            try {
                val decoded = QrCodeCodec.decodeBitmap(bitmap)
                assertEquals("QR round-trip mismatch for prefix=${payload.take(16)}", payload, decoded)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
    }

    // 5. Compose UI smoke test for Emerald OLED components
    @Test
    fun emeraldOledComponentsRenderAndToggle() {
        val flagBadge = BadgeInfo(
            flagEmoji = "🇫🇮",
            countryCode = "FI",
            fallbackCode = "FI",
            cleanTitle = "Finland",
        )
        val fallbackBadge = BadgeInfo(
            flagEmoji = null,
            countryCode = null,
            fallbackCode = "NV",
            cleanTitle = "Node",
        )

        var toggledValue = false

        composeRule.setContent {
            VelaTheme {
                var checked by remember { mutableStateOf(false) }
                Column(modifier = Modifier.padding(16.dp)) {
                    VelaGroupedCard {
                        Text(
                            text = "Emerald OLED Card",
                            color = VelaColors.TextPrimary,
                        )
                        Spacer(Modifier.height(8.dp))
                        VelaSwitch(
                            checked = checked,
                            onCheckedChange = {
                                checked = it
                                toggledValue = it
                            },
                            modifier = Modifier.testTag("oled_switch"),
                        )
                        Spacer(Modifier.height(8.dp))
                        VelaServerFlagBadge(badge = flagBadge)
                        Spacer(Modifier.height(8.dp))
                        VelaServerFlagBadge(badge = fallbackBadge)
                    }
                }
            }
        }

        composeRule.onNodeWithText("Emerald OLED Card").assertIsDisplayed()
        composeRule.onNodeWithText("🇫🇮").assertIsDisplayed()
        composeRule.onNodeWithText("NV").assertIsDisplayed()

        composeRule.onNodeWithTag("oled_switch").performClick()
        composeRule.runOnIdle {
            assertTrue("VelaSwitch onCheckedChange should toggle to true", toggledValue)
        }
    }
}
