package de.kahrmii.centauriremote.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class FilesTest {

    private val canvas = FilesParser.canvas(JSONObject("""
        {"connected":true,"activeTrayId":0,"trays":[
          {"trayId":0,"label":"A1","color":"#FFFFFF","type":"PLA","name":"PLA Basic","brand":"ELEGOO","loaded":true},
          {"trayId":1,"label":"A2","color":"#101010","type":"PLA","name":"","brand":null,"loaded":true},
          {"trayId":2,"label":"A3","color":"#FF0000","type":"","name":"","brand":null,"loaded":false}]}
    """))

    @Test
    fun parsesCanvas() {
        assertEquals(3, canvas.trays.size)
        assertEquals("PLA Basic", canvas.trays[0].name)
        assertNull(canvas.trays[1].name) // empty name → null
        assertFalse(canvas.trays[2].loaded)
    }

    @Test
    fun readsPrinterCheckOfPcFile() {
        val wrong = FilesParser.pcInfo(
            JSONObject("""{"colors":[],"estTimeSec":null,"hasThumbnail":false,"slicedFor":"Elegoo Centauri Carbon 2","printer":"Centauri Carbon","fitsPrinter":false}"""),
        )
        assertEquals(false, wrong.fitsPrinter)
        assertEquals("Elegoo Centauri Carbon 2", wrong.slicedFor)
        val unknown = FilesParser.pcInfo(JSONObject("""{"colors":[],"hasThumbnail":false,"slicedFor":null,"fitsPrinter":null}"""))
        assertNull(unknown.fitsPrinter)
        assertNull(unknown.slicedFor)
    }

    @Test
    fun suggestsNearestLoadedTray() {
        assertEquals(1, closestTray("#000000", canvas.trays)?.trayId)
        assertEquals(0, closestTray("#EEEEEE", canvas.trays)?.trayId)
        // Red matches A3 best, but it is empty – so don't suggest it.
        assertTrue(closestTray("#FF0000", canvas.trays)?.trayId != 2)
        assertEquals(0, closestTray(null, canvas.trays)?.trayId)
    }

    @Test
    fun prefersSlicerTrayWhenLoaded() {
        // Black would match A2 by color, but the slicer assigned A1.
        assertEquals(0, suggestTray(FileColor(0, "#000000", null, trayId = 0), canvas.trays)?.trayId)
        // Slicer tray A3 is empty → fall back to the closest color.
        assertEquals(1, suggestTray(FileColor(0, "#000000", null, trayId = 2), canvas.trays)?.trayId)
        assertEquals(1, suggestTray(FileColor(0, "#000000", null), canvas.trays)?.trayId)
    }

    @Test
    fun parsesDetailAndTransfer() {
        val d = FilesParser.detail(JSONObject("""
            {"name":"a.gcode","thumbnail":"/x.png","estTimeSec":1454,"estWeightG":12.5,"totalLayers":80,
             "colorCount":2,"colors":[{"index":0,"color":"#FF0000","type":"PLA"},{"index":1,"color":null,"type":null}]}
        """))
        assertTrue(d.hasThumbnail)
        assertEquals(2, d.colors.size)
        assertNull(d.colors[1].color)

        val snap = SnapshotParser.parse("""
            {"connected":true,"status":{"state":"complete"},"verifiedControls":[],
             "transfer":{"id":"x","name":"a.gcode","source":"pc","phase":"sending","sentBytes":50,"totalBytes":200,"error":null}}
        """)
        assertTrue(snap.idle) // after a finished print the printer is free
        assertTrue(snap.canUse("upload"))
        assertTrue(snap.transfer!!.running)
        assertEquals(0.25f, snap.transfer!!.fraction!!, 0.001f)
    }

    @Test
    fun printerFilesSkipFolders() {
        val files = FilesParser.printerFiles(JSONObject("""
            {"files":[{"name":"a.gcode","isFolder":false,"sizeBytes":10,"createdAt":1,"totalLayers":5},
                      {"name":"aic_tlp","isFolder":true}]}
        """))
        assertEquals(listOf("a.gcode"), files.map { it.name })
    }

    /** Live against the local server: read the PC folder (read-only, nothing goes to the printer). */
    @Test
    fun livePcFolder(): Unit = runBlocking {
        val config = File("../../server/config.json")
        assumeTrue(config.exists())
        val api = PrinterApi(ServerSettings("http://127.0.0.1:8790", JSONObject(config.readText()).getString("token")))
        val list = runCatching { api.pcFiles() }.getOrNull()
        assumeTrue("Server not running", list != null)
        assertTrue(list!!.folder.isNotBlank())
        list.files.firstOrNull()?.let { f ->
            val info = api.pcInfo(f.name)
            assertTrue(info.estTimeSec == null || info.estTimeSec!! > 0)
        }
    }
}
