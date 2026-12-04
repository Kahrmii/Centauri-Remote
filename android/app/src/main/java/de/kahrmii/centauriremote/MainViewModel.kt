package de.kahrmii.centauriremote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.kahrmii.centauriremote.data.PrinterApi
import de.kahrmii.centauriremote.data.ServerSettings
import de.kahrmii.centauriremote.data.SettingsStore
import de.kahrmii.centauriremote.data.Snapshot
import android.net.Uri
import android.provider.OpenableColumns
import de.kahrmii.centauriremote.data.CanvasStatus
import de.kahrmii.centauriremote.data.FileDetail
import de.kahrmii.centauriremote.data.PcFile
import de.kahrmii.centauriremote.data.PrinterFile
import de.kahrmii.centauriremote.data.Transfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Dateilisten für den Bereich „Dateien“. */
data class FilesState(
    val loading: Boolean = false,
    val printerFiles: List<PrinterFile> = emptyList(),
    val printerError: String? = null,
    val pcFolder: String? = null,
    val pcFiles: List<PcFile> = emptyList(),
    val pcError: String? = null,
)

sealed interface LinkState {
    data object Connecting : LinkState
    data object Online : LinkState
    data class Offline(val reason: String) : LinkState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)

    private val _settings = MutableStateFlow<ServerSettings?>(null)
    /** null = noch nicht geladen. */
    val settings: StateFlow<ServerSettings?> = _settings.asStateFlow()

    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = _snapshot.asStateFlow()

    private val _link = MutableStateFlow<LinkState>(LinkState.Connecting)
    val link: StateFlow<LinkState> = _link.asStateFlow()

    private val _busyAction = MutableStateFlow<String?>(null)
    /** Gerade laufender Steuerbefehl (Knöpfe sind solange gesperrt). */
    val busyAction: StateFlow<String?> = _busyAction.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    private val _files = MutableStateFlow(FilesState())
    val files: StateFlow<FilesState> = _files.asStateFlow()

    private val _phoneUpload = MutableStateFlow<Pair<String, Float>?>(null)
    /** Upload vom Handy zum Server: Dateiname und Anteil 0..1 (danach übernimmt Snapshot.transfer). */
    val phoneUpload: StateFlow<Pair<String, Float>?> = _phoneUpload.asStateFlow()

    private var streamJob: Job? = null
    private var foreground = false

    val api: PrinterApi? get() = _settings.value?.takeIf { it.isComplete }?.let { PrinterApi(it) }

    init {
        viewModelScope.launch {
            _settings.value = store.settings.first()
            restartStream()
        }
    }

    /** Live-Status nur abonnieren, solange die App sichtbar ist (spart Akku und Daten). */
    fun setForeground(visible: Boolean) {
        foreground = visible
        restartStream()
    }

    private fun restartStream() {
        streamJob?.cancel()
        val current = api
        if (!foreground || current == null) return
        streamJob = viewModelScope.launch {
            var backoffMs = 1_000L
            while (true) {
                _link.value = LinkState.Connecting
                try {
                    current.streamStatus { snap ->
                        onTransferChange(_snapshot.value?.transfer, snap.transfer)
                        _snapshot.value = snap
                        _link.value = LinkState.Online
                        backoffMs = 1_000L
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _link.value = LinkState.Offline(describe(e))
                }
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            }
        }
    }

    /** Schickt einen Steuerbefehl; Erfolg oder Fehler erscheinen als kurze Meldung. */
    fun control(action: String, body: JSONObject = JSONObject(), successMessage: String) {
        val current = api ?: return
        if (_busyAction.value != null) return
        viewModelScope.launch {
            _busyAction.value = action
            try {
                current.control(action, body)
                _messages.emit(successMessage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(describe(e))
            } finally {
                _busyAction.value = null
            }
        }
    }

    private fun onTransferChange(before: Transfer?, after: Transfer?) {
        // Nur melden, wenn wir diese Übertragung laufen gesehen haben (nicht beim App-Start).
        if (after == null || before == null || before.id != after.id) return
        if (before.running && !after.running) {
            when (after.phase) {
                "done" -> {
                    _messages.tryEmit("„${after.name}“ liegt jetzt auf dem Drucker")
                    refreshFiles()
                }
                "error" -> _messages.tryEmit("Übertragung fehlgeschlagen: ${after.error ?: "unbekannter Fehler"}")
            }
        }
    }

    /** Kurze Meldung unten im Bildschirm. */
    fun notify(message: String) {
        _messages.tryEmit(message)
    }

    fun refreshFiles() {
        val current = api ?: return
        viewModelScope.launch {
            _files.value = _files.value.copy(loading = true)
            val printer = runCatching { current.printerFiles() }
            val pc = runCatching { current.pcFiles() }
            _files.value = FilesState(
                loading = false,
                printerFiles = printer.getOrDefault(_files.value.printerFiles),
                printerError = printer.exceptionOrNull()?.let { describe(it as Exception) },
                pcFolder = pc.getOrNull()?.folder ?: _files.value.pcFolder,
                pcFiles = pc.getOrNull()?.files ?: _files.value.pcFiles,
                pcError = pc.exceptionOrNull()?.let { describe(it as Exception) },
            )
        }
    }

    fun sendPcFile(name: String) {
        val current = api ?: return
        viewModelScope.launch {
            try {
                current.sendPcFile(name)
                _messages.emit("„$name“ wird an den Drucker geschickt")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(describe(e))
            }
        }
    }

    /** Datei vom Handy (Android-Dateiauswahl) über den Server an den Drucker schicken. */
    fun uploadFromPhone(uri: Uri) {
        val current = api ?: return
        if (_phoneUpload.value != null) return
        val resolver = getApplication<Application>().contentResolver
        viewModelScope.launch {
            try {
                val (name, size) = withContext(Dispatchers.IO) {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (!c.moveToFirst()) null else c.getString(0) to c.getLong(1)
                    }
                } ?: throw IllegalStateException("Datei nicht lesbar")
                if (!name.endsWith(".gcode", ignoreCase = true)) throw IllegalStateException("Nur .gcode-Dateien können gedruckt werden")
                if (size <= 0) throw IllegalStateException("Datei ist leer")
                _phoneUpload.value = name to 0f
                current.uploadFile(name, size, { resolver.openInputStream(uri) ?: throw IllegalStateException("Datei nicht lesbar") }) { p ->
                    _phoneUpload.value = name to p
                }
                _messages.emit("Hochgeladen – „$name“ geht jetzt an den Drucker")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.emit(describe(e))
            } finally {
                _phoneUpload.value = null
            }
        }
    }

    /** Details und (bei Canvas) Fächer für den Startdialog. */
    suspend fun loadStartInfo(name: String, withCanvas: Boolean): Result<Pair<FileDetail, CanvasStatus?>> {
        val current = api ?: return Result.failure(IllegalStateException("Nicht verbunden"))
        return try {
            val detail = current.fileDetail(name)
            val canvas = if (withCanvas) current.canvas() else null
            Result.success(detail to canvas)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(describe(e)))
        }
    }

    /** Startet den Druck; liefert null bei Erfolg, sonst die Fehlermeldung. */
    suspend fun startPrint(name: String, slots: List<Int>?, bedLeveling: Boolean, plate: String, timelapse: Boolean): String? {
        val current = api ?: return "Nicht verbunden"
        val body = JSONObject()
            .put("name", name)
            .put("bedLeveling", bedLeveling)
            .put("plate", plate)
            .put("timelapse", timelapse)
        if (slots != null) body.put("slots", JSONArray(slots))
        return try {
            current.startPrint(body)
            _messages.emit("Druck „${name.removeSuffix(".gcode")}“ startet")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            describe(e)
        }
    }

    /** Prüft die Verbindung und speichert die Einstellungen nur bei Erfolg. Liefert eine Fehlermeldung oder null. */
    suspend fun testAndSave(url: String, token: String): String? {
        val candidate = ServerSettings(SettingsStore.normalizeUrl(url), token.trim())
        return try {
            val snap = PrinterApi(candidate).fetchStatus()
            store.save(candidate)
            _settings.value = candidate
            _snapshot.value = snap
            restartStream()
            null
        } catch (e: Exception) {
            describe(e)
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "Server nicht gefunden – ist Tailscale an?"
        is java.net.ConnectException -> "Server nicht erreichbar – läuft er auf dem PC?"
        is java.net.SocketTimeoutException -> "Zeitüberschreitung – ist Tailscale an?"
        else -> e.message ?: e.javaClass.simpleName
    }
}
