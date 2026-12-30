import io.putdotio.sdk.PutioClient

fun main() {
    PutioClient().use { client ->
        client.setAccessToken("example")
        check(client.config.accessToken == "example")
    }
}
