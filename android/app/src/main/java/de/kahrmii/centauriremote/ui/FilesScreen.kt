package de.kahrmii.centauriremote.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kahrmii.centauriremote.MainViewModel
import de.kahrmii.centauriremote.data.FileColor
import de.kahrmii.centauriremote.data.PcFile
import de.kahrmii.centauriremote.data.PcFileInfo
import de.kahrmii.centauriremote.data.PrinterApi
import de.kahrmii.centauriremote.data.PrinterApi.Companion.enc
import de.kahrmii.centauriremote.data.PrinterFile
import de.kahrmii.centauriremote.data.Transfer
import de.kahrmii.centauriremote.data.parseHex
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(viewModel: MainViewModel, api: PrinterApi?) {
    val files by viewModel.files.collectAsStateWithLifecycle()
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val phoneUpload by viewModel.phoneUpload.collectAsStateWithLifecycle()
    var startName by rememberSaveable { mutableStateOf<String?>(null) }
    var sendName by rememberSaveable { mutableStateOf<String?>(null) }

    val snap = snapshot
    val idle = snap?.idle == true
    val transfer = snap?.transfer
    val transferBusy = phoneUpload != null || transfer?.running == true
    val canUpload = snap?.canUse("upload") == true && !transferBusy

    LaunchedEffect(Unit) { viewModel.refreshFiles() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::uploadFromPhone)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Dateien") },
                actions = {
                    IconButton(onClick = viewModel::refreshFiles, enabled = !files.loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Aktualisieren")
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    when {
                        transferBusy -> viewModel.notify("Es läuft schon eine Übertragung")
                        !canUpload -> viewModel.notify(NOT_IDLE_UPLOAD)
                        else -> picker.launch(arrayOf("*/*"))
                    }
                },
                icon = { Icon(Icons.Filled.Upload, contentDescription = null) },
                text = { Text("Vom Handy") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { TransferCard(phoneUpload, transfer) }
            if (files.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }

            item { SectionTitle("Auf dem Drucker", if (idle) "Antippen zum Starten" else "Starten geht nur, wenn der Drucker frei ist") }
            files.printerError?.let { item { ErrorText(it) } }
            if (files.printerFiles.isEmpty() && files.printerError == null && !files.loading) {
                item { EmptyText("Keine Dateien auf dem Drucker") }
            }
            items(files.printerFiles, key = { "p:" + it.name }) { file ->
                PrinterFileRow(
                    api = api,
                    file = file,
                    // Vorschaubilder kommen über Cmd 260 – noch unerprobt, also nur im Leerlauf.
                    showThumbnail = snap?.canUse("fileDetail") == true,
                    onClick = {
                        if (idle) startName = file.name else viewModel.notify("Starten geht nur, wenn der Drucker frei ist")
                    },
                )
            }

            item { SectionTitle("Auf dem PC", files.pcFolder ?: "") }
            files.pcError?.let { item { ErrorText(it) } }
            if (files.pcFiles.isEmpty() && files.pcError == null && !files.loading) {
                item { EmptyText("Keine .gcode-Dateien im Ordner. Im Slicer „G-Code exportieren“ und hier ablegen.") }
            }
            items(files.pcFiles, key = { "pc:" + it.name }) { file ->
                PcFileRow(api, file) { sendName = file.name }
            }
        }
    }

    startName?.let { name ->
        StartPrintDialog(
            viewModel = viewModel,
            api = api,
            name = name,
            canvasConnected = snap?.status?.canvasConnected == true,
            onDismiss = { startName = null },
        )
    }
    sendName?.let { name ->
        SendPcFileDialog(
            api = api,
            name = name,
            enabled = canUpload,
            onSend = {
                viewModel.sendPcFile(name)
                sendName = null
            },
            onDismiss = { sendName = null },
        )
    }
}

private const val NOT_IDLE_UPLOAD =
    "Hochladen ist auf deinem Drucker noch nicht erprobt und daher nur erlaubt, wenn er frei ist"

@Composable
private fun SectionTitle(title: String, subtitle: String) {
    Column(Modifier.padding(top = 12.dp, bottom = 2.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (subtitle.isNotBlank()) {
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EmptyText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ErrorText(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)

@Composable
private fun TransferCard(phoneUpload: Pair<String, Float>?, transfer: Transfer?) {
    val (label, fraction) = when {
        phoneUpload != null -> "Lade „${prettyFilename(phoneUpload.first)}“ zum PC hoch …" to phoneUpload.second
        transfer?.running == true -> "„${prettyFilename(transfer.name)}“ geht an den Drucker …" to transfer.fraction
        else -> return
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun FileRow(api: PrinterApi?, thumbnailPath: String?, title: String, subtitle: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RemoteImage(api, thumbnailPath, Modifier.size(56.dp))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PrinterFileRow(api: PrinterApi?, file: PrinterFile, showThumbnail: Boolean, onClick: () -> Unit) {
    val parts = listOfNotNull(
        file.createdAt?.takeIf { it > 0 }?.let(::formatDate),
        file.sizeBytes?.let(::formatSize),
        file.totalLayers?.takeIf { it > 0 }?.let { "$it Schichten" },
    )
    FileRow(
        api = api,
        thumbnailPath = if (showThumbnail) "/api/files/thumbnail?name=${enc(file.name)}" else null,
        title = prettyFilename(file.name),
        subtitle = parts.joinToString(" · "),
        onClick = onClick,
    )
}

@Composable
private fun PcFileRow(api: PrinterApi?, file: PcFile, onClick: () -> Unit) {
    FileRow(
        api = api,
        thumbnailPath = "/api/pcfiles/thumbnail?name=${enc(file.name)}",
        title = prettyFilename(file.name),
        subtitle = "${formatDate(file.modifiedAt)} · ${formatSize(file.sizeBytes)}",
        onClick = onClick,
    )
}

@Composable
private fun SendPcFileDialog(api: PrinterApi?, name: String, enabled: Boolean, onSend: () -> Unit, onDismiss: () -> Unit) {
    val info by produceState<PcFileInfo?>(null, api, name) { value = runCatching { api?.pcInfo(name) }.getOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("An den Drucker senden?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RemoteImage(api, "/api/pcfiles/thumbnail?name=${enc(name)}", Modifier.fillMaxWidth().height(160.dp))
                Text(prettyFilename(name), style = MaterialTheme.typography.titleSmall)
                info?.let { i ->
                    i.estTimeSec?.let { Text("Druckzeit laut Slicer: ${formatDuration(it)}") }
                    if (i.colors.isNotEmpty()) ColorDots(i.colors)
                }
                Text(
                    if (enabled) "Danach liegt die Datei auf dem Drucker und kann dort gestartet werden."
                    else NOT_IDLE_UPLOAD,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { Button(onClick = onSend, enabled = enabled) { Text("Senden") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Farbpunkte mit Materialangabe (Filamente aus dem Slicer). */
@Composable
fun ColorDots(colors: List<FileColor>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        colors.take(8).forEach { c ->
            ColorSwatch(c.color, Modifier.size(20.dp))
        }
        Text(colors.mapNotNull { it.type }.distinct().joinToString(", "), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun ColorSwatch(hex: String?, modifier: Modifier = Modifier) {
    val color = parseHex(hex)?.let { Color(0xFF000000 or it.toLong()) } ?: Color.Transparent
    Box(
        modifier
            .background(color, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
    ) { if (hex == null) Spacer(Modifier) }
}

private val DATE = DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.GERMAN)
fun formatDate(epochSec: Long): String = DATE.format(Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()))

fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.GERMAN, "%.1f MB", bytes / 1024.0 / 1024.0)
    else -> String.format(Locale.GERMAN, "%.0f KB", bytes / 1024.0)
}
