package org.netzpfuscher.xcb_can.core

import java.io.File
import java.util.Locale

object TraceLoader {
    fun load(file: File): CanTrace {
        if (!file.isFile) throw TraceException("File not found: ${file.absolutePath}")
        return try {
            when (detectFormat(file)) {
                TraceFormat.BLF -> loadBlf(file)
                TraceFormat.ASC -> loadLines(file) { lines -> AscCodec.parse(lines) }
                TraceFormat.CANDUMP -> loadLines(file) { lines ->
                    // A .log file can still contain Vector ASCII content.
                    if (looksLikeAsc(file)) AscCodec.parse(lines) else CandumpCodec.parse(lines)
                }
            }
        } catch (e: TraceException) {
            throw e
        } catch (e: Exception) {
            throw TraceException("Cannot load ${file.name}: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    fun detectFormat(file: File): TraceFormat {
        val extension = file.extension.lowercase(Locale.US)
        return when (extension) {
            "blf" -> TraceFormat.BLF
            "asc" -> TraceFormat.ASC
            "candump", "log", "trc", "txt" -> TraceFormat.CANDUMP
            else -> {
                val start = file.inputStream().use { stream ->
                    val buffer = ByteArray(8)
                    val n = stream.read(buffer)
                    if (n > 0) String(buffer, 0, n, Charsets.US_ASCII) else ""
                }
                when {
                    start.startsWith("LOGG") -> TraceFormat.BLF
                    start.contains("date ") || start.contains("base hex") -> TraceFormat.ASC
                    else -> TraceFormat.CANDUMP
                }
            }
        }
    }

    private fun loadBlf(file: File): CanTrace {
        val result = BlfReader.read(file)
        return normalizedTrace(
            name = file.name,
            sourcePath = file.absolutePath,
            format = TraceFormat.BLF,
            frames = result.frames,
            markers = result.markers,
            absoluteTimestamps = true,
            sourceSizeBytes = file.length(),
            sourceStartEpochSec = result.startTimestampSec.takeIf { it > 0 },
        )
    }

    private fun loadLines(file: File, parser: (Sequence<String>) -> ParsedTraceLines): CanTrace {
        val fileName = file.name
        val extension = file.extension.lowercase(Locale.US)
        val format = when {
            extension == "asc" -> TraceFormat.ASC
            extension == "blf" -> TraceFormat.BLF
            extension in setOf("log", "trc", "txt") && looksLikeAsc(file) -> TraceFormat.ASC
            else -> TraceFormat.CANDUMP
        }
        val parsed = file.bufferedReader(Charsets.UTF_8).useLines { parser(it) }
        if (parsed.frames.isEmpty() && parsed.markers.isEmpty()) {
            throw TraceException("$fileName contains no CAN frames or markers")
        }
        return normalizedTrace(
            name = fileName,
            sourcePath = file.absolutePath,
            format = format,
            frames = parsed.frames,
            markers = parsed.markers,
            absoluteTimestamps = parsed.absoluteTimestamps,
            sourceSizeBytes = file.length(),
        )
    }

    private fun looksLikeAsc(file: File): Boolean {
        return try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                val first = reader.readLine() ?: ""
                val second = reader.readLine() ?: ""
                first.trim().startsWith("date ") || second.contains("base hex") ||
                    first.trim().startsWith("base hex") || second.contains("timestamps absolute")
            }
        } catch (_: Exception) {
            false
        }
    }
}
