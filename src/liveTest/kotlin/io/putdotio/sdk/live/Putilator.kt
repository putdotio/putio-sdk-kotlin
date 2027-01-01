package io.putdotio.sdk.live

import io.putdotio.sdk.PutioClient
import io.putdotio.sdk.PutioConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal val offline = java.lang.Boolean.getBoolean("putilator")

/**
 * Runs putilator as a direct child that cannot outlive this JVM. SIGKILL and `Runtime.halt` skip shutdown hooks, and Gradle
 * waits while a putilator left behind holds the worker's stderr.
 *
 * Only this JVM can write to fd 3, so `read` ends when the JVM does, or when the JVM closes the pipe after putilator ended.
 * A new `sh` then reads its current parent. If that is no longer putilator, its PID may belong to another process.
 * On Ctrl-C, Gradle sends TERM to the watcher too. It ignores that, because putilator may still have to be killed.
 */
private val startPutilator =
    """
    exec 3<&0 </dev/null
    { trap '' TERM; read -r _ <&3; exec sh -c '[ "${'$'}PPID" = "$1" ] && kill -KILL "$1"' sh $$; } >/dev/null 2>&1 &
    exec putilator start --json --port 0 3<&-
    """.trimIndent()

internal suspend fun withClient(test: suspend (PutioClient) -> Unit) {
    if (!offline) {
        LiveSupport.newAuthedClient().use { test(it) }
        return
    }

    val process =
        ProcessBuilder("sh", "-c", startPutilator)
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start()
    try {
        val line =
            checkNotNull(
                CompletableFuture
                    .supplyAsync { process.inputStream.bufferedReader().readLine() }
                    .completeOnTimeout(null, 10, TimeUnit.SECONDS)
                    .join(),
            ) { "putilator exited before startup or took over 10 seconds" }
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
                    require(request.url.toString().startsWith("$origin/")) { "Expected a request to putilator" }
                    chain.proceed(request)
                }.build()
        try {
            val secret = startup.getValue("secret").jsonPrimitive.content
            PutioClient(config, http).use { client ->
                // `use` keeps a test failure and adds a log failure to it as suppressed.
                AutoCloseable { checkLog(http, origin, secret) }.use { test(client) }
            }
        } finally {
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    } finally {
        try {
            // `process.destroy()` also closes the pipe, which would end putilator before it can stop by itself.
            process.toHandle().destroy()
            if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

/** putilator can answer 200 and still ignore an option, so only its log shows that it knew every request. */
private fun checkLog(
    http: OkHttpClient,
    origin: String,
    secret: String,
) {
    val request =
        Request
            .Builder()
            .url("$origin/_putilator/log")
            .header("Authorization", "Bearer $secret")
            .build()
    val log =
        http.newCall(request).execute().use { response ->
            check(response.code == 200) { "putilator log returned HTTP ${response.code}" }
            Json.parseToJsonElement(response.body.string()).jsonObject
        }
    val dropped = log.getValue("dropped").jsonPrimitive.int
    check(dropped == 0) { "putilator dropped $dropped requests from its log" }
    val requests = log.getValue("requests").jsonArray.map { it.jsonObject }
    check(requests.isNotEmpty()) { "putilator logged no requests" }
    val shown = setOf("method", "path", "status", "unknown_options")
    val unknown =
        requests
            .filter { it.getValue("unknown").jsonPrimitive.boolean }
            .map { entry -> entry.filterKeys { it in shown } }
    check(unknown.isEmpty()) { "putilator does not know every request or option: $unknown" }
}
