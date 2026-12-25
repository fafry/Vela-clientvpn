package com.velavpn.client.core.vpn

import androidx.compose.runtime.Immutable
import com.velavpn.client.core.subscription.CountryFlagResolver
import com.velavpn.client.data.prefs.TunnelMode
import java.net.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Immutable
data class RealIpInfo(
    val ip: String,
    val country: String,
    val countryCode: String,
    val flagEmoji: String,
    val city: String,
    val providerOrAsn: String,
    val responseTimeMs: Long,
    val viaVpn: Boolean,
)

object RealIpParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun parseObj(jsonStr: String): JsonObject? = runCatching {
        json.parseToJsonElement(jsonStr).jsonObject
    }.getOrNull()

    private fun JsonObject.str(vararg keys: String): String {
        for (k in keys) {
            val v = this[k]?.jsonPrimitive?.contentOrNull
            if (!v.isNullOrBlank()) return v.trim()
        }
        return ""
    }

    private fun formatProvider(orgOrIsp: String, asn: String): String {
        val cleanAsn = asn.trim().let { raw ->
            if (raw.isNotEmpty() && !raw.startsWith("AS", ignoreCase = true)) "AS$raw" else raw
        }
        return when {
            orgOrIsp.isNotBlank() && cleanAsn.isNotBlank() && !orgOrIsp.contains(cleanAsn, ignoreCase = true) ->
                "$orgOrIsp ($cleanAsn)"
            orgOrIsp.isNotBlank() -> orgOrIsp
            cleanAsn.isNotBlank() -> cleanAsn
            else -> "Unknown"
        }
    }

    fun parseIpWhoIs(jsonStr: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val root = parseObj(jsonStr) ?: return null
        if (root["success"]?.jsonPrimitive?.booleanOrNull == false) return null
        val ip = root.str("ip", "query")
        if (ip.isBlank()) return null
        val country = root.str("country", "continent")
        val countryCode = root.str("country_code", "countryCode")
        val city = root.str("city", "region")
        val conn = root["connection"] as? JsonObject
        val orgOrIsp = conn?.str("isp", "org") ?: root.str("isp", "org")
        val asn = conn?.str("asn") ?: root.str("asn")
        return RealIpInfo(
            ip = ip,
            country = country,
            countryCode = countryCode,
            flagEmoji = CountryFlagResolver.resolve(countryCode.ifBlank { country }).first,
            city = city,
            providerOrAsn = formatProvider(orgOrIsp, asn),
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }

    fun parseIpApiCo(jsonStr: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val root = parseObj(jsonStr) ?: return null
        val ip = root.str("ip", "query")
        if (ip.isBlank()) return null
        val country = root.str("country_name", "country")
        val countryCode = root.str("country_code", "countryCode")
        val city = root.str("city", "region")
        val org = root.str("org", "organization", "isp")
        val asn = root.str("asn")
        return RealIpInfo(
            ip = ip,
            country = country,
            countryCode = countryCode,
            flagEmoji = CountryFlagResolver.resolve(countryCode.ifBlank { country }).first,
            city = city,
            providerOrAsn = formatProvider(org, asn),
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }

    fun parseIpSb(jsonStr: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val root = parseObj(jsonStr) ?: return null
        val ip = root.str("ip", "query")
        if (ip.isBlank()) return null
        val country = root.str("country", "country_name")
        val countryCode = root.str("country_code", "countryCode")
        val city = root.str("city", "region")
        val org = root.str("isp", "organization", "asn_organization", "org")
        val asn = root.str("asn")
        return RealIpInfo(
            ip = ip,
            country = country,
            countryCode = countryCode,
            flagEmoji = CountryFlagResolver.resolve(countryCode.ifBlank { country }).first,
            city = city,
            providerOrAsn = formatProvider(org, asn),
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }

    private fun looksLikeIp(raw: String): Boolean {
        val v = raw.trim()
        if (v.isEmpty()) return false
        if (v.contains(':')) {
            return v.any { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' } &&
                v.all { it.isDigit() || it == ':' || it == '.' || it in 'a'..'f' || it in 'A'..'F' }
        }
        val parts = v.split('.')
        return parts.size == 4 && parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && (p.toIntOrNull() in 0..255)
        }
    }

    fun parseIpify(jsonStr: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val root = parseObj(jsonStr) ?: return parsePlainIp(jsonStr, responseTimeMs, viaVpn)
        val ip = root.str("ip", "query", "origin")
        if (ip.isBlank() || !looksLikeIp(ip)) return null
        return RealIpInfo(
            ip = ip,
            country = "",
            countryCode = "",
            flagEmoji = "\uD83C\uDF10",
            city = "",
            providerOrAsn = "Unknown",
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }

    fun parseIfconfigMe(jsonStr: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val root = parseObj(jsonStr) ?: return parsePlainIp(jsonStr, responseTimeMs, viaVpn)
        val ip = root.str("ip_addr", "ip", "origin")
        if (ip.isBlank() || !looksLikeIp(ip)) return null
        val country = root.str("country_name", "country")
        val countryCode = root.str("country_code", "countryCode")
        val org = root.str("as_organization", "as_org", "organization", "isp")
        val asn = root.str("as_number", "asn")
        return RealIpInfo(
            ip = ip,
            country = country,
            countryCode = countryCode,
            flagEmoji = CountryFlagResolver.resolve(countryCode.ifBlank { country }).first,
            city = root.str("city", "region"),
            providerOrAsn = formatProvider(org, asn),
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }

    fun parsePlainIp(raw: String, responseTimeMs: Long, viaVpn: Boolean): RealIpInfo? {
        val candidate = raw.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        if (!looksLikeIp(candidate)) return null
        return RealIpInfo(
            ip = candidate,
            country = "",
            countryCode = "",
            flagEmoji = "\uD83C\uDF10",
            city = "",
            providerOrAsn = "Unknown",
            responseTimeMs = responseTimeMs,
            viaVpn = viaVpn,
        )
    }
}

internal data class IpCheckEndpoint(
    val url: String,
    val parser: (String, Long, Boolean) -> RealIpInfo?,
)

@Singleton
class RealIpChecker @Inject constructor(
    private val okHttpClient: OkHttpClient,
) {
    private val endpoints = listOf(
        IpCheckEndpoint("https://ipwho.is/", RealIpParser::parseIpWhoIs),
        IpCheckEndpoint("https://ipapi.co/json/", RealIpParser::parseIpApiCo),
        IpCheckEndpoint("https://api.ip.sb/geoip", RealIpParser::parseIpSb),
        IpCheckEndpoint("https://ifconfig.me/all.json", RealIpParser::parseIfconfigMe),
        IpCheckEndpoint("https://api.ipify.org?format=json", RealIpParser::parseIpify),
        IpCheckEndpoint("https://icanhazip.com", RealIpParser::parsePlainIp),
    )

    suspend fun checkPublicIp(
        viaVpn: Boolean,
        tunnelMode: TunnelMode = TunnelMode.TUN_AND_PROXY,
    ): Result<RealIpInfo> {
        val proxyCandidates = if (viaVpn) {
            VpnProxyClientFactory.resolveProxyCandidates(
                isVpnConnected = true,
                updateViaVpnEnabled = true,
                tunnelMode = tunnelMode,
                localProxyConfig = VpnRuntimeState.localProxyConfig,
            )
        } else {
            listOf(Proxy.NO_PROXY)
        }
        val activeProxyCfg = if (viaVpn) VpnRuntimeState.localProxyConfig else null
        return checkPublicIpWithTargets(
            viaVpn = viaVpn,
            endpoints = endpoints,
            proxyCandidates = proxyCandidates,
            proxyAuth = activeProxyCfg?.takeIf { it.hasAuth }?.let { it.username!! to it.password!! },
        )
    }

    internal suspend fun checkPublicIpWithTargets(
        viaVpn: Boolean,
        endpoints: List<IpCheckEndpoint>,
        proxyCandidates: List<Proxy>,
        proxyAuth: Pair<String, String>? = null,
    ): Result<RealIpInfo> = withContext(Dispatchers.IO) {
        val effectiveProxies = if (viaVpn) {
            proxyCandidates.ifEmpty {
                return@withContext Result.failure(IOException("Локальный прокси VPN недоступен"))
            }
        } else {
            listOf(Proxy.NO_PROXY)
        }

        var lastError: Throwable? = null
        for (proxy in effectiveProxies) {
            val proxyLabel = describeProxy(proxy)
            for (endpoint in endpoints) {
                try {
                    val started = System.currentTimeMillis()
                    val body = execute(endpoint.url, proxy, proxyAuth)
                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    val info = endpoint.parser(body, elapsed, viaVpn)
                    if (info != null) {
                        log("OK via $proxyLabel -> ${endpoint.url} ip=${info.ip} (${elapsed}ms)")
                        return@withContext Result.success(info)
                    }
                    lastError = IOException("Unparsable response from ${endpoint.url}")
                    log("FAIL ${endpoint.url} via $proxyLabel: unparsable body")
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    lastError = t
                    log("FAIL ${endpoint.url} via $proxyLabel: ${t::class.java.simpleName}: ${t.message}")
                }
            }
            if (proxy != effectiveProxies.last()) {
                log("All endpoints failed via $proxyLabel; falling back to next proxy")
            }
        }
        val finalErr = lastError ?: IOException("All IP check endpoints failed")
        log("All attempts failed (viaVpn=$viaVpn): ${finalErr::class.java.simpleName}: ${finalErr.message}")
        Result.failure(finalErr)
    }

    private fun describeProxy(proxy: Proxy): String =
        if (proxy == Proxy.NO_PROXY) "DIRECT" else "${proxy.type().name} ${proxy.address()}"

    private fun log(message: String) {
        runCatching { VpnRuntimeState.appendLog("[RealIpChecker] $message", LogSource.APP) }
    }

    private suspend fun execute(
        url: String,
        proxy: Proxy,
        proxyAuth: Pair<String, String>? = null,
    ): String = suspendCancellableCoroutine { cont ->
        val client = okHttpClient.newBuilder()
            .connectTimeout(6_000, TimeUnit.MILLISECONDS)
            .readTimeout(6_000, TimeUnit.MILLISECONDS)
            .callTimeout(8_000, TimeUnit.MILLISECONDS)
            .proxy(proxy)
            .apply {
                if (proxyAuth != null && proxy.type() == Proxy.Type.HTTP) {
                    proxyAuthenticator(
                        VpnProxyClientFactory.buildProxyAuthenticator(proxyAuth.first, proxyAuth.second),
                    )
                }
            }
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/plain;q=0.8")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .get()
            .build()

        val call: Call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val body = try {
                        BoundedHttpReader.readResponseTextLimited(
                            response = r,
                            maxBytes = BoundedHttpReader.REAL_IP_MAX_BYTES,
                            label = url,
                        )
                    } catch (e: ResponseTooLargeException) {
                        call.cancel()
                        if (!cont.isCancelled) cont.resumeWithException(e)
                        return
                    } catch (e: IOException) {
                        if (!cont.isCancelled) cont.resumeWithException(e)
                        return
                    }
                    if (cont.isCancelled) return
                    if (!r.isSuccessful || body.isBlank()) {
                        cont.resumeWithException(IOException("HTTP ${r.code} for $url"))
                        return
                    }
                    cont.resume(body)
                }
            }
        })
    }
}
