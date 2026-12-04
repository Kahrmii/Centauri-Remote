package de.kahrmii.centauriremote.data

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Parser-Tests plus optionaler Live-Test gegen den lokal laufenden Server (wird sonst übersprungen). */
class PrinterApiTest {

    @Test
    fun parsesServerSnapshot() {
        val json = """
            {"connected":true,"printer":{"ip":"192.168.1.50","name":"Centauri Carbon","firmware":"V1.4.49","cameraConnected":true},
             "status":{"state":"printing","printStatus":{"code":20,"name":"preheating_completed"},
               "job":{"filename":"a.gcode","progress":13,"layer":80,"totalLayers":872,"elapsedSec":10754,"remainingSec":47070,"speedPct":100},
               "temps":{"nozzle":209.6,"nozzleTarget":210,"bed":55,"bedTarget":55,"chamber":28.6,"chamberTarget":0},
               "fans":{"model":60,"auxiliary":0,"chamber":58},"light":{"on":true},"canvasConnected":true},
             "updatedAt":1796402340227}
        """.trimIndent()
        val snap = SnapshotParser.parse(json)
        assertTrue(snap.connected)
        val s = snap.status!!
        assertEquals("printing", s.state)
        assertEquals(13, s.job.progress)
        assertEquals(209.6, s.temps.nozzle!!, 0.001)
        assertEquals(58, s.fans.chamber)
        assertTrue(s.canvasConnected)
    }

    @Test
    fun parsesSnapshotWithoutStatus() {
        val snap = SnapshotParser.parse("""{"connected":false,"printer":{"ip":null},"status":null,"updatedAt":null}""")
        assertEquals(null, snap.status)
        assertEquals(null, snap.updatedAt)
    }

    private fun liveApi(): PrinterApi {
        val config = File("../../server/config.json")
        assumeTrue("Server-Konfiguration fehlt", config.exists())
        val token = JSONObject(config.readText()).getString("token")
        val api = PrinterApi(ServerSettings("http://127.0.0.1:8790", token))
        assumeTrue("Server läuft nicht", runCatching { runBlocking { api.fetchStatus() } }.isSuccess)
        return api
    }

    @Test
    fun liveStatusStream() = runBlocking {
        val api = liveApi()
        var received: Snapshot? = null
        runCatching { withTimeoutOrNull(8_000) { api.streamStatus { received = it; throw StopStream() } } }
        assertNotNull(received)
        assertEquals("printing", received!!.status?.state)
    }

    @Test
    fun liveCameraFrames() = runBlocking {
        val api = liveApi()
        var frames = 0
        withTimeoutOrNull(4_000) { api.streamCamera(5) { bytes ->
            // Jedes Bild muss ein vollständiges JPEG sein.
            assertTrue(bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
            assertTrue(bytes[bytes.size - 2] == 0xFF.toByte() && bytes.last() == 0xD9.toByte())
            frames++
        } }
        // 5 fps über ~4 s, abzüglich Verbindungsaufbau.
        assertTrue("nur $frames Bilder", frames in 8..25)
    }

    @Test
    fun unverifiedControlsOnlyWhenIdle() {
        fun snap(state: String) = SnapshotParser.parse(
            """{"connected":true,"status":{"state":"$state"},"verifiedControls":["pause","resume","stop","light"]}""",
        )
        assertTrue(snap("printing").canUse("pause"))
        assertTrue(snap("printing").canUse("light"))
        assertTrue(!snap("printing").canUse("temperature"))
        assertTrue(snap("idle").canUse("temperature"))
        val offline = SnapshotParser.parse("""{"connected":false,"status":{"state":"idle"}}""")
        assertTrue(!offline.canUse("light"))
    }

    /**
     * Live: Der Server muss unzulässige Befehle selbst abweisen und die Begründung liefern.
     * Läuft nur während eines Drucks – dann lehnt der Server "Fortsetzen" ab, ohne etwas an den Drucker zu schicken.
     */
    @Test
    fun liveServerRejectsInvalidControl() = runBlocking {
        val api = liveApi()
        assumeTrue("Nur während eines Drucks", api.fetchStatus().status?.state == "printing")
        val error = runCatching { api.control("resume") }.exceptionOrNull()
        assertTrue(error is HttpException && error.code == 409)
        assertEquals("Der Druck ist nicht pausiert", error!!.message)
    }

    private class StopStream : RuntimeException()
}
