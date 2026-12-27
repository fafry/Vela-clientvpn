package com.velavpn.client

import com.velavpn.client.core.update.GitHubAssetDto
import com.velavpn.client.core.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MonoreleaseUpdaterTest {

    private val mixedReleaseAssets = listOf(
        GitHubAssetDto(name = "Vela-Desktop-v1.5.0-windows-x64-setup.exe", browser_download_url = "https://example.com/setup.exe"),
        GitHubAssetDto(name = "Vela-Desktop-v1.5.0-windows-x64.msi", browser_download_url = "https://example.com/setup.msi"),
        GitHubAssetDto(name = "Vela-Desktop-v1.5.0-linux-x64.AppImage", browser_download_url = "https://example.com/app.AppImage"),
        GitHubAssetDto(name = "Vela-Desktop-v1.5.0-linux-x64.deb", browser_download_url = "https://example.com/app.deb"),
        GitHubAssetDto(name = "Vela-v1.5.0-arm64-v8a.apk", browser_download_url = "https://example.com/arm64.apk"),
        GitHubAssetDto(name = "Vela-v1.5.0-armeabi-v7a.apk", browser_download_url = "https://example.com/armv7.apk"),
        GitHubAssetDto(name = "SHA256SUMS.txt", browser_download_url = "https://example.com/SHA256SUMS.txt"),
    )

    @Test
    fun selectApkAsset_ignoresDesktopArtifacts_forArm64() {
        val picked = UpdateChecker.selectApkAsset(mixedReleaseAssets, listOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("Vela-v1.5.0-arm64-v8a.apk", picked?.name)
    }

    @Test
    fun selectApkAsset_ignoresDesktopArtifacts_forArmv7() {
        val picked = UpdateChecker.selectApkAsset(mixedReleaseAssets, listOf("armeabi-v7a"))
        assertEquals("Vela-v1.5.0-armeabi-v7a.apk", picked?.name)
    }

    @Test
    fun selectApkAsset_returnsNull_whenOnlyDesktopAssetsPresent() {
        val desktopOnly = mixedReleaseAssets.filterNot { it.name.endsWith(".apk", ignoreCase = true) }
        val picked = UpdateChecker.selectApkAsset(desktopOnly, listOf("arm64-v8a"))
        assertNull(picked)
    }
}
