package com.velavpn.client.core.vpn

import android.content.Context
import com.velavpn.client.data.db.RoutingRuleEntity
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.GeoSource
import com.velavpn.client.data.prefs.RoutingPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.InflaterInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class RuleSetMetadata(
    val sha256: String,
    val source: String,
    val sizeBytes: Long,
    val updatedAtMs: Long,
)

/**
 * Manages local `.srs` rule-set files for offline/fast sing-box startup and presets.
 * Provides official remote URL fallback when local cached `.srs` has not been prefetched yet.
 */
@Singleton
class RuleSetManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val prefsStore: AppPrefsStore,
) {
    private val cacheDir: File
        get() = File(context.filesDir, "rulesets").apply { mkdirs() }

    private fun activeClient(): OkHttpClient = VpnProxyClientFactory.selectClient(
        baseClient = okHttpClient,
        isVpnConnected = VpnRuntimeState.status.value == VpnStatus.CONNECTED,
        updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
        tunnelMode = prefsStore.tunnelMode,
        localProxyConfig = VpnRuntimeState.localProxyConfig,
    ).newBuilder()
        .connectTimeout(3_000, TimeUnit.MILLISECONDS)
        .readTimeout(3_500, TimeUnit.MILLISECONDS)
        .callTimeout(4_000, TimeUnit.MILLISECONDS)
        .build()

    fun listCachedRuleSets(): List<File> =
        cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".srs") }?.toList().orEmpty()

    /**
     * Re-downloads all currently cached `.srs` rule-sets using [activeClient] and
     * structural SRS validation, preserving existing valid files on per-file errors.
     */
    suspend fun refreshCachedRuleSets(): Result<Int> = withContext(Dispatchers.IO) {
        val tags = listCachedRuleSets()
            .map { it.name.removeSuffix(".srs") }
            .filter { isValidRuleSetTag(it) }
            .distinct()
        if (tags.isEmpty()) return@withContext Result.success(0)
        var updatedCount = 0
        var lastError: Throwable? = null
        val cacheRoot = cacheDir.canonicalFile
        val client = activeClient()
        for (tag in tags) {
            try {
                val url = remoteUrlForTag(tag)
                val req = Request.Builder().url(url).build()
                val call = client.newCall(req)
                executeCancellable(call).use { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code} refreshing $tag")
                    }
                    val bytes = BoundedHttpReader.readResponseBytesLimited(
                        response = resp,
                        maxBytes = MAX_SRS_BYTES.toLong(),
                        label = tag,
                    )
                    if (!isValidSrsBytes(bytes)) {
                        throw IllegalStateException("Invalid SRS format for $tag")
                    }
                    val target = File(cacheRoot, "$tag.srs").canonicalFile
                    val tmp = File(cacheRoot, "$tag.srs.tmp").canonicalFile
                    if (target.parentFile != cacheRoot || tmp.parentFile != cacheRoot) {
                        throw SecurityException("Invalid SRS path for $tag")
                    }
                    try {
                        tmp.writeBytes(bytes)
                        replaceAtomically(tmp, target)
                        writeRuleSetMetadata(target, bytes, source = url)
                        updatedCount++
                    } catch (t: Throwable) {
                        tmp.delete()
                        throw t
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
            }
        }
        if (updatedCount == 0 && lastError != null) {
            Result.failure(lastError!!)
        } else {
            Result.success(updatedCount)
        }
    }

    fun importLocalSrs(fileName: String, bytes: ByteArray): Result<File> = runCatching {
        require(bytes.size >= MIN_SRS_BYTES) { "Файл .srs слишком мал (${bytes.size} байт)" }
        require(isValidSrsBytes(bytes)) { "Файл .srs повреждён или имеет неподдерживаемый формат" }
        val baseName = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
            .replace("..", "")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_', ' ')
        require(baseName.isNotEmpty()) { "Некорректное имя файла .srs" }
        val cleanName = if (baseName.endsWith(".srs", ignoreCase = true)) baseName else "$baseName.srs"
        val cacheRoot = cacheDir.canonicalFile
        val target = File(cacheRoot, cleanName).canonicalFile
        require(target.parentFile == cacheRoot) { "Недопустимый путь для файла .srs" }
        val tmp = File(cacheRoot, "$cleanName.tmp").canonicalFile
        require(tmp.parentFile == cacheRoot) { "Недопустимый временный путь для файла .srs" }
        tmp.writeBytes(bytes)
        replaceAtomically(tmp, target)
        writeRuleSetMetadata(target, bytes, source = "local:$cleanName")
        target
    }

    fun validateTag(tag: String): String {
        val normalized = tag.trim().lowercase()
        require(SAFE_TAG_REGEX.matches(normalized) && !normalized.contains("..")) {
            "Недопустимый тег rule-set: $tag"
        }
        val cacheRoot = cacheDir.canonicalFile
        val target = File(cacheRoot, "$normalized.srs").canonicalFile
        require(target.parentFile == cacheRoot) { "Недопустимый путь rule-set для тега: $tag" }
        return normalized
    }

    fun getLocalFile(tag: String): File {
        val safeTag = validateTag(tag)
        val cacheRoot = cacheDir.canonicalFile
        val target = File(cacheRoot, "$safeTag.srs").canonicalFile
        require(target.parentFile == cacheRoot) { "Недопустимый путь rule-set" }
        return target
    }

    fun hasLocalCache(tag: String): Boolean {
        val f = runCatching { getLocalFile(tag) }.getOrNull() ?: return false
        return isValidSrsFile(f)
    }

    fun readRuleSetMetadata(tag: String): RuleSetMetadata? {
        val target = runCatching { getLocalFile(tag) }.getOrNull() ?: return null
        val metaFile = File(target.parentFile, "${target.name}.meta")
        if (!metaFile.isFile) return null
        return runCatching {
            metaJson.decodeFromString(RuleSetMetadata.serializer(), metaFile.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun writeRuleSetMetadata(target: File, bytes: ByteArray, source: String) {
        runCatching {
            val meta = RuleSetMetadata(
                sha256 = sha256Hex(bytes),
                source = source,
                sizeBytes = bytes.size.toLong(),
                updatedAtMs = System.currentTimeMillis(),
            )
            val metaFile = File(target.parentFile, "${target.name}.meta")
            val metaTmp = File(target.parentFile, "${target.name}.meta.tmp")
            metaTmp.writeText(metaJson.encodeToString(meta), Charsets.UTF_8)
            replaceAtomically(metaTmp, metaFile)
        }
    }

    fun remoteUrlForTag(tag: String): String {
        val safeTag = validateTag(tag)
        // SagerNet sing-geosite / sing-geoip publish single-tag .srs files compatible with `rule_set` tags.
        // runetfreedom's geosite.srs is a different bundle layout and does not match tag `geosite-ru`.
        return when {
            safeTag.startsWith("geoip-") ->
                "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/$safeTag.srs"
            else ->
                "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/$safeTag.srs"
        }
    }

    suspend fun ensureRuleSetsCachedParallel(
        tags: List<String>,
        timeoutMs: Long = 3_500L,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (tags.isEmpty()) return@withContext emptyMap()
        withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                tags.distinct().map { tag ->
                    async { ensureRuleSetCached(tag) }
                }.awaitAll()
            }
        }
        availableCachedPaths(tags)
    }

    private suspend fun executeCancellable(call: Call): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

    suspend fun ensureRuleSetCached(tag: String): Boolean = withContext(Dispatchers.IO) {
        val safeTag = runCatching { validateTag(tag) }.getOrNull() ?: return@withContext false
        val cacheRoot = cacheDir.canonicalFile
        val target = File(cacheRoot, "$safeTag.srs").canonicalFile
        if (target.parentFile != cacheRoot) return@withContext false
        if (isValidSrsFile(target)) {
            return@withContext true
        }
        val url = remoteUrlForTag(safeTag)
        try {
            val req = Request.Builder().url(url).build()
            val call = activeClient().newCall(req)
            executeCancellable(call).use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val bytes = runCatching {
                    BoundedHttpReader.readResponseBytesLimited(
                        response = resp,
                        maxBytes = MAX_SRS_BYTES.toLong(),
                        label = safeTag,
                    )
                }.getOrNull() ?: return@withContext false
                if (!isValidSrsBytes(bytes)) return@withContext false
                val tmp = File(cacheRoot, "$safeTag.srs.tmp").canonicalFile
                if (tmp.parentFile != cacheRoot) return@withContext false
                try {
                    tmp.writeBytes(bytes)
                    replaceAtomically(tmp, target)
                    writeRuleSetMetadata(target, bytes, source = url)
                    true
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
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

    companion object {
        const val MIN_SRS_BYTES = 128
        private const val MAX_SRS_BYTES = 20 * 1024 * 1024
        private const val MAX_SRS_DECOMPRESSED_BYTES = 64L * 1024L * 1024L
        private val SRS_MAGIC = byteArrayOf(0x53, 0x52, 0x53) // "SRS"
        private val SAFE_TAG_REGEX = Regex("^(geosite|geoip)-[a-z0-9._-]+$")
        private val metaJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        /**
         * Validates sing-box binary rule-set (`.srs`) format:
         *  - magic bytes `SRS` (`0x53, 0x52, 0x53`)
         *  - version byte in `1..3`
         *  - valid, complete zlib-compressed payload (bounded against zip bombs)
         */
        fun isValidSrsBytes(bytes: ByteArray, minBytes: Int = MIN_SRS_BYTES): Boolean {
            if (bytes.size < minBytes || bytes.size < 6 || bytes.size > MAX_SRS_BYTES) return false
            if (bytes[0] != SRS_MAGIC[0] || bytes[1] != SRS_MAGIC[1] || bytes[2] != SRS_MAGIC[2]) {
                return false
            }
            val version = bytes[3].toInt() and 0xFF
            if (version !in 1..3) return false
            return runCatching {
                val inflater = java.util.zip.Inflater(false)
                try {
                    InflaterInputStream(
                        ByteArrayInputStream(bytes, 4, bytes.size - 4),
                        inflater,
                    ).use { zis ->
                        val buf = ByteArray(4096)
                        var total = 0L
                        while (true) {
                            val n = zis.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > MAX_SRS_DECOMPRESSED_BYTES) return false
                        }
                        total > 0L && inflater.finished()
                    }
                } finally {
                    inflater.end()
                }
            }.getOrDefault(false)
        }

        fun isValidSrsFile(file: File, minBytes: Int = MIN_SRS_BYTES): Boolean {
            if (!file.isFile) return false
            val size = file.length()
            if (size < minBytes || size > MAX_SRS_BYTES) return false
            return runCatching {
                isValidSrsBytes(file.readBytes(), minBytes = minBytes)
            }.getOrDefault(false)
        }

        fun isValidRuleSetTag(tag: String): Boolean {
            val normalized = tag.trim().lowercase()
            return SAFE_TAG_REGEX.matches(normalized) && !normalized.contains("..")
        }

        fun collectNeededRuleSetTags(
            routingProfilesEnabled: Boolean,
            preset: RoutingPreset,
            bypassCountryCode: String,
            customRules: List<RoutingRuleEntity>,
        ): List<String> {
            if (!routingProfilesEnabled) return emptyList()
            val country = bypassCountryCode.trim().lowercase().ifBlank { "ru" }
            return buildList {
                when (preset) {
                    RoutingPreset.BYPASS_LOCAL_AND_COUNTRY -> {
                        add("geosite-$country")
                        add("geoip-$country")
                    }
                    RoutingPreset.ADBLOCK -> add("geosite-category-ads-all")
                    RoutingPreset.ALL_VPN -> Unit
                }
                customRules
                    .filter { it.enabled }
                    .map { it.pattern.trim().lowercase() }
                    .filter { it.startsWith("geosite:") || it.startsWith("geoip:") }
                    .forEach { add(it.replaceFirst(':', '-')) }
            }.distinct()
        }
    }

    fun availableCachedPaths(tags: List<String>): Map<String, String> {
        return tags.mapNotNull { raw ->
            runCatching { validateTag(raw) }.getOrNull()
        }.associateWith { tag ->
            val file = getLocalFile(tag)
            if (isValidSrsFile(file)) file.absolutePath else remoteUrlForTag(tag)
        }
    }
}
