package com.velavpn.client

import com.velavpn.client.core.vpn.BoundedHttpReader
import com.velavpn.client.core.vpn.IpCheckEndpoint
import com.velavpn.client.core.vpn.RealIpChecker
import com.velavpn.client.core.vpn.RealIpParser
import com.velavpn.client.core.vpn.ResponseTooLargeException
import com.velavpn.client.core.vpn.RuleSetManager
import com.velavpn.client.core.vpn.SingBoxCoreEngine
import com.velavpn.client.core.vpn.VelaTunCoreEngine
import com.velavpn.client.core.vpn.XrayAssetManager
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.file.Files
import java.util.zip.Deflater

class V110Stage1Tests {

    private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v)
    }

    private fun writeLenDelimited(out: ByteArrayOutputStream, fieldNumber: Int, payload: ByteArray) {
        writeVarint(out, (fieldNumber shl 3) or 2)
        writeVarint(out, payload.size)
        out.write(payload)
    }

    private fun buildValidGeoDatBytes(entryCount: Int = 200): ByteArray {
        val listOut = ByteArrayOutputStream()
        for (i in 0 until entryCount) {
            val entryOut = ByteArrayOutputStream()
            writeLenDelimited(entryOut, 1, "RU".toByteArray(Charsets.US_ASCII))
            // Synthetic CIDR message (field 2): field 1 = 4-byte IPv4, field 2 = prefix varint
            val cidr = ByteArrayOutputStream()
            writeLenDelimited(cidr, 1, byteArrayOf(10, 0, (i % 250).toByte(), 0))
            cidr.write((2 shl 3) or 0)
            writeVarint(cidr, 24)
            repeat(5) { writeLenDelimited(entryOut, 2, cidr.toByteArray()) }
            writeLenDelimited(listOut, 1, entryOut.toByteArray())
        }
        return listOut.toByteArray()
    }

    private fun buildValidSrsBytes(version: Int = 2, payloadSize: Int = 1024): ByteArray {
        val rawPayload = ByteArray(payloadSize) { idx -> ('a'.code + (idx % 26)).toByte() }
        // Make payload pseudo-random enough so compressed output exceeds 128 bytes.
        var seed = 0x12345678
        for (i in rawPayload.indices) {
            seed = seed * 1103515245 + 12345
            rawPayload[i] = (seed ushr 16).toByte()
        }
        val deflater = Deflater()
        deflater.setInput(rawPayload)
        deflater.finish()
        val zOut = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            zOut.write(buf, 0, n)
        }
        deflater.end()

        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x53, 0x52, 0x53)) // "SRS"
            write(version)
            write(zOut.toByteArray())
        }.toByteArray()
    }

    @Test
    fun velaTunRoutingClassificationAndDynamicMemoryBounds() {
        assertEquals("PROXY" to "proxy", VelaTunCoreEngine.normalizeConnectionRouting("proxy"))
        assertEquals("DIRECT" to "direct", VelaTunCoreEngine.normalizeConnectionRouting("direct"))
        assertEquals("BLOCK" to "block", VelaTunCoreEngine.normalizeConnectionRouting("block"))
        assertEquals("DNS" to "dns-out", VelaTunCoreEngine.normalizeConnectionRouting("dns-out"))
        assertEquals("UNKNOWN" to "Inbound: tun-in", VelaTunCoreEngine.normalizeConnectionRouting("tun-in"))
        assertEquals("UNKNOWN" to "Inbound: tun-in", VelaTunCoreEngine.normalizeConnectionRouting(""))

        val gib = 1024L * 1024L * 1024L
        assertEquals(96, VelaTunCoreEngine.computeGoMemoryLimitMb(memoryClassMb = 128, totalMemBytes = 2L * gib))
        assertEquals(128, VelaTunCoreEngine.computeGoMemoryLimitMb(memoryClassMb = 192, totalMemBytes = 4L * gib))
        assertEquals(192, VelaTunCoreEngine.computeGoMemoryLimitMb(memoryClassMb = 256, totalMemBytes = 6L * gib))
        assertEquals(256, VelaTunCoreEngine.computeGoMemoryLimitMb(memoryClassMb = 512, totalMemBytes = 12L * gib))
        assertTrue(VelaTunCoreEngine.computeGoMemoryLimitMb(16, 512L * 1024 * 1024) in 96..256)
        assertTrue(VelaTunCoreEngine.computeGoMemoryLimitMb(2048, 32L * gib) in 96..256)
    }

    @Test
    fun geoValidationRejectsGarbage50KbAndAutoRestoresAsset() {
        val tempDir = Files.createTempDirectory("vela_geo_test").toFile()
        try {
            val garbage50Kb = ByteArray(50 * 1024) { idx -> (idx * 31 + 7).toByte() }
            assertFalse("50KB garbage must fail protobuf validation", XrayAssetManager.isValidGeoDatBytes(garbage50Kb))

            val html50Kb = ("<html><body>" + "error ".repeat(9000) + "</body></html>").toByteArray()
            assertFalse("50KB HTML must fail protobuf validation", XrayAssetManager.isValidGeoDatBytes(html50Kb))

            // Fake top-level field 1 tag with non-protobuf binary body inside
            val fakeEnvelope = ByteArrayOutputStream().apply {
                val payload = ByteArray(20 * 1024) { 0xFF.toByte() }
                writeLenDelimited(this, 1, payload)
            }.toByteArray()
            assertFalse("Invalid inner entry must fail validation", XrayAssetManager.isValidGeoDatBytes(fakeEnvelope))

            val validGeo = buildValidGeoDatBytes(entryCount = 220)
            assertTrue("Valid protobuf GeoIPList should pass (${validGeo.size} B)", XrayAssetManager.isValidGeoDatBytes(validGeo))

            // Truncated valid Geo file must fail
            val truncatedGeo = validGeo.copyOf(validGeo.size - 17)
            assertFalse("Truncated Geo file must fail validation", XrayAssetManager.isValidGeoDatBytes(truncatedGeo))

            // End-to-end quarantine + restore flow (including replacing stale .corrupt)
            val target = File(tempDir, "geoip.dat")
            val staleCorrupt = File(tempDir, "geoip.dat.corrupt")
            staleCorrupt.writeText("old corrupt")
            target.writeBytes(garbage50Kb)

            val restored = XrayAssetManager.recoverGeoAsset(
                target = target,
                openAsset = { ByteArrayInputStream(validGeo) },
            )
            assertTrue("recoverGeoAsset should restore bundled asset", restored)
            assertTrue("Restored geoip.dat must pass validation", XrayAssetManager.isValidGeoDatFile(target))
            assertTrue("Corrupt file must be quarantined to .corrupt", staleCorrupt.exists())
            assertEquals(garbage50Kb.size.toLong(), staleCorrupt.length())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun srsValidationRejectsBadMagicVersionAndTruncatedZlib() {
        val validV2 = buildValidSrsBytes(version = 2)
        assertTrue(RuleSetManager.isValidSrsBytes(validV2))
        assertTrue(RuleSetManager.isValidSrsBytes(buildValidSrsBytes(version = 1)))
        assertTrue(RuleSetManager.isValidSrsBytes(buildValidSrsBytes(version = 3)))

        // Wrong magic
        val badMagic = validV2.copyOf().also { it[0] = 'X'.code.toByte() }
        assertFalse(RuleSetManager.isValidSrsBytes(badMagic))

        // Unsupported version 0 and 4
        assertFalse(RuleSetManager.isValidSrsBytes(validV2.copyOf().also { it[3] = 0 }))
        assertFalse(RuleSetManager.isValidSrsBytes(validV2.copyOf().also { it[3] = 4 }))

        // Truncated zlib stream
        assertFalse(RuleSetManager.isValidSrsBytes(validV2.copyOf(validV2.size - 12)))

        // Random garbage > 128 bytes
        val garbage = ByteArray(512) { idx -> (idx * 17).toByte() }
        assertFalse(RuleSetManager.isValidSrsBytes(garbage))

        // SHA-256 helper check ("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            RuleSetManager.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun realIpCheckerEnforces64KbLimit() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val oversized = "A".repeat((BoundedHttpReader.REAL_IP_MAX_BYTES + 1024L).toInt())
            server.enqueue(MockResponse().setResponseCode(200).setBody(oversized))
            val checker = RealIpChecker(OkHttpClient())
            val url = server.url("/ip").toString()
            val result = checker.checkPublicIpWithTargets(
                viaVpn = false,
                endpoints = listOf(IpCheckEndpoint(url, RealIpParser::parsePlainIp)),
                proxyCandidates = listOf(Proxy.NO_PROXY),
            )
            assertTrue("Oversized IP response must fail", result.isFailure)
            assertTrue(
                "Expected ResponseTooLargeException, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is ResponseTooLargeException,
            )

            server.enqueue(MockResponse().setResponseCode(200).setBody("1.2.3.4\n"))
            val ok = checker.checkPublicIpWithTargets(
                viaVpn = false,
                endpoints = listOf(IpCheckEndpoint(url, RealIpParser::parsePlainIp)),
                proxyCandidates = listOf(Proxy.NO_PROXY),
            )
            assertEquals("1.2.3.4", ok.getOrThrow().ip)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun singBoxClashApiEnforces512KbLimit() {
        val server = MockWebServer()
        server.start()
        try {
            val oversized = """{"uploadTotal":1,"downloadTotal":2,"pad":"${"x".repeat((BoundedHttpReader.CLASH_API_MAX_BYTES + 2048L).toInt())}"}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(oversized))
            val conn1 = URL(server.url("/connections").toString()).openConnection() as HttpURLConnection
            var tooLarge = false
            try {
                SingBoxCoreEngine.readClashApiTotals(conn1)
            } catch (_: ResponseTooLargeException) {
                tooLarge = true
            } finally {
                conn1.disconnect()
            }
            assertTrue("Oversized Clash API response must throw ResponseTooLargeException", tooLarge)

            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"uploadTotal":1234,"downloadTotal":5678}"""))
            val conn2 = URL(server.url("/connections").toString()).openConnection() as HttpURLConnection
            try {
                assertEquals(1234L to 5678L, SingBoxCoreEngine.readClashApiTotals(conn2))
            } finally {
                conn2.disconnect()
            }
        } finally {
            server.shutdown()
        }
    }
}
