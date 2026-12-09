package io.atlas.forwarder.net

import android.util.Log
import okhttp3.Interceptor
import okhttp3.Response

class AuthInterceptor(private val tokens: TokenSource) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val noAuth = original.header(ApiHeaders.NO_AUTH_HEADER) != null
        val builder = original.newBuilder().removeHeader(ApiHeaders.NO_AUTH_HEADER)

        if (!noAuth) {
            val token = tokens.token()
            if (!token.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $token")
            }
        }

        val response = chain.proceed(builder.build())
        if (!noAuth && response.code == 401) {
            val body = runCatching { response.peekBody(PEEK_BYTES).string() }.getOrNull()
            val error = body?.let {
                runCatching { ApiJson.lenient.decodeFromString(ApiError.serializer(), it) }.getOrNull()
            }
            if (error?.code == ApiError.DEVICE_REVOKED) {
                Log.w(TAG, "Device token revoked by server; clearing local pairing")
                tokens.onRevoked()
            }
        }
        return response
    }

    companion object {
        private const val TAG = "AtlasForwarder"
        private const val PEEK_BYTES = 4096L
    }
}
