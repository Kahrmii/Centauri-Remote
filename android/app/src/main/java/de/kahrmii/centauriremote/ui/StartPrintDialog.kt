package de.kahrmii.centauriremote.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import de.kahrmii.centauriremote.MainViewModel
import de.kahrmii.centauriremote.data.CanvasStatus
import de.kahrmii.centauriremote.data.FileColor
import de.kahrmii.centauriremote.data.FileDetail
import de.kahrmii.centauriremote.data.PrinterApi
import de.kahrmii.centauriremote.data.PrinterApi.Companion.enc
import de.kahrmii.centauriremote.data.Tray
import de.kahrmii.centauriremote.data.suggestTray
import kotlinx.coroutines.launch

private val PLATES = listOf("textured" to "Strukturiert", "smooth" to "Glatt")

/** Druck starten: Vorschau, Farbzuordnung zu den Canvas-Fächern, Optionen, Bestätigung. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StartPrintDialog(viewModel: MainViewModel, api: PrinterApi?, name: String, canvasConnected: Boolean, onDismiss: () -> Unit) {
    var detail by remember { mutableStateOf<FileDetail?>(null) }
    var canvas by remember { mutableStateOf<CanvasStatus?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val slots = remember { mutableStateListOf<Int?>() }

    var bedLeveling by rememberSaveable { mutableStateOf(false) }
    var plate by rememberSaveable { mutableStateOf("textured") }
    var timelapse by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var startError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(name, canvasConnected) {
        viewModel.loadStartInfo(name, canvasConnected)
            .onSuccess { (d, c) ->
                detail = d
                canvas = c
                slots.clear()
                // Vorschlag: je Farbe das Fach mit der ähnlichsten Farbe.
                if (c != null) d.colors.forEach { color -> slots.add(suggestTray(color.color, c.trays)?.trayId) }
            }
            .onFailure { loadError = it.message }
    }

    val useCanvas = canvasConnected && canvas != null
    val ready = detail != null && (!useCanvas || slots.all { it != null })

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Druck starten") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Schließen") }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                RemoteImage(api, "/api/files/thumbnail?name=${enc(name)}", Modifier.fillMaxWidth().height(220.dp))
                Text(prettyFilename(name), style = MaterialTheme.typography.titleMedium)

                val d = detail
                when {
                    loadError != null -> Text(loadError!!, color = MaterialTheme.colorScheme.error)
                    d == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Lade Dateidetails …")
                    }
                    else -> {
                        Text(
                            listOfNotNull(
                                d.estTimeSec?.let { "ca. ${formatDuration(it)}" },
                                d.estWeightG?.let { String.format(java.util.Locale.GERMAN, "%.1f g", it) },
                                d.totalLayers?.let { "$it Schichten" },
                            ).joinToString(" · "),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val c = canvas
                        if (useCanvas && c != null && d.colors.isNotEmpty()) {
                            HorizontalDivider()
                            Text("Farben den Canvas-Fächern zuordnen", style = MaterialTheme.typography.titleSmall)
                            d.colors.forEachIndexed { i, color ->
                                ColorMappingRow(color, c.trays, slots.getOrNull(i)) { slots[i] = it }
                            }
                        } else if (canvasConnected && !useCanvas) {
                            Text("Canvas-Fächer konnten nicht gelesen werden.", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                HorizontalDivider()
                OptionSwitch("Bett vorher nivellieren", bedLeveling) { bedLeveling = it }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Druckplatte", style = MaterialTheme.typography.bodyLarge)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        PLATES.forEachIndexed { i, (key, label) ->
                            SegmentedButton(
                                selected = plate == key,
                                onClick = { plate = key },
                                shape = SegmentedButtonDefaults.itemShape(i, PLATES.size),
                                label = { Text(label) },
                            )
                        }
                    }
                }
                OptionSwitch("Zeitraffer aufnehmen", timelapse) { timelapse = it }

                startError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = { confirming = true },
                    enabled = ready && !starting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (starting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Druck starten")
                }
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Jetzt drucken?") },
            text = { Text("„${prettyFilename(name)}“ startet sofort. Ist die Druckplatte frei?") },
            confirmButton = {
                Button(onClick = {
                    confirming = false
                    starting = true
                    startError = null
                    scope.launch {
                        val error = viewModel.startPrint(
                            name = name,
                            slots = if (useCanvas) slots.map { it!! } else null,
                            bedLeveling = bedLeveling,
                            plate = plate,
                            timelapse = timelapse,
                        )
                        starting = false
                        if (error == null) onDismiss() else startError = error
                    }
                }) { Text("Starten") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun OptionSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ColorMappingRow(color: FileColor, trays: List<Tray>, selected: Int?, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val tray = trays.firstOrNull { it.trayId == selected }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ColorSwatch(color.color, Modifier.size(28.dp))
        Text(
            "Farbe ${color.index + 1}" + (color.type?.let { " · $it" } ?: ""),
            modifier = Modifier.padding(start = 12.dp).weight(1f),
        )
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.padding(start = 8.dp)) {
            OutlinedButton(onClick = { open = true }) {
                if (tray != null) {
                    ColorSwatch(tray.color, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tray.label)
                } else {
                    Text("Fach wählen", color = MaterialTheme.colorScheme.error)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                trays.forEach { t ->
                    DropdownMenuItem(
                        enabled = t.loaded,
                        leadingIcon = { ColorSwatch(t.color, Modifier.size(20.dp)) },
                        text = {
                            Text(
                                if (t.loaded) "${t.label} · ${listOfNotNull(t.type, t.name).distinct().joinToString(" ")}".trimEnd(' ', '·')
                                else "${t.label} · leer",
                            )
                        },
                        onClick = {
                            onSelect(t.trayId)
                            open = false
                        },
                    )
                }
            }
        }
    }
}
