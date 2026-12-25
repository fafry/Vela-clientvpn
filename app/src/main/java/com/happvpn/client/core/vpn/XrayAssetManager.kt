package com.happvpn.client.core.vpn

import android.content.Context
import com.happvpn.client.data.prefs.AppPrefsStore
import com.happvpn.client.data.prefs.GeoSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class GeoAssetsSummary(
    val geoIpBytes: Long,
    val geoSiteBytes: Long,
    val updatedAtMs: Long,
)

@Singleton
class XrayAssetManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val prefsStore: AppPrefsStore,
) {
    companion object {
        const val MIN_GEO_FILE_BYTES = 10_240L
        const val MAX_GEO_FILE_BYTES = 64L * 1024L * 1024L

        fun isValidGeoFileBytes(sizeBytes: Long): Boolean =
            sizeBytes in (MIN_GEO_FILE_BYTES + 1)..MAX_GEO_FILE_BYTES

        fun resolveUrls(
            source: GeoSource,
            customGeoIpUrl: String,
            customGeoSiteUrl: String,
        ): Pair<String, String> {
            return when (source) {
                GeoSource.CUSTOM -> {
                    val ip = customGeoIpUrl.trim()
                    val site = customGeoSiteUrl.trim()
                    if (ip.startsWith("http://", ignoreCase = true) ||
                        site.startsWith("http://", ignoreCase = true)
                    ) {
                        throw IllegalArgumentException("Поддерживается только HTTPS")
                    }
                    val ipUrl = if (isValidHttpsUrl(ip)) ip else GeoSource.RUNETFREEDOM.geoipUrl
                    val siteUrl = if (isValidHttpsUrl(site)) site else GeoSource.RUNETFREEDOM.geositeUrl
                    ipUrl to siteUrl
                }
                else -> source.geoipUrl to source.geositeUrl
            }
        }

        internal fun isValidHttpsUrl(url: String): Boolean =
            url.isNotBlank() && url.startsWith("https://", ignoreCase = true)
    }

    val assetDir: File
        get() = File(context.filesDir, "xray_assets").apply { mkdirs() }

    fun hasGeoAssets(): Boolean {
        val dir = ensureGeoAssetsCopied()
        val geoip = File(dir, "geoip.dat")
        val geosite = File(dir, "geosite.dat")
        return geoip.exists() && isValidGeoFileBytes(geoip.length()) &&
            geosite.exists() && isValidGeoFileBytes(geosite.length())
    }

    fun ensureGeoAssetsCopied(): File {
        val dir = assetDir
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val target = File(dir, name)
            if (!target.exists() || target.length() == 0L) {
                runCatching {
                    context.assets.open(name).use { input ->
                        target.outputStream().use { out -> input.copyTo(out) }
                    }
                    VpnRuntimeState.appendLog("Copied asset $name (${target.length()} bytes)", LogSource.XRAY)
                }.onFailure { err ->
                    VpnRuntimeState.appendLog("Asset $name not bundled in APK assets: ${err.message}", LogSource.XRAY)
                }
            }
        }
        return dir
    }

    fun getSummary(): GeoAssetsSummary {
        val dir = assetDir
        val geoIpBytes = File(dir, "geoip.dat").takeIf { it.exists() }?.length() ?: 0L
        val geoSiteBytes = File(dir, "geosite.dat").takeIf { it.exists() }?.length() ?: 0L
        return GeoAssetsSummary(
            geoIpBytes = geoIpBytes,
            geoSiteBytes = geoSiteBytes,
            updatedAtMs = prefsStore.geoAssetsUpdatedAtMs,
        )
    }

    suspend fun downloadLatestGeoAssets(): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = assetDir
            val client = VpnProxyClientFactory.selectClient(
                okHttpClient,
                VpnRuntimeState.status.value == VpnStatus.CONNECTED,
                prefsStore.updateViaVpnEnabled,
                prefsStore.tunnelMode,
            ).newBuilder()
                .callTimeout(120, TimeUnit.SECONDS)
                .build()
            val (geoIpUrl, geoSiteUrl) = resolveUrls(
                prefsStore.geoSource,
                prefsStore.customGeoIpUrl,
                prefsStore.customGeoSiteUrl,
            )
            val files = mapOf(
                "geoip.dat" to geoIpUrl,
                "geosite.dat" to geoSiteUrl,
            )
            val downloadedTmps = mutableListOf<Pair<File, File>>()
            var totalBytes = 0L
            try {
                for ((name, url) in files) {
                    if (!isValidHttpsUrl(url)) {
                        throw IllegalArgumentException("Поддерживается только HTTPS")
                    }
                    VpnRuntimeState.appendLog("Downloading $name from $url...", LogSource.XRAY)
                    val req = Request.Builder().url(url).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("Failed to download $name: HTTP ${resp.code}")
                        }
                        val body = resp.body ?: throw IllegalStateException("Empty body for $name")
                        val declaredLen = body.contentLength()
                        if (declaredLen > MAX_GEO_FILE_BYTES) {
                            throw IllegalStateException(
                                "Geo file $name exceeds max size ($declaredLen > $MAX_GEO_FILE_BYTES bytes)",
                            )
                        }
                        val tmp = File(dir, "$name.tmp")
                        tmp.delete()
                        var readBytes = 0L
                        body.byteStream().use { input ->
                            tmp.outputStream().use { output ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    readBytes += n
                                    if (readBytes > MAX_GEO_FILE_BYTES) {
                                        throw IllegalStateException(
                                            "Geo file $name exceeded limit ($MAX_GEO_FILE_BYTES bytes)",
                                        )
                                    }
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                        val tmpLen = tmp.length()
                        if (tmpLen != readBytes || !isValidGeoFileBytes(tmpLen)) {
                            tmp.delete()
                            throw IllegalStateException(
                                "Downloaded $name invalid size: $tmpLen bytes (read=$readBytes, allowed=${MIN_GEO_FILE_BYTES + 1}..$MAX_GEO_FILE_BYTES)",
                            )
                        }
                        if (declaredLen > 0 && readBytes != declaredLen) {
                            tmp.delete()
                            throw IllegalStateException(
                                "Downloaded $name truncated ($readBytes of $declaredLen bytes)",
                            )
                        }
                        downloadedTmps.add(tmp to File(dir, name))
                        totalBytes += tmpLen
                    }
                }
                for ((tmp, target) in downloadedTmps) {
                    replaceAtomically(tmp, target)
                    VpnRuntimeState.appendLog(
                        "Downloaded ${target.name} (${target.length()} bytes)",
                        LogSource.XRAY,
                    )
                }
            } catch (t: Throwable) {
                downloadedTmps.forEach { (tmp, _) -> runCatching { tmp.delete() } }
                throw t
            }
            val now = System.currentTimeMillis()
            prefsStore.geoAssetsUpdatedAtMs = now
            VpnRuntimeState.appendLog("Updated geoip.dat & geosite.dat ($totalBytes bytes)", LogSource.XRAY)
            totalBytes
        }
    }

    suspend fun importLocalGeoDat(fileName: String, bytes: ByteArray): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isValidGeoFileBytes(bytes.size.toLong())) {
                throw IllegalStateException(
                    "Invalid geo file size: ${bytes.size} bytes (min $MIN_GEO_FILE_BYTES)",
                )
            }
            val lower = fileName.lowercase()
            val targetName = when {
                lower.contains("geosite") || lower.contains("dlc") -> "geosite.dat"
                lower.contains("geoip") -> "geoip.dat"
                else -> throw IllegalArgumentException("Unknown geo file name: $fileName")
            }
            val dir = assetDir
            val tmp = File(dir, "$targetName.tmp")
            try {
                tmp.delete()
                tmp.outputStream().use { it.write(bytes) }
                val target = File(dir, targetName)
                replaceAtomically(tmp, target)
                val now = System.currentTimeMillis()
                prefsStore.geoAssetsUpdatedAtMs = now
                VpnRuntimeState.appendLog(
                    "Imported $fileName as $targetName (${target.length()} bytes)",
                    LogSource.XRAY,
                )
                target.length()
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }
    }

    private fun replaceAtomically(tmp: File, target: File) {
        val movedAtomically = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            true
        }.getOrDefault(false)
        if (movedAtomically) return

        val movedReplace = runCatching {
            java.nio.file.Files.move(
                tmp.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)
        if (movedReplace) return

        // Safe backup-swap fallback: never delete target before new file is fully written.
        val backup = File(target.parentFile, "${target.name}.bak")
        if (backup.exists()) backup.delete()
        val hadTarget = target.exists()
        if (hadTarget && !target.renameTo(backup)) {
            throw java.io.IOException("Unable to back up ${target.name} before replacing")
        }
        try {
            if (!tmp.renameTo(target)) {
                tmp.inputStream().use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
                tmp.delete()
            }
            if (backup.exists()) backup.delete()
        } catch (t: Throwable) {
            if (hadTarget && backup.exists()) {
                runCatching {
                    if (target.exists()) target.delete()
                    backup.renameTo(target)
                }
            }
            throw t
        }
    }
}