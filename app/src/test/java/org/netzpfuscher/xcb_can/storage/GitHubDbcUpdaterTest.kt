package org.netzpfuscher.xcb_can.storage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubDbcUpdaterTest {
    @Test
    fun replacesTheDbcWithAValidatedGitHubDownload() {
        val source = javaClass.getResourceAsStream("/megane-etech-xcb.dbc")!!.use { it.readBytes() }
        val directory = Files.createTempDirectory("xcb-dbc-download").toFile()
        val target = File(directory, "megane-etech-xcb.dbc").apply { writeText("old") }
        try {
            var requestedUrl = ""
            val result = GitHubDbcUpdater.download(target) { url ->
                requestedUrl = url
                source
            }
            assertTrue(requestedUrl.startsWith(GitHubDbcUpdater.SOURCE_URL))
            assertArrayEquals(source, target.readBytes())
            assertEquals("XCB_2.5", result.version)
            assertTrue(result.messageCount > 0)
            assertTrue(result.signalCount > 0)
            assertEquals(source.size, result.bytes)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun doesNotReplaceTheExistingDbcWhenTheDownloadIsInvalid() {
        val directory = Files.createTempDirectory("xcb-dbc-invalid").toFile()
        val target = File(directory, "megane-etech-xcb.dbc").apply { writeText("existing") }
        try {
            try {
                GitHubDbcUpdater.download(target) { "<html>404 not a dbc</html>".toByteArray() }
                fail("A non-DBC download must be rejected")
            } catch (_: DbcDownloadException) {
                // Expected.
            }
            assertEquals("existing", target.readText())
        } finally {
            directory.deleteRecursively()
        }
    }
}
