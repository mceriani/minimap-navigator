package it.minimapnav

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** I riquadri da disegnare: dal telefono, dalla rete vicino al confine, e come prima se non c'è una mappa. */
class MapTilesTest {
    private val dir: File = Files.createTempDirectory("riquadri").toFile()
    private val published = File("src/test/resources/mappa-prova")
    private val genoa = Geo.tile(LL(44.41, 8.93))
    /** Tocca il confine finto. */
    private val bari = Geo.tile(LL(41.12, 16.87))
    private val paris = Geo.tile(LL(48.85, 2.35))
    private val asked = ArrayList<String>()
    private var online = true
    private var code = 200

    @After fun clean() { dir.deleteRecursively() }

    private fun map(until: Int = Int.MAX_VALUE) = MapData(File(dir, "mappa")) { FileShelf(it) }.also { d ->
        val source = MapSource { name, from -> from to File(published, if (name == MapIndex.NAME) "indice-20260102.json" else name).inputStream() }
        try { MapUpdate(d, source, near = { LL(44.41, 8.93) }, stopped = { d.arrivedZones().size >= until }).run() } catch (e: MapUpdate.Stopped) { }
    }

    private fun tiles(d: MapData?) = MapTiles({ d }, { url ->
        asked.add(url)
        if (!online) throw IOException("niente rete")
        if (url == MapStyle.SOURCE_URL) 200 to """{"tiles":["https://tiles.openfreemap.org/planet/20261220_x/{z}/{x}/{y}.pbf"]}""".toByteArray() else code to "rete".toByteArray()
    }, { if (it == "0-255") "lettere".toByteArray() else null }, File(dir, "indirizzo.txt"))

    private fun url(t: TileId, z: Int = 14, v: String = "telefono-20260102") = "https://tiles.openfreemap.org/planet/$v/$z/${t.first}/${t.second}.pbf"

    @Test fun senzaMappaRispondeLaRete() {
        val t = tiles(null)
        assertNull(t.answer(MapStyle.SOURCE_URL))
        assertNull(t.answer(url(genoa, v = "20261220_x")))
        assertNull(t.answer("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/19968-20223.pbf"))
        assertEquals(0, asked.size)
        assertEquals("rete", String(t.fetch(url(genoa, v = "20261220_x")).second))
    }

    @Test fun iRiquadriDelTelefonoNonChiedonoNiente() = map().use { d ->
        online = false
        val t = tiles(d)
        val source = JSONObject(String(t.answer(MapStyle.SOURCE_URL)!!.body))
        assertEquals("https://tiles.openfreemap.org/planet/telefono-20260102/{z}/{x}/{y}.pbf", source.getJSONArray("tiles").getString(0))
        assertEquals(14, source.getInt("maxzoom"))
        val want = d.withMap { it!!.tiles.get(PieceId.tile(14, genoa.first, genoa.second).key) }
        assertArrayEquals(want, t.answer(url(genoa))!!.body)
        // Una mappa già aperta può avere ancora l'indirizzo della rete.
        assertArrayEquals(want, t.answer(url(genoa, v = "20261220_x"))!!.body)
        assertEquals("lettere", String(t.answer("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/0-255.pbf")!!.body))
        assertEquals(0, asked.size)
        // Caratteri rari senza rete: vuoti, altrimenti sparirebbe tutto il riquadro.
        t.answer("https://tiles.openfreemap.org/fonts/Noto%20Sans%20Regular/19968-20223.pbf")!!.let { assertEquals(200, it.code); assertEquals(0, it.body.size) }
    }

    @Test fun alConfineVinceLaRete() = map().use { d ->
        val t = tiles(d)
        assertEquals("rete", String(t.answer(url(bari))!!.body))
        assertEquals(listOf(MapStyle.SOURCE_URL, "https://tiles.openfreemap.org/planet/20261220_x/14/${bari.first}/${bari.second}.pbf"), asked)
        val mine = d.withMap { it!!.tiles.get(PieceId.tile(14, bari.first, bari.second).key) }
        // Se la rete non va, o risponde male, resta quello del telefono, ma per poco.
        code = 503
        assertArrayEquals(mine, t.answer(url(bari))!!.body)
        online = false
        t.answer(url(bari))!!.let { assertArrayEquals(mine, it.body); assertTrue(it.seconds < 100) }
        // Un errore solo può capitare. Dopo tre di fila non si richiede a ogni riquadro.
        val two = asked.size
        assertArrayEquals(mine, t.answer(url(bari))!!.body)
        val before = asked.size
        assertTrue(before > two)
        assertArrayEquals(mine, t.answer(url(bari))!!.body)
        assertEquals(before, asked.size)
    }

    /** In montagna: il telefono dice che la rete c'è, ma i collegamenti non arrivano mai. */
    @Test fun alConfineConUnaReteMutaLaMappaSiVedeSubito() = map().use { d ->
        val mine = d.withMap { it!!.tiles.get(PieceId.tile(14, bari.first, bari.second).key) }
        var mute = true
        val tried = java.util.concurrent.atomic.AtomicInteger()
        var now = 0L
        val t = MapTiles({ d }, { url ->
            tried.incrementAndGet()
            if (mute) { Thread.sleep(4_000); throw IOException("nessuna risposta") }
            if (url == MapStyle.SOURCE_URL) 200 to """{"tiles":["https://tiles.openfreemap.org/planet/x/{z}/{x}/{y}.pbf"]}""".toByteArray() else 200 to "rete".toByteArray()
        }, { null }, File(dir, "indirizzo.txt"), 500, { now })
        fun twelve(): Long {
            val start = System.nanoTime()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(12)
            (1..12).map { pool.submit(java.util.concurrent.Callable { t.answer(url(bari))!! }) }.forEach { assertArrayEquals(mine, it.get().body) }
            pool.shutdown()
            return (System.nanoTime() - start) / 1_000_000
        }
        twelve().let { assertTrue("$it ms", it < 2_000) }
        // Per un minuto non si aspetta più niente.
        val before = tried.get()
        twelve().let { assertTrue("$it ms", it < 200) }
        assertEquals(before, tried.get())
        // Torna la rete: subito se lo dice Android, altrimenti dopo il minuto.
        mute = false
        assertArrayEquals(mine, t.answer(url(bari))!!.body)
        Thread.sleep(4_000)
        t.online()
        assertEquals("rete", String(t.answer(url(bari))!!.body))
        mute = true
        assertArrayEquals(mine, t.answer(url(bari))!!.body)
        // Quella richiesta deve finire: nella realtà in un minuto è scaduta da un pezzo.
        Thread.sleep(4_000)
        mute = false
        now += 61_000
        assertEquals("rete", String(t.answer(url(bari))!!.body))
    }

    /** La rete va, ma risponde dopo 2,5 secondi: si disegna subito la metà, e quello intero non va perso. */
    @Test fun alConfineConUnaReteLentaIlRiquadroInteroArriva() = map().use { d ->
        val mine = d.withMap { it!!.tiles.get(PieceId.tile(14, bari.first, bari.second).key) }
        // Il riquadro grande che lo contiene.
        val next = (bari.first shr 6) to (bari.second shr 6)
        val tried = java.util.concurrent.atomic.AtomicInteger()
        val t = slow(d, 2_500, tried)
        t.answer(url(bari))!!.let { assertArrayEquals(mine, it.body); assertTrue(it.half); assertTrue("${it.seconds} s", it.seconds <= 5) }
        assertEquals(NearTiles.HALF, t.fetch(url(bari)).first)
        Thread.sleep(3_000)
        // L'orologio è fermo: è ancora il minuto in cui la rete non si aspetta.
        repeat(2) { t.answer(url(bari))!!.let { assertEquals("rete", String(it.body)); assertFalse(it.half) } }
        assertEquals(200, t.fetch(url(bari)).first)
        assertEquals("un indirizzo e un riquadro", 2, tried.get())
        // Anche un riquadro nuovo si chiede subito, senza aspettare che passi il minuto.
        assertTrue(t.answer(url(next, 8))!!.half)
        Thread.sleep(3_000)
        assertEquals("rete", String(t.answer(url(next, 8))!!.body))
    }

    /** Un riquadro a metà si usa, ma non si salva: su disco resterebbe a metà fino alla mappa dopo. */
    @Test fun iRiquadriAMetaNonVannoSulDisco() = map().use { d ->
        val t = slow(d, 2_500, java.util.concurrent.atomic.AtomicInteger())
        val near = File(dir, "vicini")
        // I riquadri finti non si leggono: la metà diventa vuota, l'intero uno senza strade.
        val layer = byteArrayOf(0x1A, 5, 0x0A, 1, 0x49, 0x78, 2)
        val n = NearTiles(near, MapStyle.SOURCE_URL) { u -> t.fetch(u).let { (c, b) -> c to if (u == MapStyle.SOURCE_URL) b else if (String(b) == "rete") layer else ByteArray(0) } }
        fun saved() = near.walk().filter { it.name.endsWith(".pbf") }.toList()
        fun waitFor(seconds: Int, what: () -> Boolean) { for (i in 0 until seconds * 20) { n.want(listOf(bari)); if (what()) return else Thread.sleep(50) }; fail("tempo scaduto") }
        waitFor(5) { n.get(listOf(bari)).isNotEmpty() }
        assertTrue(n.get(listOf(bari)).values.single() === RoadTile.EMPTY)
        assertEquals(emptyList<File>(), saved())
        assertTrue(n.ready(listOf(bari)))
        // Riprova da solo, e quando è intero lo tiene.
        waitFor(10) { n.get(listOf(bari)).values.single() !== RoadTile.EMPTY }
        waitFor(1) { saved().size == 1 }
        n.close()
    }

    private fun slow(d: MapData, ms: Long, tried: java.util.concurrent.atomic.AtomicInteger) = MapTiles({ d }, { url ->
        tried.incrementAndGet()
        if (url == MapStyle.SOURCE_URL) 200 to """{"tiles":["https://tiles.openfreemap.org/planet/x/{z}/{x}/{y}.pbf"]}""".toByteArray()
        else { Thread.sleep(ms); 200 to "rete".toByteArray() }
    }, { null }, File(dir, "indirizzo.txt"), clock = { 0L })

    @Test fun allEsteroSoloLaRete() = map().use { d ->
        val t = tiles(d)
        assertEquals("rete", String(t.answer(url(paris))!!.body))
        online = false
        try { t.answer(url(paris)); fail() } catch (e: IOException) { }
        // Lo stesso indirizzo di prima, senza richiederlo ogni volta.
        assertEquals(1, asked.count { it == MapStyle.SOURCE_URL })
    }

    @Test fun unPostoVuotoDentroLaMappaEVuoto() = map().use { d ->
        // Il riquadro grande di zoom 8 è tutto dentro: se manca uno di quelli dettagliati, lì non c'è niente da disegnare.
        val inside = d.withMap { it!!.tiles.border(PieceId.tile(8, genoa.first shr 6, genoa.second shr 6).key) }
        assertEquals(false, inside)
        assertEquals(204, tiles(d).answer(url(genoa.first + 1 to genoa.second))!!.code)
        assertEquals(0, asked.size)
    }

    @Test fun conLaMappaAMetaIlRestoArrivaDallaRete() = map(until = 2).use { d ->
        val t = tiles(d)
        assertArrayEquals(d.withMap { it!!.tiles.get(PieceId.tile(14, genoa.first, genoa.second).key) }, t.answer(url(genoa))!!.body)
        assertEquals("rete", String(t.answer(url(genoa.first + 1 to genoa.second))!!.body))
        assertFalse(d.withMap { it!!.whole })
    }

    @Test fun ilMenuDiceComeSta() {
        val s = PhoneMapState()
        assertTrue(s.short.startsWith("Non c'è"))
        assertEquals("Scaricata al 35%", s.copy(working = true, percent = 35).short)
        assertEquals("Aspetto il Wi-Fi", s.copy(waiting = true).short)
        // Il Wi-Fi c'è: è Android che fa passare qualche minuto prima di riprovare.
        s.copy(waiting = true, wifi = true).let { assertEquals("Riprendo tra poco", it.short); assertFalse(it.long.any { l -> "Wi-Fi" in l }) }
        // I dati delle 23:30 UTC in Italia sono già del giorno dopo.
        val whole = s.copy(present = true, whole = true, data = "2025-12-24T23:30:00Z", bytes = 3_940_000_000)
        assertEquals("Tutta l'Italia, dati del 25 dicembre 2025", whole.short)
        assertEquals("Tutta l'Italia, dati dell'8 novembre 2025", whole.copy(data = "2025-11-08T10:00:00Z").short)
        assertTrue(whole.long[0], whole.long[0].endsWith("Occupa 3,9 GB."))
        assertEquals("Incompleta: continua con il Wi-Fi", s.copy(present = true).short)
        // Se il telefono guarda ogni notte ma non esce niente, il menu lo dice. Se invece non guarda da giorni manca solo il Wi-Fi.
        val now = System.currentTimeMillis()
        fun ago(days: Int) = whole.copy(data = java.time.Instant.ofEpochMilli(now - days * 86_400_000L - 1000).toString())
        assertEquals("Da 8 giorni non esce una mappa nuova. Quella che hai continua a funzionare.", ago(8).copy(checked = now - 3_600_000).long.last())
        assertEquals(2, ago(3).copy(checked = now - 3_600_000).long.size)
        assertEquals(2, ago(8).copy(checked = now - 3 * 86_400_000L).long.size)
        // Se il motore è spento, il menu lo dice prima di tutto il resto.
        whole.copy(stuck = true).let { assertEquals("C'è, ma i percorsi usano internet", it.short); assertTrue("non funzionano" in it.long[0]); assertEquals(3, it.long.size) }
    }
}
