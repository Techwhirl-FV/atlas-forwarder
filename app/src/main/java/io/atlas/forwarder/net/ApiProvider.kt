package io.atlas.forwarder.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

class ApiProvider(
    private val tokens: TokenSource,
    private val client: OkHttpClient = defaultClient(tokens),
) {
    private val lock = Any()
    private var cachedUrl: String? = null
    private var cachedApi: DeviceApi? = null

    fun forUrl(baseUrl: String): DeviceApi {
        val normalized = normalize(baseUrl)
        synchronized(lock) {
            if (cachedUrl == normalized && cachedApi != null) {
                return cachedApi!!
            }
            val api = Retrofit.Builder()
                .baseUrl(normalized)
                .client(client)
                .addConverterFactory(ApiJson.lenient.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(DeviceApi::class.java)
            cachedUrl = normalized
            cachedApi = api
            return api
        }
    }

    companion object {
        fun defaultClient(tokens: TokenSource): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor(AuthInterceptor(tokens))
                .build()

        fun normalize(baseUrl: String): String {
            var trimmed = baseUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("The API URL is empty")
            }
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed = "https://$trimmed"
            }
            if (!trimmed.startsWith("https://", ignoreCase = true)) {
                throw IllegalArgumentException("Only https:// URLs are allowed")
            }
            return "$trimmed/"
        }
    }
}
