package org.netzpfuscher.xcb_can.storage

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedStorageTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun mimeTypesCoverBackupsLogsAndArchives() {
        assertEquals("application/json", SharedStorage.mimeType("backup.json"))
        assertEquals("text/plain", SharedStorage.mimeType("backup.TXT"))
        assertEquals("text/x-asc", SharedStorage.mimeType("trace.asc"))
        assertEquals("text/x-candump", SharedStorage.mimeType("trace.candump"))
        assertEquals("text/x-log", SharedStorage.mimeType("trace.log"))
        assertEquals("text/x-dbc", SharedStorage.mimeType("car.dbc"))
        assertEquals("application/zip", SharedStorage.mimeType("ecu.zip"))
        assertEquals("application/x-blf", SharedStorage.mimeType("trace.blf"))
    }

    @Test
    fun safeFileNamesStripPathsAndEnforceDbcExtension() {
        assertEquals("name.dbc", SharedStorage.safeFileName("folder/name.dbc", "fallback.dbc", ".dbc"))
        assertEquals("name.DBC", SharedStorage.safeFileName("C:\\folder\\name.DBC", "fallback.dbc", ".dbc"))
        assertEquals("name.txt.dbc", SharedStorage.safeFileName("name.txt", "fallback.dbc", ".dbc"))
        assertEquals("fallback.dbc", SharedStorage.safeFileName("   ", "fallback.dbc", ".dbc"))
        assertEquals("ecuname.zip", SharedStorage.safeFileName("../../ecuname.zip", "ecu.zip"))
    }

    @Test
    fun validatesDdt4allArchiveAndMissingDatabase() {
        val good = temp.newFile("good.zip")
        ZipOutputStream(good.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("db.json"))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        SharedStorage.validateDdt4allArchive(good)

        val noDb = temp.newFile("no-db.zip")
        ZipOutputStream(noDb.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("other.txt"))
            zip.write("x".toByteArray())
            zip.closeEntry()
        }
        assertThrows(IllegalStateException::class.java) { SharedStorage.validateDdt4allArchive(noDb) }

        val invalid = temp.newFile("invalid.zip")
        invalid.writeText("not a zip")
        assertThrows(IllegalStateException::class.java) { SharedStorage.validateDdt4allArchive(invalid) }
    }

    @Test
    fun parsesExternalStorageDocumentIds() {
        val primary = SharedStorage.parseExternalStorageDocumentId("primary:Download/ecu.zip")
        assertEquals("primary", primary?.volume)
        assertEquals("Download/ecu.zip", primary?.relative)
        val raw = SharedStorage.parseExternalStorageDocumentId("raw:/storage/1A2B-3C4D/ecu.zip")
        assertEquals("/storage/1A2B-3C4D/ecu.zip", raw?.absolute)
        assertNull(SharedStorage.parseExternalStorageDocumentId("primary:"))
        assertNull(SharedStorage.parseExternalStorageDocumentId(""))
    }

    @Test
    fun parsesDownloadDocumentIds() {
        val raw = SharedStorage.parseDownloadDocumentId("raw:/storage/emulated/10/Download/ecu.zip")
        assertEquals("/storage/emulated/10/Download/ecu.zip", raw?.absolute)
        val media = SharedStorage.parseDownloadDocumentId("msf:42")
        assertEquals(42L, media?.mediaId)
        assertNull(SharedStorage.parseDownloadDocumentId("msf:not-a-number"))
        assertNull(SharedStorage.parseDownloadDocumentId("other:42"))
    }

    @Test
    fun replacesExistingFile() {
        val from = temp.newFile("new.json").apply { writeText("new") }
        val target = temp.newFile("target.json").apply { writeText("old") }
        SharedStorage.replaceFile(from, target)
        assertEquals("new", target.readText())
        assertTrue(!from.exists())
    }
}
