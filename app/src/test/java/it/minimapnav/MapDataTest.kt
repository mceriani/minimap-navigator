package it.minimapnav

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** I riquadri in un file solo, scritto tutto insieme: quello che SQLite fa sul telefono, senza SQLite. */
class FileShelf(private val f: File) : TileShelf {
    private class Tile(val border: Boolean, val data: ByteArray)
    private var tiles = HashMap<Long, Tile>()
    override var version = ""
        private set

    init {
        if (f.exists()) f.inputStream().let(::reader).use { s ->
            version = s.readUTF()
            repeat(s.readInt()) { tiles[s.readLong()] = Tile(s.readBoolean(), ByteArray(s.readInt()).also(s::readFully)) }
        } else save(version, tiles)
    }

    private fun reader(s: InputStream) = java.io.DataInputStream(s.buffered())

    private fun save(v: String, t: Map<Long, Tile>) {
        val part = File(f.path + ".nuovo")
        java.io.DataOutputStream(part.outputStream().buffered()).use { s ->
            s.writeUTF(v)
            s.writeInt(t.size)
            for ((k, x) in t) { s.writeLong(k); s.writeBoolean(x.border); s.writeInt(x.data.size); s.write(x.data) }
        }
        part.renameTo(f)
    }

    val keys get() = tiles.keys.toSet()
    override fun get(key: Long) = tiles[key]?.data
    override fun border(key: Long) = tiles[key]?.border
    override fun edit(version: String?, work: (TileShelf.Editor) -> Unit) {
        val t = HashMap(tiles)
        work(object : TileShelf.Editor {
            override fun put(key: Long, border: Boolean, data: ByteArray) { t[key] = Tile(border, data) }
            override fun remove(key: Long) { t.remove(key) }
        })
        save(version ?: this.version, t)
        tiles = t
        if (version != null) this.version = version
    }
    override fun close() {}
}

/** Aggiornare la mappa sul telefono, con la mappa finta di scripts/mappa/prova_pacchi.py: quattro versioni in cinque giorni. */
class MapDataTest {
    private val dir: File = Files.createTempDirectory("mappa").toFile()
    private val published = File("src/test/resources/mappa-prova")
    private val genoa = LL(44.41, 8.93)
    private val bari = LL(41.12, 16.87)
    private val first = "20260101"
    private val last = "20260105"

    @After fun clean() { dir.deleteRecursively() }

    /** La cartella pubblicata il giorno [day]. Conta i byte presi, e può smettere di rispondere dopo [limit]. */
    private inner class Published(private val day: String, var limit: Long = Long.MAX_VALUE, private val missing: Set<String> = emptySet()) : MapSource {
        val asked = ArrayList<String>()
        var bytes = 0L
        override fun open(name: String, from: Long): Pair<Long, InputStream> {
            asked.add(name)
            if (name in missing) throw IOException("mappa: 404 per $name")
            val data = File(published, if (name == MapIndex.NAME) "indice-$day.json" else name).readBytes()
            return from to object : ByteArrayInputStream(data, from.toInt(), data.size) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (bytes >= limit) throw IOException("caduta la rete")
                    return super.read(b, off, minOf(len.toLong(), 700, limit - bytes).toInt()).also { if (it > 0) bytes += it }
                }
            }
        }
    }

    private fun open(room: () -> Long = { Long.MAX_VALUE }) = MapData(dir, room) { FileShelf(it) }

    private fun marks(day: String) = File(published, "impronte.txt").readLines().map { it.split(" ") }.filter { it[0] == day }
        .associate { (_, kind, key, mark) -> PieceId(PieceKind.values().first { it.code == kind.toInt() }, key.toLong()) to java.lang.Long.parseUnsignedLong(mark, 16) }

    /** La mappa in uso è quella del giorno [day]: tutti i pezzi, giusti, e nient'altro. */
    private fun check(data: MapData, day: String) = data.withMap { live ->
        assertEquals(day, live!!.version)
        assertTrue(live.whole)
        val want = marks(day)
        checkRoads(live, day)
        assertEquals(want.filterKeys { it.kind == PieceKind.TILE }.mapKeys { it.key.key }, (live.tiles as FileShelf).keys.associateWith { MapPack.mark(live.tiles.get(it)) })
    }

    private fun checkRoads(live: MapData.Live, day: String) {
        val want = marks(day).filterKeys { it.kind != PieceKind.TILE }.mapKeys { MapData.place(live.roads, it.key).path }
        assertEquals(want, live.roads.walkTopDown().filter { it.isFile }.associate { it.path to MapPack.mark(it) })
    }

    private fun installed(day: String): MapData = open().also { assertTrue(MapUpdate(it, Published(day)).run()); check(it, day) }

    /** Tutto quello che c'è nella cartella serve alla mappa in uso. */
    private fun clean(day: String) {
        val names = dir.list()!!.toSet() - "scaricati"
        assertEquals("$names", 3, names.size)
        assertTrue("$names", names.any { it.startsWith("strade-$day") } && "stato.json" in names && names.any { it.startsWith("riquadri-") })
        assertEquals(0, File(dir, "scaricati").list().orEmpty().size)
    }

    @Test fun laPrimaVoltaScaricaTutto() {
        installed(first).close()
        clean(first)
        open().use { check(it, first) }
    }

    @Test fun unaNotteDopoLAltra() {
        installed(first).use { data ->
            for (day in listOf("20260102", "20260103", last)) {
                val source = Published(day)
                assertTrue(MapUpdate(data, source).run())
                assertEquals(2, source.asked.size)
                check(data, day)
                clean(day)
            }
            val again = Published(last)
            assertFalse(MapUpdate(data, again).run())
            assertEquals(listOf(MapIndex.NAME), again.asked)
        }
    }

    @Test fun dopoGiorniFermiLeDifferenzeSiSommano() {
        installed(first).use { data ->
            // Qui la mappa finta è così piccola che la strada scelta dipende dai pesi: si prova direttamente l'applicazione.
            val index = MapIndex.parse(File(published, "indice-$last.json").readText())
            val days = index.path(first)!!
            assertEquals(3, days.size)
            data.advance(days.map { it to MapPack(File(published, it.name)) }, last, "") {}
            check(data, last)
            clean(last)
        }
    }

    @Test fun dopoPiuDiUnMeseSiScaricaTutto() {
        // Un indice finto con 3, 10 o 40 giorni saltati: conta solo cosa sceglie di chiedere.
        fun chosen(skipped: Int, free: Long = Long.MAX_VALUE): String {
            val day = { n: Int -> java.time.LocalDate.of(2026, 1, 1).plusDays(n.toLong()).toString().replace("-", "") }
            installed(first).close()
            val o = org.json.JSONObject(File(published, "indice-$first.json").readText()).put("versione", day(skipped))
            o.getJSONArray("basi").getJSONObject(0).getJSONArray("zone").getJSONObject(0).put("peso", 2_000_000_000L)
            o.put("giorni", org.json.JSONArray((1..skipped).map { org.json.JSONObject().put("da", day(it - 1)).put("a", day(it)).put("nome", "giorno-$it.bin").put("peso", 12_000_000).put("sha256", "") }))
            val asked = ArrayList<String>()
            open { free }.use { d ->
                try {
                    MapUpdate(d, { name, from -> asked.add(name); if (name == MapIndex.NAME) from to o.toString().byteInputStream() else throw IOException("basta così") }).run()
                    fail()
                } catch (e: IOException) { assertEquals("basta così", e.message) }
                check(d, first)
            }
            dir.deleteRecursively()
            return asked[1]
        }
        assertEquals("giorno-1.bin", chosen(3))
        assertEquals("giorno-1.bin", chosen(10))
        assertEquals("base-$first-comune.bin", chosen(40))
        // La mappa intera non ci sta accanto a quella vecchia: si fanno tutti i passaggi.
        assertEquals("giorno-1.bin", chosen(40, 1_500_000_000))
    }

    @Test fun conUnaDifferenzaCheMancaRiscaricaTutto() {
        // La mappa installata è più vecchia di tutto quello che è ancora pubblicato.
        installed(first).use { data ->
            File(dir, "stato.json").let { it.writeText(it.readText().replace(first, "20250601").replace("strade-20250601", "strade-$first")) }
        }
        open().use { data ->
            assertEquals("20250601", data.version)
            val source = Published(last)
            MapUpdate(data, source).run()
            check(data, last)
            assertTrue(source.asked.any { it.startsWith("base-") })
            clean(last)
        }
    }

    @Test fun conUnPezzoRovinatoRiscaricaTutto() {
        val data = installed(first)
        val road = data.withMap { it!!.roads }.walkTopDown().first { it.name.endsWith(".gph") && it.length() > 100_000 }
        road.writeBytes(road.readBytes().also { it[5000] = (it[5000] + 1).toByte() })
        try {
            MapUpdate(data, Published("20260102")).run()
            fail("doveva accorgersene")
        } catch (e: BadMapFile) {
            // Quella di prima resta in uso.
            assertEquals(first, data.version)
        }
        data.close()
        open().use { again ->
            assertTrue(again.broken)
            MapUpdate(again, Published("20260102")).run()
            check(again, "20260102")
            assertFalse(again.broken)
            clean("20260102")
        }
        open().use { assertFalse(it.broken) }
    }

    @Test fun conUnPezzoRovinatoSiButtaAncheLAggiornamentoAMeta() {
        val data = installed(first)
        // Un aggiornamento fermato a metà ha già copiato dei pezzi.
        val half = File(dir, "strade-20260102.parte").apply { mkdirs() }
        val road = data.withMap { it!!.roads }.walkTopDown().first { it.name.endsWith(".gph") && it.length() > 100_000 }
        road.writeBytes(road.readBytes().also { it[5000]++ })
        try { MapUpdate(data, Published("20260102")).run(); fail() } catch (e: BadMapFile) { }
        assertFalse(half.exists())
        data.close()
    }

    /** Un viaggio ferma la prima installazione quando mancano solo le differenze: la mappa si usa già, e il menu deve dire di quando è. */
    @Test fun fermarsiTraLaMappaInteraELeDifferenze() {
        open().use { data ->
            val source = Published("20260102")
            try { MapUpdate(data, { name, from -> if (name.startsWith("giorno")) throw IOException("caduta la rete") else source.open(name, from) }).run(); fail() } catch (e: IOException) { }
            check(data, first)
            val m = data.withMap { PhoneMapState(true, it!!.whole, it.data) }
            assertEquals("Tutta l'Italia, dati del 1° gennaio" + if (java.time.LocalDate.now().year == 2026) "" else " 2026", m.short)
        }
    }

    @Test fun unFileScaricatoMaleNonRovinaLaMappa() {
        installed(first).use { data ->
            val good = Published("20260102")
            val bad = MapSource { name, from -> good.open(name, from).let { (at, s) -> if (name.startsWith("giorno")) at to s.readBytes().also { it[100]++ }.inputStream() else at to s } }
            try { MapUpdate(data, bad).run(); fail("doveva accorgersene") } catch (e: BadMapFile) { throw e } catch (e: IOException) { }
            assertFalse(data.broken)
            check(data, first)
            MapUpdate(data, good).run()
            check(data, "20260102")
        }
    }

    /** Ferma l'aggiornamento ogni volta un po' più avanti, con il telefono che si spegne: la mappa di prima dev'essere intera, e la volta dopo si finisce. */
    private fun stopEverywhere(from: String?, to: String) {
        var steps = 0
        while (true) {
            dir.deleteRecursively()
            if (from != null) installed(from).close()
            var n = 0
            val data = open()
            val finished = try { MapUpdate(data, Published(to), stopped = { ++n > steps }).run() } catch (e: MapUpdate.Stopped) { false }
            data.close()
            open().use { d ->
                if (from != null || finished) d.withMap { live ->
                    // I riquadri possono essere già quelli nuovi, le strade no.
                    checkRoads(live!!, if (finished) to else from!!)
                    val drawn = live.tiles.version
                    val want = marks(drawn).filterKeys { it.kind == PieceKind.TILE }.mapKeys { it.key.key }
                    assertEquals(want, (live.tiles as FileShelf).keys.associateWith { MapPack.mark(live.tiles.get(it)) })
                }
                assertEquals(!finished, MapUpdate(d, Published(to)).run())
                check(d, to)
            }
            clean(to)
            if (finished) break
            steps++
        }
        assertTrue("fermato solo $steps volte", steps > 5)
    }

    @Test fun fermarsiAOgniPassoDiUnaNotte() = stopEverywhere(first, "20260102")
    @Test fun fermarsiAOgniPassoDellaPrimaVolta() = stopEverywhere(null, last)

    @Test fun fermarsiUnaNotteEFinireLaSeguente() {
        // Tutti i punti in cui ci si può fermare andando al giorno 2, e poi si va dritti al 3.
        var steps = 0
        while (true) {
            dir.deleteRecursively()
            installed(first).close()
            var n = 0
            val finished = open().use { d -> try { MapUpdate(d, Published("20260102"), stopped = { ++n > steps }).run() } catch (e: MapUpdate.Stopped) { false } }
            open().use { d -> MapUpdate(d, Published("20260103")).run(); check(d, "20260103") }
            clean("20260103")
            if (finished) return
            steps++
        }
    }

    @Test fun spentoMentreSiSpostanoIFile() {
        // Tra "la mappa è pronta" e la fine degli spostamenti: si rimette tutto com'era in ognuno di quei momenti.
        for (moved in 0..2) {
            dir.deleteRecursively()
            installed(first).close()
            val state = File(dir, "stato.json")
            val o = org.json.JSONObject(state.readText())
            val arriving = File(dir, "arrivo").apply { mkdirs() }
            File(arriving, "stato.json").writeText(org.json.JSONObject().put("versione", first).put("zone", org.json.JSONArray()).put("pronta", o).toString())
            if (moved < 1) File(dir, o.getString("strade")).renameTo(File(arriving, "strade"))
            if (moved < 2) File(dir, o.getString("riquadri")).renameTo(File(arriving, "riquadri.db"))
            state.delete()
            open().use { check(it, first) }
            clean(first)
        }
        // La cartella nuova delle strade è pronta, ma stato.json dice ancora la vecchia.
        File(dir, "strade-20260102/2").mkdirs()
        open().use {
            check(it, first)
            clean(first)
            MapUpdate(it, Published("20260102")).run()
            check(it, "20260102")
        }
    }

    @Test fun laReteCadeERiprendeDaLi() {
        val whole = Published(first).also { s -> open().use { MapUpdate(it, s).run() } }.bytes
        dir.deleteRecursively()
        var total = 0L
        var tries = 0
        while (true) {
            val source = Published(first, limit = 5_000)
            val done = open().use { d -> try { MapUpdate(d, source).run() } catch (e: BadMapFile) { throw e } catch (e: IOException) { false } }
            total += source.bytes
            tries++
            if (done) break
            assertTrue(tries < 500)
        }
        open().use { check(it, first) }
        assertTrue(tries > 5)
        // In più si riscarica soltanto l'elenco, una volta per tentativo.
        assertEquals(whole + (tries - 1) * File(published, "indice-$first.json").length(), total)
    }

    @Test fun telefonoPieno() {
        installed(first).close()
        var free = 0L
        open { free }.use { data ->
            try { MapUpdate(data, Published("20260102")).run(); fail("doveva fermarsi") } catch (e: MapData.NoRoom) { assertTrue(e.bytes > 0) }
            check(data, first)
            assertFalse(data.broken)
            free = 10_000_000_000
            MapUpdate(data, Published("20260102")).run()
            check(data, "20260102")
        }
        // Senza posto per la mappa intera non si scarica neanche il primo pezzo.
        dir.deleteRecursively()
        val source = Published(first)
        open { 0 }.use { data ->
            try { MapUpdate(data, source).run(); fail("doveva fermarsi") } catch (e: MapData.NoRoom) { }
            assertNull(data.arrivingVersion())
        }
        assertEquals(1, source.asked.size)
    }

    @Test fun mentreSiUsaIFileNonSpariscono() {
        installed(first).use { data ->
            val old = data.withMap { it!!.roads }
            val using = java.util.concurrent.CountDownLatch(1)
            val go = java.util.concurrent.CountDownLatch(1)
            var there = false
            val route = Thread { data.withMap { using.countDown(); go.await(); there = old.exists() } }.apply { start() }
            using.await()
            val update = Thread { MapUpdate(data, Published("20260102")).run() }.apply { start() }
            Thread.sleep(300)
            go.countDown()
            route.join(); update.join()
            assertTrue(there)
            assertFalse(old.exists())
            check(data, "20260102")
        }
    }

    @Test fun intantoSiUsaQuelloCheCE() {
        var n = 0
        val source = Published(first)
        open().use { data ->
            // Si comincia dalla parte comune, poi dalla zona più vicina: con Genova pronta si ferma.
            try { MapUpdate(data, source, near = { genoa }, stopped = { data.arrivedZones().size == 2 && ++n > 0 }).run() } catch (e: MapUpdate.Stopped) { }
            assertEquals(listOf(MapIndex.NAME, "base-$first-comune.bin", "base-$first-88_17.bin"), source.asked)
            assertNull(data.version)
            data.withMap { live ->
                assertFalse(live!!.whole)
                assertTrue(live.covers(genoa))
                assertFalse(live.covers(bari))
                assertEquals(false, live.border(genoa))
                assertNull(live.border(bari))
            }
            MapUpdate(data, source).run()
            data.withMap { live ->
                assertTrue(live!!.covers(genoa) && live.covers(bari))
                // Il confine finto passa sul riquadro di Bari.
                assertEquals(true, live.border(bari))
                assertFalse(live.covers(LL(48.85, 2.35)))
            }
        }
    }

    @Test fun laMappaCominciataSiFinisceAncheSeNeEsceUnaNuova() {
        open().use { data ->
            try { MapUpdate(data, Published(first), stopped = { data.arrivedZones().size == 1 }).run() } catch (e: MapUpdate.Stopped) { }
            val source = Published(last)
            MapUpdate(data, source).run()
            check(data, last)
            assertTrue(source.asked.none { it.startsWith("base-20260103") })
        }
        clean(last)
    }

    @Test fun lElencoNonFaScrivereFuoriDallaCartella() {
        val text = File(published, "indice-$last.json").readText()
        for (name in listOf("../stato.json", "a/b", ".parte", "")) try {
            MapIndex.parse(text.replaceFirst("base-20260101-comune.bin", name))
            fail(name)
        } catch (e: BadMapFile) { }
        assertNotNull(MapIndex.parse(text))
        assertNull(MapIndex.parse(text).path("20251231"))
    }

    @Test fun iPezziStannoDoveLiCercaValhalla() {
        assertEquals("r/2/000/769/894.gph", MapData.place(File("r"), PieceId(PieceKind.ROADS, 769894L shl 3 or 2)).path)
        assertEquals("r/1/048/428.gph", MapData.place(File("r"), PieceId(PieceKind.ROADS, 48428L shl 3 or 1)).path)
        assertEquals("r/0/003/105.gph", MapData.place(File("r"), PieceId(PieceKind.ROADS, 3105L shl 3)).path)
    }
}
