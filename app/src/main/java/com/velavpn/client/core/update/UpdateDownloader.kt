package com.velavpn.client.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.velavpn.client.core.vpn.BoundedHttpReader
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.data.prefs.AppPrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Singleton
class UpdateDownloader @Inject constructor(
    private val prefsStore: AppPrefsStore,
    sharedOkHttpClient: OkHttpClient,
) {
    private val baseClient: OkHttpClient = sharedOkHttpClient.newBuilder()
        .connectTimeout(15L, TimeUnit.SECONDS)
        .readTimeout(30L, TimeUnit.SECONDS)
        .callTimeout(5L, TimeUnit.MINUTES)
        .build()

    suspend fun downloadAndVerify(
        update: AvailableUpdate,
        cacheDir: File,
        onProgress: (downloaded: Long, total: Long, label: String) -> Unit = { _, _, _ -> },
        clientOverride: OkHttpClient? = null,
        allowInsecureForTest: Boolean = false,
    ): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
        val checksumUrl = update.checksumAssetUrl?.trim().orEmpty()
        if (checksumUrl.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("В релизе отсутствует файл контрольных сумм ${UpdateChecker.CHECKSUM_FILE_NAME}; установка отменена"),
            )
        }
        if (!allowInsecureForTest && !checksumUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalStateException("URL файла контрольных сумм должен использовать HTTPS"),
            )
        }
        if (!allowInsecureForTest && !update.apkDownloadUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalStateException("URL загрузки APK должен использовать HTTPS"),
            )
        }

        val safeName = sanitizeApkFileName(update.apkAssetName)
            ?: return@withContext Result.failure(IllegalArgumentException("Некорректное имя файла APK: ${update.apkAssetName}"))

        val client = clientOverride ?: selectClient()
        val updatesDir = File(cacheDir, UPDATES_DIR_NAME).apply { mkdirs() }
        // Clean stale downloads before writing a new APK.
        updatesDir.listFiles()?.forEach { runCatching { it.delete() } }

        val partFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)

        try {
            onProgress(0L, 0L, "Загрузка ${UpdateChecker.CHECKSUM_FILE_NAME}...")
            val sumsText = executeCancellable(client, Request.Builder().url(checksumUrl).get().build()).use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Не удалось загрузить ${UpdateChecker.CHECKSUM_FILE_NAME} (HTTP ${resp.code})"),
                    )
                }
                BoundedHttpReader.readResponseTextLimited(
                    response = resp,
                    maxBytes = MAX_CHECKSUM_BYTES,
                    label = UpdateChecker.CHECKSUM_FILE_NAME,
                )
            }

            val sums = parseSha256Sums(sumsText)
            val expectedHash = sums[update.apkAssetName]
                ?: sums.entries.firstOrNull { it.key.equals(update.apkAssetName, ignoreCase = true) }?.value
                ?: return@withContext Result.failure(
                    IllegalStateException("В ${UpdateChecker.CHECKSUM_FILE_NAME} не найден хэш для ${update.apkAssetName}"),
                )

            currentCoroutineContext().ensureActive()
            onProgress(0L, update.apkSizeBytes, "Загрузка $safeName...")

            val actualHash = executeCancellable(client, Request.Builder().url(update.apkDownloadUrl).get().build()).use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Ошибка загрузки APK (HTTP ${resp.code})"),
                    )
                }
                val body = resp.body
                    ?: return@withContext Result.failure(IllegalStateException("Пустой ответ при загрузке APK"))
                val declared = body.contentLength()
                if (declared > MAX_APK_BYTES) {
                    return@withContext Result.failure(
                        IllegalStateException("Размер APK превышает лимит ${MAX_APK_BYTES / (1024 * 1024)} МБ"),
                    )
                }
                val totalExpected = if (declared > 0L) declared else update.apkSizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastProgressAtMs = 0L
                var lastProgressPct = -1
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buf)
                            if (read <= 0) break
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) {
                                throw IOException("Размер APK превышает лимит ${MAX_APK_BYTES / (1024 * 1024)} МБ")
                            }
                            digest.update(buf, 0, read)
                            output.write(buf, 0, read)
                            val nowMs = System.currentTimeMillis()
                            val pct = if (totalExpected > 0L) ((downloaded * 100L) / totalExpected).toInt() else -1
                            if (nowMs - lastProgressAtMs >= 100L || (pct >= 0 && pct != lastProgressPct) || downloaded == totalExpected) {
                                lastProgressAtMs = nowMs
                                lastProgressPct = pct
                                onProgress(downloaded, totalExpected, "Загрузка $safeName...")
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, totalExpected, "Загрузка $safeName...")
                digest.digest().joinToString("") { "%02x".format(it) }
            }

            currentCoroutineContext().ensureActive()
            val expectedBytes = hexToBytes(expectedHash)
            val actualBytes = hexToBytes(actualHash)
            if (expectedBytes == null || actualBytes == null || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
                partFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Ошибка проверки SHA-256: файл повреждён или не совпадает с ${UpdateChecker.CHECKSUM_FILE_NAME}"),
                )
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            Result.success(finalFile to actualHash)
        } catch (ce: CancellationException) {
            runCatching { partFile.delete() }
            runCatching { finalFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            runCatching { finalFile.delete() }
            Result.failure(t)
        }
    }

    private fun selectClient(): OkHttpClient {
        val isVpn = VpnRuntimeState.status.value == VpnStatus.CONNECTED
        return if (isVpn && prefsStore.updateViaVpnEnabled) {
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

    private suspend fun executeCancellable(client: OkHttpClient, request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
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

    companion object {
        const val UPDATES_DIR_NAME = "updates"
        const val MAX_CHECKSUM_BYTES: Long = 64L * 1024L
        const val MAX_APK_BYTES: Long = 200L * 1024L * 1024L
        private val SHA256_LINE_RE = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")

        fun parseSha256Sums(text: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            text.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val match = SHA256_LINE_RE.matchEntire(line) ?: return@forEach
                val hash = match.groupValues[1].lowercase()
                val fileName = match.groupValues[2].trim().removePrefix("./")
                if (fileName.isNotEmpty()) {
                    result[fileName] = hash
                }
            }
            return result
        }

        private fun sanitizeApkFileName(name: String): String? {
            val base = name.trim()
            if (base.isEmpty() || base.contains('/') || base.contains('\\') || base.contains("..")) return null
            if (!base.endsWith(".apk", ignoreCase = true)) return null
            return base
        }

        private fun hexToBytes(hex: String): ByteArray? {
            val clean = hex.trim()
            if (clean.length != 64 || clean.length % 2 != 0) return null
            return runCatching {
                ByteArray(clean.length / 2) { idx ->
                    clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }

        fun installApk(context: Context, apkFile: File): Boolean {
            if (!context.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settingsIntent)
                return false
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            return true
        }
    }
}
