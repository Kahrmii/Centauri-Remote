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
        assertNull(canvas.trays[1].name) // leerer Name → null
        assertFalse(canvas.trays[2].loaded)
    }

    @Test
    fun suggestsNearestLoadedTray() {
        assertEquals(1, suggestTray("#000000", canvas.trays)?.trayId)
        assertEquals(0, suggestTray("#EEEEEE", canvas.trays)?.trayId)
        // Rot passt am besten zu A3, das ist aber leer – also nicht vorschlagen.
        assertTrue(suggestTray("#FF0000", canvas.trays)?.trayId != 2)
        assertEquals(0, suggestTray(null, canvas.trays)?.trayId)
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
        assertTrue(snap.idle) // nach einem fertigen Druck ist der Drucker frei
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

    /** Live gegen den lokalen Server: PC-Ordner lesen (reine Leseabfrage, nichts geht an den Drucker). */
    @Test
    fun livePcFolder(): Unit = runBlocking {
        val config = File("../../server/config.json")
        assumeTrue(config.exists())
        val api = PrinterApi(ServerSettings("http://127.0.0.1:8790", JSONObject(config.readText()).getString("token")))
        val list = runCatching { api.pcFiles() }.getOrNull()
        assumeTrue("Server läuft nicht", list != null)
        assertTrue(list!!.folder.isNotBlank())
        list.files.firstOrNull()?.let { f ->
            val info = api.pcInfo(f.name)
            assertTrue(info.estTimeSec == null || info.estTimeSec!! > 0)
        }
    }
}
