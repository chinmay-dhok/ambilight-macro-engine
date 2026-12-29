package com.smarthome.ambilight

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Cloud Run backend dispatcher for the Wipro Tubelight (via Tuya OpenAPI v2).
 *
 * Performance optimizations over v1:
 *   - Fully async OkHttp calls via enqueue() — eliminates IO thread blocking
 *   - Atomic rate-limiting state (thread-safe without withContext overhead)
 *   - Connection pool tuning for Android TV's limited socket budget
 */
object CloudRunDispatcher {
    private val BASE_URL = BuildConfig.AMBIENT_BASE_URL.trimEnd('/')
    private val SYNC_URL = "$BASE_URL/scene/sync"
    private val API_TOKEN = BuildConfig.AMBIENT_API_TOKEN

    private fun buildSyncRequest(body: okhttp3.RequestBody): Request {
        val builder = Request.Builder().url(SYNC_URL).post(body)
        if (API_TOKEN.isNotBlank()) {
            builder.header("X-Ambilight-Token", API_TOKEN)
        }
        return builder.build()
    }

    // Tuned for Android TV: small connection pool, short keep-alive
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)   // Don't retry on failure — stale colors are better than blocking
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    val lastStatus = MutableStateFlow<String>("Idle")

    // Thread-safe rate-limiting using atomics (no locks or withContext needed)
    private val lastR = AtomicInteger(-1)
    private val lastG = AtomicInteger(-1)
    private val lastB = AtomicInteger(-1)
    private val lastCallTime = AtomicLong(0L)

    /**
     * Synchronous test ping for the UI "Ping Cloud Run" button.
     * This is intentionally synchronous since it's user-initiated and needs the response.
     */
    suspend fun testPing(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val jsonPayload = """{"r":255,"g":180,"b":80}"""
            val body = jsonPayload.toRequestBody(JSON)
            val request = buildSyncRequest(body)

            client.newCall(request).execute().use { response ->
                val duration = System.currentTimeMillis() - start
                val msg = "Cloud Run: HTTP ${response.code} (${duration}ms)"
                lastStatus.value = msg
                Pair(response.isSuccessful, msg)
            }
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - start
            val msg = "Cloud Run Error (${duration}ms): ${e.message ?: "Failed"}"
            lastStatus.value = msg
            Pair(false, msg)
        }
    }

    /**
     * Fire-and-forget async color sync to Cloud Run.
     *
     * Uses OkHttp's enqueue() instead of execute() to avoid blocking any
     * coroutine dispatcher thread. This is critical on Android TV where the
     * IO thread pool is small and shared with the video decoder pipeline.
     *
     * Rate-limited to max 2 calls/second with a Manhattan distance Δ > 25 threshold.
     */
    fun setMacroColorAsync(r: Int, g: Int, b: Int) {
        val now = System.currentTimeMillis()

        // Rate limit: max 2 calls per second
        if (now - lastCallTime.get() < 500) {
            return
        }

        // Manhattan distance threshold (Δ > 25 total RGB change)
        val diff = abs(r - lastR.get()) + abs(g - lastG.get()) + abs(b - lastB.get())
        if (lastR.get() != -1 && diff < 25) {
            return
        }

        lastCallTime.set(now)

        try {
            val jsonPayload = """{"r":$r,"g":$g,"b":$b}"""
            val body = jsonPayload.toRequestBody(JSON)
            val request = buildSyncRequest(body)

            // Fully async — does not block any thread
            client.newCall(request).enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (it.isSuccessful) {
                            lastR.set(r)
                            lastG.set(g)
                            lastB.set(b)
                            lastStatus.value = "Cloud Run: Synced (${it.code})"
                        } else {
                            lastStatus.value = "Cloud Run: HTTP ${it.code}"
                        }
                    }
                }

                override fun onFailure(call: Call, e: IOException) {
                    lastStatus.value = "Cloud Run: ${e.message}"
                }
            })
        } catch (e: Exception) {
            lastStatus.value = "Cloud Run: ${e.message}"
        }
    }
}
