package com.hooker

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class HookerHttpClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(40, TimeUnit.SECONDS)
        .build()

    /** Call from a worker thread, never from Android's main thread. */
    fun requestReply(endpoint: String, message: String): Result<String> = runCatching {
        require(endpoint.startsWith("https://") || endpoint.startsWith("http://10.0.2.2:")) {
            "Use HTTPS, or http://10.0.2.2:<port> for emulator-local development."
        }
        val payload = JSONObject().put("message", message).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder().url(endpoint).post(payload)
            .header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            JSONObject(response.body?.string().orEmpty()).getString("reply")
        }
    }
}
