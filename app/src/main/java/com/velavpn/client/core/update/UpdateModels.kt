package com.velavpn.client.core.update

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class GitHubAssetDto(
    val name: String,
    val browser_download_url: String,
    val size: Long = 0L,
    val content_type: String = "",
)

@Serializable
data class GitHubReleaseDto(
    val tag_name: String,
    val name: String = "",
    val body: String = "",
    val html_url: String = "",
    val assets: List<GitHubAssetDto> = emptyList(),
    val prerelease: Boolean = false,
    val draft: Boolean = false,
)

data class AvailableUpdate(
    val version: String,
    val releaseName: String,
    val releaseNotes: String,
    val releaseUrl: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val checksumAssetUrl: String?,
)

sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data object NotModified : UpdateCheckResult
    data class UpdateAvailable(val update: AvailableUpdate) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val label: String,
    ) : UpdateDownloadState
    data object Verifying : UpdateDownloadState
    data class ReadyToInstall(
        val apkFile: File,
        val sha256: String,
    ) : UpdateDownloadState
    data class Error(val message: String) : UpdateDownloadState
}
