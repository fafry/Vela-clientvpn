package com.velavpn.client.core.connections

import com.velavpn.client.core.vpn.BoundedHttpReader
import com.velavpn.client.core.vpn.LogSource
import com.velavpn.client.core.vpn.VpnRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SingBoxConnectionsPoller internal constructor(
    private val okHttpClient: OkHttpClient,
    private val endpointUrl: String,
    private val pollIntervalMs: Long,
    private val readTimeoutMs: Long,
    private val eventSink: (ConnectionEvent) -> Unit,
) {
    @Inject
    constructor(okHttpClient: OkHttpClient) : this(
        okHttpClient = okHttpClient,
        endpointUrl = DEFAULT_ENDPOINT_URL,
        pollIntervalMs = DEFAULT_POLL_INTERVAL_MS,
        readTimeoutMs = DEFAULT_TIMEOUT_MS,
        eventSink = ConnectionTracker::record,
    )

    private val activeCall = AtomicReference<Call?>(null)
    private val generation = AtomicLong(0L)
    private var pollJob: Job? = null
    private val lastErrorLogMs = AtomicLong(0L)

    fun start(scope: CoroutineScope) {
        val myGen = generation.incrementAndGet()
        activeCall.getAndSet(null)?.cancel()
        pollJob?.cancel()
        pollJob = scope.launch(Dispatchers.IO) {
            val client = okHttpClient.newBuilder()
                .connectTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .build()
            val localSeenIds = mutableSetOf<String>()
            try {
                while (isActive && myGen == generation.get()) {
                    pollOnce(client, myGen, localSeenIds)
                    if (!isActive || myGen != generation.get()) break
                    delay(pollIntervalMs)
                }
            } finally {
                if (generation.get() == myGen) {
                    activeCall.getAndSet(null)?.cancel()
                }
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        activeCall.getAndSet(null)?.cancel()
        pollJob?.cancel()
        pollJob = null
    }

    private suspend fun pollOnce(
        client: OkHttpClient,
        myGen: Long,
        seenIds: MutableSet<String>,
    ) {
        if (myGen != generation.get() || !currentCoroutineContext().isActive) return
        val secret = VpnRuntimeState.clashApiSecret
        val req = Request.Builder()
            .url(endpointUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .apply {
                if (!secret.isNullOrBlank()) {
                    header("Authorization", "Bearer $secret")
                }
            }
            .get()
            .build()

        val call = client.newCall(req)
        activeCall.set(call)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        try {
            if (myGen != generation.get() || !currentCoroutineContext().isActive) {
                call.cancel()
                return
            }
            call.execute().use { resp ->
                if (!resp.isSuccessful || myGen != generation.get()) return
                val body = BoundedHttpReader.readResponseTextLimited(
                    response = resp,
                    maxBytes = BoundedHttpReader.CLASH_API_MAX_BYTES,
                    label = "clash-api/connections",
                )
                if (myGen != generation.get() || !currentCoroutineContext().isActive) return
                val parsed = ClashConnectionsParser.parseConnectionsWithIds(body)
                if (myGen != generation.get() || !currentCoroutineContext().isActive) return

                val activeIds = HashSet<String>(parsed.size)
                for ((id, event) in parsed) {
                    if (myGen != generation.get()) return
                    if (id.isNotBlank()) activeIds.add(id)
                    if (id.isBlank() || seenIds.add(id)) {
                        eventSink(event)
                    }
                }
                if (activeIds.isNotEmpty()) {
                    seenIds.retainAll(activeIds)
                } else {
                    seenIds.clear()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            if (myGen == generation.get() && !call.isCanceled()) {
                logThrottled("Clash API poll IO error: ${e::class.java.simpleName}: ${e.message}")
            }
        } catch (e: SerializationException) {
            if (myGen == generation.get()) {
                logThrottled("Clash API poll parse error: ${e::class.java.simpleName}: ${e.message}")
            }
        } catch (e: IllegalArgumentException) {
            if (myGen == generation.get()) {
                logThrottled("Clash API poll invalid data: ${e.message}")
            }
        } finally {
            cancelHandle?.dispose()
            activeCall.compareAndSet(call, null)
        }
    }

    private fun logThrottled(message: String) {
        val now = System.currentTimeMillis()
        val prev = lastErrorLogMs.get()
        if (now - prev >= ERROR_LOG_THROTTLE_MS && lastErrorLogMs.compareAndSet(prev, now)) {
            VpnRuntimeState.appendLog(message, LogSource.SING_BOX)
        }
    }

    companion object {
        private const val DEFAULT_ENDPOINT_URL = "http://127.0.0.1:9090/connections"
        private const val DEFAULT_POLL_INTERVAL_MS = 1600L
        private const val DEFAULT_TIMEOUT_MS = 1500L
        private const val ERROR_LOG_THROTTLE_MS = 30_000L
    }
}
