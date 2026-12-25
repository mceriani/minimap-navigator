package it.minimapnav

import android.app.ActivityManager
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Su Android vero: scarica la mappa da scripts/prova-senza-rete.sh, la aggiorna e calcola i percorsi con il motore del telefono. Devono
 * venire uguali a quelli calcolati sul computer con il programma che ha costruito la mappa, che è di una versione appena diversa.
 */
@RunWith(AndroidJUnit4::class)
class PhoneMapTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(app.noBackupFilesDir, "mappa-prova")

    private fun say(s: String) { Log.i("Prova", s) }

    private fun <T> timed(what: String, f: () -> T): T {
        val t = System.nanoTime()
        return f().also { say("$what: ${(System.nanoTime() - t) / 1_000_000} ms, memoria Java ${Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1_000_000} MB, motore ${Debug.getNativeHeapAllocatedSize() / 1_000_000} MB") }
    }

    @Test fun scaricaAggiornaECalcola() {
        dir.deleteRecursively()
        say("memoria per app: ${app.getSystemService(ActivityManager::class.java).memoryClass} MB")
        val data = MapData(dir) { SqlTiles(it) }
        val versions = JSONArray(URL("${BuildConfig.MAP}/versioni.json").readText())
        val engine = PhoneEngine(data, { app.assets.open("valhalla.json").use { String(it.readBytes()) } }, File(app.cacheDir, "valhalla.json"), File(app.cacheDir, "calcolo"), "prova", ::NativeValhalla)
        for (i in 0 until versions.length()) {
            val v = versions.getString(i)
            // Ogni versione ha il suo indice: così si prova prima la mappa intera e poi le differenze.
            val web = WebMapSource(BuildConfig.MAP)
            val source = MapSource { name, from -> web.open(if (name == MapIndex.NAME) "indice-$v.json" else name, from) }
            assertTrue(timed(if (i == 0) "mappa intera" else "differenze") { MapUpdate(data, source, { LL(44.41, 8.93) }).run() })
            assertEquals(v, data.version)
            say("occupa ${data.size() / 1_000_000} MB")
            pieces(data, v)
            routes(data, engine, v)
        }
        assertFalse(engine.stuck)
        engine.close()
        data.close()
        dir.deleteRecursively()
    }

    /** Ogni pezzo sul telefono ha l'impronta di quello costruito sul computer. */
    private fun pieces(data: MapData, v: String) = data.withMap { live ->
        var n = 0
        for (l in URL("${BuildConfig.MAP}/impronte-$v.txt").readText().lines().filter { it.isNotEmpty() }) {
            val (kind, key, mark) = l.split(" ")
            val id = PieceId(PieceKind.values().first { it.code == kind.toInt() }, key.toLong())
            val mine = if (id.kind == PieceKind.TILE) MapPack.mark(live!!.tiles.get(id.key)) else MapPack.mark(MapData.place(live!!.roads, id))
            assertEquals("$id", java.lang.Long.parseUnsignedLong(mark, 16), mine)
            n++
        }
        say("$n pezzi uguali")
        assertTrue(n > 100)
    }

    private fun routes(data: MapData, engine: PhoneEngine, v: String) {
        val trips = JSONArray(URL("${BuildConfig.MAP}/attesi-$v.json").readText())
        val native = NativeValhalla(File(app.cacheDir, "valhalla.json").also { f ->
            val o = JSONObject(app.assets.open("valhalla.json").use { String(it.readBytes()) })
            data.withMap { o.getJSONObject("mjolnir").put("tile_dir", it!!.roads.path) }
            f.writeText(o.toString())
        })
        var bad = 0
        for (i in 0 until trips.length()) {
            val t = trips.getJSONObject(i)
            val answer = timed(t.getString("nome")) { native.route(t.getString("richiesta")) }
            val r = JSONObject(answer).optJSONArray("routes")?.getJSONObject(0)
            val m = r?.getDouble("distance")
            val s = r?.getDouble("duration")
            val same = r?.getString("geometry") == t.getString("linea")
            say("${t.getString("nome")}: telefono $m m $s s, computer ${t.getDouble("metri")} m ${t.getDouble("secondi")} s, stessa linea: $same")
            if (r == null || !same || Math.abs(m!! - t.getDouble("metri")) > 1 || Math.abs(s!! - t.getDouble("secondi")) > 1) bad++
            else Route.parse(answer, 1).let { assertTrue(it.plan.isNotEmpty()) }
        }
        native.close()
        assertEquals("percorsi diversi", 0, bad)
        // Anche per la strada che fa l'app, con le sue richieste.
        val answer = engine.route(RouteRequest(LL(44.4075, 8.9340), 0.0, LL(44.3080, 8.4800), tolls = false))
        assertTrue(JSONObject(answer).getJSONArray("routes").length() > 0)
    }
}
