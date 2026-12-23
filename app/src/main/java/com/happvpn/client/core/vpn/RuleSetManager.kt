package com.happvpn.client.core.vpn

import android.content.Context
import com.happvpn.client.data.db.RoutingRuleEntity
import com.happvpn.client.data.prefs.AppPrefsStore
import com.happvpn.client.data.prefs.GeoSource
import com.happvpn.client.data.prefs.RoutingPreset
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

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
    ).newBuilder()
        .connectTimeout(3_000, TimeUnit.MILLISECONDS)
        .readTimeout(3_500, TimeUnit.MILLISECONDS)
        .callTimeout(4_000, TimeUnit.MILLISECONDS)
        .build()

    fun listCachedRuleSets(): List<File> =
        cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".srs") }?.toList().orEmpty()

    fun importLocalSrs(fileName: String, bytes: ByteArray): Result<File> = runCatching {
        require(bytes.size >= 128) { "Файл .srs слишком мал (${bytes.size} байт)" }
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
        target
    }

    fun getLocalFile(tag: String): File = File(cacheDir, "$tag.srs")

    fun hasLocalCache(tag: String): Boolean {
        val f = getLocalFile(tag)
        return f.exists() && f.length() > 0L
    }

    fun remoteUrlForTag(tag: String): String {
        // SagerNet sing-geosite / sing-geoip publish single-tag .srs files compatible with `rule_set` tags.
        // runetfreedom's geosite.srs is a different bundle layout and does not match tag `geosite-ru`.
        return when {
            tag.startsWith("geoip-") ->
                "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/$tag.srs"
            else ->
                "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/$tag.srs"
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

    suspend fun ensureRuleSetCached(tag: String): Boolean = withContext(Dispatchers.IO) {
        val target = getLocalFile(tag)
        if (target.exists() && target.length() > 128L) {
            return@withContext true
        }
        val url = remoteUrlForTag(tag)
        runCatching {
            val req = Request.Builder().url(url).build()
            activeClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val bytes = readBytesLimited(resp) ?: return@withContext false
                if (bytes.size < 128) return@withContext false
                val tmp = File(cacheDir, "$tag.srs.tmp")
                try {
                    tmp.writeBytes(bytes)
                    replaceAtomically(tmp, target)
                    true
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
            }
        }.getOrDefault(false)
    }

    private fun readBytesLimited(
        resp: okhttp3.Response,
        maxBytes: Int = MAX_SRS_BYTES,
    ): ByteArray? {
        val body = resp.body ?: return null
        if (body.contentLength() > maxBytes) return null
        val stream = body.byteStream()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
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
        private const val MAX_SRS_BYTES = 20 * 1024 * 1024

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
        return tags.associateWith { tag ->
            val file = getLocalFile(tag)
            if (file.exists() && file.length() > 0L) file.absolutePath else remoteUrlForTag(tag)
        }
    }
}
