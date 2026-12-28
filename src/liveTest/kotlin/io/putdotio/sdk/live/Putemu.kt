package io.putdotio.sdk.live

import io.putdotio.sdk.PutioClient
import io.putdotio.sdk.PutioConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import java.net.Proxy

internal val offline = java.lang.Boolean.getBoolean("putemu")

internal suspend fun withClient(test: suspend (PutioClient) -> Unit) {
    if (!offline) {
        LiveSupport.newAuthedClient().use { test(it) }
        return
    }

    val process =
        ProcessBuilder("putemu", "start", "--json", "--port", "0")
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
    try {
        val line = checkNotNull(process.inputStream.bufferedReader().readLine()) { "putemu exited before startup" }
        val startup = Json.parseToJsonElement(line).jsonObject
        val origin = startup.getValue("url").jsonPrimitive.content
        require(origin.matches(Regex("""http://127\.0\.0\.1:\d+""")))
        val config =
            PutioConfig(
                accessToken = startup.getValue("token").jsonPrimitive.content,
                baseUrl = "$origin/v2/",
                uploadBaseUrl = "$origin/v2/",
                webAppUrl = origin,
            )
        val http =
            OkHttpClient
                .Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .addInterceptor { chain ->
                    val request = chain.request()
                    require(request.url.toString().startsWith("$origin/")) { "Expected a request to putemu" }
                    chain.proceed(request)
                }.build()
        try {
            PutioClient(config, http).use { test(it) }
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    } finally {
        process.destroy()
        process.waitFor()
    }
}
