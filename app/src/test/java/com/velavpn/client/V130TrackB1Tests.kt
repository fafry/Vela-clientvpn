package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.diagnostics.DiagnosticCheckItem
import com.velavpn.client.core.diagnostics.DiagnosticReportSanitizer
import com.velavpn.client.core.diagnostics.DiagnosticStatus
import com.velavpn.client.core.diagnostics.DiagnosticsSnapshot
import com.velavpn.client.core.routing.RoutingProfile
import com.velavpn.client.core.routing.RoutingProfileCodec
import com.velavpn.client.core.routing.RoutingProfileTemplateKind
import com.velavpn.client.data.db.RoutingAction
import com.velavpn.client.data.db.RoutingMatchType
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.RoutingPreset
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class V130TrackB1Tests {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        explicitNulls = false
    }

    @Test
    fun routingProfileUriAndJsonRoundTrip() {
        val original = RoutingProfile(
            id = "home-1",
            name = "Дом и банки",
            preset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY.name,
            bypassCountryCode = "ru",
            bypassLan = true,
            bypassRu = true,
            directDomains = listOf("gosuslugi.ru", "sberbank.ru"),
            proxyDomains = listOf("github.com", "openai.com"),
            blockDomains = listOf("doubleclick.net"),
            directIps = listOf("192.168.0.0/16", "10.0.0.0/8"),
            proxyIps = listOf("1.1.1.1/32"),
            blockIps = listOf("203.0.113.0/24"),
        )

        val uriRes = RoutingProfileCodec.encodeToUri(original)
        assertTrue("encodeToUri failed: ${uriRes.exceptionOrNull()}", uriRes.isSuccess)
        val uri = uriRes.getOrThrow()
        assertTrue("URI must start with vela://routing?data=", uri.startsWith(RoutingProfileCodec.URI_PREFIX))
        assertTrue(RoutingProfileCodec.isVelaRoutingDataUri(uri))

        val decodedFromUri = RoutingProfileCodec.decode(uri)
        assertTrue("decode URI failed: ${decodedFromUri.exceptionOrNull()}", decodedFromUri.isSuccess)
        val p1 = decodedFromUri.getOrThrow()
        assertEquals(original.name, p1.name)
        assertEquals(original.preset, p1.preset)
        assertEquals(original.bypassCountryCode, p1.bypassCountryCode)
        assertEquals(original.bypassLan, p1.bypassLan)
        assertEquals(original.bypassRu, p1.bypassRu)
        assertEquals(original.directDomains, p1.directDomains)
        assertEquals(original.proxyDomains, p1.proxyDomains)
        assertEquals(original.blockDomains, p1.blockDomains)
        assertEquals(original.directIps, p1.directIps)
        assertEquals(original.proxyIps, p1.proxyIps)
        assertEquals(original.blockIps, p1.blockIps)

        val rawJson = RoutingProfileCodec.encodeToJson(original)
        val decodedFromJson = RoutingProfileCodec.decode(rawJson)
        assertTrue("decode JSON failed: ${decodedFromJson.exceptionOrNull()}", decodedFromJson.isSuccess)
        val p2 = decodedFromJson.getOrThrow()
        assertEquals(original.name, p2.name)
        assertEquals(original.directDomains, p2.directDomains)
        assertEquals(original.directIps, p2.directIps)
        assertEquals(original.proxyDomains, p2.proxyDomains)
        assertEquals(original.blockDomains, p2.blockDomains)
    }

    @Test
    fun routingProfileCodecRejectsZipBombOver64KiB() {
        val hugePayload = ("a".repeat(RoutingProfileCodec.MAX_DECOMPRESSED_BYTES + 4096))
            .toByteArray(Charsets.UTF_8)
        val compressed = RoutingProfileCodec.gzipCompress(hugePayload)
        assertTrue("Compressed zip-bomb must be small", compressed.size < 2048)

        val uri = RoutingProfileCodec.URI_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
        val res = RoutingProfileCodec.decode(uri)
        assertTrue("Zip-bomb payload must be rejected", res.isFailure)
        val msg = res.exceptionOrNull()?.message.orEmpty()
        assertTrue("Expected zip-bomb/limit error, got: $msg", msg.contains("65536") || msg.contains("zip-bomb"))
    }

    @Test
    fun routingProfileCodecRejectsInvalidDomainsAndCidrsAndTooManyRules() {
        val badDomainJson = """
            {
              "schemaVersion": 1,
              "name": "BadDomain",
              "directDomains": ["bad domain"]
            }
        """.trimIndent()
        assertTrue(RoutingProfileCodec.decode(badDomainJson).isFailure)

        val badCidrJson = """
            {
              "schemaVersion": 1,
              "name": "BadCidr",
              "directIps": ["1.2.3.4/33"]
            }
        """.trimIndent()
        assertTrue(RoutingProfileCodec.decode(badCidrJson).isFailure)

        val tooManyDomains = (1..2001).joinToString(",") { "\"d$it.example.com\"" }
        val tooManyJson = """{"schemaVersion":1,"name":"TooMany","directDomains":[$tooManyDomains]}"""
        assertTrue(RoutingProfileCodec.decode(tooManyJson).isFailure)

        val badSchemaJson = """{"schemaVersion":99,"name":"Future","directDomains":["example.com"]}"""
        assertTrue(RoutingProfileCodec.decode(badSchemaJson).isFailure)
    }

    @Test
    fun routingProfileMigrationAndTemplatesWorkWithoutLoss() {
        val legacyRules = listOf(
            RoutingRuleEntity(id = 1, pattern = "bank.ru", matchType = RoutingMatchType.DOMAIN_SUFFIX.name, action = RoutingAction.DIRECT.name, enabled = true),
            RoutingRuleEntity(id = 2, pattern = "192.168.0.0/16", matchType = RoutingMatchType.IP_CIDR.name, action = RoutingAction.DIRECT.name, enabled = true),
            RoutingRuleEntity(id = 3, pattern = "ads.example.com", matchType = RoutingMatchType.DOMAIN_SUFFIX.name, action = RoutingAction.BLOCK.name, enabled = false),
        )
        val (migrated, activeId) = RoutingProfile.migrateIfEmpty(
            existingProfiles = emptyList(),
            existingActiveId = null,
            legacyPreset = RoutingPreset.BYPASS_LOCAL_AND_COUNTRY,
            legacyCountryCode = "ru",
            legacyRules = legacyRules,
        )
        assertEquals(1, migrated.size)
        assertEquals(RoutingProfile.DEFAULT_PROFILE_ID, activeId)
        val def = migrated.single()
        assertEquals(RoutingProfile.DEFAULT_PROFILE_NAME, def.name)
        assertEquals(listOf("bank.ru"), def.directDomains)
        assertEquals(listOf("192.168.0.0/16"), def.directIps)
        assertEquals(listOf("ads.example.com"), def.blockDomains)
        assertTrue(def.disabledPatterns.contains("ads.example.com"))

        val roundTripped = def.toRuleEntities()
        assertEquals(3, roundTripped.size)
        assertFalse(roundTripped.first { it.pattern == "ads.example.com" }.enabled)

        for (tplKind in RoutingProfileTemplateKind.entries) {
            val tpl = RoutingProfile.fromTemplate(tplKind, id = tplKind.id)
            assertTrue("Template ${tplKind.name} must pass codec validation", RoutingProfileCodec.decode(RoutingProfileCodec.encodeToJson(tpl)).isSuccess)
        }
    }

    @Test
    fun backupCodecStaysBackwardCompatibleWithoutRoutingProfiles() {
        val oldV121BackupJson = """
            {
              "schemaVersion": 1,
              "appName": "Vela",
              "exportedAtMs": 1700000000000,
              "includeSubscriptionUrls": true,
              "routingRules": [
                {"pattern": "example.ru", "matchType": "DOMAIN_SUFFIX", "action": "DIRECT", "enabled": true}
              ],
              "routingPreset": "BYPASS_LOCAL_AND_COUNTRY",
              "bypassCountryCode": "ru",
              "tunnelSettings": {
                "xrayTunEngine": "HEV_SOCKS5"
              }
            }
        """.trimIndent()
        val decoded = BackupCodec.decodeBackup(oldV121BackupJson, json)
        assertTrue("Legacy backup decode failed: ${decoded.exceptionOrNull()}", decoded.isSuccess)
        val dto = decoded.getOrThrow()
        assertTrue(dto.routingProfiles.isEmpty())
        assertNull(dto.activeRoutingProfileId)
        assertEquals("VELA_TUN", dto.tunnelSettings.xrayTunEngine)
        assertEquals(1, dto.routingRules.size)
    }

    @Test
    fun diagnosticReportSanitizerRedactsSecretsAndKeepsUsefulInfo() {
        val raw = """
            Version: 1.2.1 (5) | Android API 34 | Status: CONNECTED | RTT: 42 ms | HTTP 204
            Error: SocketTimeoutException after 5000ms
            Node URI: vless://11111111-2222-3333-4444-555555555555@example.com:443?pbk=SECRET_PBK&sid=ab12cd&spx=%2Fsecret#MyNode
            Hy2 URI: hy2://superSecretPass@hy.example.com:443/?obfs=salamander&obfs-password=obfsPass#HY2
            UUID only: aabbccdd-1122-3344-5566-778899aabbcc
            JSON: {"password":"myJsonPassword","token":"tok_12345","privateKey":"priv_key_xyz","hwid":"HWID-9999"}
            Params: pbk=rawPbk sid=0123 password=passVal token=abcToken
            Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig
            Proxy-Authorization: Basic dXNlcjpwYXNz
            Subscription: https://sub.example.com/private/user123/sub?token=mySecretToken
            Probe OK: https://cp.cloudflare.com/generate_204 -> HTTP 204 (38 ms)
        """.trimIndent()

        val clean = DiagnosticReportSanitizer.sanitize(raw)

        // Secrets must be gone
        val secrets = listOf(
            "11111111-2222-3333-4444-555555555555",
            "aabbccdd-1122-3344-5566-778899aabbcc",
            "SECRET_PBK",
            "ab12cd",
            "superSecretPass",
            "obfsPass",
            "myJsonPassword",
            "tok_12345",
            "priv_key_xyz",
            "HWID-9999",
            "rawPbk",
            "passVal",
            "abcToken",
            "eyJhbGciOiJIUzI1NiJ9",
            "dXNlcjpwYXNz",
            "/private/user123/sub",
            "mySecretToken",
        )
        for (secret in secrets) {
            assertFalse("Secret '$secret' leaked in sanitized report:\n$clean", clean.contains(secret))
        }

        // Useful diagnostic context must remain intact
        assertTrue(clean.contains("Version: 1.2.1 (5)"))
        assertTrue(clean.contains("Status: CONNECTED"))
        assertTrue(clean.contains("RTT: 42 ms"))
        assertTrue(clean.contains("SocketTimeoutException"))
        assertTrue(clean.contains("vless://<REDACTED>"))
        assertTrue(clean.contains("hy2://<REDACTED>"))
        assertTrue(clean.contains("https://sub.example.com/<REDACTED>"))
        assertTrue(clean.contains("Authorization: <REDACTED>"))
        assertTrue(clean.contains("Proxy-Authorization: <REDACTED>"))
        assertTrue(clean.contains("https://cp.cloudflare.com/generate_204"))

        // Also test buildReport integrates snapshot and sanitizes logs
        val snap = DiagnosticsSnapshot(
            ranAtMs = 1700000000000L,
            summaryLines = listOf("Версия Vela" to "1.2.1 (5)", "Статус VPN" to "CONNECTED"),
            checks = listOf(
                DiagnosticCheckItem("http204", "HTTP 204", DiagnosticStatus.OK, "HTTP 204 · 35 мс", latencyMs = 35L),
            ),
        )
        val report = DiagnosticReportSanitizer.buildReport(
            snapshot = snap,
            logs = listOf("[12:00:00] [app] fetched https://panel.example.org/api/v1/sub?hwid=abc123"),
        )
        assertTrue(report.contains("HTTP 204 · 35 мс"))
        assertFalse(report.contains("api/v1/sub"))
        assertFalse(report.contains("abc123"))
    }

    @Test
    fun proguardAndFilePathsIncludeTrackB1Entries() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repo root")

        val proguard = File(repoRoot, "app/proguard-rules.pro").readText(Charsets.UTF_8)
        assertTrue(proguard.contains("com.velavpn.client.core.routing.**"))
        assertTrue(proguard.contains("com.velavpn.client.core.diagnostics.**"))

        val filePaths = File(repoRoot, "app/src/main/res/xml/file_paths.xml").readText(Charsets.UTF_8)
        assertTrue(filePaths.contains("""path="diagnostics/""""))
    }
}
