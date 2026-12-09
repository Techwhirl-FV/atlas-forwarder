package io.atlas.forwarder.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

class Reachability(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
) {
    sealed interface Result {
        data object Ok : Result
        data class Unexpected(val httpCode: Int) : Result
        data class Unreachable(val reason: String) : Result
    }

    suspend fun check(baseUrl: String): Result = withContext(Dispatchers.IO) {
        try {
            val normalized = ApiProvider.normalize(baseUrl)
            val request = Request.Builder()
                .url("${normalized}api/device/config")
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 401) {
                    Result.Ok
                } else {
                    Result.Unexpected(response.code)
                }
            }
        } catch (e: IllegalArgumentException) {
            Result.Unreachable(e.message ?: "Invalid URL")
        } catch (e: IOException) {
            Result.Unreachable(e.message ?: "Connection failed")
        } catch (e: IllegalStateException) {
            Result.Unreachable(e.message ?: "Connection failed")
        }
    }
}
