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
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
        return f.exists() && f.length() > 128L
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
        if (target.exists() && target.length() > 128L) {
            return@withContext true
        }
        val url = remoteUrlForTag(safeTag)
        try {
            val req = Request.Builder().url(url).build()
            val call = activeClient().newCall(req)
            executeCancellable(call).use { resp ->
                if (!resp.isSuccessful) return@withContext false
                val bytes = readBytesLimited(resp) ?: return@withContext false
                if (bytes.size < 128) return@withContext false
                val tmp = File(cacheRoot, "$safeTag.srs.tmp").canonicalFile
                if (tmp.parentFile != cacheRoot) return@withContext false
                try {
                    tmp.writeBytes(bytes)
                    replaceAtomically(tmp, target)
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
        private val SAFE_TAG_REGEX = Regex("^(geosite|geoip)-[a-z0-9._-]+$")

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
            if (file.exists() && file.length() > 128L) file.absolutePath else remoteUrlForTag(tag)
        }
    }
}
