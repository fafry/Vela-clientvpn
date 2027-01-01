package com.velavpn.client.core.vpn

import android.content.Context
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.GeoSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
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

        /**
         * Lightweight structural protobuf wire-format validator for Xray/v2ray
         * `GeoIPList` / `GeoSiteList` files.
         *
         * Verifies:
         *  - size is within `(MIN_GEO_FILE_BYTES, MAX_GEO_FILE_BYTES]`
         *  - every top-level record has a valid protobuf tag and wire type (no truncation/garbage)
         *  - at least one top-level `field 1` length-delimited entry exists
         *  - the first few entries themselves parse as valid length-delimited submessages
         *    containing a non-empty `field 1` (`country_code`) UTF-8/ASCII string.
         */
        fun isValidGeoDatFile(file: File): Boolean {
            if (!file.isFile) return false
            val size = file.length()
            if (!isValidGeoFileBytes(size)) return false
            return runCatching {
                BufferedInputStream(file.inputStream(), 64 * 1024).use { input ->
                    isValidGeoDatStream(input, size)
                }
            }.getOrDefault(false)
        }

        fun isValidGeoDatBytes(bytes: ByteArray): Boolean {
            if (!isValidGeoFileBytes(bytes.size.toLong())) return false
            return runCatching {
                isValidGeoDatStream(ByteArrayInputStream(bytes), bytes.size.toLong())
            }.getOrDefault(false)
        }

        internal fun isValidGeoDatStream(input: InputStream, totalBytes: Long): Boolean {
            if (!isValidGeoFileBytes(totalBytes)) return false
            var remaining = totalBytes
            var entryCount = 0
            var inspectedEntries = 0
            while (remaining > 0L) {
                val (tag, tagBytes) = readVarint(input, remaining) ?: return false
                remaining -= tagBytes
                val fieldNumber = tag ushr 3
                val wireType = (tag and 0x07L).toInt()
                if (fieldNumber <= 0L) return false

                when (wireType) {
                    0 -> { // varint
                        val (_, vBytes) = readVarint(input, remaining) ?: return false
                        remaining -= vBytes
                    }
                    1 -> { // 64-bit
                        if (!skipExact(input, 8L, remaining)) return false
                        remaining -= 8L
                    }
                    2 -> { // length-delimited
                        val (len, lenBytes) = readVarint(input, remaining) ?: return false
                        remaining -= lenBytes
                        if (len < 0L || len > remaining) return false
                        if (fieldNumber == 1L) {
                            if (len == 0L) return false
                            entryCount++
                            if (inspectedEntries < 3 && len <= 1024L * 1024L) {
                                val sample = readExactBytes(input, len.toInt()) ?: return false
                                if (!isValidGeoEntryPayload(sample)) return false
                                inspectedEntries++
                            } else {
                                if (!skipExact(input, len, remaining)) return false
                            }
                        } else {
                            if (!skipExact(input, len, remaining)) return false
                        }
                        remaining -= len
                    }
                    5 -> { // 32-bit
                        if (!skipExact(input, 4L, remaining)) return false
                        remaining -= 4L
                    }
                    else -> return false // deprecated group (3/4) or invalid wire type (6/7)
                }
            }
            // Verify stream actually ended at EOF (no trailing extra bytes beyond totalBytes).
            if (input.read() != -1) return false
            return entryCount >= 1
        }

        private fun isValidGeoEntryPayload(payload: ByteArray): Boolean {
            if (payload.isEmpty()) return false
            val stream = ByteArrayInputStream(payload)
            var remaining = payload.size.toLong()
            var hasCountryCode = false
            while (remaining > 0L) {
                val (tag, tagBytes) = readVarint(stream, remaining) ?: return false
                remaining -= tagBytes
                val fieldNumber = tag ushr 3
                val wireType = (tag and 0x07L).toInt()
                if (fieldNumber <= 0L) return false
                when (wireType) {
                    0 -> {
                        val (_, vBytes) = readVarint(stream, remaining) ?: return false
                        remaining -= vBytes
                    }
                    1 -> {
                        if (!skipExact(stream, 8L, remaining)) return false
                        remaining -= 8L
                    }
                    2 -> {
                        val (len, lenBytes) = readVarint(stream, remaining) ?: return false
                        remaining -= lenBytes
                        if (len < 0L || len > remaining) return false
                        if (fieldNumber == 1L && len > 0L) {
                            val codeBytes = readExactBytes(stream, len.toInt()) ?: return false
                            // country_code / list name is printable ASCII (e.g. "RU", "CN", "PRIVATE", "CATEGORY-ADS-ALL")
                            if (codeBytes.any { it < 0x20 || it > 0x7E }) return false
                            hasCountryCode = true
                        } else {
                            if (!skipExact(stream, len, remaining)) return false
                        }
                        remaining -= len
                    }
                    5 -> {
                        if (!skipExact(stream, 4L, remaining)) return false
                        remaining -= 4L
                    }
                    else -> return false
                }
            }
            return hasCountryCode
        }

        private fun readVarint(input: InputStream, maxBytes: Long): Pair<Long, Long>? {
            var result = 0L
            var shift = 0
            var read = 0L
            while (read < 10L && read < maxBytes) {
                val b = input.read()
                if (b < 0) return null
                read++
                result = result or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) {
                    return result to read
                }
                shift += 7
                if (shift >= 64) return null
            }
            return null
        }

        private fun skipExact(input: InputStream, count: Long, remaining: Long): Boolean {
            if (count < 0L || count > remaining) return false
            var left = count
            while (left > 0L) {
                val skipped = input.skip(left)
                if (skipped > 0L) {
                    left -= skipped
                } else {
                    if (input.read() < 0) return false
                    left--
                }
            }
            return true
        }

        private fun readExactBytes(input: InputStream, count: Int): ByteArray? {
            val out = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val n = input.read(out, offset, count - offset)
                if (n < 0) return null
                offset += n
            }
            return out
        }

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

        /**
         * Ensures [target] contains a structurally valid Geo file. If an existing
         * file is invalid (even when larger than [MIN_GEO_FILE_BYTES]), quarantines
         * it to `<name>.corrupt` (replacing any stale `.corrupt` file) and restores
         * a bundled copy from [openAsset].
         *
         * Returns `true` if a new valid bundled copy was written.
         */
        internal fun recoverGeoAsset(
            target: File,
            openAsset: () -> InputStream,
            log: (String) -> Unit = {},
        ): Boolean {
            val needsCopy = if (!target.exists() || target.length() == 0L) {
                true
            } else if (!isValidGeoDatFile(target)) {
                quarantineCorruptFile(target, log)
                true
            } else {
                false
            }
            if (!needsCopy) return false
            val parent = target.parentFile ?: return false
            parent.mkdirs()
            val tmp = File(parent, "${target.name}.asset.tmp")
            return runCatching {
                tmp.delete()
                openAsset().use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                if (isValidGeoDatFile(tmp)) {
                    replaceAtomicallyFile(tmp, target)
                    log("Copied asset ${target.name} (${target.length()} bytes)")
                    true
                } else {
                    tmp.delete()
                    log("Bundled asset ${target.name} failed geo validation")
                    false
                }
            }.onFailure { err ->
                runCatching { tmp.delete() }
                log("Asset ${target.name} not bundled in APK assets: ${err.message}")
            }.getOrDefault(false)
        }

        internal fun quarantineCorruptFile(
            target: File,
            log: (String) -> Unit = {},
        ): File? {
            if (!target.exists()) return null
            val corrupt = File(target.parentFile, "${target.name}.corrupt")
            if (corrupt.exists()) {
                corrupt.delete()
            }
            val moved = target.renameTo(corrupt)
            if (moved) {
                log("Quarantined invalid geo file ${target.name} -> ${corrupt.name} (${corrupt.length()} bytes)")
                return corrupt
            }
            runCatching { target.delete() }
            log("Deleted invalid geo file ${target.name}")
            return null
        }

        private fun replaceAtomicallyFile(tmp: File, target: File) {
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

    val assetDir: File
        get() = File(context.filesDir, "xray_assets").apply { mkdirs() }

    fun hasGeoAssets(): Boolean {
        val dir = ensureGeoAssetsCopied()
        val geoip = File(dir, "geoip.dat")
        val geosite = File(dir, "geosite.dat")
        return isValidGeoDatFile(geoip) && isValidGeoDatFile(geosite)
    }

    fun ensureGeoAssetsCopied(): File {
        val dir = assetDir
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val target = File(dir, name)
            recoverGeoAsset(
                target = target,
                openAsset = { context.assets.open(name) },
                log = { msg -> VpnRuntimeState.appendLog(msg, LogSource.XRAY) },
            )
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
                VpnRuntimeState.localProxyConfig,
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
                    val safeHost = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: "custom"
                    VpnRuntimeState.appendLog("Downloading $name from $safeHost...", LogSource.XRAY)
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
                        if (!isValidGeoDatFile(tmp)) {
                            tmp.delete()
                            throw IllegalStateException(
                                "Downloaded $name failed protobuf GeoIPList/GeoSiteList validation",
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
            if (!isValidGeoDatBytes(bytes)) {
                throw IllegalStateException(
                    "Invalid geo file format: failed protobuf GeoIPList/GeoSiteList validation",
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

    private fun replaceAtomically(tmp: File, target: File) = replaceAtomicallyFile(tmp, target)
}