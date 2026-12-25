package com.velavpn.client.core.connections

import com.velavpn.client.core.vpn.BoundedHttpReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SingBoxConnectionsPoller @Inject constructor(
    private val okHttpClient: OkHttpClient,
) {
    private val seenIds = mutableSetOf<String>()
    private var pollJob: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        pollJob = scope.launch(Dispatchers.IO) {
            val client = okHttpClient.newBuilder()
                .connectTimeout(1500, TimeUnit.MILLISECONDS)
                .readTimeout(1500, TimeUnit.MILLISECONDS)
                .build()
            while (isActive) {
                pollOnce(client)
                delay(1600L)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        seenIds.clear()
    }

    private fun pollOnce(client: OkHttpClient) {
        try {
            val secret = com.velavpn.client.core.vpn.VpnRuntimeState.clashApiSecret
            val req = Request.Builder()
                .url("http://127.0.0.1:9090/connections")
                .cacheControl(CacheControl.FORCE_NETWORK)
                .apply {
                    if (!secret.isNullOrBlank()) {
                        header("Authorization", "Bearer $secret")
                    }
                }
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val body = BoundedHttpReader.readResponseTextLimited(
                    response = resp,
                    maxBytes = BoundedHttpReader.CLASH_API_MAX_BYTES,
                    label = "clash-api/connections",
                )
                val parsed = ClashConnectionsParser.parseConnectionsWithIds(body)
                val activeIds = HashSet<String>(parsed.size)
                for ((id, event) in parsed) {
                    if (id.isNotBlank()) activeIds.add(id)
                    if (id.isBlank() || seenIds.add(id)) {
                        ConnectionTracker.record(event)
                    }
                }
                if (activeIds.isNotEmpty()) {
                    seenIds.retainAll(activeIds)
                }
            }
        } catch (_: Throwable) {
            // Clash API may be inactive when using Xray or disconnected; ignore cleanly.
        }
    }
}
