package com.velavpn.client.core.update

import android.os.Build
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.vpn.BoundedHttpReader
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.data.prefs.AppPrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }
}

@Singleton
class UpdateChecker @Inject constructor(
    private val prefsStore: AppPrefsStore,
    private val json: Json,
    sharedOkHttpClient: OkHttpClient,
) {
    private val baseClient: OkHttpClient = sharedOkHttpClient.newBuilder()
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .connectTimeout(10L, TimeUnit.SECONDS)
        .readTimeout(12L, TimeUnit.SECONDS)
        .build()

    fun shouldAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!prefsStore.autoCheckUpdatesEnabled) return false
        val last = prefsStore.lastUpdateCheckAtMs
        return last <= 0L || (nowMs - last) >= AUTO_CHECK_INTERVAL_MS
    }

    suspend fun checkForUpdates(
        force: Boolean = false,
        endpointUrl: String = LATEST_RELEASE_URL,
        currentVersion: String = BuildConfig.VERSION_NAME,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
        clientOverride: OkHttpClient? = null,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        if (!endpointUrl.startsWith("https://", ignoreCase = true) && clientOverride == null) {
            return@withContext UpdateCheckResult.Error("Небезопасный URL проверки обновлений (требуется HTTPS)")
        }
        val reqBuilder = Request.Builder()
            .url(endpointUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Vela/$currentVersion (Android)")
            .get()
        val cachedEtag = if (!force) prefsStore.updateCheckEtag else null
        if (!cachedEtag.isNullOrBlank()) {
            reqBuilder.header("If-None-Match", cachedEtag)
        }

        val client = clientOverride ?: run {
            val isVpn = VpnRuntimeState.status.value == com.velavpn.client.core.vpn.VpnStatus.CONNECTED
            if (isVpn && prefsStore.updateViaVpnEnabled) {
                VpnProxyClientFactory.selectClient(
                    baseClient = baseClient,
                    isVpnConnected = true,
                    updateViaVpnEnabled = true,
                    tunnelMode = prefsStore.tunnelMode,
                    localProxyConfig = VpnRuntimeState.localProxyConfig,
                )
            } else {
                baseClient
            }
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val now = System.currentTimeMillis()
                if (resp.code == 304) {
                    prefsStore.lastUpdateCheckAtMs = now
                    return@withContext UpdateCheckResult.NotModified
                }
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("GitHub API вернул HTTP ${resp.code}")
                }
                val newEtag = resp.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                val body = BoundedHttpReader.readResponseTextLimited(
                    response = resp,
                    maxBytes = MAX_RELEASE_JSON_BYTES,
                    label = "github-release",
                )
                val release = json.decodeFromString(GitHubReleaseDto.serializer(), body)
                // Persist ETag and timestamp only AFTER JSON decoding succeeds so a corrupt 200 never poisons 304 caching.
                if (newEtag != null) {
                    prefsStore.updateCheckEtag = newEtag
                }
                prefsStore.lastUpdateCheckAtMs = now
                if (release.draft || release.prerelease) {
                    return@withContext UpdateCheckResult.UpToDate
                }
                if (!isNewerVersion(release.tag_name, currentVersion)) {
                    return@withContext UpdateCheckResult.UpToDate
                }
                val apkAsset = selectApkAsset(release.assets, supportedAbis)
                    ?: return@withContext UpdateCheckResult.Error(
                        "В релизе ${release.tag_name} не найден APK для ABI (${supportedAbis.joinToString()})"
                    )
                val checksumAsset = release.assets.firstOrNull {
                    it.name.equals(CHECKSUM_FILE_NAME, ignoreCase = true)
                }
                UpdateCheckResult.UpdateAvailable(
                    AvailableUpdate(
                        version = normalizeVersionString(release.tag_name),
                        releaseName = release.name.ifBlank { release.tag_name },
                        releaseNotes = release.body,
                        releaseUrl = release.html_url,
                        apkAssetName = apkAsset.name,
                        apkDownloadUrl = apkAsset.browser_download_url,
                        apkSizeBytes = apkAsset.size,
                        checksumAssetUrl = checksumAsset?.browser_download_url,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            UpdateCheckResult.Error(t.message ?: t::class.java.simpleName)
        }
    }

    companion object {
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/fafry/Vela-clientvpn/releases/latest"
        const val CHECKSUM_FILE_NAME = "SHA256SUMS.txt"
        const val MAX_RELEASE_JSON_BYTES: Long = 256L * 1024L
        const val AUTO_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        private const val CALL_TIMEOUT_SECONDS: Long = 15L
        private val SEMVER_RE = Regex("^v?(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:[-+].*)?$", RegexOption.IGNORE_CASE)

        fun normalizeVersionString(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V")

        fun parseSemVer(raw: String): SemVer? {
            val match = SEMVER_RE.matchEntire(raw.trim()) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            return SemVer(major, minor, patch)
        }

        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remote = parseSemVer(remoteTag) ?: return false
            val current = parseSemVer(currentVersion) ?: return false
            return remote > current
        }

        fun selectApkAsset(
            assets: List<GitHubAssetDto>,
            supportedAbis: List<String>,
        ): GitHubAssetDto? {
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
            if (apks.isEmpty()) return null
            for (abi in supportedAbis) {
                val lower = abi.trim().lowercase()
                if (lower == "arm64-v8a") {
                    apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }?.let { return it }
                } else if (lower == "armeabi-v7a") {
                    apks.firstOrNull { it.name.contains("armeabi-v7a", ignoreCase = true) }?.let { return it }
                }
            }
            return apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
        }
    }
}
