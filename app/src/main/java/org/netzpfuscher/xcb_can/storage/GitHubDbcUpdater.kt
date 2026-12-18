package org.netzpfuscher.xcb_can.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.netzpfuscher.xcb_can.core.DbcParser

class DbcDownloadException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class DbcDownloadResult(
    val version: String,
    val messageCount: Int,
    val signalCount: Int,
    val bytes: Int,
)

/**
 * Downloads the public XCB DBC from GitHub and replaces the app's active DBC
 * only after the downloaded text parses as a DBC with at least one message.
 */
object GitHubDbcUpdater {
    const val REPOSITORY_URL = "https://github.com/Netzpfuscher/xcb-dbc"
    const val SOURCE_URL =
        "https://raw.githubusercontent.com/Netzpfuscher/xcb-dbc/main/megane-etech-xcb.dbc"
    const val MAX_BYTES = 2 * 1024 * 1024

    fun download(
        destination: File,
        fetch: (String) -> ByteArray = ::fetchUrl,
    ): DbcDownloadResult {
        val data = fetch("$SOURCE_URL?ts=${System.currentTimeMillis()}")
        if (data.isEmpty()) throw DbcDownloadException("The downloaded DBC is empty")
        if (data.size > MAX_BYTES) {
            throw DbcDownloadException("The downloaded DBC is larger than $MAX_BYTES bytes")
        }
        val text = String(data, Charsets.UTF_8)
        val parsed = try {
            DbcParser.parse(text)
        } catch (e: Exception) {
            throw DbcDownloadException("The downloaded file is not a valid DBC: ${e.message}", e)
        }
        val database = parsed.database
            ?: throw DbcDownloadException("The downloaded file has no DBC database")
        if (database.messages.isEmpty()) {
            throw DbcDownloadException("The downloaded file has no DBC messages")
        }

        val parent = destination.absoluteFile.parentFile
            ?: throw DbcDownloadException("The DBC destination has no parent folder")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw DbcDownloadException("Cannot create the DBC folder ${parent.absolutePath}")
        }
        val temp = File.createTempFile(".${destination.name}.", ".download", parent)
        try {
            temp.writeBytes(data)
            replace(temp, destination)
        } catch (e: Exception) {
            temp.delete()
            throw DbcDownloadException("Cannot save the downloaded DBC: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return DbcDownloadResult(
            version = database.version,
            messageCount = database.messageCount,
            signalCount = database.signalCount,
            bytes = data.size,
        )
    }

    private fun replace(temp: File, destination: File) {
        val source = temp.toPath()
        val target = destination.toPath()
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun fetchUrl(urlText: String): ByteArray {
        val connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Accept", "text/plain")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "XCB-CAN-Studio")
        }
        try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw DbcDownloadException("GitHub returned HTTP $code")
            }
            val expected = connection.contentLengthLong
            if (expected > MAX_BYTES) {
                throw DbcDownloadException("The downloaded DBC is larger than $MAX_BYTES bytes")
            }
            val output = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (output.size() + read > MAX_BYTES) {
                        throw DbcDownloadException("The downloaded DBC is larger than $MAX_BYTES bytes")
                    }
                    output.write(buffer, 0, read)
                }
            }
            return output.toByteArray()
        } catch (e: DbcDownloadException) {
            throw e
        } catch (e: IOException) {
            throw DbcDownloadException("Network error while downloading the DBC: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            connection.disconnect()
        }
    }
}
