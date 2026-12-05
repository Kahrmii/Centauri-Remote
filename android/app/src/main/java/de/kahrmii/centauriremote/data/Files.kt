package de.kahrmii.centauriremote.data

import org.json.JSONArray
import org.json.JSONObject

/** File in the printer's storage. */
data class PrinterFile(val name: String, val sizeBytes: Long?, val createdAt: Long?, val totalLayers: Int?)

/** G-code file in the server's PC folder. */
data class PcFile(val name: String, val sizeBytes: Long, val modifiedAt: Long)

data class PcFileList(val folder: String, val files: List<PcFile>)

/** [trayId]: tray the slicer assigned the color to (0 = A1), if known. */
data class FileColor(val index: Int, val color: String?, val type: String?, val trayId: Int? = null)

data class FileDetail(
    val name: String,
    val hasThumbnail: Boolean,
    val estTimeSec: Long?,
    val estWeightG: Double?,
    val totalLayers: Int?,
    val colors: List<FileColor>,
)

/** [fitsPrinter]: false if the slicer comments name a different printer, null if they name none. */
data class PcFileInfo(
    val colors: List<FileColor>,
    val estTimeSec: Long?,
    val hasThumbnail: Boolean,
    val slicedFor: String? = null,
    val printer: String? = null,
    val fitsPrinter: Boolean? = null,
)

data class Tray(
    val trayId: Int,
    val label: String,
    val color: String?,
    val type: String?,
    val name: String?,
    val brand: String?,
    val loaded: Boolean,
)

data class CanvasStatus(val connected: Boolean, val trays: List<Tray>)

/** Transfer of a file to the printer (from the phone or the PC folder). */
data class Transfer(
    val id: String,
    val name: String,
    val source: String,
    /** receiving | sending | done | error */
    val phase: String,
    val sentBytes: Long,
    val totalBytes: Long?,
    val error: String?,
) {
    val running: Boolean get() = phase == "receiving" || phase == "sending"
    val fraction: Float? get() = totalBytes?.takeIf { it > 0 }?.let { (sentBytes.toFloat() / it).coerceIn(0f, 1f) }
}

private fun JSONObject.str(key: String): String? = if (isNull(key) || !has(key)) null else optString(key)
private fun JSONObject.longOrNull(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)
private fun JSONObject.intOrNull(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)
private fun JSONObject.doubleOrNull(key: String): Double? =
    if (isNull(key) || !has(key)) null else optDouble(key).takeUnless { it.isNaN() }

private inline fun <T> JSONArray?.mapObjects(block: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else (0 until length()).map { block(getJSONObject(it)) }

private fun parseColors(arr: JSONArray?): List<FileColor> {
    var i = 0
    return arr.mapObjects { FileColor(
            it.optInt("index", i++), it.str("color"), it.str("type"),
            if (it.isNull("trayId")) null else it.optInt("trayId", -1).takeIf { id -> id >= 0 },
        )
    }
}

object FilesParser {
    fun printerFiles(json: JSONObject): List<PrinterFile> =
        json.optJSONArray("files").mapObjects {
            if (it.optBoolean("isFolder")) null
            else PrinterFile(it.optString("name"), it.longOrNull("sizeBytes"), it.longOrNull("createdAt"), it.intOrNull("totalLayers"))
        }.filterNotNull()

    fun pcFiles(json: JSONObject): PcFileList = PcFileList(
        folder = json.optString("folder"),
        files = json.optJSONArray("files").mapObjects { PcFile(it.optString("name"), it.optLong("sizeBytes"), it.optLong("modifiedAt")) },
    )

    fun detail(json: JSONObject): FileDetail = FileDetail(
        name = json.optString("name"),
        hasThumbnail = json.str("thumbnail") != null,
        estTimeSec = json.longOrNull("estTimeSec"),
        estWeightG = json.doubleOrNull("estWeightG"),
        totalLayers = json.intOrNull("totalLayers"),
        colors = parseColors(json.optJSONArray("colors")),
    )

    fun pcInfo(json: JSONObject): PcFileInfo = PcFileInfo(
        colors = parseColors(json.optJSONArray("colors")),
        estTimeSec = json.longOrNull("estTimeSec"),
        hasThumbnail = json.optBoolean("hasThumbnail"),
        slicedFor = json.str("slicedFor"),
        printer = json.str("printer"),
        fitsPrinter = if (json.isNull("fitsPrinter") || !json.has("fitsPrinter")) null else json.optBoolean("fitsPrinter"),
    )

    fun canvas(json: JSONObject): CanvasStatus = CanvasStatus(
        connected = json.optBoolean("connected"),
        trays = json.optJSONArray("trays").mapObjects {
            Tray(
                trayId = it.optInt("trayId"),
                label = it.optString("label"),
                color = it.str("color"),
                type = it.str("type")?.takeIf(String::isNotBlank),
                name = it.str("name")?.takeIf(String::isNotBlank),
                brand = it.str("brand"),
                loaded = it.optBoolean("loaded"),
            )
        },
    )

    fun transfer(json: JSONObject?): Transfer? = json?.let {
        Transfer(
            id = it.optString("id"),
            name = it.optString("name"),
            source = it.optString("source"),
            phase = it.optString("phase"),
            sentBytes = it.optLong("sentBytes"),
            totalBytes = it.longOrNull("totalBytes"),
            error = it.str("error"),
        )
    }
}

/** "#RRGGBB" → 0xRRGGBB */
fun parseHex(color: String?): Int? =
    color?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)

/**
 * Default tray for a print color: the tray the slicer assigned, if it is loaded,
 * otherwise the loaded tray with the closest color.
 */
fun suggestTray(color: FileColor, trays: List<Tray>): Tray? {
    val loaded = trays.filter { it.loaded }
    loaded.firstOrNull { it.trayId == color.trayId }?.let { return it }
    return closestTray(color.color, loaded)
}

/** Tray whose color is closest to the print color (loaded trays only). */
fun closestTray(color: String?, trays: List<Tray>): Tray? {
    val loaded = trays.filter { it.loaded }
    val target = parseHex(color) ?: return loaded.firstOrNull()
    return loaded.minByOrNull { tray ->
        val c = parseHex(tray.color) ?: return@minByOrNull Int.MAX_VALUE
        val dr = (c shr 16 and 0xFF) - (target shr 16 and 0xFF)
        val dg = (c shr 8 and 0xFF) - (target shr 8 and 0xFF)
        val db = (c and 0xFF) - (target and 0xFF)
        dr * dr + dg * dg + db * db
    }
}
