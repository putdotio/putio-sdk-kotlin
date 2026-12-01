package io.putdotio.sdk.files

import io.putdotio.sdk.PutioClient
import io.putdotio.sdk.PutioConfig
import io.putdotio.sdk.account.AccountDownloadToken
import io.putdotio.sdk.errors.PutioApiException
import io.putdotio.sdk.errors.PutioConfigurationException
import io.putdotio.sdk.errors.PutioKnownErrorContract
import io.putdotio.sdk.errors.PutioOperationErrorReason
import io.putdotio.sdk.errors.PutioOperationException
import io.putdotio.sdk.errors.PutioSerializationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FilesApiTest {
    @Test
    fun `list applies typescript-style detail flags by default`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "parent": null,
                          "files": [],
                          "cursor": null
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.list(parentId = 0)
                }
            }

            val request = server.takeRequest()
            assertEquals(
                "/v2/files/list?parent_id=0&mp4_status_parent=1&video_metadata_parent=1",
                request.target,
            )
        }

    @Test
    fun `list preserves request cancellation through the public client`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .onResponseStart(SocketEffect.Stall)
                    .build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val observedFailure = CompletableDeferred<Throwable>()
                    val request =
                        launch {
                            try {
                                sdk.files.list(parentId = 0)
                            } catch (cause: Throwable) {
                                observedFailure.complete(cause)
                            }
                        }

                    yield()
                    assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))

                    val cancellation = CancellationException("cancel files list request")
                    request.cancel(cancellation)

                    val error = assertIs<CancellationException>(withTimeout(5_000) { observedFailure.await() })
                    assertEquals(cancellation.message, error.message)
                    withTimeout(5_000) { request.join() }
                }
            }
        }

    @Test
    fun `list encodes optional typed filters`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "parent": null,
                          "files": [],
                          "cursor": null,
                          "total": 0
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.list(
                        parentId = 42,
                        query =
                            FilesListQuery(
                                perPage = 25,
                                total = true,
                                hidden = true,
                                noCursor = true,
                                contentType = "video",
                                fileType = PutioFileType.VIDEO,
                                sortBy = "NAME_ASC",
                                mp4Status = true,
                                videoMetadata = true,
                                streamUrlParent = true,
                                mp4StreamUrlParent = true,
                            ),
                    )
                }
            }

            val request = server.takeRequest()
            assertEquals(
                "/v2/files/list?parent_id=42&mp4_status_parent=1&stream_url_parent=1&mp4_stream_url_parent=1&video_metadata_parent=1&per_page=25&total=1&hidden=1&no_cursor=1&content_type=video&file_type=VIDEO&sort_by=NAME_ASC&mp4_status=1&video_metadata=1",
                request.target,
            )
        }

    @Test
    fun `continueList posts cursor and keeps pagination typed`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "parent": null,
                          "files": [],
                          "cursor": "next-page"
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val response =
                        sdk.files.continueList(
                            cursor = "opaque+/=? cursor",
                            query = FilesContinueQuery(perPage = 25),
                        )
                    assertEquals("next-page", response.cursor)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/list/continue?per_page=25", request.target)
            assertEquals("opaque+/=? cursor", decodeCursor(request.body!!.utf8()))
        }

    @Test
    fun `continueSearch posts cursor and keeps pagination typed`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "files": [],
                          "cursor": "next-search-page",
                          "total": 0
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val response =
                        sdk.files.continueSearch(
                            cursor = "search-cursor-123",
                            query = FilesContinueQuery(perPage = 10),
                        )
                    assertEquals("next-search-page", response.cursor)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/search/continue?per_page=10", request.target)
            assertEquals("cursor=search-cursor-123", request.body!!.utf8())
        }

    @Test
    fun `continue calls can omit pagination query`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK","files":[],"cursor":null}""").build())
            server.enqueue(MockResponse.Builder().body("""{"status":"OK","files":[],"cursor":null,"total":0}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val list = sdk.files.continueList(cursor = "list-cursor")
                    val search = sdk.files.continueSearch(cursor = "search-cursor")
                    assertNull(list.cursor)
                    assertNull(search.cursor)
                }
            }

            val listRequest = server.takeRequest()
            val searchRequest = server.takeRequest()
            assertEquals("/v2/files/list/continue", listRequest.target)
            assertEquals("cursor=list-cursor", listRequest.body!!.utf8())
            assertEquals("/v2/files/search/continue", searchRequest.target)
            assertEquals("cursor=search-cursor", searchRequest.body!!.utf8())
        }

    @Test
    fun `continuation failures keep their operation context`() =
        withServer { server ->
            repeat(2) {
                server.enqueue(
                    MockResponse
                        .Builder()
                        .code(400)
                        .body(
                            """
                            {
                              "status": "ERROR",
                              "status_code": 400,
                              "error_type": "INVALID_CURSOR",
                              "message": "invalid cursor"
                            }
                            """.trimIndent(),
                        ).build(),
                )
            }

            val errors =
                listOf(
                    assertFailsWith<PutioOperationException> {
                        runBlocking { client(server).use { it.files.continueList("invalid") } }
                    },
                    assertFailsWith<PutioOperationException> {
                        runBlocking { client(server).use { it.files.continueSearch("invalid") } }
                    },
                )

            assertEquals(listOf("continueList", "continueSearch"), errors.map { it.operation })
            errors.forEach { error ->
                assertEquals("files", error.domain)
                assertEquals(400, assertIs<PutioOperationErrorReason.StatusCode>(error.reason).statusCode)
                assertEquals("INVALID_CURSOR", assertIs<PutioApiException>(error.underlyingError).errorType)
            }
        }

    @Test
    fun `createFolder sends form data`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "file": {
                            "id": 1,
                            "name": "Movies",
                            "size": 0,
                            "created_at": "2026-04-20T10:00:00Z",
                            "updated_at": "2026-04-20T10:00:00Z",
                            "file_type": "FOLDER",
                            "folder_type": "REGULAR"
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.createFolder(name = "Movies", parentId = 0)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/create-folder", request.target)
            assertEquals("name=Movies&parent_id=0", request.body!!.utf8())
        }

    @Test
    fun `list preserves unknown backend file types`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "parent": null,
                          "files": [
                            {
                              "id": 1,
                              "name": "Mystery",
                              "size": 0,
                              "created_at": "2026-04-20T10:00:00Z",
                              "updated_at": "2026-04-20T10:00:00Z",
                              "file_type": "BOOK",
                              "folder_type": "MAGIC_SHELF",
                              "video_metadata": {
                                "height": 1080,
                                "width": 1920,
                                "codec": "h264",
                                "duration": 61.5,
                                "aspect_ratio": 1.78
                              }
                            }
                          ],
                          "cursor": null
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val files = sdk.files.list(parentId = 0).files
                    assertEquals("BOOK", files.first().fileType.raw)
                    assertFalse(files.first().fileType.isKnown)
                    assertEquals("MAGIC_SHELF", files.first().folderType.raw)
                    assertFalse(files.first().folderType.isKnown)
                    assertEquals(1080, files.first().videoMetadata?.height)
                    assertEquals(1.78, files.first().videoMetadata?.aspectRatio)
                }
            }
        }

    @Test
    fun `list decodes each file's content type and keeps it null when absent or null`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "parent": null,
                          "files": [
                            {
                              "id": 1,
                              "name": "Clips",
                              "size": 0,
                              "created_at": "2026-04-20T10:00:00Z",
                              "file_type": "FOLDER",
                              "content_type": "application/x-directory"
                            },
                            {
                              "id": 2,
                              "name": "Movie.mkv",
                              "size": 1024,
                              "created_at": "2026-04-20T10:00:00Z",
                              "file_type": "VIDEO",
                              "content_type": "video/x-matroska"
                            },
                            {
                              "id": 3,
                              "name": "Unknown",
                              "size": 128,
                              "created_at": "2026-04-20T10:00:00Z",
                              "file_type": "FILE",
                              "content_type": null
                            },
                            {
                              "id": 4,
                              "name": "Legacy",
                              "size": 64,
                              "created_at": "2026-04-20T10:00:00Z",
                              "file_type": "FILE"
                            }
                          ],
                          "cursor": null
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    assertEquals(
                        listOf("application/x-directory", "video/x-matroska", null, null),
                        sdk.files
                            .list(parentId = 0)
                            .files
                            .map { it.contentType },
                    )
                }
            }
        }

    @Test
    fun `delete returns typed result envelope`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "cursor": "skipped-folders",
                          "skipped": 2
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val result = sdk.files.delete(fileIds = listOf(1, 2), skipTrash = true)
                    assertEquals("OK", result.status)
                    assertEquals("skipped-folders", result.cursor)
                    assertEquals(2, result.skipped)
                }
            }

            val request = server.takeRequest()
            assertEquals(
                "/v2/files/delete?skip_nonexistents=true&skip_owner_check=false&skip_trash=true",
                request.target,
            )
            assertEquals("file_ids=1%2C2", request.body!!.utf8())
        }

    @Test
    fun `delete preserves the account trash setting by default and accepts false override`() =
        withServer { server ->
            repeat(2) {
                server.enqueue(
                    MockResponse
                        .Builder()
                        .body(
                            """{"status":"OK","cursor":null,"skipped":0}""",
                        ).build(),
                )
            }

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.delete(fileIds = listOf(1))
                    sdk.files.delete(fileIds = listOf(2), skipTrash = false)
                }
            }

            assertEquals(
                "/v2/files/delete?skip_nonexistents=true&skip_owner_check=false",
                server.takeRequest().target,
            )
            assertEquals(
                "/v2/files/delete?skip_nonexistents=true&skip_owner_check=false&skip_trash=false",
                server.takeRequest().target,
            )
        }

    @Test
    fun `delete preserves optional result defaults`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                client(server).use { sdk ->
                    val result = sdk.files.delete(fileIds = listOf(1))
                    assertEquals("OK", result.status)
                    assertEquals(0, result.skipped)
                    assertNull(result.cursor)
                }
            }
        }

    @Test
    fun `delete rejects invalid successful response envelopes with typed operation errors`() =
        withServer { server ->
            val invalidResponses =
                listOf(
                    """{"status":"ERROR","skipped":0,"cursor":null}""",
                    """{"status":"OK","skipped":-1,"cursor":null}""",
                    """{"status":"OK","skipped":0,"cursor":""}""",
                    """{"status":"OK","skipped":0,"cursor":"   "}""",
                    """{"skipped":0,"cursor":null}""",
                )

            runBlocking {
                client(server).use { sdk ->
                    invalidResponses.forEach { body ->
                        server.enqueue(MockResponse.Builder().body(body).build())
                        val error =
                            assertFailsWith<PutioOperationException>(body) {
                                sdk.files.delete(fileIds = listOf(1))
                            }
                        assertEquals("files", error.domain)
                        assertEquals("delete", error.operation)
                        assertIs<PutioSerializationException>(error.underlyingError)
                    }
                }
            }
        }

    @Test
    fun `copy posts file ids to disk copy endpoint`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.copy(fileIds = listOf(1, 2))
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/copy-to-disk", request.target)
            assertEquals("file_ids=1%2C2", request.body!!.utf8())
        }

    @Test
    fun `move preserves per-file errors including unknown types and null names`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "errors": [
                            {
                              "error_type": "NOT_FOUND",
                              "id": 2,
                              "name": "Missing.mkv",
                              "status_code": 404
                            },
                            {
                              "error_type": "FUTURE_MOVE_ERROR",
                              "id": 1,
                              "name": null,
                              "status_code": 409
                            }
                          ]
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val errors = sdk.files.move(fileIds = listOf(1, 2), parentId = 9)
                    assertEquals(
                        listOf(
                            FileMoveError(errorType = "NOT_FOUND", id = 2, name = "Missing.mkv", statusCode = 404),
                            FileMoveError(errorType = "FUTURE_MOVE_ERROR", id = 1, name = null, statusCode = 409),
                        ),
                        errors,
                    )
                }
            }

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v2/files/move", request.target)
            assertEquals("file_ids=1%2C2&parent_id=9", assertNotNull(request.body).utf8())
        }

    @Test
    fun `move posts a root destination and returns an explicit empty errors list`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK","errors":[]}""").build())

            runBlocking {
                client(server).use { sdk ->
                    assertEquals(emptyList(), sdk.files.move(fileIds = listOf(7), parentId = 0))
                }
            }

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v2/files/move", request.target)
            assertEquals("file_ids=7&parent_id=0", assertNotNull(request.body).utf8())
        }

    @Test
    fun `move rejects invalid successful response envelopes with typed operation errors`() =
        withServer { server ->
            val invalidResponses =
                listOf(
                    """{"status":"OK"}""",
                    """{"status":"ERROR","errors":[]}""",
                    """{"status":"OK","errors":null}""",
                    """{"status":"OK","errors":{}}""",
                    """{"errors":[]}""",
                )

            runBlocking {
                client(server).use { sdk ->
                    invalidResponses.forEach { body ->
                        server.enqueue(MockResponse.Builder().body(body).build())
                        val error =
                            assertFailsWith<PutioOperationException>(body) {
                                sdk.files.move(fileIds = listOf(7), parentId = 0)
                            }
                        assertEquals("files", error.domain)
                        assertEquals("move", error.operation)
                        assertIs<PutioSerializationException>(error.underlyingError)
                    }
                }
            }
        }

    @Test
    fun `setWatchStatus posts the selection and sends unwatched as an empty value`() =
        withServer { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build()) }

            runBlocking {
                client(server).use { sdk ->
                    sdk.files.setWatchStatus(FilesWatchStatusInput(watched = true, ids = listOf(9, 10)))
                    sdk.files.setWatchStatus(
                        FilesWatchStatusInput(watched = false, cursor = "cursor-1", excludeIds = listOf(9)),
                    )
                }
            }

            val watched = server.takeRequest()
            assertEquals("POST", watched.method)
            assertEquals("/v2/files/watch-status", watched.target)
            assertEquals("file_ids=9%2C10&watched=true", watched.body!!.utf8())
            assertEquals("cursor=cursor-1&exclude_ids=9&watched=", server.takeRequest().body!!.utf8())
        }

    @Test
    fun `setWatchStatus maps known api failures to its contracts`() =
        withServer { server ->
            val cases =
                listOf(
                    Triple(400, "FEATURE_DISABLED", PutioKnownErrorContract(errorType = "FEATURE_DISABLED", statusCode = 400)),
                    Triple(400, "BadRequest", PutioKnownErrorContract(statusCode = 400)),
                    Triple(401, "invalid_scope", PutioKnownErrorContract(errorType = "invalid_scope", statusCode = 401)),
                )

            runBlocking {
                client(server).use { sdk ->
                    cases.forEach { (statusCode, errorType, contract) ->
                        server.enqueue(
                            MockResponse
                                .Builder()
                                .code(statusCode)
                                .body(
                                    """{"error_id":null,"error_message":"no","error_type":"$errorType","error_uri":"http://api.put.io/v2/docs","extra":{},"status":"ERROR","status_code":$statusCode}""",
                                ).build(),
                        )
                        val error =
                            assertFailsWith<PutioOperationException>(errorType) {
                                sdk.files.setWatchStatus(FilesWatchStatusInput(watched = true, ids = listOf(9)))
                            }
                        assertEquals("files", error.domain)
                        assertEquals("setWatchStatus", error.operation)
                        assertEquals(contract, error.contract)
                    }
                }
            }
        }

    @Test
    fun `watch status input requires a positive selection`() {
        assertFailsWith<IllegalArgumentException> { FilesWatchStatusInput(watched = true) }
        assertFailsWith<IllegalArgumentException> { FilesWatchStatusInput(watched = true, cursor = " ") }
        assertFailsWith<IllegalArgumentException> { FilesWatchStatusInput(watched = true, ids = listOf(0)) }
        assertFailsWith<IllegalArgumentException> {
            FilesWatchStatusInput(watched = true, cursor = "cursor-1", excludeIds = listOf(-1))
        }
    }

    @Test
    fun `rename posts typed file name mutation`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.rename(fileId = 9, name = "Episode 2.mkv")
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/rename", request.target)
            assertEquals("file_id=9&name=Episode+2.mkv", request.body!!.utf8())
        }

    @Test
    fun `file sort endpoints post mutations`() =
        withServer { server ->
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())
            server.enqueue(MockResponse.Builder().body("""{"status":"OK"}""").build())

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    sdk.files.setSortBy(fileId = 9, sortBy = "DATE_DESC")
                    sdk.files.resetFileSpecificSortSettings()
                }
            }

            val setRequest = server.takeRequest()
            val resetRequest = server.takeRequest()
            assertEquals("/v2/files/set-sort-by", setRequest.target)
            assertEquals("file_id=9&sort_by=DATE_DESC", setRequest.body!!.utf8())
            assertEquals("/v2/files/remove-sort-by-settings", resetRequest.target)
        }

    @Test
    fun `get leaves stream URLs unsigned by default`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "file": {
                            "id": 9,
                            "name": "Big_Buck_Bunny_1080_10s_30MB.mp4",
                            "size": 30704510,
                            "created_at": "2026-08-25T14:39:02",
                            "file_type": "VIDEO",
                            "start_from": 0
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            val file =
                runBlocking {
                    PutioClient(
                        PutioConfig(
                            accessToken = "token",
                            baseUrl = server.url("/v2/").toString(),
                        ),
                    ).use { sdk ->
                        sdk.files.get(fileId = 9)
                    }
                }

            assertEquals("/v2/files/9?start_from=1", server.takeRequest().target)
            assertEquals(null, file.streamUrl)
            assertEquals(null, file.mp4StreamUrl)
            assertEquals(null, file.mp4Size)
        }

    @Test
    fun `get signs stream URLs when the query asks for them`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "file": {
                            "content_type": "video/mp4",
                            "created_at": "2026-08-25T14:39:02",
                            "crc32": "acf38fcd",
                            "extension": "mp4",
                            "file_type": "VIDEO",
                            "first_accessed_at": "2026-08-25T14:39:03",
                            "folder_type": "REGULAR",
                            "icon": "https://api.put.io/thumbnails/icon.jpg",
                            "id": 9,
                            "is_hidden": false,
                            "is_mp4_available": true,
                            "is_shared": false,
                            "name": "Big_Buck_Bunny_1080_10s_30MB.mp4",
                            "opensubtitles_hash": "7db7252b3d4dd30d",
                            "parent_id": 0,
                            "screenshot": "https://api.put.io/screenshots/shot.jpg",
                            "sha1": "",
                            "size": 30704510,
                            "start_from": 0,
                            "updated_at": "2026-09-30T15:41:33",
                            "mp4_size": 14670540,
                            "mp4_stream_url": "https://s110-cdn77.put.io/stream/9.mp4?u=signed&stream=1&oauth_token=redacted",
                            "need_convert": false,
                            "stream_url": "https://s89-cdn77.put.io/stream/9?u=signed&stream=1&oauth_token=redacted",
                            "video_metadata": {
                              "aspect_ratio": 1.7777777777777777,
                              "codec": "h264",
                              "duration": 10,
                              "height": 1080,
                              "width": 1920
                            }
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            val file =
                runBlocking {
                    PutioClient(
                        PutioConfig(
                            accessToken = "token",
                            baseUrl = server.url("/v2/").toString(),
                        ),
                    ).use { sdk ->
                        sdk.files.get(
                            fileId = 9,
                            query = FileDetailsQuery(mp4Size = true, streamUrl = true, mp4StreamUrl = true),
                        )
                    }
                }

            val request = server.takeRequest()
            assertEquals("/v2/files/9?mp4_size=1&start_from=1&stream_url=1&mp4_stream_url=1", request.target)
            assertEquals(
                PutioFile(
                    id = 9,
                    name = "Big_Buck_Bunny_1080_10s_30MB.mp4",
                    icon = "https://api.put.io/thumbnails/icon.jpg",
                    parentId = 0,
                    size = 30704510,
                    createdAt = "2026-08-25T14:39:02",
                    updatedAt = "2026-09-30T15:41:33",
                    fileType = PutioFileType.VIDEO,
                    folderType = PutioFolderType.REGULAR,
                    isShared = false,
                    isMp4Available = true,
                    needConvert = false,
                    startFrom = 0.0,
                    streamUrl = "https://s89-cdn77.put.io/stream/9?u=signed&stream=1&oauth_token=redacted",
                    mp4StreamUrl = "https://s110-cdn77.put.io/stream/9.mp4?u=signed&stream=1&oauth_token=redacted",
                    mp4Size = 14670540,
                    screenshot = "https://api.put.io/screenshots/shot.jpg",
                    videoMetadata =
                        PutioVideoMetadata(height = 1080, width = 1920, codec = "h264", duration = 10.0, aspectRatio = 1.7777777777777777),
                    contentType = "video/mp4",
                ),
                file,
            )
        }

    @Test
    fun `get sends only selected file detail flags`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "file": {
                            "id": 9,
                            "name": "Movie.mkv",
                            "size": 123,
                            "created_at": "2026-04-20T10:00:00Z",
                            "file_type": "VIDEO",
                            "media_info": {"mime_type": "video/x-matroska", "streams": [{"codec_type": "video"}]}
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            val file =
                runBlocking {
                    PutioClient(
                        PutioConfig(
                            accessToken = "token",
                            baseUrl = server.url("/v2/").toString(),
                        ),
                    ).use { sdk ->
                        sdk.files.get(
                            fileId = 9,
                            query =
                                FileDetailsQuery(
                                    mp4Size = false,
                                    mp4Status = true,
                                    startFrom = false,
                                    streamUrl = false,
                                    mp4StreamUrl = false,
                                    mediaInfo = true,
                                ),
                        )
                    }
                }

            val request = server.takeRequest()
            assertEquals("/v2/files/9?media_info=1&mp4_status=1", request.target)
            assertEquals(
                PutioMediaInfo(mimeType = "video/x-matroska", streams = listOf(PutioMediaStream(codecType = "video"))),
                file.mediaInfo,
            )
        }

    @Test
    fun `get requests media metadata for audio duration`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "file": {
                            "id": 11,
                            "name": "Song.mp3",
                            "size": 123,
                            "created_at": "2026-04-20T10:00:00Z",
                            "file_type": "AUDIO",
                            "media_metadata": {"duration": 215.5}
                          }
                        }
                        """.trimIndent(),
                    ).build(),
            )

            val file =
                runBlocking {
                    PutioClient(
                        PutioConfig(
                            accessToken = "token",
                            baseUrl = server.url("/v2/").toString(),
                        ),
                    ).use { sdk ->
                        sdk.files.get(
                            fileId = 11,
                            query = FileDetailsQuery(startFrom = false, videoMetadata = true, mediaMetadata = true),
                        )
                    }
                }

            val request = server.takeRequest()
            assertEquals("/v2/files/11?video_metadata=1&media_metadata=1", request.target)
            assertEquals(PutioVideoMetadata(duration = 215.5), file.mediaMetadata)
            assertEquals(null, file.videoMetadata)
        }

    @Test
    fun `getStartFrom decodes numeric offset`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "start_from": 93.5
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val startFrom = sdk.files.getStartFrom(fileId = 11)
                    assertEquals(93.5, startFrom)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/11/start-from", request.target)
        }

    @Test
    fun `listSubtitles sends languages filter and decodes payload`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .body(
                        """
                        {
                          "status": "OK",
                          "default": "en-key",
                          "subtitles": [
                            {
                              "key": "en-key",
                              "format": "vtt",
                              "language": "English",
                              "language_code": "en",
                              "name": "English",
                              "source": "opensubtitles",
                              "url": "https://example.com/subtitles/en.vtt"
                            }
                          ]
                        }
                        """.trimIndent(),
                    ).build(),
            )

            runBlocking {
                PutioClient(
                    PutioConfig(
                        accessToken = "token",
                        baseUrl = server.url("/v2/").toString(),
                    ),
                ).use { sdk ->
                    val response = sdk.files.listSubtitles(fileId = 7, languages = listOf("en", "tr"))
                    assertEquals("en-key", response.defaultKey)
                    assertEquals(1, response.subtitles.size)
                    assertEquals("vtt", response.subtitles.first().format)
                    assertEquals("en", response.subtitles.first().languageCode)
                }
            }

            val request = server.takeRequest()
            assertEquals("/v2/files/7/subtitles?languages=en%2Ctr", request.target)
        }

    @Test
    fun `api failures become operation-aware sdk errors`() =
        withServer { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .code(404)
                    .body(
                        """
                        {
                          "status": "ERROR",
                          "status_code": 404,
                          "error_type": "NOT_FOUND",
                          "message": "file not found"
                        }
                        """.trimIndent(),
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
                        ).use { sdk ->
                            sdk.files.get(fileId = 99)
                        }
                    }
                }

            assertEquals("files", error.domain)
            assertEquals("get", error.operation)
            val underlying = assertIs<PutioApiException>(error.underlyingError)
            assertEquals(404, underlying.statusCode)
            assertEquals("NOT_FOUND", underlying.errorType)
        }

    @Test
    fun `getDownloadUrl returns the api-issued url without the account token`() =
        withServer { server ->
            val issuedUrl = "https://s100.put.io/download/10?token=ip-bound"
            server.enqueue(
                MockResponse
                    .Builder()
                    .body("""{"status":"OK","url":"$issuedUrl"}""")
                    .build(),
            )

            val url = runBlocking { client(server).use { it.files.getDownloadUrl(fileId = 10) } }

            assertEquals(issuedUrl, url.value)
            assertEquals("<redacted credential URL>", url.toString())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/v2/files/10/url", request.target)
        }

    @Test
    fun `getDownloadUrl maps known api failures to its contracts`() =
        withServer { server ->
            val cases =
                listOf(
                    Triple(401, "invalid_scope", PutioKnownErrorContract(errorType = "invalid_scope", statusCode = 401)),
                    Triple(402, "PAYMENT_REQUIRED", PutioKnownErrorContract(statusCode = 402)),
                    Triple(404, "NOT_FOUND", PutioKnownErrorContract(statusCode = 404)),
                )

            runBlocking {
                client(server).use { sdk ->
                    cases.forEach { (statusCode, errorType, contract) ->
                        server.enqueue(
                            MockResponse
                                .Builder()
                                .code(statusCode)
                                .body(
                                    """{"status":"ERROR","status_code":$statusCode,"error_type":"$errorType","message":"no"}""",
                                ).build(),
                        )
                        val error =
                            assertFailsWith<PutioOperationException>(errorType) {
                                sdk.files.getDownloadUrl(fileId = 10)
                            }
                        assertEquals("files", error.domain)
                        assertEquals("getDownloadUrl", error.operation)
                        assertEquals(contract, error.contract)
                        assertEquals(statusCode, assertIs<PutioApiException>(error.underlyingError).statusCode)
                    }
                }
            }
        }

    @Test
    fun `getDownloadUrl rejects invalid successful response envelopes with typed operation errors`() =
        withServer { server ->
            val invalidResponses =
                listOf(
                    """{"status":"ERROR","url":"https://s100.put.io/download/10"}""",
                    """{"status":"OK","url":"not a url"}""",
                    """{"status":"OK"}""",
                )

            runBlocking {
                client(server).use { sdk ->
                    invalidResponses.forEach { body ->
                        server.enqueue(MockResponse.Builder().body(body).build())
                        val error =
                            assertFailsWith<PutioOperationException>(body) {
                                sdk.files.getDownloadUrl(fileId = 10)
                            }
                        assertEquals("getDownloadUrl", error.operation)
                        assertIs<PutioSerializationException>(error.underlyingError)
                    }
                }
            }
        }

    @Test
    fun `buildHlsStreamUrl sends max_subtitle_count only when given`() {
        val sdk = PutioClient()

        assertEquals(
            "https://api.put.io/v2/files/10/hls/media.m3u8?oauth_token=abc&subtitle_key=all&max_subtitle_count=-1",
            sdk.files.buildHlsStreamUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN, maxSubtitleCount = HLS_ALL_SUBTITLES),
        )
        assertEquals(
            "https://api.put.io/v2/files/10/hls/media.m3u8?oauth_token=abc&subtitle_key=all&max_subtitle_count=0",
            sdk.files.buildHlsStreamUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN, maxSubtitleCount = 0),
        )
        assertEquals(
            "https://api.put.io/v2/files/10/hls/media.m3u8?oauth_token=abc&subtitle_key=all" +
                "&subtitle_languages=en%2Ctr&max_subtitle_count=2",
            sdk.files.buildHlsStreamUrl(
                fileId = 10,
                downloadToken = DOWNLOAD_TOKEN,
                subtitleLanguages = listOf("en", "tr"),
                maxSubtitleCount = 2,
            ),
        )
        assertFailsWith<IllegalArgumentException> {
            sdk.files.buildHlsStreamUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN, maxSubtitleCount = -2)
        }
    }

    @Test
    fun `media url builders carry the download token as oauth_token`() {
        val sdk = PutioClient()
        val videoFile =
            PutioFile(
                id = 11,
                name = "Video.mkv",
                size = 0,
                createdAt = "2026-04-20T10:00:00Z",
                fileType = PutioFileType.VIDEO,
            )
        val audioNextFile =
            NextFile(
                id = 12,
                name = "Song.mp3",
                fileType = NextFileType.AUDIO,
            )
        val folderFile =
            PutioFile(
                id = 13,
                name = "Folder",
                size = 0,
                createdAt = "2026-04-20T10:00:00Z",
                fileType = PutioFileType.FOLDER,
            )

        assertEquals(
            "https://api.put.io/v2/files/10/download?oauth_token=abc",
            sdk.files.buildDownloadUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/10/mp4/download?oauth_token=abc",
            sdk.files.buildMp4DownloadUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/10/stream?oauth_token=abc",
            sdk.files.buildAudioStreamUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/12/stream?oauth_token=abc",
            sdk.files.buildOriginalStreamUrl(fileId = 12, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/10/hls/media.m3u8?oauth_token=abc&subtitle_key=all",
            sdk.files.buildHlsStreamUrl(fileId = 10, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/11/hls/media.m3u8?oauth_token=abc&subtitle_key=all",
            sdk.files.buildStreamUrl(file = videoFile, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(
            "https://api.put.io/v2/files/12/stream?oauth_token=abc",
            sdk.files.buildStreamUrl(nextFile = audioNextFile, downloadToken = DOWNLOAD_TOKEN),
        )
        assertEquals(null, sdk.files.buildStreamUrl(file = folderFile, downloadToken = DOWNLOAD_TOKEN))
    }

    @Test
    fun `media request builders keep the token out of the url and send it as a header`() {
        val sdk = PutioClient(PutioConfig(accessToken = "access", baseUrl = "https://example.test/v2/"))
        val header = mapOf("Authorization" to "Token access")

        assertEquals("https://example.test/v2/files/10/download", sdk.files.buildDownloadRequest(10).url)
        assertEquals("https://example.test/v2/files/10/stream", sdk.files.buildOriginalStreamRequest(10).url)
        assertEquals("https://example.test/v2/files/10/mp4/stream", sdk.files.buildMp4StreamRequest(10).url)
        assertEquals(
            "https://example.test/v2/files/10/hls/media.m3u8?subtitle_key=all&subtitle_languages=en%2Ctr&max_subtitle_count=0&original=1",
            sdk.files
                .buildHlsStreamRequest(fileId = 10, subtitleLanguages = listOf("en", "tr"), maxSubtitleCount = 0, original = true)
                .url,
        )
        assertEquals(header, sdk.files.buildDownloadRequest(10).headers)
        assertEquals(header, sdk.files.buildHlsStreamRequest(10).headers)
        assertFalse(
            sdk.files
                .buildHlsStreamRequest(10)
                .toString()
                .contains("access"),
        )

        sdk.setAccessToken("rotated")
        assertEquals(mapOf("Authorization" to "Token rotated"), sdk.files.buildMp4StreamRequest(10).headers)

        sdk.clearAccessToken()
        assertFailsWith<PutioConfigurationException> { sdk.files.buildDownloadRequest(10) }
    }

    @Test
    fun `download-token media requests carry the download token, never the access token`() {
        val sdk = PutioClient(PutioConfig(accessToken = "access", baseUrl = "https://example.test/v2/"))
        val header = mapOf("Authorization" to "Token ${DOWNLOAD_TOKEN.value}")
        val requests =
            listOf(
                sdk.files.buildDownloadRequest(10, DOWNLOAD_TOKEN),
                sdk.files.buildOriginalStreamRequest(10, DOWNLOAD_TOKEN),
                sdk.files.buildMp4StreamRequest(10, DOWNLOAD_TOKEN),
                sdk.files.buildHlsStreamRequest(10, DOWNLOAD_TOKEN, original = true),
            )

        for (request in requests) {
            assertEquals(header, request.headers)
            assertFalse(request.url.contains("oauth_token"))
        }
    }

    @Test
    fun `token-free media urls are the urls the download-token requests fetch`() {
        val files = PutioClient(PutioConfig(baseUrl = "https://example.test/v2/")).files

        assertEquals("https://example.test/v2/files/10/download", files.buildDownloadRequestUrl(10))
        assertEquals("https://example.test/v2/files/10/stream", files.buildOriginalStreamRequestUrl(10))
        assertEquals("https://example.test/v2/files/10/mp4/stream", files.buildMp4StreamRequestUrl(10))
        assertEquals("https://example.test/v2/files/10/hls/media.m3u8?subtitle_key=all", files.buildHlsStreamRequestUrl(10))
        assertEquals(
            "https://example.test/v2/files/10/hls/media.m3u8?subtitle_key=all&subtitle_languages=en%2Ctr&max_subtitle_count=-1&original=1",
            files.buildHlsStreamRequestUrl(
                fileId = 10,
                subtitleLanguages = listOf("en", "tr"),
                maxSubtitleCount = HLS_ALL_SUBTITLES,
                original = true,
            ),
        )

        assertEquals(files.buildDownloadRequest(10, DOWNLOAD_TOKEN).url, files.buildDownloadRequestUrl(10))
        assertEquals(files.buildOriginalStreamRequest(10, DOWNLOAD_TOKEN).url, files.buildOriginalStreamRequestUrl(10))
        assertEquals(files.buildMp4StreamRequest(10, DOWNLOAD_TOKEN).url, files.buildMp4StreamRequestUrl(10))
        for (subtitleLanguages in listOf(emptyList(), listOf("en"), listOf("en", "tr"))) {
            for (maxSubtitleCount in listOf(null, HLS_ALL_SUBTITLES, 0, 3)) {
                for (original in listOf(false, true)) {
                    assertEquals(
                        files.buildHlsStreamRequest(10, DOWNLOAD_TOKEN, subtitleLanguages, maxSubtitleCount, original).url,
                        files.buildHlsStreamRequestUrl(10, subtitleLanguages, maxSubtitleCount, original),
                    )
                }
            }
        }
    }

    @Test
    fun `a media request authenticates against the server by header`() =
        withServer { server ->
            server.enqueue(MockResponse(code = 200, body = "bytes"))
            val config = PutioConfig(accessToken = "access", baseUrl = server.url("/v2/").toString())
            val request = PutioClient(config).files.buildDownloadRequest(10)

            okhttp3
                .OkHttpClient()
                .newCall(
                    okhttp3.Request
                        .Builder()
                        .url(request.url)
                        .apply { request.headers.forEach { (name, value) -> header(name, value) } }
                        .build(),
                ).execute()
                .use { assertEquals("bytes", it.body.string()) }

            val recorded = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("/v2/files/10/download", recorded.url.encodedPath)
            assertEquals(null, recorded.url.query)
            assertEquals("Token access", recorded.headers["Authorization"])
        }

    @Test
    fun `next-file stream urls follow file_type and stay null without a playable one`() {
        val sdk = PutioClient()

        assertEquals(
            "https://api.put.io/v2/files/12/hls/media.m3u8?oauth_token=abc&subtitle_key=all",
            sdk.files.buildStreamUrl(
                nextFile = NextFile(id = 12, name = "Next.mkv", fileType = NextFileType.VIDEO),
                downloadToken = DOWNLOAD_TOKEN,
            ),
        )
        assertNull(sdk.files.buildStreamUrl(nextFile = NextFile(id = 12, name = "Next"), downloadToken = DOWNLOAD_TOKEN))
        assertNull(
            sdk.files.buildStreamUrl(
                nextFile = NextFile(id = 12, name = "Next.pdf", fileType = NextFileType.fromRaw("PDF")),
                downloadToken = DOWNLOAD_TOKEN,
            ),
        )
    }

    private fun withServer(block: (MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            server.start()
            block(server)
        }
    }

    private fun client(server: MockWebServer): PutioClient =
        PutioClient(
            PutioConfig(
                accessToken = "token",
                baseUrl = server.url("/v2/").toString(),
            ),
        )

    private fun decodeCursor(body: String): String = URLDecoder.decode(body.substringAfter("cursor="), StandardCharsets.UTF_8)
}

private val DOWNLOAD_TOKEN = AccountDownloadToken("abc")
