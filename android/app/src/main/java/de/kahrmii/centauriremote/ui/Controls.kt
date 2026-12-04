package de.kahrmii.centauriremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Druckgeschwindigkeits-Stufen des Centauri Carbon. */
val SPEED_LEVELS = listOf(50 to "Leise", 100 to "Normal", 130 to "Sport", 160 to "Turbo")

data class Preset(val label: String, val nozzle: Int, val bed: Int)

val PREHEAT_PRESETS = listOf(
    Preset("PLA", 210, 60),
    Preset("PETG", 240, 80),
    Preset("Aus", 0, 0),
)

@Composable
private fun BusyIcon(busy: Boolean, icon: @Composable () -> Unit) {
    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else icon()
}

/** Pause/Weiter und Abbrechen für den laufenden Druck. */
@Composable
fun JobActions(state: String, busyAction: String?, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    val anyBusy = busyAction != null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            "printing" -> FilledTonalButton(onClick = onPause, enabled = !anyBusy, modifier = Modifier.weight(1f)) {
                BusyIcon(busyAction == "pause") { Icon(Icons.Filled.Pause, contentDescription = null) }
                Spacer(Modifier.width(8.dp))
                Text("Pausieren")
            }
            "paused" -> Button(onClick = onResume, enabled = !anyBusy, modifier = Modifier.weight(1f)) {
                BusyIcon(busyAction == "resume") { Icon(Icons.Filled.PlayArrow, contentDescription = null) }
                Spacer(Modifier.width(8.dp))
                Text("Fortsetzen")
            }
            else -> Spacer(Modifier.weight(1f))
        }
        OutlinedButton(
            onClick = onStop,
            enabled = !anyBusy && state in setOf("printing", "paused", "pausing"),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.weight(1f),
        ) {
            BusyIcon(busyAction == "stop") { Icon(Icons.Filled.Stop, contentDescription = null) }
            Spacer(Modifier.width(8.dp))
            Text("Abbrechen")
        }
    }
}

@Composable
fun StopConfirmDialog(filename: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Druck abbrechen?") },
        text = { Text("„$filename“ wird endgültig abgebrochen. Das lässt sich nicht rückgängig machen.") },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text("Abbrechen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Weiterdrucken") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedSelector(current: Int?, enabled: Boolean, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Geschwindigkeit", style = MaterialTheme.typography.titleSmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SPEED_LEVELS.forEachIndexed { index, (pct, label) ->
                SegmentedButton(
                    selected = current == pct,
                    onClick = { if (current != pct) onSelect(pct) },
                    enabled = enabled,
                    shape = SegmentedButtonDefaults.itemShape(index, SPEED_LEVELS.size),
                    label = { Text(label) },
                )
            }
        }
        if (!enabled) NotVerifiedHint()
    }
}

@Composable
fun NotVerifiedHint() {
    Text(
        "Während eines Drucks noch gesperrt – erst nach einem Test auf deinem Drucker freigegeben.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun PreheatRow(enabled: Boolean, onPreset: (Preset) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Vorheizen:", style = MaterialTheme.typography.labelLarge)
        PREHEAT_PRESETS.forEach { preset ->
            OutlinedButton(onClick = { onPreset(preset) }, enabled = enabled) { Text(preset.label) }
        }
    }
}

/** Eingabe einer Zieltemperatur. */
@Composable
fun TemperatureDialog(label: String, currentTarget: Double?, max: Int, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(currentTarget?.roundToInt()?.toString() ?: "") }
    val value = text.toIntOrNull()
    val valid = value != null && value in 0..max
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$label – Zieltemperatur") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter(Char::isDigit).take(3) },
                suffix = { Text("°C") },
                supportingText = { Text("0 = aus, höchstens $max °C") },
                isError = text.isNotEmpty() && !valid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = { Button(onClick = { onConfirm(value!!) }, enabled = valid) { Text("Setzen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Lüfterdrehzahl per Schieberegler. */
@Composable
fun FanDialog(label: String, current: Int?, onConfirm: (Int) -> Unit, onDismiss: () -> Unit) {
    var value by rememberSaveable { mutableFloatStateOf((current ?: 0).toFloat()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("$label-Lüfter") },
        text = {
            Column {
                Text("${value.roundToInt()} %", style = MaterialTheme.typography.headlineSmall)
                Slider(value = value, onValueChange = { value = it }, valueRange = 0f..100f, steps = 9)
            }
        },
        confirmButton = { Button(onClick = { onConfirm(value.roundToInt()) }) { Text("Setzen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
