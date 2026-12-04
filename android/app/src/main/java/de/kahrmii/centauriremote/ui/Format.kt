package de.kahrmii.centauriremote.ui

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return if (h > 0) "${h} h ${m} min" else "${m} min"
}

/** Time at which the print will be done – with weekday if not today. */
fun formatEta(remainingSec: Long, now: LocalDateTime = LocalDateTime.now()): String {
    val eta = now.plusSeconds(remainingSec)
    val time = eta.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (eta.toLocalDate()) {
        now.toLocalDate() -> "today $time"
        now.toLocalDate().plusDays(1) -> "tomorrow $time"
        else -> eta.format(DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH))
    }
}

fun formatTemp(value: Double?): String = value?.let { String.format(Locale.US, "%.0f °C", it) } ?: "–"

fun stateLabel(state: String): String = when (state) {
    "idle" -> "Ready"
    "printing" -> "Printing"
    "pausing" -> "Pausing"
    "paused" -> "Paused"
    "stopping" -> "Stopping"
    "stopped" -> "Stopped"
    "complete" -> "Complete"
    "busy" -> "Busy"
    "error" -> "Error"
    else -> "Unknown"
}

/** File name without extension and without the slicer's "ECC_0.4_" prefix. */
fun prettyFilename(name: String?): String =
    name.orEmpty()
        .substringAfterLast('/')
        .removeSuffix(".gcode")
        .replace(Regex("^ECC_\\d+(\\.\\d+)?_"), "")
        .ifBlank { "–" }
