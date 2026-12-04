package de.kahrmii.centauriremote.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.net.URLEncoder
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

class HttpException(val code: Int, message: String) : IOException(message)

/** Zugriff auf den Centauri-Remote-Server auf dem PC. */
class PrinterApi(private val settings: ServerSettings) {

    private fun request(path: String, jsonBody: JSONObject? = null): Request =
        Request.Builder()
            .url(settings.baseUrl + path)
            .header("Authorization", "Bearer ${settings.token}")
            .apply { if (jsonBody != null) post(jsonBody.toString().toRequestBody(JSON)) }
            .build()

    /**
     * Steuerbefehl an den Drucker (pause, resume, stop, light, speed, fan, temperature).
     * Bei Ablehnung wirft er eine HttpException mit der Begründung des Servers.
     */
    suspend fun control(action: String, body: JSONObject = JSONObject()) = withContext(Dispatchers.IO) {
        execute(client.newCall(request("/api/control/$action", body))) { }
    }

    private suspend fun getJson(path: String): JSONObject = withContext(Dispatchers.IO) {
        execute(client.newCall(request(path))) { JSONObject(it.body!!.string()) }
    }

    private suspend fun postJson(path: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        execute(client.newCall(request(path, body))) { JSONObject(it.body!!.string().ifBlank { "{}" }) }
    }

    /** Bild o. Ä. als Bytes (null, wenn es keins gibt). */
    suspend fun fetchBytes(path: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            execute(client.newCall(request(path))) { it.body!!.bytes() }
        } catch (e: HttpException) {
            if (e.code == 404 || e.code == 409) null else throw e
        }
    }

    suspend fun printerFiles(): List<PrinterFile> = FilesParser.printerFiles(getJson("/api/files"))
    suspend fun fileDetail(name: String): FileDetail = FilesParser.detail(getJson("/api/files/detail?name=${enc(name)}"))
    suspend fun canvas(): CanvasStatus = FilesParser.canvas(getJson("/api/canvas"))
    suspend fun pcFiles(): PcFileList = FilesParser.pcFiles(getJson("/api/pcfiles"))
    suspend fun pcInfo(name: String): PcFileInfo = FilesParser.pcInfo(getJson("/api/pcfiles/info?name=${enc(name)}"))

    /** Datei aus dem PC-Ordner an den Drucker schicken (läuft danach auf dem Server weiter). */
    suspend fun sendPcFile(name: String) {
        postJson("/api/pcfiles/send", JSONObject().put("name", name))
    }

    /** Druck starten – der Server prüft Zustand, Datei und Fachzuordnung. */
    suspend fun startPrint(body: JSONObject) {
        postJson("/api/print/start", body.put("confirm", "start"))
    }

    /**
     * Datei vom Handy hochladen. Der Server nimmt sie an und schickt sie danach selbst an den Drucker
     * (Fortschritt dann über Snapshot.transfer).
     */
    suspend fun uploadFile(name: String, size: Long, open: () -> InputStream, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.IO) {
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = size
                override fun writeTo(sink: BufferedSink) {
                    open().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var sent = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            sink.write(buffer, 0, n)
                            sent += n
                            onProgress(sent.toFloat() / size)
                        }
                    }
                }
            }
            val req = Request.Builder()
                .url(settings.baseUrl + "/api/files/upload?name=${enc(name)}")
                .header("Authorization", "Bearer ${settings.token}")
                .post(body)
                .build()
            execute(uploadClient.newCall(req)) { }
        }

    /** Einmaliger Statusabruf – auch zum Testen der Verbindung. */
    suspend fun fetchStatus(): Snapshot = withContext(Dispatchers.IO) {
        execute(client.newCall(request("/api/status"))) { response ->
            SnapshotParser.parse(response.body!!.string())
        }
    }

    /** Liest den Live-Status (Server-Sent Events), bis die Coroutine abgebrochen wird. */
    suspend fun streamStatus(onSnapshot: (Snapshot) -> Unit) = withContext(Dispatchers.IO) {
        execute(streamClient.newCall(request("/api/events"))) { response ->
            val reader = response.body!!.source()
            val data = StringBuilder()
            while (true) {
                ensureActive() // Empfänger: CoroutineScope von withContext
                val line = reader.readUtf8Line() ?: throw IOException("Stream beendet")
                when {
                    line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
                    line.isEmpty() && data.isNotEmpty() -> {
                        onSnapshot(SnapshotParser.parse(data.toString()))
                        data.clear()
                    }
                }
            }
        }
    }

    /** Liest den MJPEG-Kamerastrom und liefert jedes JPEG-Bild als Bytes. */
    suspend fun streamCamera(fps: Int, onFrame: (ByteArray) -> Unit) = withContext(Dispatchers.IO) {
        execute(streamClient.newCall(request("/api/camera?fps=$fps"))) { response ->
            val input = DataInputStream(response.body!!.byteStream().buffered(64 * 1024))
            while (true) {
                ensureActive() // Empfänger: CoroutineScope von withContext
                var length = -1
                // Teil-Header lesen bis zur Leerzeile.
                while (true) {
                    val line = input.readAsciiLine() ?: throw IOException("Kamerastrom beendet")
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        length = line.substringAfter(':').trim().toInt()
                    } else if (line.isEmpty() && length >= 0) break
                }
                val frame = ByteArray(length)
                input.readFully(frame)
                onFrame(frame)
            }
        }
    }

    /** Führt einen Aufruf aus und bricht ihn ab, sobald die Coroutine abgebrochen wird. */
    private suspend fun <T> execute(call: Call, block: (Response) -> T): T {
        val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            return call.execute().use { response ->
                if (!response.isSuccessful) {
                    val serverMessage = runCatching { JSONObject(response.body!!.string()).optString("error") }
                        .getOrNull()?.takeIf { it.isNotBlank() }
                    val msg = when (response.code) {
                        401 -> "Token ungültig"
                        403 -> "Zugriff verweigert – nur über Tailscale erlaubt"
                        else -> serverMessage ?: "Serverfehler (HTTP ${response.code})"
                    }
                    throw HttpException(response.code, msg)
                }
                block(response)
            }
        } finally {
            handle?.dispose()
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()

        // Der Server schickt mindestens alle 15 s ein Lebenszeichen.
        private val streamClient = client.newBuilder()
            .readTimeout(40, TimeUnit.SECONDS)
            .build()

        private val uploadClient = client.newBuilder()
            .writeTimeout(2, TimeUnit.MINUTES)
            .readTimeout(2, TimeUnit.MINUTES)
            .build()

        fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}

private fun InputStream.readAsciiLine(): String? {
    val sb = StringBuilder()
    while (true) {
        val b = read()
        if (b == -1) return if (sb.isEmpty()) null else sb.toString()
        if (b == '\n'.code) return sb.toString().trimEnd('\r')
        sb.append(b.toChar())
    }
}
