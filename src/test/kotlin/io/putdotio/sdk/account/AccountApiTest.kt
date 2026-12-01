package io.putdotio.sdk.account

import io.putdotio.sdk.PutioClient
import io.putdotio.sdk.PutioConfig
import io.putdotio.sdk.errors.PutioApiException
import io.putdotio.sdk.errors.PutioOperationException
import io.putdotio.sdk.errors.PutioSerializationException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class AccountApiTest {
    @Test
    fun `getInfo decodes account payload and sends token auth`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "info": {
                            "user_id": 42,
                            "username": "altay",
                            "mail": "altay@put.io",
                            "avatar_url": "https://static.put.io/avatar.png",
                            "account_status": "active",
                            "trash_size": 12,
                            "account_active": true,
                            "download_token": "download-token",
                            "features": {
                              "beta": true
                            },
                            "files_will_be_deleted_at": "2026-05-01T10:00:00Z",
                            "password_last_changed_at": "2026-04-20T10:00:00Z",
                            "user_hash": "user-hash",
                            "is_sub_account": true,
                            "disk": {
                              "avail": 90,
                              "size": 100,
                              "used": 10
                            },
                            "settings": {
                              "sort_by": "NAME_ASC",
                              "next_episode": true,
                              "use_start_from": true,
                              "history_enabled": true,
                              "trash_enabled": true,
                              "show_optimistic_usage": false,
                              "two_factor_enabled": false,
                              "hide_subtitles": false,
                              "dont_autoselect_subtitles": false
                            }
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "secret-token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val account = sdk.account.getInfo(AccountInfoQuery(downloadToken = true))

                    assertEquals(42L, account.userId)
                    assertEquals("altay", account.username)
                    assertEquals("active", account.accountStatus)
                    assertEquals(true, account.accountActive)
                    assertEquals("altay@put.io", account.mail)
                    assertEquals("https://static.put.io/avatar.png", account.avatarUrl)
                    assertEquals("2026-04-20T10:00:00Z", account.passwordLastChangedAt)
                    assertEquals(AccountDisk(available = 90, size = 100, used = 10), account.disk)
                    assertEquals(
                        AccountSettings(
                            sortBy = "NAME_ASC",
                            nextEpisode = true,
                            useStartFrom = true,
                            historyEnabled = true,
                            trashEnabled = true,
                        ),
                        account.settings,
                    )
                    assertEquals("download-token", account.downloadToken?.value)
                    assertEquals("<redacted download token>", account.downloadToken.toString())
                    assertFalse(account.toString().contains("download-token"))
                    assertEquals(true, account.features["beta"])
                    assertEquals("user-hash", account.userHash)
                    assertEquals("2026-05-01T10:00:00Z", account.filesWillBeDeletedAt)
                    assertEquals(true, account.isSubAccount)
                    assertEquals(true, account.settings.useStartFrom)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/account/info?download_token=1", request.target)
            assertEquals("Token secret-token", request.headers["Authorization"])
        }

    @Test
    fun `getSettings decodes settings envelope`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "settings": {
                            "sort_by": "NAME_ASC",
                            "tunnel_route_name": "eu-west",
                            "next_episode": true,
                            "use_start_from": true,
                            "history_enabled": true,
                            "trash_enabled": true,
                            "show_optimistic_usage": false,
                            "two_factor_enabled": true,
                            "hide_subtitles": true,
                            "dont_autoselect_subtitles": false,
                            "diagnostics_enabled": false,
                            "product_analytics_enabled": true,
                            "played_threshold_percent": 75,
                            "support_widget_enabled": false
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "secret-token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val settings = sdk.account.getSettings()

                    assertEquals("NAME_ASC", settings.sortBy)
                    assertEquals("eu-west", settings.tunnelRouteName)
                    assertEquals(true, settings.historyEnabled)
                    assertEquals(true, settings.useStartFrom)
                    @Suppress("DEPRECATION")
                    assertEquals(settings.useStartFrom, settings.startFrom)
                    assertEquals(true, settings.twoFactorEnabled)
                    assertEquals(true, settings.hideSubtitles)
                    assertEquals(false, settings.diagnosticsEnabled)
                    assertEquals(true, settings.productAnalyticsEnabled)
                    assertEquals(75, settings.playedThresholdPercent)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/account/settings", request.target)
        }

    @Test
    fun `getInfo redacts download token from malformed response diagnostics`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """{"info":{"download\u005ftoken":{"value":"download-secret"},"user_id":"invalid"}}""",
                    ).build(),
            )

            val error =
                assertFailsWith<PutioOperationException> {
                    runBlocking {
                        PutioClient(
                            PutioConfig(
                                accessToken = "token",
                                baseUrl = server.url("/v2/").toString(),
                            ),
                        ).use { sdk -> sdk.account.getInfo(AccountInfoQuery(downloadToken = true)) }
                    }
                }
            val serialization = assertIs<PutioSerializationException>(error.underlyingError)

            assertFalse(serialization.responseBody.contains("download-secret"))
            assertFalse(
                serialization.cause
                    ?.message
                    .orEmpty()
                    .contains("download-secret"),
            )
        }

    @Test
    fun `getInfo wraps failures with account operation context`() =
        withServer { server ->
            server.enqueue(apiErrorResponse(statusCode = 503, errorType = "ACCOUNT_UNAVAILABLE"))

            val error =
                assertFailsWith<PutioOperationException> {
                    runBlocking {
                        PutioClient(
                            PutioConfig(
                                accessToken = "secret-token",
                                baseUrl = server.url("/v2/").toString(),
                            ),
                        ).use { sdk ->
                            sdk.account.getInfo()
                        }
                    }
                }

            assertEquals("account", error.domain)
            assertEquals("getInfo", error.operation)
            assertNull(error.contract)
            assertIs<PutioApiException>(error.underlyingError)
        }

    @Test
    fun `getSettings wraps failures with account operation context`() =
        withServer { server ->
            server.enqueue(apiErrorResponse(statusCode = 503, errorType = "ACCOUNT_UNAVAILABLE"))

            val error =
                assertFailsWith<PutioOperationException> {
                    runBlocking {
                        PutioClient(
                            PutioConfig(
                                accessToken = "secret-token",
                                baseUrl = server.url("/v2/").toString(),
                            ),
                        ).use { sdk ->
                            sdk.account.getSettings()
                        }
                    }
                }

            assertEquals("account", error.domain)
            assertEquals("getSettings", error.operation)
            assertNull(error.contract)
            assertIs<PutioApiException>(error.underlyingError)
        }

    @Test
    fun `clearData posts typed destructive options`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "secret-token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.account.clearData(
                        AccountClearOptions(
                            files = true,
                            finishedTransfers = true,
                            activeTransfers = false,
                            rssFeeds = true,
                            rssLogs = false,
                            history = true,
                            trash = false,
                            friends = true,
                        ),
                    )
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/account/clear", request.target)
            assertEquals(
                """{"files":true,"finished_transfers":true,"rss_feeds":true,"history":true,"friends":true}""",
                request.body!!.utf8(),
            )
        }

    @Test
    fun `destroy posts current password as json`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "secret-token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.account.destroy(currentPassword = "secret-123")
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/account/destroy", request.target)
            assertEquals("""{"current_password":"secret-123"}""", request.body!!.utf8())
        }

    private fun withServer(block: (MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            block(server)
        }
    }

    private fun apiErrorResponse(
        statusCode: Int,
        errorType: String,
    ): MockResponse =
        MockResponse
            .Builder()
            .code(statusCode)
            .body(
                """
                {
                  "message": "account request failed",
                  "status_code": $statusCode,
                  "error_type": "$errorType"
                }
                """.trimIndent(),
            ).build()
}
