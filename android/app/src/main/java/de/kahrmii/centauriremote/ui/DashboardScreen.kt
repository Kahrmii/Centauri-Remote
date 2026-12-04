package de.kahrmii.centauriremote.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kahrmii.centauriremote.LinkState
import de.kahrmii.centauriremote.MainViewModel
import de.kahrmii.centauriremote.data.PrinterApi
import de.kahrmii.centauriremote.data.PrinterStatus
import de.kahrmii.centauriremote.data.ServerSettings
import de.kahrmii.centauriremote.data.Snapshot
import org.json.JSONObject

private val ACTIVE_STATES = setOf("printing", "paused", "pausing", "stopping")

/** Welcher Dialog gerade offen ist (als String, damit er Drehungen übersteht). */
private object Dialogs {
    const val STOP = "stop"
    const val NOZZLE = "nozzle"
    const val BED = "bed"
    const val FAN_MODEL = "fan_model"
    const val FAN_CHAMBER = "fan_chamber"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(viewModel: MainViewModel, onOpenSettings: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val link by viewModel.link.collectAsStateWithLifecycle()
    val busyAction by viewModel.busyAction.collectAsStateWithLifecycle()
    // Stabil halten, damit der Kamerastrom nicht bei jedem Neuzeichnen neu startet.
    val api: PrinterApi? = remember(settings) { settings?.takeIf(ServerSettings::isComplete)?.let(::PrinterApi) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(snapshot?.printer?.name ?: "Centauri Carbon")
                        LinkLine(link, snapshot)
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "Einstellungen") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CameraView(api)
            val snap = snapshot
            val status = snap?.status
            if (snap == null || status == null) {
                InfoCard { Text("Noch keine Daten vom Drucker …", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                JobCard(
                    status = status,
                    busyAction = busyAction,
                    canControl = snap.connected,
                    speedEnabled = snap.canUse("speed") && busyAction == null,
                    onPause = { viewModel.control("pause", successMessage = "Druck wird pausiert") },
                    onResume = { viewModel.control("resume", successMessage = "Druck wird fortgesetzt") },
                    onStop = { dialog = Dialogs.STOP },
                    onSpeed = { pct ->
                        viewModel.control("speed", JSONObject().put("pct", pct), "Geschwindigkeit: ${SPEED_LEVELS.first { it.first == pct }.second}")
                    },
                )
                TempsCard(
                    status = status,
                    enabled = snap.canUse("temperature") && busyAction == null,
                    onEdit = { dialog = it },
                    onPreset = { p ->
                        viewModel.control(
                            "temperature",
                            JSONObject().put("nozzle", p.nozzle).put("bed", p.bed),
                            if (p.nozzle == 0) "Heizungen aus" else "Heize für ${p.label}: ${p.nozzle} / ${p.bed} °C",
                        )
                    },
                )
                ExtrasCard(
                    status = status,
                    lightEnabled = snap.canUse("light") && busyAction == null,
                    fansEnabled = snap.canUse("fan") && busyAction == null,
                    onToggleLight = {
                        val on = !status.lightOn
                        viewModel.control("light", JSONObject().put("on", on), if (on) "Licht an" else "Licht aus")
                    },
                    onFan = { dialog = it },
                )

                when (dialog) {
                    Dialogs.STOP -> StopConfirmDialog(
                        filename = prettyFilename(status.job.filename),
                        onConfirm = {
                            dialog = null
                            viewModel.control("stop", JSONObject().put("confirm", "stop"), "Druck wird abgebrochen")
                        },
                        onDismiss = { dialog = null },
                    )
                    Dialogs.NOZZLE, Dialogs.BED -> {
                        val nozzle = dialog == Dialogs.NOZZLE
                        TemperatureDialog(
                            label = if (nozzle) "Düse" else "Bett",
                            currentTarget = if (nozzle) status.temps.nozzleTarget else status.temps.bedTarget,
                            max = if (nozzle) 300 else 110,
                            onConfirm = { value ->
                                dialog = null
                                viewModel.control(
                                    "temperature",
                                    JSONObject().put(if (nozzle) "nozzle" else "bed", value),
                                    "${if (nozzle) "Düse" else "Bett"}: $value °C",
                                )
                            },
                            onDismiss = { dialog = null },
                        )
                    }
                    Dialogs.FAN_MODEL, Dialogs.FAN_CHAMBER -> {
                        val model = dialog == Dialogs.FAN_MODEL
                        FanDialog(
                            label = if (model) "Bauteil" else "Bauraum",
                            current = if (model) status.fans.model else status.fans.chamber,
                            onConfirm = { pct ->
                                dialog = null
                                viewModel.control(
                                    "fan",
                                    JSONObject().put("fan", if (model) "model" else "chamber").put("pct", pct),
                                    "${if (model) "Bauteil" else "Bauraum"}-Lüfter: $pct %",
                                )
                            },
                            onDismiss = { dialog = null },
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LinkLine(link: LinkState, snapshot: Snapshot?) {
    val (color, text) = when {
        link is LinkState.Offline -> Color(0xFFE5484D) to link.reason
        link is LinkState.Connecting -> Color(0xFFF5A524) to "Verbinde …"
        snapshot?.connected == false -> Color(0xFFF5A524) to "Server online, Drucker nicht erreichbar"
        else -> Color(0xFF3FB950) to "Verbunden"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun JobCard(
    status: PrinterStatus,
    busyAction: String?,
    canControl: Boolean,
    speedEnabled: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onSpeed: (Int) -> Unit,
) {
    val job = status.job
    val active = status.state in ACTIVE_STATES
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StateChip(status.state)
            Spacer(Modifier.weight(1f))
            if (active) Text("${job.progress} %", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        }
        if (active || status.state == "complete") {
            Text(prettyFilename(job.filename), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LinearProgressIndicator(
                progress = { job.progress / 100f },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                drawStopIndicator = {},
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LabeledValue("Schicht", "${job.layer} / ${job.totalLayers}")
                LabeledValue("Gedruckt", formatDuration(job.elapsedSec))
                LabeledValue("Rest", formatDuration(job.remainingSec))
            }
            if (status.state == "printing" && job.remainingSec > 0) {
                Text(
                    "Fertig voraussichtlich ${formatEta(job.remainingSec)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text("Kein aktiver Druck", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (active && canControl) {
            HorizontalDivider()
            JobActions(status.state, busyAction, onPause, onResume, onStop)
            if (status.state == "printing" || status.state == "paused") {
                SpeedSelector(current = job.speedPct, enabled = speedEnabled, onSelect = onSpeed)
            }
        }
    }
}

@Composable
private fun StateChip(state: String) {
    val color = when (state) {
        "printing" -> Color(0xFF3FB950)
        "paused", "pausing" -> Color(0xFFF5A524)
        "error", "stopped", "stopping" -> Color(0xFFE5484D)
        "complete" -> Color(0xFF8FB3FF)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        Modifier
            .background(color.copy(alpha = 0.15f), CircleShape)
            .padding(PaddingValues(horizontal = 12.dp, vertical = 6.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(stateLabel(state), color = color, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun TempsCard(status: PrinterStatus, enabled: Boolean, onEdit: (String) -> Unit, onPreset: (Preset) -> Unit) {
    val t = status.temps
    InfoCard {
        Text("Temperaturen", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TempValue("Düse", t.nozzle, t.nozzleTarget, enabled) { onEdit(Dialogs.NOZZLE) }
            TempValue("Bett", t.bed, t.bedTarget, enabled) { onEdit(Dialogs.BED) }
            TempValue("Bauraum", t.chamber, null, enabled = false) {}
        }
        if (status.state == "idle") PreheatRow(enabled = enabled, onPreset = onPreset)
        else if (!enabled) NotVerifiedHint()
    }
}

@Composable
private fun TempValue(label: String, current: Double?, target: Double?, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(4.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(formatTemp(current), style = MaterialTheme.typography.titleLarge)
        Text(
            if (target != null && target > 0) "Ziel ${formatTemp(target)}" else if (enabled) "antippen" else " ",
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ExtrasCard(
    status: PrinterStatus,
    lightEnabled: Boolean,
    fansEnabled: Boolean,
    onToggleLight: () -> Unit,
    onFan: (String) -> Unit,
) {
    InfoCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            IconValue(Icons.Filled.Air, "Bauteil", status.fans.model?.let { "$it %" } ?: "–", fansEnabled) { onFan(Dialogs.FAN_MODEL) }
            IconValue(Icons.Filled.Air, "Bauraum", status.fans.chamber?.let { "$it %" } ?: "–", fansEnabled) { onFan(Dialogs.FAN_CHAMBER) }
            IconValue(
                if (status.lightOn) Icons.Filled.Lightbulb else Icons.Outlined.Lightbulb,
                "Licht",
                if (status.lightOn) "An" else "Aus",
                lightEnabled,
                onToggleLight,
            )
            IconValue(Icons.Filled.Palette, "Canvas", if (status.canvasConnected) "Ja" else "Nein", enabled = false) {}
        }
    }
}

@Composable
private fun IconValue(icon: ImageVector, label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
