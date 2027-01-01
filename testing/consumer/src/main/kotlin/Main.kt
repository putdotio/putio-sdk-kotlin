import io.putdotio.sdk.PutioClient
import io.putdotio.sdk.PutioConfig
import io.putdotio.sdk.auth.DeviceCodeAuthState
import io.putdotio.sdk.files.FilesListQuery
import io.putdotio.sdk.files.PutioFileType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

fun main() {
    val httpClient =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"status":"OK","files":[]}""".toResponseBody())
                    .build()
            }.build()

    PutioClient(PutioConfig(clientName = "consumer"), httpClient).use { client ->
        client.setAccessToken("example")
        check(client.config.accessToken == "example")

        runBlocking {
            val query = FilesListQuery(fileType = PutioFileType.VIDEO)
            check(client.files.list(parentId = 0, query = query).files.isEmpty())
            check(label(client.deviceCodeAuth.link().first()) == "requesting")
        }
    }
    httpClient.dispatcher.executorService.shutdown()
}

// Apps switch on this type without an else branch, so a new state breaks their build.
private fun label(state: DeviceCodeAuthState): String =
    when (state) {
        DeviceCodeAuthState.Requesting -> "requesting"
        is DeviceCodeAuthState.AwaitingLink -> state.code
        DeviceCodeAuthState.Validating -> "validating"
        is DeviceCodeAuthState.Linked -> state.account.username
        is DeviceCodeAuthState.Expired -> state.reason.name
        is DeviceCodeAuthState.Failed -> state.error.toString()
    }
