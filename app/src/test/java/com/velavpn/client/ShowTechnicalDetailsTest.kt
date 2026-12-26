package com.velavpn.client

import com.velavpn.client.core.backup.BackupCodec
import com.velavpn.client.core.backup.VelaBackupDto
import com.velavpn.client.data.prefs.AppPrefsStore
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowTechnicalDetailsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun backupDto_defaultsShowTechnicalDetailsToFalse() {
        val dto = VelaBackupDto()
        assertFalse(dto.showTechnicalDetails)
    }

    @Test
    fun backupCodec_roundTripsShowTechnicalDetailsTrue() {
        val original = VelaBackupDto(
            schemaVersion = 1,
            appName = "Vela",
            showTechnicalDetails = true,
        )
        val encoded = BackupCodec.encodeBackup(original, json)
        val decoded = BackupCodec.decodeBackup(encoded, json).getOrThrow()
        assertTrue(decoded.showTechnicalDetails)
    }

    @Test
    fun backupCodec_legacyBackupWithoutFieldDecodesWithFalseDefault() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "appName": "Vela",
              "exportedAtMs": 1700000000000,
              "includeSubscriptionUrls": false
            }
        """.trimIndent()
        val decoded = BackupCodec.decodeBackup(legacyJson, json).getOrThrow()
        assertFalse(decoded.showTechnicalDetails)
        assertEquals("show_tech_details", AppPrefsStore.KEY_SHOW_TECH_DETAILS)
    }
}
