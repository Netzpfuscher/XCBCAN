package org.netzpfuscher.xcb_can.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (value >= 100) {
        String.format(Locale.US, "%.0f %s", value, units[index])
    } else {
        String.format(Locale.US, "%.1f %s", value, units[index])
    }
}

fun formatDate(epochSec: Long): String {
    if (epochSec <= 0) return "—"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochSec * 1000))
}

fun formatDuration(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, secs)
    }
}

fun formatClock(seconds: Double): String {
    val safe = seconds.coerceAtLeast(0.0)
    if (safe < 60.0) return String.format(Locale.US, "%.2fs", safe)
    val minutes = (safe / 60.0).toInt()
    val secs = safe - minutes * 60
    return String.format(Locale.US, "%dm %04.1fs", minutes, secs)
}

fun formatRate(fps: Double): String = when {
    !fps.isFinite() || fps <= 0.0 -> "0 fps"
    fps >= 100 -> String.format(Locale.US, "%.0f fps", fps)
    else -> String.format(Locale.US, "%.1f fps", fps)
}

fun formatPercent(value: Double): String = String.format(Locale.US, "%.0f%%", value.coerceIn(0.0, 100.0))

fun formatCanId(canId: Int, extended: Boolean): String =
    if (extended) String.format(Locale.US, "0x%08X", canId and 0x1FFFFFFF)
    else String.format(Locale.US, "0x%03X", canId and 0x7FF)

fun formatPhysical(value: Double): String {
    val magnitude = abs(value)
    val decimals = when {
        magnitude >= 1000 -> 0
        magnitude >= 100 -> 1
        magnitude >= 1 -> 2
        else -> 3
    }
    return String.format(Locale.US, "%.${decimals}f", value)
}

fun formatHexBytes(data: ByteArray): String =
    data.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
