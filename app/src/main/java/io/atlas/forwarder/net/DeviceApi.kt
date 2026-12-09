package io.atlas.forwarder.net

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.POST

interface DeviceApi {
    @Headers("${ApiHeaders.NO_AUTH_HEADER}: 1")
    @POST("api/device/pair")
    suspend fun pair(@Body body: PairRequest): Response<PairResponse>

    @GET("api/device/config")
    suspend fun config(): Response<ConfigResponse>

    @POST("api/device/events")
    suspend fun events(@Body body: EventsRequest): Response<EventsResponse>

    @POST("api/device/heartbeat")
    suspend fun heartbeat(@Body body: HeartbeatRequest): Response<HeartbeatResponse>

    @POST("api/device/screen-dump")
    suspend fun screenDump(@Body body: ScreenDumpRequest): Response<Unit>
}
