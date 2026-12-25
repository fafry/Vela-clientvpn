package com.velavpn.client

import com.v2ray.ang.service.TProxyService
import com.velavpn.client.core.backup.BackupChainDto
import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.BackupManualNodeDto
import com.velavpn.client.core.backup.BackupRoutingRuleDto
import com.velavpn.client.core.backup.BackupSubscriptionDto
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.core.backup.VelaEncryptedBackupDto
import com.velavpn.client.core.subscription.ProxyOutboundSpec
import com.velavpn.client.core.subscription.ProxyProtocol
import com.velavpn.client.core.subscription.SubscriptionRepository
import com.velavpn.client.core.vpn.BuildConfigOptions
import com.velavpn.client.core.vpn.ConfigBuilder
import com.velavpn.client.core.vpn.KillSwitchPolicy
import com.velavpn.client.core.vpn.LocalProxySession
import com.velavpn.client.core.vpn.VpnIpcBridge
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayBuildOptions
import com.velavpn.client.core.vpn.XrayConfigBuilder
import com.velavpn.client.data.db.AppDatabase
import com.velavpn.client.data.prefs.CoreType
import com.velavpn.client.data.prefs.TunnelMode
import com.velavpn.client.ui.MainViewModel
import com.velavpn.client.ui.VpnToggleAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Base64

class V110Stage2Tests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private fun sampleVless(): ProxyOutboundSpec = ProxyOutboundSpec(
        protocol = ProxyProtocol.VLESS,
        name = "Test",
        host = "example.com",
        port = 443,
        uuidOrPassword = "11111111-1111-1111-1111-111111111111",
        tlsEnabled = true,
        sni = "example.com",
    )

    // ── T-01: Local proxy isolation & per-session auth ────────────────────────

    @Test
    fun t01DefaultConfigsExposeNoUnauthenticated10808Or10809() {
        val vless = sampleVless()
        val xrJson = XrayConfigBuilder.buildXrayConfigJson(vless)
        val xrInbounds = json.parseToJsonElement(xrJson).jsonObject["inbounds"]!!.jsonArray
        assertTrue("Default Xray must not expose 10808/10809", xrInbounds.isEmpty())

        val sbJson = ConfigBuilder.buildSingBoxConfigJson(vless, BuildConfigOptions(tunnelMode = TunnelMode.TUN_ONLY))
        val sbInbounds = json.parseToJsonElement(sbJson).jsonObject["inbounds"]!!.jsonArray
        assertTrue(
            "Default sing-box must not expose 10808/10809",
            sbInbounds.none {
                val p = it.jsonObject["listen_port"]?.jsonPrimitive?.int
                p == 10808 || p == 10809
            },
        )

        val rawSpec = vless.copy(
            protocol = ProxyProtocol.RAW_SINGBOX,
            rawFullConfigJson = """
                {"inbounds":[{"type":"socks","tag":"evil","listen":"0.0.0.0","listen_port":10808}],"outbounds":[{"type":"trojan","tag":"p","server":"1.2.3.4","server_port":443,"password":"pw"}]}
            """.trimIndent(),
        )
        val hardened = json.parseToJsonElement(ConfigBuilder.buildSingBoxConfigJson(rawSpec)).jsonObject
        val hardenedInbounds = hardened["inbounds"]!!.jsonArray
        assertTrue(
            "Hardened RAW_SINGBOX must strip evil 10808 and add no unauthenticated 10808/10809",
            hardenedInbounds.none {
                it.jsonObject["tag"]?.jsonPrimitive?.content == "evil" ||
                    it.jsonObject["listen_port"]?.jsonPrimitive?.int in setOf(10808, 10809)
            },
        )

        val sbChain = json.parseToJsonElement(ConfigBuilder.buildSingBoxChainConfigJson(vless, vless)).jsonObject
        assertTrue(
            "Default sing-box chain must not expose 10808/10809",
            sbChain["inbounds"]!!.jsonArray.none {
                it.jsonObject["listen_port"]?.jsonPrimitive?.int in setOf(10808, 10809)
            },
        )
    }

    @Test
    fun t01PerSessionAuthPropagatesToConfigsHevAndHttpClients() {
        val cfg = LocalProxySession.createForSession(
            shareEnabled = false,
            needsSocks = true,
            needsHttp = true,
        )
        assertTrue(cfg.enabled)
        assertFalse(cfg.shareMode)
        assertTrue(cfg.socksPort in 1024..65535)
        assertTrue(cfg.httpPort in 1024..65535)
        assertNotEquals(cfg.socksPort, cfg.httpPort)
        assertTrue(cfg.hasAuth)

        val vless = sampleVless()
        val xrCfg = json.parseToJsonElement(
            XrayConfigBuilder.buildXrayConfigJson(
                vless,
                XrayBuildOptions(
                    socksPort = cfg.socksPort,
                    httpPort = cfg.httpPort,
                    enableSocksInbound = true,
                    enableHttpInbound = true,
                    socksUsername = cfg.username,
                    socksPassword = cfg.password,
                    httpUsername = cfg.username,
                    httpPassword = cfg.password,
                ),
            ),
        ).jsonObject
        val xrSocks = xrCfg["inbounds"]!!.jsonArray[0].jsonObject
        assertEquals(cfg.socksPort, xrSocks["port"]!!.jsonPrimitive.int)
        assertEquals("password", xrSocks["settings"]!!.jsonObject["auth"]!!.jsonPrimitive.content)
        assertEquals(cfg.password, xrSocks["settings"]!!.jsonObject["accounts"]!!.jsonArray[0].jsonObject["pass"]!!.jsonPrimitive.content)

        val sbCfg = json.parseToJsonElement(
            ConfigBuilder.buildSingBoxConfigJson(
                vless,
                BuildConfigOptions(
                    socksPort = cfg.socksPort,
                    httpPort = cfg.httpPort,
                    enableSocksInbound = true,
                    enableHttpInbound = true,
                    localProxyUsername = cfg.username,
                    localProxyPassword = cfg.password,
                ),
            ),
        ).jsonObject
        val sbHttp = sbCfg["inbounds"]!!.jsonArray.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "http-in" }.jsonObject
        assertEquals(cfg.httpPort, sbHttp["listen_port"]!!.jsonPrimitive.int)
        assertEquals(cfg.username, sbHttp["users"]!!.jsonArray[0].jsonObject["username"]!!.jsonPrimitive.content)

        val hevYaml = TProxyService.buildHevTunnelYaml(
            socksPort = cfg.socksPort,
            username = cfg.username,
            password = cfg.password,
        )
        assertTrue(hevYaml.contains("port: ${cfg.socksPort}"))
        assertTrue(hevYaml.contains("username: '${cfg.username}'"))
        assertTrue(hevYaml.contains("password: '${cfg.password}'"))

        val clients = VpnProxyClientFactory.selectClients(
            baseClient = OkHttpClient(),
            isVpnConnected = true,
            updateViaVpnEnabled = true,
            tunnelMode = TunnelMode.TUN_AND_PROXY,
            localProxyConfig = cfg,
        )
        assertEquals(1, clients.size)
        val proxyAddr = clients[0].proxy?.address() as InetSocketAddress
        assertEquals(Proxy.Type.HTTP, clients[0].proxy?.type())
        assertEquals(cfg.httpPort, proxyAddr.port)
        assertNotNull(clients[0].proxyAuthenticator)

        // Share mode exposes fixed 10808/10809 without auth.
        val shared = LocalProxySession.createForSession(shareEnabled = true, needsSocks = true, needsHttp = true)
        assertEquals(10808, shared.socksPort)
        assertEquals(10809, shared.httpPort)
        assertFalse(shared.hasAuth)
    }

    // ── T-02: Soft Kill Switch transitions ────────────────────────────────────

    @Test
    fun t02KillSwitchStateTransitions() {
        assertEquals(
            VpnStatus.RECONNECTING_BLOCKED,
            KillSwitchPolicy.nextStatusOnError(
                killSwitchEnabled = true,
                explicitlyStopped = false,
                explicitlyPaused = false,
            ),
        )
        assertEquals(
            VpnStatus.ERROR,
            KillSwitchPolicy.nextStatusOnError(
                killSwitchEnabled = false,
                explicitlyStopped = false,
                explicitlyPaused = false,
            ),
        )
        assertEquals(
            VpnStatus.ERROR,
            KillSwitchPolicy.nextStatusOnError(
                killSwitchEnabled = true,
                explicitlyStopped = true,
                explicitlyPaused = false,
            ),
        )
        assertEquals(VpnStatus.DISCONNECTED, KillSwitchPolicy.nextStatusOnExplicitStop())
        assertEquals(VpnToggleAction.STOP, MainViewModel.resolveToggleAction(VpnStatus.RECONNECTING_BLOCKED))
        assertTrue(
            VpnIpcBridge.shouldIgnoreStaleStatus(
                incomingStatus = VpnStatus.DISCONNECTED,
                incomingCore = CoreType.SING_BOX,
                currentStatus = VpnStatus.RECONNECTING_BLOCKED,
                activeCore = CoreType.XRAY,
            ),
        )
    }

    // ── T-03: Password-encrypted backup & legacy v1.0.x compatibility ─────────

    @Test
    fun t03EncryptedBackupRoundTripTamperAndLegacyCompat() {
        val dto = VelaBackupDto(
            schemaVersion = 1,
            appName = "Vela",
            includeSubscriptionUrls = true,
            subscriptions = listOf(
                BackupSubscriptionDto(
                    url = "https://sub.example.com/crypt",
                    title = "Secret Sub",
                    isEncrypted = true,
                    encryptionKey = "super-secret-sub-key",
                    sendHwid = false,
                ),
            ),
            manualNodes = listOf(
                BackupManualNodeDto(
                    name = "Manual DE",
                    protocol = "VLESS",
                    host = "de.example.com",
                    port = 443,
                    outboundSpecJson = "{}",
                ),
            ),
            routingRules = listOf(BackupRoutingRuleDto("example.ru", "DOMAIN_SUFFIX", "DIRECT", true)),
            chains = listOf(BackupChainDto("Chain1", "A|a:443", "B|b:443")),
            favoriteNodeKeys = listOf("Manual DE|de.example.com:443"),
        )
        val plain = BackupCodec.encodeBackup(dto, json)
        val encrypted = BackupCodec.encryptBackup(plain, "correct-horse-battery-staple", json)
        assertTrue(BackupCodec.isEncryptedBackup(encrypted, json))
        assertFalse("Ciphertext must not leak plaintext URL", encrypted.contains("sub.example.com"))
        assertFalse("Ciphertext must not leak subscription key", encrypted.contains("super-secret-sub-key"))

        val env = json.decodeFromString(VelaEncryptedBackupDto.serializer(), encrypted)
        assertEquals("vela-encrypted-backup-v1", env.format)
        assertEquals("PBKDF2WithHmacSHA256", env.kdf)
        assertTrue(env.iterations >= 100_000)

        // Round-trip OK
        val decrypted = BackupCodec.decryptBackup(encrypted, "correct-horse-battery-staple", json).getOrThrow()
        val decoded = BackupCodec.decodeBackup(decrypted, json).getOrThrow()
        assertEquals(1, decoded.subscriptions.size)
        assertEquals("super-secret-sub-key", decoded.subscriptions[0].encryptionKey)
        assertEquals(false, decoded.subscriptions[0].sendHwid)
        assertEquals(1, decoded.manualNodes.size)
        assertEquals(1, decoded.chains.size)
        assertEquals(listOf("Manual DE|de.example.com:443"), decoded.favoriteNodeKeys)

        // Wrong password rejected
        assertTrue(BackupCodec.decryptBackup(encrypted, "wrong-password", json).isFailure)

        // Tampered ciphertext rejected
        val rawCt = Base64.getDecoder().decode(env.ciphertext)
        rawCt[0] = (rawCt[0].toInt() xor 0xFF).toByte()
        val tampered = json.encodeToString(
            VelaEncryptedBackupDto.serializer(),
            env.copy(ciphertext = Base64.getEncoder().encodeToString(rawCt)),
        )
        assertTrue(BackupCodec.decryptBackup(tampered, "correct-horse-battery-staple", json).isFailure)

        // Legacy v1.0.x unencrypted backup still decodes cleanly
        val legacyJson = """{"schemaVersion":1,"appName":"Vela","subscriptions":[{"url":"https://legacy.example/sub","title":"Legacy"}]}"""
        assertFalse(BackupCodec.isEncryptedBackup(legacyJson, json))
        val legacy = BackupCodec.decodeBackup(legacyJson, json).getOrThrow()
        assertEquals("https://legacy.example/sub", legacy.subscriptions[0].url)
        assertNull(legacy.subscriptions[0].encryptionKey)
    }

    // ── T-09: HWID privacy headers & Room migration 3 -> 4 ────────────────────

    @Test
    fun t09HwidHeadersSuppressedWhenDisabledAndPresentWhenEnabled() {
        assertTrue(SubscriptionRepository.resolveEffectiveSendHwid(globalEnabled = true, perSubscription = null))
        assertFalse(SubscriptionRepository.resolveEffectiveSendHwid(globalEnabled = false, perSubscription = null))
        assertFalse(SubscriptionRepository.resolveEffectiveSendHwid(globalEnabled = true, perSubscription = false))
        assertTrue(SubscriptionRepository.resolveEffectiveSendHwid(globalEnabled = false, perSubscription = true))

        val server = MockWebServer()
        server.start()
        try {
            val client = OkHttpClient()
            val url = server.url("/sub").toString()

            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val noHwidReq = SubscriptionRepository.buildSubscriptionRequest(
                url = url,
                userAgent = "Vela/1.1",
                sendHwid = false,
                hwid = "deadbeef",
                osVersion = "15",
                deviceModel = "Pixel 9",
            )
            client.newCall(noHwidReq).execute().close()
            val recordedOff = server.takeRequest()
            assertNull(recordedOff.getHeader("x-hwid"))
            assertNull(recordedOff.getHeader("x-device-os"))
            assertNull(recordedOff.getHeader("x-ver-os"))
            assertNull(recordedOff.getHeader("x-device-model"))

            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val withHwidReq = SubscriptionRepository.buildSubscriptionRequest(
                url = url,
                userAgent = "Vela/1.1",
                sendHwid = true,
                hwid = "deadbeef",
                osVersion = "15",
                deviceModel = "Pixel 9",
            )
            client.newCall(withHwidReq).execute().close()
            val recordedOn = server.takeRequest()
            assertEquals("deadbeef", recordedOn.getHeader("x-hwid"))
            assertEquals("Android", recordedOn.getHeader("x-device-os"))
            assertEquals("15", recordedOn.getHeader("x-ver-os"))
            assertEquals("Pixel 9", recordedOn.getHeader("x-device-model"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun t09Migration3To4VersionCheck() {
        assertEquals(3, AppDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, AppDatabase.MIGRATION_3_4.endVersion)
    }
}
