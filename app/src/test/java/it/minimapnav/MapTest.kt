package it.minimapnav

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.tan

class MapTest {

    /** Strade a doppio senso con questi punti. */
    private fun roads(vararg lines: List<LL>) = lines.map { Road(it) }

    @Test
    fun zoomIsSensible() {
        // 250 m su 400 punti di schermo a Milano: zoom da città, circa 16,4.
        assertEquals(16.43, Geo.zoomFor(250.0, 400.0, 45.46), 0.05)
        // Più metri da mostrare = zoom più basso.
        assertTrue(Geo.zoomFor(1000.0, 400.0, 45.46) < Geo.zoomFor(250.0, 400.0, 45.46))
    }

    @Test
    fun zoomFollowsSpeed() {
        assertEquals(110.0, Geo.viewRadiusFor(0f), 0.1)
        assertEquals(170.0, Geo.viewRadiusFor(50 / 3.6f), 0.5)
        assertEquals(650.0, Geo.viewRadiusFor(130 / 3.6f), 0.5)
        assertEquals(650.0, Geo.viewRadiusFor(200 / 3.6f), 0.5)
        var last = 0.0
        for (k in 0..150 step 5) { val r = Geo.viewRadiusFor(k / 3.6f); assertTrue(r >= last); last = r }
    }

    @Test
    fun moveAndBearing() {
        val (la, lo) = Geo.move(45.0, 9.0, 0.0, 1113.2)
        assertEquals(45.01, la, 1e-4)
        assertEquals(9.0, lo, 1e-9)
        assertEquals(PI / 2, Geo.bearing(45.0, 9.0, 45.0, 9.01), 1e-6)
    }

    @Test
    fun stylesAreValidJson() {
        val all = MapStyle.Option.values().toSet()
        val tiltOnly = MapStyle.Option.DEFAULT + MapStyle.Option.TILT
        for (s in RadarStyle.ALL) for (d in MapStyle.Detail.values()) for (opts in listOf(MapStyle.Option.DEFAULT, emptySet(), all, all - MapStyle.Option.TILT, tiltOnly)) {
            val o = JSONObject(MapStyle.build(s, d, opts))
            assertEquals(8, o.getInt("version"))
            val layers = o.getJSONArray("layers")
            val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
            assertTrue(ids.containsAll(listOf("sfondo", "principali", "autostrade", "percorso", MapStyle.NAME_LAYER)))
            assertEquals(MapStyle.Option.NAMES in opts, ids.contains("scritte-vie"))
            val tilt = MapStyle.Option.TILT in opts
            val buildings = MapStyle.Option.BUILDINGS in opts
            assertEquals(buildings && d != MapStyle.Detail.MIN && !tilt, ids.contains("edifici"))
            // Le ombre dei palazzi stanno sotto i palazzi.
            val shadows = ids.filter { it.startsWith("ombre") }
            assertEquals(ids.contains("edifici") && MapStyle.Option.HEIGHTS in opts, shadows.isNotEmpty())
            for (o2 in shadows) assertTrue(ids.indexOf(o2) < ids.indexOf("edifici"))
            // I semafori: quelli fuori dal percorso sotto il velo, quelli sul percorso sopra a tutto tranne le scritte dell'app.
            assertEquals(MapStyle.Option.LIGHTS in opts, ids.contains("semafori") && ids.contains("semafori-percorso"))
            if (MapStyle.Option.LIGHTS in opts && MapStyle.Option.FOCUS in opts) assertTrue(ids.indexOf("semafori") < ids.indexOf(MapStyle.VEIL_LAYER))
            assertEquals("tieni-libero-app", ids.last())
            // Il velo di "Percorso in risalto" copre strade, palazzi e frecce ma non il percorso, e parte trasparente.
            assertEquals(MapStyle.Option.FOCUS in opts, ids.contains(MapStyle.VEIL_LAYER))
            if (MapStyle.Option.FOCUS in opts) {
                assertEquals(ids.indexOf("percorso-bordo"), ids.indexOf(MapStyle.VEIL_LAYER) + 1)
                assertEquals(0, layers.getJSONObject(ids.indexOf(MapStyle.VEIL_LAYER)).getJSONObject("paint").getInt("background-opacity"))
            }
            // Vista inclinata: niente bordi scuri delle strade, percorso con sfumatura.
            assertEquals(!tilt, ids.contains("vie-bordo"))
            if (tilt) assertTrue(layers.getJSONObject(ids.indexOf("percorso")).getJSONObject("paint").has("line-gradient"))
            // Vista inclinata: blocchi in rilievo a qualunque dettaglio, se i palazzi sono accesi; mai nella vista dall'alto.
            assertEquals(tilt && buildings, ids.contains("edifici-3d"))
            if (ids.contains("edifici-3d")) assertTrue(ids.indexOf("edifici-3d") > ids.indexOf("autostrade"))
            assertEquals(MapStyle.Option.ONEWAY in opts && !tilt, ids.contains("sensi-unici"))
            assertTrue(ids.contains("vie"))
            assertEquals(!tilt && MapStyle.Option.MINOR_ROADS in opts, ids.contains("private"))
            // Le sterrate stanno sotto a tutte le strade asfaltate, e sono tratteggiate.
            assertEquals(!tilt && MapStyle.Option.TRACKS in opts, ids.contains("sterrate"))
            if (ids.contains("sterrate")) {
                assertTrue(ids.indexOf("sterrate") < ids.indexOf("stradine-bordo"))
                assertTrue(layers.getJSONObject(ids.indexOf("sterrate")).getJSONObject("paint").has("line-dasharray"))
            }
            // Il bagliore di ogni strada ha il colore di quella strada (nelle stradine era quello delle autostrade).
            fun color(id: String) = layers.getJSONObject(ids.indexOf(id)).getJSONObject("paint").getString("line-color")
            for (id in ids.filter { it.endsWith("-alone") && it != "percorso-alone" }) assertEquals("${s.name} $id", color(id.removeSuffix("-alone")), color(id))
            // Le stradine dove si abita non spariscono mai, nemmeno con "Minimo".
            assertEquals(!tilt, ids.contains("stradine"))
            // "Verde" spento toglie prati e parchi; acqua e strade restano a ogni dettaglio.
            val green = MapStyle.Option.GREEN in opts && (d != MapStyle.Detail.MIN || tilt)
            assertEquals(green, ids.contains("verde"))
            assertEquals(green, ids.contains("parchi"))
            assertTrue(ids.contains("acqua"))
            assertTrue(ids.contains("principali"))
            assertEquals(MapStyle.Option.BRIDGES in opts, ids.contains("vie-ponte"))
            assertEquals(MapStyle.Option.SHIELDS in opts, ids.contains("cartelli"))
            assertEquals(MapStyle.Option.FUEL in opts, ids.contains("poi-fuel"))
            if (ids.contains("poi-fuel")) assertTrue(layers.getJSONObject(ids.indexOf("poi-fuel")).getJSONArray("filter").toString().contains("charging_station"))
            // Le scritte hanno bisogno dei caratteri (glyphs).
            assertEquals(MapStyle.needsGlyphs(opts), o.has("glyphs"))
            // Il percorso resta sotto icone e scritte, ma sopra le strade.
            assertTrue(ids.indexOf("percorso") > ids.indexOf("autostrade"))
            assertEquals(ids.size, ids.toSet().size)
        }
    }

    @Test
    fun turnArrowIsReadableOnEveryRouteColor() {
        val white = 0xFFFFFFFF.toInt()
        assertEquals(listOf("Neon", "Nebbia"), RadarStyle.ALL.filter { MapStyle.inkOn(it.route) != white }.map { it.name })
    }

    /** I nomi non devono poter passare tra un'icona e l'altra lungo il bordo della mappa rotonda. */
    @Test
    fun theBorderOfTheRoundMapHasNoGaps() {
        val at = MapStyle.borderOffsets(0f, -75f, 192f)
        for ((a, b) in at.zip(at.drop(1) + at.first())) {
            assertTrue(Math.hypot((a.first - b.first).toDouble(), (a.second - b.second).toDouble()) <= MapStyle.EMPTY_DP)
            assertTrue(Math.hypot(a.first.toDouble(), a.second + 75.0) > 192)
        }
    }

    @Test
    fun optionsSavedByOlderVersionsKeepNewOnesAtTheirDefault() {
        val o = MapStyle.Option.values().associateBy { it.name }
        fun set(vararg n: String) = n.map { o.getValue(it) }.toSet()
        assertEquals(MapStyle.Option.DEFAULT, MapStyle.Option.load(null, null))
        // Salvate dalla 0.3, che non conosceva i palazzi: dopo l'aggiornamento restano accesi.
        assertEquals(set("GREEN", "MINOR_ROADS", "BUILDINGS", "HEIGHTS", "LIGHTS", "ONEWAY", "NAMES"), MapStyle.Option.load("ONEWAY,NAMES", null))
        assertEquals(set("GREEN", "MINOR_ROADS", "BUILDINGS", "HEIGHTS", "LIGHTS"), MapStyle.Option.load("", null))
        // Salvate da questa versione: se li ho spenti restano spenti.
        val known = MapStyle.Option.names(MapStyle.Option.values().toList())
        assertEquals(set("ONEWAY"), MapStyle.Option.load("ONEWAY", known))
        assertEquals(emptySet<MapStyle.Option>(), MapStyle.Option.load("", known))
        // La vista inclinata bocciata non si può scegliere, e chi l'aveva accesa si ritrova la mappa dall'alto.
        assertTrue(MapStyle.Option.TILT !in MapStyle.Option.MENU)
        assertTrue(MapStyle.Option.TILT !in MapStyle.Option.load("TILT,NAMES", null))
        // L'altezza accende anche i palazzi, e senza palazzi si spegne.
        assertEquals(set("BUILDINGS", "HEIGHTS"), MapStyle.Option.toggle(emptySet(), o.getValue("HEIGHTS")))
        assertEquals(emptySet<MapStyle.Option>(), MapStyle.Option.toggle(set("BUILDINGS", "HEIGHTS"), o.getValue("BUILDINGS")))
        assertEquals(set("BUILDINGS"), MapStyle.Option.toggle(set("BUILDINGS", "HEIGHTS"), o.getValue("HEIGHTS")))
    }

    @Test
    fun tallerBuildingsStandOutMoreAndNeverLookLikeRoads() {
        for (s in RadarStyle.ALL) {
            val steps = MapStyle.HEIGHT_STEPS.map { MapStyle.light(MapStyle.buildingColor(s, it)) }
            val away = if (MapStyle.light(s.building) > MapStyle.light(s.land)) 1 else -1
            for ((a, b) in steps.zipWithNext()) assertTrue("${s.name}: $steps", (b - a) * away > 0.002f)
            // Il palazzo più alto resta ben distinto dalle vie.
            val gap = kotlin.math.abs(MapStyle.light(s.street) - steps.last())
            assertTrue("${s.name}: $gap", gap > 0.03f)
            println("${s.name}: velo ${MapStyle.veil(s)}, palazzi $steps, vie ${MapStyle.light(s.street)}")
        }
    }

    @Test
    fun buildingsOfUnknownHeightKeepTheirNormalColor() {
        for (s in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(s, MapStyle.Detail.MED, setOf(MapStyle.Option.BUILDINGS, MapStyle.Option.HEIGHTS)))
                .getJSONArray("layers")
            val color = (0 until layers.length()).map { layers.getJSONObject(it) }.first { it.getString("id") == "edifici" }
                .getJSONObject("paint").getJSONArray("fill-color")
            assertEquals("case", color.getString(0))
            // Altezza assente, oppure i 5 metri che nei dati vogliono dire "non si sa".
            assertEquals("""["any",["!",["has","render_height"]],["==",["get","render_height"],5]]""", color.getJSONArray(1).toString())
            assertEquals(MapStyle.hex(s.building), color.getString(2))
            assertEquals("interpolate", color.getJSONArray(3).getString(0))
        }
    }

    private fun get(url: String): Pair<Int, ByteArray> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "MinimapNavigator/0.1 (Android hobby navigation app; CI test)")
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        val code = c.responseCode
        val body = if (code == 200) c.inputStream.use { it.readBytes() } else ByteArray(0)
        c.disconnect()
        return Pair(code, body)
    }

    /**
     * Prova vera in rete: legge la descrizione dei dati di OpenFreeMap, controlla che esistano
     * tutti i livelli usati dal nostro stile, e scarica la tile con le strade attorno al Duomo di Milano.
     */
    @Test
    fun guidanceFindsTheNextTurn() {
        // 200 m verso nord, poi a destra (est) per 150 m: svolta a destra a circa 200 m.
        val (aLat, aLon) = 45.47 to 9.20
        val (bLat, bLon) = Geo.move(aLat, aLon, 0.0, 200.0)
        val (cLat, cLon) = Geo.move(bLat, bLon, PI / 2, 150.0)
        val route = listOf(LL(aLat, aLon), LL(bLat, bLon), LL(cLat, cLon))
        val m = Guidance.next(route)!!
        assertEquals(Turn.RIGHT, m.turn)
        assertEquals(200.0, m.distanceM, 3.0)
        // A sinistra se si gira dall'altra parte.
        val (dLat, dLon) = Geo.move(bLat, bLon, -PI / 2, 150.0)
        assertEquals(Turn.LEFT, Guidance.next(listOf(LL(aLat, aLon), LL(bLat, bLon), LL(dLat, dLon)))!!.turn)
        // Dritto fino in fondo: l'indicazione è l'arrivo.
        val straight = listOf(LL(aLat, aLon), LL(bLat, bLon))
        assertEquals(Turn.ARRIVE, Guidance.next(straight)!!.turn)
        // Una curva morbida (3 gradi ogni 10 m) non è una svolta.
        val curve = ArrayList<LL>()
        var p = LL(aLat, aLon)
        var h = 0.0
        for (i in 0 until 40) {
            curve.add(p)
            val (la, lo) = Geo.move(p.lat, p.lon, h, 10.0)
            p = LL(la, lo)
            h += Math.toRadians(3.0)
        }
        assertEquals(Turn.ARRIVE, Guidance.next(curve)!!.turn)
        assertEquals("350 m", Guidance.distanceLabel(372.0))
        assertEquals("1,2 km", Guidance.distanceLabel(1240.0))
        // Al valore più vicino, non per difetto.
        assertEquals("150 m", Guidance.distanceLabel(149.0))
        assertEquals("100 m", Guidance.distanceLabel(96.0))
        assertEquals("1,0 km", Guidance.distanceLabel(980.0))
        assertEquals("10,0 km", Guidance.distanceLabel(9_960.0))
        assertEquals("Ora", Guidance.turnLabel(19.0))
        assertEquals("20 m", Guidance.turnLabel(21.0))
        assertEquals("8 min", Guidance.timeLabel(421.0))
        assertEquals("1 h", Guidance.timeLabel(3_600.0))
        assertEquals("1 h 05 min", Guidance.timeLabel(3_890.0))
    }

    @Test
    fun guidanceAnnouncesTheSecondTurnAndItsStreet() {
        // Come nelle schermate: 100 m a nord, 40 m a sinistra (via Corta), poi a destra (corso Lungo).
        val a = LL(45.47, 9.20)
        val b = Geo.move(a.lat, a.lon, 0.0, 100.0).let { LL(it.first, it.second) }
        val c = Geo.move(b.lat, b.lon, -PI / 2, 40.0).let { LL(it.first, it.second) }
        val d = Geo.move(c.lat, c.lon, 0.0, 300.0).let { LL(it.first, it.second) }
        val route = listOf(a, b, c, d)
        val first = Guidance.next(route)!!
        val second = Guidance.after(route, first)!!
        assertEquals(Turn.LEFT, first.turn)
        assertEquals(Turn.RIGHT, second.turn)
        assertEquals(40.0, second.distanceM - first.distanceM, 3.0)
        val south = Geo.move(c.lat, c.lon, PI, 200.0).let { LL(it.first, it.second) }
        val lines = listOf(NamedLine("Corso Lungo", listOf(south, c, d)), NamedLine("Via Corta", listOf(c, b)))
        val (p, dir) = DemoRoute.at(route, first.distanceM + 20)
        assertEquals("Via Corta", Guidance.streetAlong(lines, p, dir))
        // Vicino all'angolo la via che attraversa è a 2 m, ma non è parallela: non conta.
        val (q, dirQ) = DemoRoute.at(route, first.distanceM + 38)
        assertEquals("Via Corta", Guidance.streetAlong(lines, q, dirQ))
        assertEquals("", Guidance.streetAlong(emptyList(), p, dir))
    }

    @Test
    fun cutStopsAtTheGivenDistance() {
        val (bLat, bLon) = Geo.move(45.47, 9.20, 0.0, 200.0)
        val cut = DemoRoute.cut(listOf(LL(45.47, 9.20), LL(bLat, bLon)), 120.0)
        assertEquals(120.0, DemoRoute.length(cut), 0.5)
    }

    @Test
    fun tiltedRoadsAreWideInMeters() {
        // Nella vista inclinata le strade hanno una larghezza in metri: a ogni zoom in più raddoppiano.
        val w = MapStyle.metersWide(16.0, 1.5f)
        val at16 = w.getDouble(8)
        val at18 = w.getDouble(10)
        assertEquals(at16 * 4, at18, 0.01)
        assertTrue("strada troppo sottile da vicino: $at16", at16 > 16)
        assertTrue(w.getDouble(4) >= 1.5)
    }

    @Test
    fun liveOpenFreeMap() {
        val (code, body) = get(MapStyle.SOURCE_URL)
        assertEquals("TileJSON", 200, code)
        val tj = JSONObject(String(body))
        val vl = tj.getJSONArray("vector_layers")
        val available = (0 until vl.length()).map { vl.getJSONObject(it).getString("id") }.toSet()
        println("Livelli disponibili: $available")
        val style = JSONObject(MapStyle.build(RadarStyle.ALL[0], MapStyle.Detail.MED, MapStyle.Option.values().toSet()))
            .getJSONArray("layers")
        // I campi usati dalle opzioni devono esistere nei dati.
        val fields = (0 until vl.length()).associate {
            val o = vl.getJSONObject(it)
            o.getString("id") to o.getJSONObject("fields").keys().asSequence().toSet()
        }
        println("Campi: $fields")
        assertTrue(fields["transportation"]!!.containsAll(listOf("class", "oneway", "brunnel", "ramp")))
        assertTrue(fields["building"]!!.contains("render_height"))
        assertTrue(fields["transportation_name"]!!.containsAll(listOf("name", "ref", "class")))
        assertTrue(fields["building"]!!.containsAll(listOf("render_height", "render_min_height")))
        assertTrue(fields["poi"]!!.contains("class"))
        for (i in 0 until style.length()) {
            val l = style.getJSONObject(i)
            if (l.has("source-layer")) {
                assertTrue("manca il livello " + l.getString("source-layer"), l.getString("source-layer") in available)
            }
        }

        val z = 14
        val lat = 45.4642
        val lon = 9.1900
        val n = 1 shl z
        val x = floor((lon + 180) / 360 * n).toInt()
        val y = floor((1 - ln(tan(Math.toRadians(lat)) + 1 / cos(Math.toRadians(lat))) / PI) / 2 * n).toInt()
        val url = tj.getJSONArray("tiles").getString(0)
            .replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
        val (tc, tile) = get(url)
        println("Tile $url: HTTP $tc, ${tile.size} byte")
        assertEquals("tile", 200, tc)
        assertTrue("tile vuota", tile.size > 5000)
        val read = RoadTile.read(tile, x, y)
        println("Riquadro letto: ${read.roads.size} strade, ${read.names.size} nomi, ${read.parkings.size} parcheggi")
        assertTrue("strade nel riquadro: ${read.roads.size}", read.roads.size > 200)
        assertTrue("nomi delle vie nel riquadro", read.names.size > 50)
        assertTrue("un punto fuori dal riquadro", read.roads.all { r -> r.points.all { Geo.distance(it.lat, it.lon, lat, lon) < 3000 } })

        // Semafori: ci sono nei dati della mappa? (solo per saperlo, la prova non fallisce)
        val text = String(tile, Charsets.ISO_8859_1)
        for (word in listOf("traffic_signals", "crossing", "stop", "highway", "level_crossing")) {
            println("SEMAFORI-CHECK '$word': " + Regex(Regex.escape(word)).findAll(text).count())
        }

        // Caratteri per i nomi delle vie (dettaglio massimo).
        val glyphs = JSONObject(MapStyle.build(RadarStyle.ALL[0], MapStyle.Detail.MED, setOf(MapStyle.Option.NAMES))).getString("glyphs")
            .replace("{fontstack}", "Noto%20Sans%20Regular").replace("{range}", "0-255")
        val (gc, g) = get(glyphs)
        println("Caratteri $glyphs: HTTP $gc, ${g.size} byte")
        assertEquals("caratteri", 200, gc)
    }

    @Test
    fun demoRouteFollowsStraightestRoad() {
        // Una strada verso est, che a un incrocio prosegue dritta (est) o gira a nord.
        val east1 = listOf(LL(45.0, 9.000), LL(45.0, 9.005))
        val east2 = listOf(LL(45.0, 9.005), LL(45.0, 9.010))
        val north = listOf(LL(45.0, 9.005), LL(45.005, 9.005))
        val path = DemoRoute.build(roads(east1, north, east2), LL(45.0, 9.0), Math.PI / 2)
        assertEquals(9.010, path.last().lon, 1e-9)
        assertEquals(45.0, path.last().lat, 1e-9)
        assertEquals(789.0, DemoRoute.length(path), 5.0)
        // A metà strada la direzione è verso est.
        val (p, h) = DemoRoute.at(path, 100.0)
        assertEquals(PI / 2, h, 1e-3)
        assertTrue(p.lon > 9.0)
    }

    @Test
    fun remainingRouteDropsTheDonepart() {
        val path = listOf(LL(45.0, 9.000), LL(45.0, 9.005), LL(45.005, 9.005))
        val rest = DemoRoute.remaining(path, 100.0)
        assertEquals(3, rest.size)
        assertEquals(DemoRoute.length(path) - 100.0, DemoRoute.length(rest), 0.5)
        assertEquals(2, DemoRoute.remaining(path, 500.0).size)
        assertTrue(DemoRoute.remaining(path, 5000.0).isEmpty())
    }

    @Test
    fun extendNeverTurnsBack() {
        // Strada fatta verso est, finisce a 9.005. Lì c'è la stessa strada (vicolo cieco) e una che torna indietro.
        val done = listOf(LL(45.0, 9.000), LL(45.0, 9.005))
        val back = listOf(LL(45.0, 9.005), LL(45.0005, 9.002))
        assertTrue(DemoRoute.extend(roads(done, back), done, 1500.0).isEmpty())
        // Con anche una strada che gira a nord, si allunga su quella.
        val north = listOf(LL(45.0, 9.005), LL(45.004, 9.005))
        val more = DemoRoute.extend(roads(done, back, north), done, 1500.0)
        assertTrue(more.isNotEmpty())
        assertEquals(45.004, more.last().lat, 1e-9)
        // La fine di una strada spezzata (bordo di tile): prosegue dritta sul pezzo dopo.
        val next = listOf(LL(45.0, 9.005), LL(45.0, 9.010))
        val straight = DemoRoute.extend(roads(done, back, north, next), done, 1500.0)
        assertEquals(9.010, straight.last().lon, 1e-9)
        assertEquals(45.0, straight.last().lat, 1e-9)
        // Bordo di tile: il pezzo dopo si sovrappone (parte da 9.004) e non ha un vertice proprio dove finisco.
        val overlap = listOf(LL(45.0, 9.004), LL(45.0, 9.012))
        val joined = DemoRoute.extend(roads(done, overlap), done, 1500.0)
        assertEquals(9.012, joined.last().lon, 1e-9)
        assertEquals(DemoRoute.length(listOf(LL(45.0, 9.005), LL(45.0, 9.012))), DemoRoute.length(listOf(done.last()) + joined), 1.0)
    }

    @Test
    fun demoRouteDoesNotCircleTheBlock() {
        // Verso est per 400 m, poi solo una svolta a nord e subito dopo una a ovest: farebbe il giro dell'isolato.
        val east = listOf(LL(45.0, 9.000), LL(45.0, 9.005))
        val north = listOf(LL(45.0, 9.005), LL(45.0008, 9.005))
        val west = listOf(LL(45.0008, 9.005), LL(45.0008, 9.000))
        val path = DemoRoute.build(roads(east, north, west), LL(45.0, 9.0), Math.PI / 2)
        assertEquals(45.0008, path.last().lat, 1e-9)
        assertEquals(9.005, path.last().lon, 1e-9)
    }

    @Test
    fun shortRouteDoesNotTurnBackEither() {
        // Come nelle schermate: 94 m a nord, svolta a est per 50 m, poi una T: a sud no (tornerebbe indietro).
        val north = listOf(LL(45.0, 9.0), LL(45.00085, 9.0))
        val east = listOf(LL(45.00085, 9.0), LL(45.00085, 9.00064))
        val south = listOf(LL(45.00085, 9.00064), LL(45.0, 9.00064))
        for (lines in listOf(listOf(north, east, south), listOf(south, east, north), listOf(east, south, north))) {
            val path = DemoRoute.build(lines.map { Road(it) }, LL(45.0, 9.0), 0.0)
            assertTrue("torna a sud", path.last().lat > 45.0005)
        }
    }

    @Test
    fun demoRouteNeverMakesHairpins() {
        // Dopo la strada verso est c'è solo una strada che torna indietro quasi parallela: niente inversione.
        val east = listOf(LL(45.0, 9.000), LL(45.0, 9.005))
        val back = listOf(LL(45.0, 9.005), LL(45.0005, 9.002))
        val path = DemoRoute.build(roads(east, back), LL(45.0, 9.0), Math.PI / 2)
        assertEquals(9.005, path.last().lon, 1e-9)
        assertEquals(45.0, path.last().lat, 1e-9)
    }

    @Test
    fun demoRouteRespectsOneWayStreets() {
        // Verso est; all'incrocio la strada dritta è a senso unico contrario, quella a nord è libera.
        val east = listOf(LL(45.0, 9.000), LL(45.0, 9.005))
        val straight = listOf(LL(45.0, 9.005), LL(45.0, 9.010))
        val north = listOf(LL(45.0, 9.005), LL(45.004, 9.005))
        fun end(oneway: Int) = DemoRoute.build(listOf(Road(east), Road(straight, oneway), Road(north)), LL(45.0, 9.0), PI / 2).last()
        assertEquals(9.010, end(0).lon, 1e-9)
        assertEquals(9.010, end(1).lon, 1e-9)
        // Contromano: gira a nord.
        assertEquals(45.004, end(-1).lat, 1e-9)
        // Lo stesso quando il viaggio si allunga.
        val more = DemoRoute.extend(listOf(Road(straight, -1), Road(north)), east, 1500.0)
        assertEquals(45.004, more.last().lat, 1e-9)
        // Anche alla partenza: verso est sarebbe contromano, quindi si parte verso ovest.
        val start = DemoRoute.build(listOf(Road(listOf(LL(45.0, 9.0), LL(45.0, 9.002), LL(45.0, 9.004)), -1)), LL(45.0, 9.002), PI / 2)
        assertEquals(9.0, start.last().lon, 1e-9)
    }

    @Test
    fun turnsNearAProvisionalEndAreNotAnnounced() {
        // 300 m dritti e poi l'inizio di una curva: finché la linea finisce lì, non si sa ancora che svolta è.
        val a = LL(45.5, 9.22)
        val b = Geo.move(a.lat, a.lon, 0.0, 300.0).let { LL(it.first, it.second) }
        val c = Geo.move(b.lat, b.lon, PI / 2, 12.0).let { LL(it.first, it.second) }
        val open = listOf(a, b, c)
        assertEquals(Turn.RIGHT, Guidance.next(open)!!.turn)
        assertEquals(Turn.ARRIVE, Guidance.next(open, openEnd = true)!!.turn)
        // Allungata, la curva si misura per intero, e l'indicazione è la stessa che darebbe la linea finita.
        val d = Geo.move(c.lat, c.lon, -Math.toRadians(45.0), 200.0).let { LL(it.first, it.second) }
        val longer = Guidance.next(listOf(a, b, c, d), openEnd = true)!!
        assertTrue(longer.turn != Turn.ARRIVE)
        assertEquals(Guidance.next(listOf(a, b, c, d))!!, longer)
    }

    /** Le frecce delle indicazioni sono una famiglia: centrate, alte uguali, stesso gambo, senza spigoli, sinistra e destra allo specchio. */
    @Test
    fun arrowsAreOneFamily() {
        val round = (-180..180 step 15).map { Arrows.of(Turn.ROUNDABOUT, it.toDouble(), listOf(90.0, 0.0, -90.0)) }
        for (a in Turn.values().filter { it != Turn.ARRIVE && it != Turn.ROUNDABOUT }.map { Arrows.of(it) } + round) {
            val b = Arrows.bounds(a)
            assertEquals(0.0, b[0] + b[2], 1e-9)
            assertEquals(0.0, b[1] + b[3], 1e-9)
            assertTrue("esce dal quadrato", b[2] <= 0.501 && b[3] <= 0.501)
            assertTrue("troppo piccola", maxOf(b[2], b[3]) > 0.42)
            val stem = a.single { !it.faint && it.width > 0 }
            assertEquals(4 / 29.0, stem.width, 1e-9)
            val dirs = stem.points.zipWithNext().filter { (p, q) -> Math.hypot(p.first - q.first, p.second - q.second) > 1e-6 }
                .map { (p, q) -> Math.atan2(q.second - p.second, q.first - p.first) }
            for ((p, q) in dirs.zipWithNext()) assertTrue("spigolo", Math.abs(Math.toDegrees(Geo.angleDiff(p, q))) < 32)
        }
        for ((l, r) in listOf(Turn.SLIGHT_LEFT to Turn.SLIGHT_RIGHT, Turn.LEFT to Turn.RIGHT, Turn.SHARP_LEFT to Turn.SHARP_RIGHT,
            Turn.UTURN_LEFT to Turn.UTURN_RIGHT, Turn.FORK_LEFT to Turn.FORK_RIGHT, Turn.EXIT_LEFT to Turn.EXIT_RIGHT))
            for ((p, q) in Arrows.of(l).zip(Arrows.of(r))) for ((u, v) in p.points.zip(q.points)) {
                assertEquals(u.first, -v.first, 1e-9)
                assertEquals(u.second, v.second, 1e-9)
            }
    }

    @Test
    fun demoSpeedFitsTheRoad() {
        assertEquals(50.0, DemoRoute.speedLimitKmh("primary"), 0.0)
        assertEquals(50.0, DemoRoute.speedLimitKmh(""), 0.0)
        assertTrue(DemoRoute.speedLimitKmh("motorway") <= 130.0)
    }

    @Test
    fun demoRouteAvoidsDeadEndsWhenItCan() {
        // Dritto c'è un vicolo cieco di 80 m; a metà strada si può girare a nord su una via lunga.
        // La strada verso est è una linea sola: senza dividerla all'incrocio la svolta non si vedrebbe.
        val east = listOf(LL(45.0, 9.000), LL(45.0, 9.002), LL(45.0, 9.003))
        val north = listOf(LL(45.0, 9.002), LL(45.006, 9.002))
        val path = DemoRoute.build(roads(east, north), LL(45.0, 9.0), PI / 2)
        assertEquals(45.006, path.last().lat, 1e-9)
        assertEquals(9.002, path.last().lon, 1e-9)
        // Se la strada dritta è abbastanza lunga resta la preferita.
        val longEast = listOf(LL(45.0, 9.000), LL(45.0, 9.002), LL(45.0, 9.010))
        assertEquals(9.010, DemoRoute.build(roads(longEast, north), LL(45.0, 9.0), PI / 2).last().lon, 1e-9)
    }

    /** Strade vere di Milano, divise per riquadro di mappa come le tiene in memoria il telefono. */
    private val milano: List<Pair<String, Road>> by lazy {
        val raw = javaClass.getResourceAsStream("/strade-milano.txt.gz")!!
        java.util.zip.GZIPInputStream(raw).bufferedReader().readLines().filter { !it.startsWith("#") }.map { line ->
            val (tile, _, oneway, points) = line.split(" ")
            tile to Road(points.split(";").map { p -> p.split(",").let { LL(it[0].toDouble(), it[1].toDouble()) } }, oneway.toInt())
        }
    }

    /** Le strade nei riquadri che toccano i 200 m intorno a [c]. */
    private fun loadedAround(c: LL): List<Road> {
        val tiles = HashSet<String>()
        for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) {
            val lat = Math.toRadians(c.lat + sy * 0.0018)
            val x = (c.lon + sx * 0.0026 + 180) / 360 * 16384
            val y = (1 - Math.log(Math.tan(lat) + 1 / Math.cos(lat)) / PI) / 2 * 16384
            tiles.add("${x.toInt()}-${y.toInt()}")
        }
        return milano.filter { it.first in tiles }.map { it.second }
    }

    /** true se da [a] a [b] si va contromano: c'è una strada lì sotto, ma nessuna che ammetta quel verso. */
    private fun wrongWay(a: LL, b: LL): Boolean {
        val mid = LL((a.lat + b.lat) / 2, (a.lon + b.lon) / 2)
        val dir = Geo.bearing(a.lat, a.lon, b.lat, b.lon)
        var wrong = false
        for ((_, r) in milano) for ((s, t) in r.points.zipWithNext()) {
            if (DemoRoute.project(mid, s, t).second > 1.0) continue
            val diff = Math.abs(Geo.angleDiff(Geo.bearing(s.lat, s.lon, t.lat, t.lon), dir))
            val allowed = if (diff < 0.35) r.forward else if (diff > PI - 0.35) r.backward else continue
            if (allowed) return false
            wrong = true
        }
        return wrong
    }

    @Test
    fun demoTripWorksOnRealMilanStreets() {
        // I due punti di partenza delle prove sull'emulatore: il viaggio non deve mai restare senza strada,
        // a meno che non arrivi al bordo dei dati di prova (sul telefono lì si caricano altri riquadri).
        val lats = milano.flatMap { it.second.points }.map { it.lat }
        val lons = milano.flatMap { it.second.points }.map { it.lon }
        fun atEdge(p: LL) = p.lat < lats.min() + 0.001 || p.lat > lats.max() - 0.001 ||
            p.lon < lons.min() + 0.001 || p.lon > lons.max() - 0.001
        for (start in listOf(LL(45.4765, 9.2080), LL(45.4779, 9.2094))) for (heading in listOf(0.0, 0.6, PI)) {
            val path = ArrayList(DemoRoute.build(loadedAround(start), start, heading))
            var done = 0.0
            while (done < 5000 && !atEdge(path.last())) {
                done += 50
                if (DemoRoute.length(path) - done > 450) continue
                path.addAll(DemoRoute.extend(loadedAround(DemoRoute.at(path, done).first), path, 1500.0))
                assertTrue("fermo a ${DemoRoute.length(path)} m", DemoRoute.length(path) > done)
            }
            assertTrue(DemoRoute.length(path) > 2000)
            for ((a, b) in path.zipWithNext()) if (Geo.distance(a.lat, a.lon, b.lat, b.lon) > 8) {
                assertTrue("contromano tra $a e $b", !wrongWay(a, b))
            }
        }
    }

    @Test
    fun oneArrowPerBlockEvenWhenDataSplitsIt() {
        // Un isolato di 80 m diviso in due pezzi nei dati, tra due vie a doppio senso: una sola freccia, a metà.
        fun p(x: Double, y: Double) = Geo.move(45.0, 9.0, PI / 2, x).let { Geo.move(it.first, it.second, 0.0, y) }.let { LL(it.first, it.second) }
        val side = listOf(0.0, 80.0).map { x -> Road(listOf(p(x, -60.0), p(x, 0.0), p(x, 60.0))) }
        val pieces = listOf(Road(listOf(p(0.0, 0.0), p(35.0, 0.0)), 1), Road(listOf(p(80.0, 0.0), p(35.0, 0.0)), -1))
        val a = OneWayArrows.place(side + pieces)
        assertEquals(1, a.size)
        assertEquals(0.0, Geo.distance(a[0].at.lat, a[0].at.lon, p(40.0, 0.0).lat, p(40.0, 0.0).lon), 1.0)
        assertEquals(PI / 2, a[0].bearing, 0.01)
        // Pezzi sovrapposti, come al bordo di due riquadri di mappa: ancora una sola.
        val overlap = listOf(Road(listOf(p(0.0, 0.0), p(50.0, 0.0)), 1), Road(listOf(p(30.0, 0.0), p(80.0, 0.0)), 1))
        assertEquals(1, OneWayArrows.place(side + overlap).size)
        // Le due carreggiate affiancate di una strada si leggono da sole; un isolato lungo ha più frecce.
        val twin = listOf(Road(listOf(p(0.0, 0.0), p(80.0, 0.0)), 1), Road(listOf(p(80.0, 9.0), p(0.0, 9.0)), 1))
        assertEquals(0, OneWayArrows.place(side + twin).size)
        assertEquals(3, OneWayArrows.place(listOf(Road(listOf(p(0.0, 0.0), p(750.0, 0.0)), 1))).size)
    }

    @Test
    fun arrowsOnRealMilanStreetsAreNeverCrowded() {
        val a = OneWayArrows.place(milano.map { it.second })
        assertTrue("solo ${a.size} frecce", a.size > 1000)
        for (i in a.indices) for (j in 0 until i)
            assertTrue(Geo.distance(a[i].at.lat, a[i].at.lon, a[j].at.lat, a[j].at.lon) >= 25)
        // Ogni freccia sta su una strada e punta nel verso permesso.
        for (x in a.filterIndexed { i, _ -> i % 20 == 0 }) {
            val b = Geo.move(x.at.lat, x.at.lon, x.bearing, 1.0)
            assertTrue("contromano in ${x.at}", !wrongWay(x.at, LL(b.first, b.second)))
        }
    }

    @Test
    fun arrowShapePointsForwardAndKeepsItsSizeOnScreen() {
        val a = OneWayArrow(LL(45.48, 9.2), 0.0, 100.0) // verso nord
        for (zoom in listOf(16.0, 17.0)) {
            val scale = Geo.metersPerDp(zoom, 45.48)
            val o = OneWayArrows.outline(a, scale)!!
            assertEquals(o.first(), o.last())
            val tip = o.maxByOrNull { it.lat }!!
            assertEquals("la punta sta in mezzo", 9.2, tip.lon, 1e-9)
            val long = (tip.lat - o.minOf { it.lat }) * 111_320.0 / scale
            assertEquals(14.0, long, 0.1)
        }
        assertEquals("isolato corto visto da lontano: niente freccia", null, OneWayArrows.outline(a, 2.5))
    }

    /** Vicino a una scritta la freccia si spegne poco a poco, e sotto la scritta non c'è: mai tagliata a metà, mai sparita di colpo. */
    @Test
    fun arrowsFadeOutNearLabels() {
        val car = LL(45.48, 9.2)
        val box = listOf(floatArrayOf(-50f, -120f, 50f, -80f)) // riquadro davanti all'auto, da 80 a 120 dp
        fun seen(ahead: Double, heading: Double, dir: Double = heading): Double {
            val at = Geo.move(car.lat, car.lon, heading, ahead).let { LL(it.first, it.second) }
            return OneWayArrows.visibility(OneWayArrow(at, dir, 100.0), car, heading, 1.0, box)
        }
        for (heading in listOf(0.0, 1.0, 2.5, -2.0)) {
            assertEquals(1.0, seen(40.0, heading), 0.0)
            assertEquals("sotto il riquadro", 0.0, seen(100.0, heading), 0.0)
            assertEquals("la punta tocca il riquadro", 0.0, seen(74.0, heading), 0.0)
            assertEquals("oltre il riquadro", 1.0, seen(160.0, heading), 0.0)
            val way = (40..100).map { seen(it.toDouble(), heading) }
            assertTrue("si spegne e basta", way.zipWithNext().all { (a, b) -> b <= a })
            assertTrue("a poco a poco", way.zipWithNext().all { (a, b) -> a - b < 0.21 })
        }
        assertEquals("di traverso serve meno spazio", 1.0, seen(63.0, 0.0, Math.PI / 2), 0.0)
        val far = listOf(100.0, 300.0, 900.0).map { d -> OneWayArrow(Geo.move(car.lat, car.lon, 1.0, d).let { LL(it.first, it.second) }, 0.0, 100.0) }
        assertEquals("alla mappa solo quelle vicine", far.take(2), OneWayArrows.near(far, car, 400.0))
        assertEquals("senza scritte si vedono tutte", 1.0, OneWayArrows.visibility(OneWayArrow(car, 0.0, 100.0), car, 0.0, 1.0, emptyList()), 0.0)
    }

    /** Una freccia che sfiora una scritta si spegne una volta e torna solo dopo due secondi lontano: non lampeggia. */
    @Test
    fun arrowsDoNotBlinkNearLabels() {
        val a = listOf(LL(45.48, 9.2))
        val fade = LabelFade(2.0)
        fun run(target: Double, frames: Int) = (1..frames).map { fade.step(a, listOf(target), 1 / 30.0)[0] }
        assertEquals("all'inizio è già come deve essere", 1.0, run(1.0, 1)[0], 0.0)
        val off = run(0.0, 10)
        assertTrue("si spegne in pochi fotogrammi, non in uno", off[0] in 0.5..0.9 && off.last() == 0.0)
        assertTrue("sfiora la scritta: resta spenta", (1..10).flatMap { run(1.0, 10) + run(0.5, 3) }.all { it == 0.0 })
        val on = run(1.0, 90)
        assertEquals("prima di due secondi non torna", 0.0, on[57], 0.0)
        assertEquals(1.0, on.last(), 0.0)
        assertTrue(on.zipWithNext().all { (x, y) -> y - x in 0.0..0.11 })
    }

    @Test
    fun arrowsContrastWithEveryRoadInEveryStyle() {
        fun light(c: Int) = (c shr 16 and 255) * 0.3 + (c shr 8 and 255) * 0.59 + (c and 255) * 0.11
        for (s in RadarStyle.ALL) for (road in listOf(s.street, s.main, s.highway))
            assertTrue("${s.name}: freccia poco visibile", kotlin.math.abs(light(road) - light(MapStyle.arrowColor(road))) > 70)
        val a = OneWayArrows.place(listOf(Road(listOf(LL(45.0, 9.0), LL(45.0, 9.002)), 1, "primary")))
        assertEquals(listOf("primary"), a.map { it.cls })
    }

    @Test
    fun tilesAroundThePosition() {
        // Riquadro 14/8611/5862 di Milano, calcolato con la formula standard delle mappe.
        val p = LL(45.478, 9.2085)
        assertTrue(Geo.tilesAround(p, 1.0) == setOf(8611 to 5862))
        assertTrue(Geo.tilesAround(p, 1000.0).size in 4..9)
    }

    @Test
    fun crossingsSplitRoadsAndKeepTheirDirection() {
        val a = Road(listOf(LL(45.0, 9.0), LL(45.0, 9.001), LL(45.0, 9.002)), 1)
        val b = Road(listOf(LL(45.001, 9.001), LL(45.0, 9.001)))
        val split = DemoRoute.splitAtCrossings(listOf(a, b))
        assertEquals(3, split.size)
        assertEquals(listOf(1, 1, 0), split.map { it.oneway })
        assertEquals(LL(45.0, 9.001), split[0].points.last())
    }

    @Test
    fun roundViewWidensToShowTheWholeTurn() {
        val base = Geo.viewRadiusFor(47 / 3.6f)
        val share = 1.0
        assertEquals("svolta già in vista: non cambia", base, Geo.radiusForTurn(base, 60.0, share), 1e-9)
        assertEquals("svolta a 250 m: si vede tutta con 50 m dopo", 300.0, Geo.radiusForTurn(base, 250.0, share), 1e-9)
        assertEquals("svolta lontana: decide la velocità", base, Geo.radiusForTurn(base, 2000.0, share), 1e-9)
        // Avvicinandosi la mappa si stringe piano, senza scalini.
        var last = Geo.radiusForTurn(base, 300.0, share)
        for (m in 299 downTo 0) {
            val r = Geo.radiusForTurn(base, m.toDouble(), share)
            assertTrue(r <= last && last - r <= 1.001)
            last = r
        }
    }

    @Test
    fun roundViewKeepsTheTurnInSightWhenStopping() {
        val share = 0.9
        // Da 47 km/h a fermo, a 250 m dalla svolta: la mappa non si muove.
        val moving = Geo.radiusForTurn(Geo.viewRadiusFor(47 / 3.6f), 250.0, share)
        for (kmh in 47 downTo 0) assertEquals("a $kmh km/h", moving, Geo.radiusForTurn(Geo.viewRadiusFor(kmh / 3.6f), 250.0, share), 1e-9)
        // Svolte a 200 e 350 m: la seconda non ci sta, la prima deve restare in vista.
        val base = Geo.viewRadiusFor(46 / 3.6f)
        val both = Geo.radiusForTurn(base, 200.0, share, 350.0)
        assertTrue("si vede fino a ${both * share} m", both * share >= 250)
        // Svolte a 100 e 180 m: ci stanno tutte e due.
        assertTrue(Geo.radiusForTurn(base, 100.0, share, 180.0) * share >= 230 - 1e-6)
    }

    @Test
    fun roundViewWidensOnlyOnceBeforeTwoCloseTurns() {
        val share = 310 / 360.0
        for (kmh in listOf(0, 30, 46, 70)) for (gap in listOf(80, 150)) {
            val base = Geo.viewRadiusFor(kmh / 3.6f)
            val radii = (600 downTo 0).map { Geo.radiusForTurn(base, it.toDouble(), share, it + gap.toDouble()) }
            // Prima tutta lontana (base), poi un solo allargamento, e da lì il raggio non cresce più.
            val grows = radii.zipWithNext().count { (a, b) -> b > a + 1e-9 }
            assertTrue("$kmh km/h, $gap m: si allarga $grows volte", grows <= 1)
            // Con la prima svolta a 250 m o meno, quella si vede sempre.
            for (m in 250 downTo 0) assertTrue(radii[600 - m] * share >= m + 50 - 1e-6)
        }
    }

    @Test
    fun motorwayMapTightensUntilLanesShow() {
        val share = 300 / 360.0
        for (kmh in listOf(70, 88, 92, 110, 130)) {
            val base = Geo.viewRadiusFor(kmh / 3.6f)
            val radii = (900 downTo 0).map { Geo.radiusForTurn(base, it.toDouble(), share) }
            assertEquals("$kmh km/h, lontano: decide la velocità", base, radii[0], 1e-9)
            assertEquals("$kmh km/h, sulla manovra", Geo.LANES_RADIUS, radii.last(), 1e-9)
            // Al massimo un allargamento, quando la manovra entra in vista; poi si stringe soltanto, e senza scatti.
            val start = radii.indexOfFirst { it != base }
            assertTrue("$kmh km/h: si riallarga", radii.drop(start).zipWithNext().all { (a, b) -> b <= a + 1e-9 && a - b <= 1.21 })
            assertTrue("$kmh km/h: più largo di ${radii.max()}", radii.max() <= max(base, 600.0))
            // La manovra non esce mai dallo schermo mentre la mappa si stringe.
            for (k in start..900) assertTrue(radii[k] * share >= 900 - k + 50 - 1e-6)
        }
        // Stessa distanza dalla manovra, velocità quasi uguale: stesso zoom.
        fun at(kmh: Int, m: Double) = Geo.radiusForTurn(Geo.viewRadiusFor(kmh / 3.6f), m, share)
        assertEquals(at(88, 150.0), at(92, 150.0), 1e-9)
        assertEquals(at(88, 90.0), at(92, 90.0), 1e-9)
    }

    @Test
    fun roundViewShowsTheFlagTogetherWithTheDestination() {
        val share = Geo.dialAheadShare(hasThen = false, arriving = true)
        for (kmh in listOf(0, 30, 50)) {
            val base = Geo.viewRadiusFor(kmh / 3.6f)
            for (m in 265 downTo 0) {
                val radius = Geo.radiusForTurn(base, m.toDouble(), share)
                // Altezza della cima della bandierina sopra il centro del cerchio, in raggi, con la meta dritta davanti.
                val top = m / radius + (360 - Geo.DIAL_CAR_Y + Geo.DIAL_FLAG) / 360
                assertTrue("$kmh km/h, a $m m: la bandierina arriva a $top", top < Geo.DIAL_FLAG_LIMIT)
            }
        }
    }

    @Test
    fun licensesCoverEverythingInTheApp() {
        val dir = listOf("app/src/main/assets", "src/main/assets").map { java.io.File(it) }.first { it.isDirectory }
        val text = LICENSE_FILES.joinToString("\n") { java.io.File(dir, it).readText() }
        // Se si aggiorna MapLibre vanno aggiornati anche i suoi due file.
        val used = Regex("android-sdk-opengl:([0-9.]+)").find(java.io.File(dir, "../../../build.gradle.kts").readText())!!.groupValues[1]
        assertTrue("licenze di un'altra versione di MapLibre", LICENSE_FILES.count { "maplibre" in it && "-$used.txt" in it } == 2)
        assertTrue("versione da aggiornare in NOTICE.txt", "MapLibre Native $used" in text)
        for (name in listOf("OpenStreetMap", "ODbL", "OpenMapTiles", "OpenFreeMap", "Copyright (c) 2021 MapLibre", "BSD 2-Clause",
            "FreeType Project", "HarfBuzz", "Boost C++ Libraries", "okhttp", "okio", "Gson", "Timber", "Kotlin Stdlib", "TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION"))
            assertTrue("manca $name", name in text)
    }

    @Test
    fun roundNumbersStayInsideTheDial() {
        // Il numero più largo è "1.204": mezzo riquadro misura circa 55, alto da 43 sopra a 41 sotto la riga delle cifre.
        fun reach(dx: Float, dy: Float, corner: Float) = Math.hypot((dx - corner).toDouble(), (dy - corner).toDouble()) + corner
        val number = reach(Geo.DIAL_NUMBER_X + 55, Geo.DIAL_NUMBER_Y + 41 - 360, 14f)
        assertTrue("i numeri arrivano a $number, il cerchio finisce a 360", number <= 350)
        val left = reach(360 - Geo.DIAL_TRIP_LEFT, Geo.DIAL_TRIP_Y + 12 - 360, 12f)
        val right = reach(Geo.DIAL_TRIP_RIGHT - 360, Geo.DIAL_TRIP_Y + 12 - 360, 12f)
        assertTrue("la riga arriva a $left e $right", max(left, right) <= 355)
        assertTrue("la riga tocca i numeri", Geo.DIAL_TRIP_Y - 12 >= Geo.DIAL_NUMBER_Y + 41)
        assertEquals("1.204 km", Guidance.distanceLabel(1_204_000.0))
        assertEquals("12 h 40 min", Guidance.timeLabel(45_600.0))
    }
}
