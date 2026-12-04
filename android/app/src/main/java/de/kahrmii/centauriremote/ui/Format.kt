package de.kahrmii.centauriremote.ui

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    return if (h > 0) "${h} h ${m} min" else "${m} min"
}

/** Uhrzeit, zu der der Druck fertig sein wird – mit Wochentag, falls nicht heute. */
fun formatEta(remainingSec: Long, now: LocalDateTime = LocalDateTime.now()): String {
    val eta = now.plusSeconds(remainingSec)
    val time = eta.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (eta.toLocalDate()) {
        now.toLocalDate() -> "heute $time"
        now.toLocalDate().plusDays(1) -> "morgen $time"
        else -> eta.format(DateTimeFormatter.ofPattern("EE HH:mm", Locale.GERMAN))
    }
}

fun formatTemp(value: Double?): String = value?.let { String.format(Locale.GERMAN, "%.0f °C", it) } ?: "–"

fun stateLabel(state: String): String = when (state) {
    "idle" -> "Bereit"
    "printing" -> "Druckt"
    "pausing" -> "Pausiert gleich"
    "paused" -> "Pausiert"
    "stopping" -> "Bricht ab"
    "stopped" -> "Abgebrochen"
    "complete" -> "Fertig"
    "busy" -> "Beschäftigt"
    "error" -> "Fehler"
    else -> "Unbekannt"
}

/** Dateiname ohne Endung und ohne das "ECC_0.4_"-Präfix des Slicers. */
fun prettyFilename(name: String?): String =
    name.orEmpty()
        .substringAfterLast('/')
        .removeSuffix(".gcode")
        .replace(Regex("^ECC_\\d+(\\.\\d+)?_"), "")
        .ifBlank { "–" }
