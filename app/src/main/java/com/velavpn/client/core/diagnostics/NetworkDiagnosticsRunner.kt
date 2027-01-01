package com.velavpn.client.core.diagnostics

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import com.velavpn.client.BuildConfig
import com.velavpn.client.core.vpn.RuleSetManager
import com.velavpn.client.core.vpn.VpnProxyClientFactory
import com.velavpn.client.core.vpn.VpnRuntimeState
import com.velavpn.client.core.vpn.VpnStatus
import com.velavpn.client.core.vpn.XrayAssetManager
import com.velavpn.client.data.prefs.AppPrefsStore
import com.velavpn.client.data.prefs.CoreType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

enum class DiagnosticStatus(val label: String) {
    IDLE("Ожидание"),
    RUNNING("Выполняется"),
    OK("OK"),
    WARNING("Внимание"),
    ERROR("Ошибка"),
}

@Immutable
data class DiagnosticCheckItem(
    val id: String,
    val title: String,
    val status: DiagnosticStatus,
    val summary: String,
    val detail: String = "",
    val latencyMs: Long? = null,
)

@Immutable
data class DiagnosticsSnapshot(
    val ranAtMs: Long = 0L,
    val summaryLines: List<Pair<String, String>> = emptyList(),
    val checks: List<DiagnosticCheckItem> = emptyList(),
    val isRunning: Boolean = false,
)

@Singleton
class NetworkDiagnosticsRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val prefsStore: AppPrefsStore,
    private val xrayAssetManager: XrayAssetManager,
    private val ruleSetManager: RuleSetManager,
) {
    private fun activeHttpClients(): List<OkHttpClient> = VpnProxyClientFactory.selectClients(
        baseClient = okHttpClient,
        isVpnConnected = VpnRuntimeState.status.value == VpnStatus.CONNECTED,
        updateViaVpnEnabled = prefsStore.updateViaVpnEnabled,
        tunnelMode = prefsStore.tunnelMode,
        localProxyConfig = VpnRuntimeState.localProxyConfig,
    ).map { client ->
        client.newBuilder()
            .connectTimeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    fun buildSummaryLines(activeProfileName: String): List<Pair<String, String>> {
        val status = VpnRuntimeState.status.value
        val activeCore = VpnRuntimeState.activeCore.value
        val engineLabel = when {
            VpnRuntimeState.isAmneziaWgDirectL3 && status != VpnStatus.DISCONNECTED ->
                "VelaTUN (AmneziaWG · Direct L3)"
            activeCore == CoreType.XRAY -> "Vela TUN (Xray-core)"
            activeCore == CoreType.SING_BOX -> "Libbox (sing-box)"
            else -> "Не запущен"
        }
        val stackLabel = prefsStore.velaTunStackMode.name
        val dnsLabel = if (prefsStore.customDnsEnabled && prefsStore.customDnsUrl.isNotBlank()) {
            "Custom (${prefsStore.dnsMode.name})"
        } else {
            "${prefsStore.dnsPreset.name} (${prefsStore.dnsMode.name})"
        }
        return listOf(
            "Статус VPN" to status.name,
            "Активный движок" to engineLabel,
            "Стек TUN" to stackLabel,
            "Профиль маршрутизации" to activeProfileName,
            "DNS" to dnsLabel,
            "FakeIP" to if (prefsStore.fakeIpEnabled) "Включён" else "Выключен",
            "Always-On / Lockdown" to "${if (VpnRuntimeState.isAlwaysOn.value) "Да" else "Нет"} / ${if (VpnRuntimeState.isLockdownEnabled.value) "Да" else "Нет"}",
            "Kill Switch" to if (prefsStore.killSwitchEnabled) "Включён" else "Выключен",
            "Версия Vela" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "Android SDK" to "API ${Build.VERSION.SDK_INT} (Android ${Build.VERSION.RELEASE})",
        )
    }

    suspend fun runAll(
        activeProfileName: String,
        onProgress: (DiagnosticsSnapshot) -> Unit,
    ): DiagnosticsSnapshot = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val summary = buildSummaryLines(activeProfileName)
        val checks = mutableListOf(
            DiagnosticCheckItem("ipv4", "Внешний IPv4", DiagnosticStatus.RUNNING, "Проверка..."),
            DiagnosticCheckItem("ipv6", "Внешний IPv6", DiagnosticStatus.RUNNING, "Проверка..."),
            DiagnosticCheckItem("http204", "Связность и RTT (HTTP 204)", DiagnosticStatus.RUNNING, "Проверка..."),
            DiagnosticCheckItem("dns", "DNS-резолвинг", DiagnosticStatus.RUNNING, "Проверка..."),
            DiagnosticCheckItem("assets", "Базы Geo / SRS", DiagnosticStatus.RUNNING, "Проверка..."),
        )
        fun emit(running: Boolean = true) {
            onProgress(
                DiagnosticsSnapshot(
                    ranAtMs = now,
                    summaryLines = summary,
                    checks = checks.toList(),
                    isRunning = running,
                ),
            )
        }
        emit(true)

        val clients = activeHttpClients()

        checks[0] = checkExternalIp(clients, isIpv6 = false)
        emit(true)

        checks[1] = checkExternalIp(clients, isIpv6 = true)
        emit(true)

        checks[2] = checkHttp204(clients)
        emit(true)

        checks[3] = checkDns()
        emit(true)

        checks[4] = checkGeoAndSrsAssets()
        val finalSnapshot = DiagnosticsSnapshot(
            ranAtMs = System.currentTimeMillis(),
            summaryLines = summary,
            checks = checks.toList(),
            isRunning = false,
        )
        onProgress(finalSnapshot)
        finalSnapshot
    }

    private fun checkExternalIp(clients: List<OkHttpClient>, isIpv6: Boolean): DiagnosticCheckItem {
        val id = if (isIpv6) "ipv6" else "ipv4"
        val title = if (isIpv6) "Внешний IPv6" else "Внешний IPv4"
        val urls = if (isIpv6) {
            listOf("https://api6.ipify.org")
        } else {
            listOf("https://api.ipify.org", "https://1.1.1.1/cdn-cgi/trace")
        }

        var lastErr: String? = null
        for (client in clients) {
            for (url in urls) {
                try {
                    val startNs = System.nanoTime()
                    val req = Request.Builder()
                        .url(url)
                        .cacheControl(CacheControl.FORCE_NETWORK)
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            lastErr = "HTTP ${resp.code} ($url)"
                        } else {
                            val body = com.velavpn.client.core.vpn.BoundedHttpReader.readResponseTextLimited(
                                response = resp,
                                maxBytes = com.velavpn.client.core.vpn.BoundedHttpReader.REAL_IP_MAX_BYTES,
                                label = "diag-ip",
                            ).trim()
                            val ip = if (url.endsWith("/trace")) {
                                body.lines()
                                    .firstOrNull { it.startsWith("ip=") }
                                    ?.substringAfter("ip=")
                                    ?.trim()
                                    .orEmpty()
                            } else {
                                body.lineSequence().firstOrNull()?.trim().orEmpty()
                            }
                            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                            if (ip.isNotEmpty() && ip.length <= 64) {
                                return DiagnosticCheckItem(
                                    id = id,
                                    title = title,
                                    status = DiagnosticStatus.OK,
                                    summary = ip,
                                    detail = "Источник: $url",
                                    latencyMs = elapsedMs,
                                )
                            } else {
                                lastErr = "Пустой ответ от $url"
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = "${e::class.java.simpleName}: ${e.message ?: "ошибка"}"
                }
            }
        }

        return DiagnosticCheckItem(
            id = id,
            title = title,
            status = if (isIpv6) DiagnosticStatus.WARNING else DiagnosticStatus.ERROR,
            summary = if (isIpv6) "IPv6 недоступен" else "Не удалось получить IPv4",
            detail = lastErr.orEmpty(),
        )
    }

    private fun checkHttp204(clients: List<OkHttpClient>): DiagnosticCheckItem {
        val urls = listOf(
            "https://cp.cloudflare.com/generate_204",
            "https://www.gstatic.com/generate_204",
        )
        var lastErr: String? = null
        for (client in clients) {
            for (url in urls) {
                try {
                    val startNs = System.nanoTime()
                    val req = Request.Builder()
                        .url(url)
                        .cacheControl(CacheControl.FORCE_NETWORK)
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        if (resp.code == 204 || resp.isSuccessful) {
                            val status = if (elapsedMs > 1500L) DiagnosticStatus.WARNING else DiagnosticStatus.OK
                            return DiagnosticCheckItem(
                                id = "http204",
                                title = "Связность и RTT (HTTP 204)",
                                status = status,
                                summary = "HTTP ${resp.code} · $elapsedMs мс",
                                detail = "Эндпоинт: $url",
                                latencyMs = elapsedMs,
                            )
                        } else {
                            lastErr = "HTTP ${resp.code} ($url)"
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = "${e::class.java.simpleName}: ${e.message ?: "ошибка"}"
                }
            }
        }
        return DiagnosticCheckItem(
            id = "http204",
            title = "Связность и RTT (HTTP 204)",
            status = DiagnosticStatus.ERROR,
            summary = "Нет ответа HTTP 204",
            detail = lastErr.orEmpty(),
        )
    }

    private suspend fun checkDns(): DiagnosticCheckItem {
        val probeDomain = "cloudflare.com"
        val dnsDesc = "Профиль: ${prefsStore.dnsPreset.name} (${prefsStore.dnsMode.name}), FakeIP: ${if (prefsStore.fakeIpEnabled) "ВКЛ" else "ВЫКЛ"}"
        val startNs = System.nanoTime()
        return try {
            val addresses = withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                InetAddress.getAllByName(probeDomain).toList()
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            if (!addresses.isNullOrEmpty()) {
                val sample = addresses.take(2).joinToString(", ") { it.hostAddress.orEmpty() }
                DiagnosticCheckItem(
                    id = "dns",
                    title = "DNS-резолвинг",
                    status = if (elapsedMs > 1000L) DiagnosticStatus.WARNING else DiagnosticStatus.OK,
                    summary = "$probeDomain → $sample ($elapsedMs мс)",
                    detail = dnsDesc,
                    latencyMs = elapsedMs,
                )
            } else {
                DiagnosticCheckItem(
                    id = "dns",
                    title = "DNS-резолвинг",
                    status = DiagnosticStatus.ERROR,
                    summary = "Таймаут DNS ($probeDomain)",
                    detail = dnsDesc,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticCheckItem(
                id = "dns",
                title = "DNS-резолвинг",
                status = DiagnosticStatus.ERROR,
                summary = "Ошибка DNS: ${e::class.java.simpleName}",
                detail = "${e.message.orEmpty()} | $dnsDesc",
            )
        }
    }

    private fun checkGeoAndSrsAssets(): DiagnosticCheckItem {
        return try {
            val geo = xrayAssetManager.getSummary()
            val srsFiles = ruleSetManager.listCachedRuleSets()
            val srsBytes = srsFiles.sumOf { it.length() }
            val dateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.US)
            val updatedStr = if (geo.updatedAtMs > 0L) dateFmt.format(Date(geo.updatedAtMs)) else "не обновлялись"
            val hasBothGeo = geo.geoIpBytes > 0L && geo.geoSiteBytes > 0L
            val geoIpKb = geo.geoIpBytes / 1024L
            val geoSiteKb = geo.geoSiteBytes / 1024L
            val srsKb = srsBytes / 1024L
            DiagnosticCheckItem(
                id = "assets",
                title = "Базы Geo / SRS",
                status = if (hasBothGeo) DiagnosticStatus.OK else DiagnosticStatus.WARNING,
                summary = "geoip: $geoIpKb КБ · geosite: $geoSiteKb КБ · srs: ${srsFiles.size} ($srsKb КБ)",
                detail = "Обновление Geo: $updatedStr",
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticCheckItem(
                id = "assets",
                title = "Базы Geo / SRS",
                status = DiagnosticStatus.WARNING,
                summary = "Ошибка чтения баз",
                detail = e.message.orEmpty(),
            )
        }
    }

    fun writeSanitizedReportFile(reportText: String): Result<Uri> = runCatching {
        val dir = File(context.cacheDir, DIAGNOSTICS_DIR_NAME).apply { mkdirs() }
        cleanupOldReports(dir)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "vela-diagnostics-$stamp.txt")
        file.writeText(reportText, Charsets.UTF_8)
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun cleanupOldReports(dir: File) {
        val cutoff = System.currentTimeMillis() - REPORT_MAX_AGE_MS
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        files.forEachIndexed { idx, file ->
            if (idx >= MAX_KEPT_REPORTS || file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    companion object {
        const val CHECK_TIMEOUT_MS = 5_000L
        const val DIAGNOSTICS_DIR_NAME = "diagnostics"
        private const val REPORT_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_KEPT_REPORTS = 5
    }
}
