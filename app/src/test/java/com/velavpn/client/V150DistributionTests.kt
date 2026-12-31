package com.velavpn.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

class V150DistributionTests {

    private fun resolveRepoRoot(): File {
        val candidates = listOf(File("."), File(".."))
        return candidates.firstOrNull { File(it, "fastlane/metadata/android").isDirectory }
            ?: error("Could not locate fastlane/metadata/android from ${File(".").absolutePath}")
    }

    private fun readStrictUtf8(file: File): String {
        val bytes = file.readBytes()
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw AssertionError("File ${file.path} is not valid UTF-8", e)
        }
    }

    private fun readCurrentVersionCode(repoRoot: File): Int {
        val gradleText = readStrictUtf8(File(repoRoot, "app/build.gradle.kts"))
        val match = Regex("""versionCode\s*=\s*(\d+)""").find(gradleText)
        assertNotNull("versionCode must exist in app/build.gradle.kts", match)
        return match!!.groupValues[1].toInt()
    }

    @Test
    fun fastlaneTextMetadataRespectsFdroidAndIzzyLimits() {
        val repoRoot = resolveRepoRoot()
        val versionCode = readCurrentVersionCode(repoRoot)
        val fastlaneRoot = File(repoRoot, "fastlane/metadata/android")

        val locales = listOf("en-US", "ru-RU")
        for (locale in locales) {
            val localeDir = File(fastlaneRoot, locale)
            assertTrue("Missing fastlane locale dir: ${localeDir.path}", localeDir.isDirectory)

            val titleFile = File(localeDir, "title.txt")
            assertTrue("Missing ${titleFile.path}", titleFile.isFile)
            val title = readStrictUtf8(titleFile)
            assertTrue("$locale title.txt must not be blank", title.isNotBlank())
            assertFalse("$locale title.txt must be single line", title.contains('\n') || title.contains('\r'))
            assertTrue("$locale title.txt exceeds 30 chars (${title.length})", title.length <= 30)

            val shortDescFile = File(localeDir, "short_description.txt")
            assertTrue("Missing ${shortDescFile.path}", shortDescFile.isFile)
            val shortDesc = readStrictUtf8(shortDescFile)
            assertTrue("$locale short_description.txt must not be blank", shortDesc.isNotBlank())
            assertFalse(
                "$locale short_description.txt must be single line",
                shortDesc.contains('\n') || shortDesc.contains('\r'),
            )
            assertTrue(
                "$locale short_description.txt exceeds 80 chars (${shortDesc.length})",
                shortDesc.length <= 80,
            )

            val fullDescFile = File(localeDir, "full_description.txt")
            assertTrue("Missing ${fullDescFile.path}", fullDescFile.isFile)
            val fullDesc = readStrictUtf8(fullDescFile)
            assertTrue("$locale full_description.txt must not be blank", fullDesc.isNotBlank())
            assertTrue(
                "$locale full_description.txt exceeds 4000 chars (${fullDesc.length})",
                fullDesc.length <= 4000,
            )

            val changelogsDir = File(localeDir, "changelogs")
            assertTrue("Missing ${changelogsDir.path}", changelogsDir.isDirectory)
            val currentChangelog = File(changelogsDir, "$versionCode.txt")
            assertTrue(
                "Missing changelog for current versionCode $versionCode: ${currentChangelog.path}",
                currentChangelog.isFile,
            )
            val changelogFiles = changelogsDir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty()
            assertTrue("Expected at least one changelog file in ${changelogsDir.path}", changelogFiles.isNotEmpty())
            for (cl in changelogFiles) {
                val text = readStrictUtf8(cl)
                assertTrue("${cl.path} must not be blank", text.isNotBlank())
                assertTrue("${cl.path} exceeds 500 chars (${text.length})", text.length <= 500)
            }
        }
    }

    @Test
    fun fastlaneIconIsValid512x512PngAndScreenshotsDirExists() {
        val repoRoot = resolveRepoRoot()
        val iconFile = File(repoRoot, "fastlane/metadata/android/en-US/images/icon.png")
        assertTrue("Missing fastlane icon: ${iconFile.path}", iconFile.isFile)
        val bytes = iconFile.readBytes()
        assertTrue("icon.png must be at least 24 bytes", bytes.size >= 24)

        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertTrue("icon.png must have valid PNG signature", bytes.sliceArray(0 until 8).contentEquals(pngSig))

        val ihdrType = String(bytes, 12, 4, StandardCharsets.US_ASCII)
        assertEquals("IHDR", ihdrType)

        val buf = ByteBuffer.wrap(bytes, 16, 8)
        val width = buf.int
        val height = buf.int
        assertEquals("icon.png width must be 512", 512, width)
        assertEquals("icon.png height must be 512", 512, height)

        val screenshotsDir = File(repoRoot, "fastlane/metadata/android/en-US/images/phoneScreenshots")
        assertTrue("Missing phoneScreenshots dir: ${screenshotsDir.path}", screenshotsDir.isDirectory)
    }
}
