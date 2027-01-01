package io.putdotio.sdk.live

import io.putdotio.sdk.errors.PutioApiException
import io.putdotio.sdk.errors.PutioOperationErrorReason
import io.putdotio.sdk.errors.PutioOperationException
import io.putdotio.sdk.sharing.CloneSharedFilesInput
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SharingLiveTest {
    @Test
    @org.junit.jupiter.api.Tag("putilator")
    fun `shared files and active public shares can be listed`() {
        runBlocking {
            withClient { sdk ->
                sdk.sharing.listSharedFiles().forEach { shared ->
                    assertTrue(shared.file.id > 0)
                }
                val shares = sdk.sharing.publicShares
                if (offline) {
                    val folder = sdk.files.createFolder(name = "shared", parentId = 0)
                    val created = shares.create(folder.id)
                    val listed = shares.list().single()
                    assertEquals(created.id, listed.id)
                    assertEquals(folder.id, listed.userFile.id)
                    assertTrue(listed.id > 0)
                    assertTrue(listed.token.value.isNotBlank())

                    shares.delete(created.id)
                    assertTrue(shares.list().isEmpty())
                } else {
                    shares.list().forEach { share ->
                        assertTrue(share.id > 0)
                        assertTrue(share.token.value.isNotBlank())
                    }
                }
            }
        }
    }

    @Test
    @org.junit.jupiter.api.Tag("error-path")
    fun `cloning an owned folder is rejected and an unknown copy id is not found`() {
        runBlocking {
            LiveSupport.newAuthedClient().use { sdk ->
                val folder = sdk.files.createFolder(name = LiveSupport.uniqueName("putio-kotlin-live"), parentId = 0)
                try {
                    // Nothing is shared with the owner of this folder, so put.io copies nothing. The
                    // destination is the disposable folder itself, which the cleanup removes either way.
                    val rejected =
                        assertFailsWith<PutioOperationException> {
                            sdk.sharing.cloneSharedFiles(CloneSharedFilesInput(ids = listOf(folder.id), parentId = folder.id))
                        }
                    assertEquals("cloneSharedFiles", rejected.operation)
                    assertEquals(400, assertIs<PutioApiException>(rejected.underlyingError).statusCode)

                    val missing = assertFailsWith<PutioOperationException> { sdk.sharing.getCloneInfo(1) }
                    assertEquals(PutioOperationErrorReason.ErrorType("SHARED_FILE_CLONE_NOT_FOUND"), missing.reason)
                } finally {
                    sdk.files.delete(fileIds = listOf(folder.id), skipTrash = true)
                }
            }
        }
    }
}
