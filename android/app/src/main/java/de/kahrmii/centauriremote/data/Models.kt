package de.kahrmii.centauriremote.data

import org.json.JSONObject

data class PrinterInfo(
    val ip: String?,
    val name: String?,
    val firmware: String?,
    val cameraConnected: Boolean,
)

data class Job(
    val filename: String?,
    val progress: Int,
    val layer: Int,
    val totalLayers: Int,
    val elapsedSec: Long,
    val remainingSec: Long,
    val speedPct: Int?,
)

data class Temps(
    val nozzle: Double?, val nozzleTarget: Double?,
    val bed: Double?, val bedTarget: Double?,
    val chamber: Double?,
)

data class Fans(val model: Int?, val auxiliary: Int?, val chamber: Int?)

data class PrinterStatus(
    /** idle | printing | pausing | paused | stopping | stopped | complete | busy | error */
    val state: String,
    val printStatusName: String,
    val job: Job,
    val temps: Temps,
    val fans: Fans,
    val lightOn: Boolean,
    val canvasConnected: Boolean,
)

data class Snapshot(
    val connected: Boolean,
    val printer: PrinterInfo?,
    val status: PrinterStatus?,
    val updatedAt: Long?,
    /** Steuerungen, die der Server auch während eines Drucks zulässt. */
    val verifiedControls: Set<String> = emptySet(),
    /** Laufende oder letzte Übertragung einer Datei an den Drucker. */
    val transfer: Transfer? = null,
) {
    /** Drucker hat nichts zu tun (wie isIdle im Server, printjobs.js). */
    val idle: Boolean get() = connected && status?.state in IDLE_STATES

    /** Unerprobte Steuerungen sind nur im Leerlauf erlaubt (siehe Server, controls.js). */
    fun canUse(action: String): Boolean =
        connected && status != null && (idle || action in verifiedControls)

    companion object {
        val IDLE_STATES = setOf("idle", "complete", "stopped")
    }
}

private fun JSONObject.doubleOrNull(key: String): Double? =
    if (isNull(key) || !has(key)) null else optDouble(key).takeUnless { it.isNaN() }

private fun JSONObject.intOrNull(key: String): Int? =
    if (isNull(key) || !has(key)) null else optInt(key)

private fun JSONObject.stringOrNull(key: String): String? =
    if (isNull(key) || !has(key)) null else optString(key)

private fun JSONObject.objOrEmpty(key: String): JSONObject = optJSONObject(key) ?: JSONObject()

object SnapshotParser {
    fun parse(text: String): Snapshot = parse(JSONObject(text))

    fun parse(json: JSONObject): Snapshot {
        val printer = json.optJSONObject("printer")?.let {
            PrinterInfo(
                ip = it.stringOrNull("ip"),
                name = it.stringOrNull("name"),
                firmware = it.stringOrNull("firmware"),
                cameraConnected = it.optBoolean("cameraConnected"),
            )
        }
        val status = json.optJSONObject("status")?.let { s ->
            val job = s.objOrEmpty("job")
            val temps = s.objOrEmpty("temps")
            val fans = s.objOrEmpty("fans")
            PrinterStatus(
                state = s.optString("state", "unknown"),
                printStatusName = s.objOrEmpty("printStatus").optString("name"),
                job = Job(
                    filename = job.stringOrNull("filename"),
                    progress = job.optInt("progress"),
                    layer = job.optInt("layer"),
                    totalLayers = job.optInt("totalLayers"),
                    elapsedSec = job.optLong("elapsedSec"),
                    remainingSec = job.optLong("remainingSec"),
                    speedPct = job.intOrNull("speedPct"),
                ),
                temps = Temps(
                    nozzle = temps.doubleOrNull("nozzle"),
                    nozzleTarget = temps.doubleOrNull("nozzleTarget"),
                    bed = temps.doubleOrNull("bed"),
                    bedTarget = temps.doubleOrNull("bedTarget"),
                    chamber = temps.doubleOrNull("chamber"),
                ),
                fans = Fans(fans.intOrNull("model"), fans.intOrNull("auxiliary"), fans.intOrNull("chamber")),
                lightOn = s.objOrEmpty("light").optBoolean("on"),
                canvasConnected = s.optBoolean("canvasConnected"),
            )
        }
        return Snapshot(
            connected = json.optBoolean("connected"),
            printer = printer,
            status = status,
            updatedAt = if (json.isNull("updatedAt")) null else json.optLong("updatedAt"),
            verifiedControls = json.optJSONArray("verifiedControls")
                ?.let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() }
                ?: emptySet(),
            transfer = FilesParser.transfer(json.optJSONObject("transfer")),
        )
    }
}
