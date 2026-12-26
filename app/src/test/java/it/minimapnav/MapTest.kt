package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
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
        for (s in RadarStyle.ALL) for (d in MapStyle.Detail.values()) for (opts in listOf(MapStyle.Option.DEFAULT, emptySet(), all)) {
            val o = JSONObject(MapStyle.build(s, d, opts))
            assertEquals(8, o.getInt("version"))
            val layers = o.getJSONArray("layers")
            val ids = (0 until layers.length()).map { layers.getJSONObject(it).getString("id") }
            fun layer(id: String) = layers.getJSONObject(ids.indexOf(id))
            assertEquals(ids.size, ids.toSet().size)
            assertTrue(ids.containsAll(listOf("sfondo", "acqua", "strada", "raccordi-via", "raccordi-principale", "raccordi-veloce", "isole", "spazi-servizio", "percorso", MapStyle.NAME_LAYER) + MapStyle.ROAD_LAYERS))
            // Ogni sorgente nominata da un livello esiste.
            val sources = o.getJSONObject("sources")
            for (i in ids) if (layer(i).has("source")) assertTrue("$i: ${layer(i).getString("source")}", sources.has(layer(i).getString("source")))
            assertEquals(MapStyle.Option.NAMES in opts, ids.contains(MapStyle.STREET_NAMES))
            // I raccordi stanno sopra le strade della loro grandezza e sotto quelle più grandi.
            assertTrue(ids.indexOf("raccordi-via") in ids.indexOf("via") + 1 until ids.indexOf("principale"))
            assertTrue(ids.indexOf("raccordi-principale") in ids.indexOf("principale") + 1 until ids.indexOf("veloce"))
            // Il centro delle rotonde sta sotto la linea del percorso e, con il velo, sotto il velo.
            assertTrue(ids.indexOf("isole") < ids.indexOf(if (MapStyle.Option.FOCUS in opts) MapStyle.VEIL_LAYER else "percorso"))
            // I passaggi sotto le case non si disegnano.
            for (i in listOf("servizio", "servizio-bordo")) assertTrue(layer(i).getJSONArray("filter").toString().contains("tunnel"))
            // I palazzi stanno sotto a tutte le strade: non possono invaderle.
            val buildings = MapStyle.Option.BUILDINGS in opts && d != MapStyle.Detail.MIN
            assertEquals(buildings, ids.contains("palazzi"))
            // E stanno sopra prati e acqua, che se no li taglierebbero.
            if (buildings) for (i in listOf("ombre-corpo", "ombre", "palazzi-corpo", "palazzi", "case-corpo", "case")) if (i in ids) {
                for (r in listOf("servizio-bordo", "via-bordo", "gallerie", "sterrate")) if (r in ids) assertTrue("$i, $r", ids.indexOf(i) < ids.indexOf(r))
                for (g in listOf("verde", "verde-unito", "parchi", "acqua", "fiumi")) if (g in ids) assertTrue("$i, $g", ids.indexOf(i) > ids.indexOf(g))
            }
            assertEquals(buildings, "fascia-via" !in ids)
            // Le ombre dei palazzi stanno sotto i palazzi.
            val shadows = ids.filter { it.startsWith("ombre") }
            assertEquals(buildings && MapStyle.Option.HEIGHTS in opts, shadows.isNotEmpty())
            for (i in shadows) assertTrue(ids.indexOf(i) < ids.indexOf("palazzi"))
            // I semafori: quelli fuori dal percorso sotto il velo, quelli sul percorso sopra a tutto tranne le scritte dell'app.
            assertEquals(MapStyle.Option.LIGHTS in opts, ids.contains("semafori") && ids.contains("semafori-percorso"))
            if (MapStyle.Option.LIGHTS in opts && MapStyle.Option.FOCUS in opts) assertTrue(ids.indexOf("semafori") < ids.indexOf(MapStyle.VEIL_LAYER))
            assertEquals("tieni-libero-app", ids.last())
            // Il velo di "Percorso in risalto" copre strade, palazzi e frecce ma non il percorso, e parte trasparente.
            assertEquals(MapStyle.Option.FOCUS in opts, ids.contains(MapStyle.VEIL_LAYER))
            if (MapStyle.Option.FOCUS in opts) {
                assertEquals(ids.indexOf("percorso-alone-1"), ids.indexOf(MapStyle.VEIL_LAYER) + 2)
                assertEquals(0, layer(MapStyle.VEIL_LAYER).getJSONObject("paint").getInt("background-opacity"))
            }
            assertEquals(MapStyle.Option.ONEWAY in opts, ids.contains("sensi-unici"))
            // Le stradine dove si abita non spariscono mai, nemmeno con "Minimo": quelle private solo con il loro interruttore.
            assertEquals(MapStyle.Option.MINOR_ROADS !in opts, layer("servizio").getJSONArray("filter").toString().contains("driveway"))
            // Le sterrate stanno sotto a tutte le strade asfaltate, e sono tratteggiate.
            assertEquals(MapStyle.Option.DIRT_ROADS in opts, ids.contains("sterrate"))
            if (ids.contains("sterrate")) {
                assertTrue(ids.indexOf("sterrate") < ids.indexOf("servizio-bordo"))
                assertTrue(layer("sterrate").getJSONObject("paint").has("line-dasharray"))
            }
            // "Verde" spento toglie prati e parchi; acqua e strade restano a ogni dettaglio.
            val green = MapStyle.Option.GREEN in opts && d != MapStyle.Detail.MIN
            for (i in listOf("verde", "verde-unito", "parchi")) assertEquals(green, ids.contains(i))
            assertEquals(MapStyle.Option.BRIDGES in opts, ids.contains("via-ponte"))
            // I sottopassi stanno sotto a tutte le strade all'aperto: quella che ci passa sopra resta intera. E non si disegnano due volte.
            assertEquals(MapStyle.Option.BRIDGES in opts, ids.contains("gallerie") && ids.contains("gallerie-bordo"))
            if (ids.contains("gallerie")) assertTrue(ids.indexOf("gallerie-bordo") < ids.indexOf("gallerie") && ids.indexOf("gallerie") < ids.indexOf("servizio-bordo"))
            // Le punte tonde le mette l'app solo dove non sporgono: nello stile le strade finiscono dritte.
            for (i in MapStyle.ROAD_LAYERS) assertEquals(i, "butt", layer(i).getJSONObject("layout").getString("line-cap"))
            for (i in listOf("via", "via-bordo", "principale", "veloce"))
                assertEquals(i, MapStyle.Option.BRIDGES in opts, layer(i).getJSONArray("filter").toString().contains("tunnel"))
            assertEquals(MapStyle.Option.SHIELDS in opts, ids.contains("cartelli"))
            assertEquals(MapStyle.Option.FUEL in opts, ids.contains("poi-fuel"))
            // Le scritte hanno bisogno dei caratteri (glyphs).
            assertEquals(MapStyle.needsGlyphs(opts), o.has("glyphs"))
            // La strada percorsa sta sopra le altre, il percorso sopra di lei e sotto icone e scritte. Nessun bordo sul percorso.
            assertTrue(ids.indexOf("veloce") < ids.indexOf("strada") && ids.indexOf("strada") < ids.indexOf("percorso"))
            assertTrue(ids.none { it.startsWith("percorso-bordo") })
        }
    }

    /** Scelte approvate sulle immagini: percorso circa metà della strada, vie e principali quasi della stessa misura di colore. */
    @Test
    fun roadsKeepTheApprovedWidths() {
        for (z in listOf(15.0, 15.5, 16.0, 17.0, 18.0)) {
            assertEquals(0.52, RoadWidths.route.at(z) / RoadWidths.ridden.at(z), 0.01)
            assertEquals(1.5, RoadWidths.main.at(z) / RoadWidths.street.at(z), 0.01)
            assertEquals(2.0, RoadWidths.fast.at(z) / RoadWidths.street.at(z), 0.01)
            assertTrue(RoadWidths.service.at(z) < RoadWidths.street.at(z))
        }
        assertEquals(RoadWidths.main.at(16.0), RoadWidths.ridden.at(16.0), 0.01)
        assertEquals(14.63, RoadWidths.street.at(16.0), 0.01)
    }

    /** Punti in metri attorno a un incrocio di prova: x verso est, y verso nord. */
    private fun at(x: Double, y: Double) = LL(45.5 + y / 111_320, 9.1 + x / (111_320 * Math.cos(Math.toRadians(45.5))))
    private fun meters(a: LL, b: LL) = Geo.distance(a.lat, a.lon, b.lat, b.lon)
    private fun street(vararg p: LL, size: Int = RoadWidths.STREET, half: Boolean = false, ramp: Boolean = false) = DrawnRoad(p.toList(), size, half, ramp, tunnel = false, private = false)

    @Test
    fun theDrawnLineIsRoundButStaysOnTheRoad() {
        val line = TripLine(listOf(at(0.0, -200.0), at(0.0, 0.0), at(200.0, 0.0)), emptyList())
        assertEquals(400.0, line.length, 0.5)
        val drawn = line.between(0.0, line.length)
        // La strada sotto tiene il suo spigolo.
        assertTrue(line.sharp(0.0, line.length).minOf { meters(it, at(0.0, 0.0)) } < 0.6)
        assertTrue(line.sharp(0.0, 150.0).all { meters(it, at(0.0, 0.0)) > 40 })
        // Nell'angolo passa più all'interno, di poco; lontano dall'angolo è la strada di partenza.
        assertTrue(meters(line.at(200.0), at(0.0, 0.0)) in 1.0..4.0)
        assertEquals(0.0, meters(line.at(150.0), at(0.0, -50.0)), 0.3)
        assertEquals(0.0, meters(drawn.first(), at(0.0, -200.0)), 0.1)
        assertEquals(0.0, meters(drawn.last(), at(200.0, 0.0)), 0.1)
        // Nessuno spigolo: tra un pezzo e il successivo la direzione cambia poco.
        val turns = drawn.zipWithNext { a, b -> Geo.bearing(a.lat, a.lon, b.lat, b.lon) }.zipWithNext { a, b -> abs(Geo.angleDiff(b, a)) }
        assertTrue("angolo di ${Math.toDegrees(turns.max())} gradi", turns.max() < Math.toRadians(12.0))
        assertTrue("troppi punti: ${drawn.size}", drawn.size < 40)
    }

    @Test
    fun theDrawnLineKnowsWhichRoadIsUnder() {
        val route = listOf(at(0.0, -200.0), at(0.0, 0.0), at(200.0, 0.0))
        val roads = listOf(street(at(0.0, -300.0), at(0.0, 300.0), size = RoadWidths.MAIN), street(at(0.0, 0.0), at(300.0, 0.0)),
            // Attraversa la linea: è vicina, ma va da un'altra parte.
            street(at(100.0, -80.0), at(100.0, 80.0), size = RoadWidths.FAST))
        val line = TripLine(route, roads)
        assertEquals(listOf(1.0, 0.0), line.road(0.0, 400.0).map { it.size })
        assertEquals(200.0, DemoRoute.length(line.road(0.0, 400.0)[0].points), 12.0)
        // Il bagliore passa da una grandezza all'altra a passi piccoli, e i pezzi si toccano.
        val glow = line.glow(0.0, 400.0)
        assertTrue(glow.size > 5)
        for ((a, b) in glow.zipWithNext()) { assertTrue(a.size - b.size in 0.05..0.25); assertEquals(0.0, meters(a.points.last(), b.points.first()), 0.01) }
        // Le strade già passate non ci sono più tra quelle caricate: resta quello che si sapeva.
        assertEquals(listOf(1.0, 0.0), TripLine(route + at(400.0, 0.0), listOf(roads[1]), line).road(0.0, 400.0).map { it.size })
        // Tra due carreggiate più grandi, a pochi metri, è la stessa strada.
        val twins = listOf(street(at(0.0, -200.0), at(0.0, 0.0))) + listOf(-7.0, 7.0).map { street(at(it, -200.0), at(it, 0.0), size = RoadWidths.MAIN) }
        assertEquals(listOf(1.0), TripLine(route.take(2), twins).road(0.0, 200.0).map { it.size })
        assertEquals(listOf(0.0), TripLine(route.take(2), twins.take(2)).road(0.0, 200.0).map { it.size })
        // Una rampa che entra corre per un po' sotto la linea: la strada resta del suo colore.
        val main = street(at(-3.0, -200.0), at(-3.0, 200.0), size = RoadWidths.MAIN)
        val ramp = street(at(150.0, -80.0), at(40.0, -60.0), at(0.0, 0.0), at(0.0, 25.0), at(-3.0, 40.0), size = RoadWidths.FAST, ramp = true)
        val straight = listOf(at(0.0, -200.0), at(0.0, 200.0))
        assertEquals(listOf(1.0), TripLine(straight, listOf(main, ramp)).road(0.0, 400.0).map { it.size })
        // Chi la rampa la prende davvero la vede del colore della rampa.
        assertEquals(2.0, TripLine(ramp.points, listOf(main, ramp)).road(0.0, 100.0)[0].size, 0.0)
        // Senza strade si disegna come una via.
        assertEquals(listOf(0.0), TripLine(route, emptyList()).road(0.0, 400.0).map { it.size })
    }

    private fun shapes(roads: List<DrawnRoad>, zoom: Double = 16.5, minor: Boolean = true) =
        RoadShapes(45.5).build(roads, emptyList(), at(0.0, 0.0), zoom, 250.0, 250.0, emptyList(), emptyList()) { minor || !it.private }

    @Test
    fun smallRoundaboutsKeepTheirCentre() {
        val ring = (0..16).map { val a = 2 * PI * it / 16; at(12 * Math.cos(a), 12 * Math.sin(a)) }
        val arms = listOf(street(at(12.0, 0.0), at(150.0, 0.0)), street(at(-12.0, 0.0), at(-150.0, 0.0)), street(at(0.0, 12.0), at(0.0, 150.0)))
        val s = shapes(listOf(street(*(ring.dropLast(1) + ring[0]).toTypedArray(), half = true)) + arms, 15.5)
        assertEquals(1, s.islands.size)
        for (p in s.islands[0].points) assertTrue(meters(p, at(0.0, 0.0)) in 1.0..12.0)
        // Nessun puntino riempie il centro: è l'unica cosa che dice "rotonda".
        assertTrue(s.gaps.none { c -> c.points.all { meters(it, at(0.0, 0.0)) < 8 } })
        // L'anello si chiude ripassando il suo primo tratto: se i due capi si toccassero e basta, sul ciglio di fuori resterebbe una crepa.
        val line = s.rings.single().points
        assertEquals(line.take(2), line.takeLast(2))
        // Una strada più grande che ci entra non lascia sull'anello schegge del suo colore.
        val big = shapes(listOf(street(*(ring.dropLast(1) + ring[0]).toTypedArray(), half = true), street(at(0.0, 12.0), at(0.0, 150.0), size = RoadWidths.MAIN)), 15.5)
        assertTrue(big.joints.none { j -> j.size == RoadWidths.MAIN && j.points.any { meters(it, at(0.0, 0.0)) < 14 } })
    }

    @Test
    fun wideRoadsDoNotStickOutOverNarrowOnes() {
        val z = 17.0
        fun half(size: Int) = RoadWidths.of(size).at(z) * Geo.metersPerDp(z, 45.5) / 2
        fun north(p: LL) = (p.lat - at(0.0, 0.0).lat) * 111_320
        fun farthest(vararg roads: DrawnRoad) = shapes(roads.toList(), z).joints.flatMap { it.points }.maxOf(::north)
        for (wide in listOf(RoadWidths.STREET, RoadWidths.MAIN, RoadWidths.FAST)) for (thin in listOf(RoadWidths.SERVICE, RoadWidths.STREET)) if (wide > thin) {
            val road = street(at(0.0, -100.0), at(0.0, 0.0), size = wide)
            // Contro una strada più stretta che le passa davanti, dritta o di sbieco, o che gira da un lato, si ferma al suo ciglio.
            assertEquals(half(thin), farthest(road, street(at(-90.0, 0.0), at(90.0, 0.0), size = thin)), 0.2)
            assertEquals(half(thin), farthest(road, street(at(-90.0, 0.0), at(0.0, 0.0), size = thin), street(at(0.0, 0.0), at(90.0, 0.0), size = thin)), 0.2)
            assertTrue(farthest(road, street(at(0.0, 0.0), at(90.0, 0.0), size = thin)) <= half(thin) + 0.1)
            // In fondo a una strada chiusa la punta resta tonda.
            assertEquals(half(wide), farthest(road), 0.1)
            // Se continua in una più stretta si stringe piano: più avanti di così resta solo l'altra.
            val on = shapes(listOf(road, street(at(0.0, 0.0), at(0.0, 100.0), size = thin)), z).joints.flatMap { it.points }.filter { north(it) > half(wide) * 1.05 && north(it) < 80 }
            assertTrue(on.isNotEmpty() && on.all { meters(it, LL(it.lat, at(0.0, 0.0).lon)) < half(wide) })
            assertEquals(half(thin), on.maxBy(::north).let { meters(it, LL(it.lat, at(0.0, 0.0).lon)) }, 0.5)
        }
        // Due pezzi della stessa strada con una curva in mezzo: la punta tonda copre lo spicchio che resterebbe vuoto fuori dall'angolo.
        val bend = shapes(listOf(street(at(0.0, -100.0), at(0.0, 0.0)), street(at(0.0, 0.0), at(70.0, 70.0))), z).joints
        val outside = half(RoadWidths.STREET).let { at(-it * Math.cos(PI / 8), it * Math.sin(PI / 8)) }
        assertTrue(bend.any { j -> j.points.any { meters(it, outside) < 0.8 } })
        // Anche se continua, un poco storta, in una stradina: il pezzo che si stringe comincia già dentro questa.
        val narrower = shapes(listOf(street(at(0.0, -100.0), at(0.0, 0.0)), street(at(0.0, 0.0), at(1.5, 6.0), at(60.0, 20.0), size = RoadWidths.SERVICE)), z).joints
        assertTrue(narrower.any { j -> j.points.minOf(::north) < -1.0 && j.points.maxOf(::north) > 1.0 })
    }

    @Test
    fun aBiggerRoadStopsAtTheEdgeOfTheRoundabout() {
        val r = 38.0
        fun on(turn: Double) = at(r * Math.cos(turn), r * Math.sin(turn))
        // Nei dati una rotonda grande è fatta di tanti pezzi, uno per ogni strada che ci arriva.
        val ring = (0 until 8).map { k -> street(*(0..3).map { on(2 * PI * (k + it / 3.0) / 8) }.toTypedArray(), size = RoadWidths.MAIN, half = true) }
        val end = on(-PI / 2)
        // Ci arriva di sbieco: un suo angolo entrerebbe nell'anello più di mezza strada.
        val road = street(at(-100.0, -128.0), end, size = RoadWidths.FAST, half = true)
        val over = shapes(ring + road).passing
        assertEquals(listOf(RoadWidths.MAIN), over.map { it.size })
        assertTrue(over[0].points.all { abs(meters(it, at(0.0, 0.0)) - r) < 2 })
        assertTrue(over[0].points.any { meters(it, end) < 0.5 })
        // Se lì sopra passa un ponte l'anello resta sotto.
        assertTrue(shapes(ring + road + DrawnRoad(listOf(at(-100.0, -r), at(100.0, -r)), RoadWidths.FAST, false, ramp = false, tunnel = false, private = false, bridge = true)).passing.isEmpty())
    }

    @Test
    fun theEdgeBetweenARoadAndTheLaneBesideItStaysWhole() {
        // Una stradina corre accanto alla via e ci si collega due volte: lo spazio stretto in mezzo non si riempie, se no il bordo sembra tagliato.
        val z = 17.0
        val mpd = Geo.metersPerDp(z, 45.5)
        val gap = (RoadWidths.street.at(z) + RoadWidths.of(RoadWidths.SERVICE).at(z) + RoadWidths.edge(z)) / 2 * mpd
        fun lane(vararg p: LL) = street(*p, size = RoadWidths.SERVICE)
        val roads = listOf(street(at(-150.0, 0.0), at(150.0, 0.0)), lane(at(-60.0, gap), at(60.0, gap)), lane(at(-30.0, 0.0), at(-30.0, gap)), lane(at(30.0, 0.0), at(30.0, gap)))
        // Il bordo della via si ripassa dal lato della stradina, e si apre solo ai due collegamenti.
        val s = shapes(roads, z)
        assertTrue(s.borders.all { it.with == RoadWidths.STREET })
        val foot = s.borders.flatMap { it.foot }.filter { it.lat > at(0.0, 0.0).lat }
        for (x in listOf(-50.0, 0.0, 50.0)) assertTrue(foot.any { abs(it.lon - at(x, 0.0).lon) * 78_000 < 3 })
        for (x in listOf(-30.0, 30.0)) assertTrue(foot.none { abs(it.lon - at(x, 0.0).lon) * 78_000 < 1 })
        assertEquals(2, s.mouths.size)
        for (m in s.mouths) assertTrue(m.points.all { p -> minOf(meters(p, at(-30.0, 0.0)), meters(p, at(30.0, 0.0))) < gap + 8 })
        // Quello che si riempie accanto alla corsia resta sotto il bordo.
        for (g in s.gaps) if (meters(g.points.minBy { it.lon }, g.points.maxBy { it.lon }) > 20) assertEquals(-1, g.with)
    }

    /** Dove una via entra di sbieco in una più grande, il bordo ripassato finisce a punta: tagliato netto sembrerebbe un gradino. */
    @Test
    fun theEdgeEndsInAPointWhereAnotherRoadMerges() {
        val z = 16.5
        val s = shapes(listOf(street(at(-150.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN), street(at(-150.0, 14.0), at(-60.0, 14.0), at(0.0, 0.0))), z)
        val edges = s.borders.filter { it.with == RoadWidths.MAIN && it.foot[0].lat > at(0.0, 0.0).lat && it.foot.any { p -> p.lon < at(0.0, 0.0).lon } }
        assertTrue(edges.isNotEmpty())
        for (b in edges) {
            val wide = b.foot.zip(b.tip) { f, t -> meters(f, t) }
            assertEquals(RoadWidths.edge(z) / 2 * Geo.metersPerDp(z, 45.5), wide.max(), 0.05)
            // Verso l'attacco si stringe, un poco alla volta.
            val closest = if (meters(b.foot.first(), at(0.0, 0.0)) < meters(b.foot.last(), at(0.0, 0.0))) wide else wide.reversed()
            assertTrue("${closest.first()}", closest.first() < 0.1)
            for ((a, c) in wide.zipWithNext()) assertTrue(abs(a - c) < 0.6)
        }
    }

    /** Il pezzo di una via tra le due carreggiate di un viale è del colore del viale. */
    @Test
    fun theStreetBetweenTwoCarriagewaysTakesTheirColour() {
        val side = 9.0
        val roads = listOf(-side, side).map { street(at(-150.0, it), at(150.0, it), size = RoadWidths.MAIN, half = true) }
        val across = listOf(street(at(0.0, -80.0), at(0.0, -side), at(0.0, side), at(0.0, 80.0)))
        val middle = shapes(roads + across).joints.filter { j -> j.size == RoadWidths.MAIN && j.points.any { it.lat > at(0.0, 0.0).lat } && j.points.any { it.lat < at(0.0, 0.0).lat } }
        assertTrue(middle.isNotEmpty())
        // Fuori dal viale la via resta com'è.
        assertTrue(middle.flatMap { it.points }.all { abs(it.lat - at(0.0, 0.0).lat) * 111_320 < side + 6 })
    }

    /** La strada del viaggio ha il suo disegno: sotto, quella dei dati non c'è più, ma continua da dove il viaggio la lascia. */
    @Test
    fun theRoadUnderTheTripIsDrawnOnce() {
        val main = street(at(0.0, -150.0), at(0.0, 150.0), size = RoadWidths.MAIN)
        val trip = listOf(at(0.0, -150.0), at(0.0, 0.0), at(150.0, 0.0))
        val s = RoadShapes(45.5).build(listOf(main, street(at(0.0, 0.0), at(150.0, 0.0))), emptyList(), at(0.0, 0.0), 16.5, 250.0, 250.0, trip,
            listOf(RoadShapes.Ridden(trip.take(2), RoadWidths.MAIN), RoadShapes.Ridden(trip.drop(1), RoadWidths.STREET)))
        assertTrue(s.roads.filter { it.size == RoadWidths.MAIN }.flatMap { it.points }.let { l -> l.isNotEmpty() && l.all { it.lat > at(0.0, -20.0).lat } && l.any { meters(it, at(0.0, 150.0)) < 1 } })
        assertTrue(s.roads.filter { it.size == RoadWidths.STREET }.flatMap { it.points }.all { meters(it, at(0.0, 0.0)) < 25 })
    }

    /** Dove la strada del viaggio gira ad angolo, quella dei dati non deve spuntare fuori dalla curva, più scura con "Percorso in risalto". */
    @Test
    fun nothingIsLeftAtTheCornersOfTheTrip() {
        val road = street(at(-150.0, 0.0), at(0.0, 0.0), at(0.0, 150.0))
        val s = RoadShapes(45.5).build(listOf(road), emptyList(), at(0.0, 0.0), 17.1, 250.0, 250.0, road.points, listOf(RoadShapes.Ridden(road.points, RoadWidths.STREET)))
        assertTrue(s.roads.flatMap { it.points }.none { meters(it, at(0.0, 0.0)) < 100 })
    }

    /** Poco prima di una galleria i pezzetti di strada non hanno la punta tonda: spunterebbe dall'altra parte dell'ingresso. */
    @Test
    fun noRoundTipAtTheMouthOfATunnel() {
        val open = listOf(street(at(0.0, -100.0), at(0.0, -2.0), size = RoadWidths.MAIN, half = true), street(at(0.0, -2.0), at(1.0, 0.0), size = RoadWidths.MAIN, half = true))
        val tunnel = DrawnRoad(listOf(at(1.0, 0.0), at(40.0, 90.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = true, private = false)
        assertTrue(shapes(open + tunnel).joints.flatMap { it.points }.none { it.lat > at(0.0, 4.0).lat })
    }

    @Test
    fun aBendOnALaneKeepsItsRoundCorner() {
        // Una stradina percorsa che gira di 35 gradi: nessun pezzo di strada in più sporge fuori dalla curva.
        val lane = street(at(0.0, -100.0), at(0.0, 0.0), at(57.0, 82.0), size = RoadWidths.SERVICE)
        val half = RoadWidths.ridden.at(17.0) * Geo.metersPerDp(17.0, 45.5) / 2
        val s = RoadShapes(45.5).build(listOf(lane), emptyList(), at(0.0, 0.0), 17.0, 250.0, 250.0, lane.points, listOf(RoadShapes.Ridden(lane.points, 0)))
        assertTrue(s.joints.flatMap { it.points }.filter { meters(it, at(0.0, 0.0)) < 40 }.all { p -> lane.points.zipWithNext().minOf { (a, b) -> DemoRoute.project(p, a, b).second } < half * 0.9 })
    }

    @Test
    fun darkSpecksBetweenJoiningRoadsAreFilledButBlocksAreNot() {
        // Tre vie che formano un triangolino di pochi metri, e un isolato grande accanto.
        val small = listOf(street(at(-100.0, 0.0), at(100.0, 0.0)), street(at(-20.0, 0.0), at(0.0, 19.0), at(0.0, 100.0)), street(at(20.0, 0.0), at(0.0, 19.0)))
        assertTrue(shapes(small).gaps.isNotEmpty())
        val block = listOf(street(at(-100.0, 0.0), at(100.0, 0.0)), street(at(-100.0, 60.0), at(100.0, 60.0)),
            street(at(-100.0, 0.0), at(-100.0, 60.0)), street(at(100.0, 0.0), at(100.0, 60.0)))
        assertTrue(shapes(block).gaps.none { c -> c.points.any { meters(it, at(0.0, 30.0)) < 15 } })
    }

    @Test
    fun thinSliversBetweenCarriagewaysAreFilledEvenIfLong() {
        // Due strade che si allontanano di pochissimo e poi si riavvicinano: in mezzo resta una scheggia lunga 40 metri di solo bordo.
        val wide = RoadWidths.street.at(16.5) * Geo.metersPerDp(16.5, 45.5)
        val edge = RoadWidths.edge(16.5) / 2 * Geo.metersPerDp(16.5, 45.5)
        fun pair(gap: Double) = listOf(street(at(-100.0, 0.0), at(100.0, 0.0)),
            street(at(-100.0, 0.0), at(-22.0, wide - 0.5), at(0.0, wide + gap), at(22.0, wide - 0.5), at(100.0, 0.0)))
        fun filled(gap: Double) = shapes(pair(gap)).gaps.any { c -> meters(c.points.minBy { it.lon }, c.points.maxBy { it.lon }) > 30 }
        assertTrue(filled(edge))
        // Se in mezzo si vede altro oltre al bordo, resta.
        assertFalse(filled(edge * 5))
    }

    @Test
    fun aGapThatRunsOffTheGridIsFilledFromSideToSide() {
        // Due carreggiate con un metro in mezzo, che vanno oltre la griglia da tutte e due le parti.
        val grid = RoadGaps(0.0, 0.0, 40.0, 0.5, 3.0)
        for (x in listOf(-5.5, 5.5)) grid.road(x, -100.0, x, 100.0, 5.0, 3)
        val gap = grid.gaps(3.0, { _, _ -> 3.0 }) { _, _ -> false }.single()
        var area = 0.0
        gap.outline.zipWithNext { a, b -> area += (a[0] * b[1] - b[0] * a[1]) / 2 }
        assertTrue("$area", abs(area) in 80.0..80.0 * 2.2)
        // Anche uno più sottile di una cella si vede.
        val thin = RoadGaps(0.0, 0.0, 40.0, 0.5, 3.0)
        for (x in listOf(-5.1, 5.1)) thin.road(x, -100.0, x, 100.0, 5.0, 3)
        assertEquals(1, thin.gaps(3.0, { _, _ -> 3.0 }) { _, _ -> false }.size)
    }

    @Test
    fun bridgesHaveAnEdgeOnlyWhereTheyPassOverSomething() {
        val bridge = DrawnRoad(listOf(at(0.0, -50.0), at(0.0, 50.0)), RoadWidths.MAIN, half = false, ramp = false, tunnel = false, private = false, bridge = true)
        fun rails(vararg others: DrawnRoad) = shapes(listOf(bridge) + others).rails
        fun wide(size: Int) = RoadWidths.of(size).at(16.5) * Geo.metersPerDp(16.5, 45.5)
        // Sopra il niente basta il bordo di tutte le strade.
        assertEquals(0, rails().size)
        // Sopra una strada, da tutti e due i lati, quanto basta per attraversarla con i suoi bordi.
        for (size in listOf(RoadWidths.SERVICE, RoadWidths.STREET, RoadWidths.MAIN)) {
            val over = rails(street(at(-80.0, 0.0), at(80.0, 0.0), size = size))
            assertEquals(2, over.size)
            val edges = RoadWidths.edge(16.5) * Geo.metersPerDp(16.5, 45.5)
            for (r in over) assertEquals(wide(size) + edges * 2, DemoRoute.length(r), 3.0)
        }
        // Dove accanto corre attaccata l'altra carreggiata del ponte, ognuna solo dalla sua parte di fuori.
        val under = street(at(-80.0, 0.0), at(80.0, 0.0), size = RoadWidths.MAIN)
        val twin = DrawnRoad(listOf(at(wide(RoadWidths.MAIN), -90.0), at(wide(RoadWidths.MAIN), 90.0)), RoadWidths.MAIN, half = false, ramp = false, tunnel = false, private = false, bridge = true)
        val outer = rails(under, twin).map { it.first().lon }.sorted()
        assertEquals(2, outer.size)
        assertTrue(outer[0] < at(0.0, 0.0).lon && outer[1] > at(wide(RoadWidths.MAIN), 0.0).lon)
        // Una strada che ci si unisce, o che corre di fianco, non passa sotto.
        assertEquals(0, rails(street(at(0.0, 0.0), at(80.0, 0.0), size = RoadWidths.MAIN)).size)
        assertEquals(0, rails(street(at(20.0, -90.0), at(20.0, 90.0), size = RoadWidths.MAIN)).size)
    }

    @Test
    fun aRampStopsAtTheSmallerRoadItEndsOn() {
        // Finisce sotto la strada che passa, e non sporge dall'altra parte: tutto quello che le si aggiunge è segnato come suo.
        val mpd = Geo.metersPerDp(16.5, 45.5)
        val main = street(at(-80.0, 0.0), at(80.0, 0.0), size = RoadWidths.MAIN)
        for (from in listOf(at(0.0, -80.0), at(-60.0, -80.0), at(-80.0, -30.0))) {
            val ramp = DrawnRoad(listOf(from, at(0.0, 0.0)), RoadWidths.FAST, half = true, ramp = true, tunnel = false, private = false)
            val added = shapes(listOf(main, ramp)).joints.filter { it.size == RoadWidths.FAST }
            assertTrue(added.all { it.ramp })
            for (p in added.flatMap { it.points }) assertTrue((p.lat - at(0.0, 0.0).lat) * 111_320 <= RoadWidths.main.at(16.5) * mpd / 2 + 0.2)
        }
    }

    /** Una rampa più larga della via del viaggio ci entra di fianco: dall'altra parte non ne sporge niente, sia che finisca lì sia che la via prosegua da lei. */
    @Test
    fun aWideRampDoesNotShowOnTheFarSideOfTheTrip() {
        val z = 17.1
        val mpd = Geo.metersPerDp(z, 45.5)
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        for (ends in listOf(listOf(at(0.0, 0.0)), listOf(at(0.0, 0.0), at(60.0, 0.0)))) {
            val ramp = DrawnRoad(listOf(at(-150.0, -45.0), at(-60.0, -9.0), at(-25.0, -2.0)) + ends, RoadWidths.FAST, true, ramp = true, tunnel = false, private = false)
            val s = RoadShapes(45.5).build(listOf(DrawnRoad(trip, RoadWidths.STREET, false, false, false, false), ramp), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, trip,
                listOf(RoadShapes.Ridden(trip, RoadWidths.STREET)))
            fun north(p: LL) = (p.lat - 45.5) * 111_320
            val room = RoadWidths.ridden.at(z) * mpd / 2 + 0.5
            val wide = RoadWidths.drawn(ramp, z) * mpd / 2
            assertTrue(wide > room)
            assertTrue(s.roads.any { it.ramp })
            for (r in s.roads) if (r.ramp) for (p in r.points) assertTrue("${ends.size}: ${north(p) + wide} > $room", north(p) + wide <= room)
            for (j in s.joints) if (j.size == RoadWidths.FAST) for (p in j.points) assertTrue("${ends.size}: ${north(p)} > $room", north(p) <= room)
        }
    }

    /** Dove una rampa entra in galleria proprio sotto la strada del viaggio, tra le due non si riempie niente: il bordo della strada resta intero. */
    @Test
    fun nothingIsFilledBetweenTheTripAndARampGoingUnderIt() {
        val trip = listOf(at(0.0, -200.0), at(0.0, 200.0))
        val road = DrawnRoad(trip, RoadWidths.FAST, true, false, false, false, bridge = true, layer = 1)
        fun ramp(tunnel: Boolean, vararg p: LL) = DrawnRoad(p.toList(), RoadWidths.FAST, true, ramp = true, tunnel = tunnel, private = false, layer = if (tunnel) -1 else 0)
        for (away in listOf(5.0, 7.0, 10.0)) for (slope in listOf(-1.0, 0.0, 0.4, 1.0)) {
            fun on(x: Double) = at(x, x * slope)
            val s = RoadShapes(45.5).build(listOf(road, ramp(false, on(150.0), on(away)), ramp(true, on(away), on(-9.0)), ramp(false, on(-9.0), on(-150.0))),
                emptyList(), at(0.0, 0.0), 17.1, 250.0, 250.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.FAST)))
            assertEquals("$away $slope", 0, s.gaps.count { g -> g.ramp && g.points.any { meters(it, at(0.0, 0.0)) < 25 } })
        }
    }

    /** Una stradina che torna indietro di fianco non fa passare la strada: la rampa larga si stringe piano in quella stretta, senza la punta tonda. */
    @Test
    fun aServiceLaneTurningBackDoesNotRoundTheEndOfARoad() {
        val wide = street(at(0.0, 120.0), at(0.0, 0.0), size = RoadWidths.FAST, half = true, ramp = true)
        val on = street(at(0.0, 0.0), at(0.0, -120.0), size = RoadWidths.STREET, half = true, ramp = true)
        fun tip(vararg more: DrawnRoad) = shapes(listOf(wide, on) + more).joints.filter { it.size == RoadWidths.FAST }.flatMap { it.points }.minOf { (it.lat - 45.5) * 111_320 }
        val alone = tip()
        assertTrue("$alone", alone < -3)
        for (x in listOf(-40.0, -15.0, -5.0)) assertEquals("$x", alone, tip(street(at(0.0, 0.0), at(x, 40.0), size = RoadWidths.SERVICE)), 0.5)
    }

    @Test
    fun parkingLanesBesideAStreetAreQuiet() {
        fun lane(vararg p: LL) = street(*p, size = RoadWidths.SERVICE)
        val main = street(at(0.0, -300.0), at(0.0, 300.0))
        fun lanes(vararg roads: DrawnRoad, names: List<NamedLine> = emptyList()) =
            Lanes.of(setOf(RoadTile(emptyList(), names, emptyList(), listOf(main) + roads)), null).roads.filter { it.size == RoadWidths.SERVICE }
        fun List<DrawnRoad>.quietMeters() = filter { it.quiet }.sumOf { r -> r.points.zipWithNext { a, b -> meters(a, b) }.sum() }
        // Due corsie di fianco alla strada, unite da un passaggio che la attraversa.
        val beside = lane(at(12.0, -50.0), at(12.0, 50.0))
        val across = lane(at(-12.0, 0.0), at(12.0, 0.0))
        assertTrue(lanes(beside, lane(at(-12.0, -50.0), at(-12.0, 50.0)), across).all { it.quiet })
        // Senza un passaggio non è un parcheggio di quella strada; con un nome è una via.
        assertEquals(0.0, lanes(beside).quietMeters(), 0.0)
        assertFalse(lanes(beside, across, names = listOf(NamedLine("Via Prova", beside.points))).any { it.quiet && it.points.size > 1 && it.points.all { p -> p.lon > at(6.0, 0.0).lon } })
        // Una stradina che lascia la strada e poi va altrove resta com'è, e così quella che ci arriva di traverso.
        assertEquals(0.0, lanes(lane(at(0.0, -60.0), at(12.0, -50.0), at(12.0, 50.0), at(150.0, 60.0)), lane(at(0.0, 100.0), at(200.0, 100.0))).quietMeters(), 0.0)
        // Se la corsia continua in una stradina vera, cambia dove si incontrano.
        val long = lanes(lane(at(12.0, -50.0), at(12.0, 50.0), at(150.0, 80.0)), lane(at(12.0, 50.0), at(80.0, 20.0)), across)
        assertEquals(100.0 + 24.0, long.quietMeters(), 4.0)
        // Più sottile delle altre, ma non sparisce.
        assertEquals(RoadWidths.service.at(17.0) * RoadWidths.QUIET, RoadWidths.drawn(long.first { it.quiet }, 17.0), 0.01)
        for (s in RadarStyle.ALL) assertTrue(s.name, maxOf(MapStyle.contrast(MapStyle.quiet(s), s.ground), MapStyle.contrast(MapStyle.quiet(s), s.roadOutline)) >= 1.45)
    }

    @Test
    fun aLaneCutByTwoTilesIsWhole() {
        val x = 8602
        val y = 5862
        val edge = RoadTile.Square(x, y).east
        val lat = (RoadTile.Square(x, y).north + RoadTile.Square(x, y).south) / 2
        fun lane(from: Double, to: Double) = DrawnRoad(listOf(LL(lat, edge + from), LL(lat, edge + to)), RoadWidths.SERVICE, half = false, ramp = false, tunnel = false, private = false)
        fun tile(x: Int, vararg r: DrawnRoad) = RoadTile(emptyList(), emptyList(), emptyList(), r.toList(), square = RoadTile.Square(x, y))
        // Ogni riquadro ripete un pezzo di quello accanto: la stradina è una, senza pezzi doppi.
        val whole = Lanes.of(setOf(tile(x, lane(-0.003, 0.0003)), tile(x + 1, lane(-0.0003, 0.002))), null).roads.single()
        assertEquals(edge - 0.003, whole.points.minOf { it.lon }, 1e-7)
        assertEquals(edge + 0.002, whole.points.maxOf { it.lon }, 1e-7)
        // Vale per tutte le strade: un pezzo doppio sembrerebbe un'altra strada che continua, e sul bordo mancherebbe la punta tonda.
        fun road(from: Double, to: Double) = DrawnRoad(listOf(LL(lat, edge + from), LL(lat, edge + to)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false)
        assertEquals(2, WholeRoads.of(listOf(tile(x, road(-0.003, 0.0003)), tile(x + 1, road(-0.0003, 0.002)))).single().points.distinct().size - 1)
        // Se il riquadro accanto manca, finisce sul bordo.
        assertEquals(edge, Lanes.of(setOf(tile(x, lane(-0.003, 0.0003))), null).roads.single().points.maxOf { it.lon }, 1e-7)
    }

    /** Il pezzetto di stradina che nei dati avanza oltre l'ultimo incrocio sembrerebbe una gobba. */
    @Test
    fun aLaneEndsAtItsLastCrossing() {
        val main = street(at(-100.0, 0.0), at(100.0, 0.0))
        fun lane(beyond: Double) = Lanes.of(setOf(RoadTile(emptyList(), emptyList(), emptyList(), listOf(main, street(at(0.0, 60.0), at(0.0, -beyond), size = RoadWidths.SERVICE)))), null)
            .roads.single { it.size == RoadWidths.SERVICE }.points.minOf { it.lat }
        assertEquals(0.0, (lane(4.0) - at(0.0, 0.0).lat) * 111_320, 0.6)
        // Se va davvero da qualche parte resta.
        assertEquals(-20.0, (lane(20.0) - at(0.0, 0.0).lat) * 111_320, 0.6)
    }

    /** Da vicino le strade le disegna l'app: ogni livello dei dati che ha il suo gemello si può spegnere, con gli stessi colori. */
    @Test
    fun nearRoadsLookLikeTheFarOnes() {
        for (style in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(style)).getJSONArray("layers").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }.associateBy { it.getString("id") }
            val far = MapStyle.farRoads(layers.keys)
            assertTrue(far.containsAll(MapStyle.ROAD_LAYERS.toList()))
            for (id in far) {
                val near = layers["$id-vicino"]!!
                assertEquals(if (id == "sterrate") MapStyle.TRACK_SOURCE else MapStyle.ROAD_SOURCE, near.getString("source"))
                assertEquals("${style.name}, $id", layers[id]!!.getJSONObject("paint").toString(), near.getJSONObject("paint").toString())
            }
        }
    }

    @Test
    fun iconsMoveOffTheWideRoads() {
        val road = listOf(street(at(-100.0, 0.0), at(100.0, 0.0), size = RoadWidths.MAIN))
        val moved = RoadShapes(45.5).offTheRoad(listOf(at(0.0, 2.0), at(0.0, 80.0)), road, emptyList(), emptyList(), listOf(16.0), 45.5)
        val clear = (RoadWidths.main.at(16.0) / 2 + 12) * Geo.metersPerDp(16.0, 45.5)
        assertTrue("${meters(moved[0], at(0.0, 0.0))} m", meters(moved[0], at(0.0, 0.0)) >= clear)
        assertEquals(0.0, meters(moved[1], at(0.0, 80.0)), 0.1)
    }

    @Test
    fun thePictureLastsUntilTheCarHasMoved() {
        val view = RoadPicture.View(at(0.0, 0.0), 0.0, 16.0, 170.0, round = true)
        val tile = RoadTile(emptyList(), emptyList(), emptyList(), listOf(street(at(0.0, -300.0), at(0.0, 300.0))))
        val p = RoadPicture.of(view, listOf(tile), TripLine(listOf(at(0.0, -300.0), at(0.0, 300.0)), tile.drawn), 300.0, 600.0, true, emptyList(), emptyList(), emptyList())
        assertEquals(1, p.ridden.size)
        assertTrue(p.covers(view.copy(car = at(0.0, 20.0), zoom = 16.05)))
        assertFalse(p.covers(view.copy(car = at(0.0, 80.0))))
        assertFalse(p.covers(view.copy(zoom = 16.2)))
        assertFalse(p.covers(view.copy(round = false)))
        // Tutto quello che si vede è dentro il disegno, anche dopo aver fatto la strada concessa.
        val far = Geo.distance(view.middle.lat, view.middle.lon, view.car.lat, view.car.lon)
        assertTrue(view.reachM >= 170 + 0.3 * 170 && far < view.reachM)
    }

    @Test
    fun aroundABlockTheRoadBehindHasNoStrayPiece() {
        // Si scende a est, si esce dalla vista, si risale fino all'auto: la discesa è di nuovo in vista, ma non è la strada appena dietro.
        val path = listOf(at(100.0, 200.0), at(100.0, -205.0), at(0.0, -205.0), at(0.0, 300.0))
        val line = TripLine(path, path.zipWithNext { a, b -> street(a, b) })
        val done = 405.0 + 100 + 205
        val view = RoadPicture.View(line.at(done), 0.0, 16.0, 170.0, round = true)
        val p = RoadPicture.of(view, emptyList(), line, done, line.length, true, emptyList(), emptyList(), emptyList())
        val points = p.ridden.flatMap { it.points }
        assertTrue(points.isNotEmpty() && points.all { meters(it, LL(it.lat, at(0.0, 0.0).lon)) < 5 })
        assertTrue("arriva fuori dalla vista", points.maxOf { meters(it, view.middle) } > view.reachM)
    }

    @Test
    fun aroundASmallBlockTheRoadBehindIsWhole() {
        // Un isolato di 130 per 120 m girato tutto: si vede intero, e la strada non può interrompersi a metà di un lato.
        val path = listOf(at(0.0, -400.0), at(0.0, 120.0), at(130.0, 120.0), at(130.0, 0.0), at(1.0, 0.0), at(1.0, 300.0))
        val line = TripLine(path, path.zipWithNext { a, b -> street(a, b) })
        for (round in listOf(true, false)) for (more in 0..100 step 20) {
            val done = 520.0 + 130 + 120 + 129 + more
            val view = RoadPicture.View(line.at(done), 0.0, 16.0, 170.0, round)
            val start = RoadPicture.of(view, emptyList(), line, done, line.length, true, emptyList(), emptyList(), emptyList()).ridden.first().points.first()
            // Lo stesso davanti, con il giro ancora da fare.
            val before = RoadPicture.View(line.at(300.0 + more), 0.0, 16.0, 170.0, round)
            val stop = RoadPicture.of(before, emptyList(), line, 300.0 + more, line.length, true, emptyList(), emptyList(), emptyList()).ridden.last().points.last()
            assertTrue("$round $more: finisce a ${meters(stop, path.last())} m dall'arrivo", meters(stop, path.last()) < 1 || meters(stop, before.middle) > before.reachM)
            assertTrue("$round $more: parte a ${meters(start, view.middle)} m dal centro", meters(start, view.middle) > view.reachM)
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

    /** Accendere un'opzione e poi spegnerla non deve lasciare niente di diverso, in nessuno stile. */
    @Test
    fun turningAnOptionOnAndOffGivesTheSameMap() {
        for (style in RadarStyle.ALL) for (o in MapStyle.Option.MENU) {
            val before = if (o == MapStyle.Option.BUILDINGS) MapStyle.Option.DEFAULT - MapStyle.Option.HEIGHTS else MapStyle.Option.DEFAULT
            val once = MapStyle.Option.toggle(before, o)
            assertTrue("${style.name}, $o", MapStyle.build(style, MapStyle.Detail.MED, once) != MapStyle.build(style, MapStyle.Detail.MED, before))
            assertEquals("${style.name}, $o", MapStyle.build(style, MapStyle.Detail.MED, before), MapStyle.build(style, MapStyle.Detail.MED, MapStyle.Option.toggle(once, o)))
        }
        // "Percorso in risalto" cambia anche la mappa già a schermo, e spegnendolo rimette icone, scritte e velo ai valori dello stile: pieni e spento.
        val layers = JSONObject(MapStyle.build(RadarStyle.ALL[0], MapStyle.Detail.MED, MapStyle.Option.entries.toSet())).getJSONArray("layers")
            .let { l -> (0 until l.length()).associate { l.getJSONObject(it).let { x -> x.getString("id") to x.optJSONObject("paint") } } }
        for (id in listOf("poi-fuel", "poi-parking", "cartelli", "scritte-vie")) assertTrue(id, id in layers && layers[id]?.has("icon-opacity") != true && layers[id]?.has("text-opacity") != true)
        assertEquals(0, layers[MapStyle.VEIL_LAYER]!!.getInt("background-opacity"))
        assertEquals(0, layers[MapStyle.DIM_ISLANDS]!!.getInt("fill-opacity"))
    }

    /** Il bordo scuro c'è in ogni stile, anche dove le strade brillano, e da vicino resta sottile mentre la strada si allarga. */
    @Test
    fun everyStyleHasAThinDarkEdge() {
        assertEquals(RoadWidths.street.at(15.9) / 2, RoadWidths.edge(15.9), 0.01)
        assertEquals(RoadWidths.edge(16.2), RoadWidths.edge(18.0), 0.0)
        for (style in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(style)).getJSONArray("layers").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }
            val dark = String.format("#%06x", style.roadOutline and 0xFFFFFF)
            for (id in listOf("via-bordo", "principale-bordo", "veloce-bordo"))
                assertEquals("${style.name}, $id", dark, layers.single { it.getString("id") == id }.getJSONObject("paint").getString("line-color"))
            val ids = layers.map { it.getString("id") }
            // Il bordo ripassato sta sopra le strade più piccole e sotto la sua.
            assertTrue(ids.indexOf("orlo-1") < ids.indexOf("principale") && ids.indexOf("orlo-1") > ids.indexOf("via"))
            val order = listOf("veloce", "orlo-3", "imbocco", "strada").map(ids::indexOf)
            assertTrue("$order", order.first() >= 0 && order == order.sorted())
            // Le rampe sotto a tutte le strade in cui entrano.
            assertTrue(ids.indexOf("veloce-rampa") in 0 until ids.indexOf("via"))
            // I loro raccordi: un livello per grandezza, sopra la sua rampa e sotto la rampa più grande. Insieme si vedrebbe il contorno di quelli più piccoli.
            val ramps = listOf("via-rampa", "raccordi-via-rampa", "principale-rampa", "raccordi-principale-rampa", "veloce-rampa", "raccordi-veloce-rampa", "via").map(ids::indexOf)
            assertTrue("$ramps", ramps.first() >= 0 && ramps == ramps.sorted())
            assertTrue(layers.filter { it.getString("id").startsWith("raccordi-") && it.getString("id").endsWith("-rampa") }.all { "\"tipo\"" in it.getJSONArray("filter").toString() })
        }
    }

    /** Una via che corre attaccata alla strada del percorso resta divisa da un bordo, che si apre dove le due si collegano. */
    @Test
    fun aRoadBesideTheTripKeepsAnEdgeBetweenThem() {
        val z = 16.5
        val ours = street(at(-150.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN)
        fun made(vararg others: DrawnRoad) = RoadShapes(45.5).build(listOf(ours) + others, emptyList(), at(0.0, 0.0), z, 250.0, 250.0, ours.points,
            listOf(RoadShapes.Ridden(ours.points, RoadWidths.MAIN)))
        fun mouths(s: RoadShapes.Shapes) = s.mouths.filter { it.with == RoadShapes.RIDDEN && it.road.size == RoadWidths.STREET }
        val beside = street(at(-80.0, 10.0), at(80.0, 10.0))
        // Il bordo della strada del viaggio si ripassa intero dove c'è l'altra, e niente lo apre.
        val whole = made(beside)
        assertTrue(whole.borders.single { it.with == RoadShapes.RIDDEN && it.foot[0].lat > at(0.0, 0.0).lat }.let { DemoRoute.length(it.foot) } in 160.0..190.0)
        assertTrue(mouths(whole).isEmpty())
        // Dove si collegano si apre, e solo lì.
        val linked = mouths(made(beside, street(at(0.0, 0.0), at(0.0, 10.0))))
        assertEquals(1, linked.size)
        for (p in linked.flatMap { it.points }) assertTrue(meters(p, at(0.0, 0.0)) < 25)
        // Una strada di traverso, o l'altra carreggiata, che è la stessa strada: basta il bordo di tutte, che sta sotto e si apre da solo.
        for (other in listOf(street(at(0.0, 0.0), at(0.0, 80.0)), street(at(-80.0, 10.0), at(80.0, 10.0), size = RoadWidths.MAIN)))
            made(other).let { assertTrue(it.borders.isEmpty() && it.mouths.isEmpty()) }
        // Con una via accanto da un lato e l'altra carreggiata dall'altro il bordo si ripassa, ma non in mezzo alle carreggiate.
        val twin = street(at(-80.0, -10.0), at(80.0, -10.0), size = RoadWidths.MAIN)
        assertTrue(made(beside, twin).mouths.filter { it.road.size == RoadWidths.MAIN }.sumOf { DemoRoute.length(it.points) } > 150)
    }

    /** Lo stesso per una via appena più in là, con in mezzo uno spazio così stretto che si riempie: se no le due strade sembrerebbero una sola. */
    @Test
    fun theEdgeStaysWholeWhereTheGapBesideTheTripIsFilled() {
        val z = 16.5
        val mpd = Geo.metersPerDp(z, 45.5)
        val ours = street(at(-150.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN)
        val apart = (RoadWidths.main.at(z) / 2 + RoadWidths.street.at(z) / 2 + RoadWidths.edge(z) * 1.2) * mpd
        fun edges(length: Double) = RoadShapes(45.5).build(listOf(ours, street(at(-length / 2, apart), at(length / 2, apart))), emptyList(), at(0.0, 0.0), z, 250.0, 250.0,
            ours.points, listOf(RoadShapes.Ridden(ours.points, RoadWidths.MAIN))).borders.filter { it.with == RoadShapes.RIDDEN && it.foot[0].lat > at(0.0, 0.0).lat }.sumOf { DemoRoute.length(it.foot) }
        assertTrue(edges(160.0) in 150.0..190.0)
        // Se si sfiorano per poco, in mezzo resterebbe un segno da solo.
        assertEquals(0.0, edges(40.0), 0.0)
    }

    /** Accanto a una stradina il bordo della strada del viaggio c'è a tutti gli ingrandimenti, anche se la stradina ci sbocca: se no si aprirebbe e si chiuderebbe. */
    @Test
    fun theEdgeBesideALaneStaysAtEveryZoom() {
        val still = Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5)
        val ours = street(at(-150.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN)
        for (more in listOf(0.0, 0.6)) for (joins in listOf(false, true)) {
            val apart = (RoadWidths.ridden.at(RoadShapes.STILL_ZOOM) + RoadWidths.service.at(RoadShapes.STILL_ZOOM)) / 2 * still + more
            val lane = street(*(listOfNotNull(at(-80.0, 0.0).takeIf { joins }) + listOf(at(-60.0, apart), at(60.0, apart))).toTypedArray(), size = RoadWidths.SERVICE)
            for (z in listOf(16.4, 16.7, 16.8, 16.9, 17.2)) {
                val feet = RoadShapes(45.5).build(listOf(ours, lane), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, ours.points, listOf(RoadShapes.Ridden(ours.points, RoadWidths.MAIN)))
                    .borders.filter { it.with == RoadShapes.RIDDEN && it.foot[0].lat > at(0.0, 0.0).lat }.map { it.foot }
                assertTrue("$more $joins $z", feet.sumOf { DemoRoute.length(it) } > 90)
                // Dove sbocca resta aperto tutto.
                if (joins) assertTrue("$more $z: ${meters(feet.flatten().minBy { it.lon }, at(0.0, 0.0))}", feet.flatten().none { it.lon < at(-60.0, 0.0).lon })
            }
        }
    }

    /** Uno spazio al limite resta come era nel disegno di prima, riempito o no, finché non cambia davvero. */
    @Test
    fun aSlitAtTheLimitStaysAsItWas() {
        val wide = RoadWidths.street.at(RoadShapes.STILL_ZOOM) * Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5)
        fun made(gap: Double, before: RoadShapes.Shapes? = null) = RoadShapes(45.5).build(listOf(street(at(-150.0, 0.0), at(150.0, 0.0)),
            street(at(-30.0, 0.0), at(-30.0, wide + gap), at(30.0, wide + gap), at(30.0, 0.0))), emptyList(), at(0.0, 0.0), 16.8, 250.0, 250.0, emptyList(), emptyList(), before = before?.slits)
        fun filled(s: RoadShapes.Shapes) = s.gaps.any { g -> g.points.maxOf { it.lon } > at(15.0, 0.0).lon && g.points.minOf { it.lon } < at(-15.0, 0.0).lon }
        val most = (4..90).map { it / 10.0 }.last { filled(made(it)) }
        assertTrue(filled(made(most + 0.2, made(most - 0.2))))
        assertFalse(filled(made(most - 0.2, made(most + 0.2))))
        // Da solo, o se cambia di molto, conta quanto è largo.
        assertFalse(filled(made(most + 0.2)))
        assertFalse(filled(made(most + 3, made(most - 0.2))))
        assertTrue(filled(made(most / 2, made(most + 0.2))))
    }

    /** Uno spazio che si stringe tra due strade si chiude in modo graduale: resta terreno finché ci sta, e il pezzo riempito è uno solo. */
    @Test
    fun aNarrowingGapIsFilledFromItsTip() {
        val z = 16.5
        val mpd = Geo.metersPerDp(z, 45.5)
        val wide = RoadWidths.street.at(z) * mpd
        val s = shapes(listOf(street(at(-100.0, 0.0), at(100.0, 0.0)), street(at(-100.0, wide), at(100.0, wide + 40))), z)
        val gap = s.gaps.single { c -> c.points.any { meters(it, at(-90.0, wide / 2)) < 12 } }
        // Fin dove ci sta un cerchio largo un bordo e mezzo, e un poco oltre per l'angolo, con le larghezze dell'ingrandimento fisso a cui si decide.
        val still = RoadShapes.STILL_ZOOM
        val until = ((RoadWidths.street.at(still) + RoadWidths.edge(still) / 2 * RoadShapes.GAP_EDGES) * Geo.metersPerDp(still, 45.5) - wide) / 40 * 200 - 100
        val end = gap.points.maxOf { meters(LL(it.lat, at(-100.0, 0.0).lon), it) } - 100
        assertTrue("$end, $until", end in until - 5..until + 12)
        assertTrue(s.gaps.none { c -> c.points.any { meters(it, at(80.0, wide + 10)) < 5 } })
    }

    /** Che spazi restano si decide a un ingrandimento solo: mentre la mappa si allarga niente si apre e si chiude. */
    @Test
    fun theSameGapsStayAtEveryZoom() {
        val still = Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5)
        for (gap in listOf(1.0, 2.0, 3.2, 4.2, 6.0)) {
            val apart = RoadWidths.street.at(RoadShapes.STILL_ZOOM) * still + gap
            val filled = listOf(16.2, 16.5, 16.8, 17.0, 17.2).map { z ->
                val s = shapes(listOf(street(at(-400.0, 0.0), at(400.0, 0.0)), street(at(-400.0, apart), at(400.0, apart))), z)
                s.gaps.sumOf { g -> g.points.maxOf { meters(LL(it.lat, at(-200.0, 0.0).lon), it) } - g.points.minOf { meters(LL(it.lat, at(-200.0, 0.0).lon), it) } } > 80
            }
            assertEquals("$gap $filled", 1, filled.toSet().size)
            assertEquals("$gap", gap < 3.5, filled[0])
        }
    }

    /** Tra due carreggiate veloci uno spazio di mezzo isolato si riempie anche un po' più largo che tra due vie: lì sembra un trattino nell'asfalto. */
    @Test
    fun aSlitBetweenFastRoadsIsFilledEvenIfALittleWider() {
        val still = Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5)
        /** Il più largo che si riempie, in metri di terreno, tra due strade parallele che si uniscono ai due capi. */
        fun widest(size: Int, line: RoadWidths.Table, long: Double): Double {
            val wide = line.at(RoadShapes.STILL_ZOOM) * still
            return (4..90).map { it / 10.0 }.last { gap ->
                val apart = wide + gap
                val end = long / 2 + wide / 2
                val s = shapes(listOf(street(at(-200.0, 0.0), at(200.0, 0.0), size = size),
                    street(at(-end, 0.0), at(-end, apart), at(end, apart), at(end, 0.0), size = size)))
                s.gaps.any { g -> g.points.maxOf { it.lon } > at(long / 3, 0.0).lon && g.points.minOf { it.lon } < at(-long / 3, 0.0).lon }
            }
        }
        val fast = widest(RoadWidths.FAST, RoadWidths.fast, 45.0)
        val street = widest(RoadWidths.STREET, RoadWidths.street, 45.0)
        assertTrue("$fast, $street", fast > street * 1.6)
        // Uno più lungo divide davvero due strade, e resta anche se è un po' più stretto.
        val long = widest(RoadWidths.FAST, RoadWidths.fast, 100.0)
        assertTrue("$long, $fast", long < fast * 0.85)
    }

    /** Più da vicino due strade che si toccavano si staccano appena: il filo di terreno che si apre in mezzo si riempie tutto, da un ciglio all'altro. */
    @Test
    fun roadsThatOnlyJustComeApartHaveNoDarkThreadBetweenThem() {
        val z = 17.2
        val wide = { zoom: Double -> RoadWidths.main.at(zoom) * Geo.metersPerDp(zoom, 45.5) }
        val apart = wide(RoadShapes.STILL_ZOOM) - 0.3
        assertTrue(apart > wide(z) + 1)
        val s = shapes(listOf(street(at(-60.0, 0.0), at(60.0, 0.0), size = RoadWidths.MAIN), street(at(-60.0, apart), at(60.0, apart), size = RoadWidths.MAIN)), z)
        fun inside(p: LL) = s.gaps.any { g -> g.points.zipWithNext().count { (a, b) -> a.lat > p.lat != b.lat > p.lat && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon } % 2 == 1 }
        for (x in listOf(-50.0, -20.0, 0.0, 33.0, 50.0)) for (y in listOf(wide(z) / 2 + 0.05, apart / 2, apart - wide(z) / 2 - 0.05)) assertTrue("$x, $y", inside(at(x, y)))
        // Accanto alle strade, fuori, il terreno resta.
        for (y in listOf(-wide(z) / 2 - 0.5, apart + wide(z) / 2 + 0.5)) assertFalse(inside(at(0.0, y)))
    }

    /** La fessura tra una strada e la stradina che le corre accanto è della stradina: del colore della strada, il ciglio di questa verrebbe a dentini. */
    @Test
    fun theSlitBesideALaneIsNotFilledLikeTheRoad() {
        val z = 17.0
        val still = { w: RoadWidths.Table -> w.at(RoadShapes.STILL_ZOOM) * Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5) }
        val y = (still(RoadWidths.main) + still(RoadWidths.service)) / 2
        for (slit in listOf(0.1, 0.2, 0.4, 0.6)) for (long in listOf(3.0, 8.0, 15.0)) {
            // Si apre appena, e solo per un pezzo.
            val s = shapes(listOf(street(at(-60.0, 0.0), at(60.0, 0.0), size = RoadWidths.MAIN),
                street(at(-60.0, y - 2.0), at(-long / 2 - 5, y - 2.0), at(-long / 2, y + slit), at(long / 2, y + slit), at(long / 2 + 5, y - 2.0), at(60.0, y - 2.0), size = RoadWidths.SERVICE)), z)
            assertTrue("$slit, $long", s.gaps.none { it.size > RoadWidths.SERVICE })
        }
    }

    /** Un ponte che passa sopra al viaggio ha il bordo anche lì, da tutti e due i lati; dove invece le due strade si incrociano no. */
    @Test
    fun aBridgeOverTheTripKeepsItsEdge() {
        val ours = street(at(0.0, -100.0), at(0.0, 100.0))
        fun over(vararg roads: DrawnRoad) = RoadShapes(45.5).build(roads.toList() + ours, emptyList(), at(0.0, 0.0), 17.0, 250.0, 250.0, ours.points, listOf(RoadShapes.Ridden(ours.points, RoadWidths.STREET))).railsOver
        fun bridge(size: Int, ramp: Boolean = false, vararg p: LL) = DrawnRoad(p.toList(), size, half = false, ramp = ramp, tunnel = false, private = false, bridge = true, layer = 1)
        val wide = RoadWidths.ridden.at(17.0) * Geo.metersPerDp(17.0, 45.5)
        for (b in listOf(bridge(RoadWidths.MAIN, false, at(-60.0, 0.0), at(60.0, 0.0)), bridge(RoadWidths.STREET, false, at(-60.0, 0.0), at(60.0, 0.0)), bridge(RoadWidths.FAST, true, at(-60.0, -10.0), at(60.0, 10.0)))) {
            val rails = over(b)
            assertEquals(2, rails.size)
            for (r in rails) assertTrue(DemoRoute.length(r) > wide)
        }
        assertTrue(over(street(at(-60.0, 0.0), at(60.0, 0.0), size = RoadWidths.MAIN)).isEmpty())
        assertTrue(over(bridge(RoadWidths.MAIN, false, at(-60.0, 0.0), at(0.0, 0.0)), bridge(RoadWidths.MAIN, false, at(0.0, 0.0), at(60.0, 0.0))).isEmpty())
    }

    /** Tra le due carreggiate di un ponte, dove lo spazio è così stretto che si riempie, non c'è nessun bordo: solo ai lati di fuori. */
    @Test
    fun aBridgeWithTwoCarriagewaysHasNoEdgeInTheMiddle() {
        val z = 17.0
        val ours = street(at(0.0, -100.0), at(0.0, 100.0))
        val wide = RoadWidths.of(RoadWidths.MAIN).at(z) * RoadWidths.half(z) * Geo.metersPerDp(z, 45.5)
        fun bridge(y: Double) = DrawnRoad(listOf(at(-60.0, y), at(60.0, y)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        fun rails(apart: Double) = RoadShapes(45.5).build(listOf(bridge(-apart / 2), bridge(apart / 2), ours), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, ours.points,
            listOf(RoadShapes.Ridden(ours.points, RoadWidths.STREET))).let { it.rails + it.railsOver }.map { r -> (r[r.size / 2].lat - 45.5) * 111_320 }
        val close = rails(wide + 3)
        assertTrue("$close", close.isNotEmpty() && close.all { Math.abs(it) > wide * 0.8 })
        // Due ponti lontani hanno ognuno i suoi.
        assertTrue(rails(wide + 25).count { Math.abs(it) < 12.5 } >= 2)
    }

    private fun bridge(vararg p: LL, ramp: Boolean = false, half: Boolean = true) =
        DrawnRoad(p.toList(), RoadWidths.MAIN, half, ramp, tunnel = false, private = false, bridge = true, layer = 1)

    /** Due ponti affiancati a pochi metri, sopra una strada del loro stesso colore: in mezzo resterebbero solo due trattini scuri. */
    @Test
    fun twoCloseBridgesOverARoadOfTheirColourHaveNoDashesBetween() {
        val z = 17.07
        val wide = RoadWidths.of(RoadWidths.MAIN).at(z) * RoadWidths.half(z) * Geo.metersPerDp(z, 45.5)
        fun rails(apart: Double, size: Int) = shapes(listOf(-apart / 2, apart / 2).map { bridge(at(-90.0, it), at(90.0, it)) } + street(at(0.0, -100.0), at(0.0, 100.0), size = size), z)
            .rails.map { r -> (r[r.size / 2].lat - 45.5) * 111_320 }
        val same = rails(wide + 5, RoadWidths.MAIN)
        assertEquals("$same", 2, same.size)
        assertTrue("$same", same.all { Math.abs(it) > wide })
        // Se sono lontani in mezzo si vede la strada di sotto, e il bordo ci vuole.
        assertEquals(4, rails(wide + 12, RoadWidths.MAIN).size)
    }

    /** Il bordo del ponte attraversa tutta la strada di sotto, anche se lì sotto due strade si uniscono o una corre quasi come il ponte. */
    @Test
    fun theEdgeOfABridgeIsWholeOverAJunction() {
        val z = 17.07
        val roads = listOf(bridge(at(-90.0, 0.0), at(60.0, 0.0)), street(at(-6.0, -90.0), at(-6.0, -10.0), at(-6.0, 90.0), half = true), street(at(6.0, 90.0), at(6.0, -15.0), at(6.0, -90.0), half = true),
            street(at(-6.0, -10.0), at(6.0, -6.0), half = true, ramp = true))
        val south = shapes(roads, z).rails.filter { it[0].lat < 45.5 }
        assertEquals(1, south.size)
        assertTrue(DemoRoute.length(south[0]) > 18)
    }

    /** Le strade come le disegna l'app, scostate dove due carreggiate si unirebbero: per ognuna i punti in metri. */
    private fun apart(roads: List<DrawnRoad>, zoom: Double = 16.0) =
        RoadLines.of(roads, at(0.0, 0.0), 300.0, zoom).roads.map { r -> r.points.map { p -> (p.lon - 9.1) * 111_320 * Math.cos(Math.toRadians(45.5)) to (p.lat - 45.5) * 111_320 } }

    /** A che altezza passa una strada, a [x] metri dal centro. */
    private fun List<Pair<Double, Double>>.y(x: Double) = zipWithNext().first { (a, b) -> x in minOf(a.first, b.first)..maxOf(a.first, b.first) && a.first != b.first }.let { (a, b) -> a.second + (b.second - a.second) * (x - a.first) / (b.first - a.first) }

    /** Quanto è larga una carreggiata di una strada principale. */
    private fun lane(zoom: Double = 16.0) = RoadWidths.of(RoadWidths.MAIN).at(zoom) * RoadWidths.half(zoom) * Geo.metersPerDp(zoom, 45.5)

    private fun carriageway(vararg p: LL) = street(*p, size = RoadWidths.MAIN, half = true)

    /** Uno spartitraffico corto resta se finisce a due incroci, dove la strada può cambiare larghezza. A metà di una via senza incroci sarebbe una pancia. */
    @Test
    fun aShortMedianStaysBetweenTwoCrossings() {
        val wide = lane()
        val y = wide / 2 - 1.5
        // Più vicine di così le due linee dei dati sono una strada sola.
        val side = listOf(at(-250.0, 2.4), at(-40.0, 2.4), at(-25.0, y), at(25.0, y), at(40.0, 2.4), at(250.0, 2.4))
        val block = listOf(carriageway(*side.map { LL(91.0 - it.lat, it.lon) }.toTypedArray()), carriageway(*side.reversed().toTypedArray()))
        fun space(l: List<DrawnRoad>) = apart(l).let { it[1].y(0.0) - it[0].y(0.0) } - wide
        val crossings = listOf(-40.0, 40.0).flatMap { listOf(street(at(it, -150.0), at(it, -2.4)), street(at(it, 2.4), at(it, 150.0))) }
        assertTrue("${space(block)}", space(block) < 0)
        assertTrue("${space(block + crossings)}", space(block + crossings) > 1)
    }

    /** Se una carreggiata è ferma contro la strada che ha accanto, si scosta di più l'altra. */
    @Test
    fun theFreeCarriagewayMovesForTheBlockedOne() {
        val wide = lane()
        val y = wide / 2 - 4.0
        val one = carriageway(at(-280.0, -y), at(280.0, -y))
        val two = carriageway(at(280.0, y), at(-280.0, y))
        val beside = carriageway(at(-280.0, -y - wide), at(280.0, -y - wide))
        val alone = apart(listOf(one, two))
        val stuck = apart(listOf(one, two, beside))
        assertTrue("${stuck[1].y(0.0)} ${alone[1].y(0.0)}", stuck[1].y(0.0) > alone[1].y(0.0) + 0.5)
        assertTrue("${stuck.map { it.y(0.0) }}", stuck[1].y(0.0) - stuck[0].y(0.0) > wide + 2)
    }

    /** Una strada si scosta di fianco, mai lungo se stessa: gli incroci e le curve resterebbero indietro. */
    @Test
    fun aCarriagewayNeverSlidesAlongItself() {
        val y = lane() / 2 - 2.5
        val one = (-140..140 step 7).map { at(it.toDouble(), -y + abs(it) * 0.1) }
        val two = (-140..140 step 7).map { at(-it.toDouble(), y + abs(it) * 0.1) }
        // Il punto dove la strada piega resta dov'era, e così i due capi.
        for (r in apart(listOf(carriageway(*one.toTypedArray()), carriageway(*two.toTypedArray())))) {
            assertEquals(0.0, r.minByOrNull { it.second }!!.first, 1.0)
            assertEquals(-140.0, r.minOf { it.first }, 1.0)
            assertEquals(140.0, r.maxOf { it.first }, 1.0)
        }
    }

    /** Un viadotto diviso può sporgere un poco sulla strada a terra che gli corre accanto, se no resta senza spartitraffico; e il suo bordo si vede anche lì. */
    @Test
    fun aViaductMayOverhangTheRoadBesideIt() {
        val wide = lane()
        val y = wide / 2 - 2.5
        // Una strada a terra per parte, già attaccata al bordo del viadotto.
        fun beside(more: Double) = listOf(-1, 1).map { street(at(-280.0, it * (y + wide + more)), at(280.0, it * (y + wide + more)), size = RoadWidths.MAIN, half = true) }
        fun viaduct(y: Double) = listOf(bridge(at(-280.0, -y), at(280.0, -y)), bridge(at(280.0, y), at(-280.0, y)))
        // Dall'altra parte ne ha un'altra: non può farsi più in là lei.
        val drawn = apart(viaduct(y) + beside(0.0) + beside(wide))
        assertTrue("${drawn.map { it.y(0.0) }}", drawn[1].y(0.0) - drawn[0].y(0.0) > wide + 1.5)
        fun rails(more: Double) = shapes(viaduct(wide / 2 + 3) + beside(5.5 + more), 16.0).rails.map { r -> abs(r[r.size / 2].lat - 45.5) * 111_320 }
        assertEquals("${rails(-2.0)}", 2, rails(-2.0).count { it > wide + 2 })
        // Una rampa che gli si avvicina e subito se ne va non lo fa comparire: sarebbe una riga corta in mezzo all'asfalto.
        val by = -(wide * 1.5 + 1)
        val ramp = street(at(-150.0, by - 60), at(-25.0, by), at(25.0, by), at(150.0, by - 60), size = RoadWidths.MAIN, half = true)
        assertEquals(emptyList<Double>(), shapes(viaduct(wide / 2 + 3) + ramp, 16.0).rails.map(DemoRoute::length))
        // Se la strada a terra è più in là, sotto il bordo non passa niente.
        assertEquals("${rails(3.0)}", 0, rails(3.0).size)
    }

    /** Una rotonda sotto un viadotto si ripassa sotto di lui: sopra lo taglierebbe, come se fosse lassù. Se è lei a stare sopra, o se il viadotto passa più in là, come sempre. */
    @Test
    fun aRoundaboutUnderAViaductDoesNotCutIt() {
        val ring = (0..16).map { val a = 2 * PI * it / 16; at(15 * cos(a), 15 * Math.sin(a)) }.let { it.dropLast(1) + it[0] }.toTypedArray()
        fun low(x: Double, layer: Int = 1) = shapes(listOf(street(*ring, half = true), DrawnRoad(listOf(at(x, -120.0), at(x, 120.0)), RoadWidths.MAIN, false, false, tunnel = false, private = false, bridge = layer > 0, layer = layer))).let { it.rings.single().low to it.islands.single().low }
        assertEquals(true to true, low(0.0))
        assertEquals(true to true, low(18.0))
        assertEquals(false to false, low(60.0))
        assertEquals(false to false, low(0.0, layer = 0))
    }

    /** Se un viadotto diviso, aprendosi, coprirebbe la rotonda che gli sta accanto, la rotonda si sposta intera con lui. Dall'altra parte non serve. */
    @Test
    fun aRoundaboutFollowsTheViaductBesideIt() {
        val wide = lane()
        val y = wide / 2 - 2.5
        fun ring(at: Double) = street(*(0..16).map { val a = 2 * PI * (it % 16) / 16; at(14 * cos(a), at + 14 * Math.sin(a)) }.toTypedArray(), half = true)
        fun moved(at: Double, open: Boolean) = apart(listOf(ring(at), bridge(at(-280.0, -y), at(280.0, -y))) + (if (open) listOf(bridge(at(280.0, y), at(-280.0, y))) else emptyList()))[0].let { r -> (r.minOf { it.second } + r.maxOf { it.second }) / 2 - at }
        assertTrue("${moved(-14.0, true)}", moved(-14.0, true) < -1)
        assertTrue("${moved(14.0, true)}", moved(14.0, true) > 1)
        assertEquals(0.0, moved(-60.0, true), 0.05)
    }

    /** Una rotonda piccola si sposta quanto cresce il viadotto, anche più della metà della sua strada: se no ne resterebbe una scheggia. */
    @Test
    fun aSmallRoundaboutIsNotLostUnderAWiderViaduct() {
        val y = 3.5
        val ring = street(*(0..16).map { val a = 2 * PI * (it % 16) / 16; at(9 * cos(a), -11 + 9 * Math.sin(a)) }.toTypedArray(), half = true)
        val drawn = apart(listOf(ring, bridge(at(-280.0, -y), at(280.0, -y)), bridge(at(280.0, y), at(-280.0, y))))
        val middle = drawn[0].let { r -> (r.minOf { it.second } + r.maxOf { it.second }) / 2 }
        val half = RoadWidths.drawn(ring, 16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        val edge = drawn[1].y(0.0) - lane() / 2
        // Il centro dell'isola resta fuori dal viadotto, com'è davvero, e l'isola non è una scheggia.
        assertTrue("$middle $edge $half", middle + 9 - half < edge + 0.5)
    }

    /**
     * Quando la rotonda si sposta con il viadotto, chi ci arriva si sposta insieme a lei: attaccandosi al punto più vicino a dov'era prima le passerebbe
     * attraverso, sopra all'isola. E di una piccola si vede tutta l'isola, non un morso nel viadotto.
     */
    @Test
    fun aRoadStillMeetsTheRoundaboutThatMovedWithTheViaduct() {
        val y = 3.5
        fun spot(k: Int) = (2 * PI * (k % 16) / 16).let { a -> 8 * cos(a) to 8 * Math.sin(a) }
        val ring = street(*(0..16).map { k -> spot(k).let { at(it.first, it.second - 13) } }.toTypedArray(), half = true)
        for (k in 9..15) {
            val (x, z) = spot(k)
            val drawn = apart(listOf(ring, bridge(at(-280.0, -y), at(280.0, -y)), bridge(at(280.0, y), at(-280.0, y)), street(at(x * 14, z * 14 - 13), at(x, z - 13))))
            val middle = drawn[0].let { r -> (r.minOf { it.second } + r.maxOf { it.second }) / 2 }
            // La strada che arriva resta fuori dall'anello fino al suo capo.
            val near = drawn[3].zipWithNext().minOf { (a, b) -> (0..20).minOf { t -> Math.hypot(a.first + (b.first - a.first) * t / 20, a.second + (b.second - a.second) * t / 20 - middle) } }
            assertTrue("$k: $near", near > 6)
            assertTrue("$k: $middle", drawn[1].y(0.0) - lane() / 2 - middle > 8 * 0.52)
        }
    }

    /** Una superstrada, una rampa che le corre accanto per [long] metri a [by] metri, e il ponte su cui sale: i primi due sono la carreggiata e la rampa. */
    private fun rampUp(by: Double = 13.0, long: Double = 180.0, over: Int = RoadWidths.MAIN, layer: Int = 0): List<DrawnRoad> {
        val y = -6.5
        fun fast(vararg p: LL) = street(*p, size = RoadWidths.FAST, half = true)
        return listOf(fast(at(-280.0, y), at(280.0, y)),
            DrawnRoad(listOf(at(-60.0 - long, y), at(-20.0 - long, y - by), at(-20.0, y - by), at(0.0, y - by - 4)), RoadWidths.FAST, true, ramp = true, tunnel = false, private = false, bridge = layer > 0, layer = layer),
            fast(at(280.0, -y), at(-280.0, -y)),
            DrawnRoad(listOf(at(0.0, -200.0), at(0.0, y - by - 4), at(0.0, 200.0)), over, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1))
    }

    /** Una rampa che, larga come le altre, sarebbe tutt'uno con la sua strada, e il ponte su cui sale sembrerebbe un incrocio: più stretta, si riconosce. */
    @Test
    fun aRampOntoABridgeIsNotPartOfTheRoadBelow() {
        val z = 15.918
        for (layer in 0..1) {
            val roads = Ramps.slim(rampUp(layer = layer))
            assertEquals(listOf(false, true, false, false), roads.map { it.slim })
            fun ground(l: List<DrawnRoad>, x: Double) = apart(l, z).let { it[0].y(x) - it[1].y(x) } - (RoadWidths.drawn(l[0], z) + RoadWidths.drawn(l[1], z)) / 2 * Geo.metersPerDp(z, 45.5)
            for (x in listOf(-140.0, -110.0, -80.0)) {
                assertTrue("$layer $x ${ground(roads, x)}", ground(roads, x) > 3)
                assertTrue("$layer $x ${ground(rampUp(layer = layer), x)}", ground(rampUp(layer = layer), x) < 1)
            }
            // La superstrada non si muove, e la rampa finisce ancora sotto il ponte.
            assertEquals(apart(rampUp().filterIndexed { i, _ -> i != 1 }, z)[0].y(-100.0), apart(roads, z)[0].y(-100.0), 0.3)
            assertEquals(0.0, apart(roads, z)[1].last().first, 2.0)
        }
    }

    /** Scostandosi non spinge via la rampa che ha dall'altra parte: occupa solo lo spazio libero. */
    @Test
    fun aSlimRampTakesOnlyTheFreeRoom() {
        val z = 15.918
        val outer = street(at(-280.0, -36.0), at(-15.0, -36.0), size = RoadWidths.FAST, half = true, ramp = true)
        val roads = Ramps.slim(rampUp()) + outer
        assertTrue(roads[1].slim)
        val drawn = apart(roads, z)
        // Le tre strade si fanno il solito posto, con un bordo tra una e l'altra. Il terreno in più, che lì non c'è, la rampa non se lo prende.
        val side = (RoadWidths.drawn(roads[1], z) + RoadWidths.drawn(outer, z)) / 2 * Geo.metersPerDp(z, 45.5)
        for (x in listOf(-140.0, -110.0, -80.0)) {
            assertEquals("$x", 13.0, drawn[0].y(x) - drawn[1].y(x), 1.0)
            assertTrue("$x", drawn[1].y(x) - drawn[4].y(x) in side..side + 4)
        }
    }

    /** Dove si unisce alla sua strada ci arriva piano, a ogni velocità: se no farebbe un gomito. */
    @Test
    fun aSlimRampMeetsItsRoadGently() {
        for (z in listOf(16.604, 15.918, 15.36, 14.758)) {
            val ramp = apart(Ramps.slim(rampUp()), z)[1]
            val steep = (-230..-110).maxOf { x -> abs(ramp.y(x + 5.0) - ramp.y(x - 5.0)) / 10 }
            assertTrue("$z: $steep", steep < 0.5)
        }
    }

    /** Lo spazio che si è fatta accanto resta vuoto, anche da più lontano dove è appena più stretto: riempito a metà sembrerebbe un graffio. */
    @Test
    fun theRoomBesideASlimRampStaysEmpty() {
        for (z in listOf(16.604, 15.918, 15.36, 14.758, 14.306)) for (layer in 0..1) {
            val roads = RoadLines.of(Ramps.slim(rampUp(layer = layer)), at(0.0, 0.0), 300.0, z).roads
            val (road, ramp) = roads.take(2).map { r -> r.points.map { (it.lon - 9.1) * 111_320 * cos(Math.toRadians(45.5)) to (it.lat - 45.5) * 111_320 } }
            val half = roads.take(2).map { RoadWidths.drawn(it, z) / 2 * Geo.metersPerDp(z, 45.5) }
            val gaps = shapesOf(roads, z).gaps
            for (x in -230..-20) {
                val low = ramp.y(x + 0.5) + half[1]; val high = road.y(x + 0.5) - half[0]
                if (high - low < 2.5) continue
                val middle = at(x + 0.5, (low + high) / 2)
                assertTrue("$z $layer $x", gaps.none { g -> g.points.zipWithNext().count { (a, b) -> a.lat > middle.lat != b.lat > middle.lat && middle.lon < (b.lon - a.lon) * (middle.lat - a.lat) / (b.lat - a.lat) + a.lon } % 2 == 1 })
            }
        }
    }

    /** Tutte le altre restano larghe come sono state approvate. */
    @Test
    fun theOtherRampsKeepTheirWidth() {
        fun slim(l: List<DrawnRoad>) = Ramps.slim(l).count { it.slim }
        assertEquals(1, slim(rampUp()))
        // Da un'autostrada all'altra; già lontana; accanto solo per poco; così vicina che anche nella realtà è una corsia.
        assertEquals(0, slim(rampUp(over = RoadWidths.FAST)))
        assertEquals(0, slim(rampUp(by = 30.0)))
        assertEquals(0, slim(rampUp(long = 30.0)))
        assertEquals(0, slim(rampUp(by = 10.0)))
        // Senza un ponte su cui salire.
        assertEquals(0, slim(rampUp().dropLast(1)))
    }

    /** Il colore di una strada è largo quanto il suo bordo: il bordo lo calcola l'app, il colore lo stile. */
    @Test
    fun aRoadIsPaintedAsWideAsItsEdgesSay() {
        val style = JSONObject(MapStyle.build(RadarStyle.ALL[0], MapStyle.Detail.entries.last(), MapStyle.Option.entries.toSet()))
        val layers = style.getJSONArray("layers").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }.filter { it.optString("source") == MapStyle.ROAD_SOURCE && it.getString("type") == "line" }
        for ((size, name) in listOf(RoadWidths.STREET to "via", RoadWidths.MAIN to "principale", RoadWidths.FAST to "veloce")) for (ramp in listOf(false, true)) for (half in listOf(false, true)) for (slim in listOf(false, true)) {
            if (slim && (!ramp || size == RoadWidths.STREET)) continue
            val road = street(at(0.0, 0.0), at(9.0, 0.0), size = size, half = half, ramp = ramp).let { if (slim) it.slim() else it }
            val tags = listOfNotNull("class" to MapStyle.roadClass(size), if (ramp) "ramp" to 1 else null, if (half) "oneway" to 1 else null, if (slim) "stretta" to true else null).toMap()
            val paints = layers.filter { it.getString("id").let { i -> i.startsWith(name + (if (ramp) "-rampa" else "")) && "bordo" !in i } }
            assertTrue(paints.isNotEmpty())
            for (p in paints) for (z in listOf(14.0, 15.0, 16.0, 17.0)) assertEquals("${p.getString("id")} $tags $z", RoadWidths.drawn(road, z), width(p.getJSONObject("paint").getJSONArray("line-width"), tags, z), 0.01)
        }
    }

    /** Il valore di un'espressione dello stile, a uno zoom preciso: solo quello che serve per le larghezze. */
    private fun width(e: JSONArray, tags: Map<String, Any>, z: Double): Double {
        fun of(x: Any?): Any = if (x !is JSONArray) x!! else when (val op = x.getString(0)) {
            "get" -> tags[x.getString(1)] ?: ""
            "has" -> x.getString(1) in tags
            "==" -> of(x.get(1)).toString() == of(x.get(2)).toString()
            "any" -> (1 until x.length()).any { of(x.get(it)) == true }
            "+" -> (1 until x.length()).sumOf { (of(x.get(it)) as Number).toDouble() }
            "*" -> (of(x.get(1)) as Number).toDouble() * (of(x.get(2)) as Number).toDouble()
            "case" -> of(x.get((1 until x.length() - 1 step 2).firstOrNull { of(x.get(it)) == true }?.plus(1) ?: (x.length() - 1)))
            "interpolate" -> (3 until x.length() step 2).first { x.getDouble(it) == z }.let { of(x.get(it + 1)) }
            else -> error(op)
        }
        return (of(e) as Number).toDouble()
    }

    /** Una strada di campagna con un nome è una via come le altre; senza, è tratteggiata, e il tratteggio comincia sul bordo della strada da cui si stacca. */
    @Test
    fun aCountryRoadIsAlwaysOnTheMap() {
        val road = street(at(-300.0, 0.0), at(300.0, 0.0))
        val z = 15.918
        fun track(vararg p: LL, size: Int = RoadWidths.TRACK) = DrawnRoad(p.toList(), size, half = false, ramp = false, tunnel = false, private = true)
        fun picture(name: Boolean, vararg tracks: DrawnRoad): RoadPicture {
            val names = if (name) listOf(NamedLine("Strada di prova", tracks[0].points)) else emptyList()
            return RoadPicture.of(RoadPicture.View(at(0.0, -40.0), 0.0, z, 150.0, true), listOf(RoadTile(emptyList(), names, emptyList(), listOf(road), tracks = tracks.toList())), null, 0.0, 0.0, false, emptyList(), emptyList(), emptyList())
        }
        fun length(l: List<List<LL>>) = l.sumOf { DemoRoute.length(it) }
        val field = track(at(0.0, 100.0), at(0.0, 0.0))
        val edge = (RoadWidths.street.at(z) + RoadWidths.edge(z)) / 2 * Geo.metersPerDp(z, 45.5)
        picture(false, field).let { p ->
            assertTrue(p.shapes.roads.none { r -> r.points.any { it.lat > at(0.0, 20.0).lat } })
            val dash = p.tracks.single()
            // Il primo tratto parte dalla strada, che nei dati è la fine, e tocca il suo bordo.
            assertEquals(edge, meters(dash.first(), at(0.0, 0.0)), 2.6)
            assertTrue(meters(dash.first(), at(0.0, 0.0)) < edge)
            assertEquals(0.0, meters(dash.last(), at(0.0, 100.0)), 0.1)
        }
        // Tra due strade comincia da tutte e due.
        picture(false, field, track(at(-60.0, 0.0), at(-60.0, 60.0), at(60.0, 60.0), at(60.0, 0.0))).tracks.let { l ->
            val near = l.filter { it.first().lat < at(0.0, edge).lat }
            assertEquals(3, near.size)
            assertEquals(100 + 240 - 3 * edge, length(l), 6.0)
        }
        // Con il suo nome, anche se privata.
        picture(true, field).let { p ->
            assertEquals(emptyList<List<LL>>(), p.tracks)
            assertTrue(p.shapes.roads.any { r -> r.size == RoadWidths.STREET && !r.quiet && r.points.any { meters(it, at(0.0, 100.0)) < 1 } })
        }
        // Asfaltata e senza nome è una stradina.
        val paved = DrawnRoad(field.points, RoadWidths.SERVICE, half = false, ramp = false, tunnel = false, private = false)
        picture(false, paved).let { p ->
            assertEquals(emptyList<List<LL>>(), p.tracks)
            assertTrue(p.nearLanes.any { r -> r.points.any { meters(it, at(0.0, 100.0)) < 1 } })
        }
    }

    /** Un viadotto che si allarga fa spostare la strada a terra che gli corre accanto: nella realtà si vede, e ne resta in vista almeno metà. */
    @Test
    fun aRoadBesideAViaductDoesNotVanishUnderIt() {
        val y = 3.5
        val viaduct = listOf(bridge(at(-280.0, -y), at(280.0, -y)), bridge(at(280.0, y), at(-280.0, y)))
        fun beside(by: Double) = apart(viaduct + street(at(-280.0, -y - by), at(280.0, -y - by), size = RoadWidths.MAIN, half = true)).let { it[0].y(0.0) - it[2].y(0.0) to it[1].y(0.0) - it[0].y(0.0) }
        val (far, open) = beside(7.0)
        assertTrue("$far", far > lane() / 2 - 0.5)
        // Si sposta lei: il viadotto resta diviso come se fosse solo.
        assertEquals(apart(viaduct).let { it[1].y(0.0) - it[0].y(0.0) }, open, 0.3)
        // Quella che corre proprio sotto resta sotto.
        assertEquals(-y - 1, apart(viaduct + street(at(-280.0, -y - 1), at(280.0, -y - 1), size = RoadWidths.MAIN, half = true))[2].y(0.0), 0.5)
    }

    /** Un viadotto sopra una rotonda le passa sopra anche in mezzo: l'isola si disegna dopo le strade, e lo taglierebbe con una riga di traverso. */
    @Test
    fun aViaductIsWholeOverTheIslandOfARoundabout() {
        val ring = street(*(0..32).map { val a = 2 * PI * (it % 32) / 32; at(40 * cos(a), 40 * Math.sin(a)) }.toTypedArray(), half = true)
        val over = shapes(listOf(ring, bridge(at(-200.0, 5.0), at(200.0, 5.0))), 17.0).bridges
        assertEquals("${over.map { DemoRoute.length(it.points) }}", 1, over.size)
        assertTrue(over[0].points.let { l -> l.minOf { it.lon } < at(-40.0, 0.0).lon && l.maxOf { it.lon } > at(40.0, 0.0).lon })
    }

    /** Le rampe si disegnano sotto alle altre strade, ma il ponte di una rampa sta sopra alla strada più piccola che gli corre accanto a terra. */
    @Test
    fun theBridgeOfARampIsOverTheSmallerRoadBesideIt() {
        fun over(size: Int) = shapes(listOf(DrawnRoad(listOf(at(-150.0, 0.0), at(150.0, 0.0)), RoadWidths.FAST, true, true, tunnel = false, private = false, bridge = true, layer = 1),
            street(at(-150.0, -9.0), at(150.0, -9.0), size = size, half = true)), 16.0).bridges.sumOf { DemoRoute.length(it.points) }
        assertTrue("${over(RoadWidths.MAIN)}", over(RoadWidths.MAIN) > 280)
        assertEquals(0.0, over(RoadWidths.FAST), 0.0)
    }

    /** Dove un viadotto cambia piano nei dati non finisce: la strada che lì gli passa sotto non è un incrocio, e il bordo sopra di lei si vede. */
    @Test
    fun theEdgeOfAViaductStaysWhereItIsCutInTheData() {
        fun part(from: Double, to: Double, layer: Int) = DrawnRoad(listOf(at(from, 0.0), at(to, 0.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = layer)
        // La stessa strada gli passa sotto due volte: dove cambia piano, e più avanti.
        fun rails(cut: Double, vararg viaduct: DrawnRoad) = shapes(viaduct.toList() + street(at(cut - 40, -40.0), at(cut + 40, 40.0), at(40.0, 40.0), at(40.0, -120.0), size = RoadWidths.MAIN, half = true), 16.0).rails
            .count { r -> r.any { abs((it.lon - at(40.0, 0.0).lon) * 78_000) < 8 } }
        assertEquals(2, rails(-100.0, part(-900.0, -100.0, 1), part(-100.0, 280.0, 2)))
        // Anche se comincia più in là di quanto si disegna, e il pezzo di prima non si conosce.
        assertEquals(2, rails(-300.0, part(-300.0, 280.0, 2)))
        // Lo stesso se è la strada a terra a interrompersi laggiù, proprio sotto al viadotto.
        val low = street(at(-300.0, 0.0), at(-200.0, 60.0), at(40.0, 60.0), at(40.0, -120.0), size = RoadWidths.MAIN, half = true)
        assertEquals(2, shapes(listOf(part(-900.0, 900.0, 2), low), 16.0).rails.count { r -> r.any { abs((it.lon - at(40.0, 0.0).lon) * 78_000) < 8 } })
    }

    /** Se la rotonda si sposta con il viadotto, le strade che ci arrivano la seguono: se no la loro punta larga spunterebbe dentro l'anello. */
    @Test
    fun aRoadStaysOnTheRoundaboutThatMoves() {
        val y = lane() / 2 - 2.5
        val ring = street(*(0..16).map { val a = 2 * PI * (it % 16) / 16; at(14 * cos(a), -14 + 14 * Math.sin(a)) }.toTypedArray(), half = true)
        val drawn = apart(listOf(ring, bridge(at(-280.0, -y), at(280.0, -y)), bridge(at(280.0, y), at(-280.0, y)), street(at(0.0, -200.0), at(0.0, -28.0))))
        assertTrue("${drawn[0].minOf { it.second }}", drawn[0].minOf { it.second } < -29)
        val (x, end) = drawn[3].last()
        assertEquals(drawn[0].minOf { it.second }, end, 1.0)
        assertEquals(0.0, x, 1.0)
    }

    /** Un'isola piccola tra tre strade si segna a ogni ingrandimento: da lontano perché le strade le facciano posto, da vicino perché non venga riempita. */
    @Test
    fun aSmallIslandIsMarkedFromNearToo() {
        fun rows(side: Double, zoom: Double): Int {
            val a = at(0.0, side * 0.58); val b = at(-side / 2, -side * 0.29); val c = at(side / 2, -side * 0.29)
            return RoadLines.of(listOf(street(at(0.0, 200.0), a), street(a, b, half = true), street(c, a, half = true), street(at(-200.0, -side * 0.29), b), street(b, c), street(c, at(200.0, -side * 0.29))), at(0.0, 0.0), 300.0, zoom).islands.size
        }
        for (z in listOf(16.0, 16.6, 17.2, 18.0)) assertTrue("$z", rows(34.0, z) > 0)
        // Se è solo il modo in cui i dati uniscono due linee non è un'isola.
        assertEquals(0, rows(8.0, 18.0))
    }

    /** Se una carreggiata si scosta, la seguono il percorso, quello nuovo che arriva prima del prossimo disegno, le frecce e i semafori. */
    @Test
    fun whatIsOnARoadMovesWithIt() {
        val y = 3.5
        val tile = RoadTile(emptyList(), emptyList(), emptyList(), listOf(street(at(-300.0, -y), at(300.0, -y), half = true), street(at(300.0, y), at(-300.0, y), half = true)))
        val view = RoadPicture.View(at(0.0, 0.0), PI / 2, 16.0, 170.0, round = true)
        fun line(from: Double) = TripLine(listOf(at(from, -y), at(300.0, -y)), tile.drawn)
        val first = line(-300.0)
        val p = RoadPicture.of(view, listOf(tile), first, 300.0, 600.0, true, emptyList(), emptyList(), emptyList())
        fun low(q: LL) = -(q.lat - 45.5) * 111_320
        val road = low(p.shown!!.at(300.0))
        assertTrue("$road", road > y + 0.5)
        assertTrue(p.onto(first) === p.shown)
        val next = p.onto(line(-200.0))
        assertEquals("gli stessi metri", 500.0, next.length, 0.5)
        assertEquals(0.0, meters(next.at(200.0), p.shown!!.at(300.0)), 0.3)
        assertEquals("freccia", road, low(p.onto(at(0.0, -y), PI / 2)), 0.3)
        assertTrue("l'altra carreggiata va dall'altra parte", low(p.onto(at(0.0, y), -PI / 2)) < -y - 0.5)
        assertEquals("una via che attraversa resta dov'è", 0.0, meters(p.onto(at(0.0, -y), 0.0), at(0.0, -y)), 0.01)
        val light = TrafficLights.icons(emptyList(), listOf(at(-300.0, -y), at(300.0, -y)), listOf(300.0), 9.0) { p.shown!!.at(it) }.single()
        assertEquals("semaforo", road + 9, low(light.at), 0.3)
    }

    /** Tra due ponti vicini lo spazio è tutto bordo, anche se un'altra strada ci passa sotto: ne resterebbero trattini chiari. Anche se di là corre il viaggio, che è più largo. */
    @Test
    fun theSpaceBetweenTwoCloseBridgesIsAllEdge() {
        val z = 14.3
        val mpd = Geo.metersPerDp(z, 45.5)
        val edge = RoadWidths.edge(z) * mpd
        val under = street(at(0.0, -200.0), at(0.0, 200.0))
        val trip = RoadWidths.ridden.at(z) * mpd
        /** Quanto è largo lo spazio riempito in mezzo, con le carreggiate a [space] metri; [low]: quella del viaggio è già a terra; [amid]: una strada in mezzo. */
        fun filled(space: Double, ridden: Boolean = false, low: Boolean = false, amid: DrawnRoad? = null): Double {
            val y = (lane(z) + space) / 2
            val to = if (ridden) y - lane(z) / 2 + trip / 2 else y
            val far = listOf(at(200.0, to), at(-200.0, to))
            val other = if (low) listOf(carriageway(far[0], at(90.0, to)), bridge(at(90.0, to), at(60.0, to)), carriageway(at(60.0, to), far[1])) else listOf(bridge(*far.toTypedArray()))
            val s = RoadShapes(45.5).build(listOf(bridge(at(-200.0, -y), at(200.0, -y)), under) + other + listOfNotNull(amid), emptyList(), at(0.0, 0.0), z, 300.0, 300.0,
                if (ridden) far else emptyList(), if (ridden) listOf(RoadShapes.Ridden(far, RoadWidths.MAIN)) else emptyList(), between = listOf(listOf(at(-200.0, 0.0), at(200.0, 0.0))))
            return s.seams.filter { q -> q.points.any { abs(it.lon - 9.1) < 1e-4 } }.maxOfOrNull { q -> (q.points.maxOf { it.lat } - q.points.minOf { it.lat }) * 111_320 } ?: 0.0
        }
        assertEquals(edge * 3.3, filled(edge * 3.3), 0.5)
        assertEquals(edge * 3.3, filled(edge * 3.3, ridden = true, low = true), 0.5)
        // Se c'è più posto si vede la strada di sotto, con i due bordi.
        assertEquals(0.0, filled(edge * 5), 0.01)
        // E una che corre lì in mezzo non va coperta.
        assertEquals(0.0, filled(edge * 3.3, amid = street(at(-200.0, 0.0), at(200.0, 0.0))), 0.01)
    }

    /** In una superstrada due sensi di marcia con due linee sono sempre due carreggiate, anche vicine. In una via possono essere divisi da una riga dipinta. */
    @Test
    fun aFastRoadWithTwoLinesIsAlwaysDivided() {
        fun space(size: Int, ramp: Boolean = false): Double {
            val roads = listOf(street(at(-280.0, -2.1), at(280.0, -2.1), size = size, half = true, ramp = ramp), street(at(280.0, 2.1), at(-280.0, 2.1), size = size, half = true, ramp = ramp))
            return apart(roads).let { it[1].y(0.0) - it[0].y(0.0) }
        }
        assertTrue("${space(RoadWidths.FAST)}", space(RoadWidths.FAST) > 10)
        assertEquals(4.2, space(RoadWidths.MAIN), 0.1)
        assertEquals(4.2, space(RoadWidths.FAST, ramp = true), 0.1)
    }

    /** L'altezza nei dati dice solo chi passa sopra a chi: due ponti affiancati sono due carreggiate anche se ne hanno due diverse. Un ponte e la strada a terra no. */
    @Test
    fun twoBridgesSideBySideAreOneDividedRoad() {
        val wide = lane()
        val y = wide / 2 - 2.5
        fun space(layer: Int, bridge: Boolean) = apart(listOf(bridge(at(-280.0, -y), at(280.0, -y)),
            DrawnRoad(listOf(at(280.0, y), at(-280.0, y)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = bridge, layer = layer))).let { it[1].y(0.0) - it[0].y(0.0) } - wide
        assertEquals(space(1, true), space(2, true), 0.01)
        assertTrue("${space(2, true)}", space(2, true) > 1)
        assertTrue("${space(0, false)}", space(0, false) < 0.5)
    }

    /** Nei dati un ponte è fatto anche di pezzi di pochi metri: il suo bordo è lo stesso di uno fatto di un pezzo solo. */
    @Test
    fun aBridgeInShortPiecesHasOneWholeEdge() {
        val under = street(at(0.0, -150.0), at(0.0, 150.0), size = RoadWidths.MAIN)
        fun edges(step: Int) = shapes((0 until 189 step step).map { bridge(at(it - 94.5, 0.0), at(it - 94.5 + step, 0.0)) } + under, 16.0).rails.map(DemoRoute::length)
        assertEquals(2, edges(189).size)
        assertEquals("${edges(9)}", edges(189).sum(), edges(9).sum(), 4.0)
        assertEquals(2, edges(9).size)
    }

    /** Una via che si stacca appena finito il ponte ci arriva accanto, non sotto: il bordo del ponte non entra nell'incrocio. Se passa davvero sotto, sì. */
    @Test
    fun theEdgeOfABridgeStopsBeforeTheNextJunction() {
        fun edges(vararg other: LL) = shapes(listOf(bridge(at(-60.0, 0.0), at(-30.0, 0.0)), bridge(at(-30.0, 0.0), at(-3.0, 0.0)), carriageway(at(-3.0, 0.0), at(8.0, 0.0)), carriageway(at(8.0, 0.0), at(150.0, 0.0)), carriageway(*other)), 16.0).rails.size
        assertEquals(0, edges(at(8.0, 0.0), at(-2.0, 14.0), at(-60.0, 90.0)))
        assertEquals(2, edges(at(-40.0, -90.0), at(-40.0, 90.0)))
    }

    /** Accanto a una strada più grande, che si disegna sopra, il fianco di un ponte non si vede: la sua riga starebbe in mezzo all'asfalto dell'altra. */
    @Test
    fun aBridgeBesideABiggerRoadHasNoLineInItsAsphalt() {
        val y = (lane() + RoadWidths.street.at(16.0) * Geo.metersPerDp(16.0, 45.5)) / 2 - 2
        fun edges(size: Int) = shapes(listOf(DrawnRoad(listOf(at(-90.0, y), at(90.0, y)), RoadWidths.STREET, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1),
            street(at(-200.0, 0.0), at(200.0, 0.0), size = size, half = size == RoadWidths.MAIN)), 16.0).rails.size
        assertEquals(0, edges(RoadWidths.MAIN))
        assertEquals(1, edges(RoadWidths.STREET))
    }

    /** Così il ponte di una rampa accanto alla sua strada: tra le due c'è già la riga, un'altra in mezzo all'asfalto sembrerebbe una strada in più. */
    @Test
    fun theBridgeOfARampHasNoLineInTheRoadBeside() {
        val y = -lane() * 0.6
        fun edges(ramp: Boolean) = shapesOf(listOf(bridge(at(-90.0, y), at(90.0, y), ramp = ramp), carriageway(at(-280.0, 0.0), at(280.0, 0.0)))).rails.size
        assertEquals(0, edges(ramp = true))
        // Un viadotto che non è una rampa passa sopra: il suo bordo si vede.
        assertEquals(1, edges(ramp = false))
    }

    /** Una rampa che sale su un ponte ne apre il bordo solo dove si vede: la metà che resta sotto alla strada accanto no, se no sembrerebbe che anche quella ci salga. */
    @Test
    fun aRampOpensTheEdgeOfABridgeOnlyWhereItShows() {
        val half = lane() / 2
        val edge = RoadWidths.edge(16.0) / 2 * Geo.metersPerDp(16.0, 45.5)
        val y = -half * 1.2
        val over = bridge(at(0.0, -90.0), at(0.0, y), at(0.0, 90.0))
        fun roads(ramp: Boolean) = listOf(over, carriageway(at(-280.0, 0.0), at(280.0, 0.0))) + if (ramp) listOf(bridge(at(0.0, y), at(60.0, y), ramp = true), street(at(60.0, y), at(280.0, y), size = RoadWidths.MAIN, half = true, ramp = true)) else emptyList()
        /** Fin dove arriva verso la rampa il bordo a est del ponte, in metri. */
        fun List<LL>.end() = filter { it.lon > 9.1 }.minOf { (it.lat - 45.5) * 111_320 }
        val rail = shapesOf(roads(true)).rails.first { r -> r.all { it.lon > 9.1 } }
        assertEquals(-half - edge, rail.end(), 2.0)
        // Lo stesso se sul ponte ci passa il viaggio.
        val trip = listOf(at(0.0, -90.0), at(0.0, y), at(0.0, 90.0))
        val rims = RoadShapes(45.5).build(roads(true), emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.MAIN))).borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lon > 9.1 } && b.foot.any { abs(it.lat - 45.5) * 111_320 < 1 } }
        assertEquals(-half - edge, rims.single().foot.end(), 2.0)
    }

    /** Una rampa più larga della strada in cui entra sporge dall'altra parte: lo spartitraffico si ripassa, se no lì si interromperebbe. */
    @Test
    fun aWideRampDoesNotCoverTheMedian() {
        val z = 16.0
        val y = (lane(z) + 2) / 2
        fun seams(ramp: DrawnRoad?) = RoadShapes(45.5).build(listOf(carriageway(at(-200.0, -y), at(200.0, -y)), carriageway(at(200.0, y), at(-200.0, y))) + listOfNotNull(ramp), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, emptyList(), emptyList(),
            between = listOf(listOf(at(-200.0, 0.0), at(200.0, 0.0)))).seams
        val wide = seams(street(at(-150.0, -80.0), at(-60.0, -y - 6), at(0.0, -y), size = RoadWidths.FAST, half = true, ramp = true))
        assertTrue("$wide", wide.isNotEmpty())
        for (p in wide.flatMap { it.points }) assertTrue("${p.lat}", abs(p.lat - 45.5) * 111_320 < 1.2)
        assertEquals(0, seams(null).size)
        assertEquals(0, seams(street(at(-150.0, -80.0), at(-60.0, -y - 6), at(0.0, -y), size = RoadWidths.MAIN, half = true, ramp = true)).size)
    }

    private fun shapesOf(roads: List<DrawnRoad>, zoom: Double = 16.0) = RoadShapes(45.5).build(roads, emptyList(), at(0.0, 0.0), zoom, 300.0, 300.0, emptyList(), emptyList())

    /** Tra una strada e una rampa grande come lei c'è una riga, da dove la rampa si stacca a dove le va sotto: se no sembrano una strada sola, più larga. */
    @Test
    fun aRampBesideItsRoadHasALine() {
        val half = lane() / 2
        val road = carriageway(at(-280.0, 0.0), at(280.0, 0.0))
        fun ramp(y: Double) = street(at(-200.0, -60.0), at(-120.0, y), at(60.0, y), at(140.0, 0.0), size = RoadWidths.MAIN, half = true, ramp = true)
        /** Da dove a dove va la riga sotto alla strada, in metri, e quante sono. */
        fun lines(vararg roads: DrawnRoad) = shapesOf(roads.toList()).borders.filter { b -> b.with == RoadWidths.MAIN && b.foot.all { it.lat < 45.5 } }
        fun x(p: LL) = (p.lon - 9.1) * 111_320 * Math.cos(Math.toRadians(45.5))
        val line = lines(road, ramp(-half * 1.6)).single()
        assertTrue("${line.foot.minOf(::x)} ${line.foot.maxOf(::x)}", line.foot.minOf(::x) < -110 && line.foot.maxOf(::x) in 60.0..140.0)
        assertTrue(line.foot.all { abs((45.5 - it.lat) * 111_320 - half) < 0.5 })
        // Se della rampa si vede solo un filo, la riga sembrerebbe un graffio.
        assertEquals(0, lines(road, ramp(-half * 0.9)).size)
        assertEquals(0, lines(road).size)
        // Con un'altra carreggiata in mezzo la rampa sta accanto a quella.
        assertEquals(0, lines(road, carriageway(at(280.0, -half * 1.2), at(-280.0, -half * 1.2)), ramp(-half * 1.9)).count { b -> b.size == RoadWidths.MAIN && b.foot.any { abs((45.5 - it.lat) * 111_320 - half) < 0.2 } })
        // Anche se in mezzo c'è la strada del viaggio.
        val trip = listOf(at(280.0, -half * 1.2), at(-280.0, -half * 1.2))
        val s = RoadShapes(45.5).build(listOf(road, carriageway(trip[0], trip[1]), ramp(-half * 1.9)), emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.MAIN)))
        assertEquals(0, s.borders.count { b -> b.with == RoadWidths.MAIN && b.size == RoadWidths.MAIN && b.foot.all { it.lat < 45.5 } })
    }

    /** Una stradina corta tra due carreggiate prende il loro colore. Se attraversa l'isola tra due strade che si allontanano no: la cancellerebbe. */
    @Test
    fun aLaneAcrossATrafficIslandKeepsItsColour() {
        /** Se a metà tra le due strade la stradina è ancora una stradina. */
        fun lane(vararg roads: DrawnRoad, from: LL, to: LL): Boolean {
            val lane = street(from, to, size = RoadWidths.SERVICE)
            val middle = LL((from.lat + to.lat) / 2, (from.lon + to.lon) / 2)
            return shapesOf(roads.toList() + lane).joints.none { j ->
                j.size == RoadWidths.MAIN && j.points.zipWithNext().count { (a, b) -> a.lat > middle.lat != b.lat > middle.lat && middle.lon < (b.lon - a.lon) * (middle.lat - a.lat) / (b.lat - a.lat) + a.lon } % 2 == 1
            }
        }
        val gap = lane() + 9
        assertFalse(lane(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(150.0, gap), at(-150.0, gap)), from = at(0.0, 0.0), to = at(0.0, gap)))
        assertTrue(lane(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(-gap, 0.0), at(gap, gap * 2)), from = at(0.0, 0.0), to = at(0.0, gap)))
    }

    /** Il viaggio passa sotto un ponte che ne ha sopra un altro ancora: del primo non si ripassa niente, e il disegno arriva in fondo. */
    @Test
    fun aBridgeWhollyUnderAnotherIsNotDrawnAgain() {
        val trip = listOf(at(0.0, -200.0), at(0.0, 200.0))
        fun over(y: Double, layer: Int) = DrawnRoad(listOf(at(-150.0, y), at(150.0, y)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = layer)
        fun build(vararg more: DrawnRoad) = RoadShapes(45.5).build(listOf(street(*trip.toTypedArray()), over(0.0, 1)) + more, emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.STREET)))
        assertEquals(1, build().passing.size)
        val s = build(over(1.0, 2))
        assertTrue(s.passing.isNotEmpty() && s.passing.all { it.points.size > 1 })
    }

    /** Due carreggiate che si toccano, senza il posto per scostarsi, hanno una riga in mezzo: non dove passa un'altra strada, né dove c'è già il terreno. */
    @Test
    fun carriagewaysWithNoRoomToPartHaveALineBetweenThem() {
        fun lines(gap: Double, vararg more: DrawnRoad) = shapesOf(listOf(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(150.0, gap), at(-150.0, gap))) + more).seams
        val line = lines(8.0).single().points
        assertTrue(line.all { abs((it.lat - 45.5) * 111_320 - 4) < RoadWidths.edge(16.0) / 2 * Geo.metersPerDp(16.0, 45.5) })
        assertTrue(DemoRoute.length(line) / 2 > 280)
        // Più vicine possono essere una strada sola; più lontane in mezzo c'è lo spartitraffico.
        assertEquals(0, lines(5.0).size)
        assertEquals(0, lines(lane() + 12).size)
        val crossed = lines(8.0, street(at(0.0, -80.0), at(0.0, 80.0)))
        assertEquals(2, crossed.size)
        assertTrue(crossed.all { l -> l.points.all { abs(it.lon - at(0.0, 0.0).lon) > at(3.0, 0.0).lon - at(0.0, 0.0).lon } })
        // Una rampa accanto ha la sua riga (vedi twins), non due.
        val ramp = DrawnRoad(listOf(at(-150.0, 8.0), at(150.0, 8.0)), RoadWidths.MAIN, half = true, ramp = true, tunnel = false, private = false, bridge = false, layer = 0)
        assertEquals(0, shapesOf(listOf(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), ramp)).seams.size)
    }

    /** La riga tra due carreggiate si apre dove una strada passa da una all'altra, anche di sbieco come una rampa. Una via che finisce contro la prima non la apre. */
    @Test
    fun theLineBetweenCarriagewaysOpensOnlyForWhoCrossesIt() {
        fun lines(vararg more: DrawnRoad) = shapesOf(listOf(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(-150.0, 8.0), at(150.0, 8.0))) + more).seams
        fun ramp(vararg p: LL) = street(*p, size = RoadWidths.MAIN, half = true, ramp = true)
        assertEquals(1, lines().size)
        assertEquals(1, lines(street(at(0.0, 80.0), at(0.0, 8.0), half = true)).size)
        val open = lines(ramp(at(-10.0, 0.0), at(10.0, 8.0)))
        assertEquals(2, open.size)
        val (left, right) = open.sortedBy { it.points[0].lon }
        val hole = (right.points.minOf { it.lon } - left.points.maxOf { it.lon }) * 111_320 * Math.cos(Math.toRadians(45.5))
        assertTrue("$hole", hole in 14.0..26.0)
        // Una rampa che si affianca senza passare dall'altra parte non la apre.
        assertEquals(1, lines(ramp(at(-10.0, -8.0), at(10.0, 0.0))).size)
    }

    /**
     * Un ponte corto tra due strade alte quanto lui, sopra una carreggiata che gli sfiora il capo senza incontrarlo: si vede che ci passa sotto, con un
     * bordo per parte da una strada all'altra.
     */
    @Test
    fun aShortBridgeBetweenTwoRaisedRoadsHasBothEdges() {
        fun up(vararg p: LL) = DrawnRoad(p.toList(), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = false, layer = 1)
        val roads = listOf(bridge(at(-9.0, 0.0), at(9.0, 0.0)), up(at(-9.0, 0.0), at(-14.0, -2.0)), up(at(9.0, 0.0), at(14.0, -2.0)), up(at(-14.0, 90.0), at(-14.0, -2.0), at(-14.0, -90.0)), up(at(14.0, -90.0), at(14.0, -2.0), at(14.0, 90.0)))
        val under = listOf(carriageway(at(-3.0, 90.0), at(-3.0, -90.0)), carriageway(at(8.0, -90.0), at(8.0, 90.0)))
        val rails = shapesOf(roads + under).rails
        assertEquals("$rails", 2, rails.size)
        assertTrue(rails.map { DemoRoute.length(it) }.toString(), rails.all { DemoRoute.length(it) > 10 })
        assertEquals(1, rails.count { it[0].lat > 45.5 })
        // Anche quando il viaggio passa da una delle due strade alte, un poco di lato: è più largo e copre un pezzo dei bordi, ma restano tutti e due.
        val trip = listOf(at(-12.5, 90.0), at(-12.5, -90.0))
        val wide = listOf(bridge(at(-14.0, 0.0), at(10.0, 0.0)), up(at(10.0, 0.0), at(15.0, -2.0)), up(at(-14.0, 90.0), at(-14.0, 0.0), at(-14.0, -90.0)), up(at(15.0, -90.0), at(15.0, -2.0), at(15.0, 90.0)))
        val along = RoadShapes(45.5).build(wide + under[0] + carriageway(at(9.0, -90.0), at(9.0, 90.0)), emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.MAIN))).rails
        assertEquals("$along", 2, along.size)
        // Se invece la carreggiata ha un punto in comune con il ponte è un incrocio, e da quella parte il bordo si apre.
        val joined = shapesOf(roads + under[0] + carriageway(at(9.0, -90.0), at(9.0, 0.0), at(9.0, 90.0))).rails
        assertTrue(joined.map { DemoRoute.length(it) }.toString(), joined.all { DemoRoute.length(it) < 10 })
    }

    /** Un controviale quasi tutto coperto dalla strada grande si fa di lato, e lei resta dov'è. Se dall'altra parte ha un'altra via no, e nemmeno un ramo corto. */
    @Test
    fun aSideStreetHiddenUnderABigRoadMovesAside() {
        fun y(vararg roads: DrawnRoad) = apart(roads.toList()).map { it.y(0.0) }
        val big = carriageway(at(-280.0, 0.0), at(280.0, 0.0))
        val side = street(at(-280.0, 7.0), at(280.0, 7.0), half = true)
        val (road, lane) = y(big, side)
        assertEquals(0.0, road, 0.3)
        assertTrue("$lane", lane > 10)
        val tight = y(big, side, street(at(280.0, 7.0 + lane()), at(-280.0, 7.0 + lane()), half = true))
        assertEquals("$tight", 7.0, tight[1], 1.0)
        assertEquals(7.0, y(big, street(at(-20.0, 7.0), at(20.0, 7.0), half = true))[1], 0.5)
    }

    /** Anche accanto alla strada del viaggio l'uscita è un'altra strada, e tra le due va la riga: è lì che serve di più. */
    @Test
    fun aRampBesideTheTripHasALine() {
        val half = RoadWidths.ridden.at(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        val trip = listOf(at(-280.0, 0.0), at(280.0, 0.0))
        fun lines(y: Double) = RoadShapes(45.5).build(listOf(carriageway(trip[0], trip[1]), street(at(-200.0, -60.0), at(-120.0, y), at(60.0, y), at(140.0, 0.0), size = RoadWidths.MAIN, half = true, ramp = true)),
            emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.MAIN))).borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat < 45.5 } }
        val line = lines(-half * 1.5).single()
        assertTrue(line.foot.minOf { it.lon } < at(-110.0, 0.0).lon && line.foot.maxOf { it.lon } > at(60.0, 0.0).lon)
        assertTrue(line.foot.all { abs((45.5 - it.lat) * 111_320 - half) < 0.5 })
        assertEquals(0, lines(-half * 0.5).size)
    }

    /** Di una rampa che da terra sale sul viadotto si vede poco, ma finché è a terra c'è già il bordo del viadotto: sul ponte la riga lo continua. */
    @Test
    fun theLineGoesOnWhereARampClimbsOntoTheViaduct() {
        val y = -RoadWidths.edge(16.0) / 2 * Geo.metersPerDp(16.0, 45.5) * 2.4
        fun ramp(a: Double, b: Double, up: Boolean) = DrawnRoad(listOf(at(a, y), at(b, y)), RoadWidths.MAIN, half = true, ramp = true, tunnel = false, private = false, bridge = up, layer = if (up) 1 else 0)
        fun lines(up: Boolean) = shapesOf(listOf(bridge(at(-280.0, 0.0), at(280.0, 0.0)), ramp(-150.0, 0.0, false), ramp(0.0, 150.0, up))).borders.count { b -> b.with == RoadWidths.MAIN && b.foot.all { it.lat < 45.5 } }
        assertEquals(1, lines(true))
        assertEquals(0, lines(false))
    }

    /** Il viaggio passa su un viadotto sopra una rotonda e le vie che ci arrivano: restano tutte sotto, e il bordo del ponte non si interrompe. */
    @Test
    fun theTripOnAViaductPassesWholeOverARoundabout() {
        val half = RoadWidths.ridden.at(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        val trip = (-28..28).map { at(it * 10.0, 0.0) }
        val viaduct = DrawnRoad(trip, RoadWidths.FAST, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        val ring = street(*(0..16).map { val a = 2 * PI * (it % 16) / 16; at(14 * cos(a), -8 + 14 * Math.sin(a)) }.toTypedArray(), size = RoadWidths.MAIN, half = true)
        fun build(vararg roads: DrawnRoad) = RoadShapes(45.5).build(roads.toList() + viaduct, emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.FAST)))
        /** Quanti metri di bordo ci sono dalla parte della rotonda, tra due punti lungo il ponte. */
        fun edge(s: RoadShapes.Shapes, from: Double, to: Double) = s.borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot[0].lat < 45.5 }
            .sumOf { b -> b.foot.filter { it.lon > at(from, 0.0).lon && it.lon < at(to, 0.0).lon }.let { if (it.size > 1) DemoRoute.length(it) else 0.0 } }
        assertTrue(build(ring).rings.single().low)
        // Una via che comincia sotto al ponte e poi se ne va.
        val leaves = carriageway(at(0.0, -half * 0.6), at(60.0, -half * 0.8), at(120.0, -90.0))
        assertTrue("${edge(build(leaves), 5.0, 60.0)}", edge(build(leaves), 5.0, 60.0) > 50)
        // Una rampa che scende dal ponte ed entra nella rotonda.
        val ramp = street(at(180.0, -half * 1.2), at(60.0, -half * 1.2), at(14.0, -8.0), size = RoadWidths.FAST, half = true, ramp = true)
        assertTrue("${edge(build(ring, ramp), -20.0, 10.0)}", edge(build(ring, ramp), -20.0, 10.0) > 25)
    }

    /** Quando la rampa comincia a girare la riga va avanti fino a dove in mezzo si apre il terreno: se no resterebbe una fessura da sola. */
    @Test
    fun theLineBesideARampReachesTheGround() {
        val half = lane() / 2
        val road = carriageway(at(-280.0, 0.0), at(280.0, 0.0))
        val ramp = street(at(-200.0, 0.0), at(-120.0, -half * 1.5), at(-40.0, -half * 1.5), at(-15.0, -half * 1.5 - 9), at(60.0, -half * 1.5 - 60), size = RoadWidths.MAIN, half = true, ramp = true)
        val b = shapesOf(listOf(road, ramp)).borders.single { it.with == RoadWidths.MAIN && it.size == RoadWidths.MAIN && it.foot.all { p -> p.lat < 45.5 } }
        val end = if (b.foot.first().lon > b.foot.last().lon) 0 else b.foot.size - 1
        // Arriva dove tra i due bordi c'è posto, e lì è larga intera.
        assertTrue("${(b.foot[end].lon - 9.1) * 78_000}", b.foot[end].lon > at(-28.0, 0.0).lon)
        assertEquals(meters(b.foot[b.foot.size / 2], b.tip[b.foot.size / 2]), meters(b.foot[end], b.tip[end]), 0.1)
    }

    /** Una rampa che scende da un ponte corto accanto alla strada le fa posto lungo tutto il ponte: se no la strada, che si scosta dall'altra carreggiata, la coprirebbe quasi tutta. */
    @Test
    fun aRampComingDownABridgeMakesRoomForItsRoad() {
        val y = 4.0
        fun ramp(a: LL, b: LL, up: Boolean) = DrawnRoad(listOf(a, b), RoadWidths.MAIN, half = true, ramp = true, tunnel = false, private = false, bridge = up, layer = if (up) 1 else 0)
        /** Quanto è lontana la rampa dalla sua strada a metà del ponte, lungo [long] e in due pezzi. */
        fun room(long: Double): Double {
            val drawn = apart(listOf(carriageway(at(-280.0, -y), at(280.0, -y)), carriageway(at(280.0, y), at(-280.0, y)),
                ramp(at(-280.0, -y - 12), at(100.0 - long, -y - 12), false), ramp(at(100.0 - long, -y - 12), at(90.0, -y - 12), true), ramp(at(90.0, -y - 12), at(100.0, -y - 12), true), ramp(at(100.0, -y - 12), at(280.0, -y - 12), false)))
            val x = 100 - long / 2
            return drawn[0].y(x) - drawn.drop(2).first { r -> x in minOf(r.first().first, r.last().first)..maxOf(r.first().first, r.last().first) }.y(x)
        }
        assertTrue("${room(120.0)}", room(120.0) > 11.5)
        // Un viadotto è un'altra strada, che le può passare un poco sopra.
        assertTrue("${room(300.0)}", room(300.0) < room(120.0) - 2)
    }

    /** Se la strada e la rampa sono sullo stesso ponte, che si ridisegna sopra ai bordi, la riga gli passa sopra: anche se il ponte è corto. Mai sopra a un ponte che le attraversa. */
    @Test
    fun theLineBesideARampGoesOnOverTheBridge() {
        val y = -lane() * 0.8
        fun ramp(a: LL, b: LL, bridge: Boolean) = DrawnRoad(listOf(a, b), RoadWidths.MAIN, half = true, ramp = true, tunnel = false, private = false, bridge = bridge, layer = if (bridge) 1 else 0)
        fun over(low: Boolean): List<RoadShapes.Shape> {
            fun piece(a: Double, b: Double, up: Boolean) = listOf(if (up) bridge(at(a, 0.0), at(b, 0.0)) else carriageway(at(a, 0.0), at(b, 0.0)), ramp(at(a, y), at(b, y), up))
            // Se passa di sopra, lì sotto solo la rampa è su un ponte.
            val cross = if (low) street(at(0.0, -200.0), at(0.0, 200.0)) else bridge(at(0.0, -200.0), at(0.0, 200.0))
            val amid = piece(-10.0, 10.0, true).let { if (low) it else listOf(carriageway(at(-10.0, 0.0), at(10.0, 0.0)), it[1]) }
            return shapesOf(piece(-280.0, -10.0, false) + amid + piece(10.0, 280.0, false) + cross).seams.filter { it.over }
        }
        val line = over(low = true).single()
        assertTrue(line.points.minOf { it.lon } < at(-10.0, 0.0).lon && line.points.maxOf { it.lon } > at(10.0, 0.0).lon)
        assertEquals(0, over(low = false).size)
    }

    /** Una rampa su un ponte che corre accanto a una carreggiata a terra non le si ridisegna sopra solo perché, allargate o scostate, si toccano. */
    @Test
    fun aBridgeBesideARoadIsNotDrawnOverIt() {
        val ramp = bridge(at(-60.0, 0.0), at(60.0, 0.0), ramp = true)
        // Dove il ponte sfiora la via è ancora di fianco, più avanti gli arriva quasi sotto.
        val road = carriageway(at(-280.0, -lane() * 0.8), at(-30.0, -lane() * 0.8), at(40.0, -lane() * 0.15), at(280.0, -lane() * 0.15))
        /** Una via che si ferma a [y] metri dal ponte. */
        fun near(y: Double) = street(at(-40.0, 120.0), at(-40.0, y))
        assertEquals(0, shapesOf(listOf(ramp, road, near(lane() * 0.55))).bridges.size)
        // Se gli passa davvero sotto, sì.
        assertEquals(1, shapesOf(listOf(ramp, road, near(-120.0))).bridges.size)
    }

    /** Un ponte da solo con accanto la riga di uno spartitraffico, senza nessun'altra strada attorno, si disegna. */
    @Test
    fun aLonelyBridgeBesideAMedianIsDrawn() {
        val y = lane() / 2 + 0.5
        val s = RoadShapes(45.5).build(listOf(bridge(at(-90.0, 0.0), at(90.0, 0.0))), emptyList(), at(0.0, 0.0), 16.0, 250.0, 250.0, emptyList(), emptyList(), between = listOf(listOf(at(-90.0, y), at(90.0, y))))
        assertEquals(0, s.rails.size + s.seams.size)
    }

    /** Da lontano le strade veloci sono disegnate più larghe: di un'isola in mezzo può restare una scheggia, che si riempie. Da vicino resta intera, e una lunga divide due strade. */
    @Test
    fun aSliverOfAnIslandIsFilledFromAfar() {
        fun filled(long: Double, gap: Double, zoom: Double): Boolean {
            val apart = RoadWidths.fast.at(RoadShapes.STILL_ZOOM) * Geo.metersPerDp(RoadShapes.STILL_ZOOM, 45.5) + gap
            val end = long / 2
            val s = shapes(listOf(street(at(-300.0, 0.0), at(300.0, 0.0), size = RoadWidths.FAST), street(at(-end - 30, 0.0), at(-end, apart), at(end, apart), at(end + 30, 0.0), size = RoadWidths.FAST)), zoom)
            val middle = at(0.0, apart / 2)
            return s.gaps.any { g -> g.points.minOf { it.lon } < middle.lon && g.points.maxOf { it.lon } > middle.lon && g.points.minOf { it.lat } < middle.lat && g.points.maxOf { it.lat } > middle.lat }
        }
        assertTrue(filled(30.0, 9.0, 15.9))
        assertFalse(filled(30.0, 9.0, 16.8))
        assertFalse(filled(100.0, 7.0, 15.9))
    }

    /** Tra l'imbocco di una galleria e la strada che ci passa sopra possono esserci pochi metri: lì la strada è ancora aperta, se no sarebbe una macchia scura. */
    @Test
    fun aTunnelUnderTheNextJunctionStartsBelowIt() {
        fun open(mouth: Double) = shapes(listOf(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(0.0, -150.0), at(0.0, mouth)), DrawnRoad(listOf(at(0.0, mouth), at(0.0, 150.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = true, private = false)), 16.0)
            .roads.filter { r -> !r.tunnel && r.points.all { abs(it.lon - at(0.0, 0.0).lon) < 1e-6 } }.maxOf { r -> r.points.maxOf { (it.lat - 45.5) * 111_320 } }
        assertTrue("${open(-14.0)}", open(-14.0) > -lane() / 2)
        // Se la strada è più in là la galleria comincia dove dice.
        assertEquals(-40.0, open(-40.0), 0.5)
    }

    /** Una via che entra da un lato solo non è un incrocio per la carreggiata di là: uno spartitraffico corto che finisce lì farebbe una pancia. */
    @Test
    fun aStreetFromOneSideDoesNotKeepAShortMedian() {
        val wide = lane()
        val y = wide / 2 - 1.5
        val side = listOf(at(-250.0, 2.4), at(-40.0, 2.4), at(-25.0, y), at(25.0, y), at(40.0, 2.4), at(250.0, 2.4))
        val block = listOf(carriageway(*side.map { LL(91.0 - it.lat, it.lon) }.toTypedArray()), carriageway(*side.reversed().toTypedArray()))
        fun space(l: List<DrawnRoad>) = apart(l).let { it[1].y(0.0) - it[0].y(0.0) } - wide
        val both = listOf(-40.0, 40.0).flatMap { listOf(street(at(it, -150.0), at(it, -2.4)), street(at(it, 2.4), at(it, 150.0))) }
        assertTrue("${space(block + both)}", space(block + both) > 1)
        assertTrue("${space(block + both.filterIndexed { i, _ -> i % 2 == 1 })}", space(block + both.filterIndexed { i, _ -> i % 2 == 1 }) < 0)
    }

    /** Una via che attraversa tutte e due le carreggiate è un incrocio, anche se poco più in là finisce contro una strada a senso unico che torna indietro. */
    @Test
    fun aStreetThatGoesThroughIsACrossing() {
        val wide = lane()
        val y = wide / 2 - 2.0
        val side = listOf(at(-250.0, 2.4), at(-40.0, 2.4), at(-25.0, y), at(25.0, y), at(40.0, 2.4), at(250.0, 2.4))
        val block = listOf(carriageway(*side.map { LL(91.0 - it.lat, it.lon) }.toTypedArray()), carriageway(*side.reversed().toTypedArray()))
        fun through(from: Double, to: Double) = listOf(-40.0, 40.0).map { street(at(it, from), at(it, to)) }
        // Ogni pezzo va da una carreggiata a una che va al contrario: tra le due in mezzo, e tra ognuna e quella di fuori, di traverso.
val outer = listOf(-40.0, 40.0).flatMap { listOf(street(at(it - 12, 11.0), at(it, 18.0), at(it + 12, 25.0), half = true), street(at(it + 12, -11.0), at(it, -18.0), at(it - 12, -25.0), half = true)) }
        fun space(l: List<DrawnRoad>) = apart(l).let { it[1].y(0.0) - it[0].y(0.0) } - wide
        val all = space(block + outer + through(-2.4, 2.4) + through(2.4, 18.0) + through(-18.0, -2.4))
        assertTrue("$all", all > 1)
    }

    /** A un incrocio la carreggiata di fronte può mancare per qualche passo: se prima e dopo la strada è scostata lo resta, se no il percorso farebbe una S. */
    @Test
    fun aDividedRoadGoesStraightAcrossACrossing() {
        val y = lane() / 2 - 2.5
        val ours = carriageway(at(-280.0, -y), at(280.0, -y))
        val facing = listOf(carriageway(at(280.0, y), at(22.0, y)), carriageway(at(-22.0, y), at(-280.0, y)))
        val moved = apart(listOf(ours) + facing)[0]
        assertTrue("${moved.y(100.0)}", moved.y(100.0) < -y - 1.5)
        assertEquals(moved.y(100.0), moved.y(0.0), 0.5)
    }

    /** Dove si incrociano due strade divise ognuna tiene il suo scostamento: la strada che attraversa non la riporta indietro. */
    @Test
    fun twoDividedRoadsCrossWithoutBending() {
        val y = lane() / 2 - 2.5
        // Le due di fronte mancano per qualche passo, come capita dove si incontrano molte strade.
        val across = listOf(carriageway(at(-280.0, -y), at(y, -y), at(280.0, -y)), carriageway(at(280.0, y), at(22.0, y)), carriageway(at(-22.0, y), at(-280.0, y)))
        val along = listOf(carriageway(at(y, -280.0), at(y, -y), at(y, 280.0)), carriageway(at(-y, 280.0), at(-y, 22.0)), carriageway(at(-y, -22.0), at(-y, -280.0)))
        val moved = apart(across + along)[0]
        assertTrue("${moved.y(100.0)}", moved.y(100.0) < -y - 1.5)
        for (x in -40..40 step 5) assertEquals("$x", moved.y(100.0), moved.y(x.toDouble()), 1.7)
    }

    /** Tra due ponti divisi la riga in mezzo è larga quanto lo spazio che c'è, e resta anche sopra una strada che corre come loro. */
    @Test
    fun theLineBetweenTwoBridgesIsAsWideAsTheSpace() {
        val z = 16.0
        val y = (lane(z) + 1.5) / 2
        val middle = listOf(listOf(at(-90.0, 0.0), at(90.0, 0.0)))
        fun made(vararg more: DrawnRoad) = RoadShapes(45.5).build(listOf(bridge(at(-90.0, -y), at(90.0, -y)), bridge(at(90.0, y), at(-90.0, y))) + more, emptyList(), at(0.0, 0.0), z, 250.0, 250.0, emptyList(), emptyList(), between = middle)
        for (under in listOf(street(at(-150.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN), street(at(0.0, -100.0), at(0.0, 100.0)))) {
            val seams = made(under).seams
            assertTrue("$seams", seams.isNotEmpty())
            for (s in seams) {
                val across = s.points.map { (it.lat - 45.5) * 111_320 }
                assertEquals(-0.75, across.min(), 0.1)
                assertEquals(0.75, across.max(), 0.1)
            }
        }
        // Se la strada di sotto arriva solo a metà dello spazio si riempie lo stesso tutto: se no sarebbe una striscia metà asfalto e metà no.
        val rim = made(street(at(-150.0, -5.0), at(150.0, -5.0), size = RoadWidths.MAIN, half = true)).seams
        assertTrue("$rim", rim.isNotEmpty() && rim.all { r -> r.points.maxOf { it.lat } > at(0.0, 0.7).lat && r.points.minOf { it.lat } < at(0.0, -0.7).lat })
        // Senza niente sotto non c'è bordo, neanche dove a terra continua l'altra carreggiata.
        val ground = made(carriageway(at(180.0, y), at(90.0, y)), carriageway(at(-90.0, y), at(-180.0, y)))
        assertEquals(0, ground.seams.size + ground.rails.size)
        val half = RoadShapes(45.5).build(listOf(bridge(at(-90.0, -y), at(90.0, -y)), carriageway(at(180.0, y), at(-180.0, y))), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, emptyList(), emptyList(), between = middle)
        assertEquals(0, half.seams.size + half.rails.size)
    }

    /** Nei dati ci sono strade lunghe pochi centimetri: sparirebbero in un punto solo, e accanto a un ponte il disegno si interrompeva. */
    @Test
    fun aRoadOfAFewCentimetersIsNotDrawn() {
        val speck = street(at(3.0, 0.0), at(3.1, 0.0), size = RoadWidths.SERVICE)
        val under = street(at(-90.0, 0.0), at(90.0, 0.0))
        val roads = RoadLines.of(listOf(bridge(at(0.0, -90.0), at(0.0, 90.0)), under, speck), at(0.0, 0.0), 300.0, 17.0).roads
        assertEquals(2, roads.size)
        assertTrue(roads.all { it.points.size > 1 })
        assertEquals(2, shapes(roads).rails.size)
    }

    /** Un punto della strada di sotto che nei dati cade proprio sotto il ponte non è un incrocio: il ponte le passa sopra lo stesso. */
    @Test
    fun aPointRightUnderABridgeIsNotAJunction() {
        val over = bridge(at(0.0, -90.0), at(0.0, 90.0), ramp = true)
        val made = shapes(listOf(over, street(at(-90.0, 0.0), at(0.3, 0.0), at(90.0, 0.0))))
        assertEquals(1, made.bridges.size)
        assertEquals(2, made.rails.size)
        // Neanche se lì sotto la strada è divisa in due pezzi.
        assertEquals(2, shapes(listOf(over, street(at(-90.0, 0.0), at(0.3, 0.0)), street(at(0.3, 0.0), at(90.0, 0.0)))).rails.size)
        // Se invece la strada finisce lì, ci si unisce.
        assertEquals(0, shapes(listOf(over, street(at(0.3, 0.0), at(90.0, 0.0)))).bridges.size)
    }

    /** Dove il viaggio sale su un ponte e una strada si unisce proprio lì, il bordo non entra nell'incrocio. */
    @Test
    fun theEdgeOfTheTripStaysOutOfAJunctionAtTheEndOfItsBridge() {
        val way = listOf(at(-6.0, -90.0), at(0.0, 0.0), at(1.0, 11.0), at(8.0, 19.0), at(16.0, 26.0), at(30.0, 33.0))
        val up = DrawnRoad(listOf(at(30.0, 33.0), at(100.0, 19.0)), RoadWidths.STREET, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        val roads = listOf(street(at(-6.0, -90.0), at(0.0, 0.0), at(4.0, 28.0), at(12.0, 90.0)), street(*way.drop(1).toTypedArray(), half = true, ramp = true), up,
            street(at(30.0, 33.0), at(20.0, 41.0), at(13.0, 50.0), at(10.0, 75.0), half = true, ramp = true))
        val trip = way + up.points.drop(1)
        val feet = RoadShapes(45.5).build(roads, emptyList(), at(0.0, 0.0), 16.9, 250.0, 250.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.STREET))).borders.filter { it.with == RoadShapes.RIDDEN }.flatMap { it.foot }
        assertTrue("$feet", feet.none { it.lon < at(20.0, 0.0).lon })
    }

    /** Il viaggio passa sopra una strada larga: il bordo del suo ponte va da un ciglio all'altro di quella, anche se la prende di sbieco. */
    @Test
    fun theEdgeOfTheRiddenBridgeCrossesTheWholeRoadBelow() {
        val z = 16.4
        val ours = DrawnRoad(listOf(at(-80.0, 0.0), at(80.0, 0.0)), RoadWidths.MAIN, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        for (aside in listOf(0.0, 20.0, 40.0)) {
            val below = street(at(-aside, -60.0), at(aside, 60.0), size = RoadWidths.FAST)
            val s = RoadShapes(45.5).build(listOf(ours, below), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, ours.points, listOf(RoadShapes.Ridden(ours.points, RoadWidths.MAIN)))
            val wide = RoadWidths.of(RoadWidths.FAST).at(z) * Geo.metersPerDp(z, 45.5)
            for (side in listOf(1, -1)) {
                val edges = s.borders.filter { b -> b.with == RoadShapes.RIDDEN && (b.foot[0].lat - 45.5) * side > 0 }
                assertTrue("$aside, $side: ${edges.map { DemoRoute.length(it.foot) }}, $wide", edges.any { DemoRoute.length(it.foot) > wide })
            }
        }
    }

    /** Una strada finisce dove il viaggio, che arriva di fianco, prosegue al suo posto un poco più stretto: il ciglio si stringe piano, senza gradini. */
    @Test
    fun theRoadThatEndsWhereTheTripGoesOnNarrowsSlowly() {
        val z = 16.5
        val trip = listOf(at(-60.0, -22.0), at(-6.0, -2.2), at(0.0, -1.2), at(150.0, -1.2))
        val beside = street(at(-150.0, 0.0), at(0.0, 0.0), size = RoadWidths.MAIN)
        val s = RoadShapes(45.5).build(listOf(beside, street(at(-60.0, -22.0), at(0.0, 0.0), size = RoadWidths.MAIN), street(at(0.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN)), emptyList(),
            at(0.0, 0.0), z, 250.0, 250.0, trip, listOf(RoadShapes.Ridden(trip, RoadWidths.MAIN)))
        val half = RoadWidths.ridden.at(z) * Geo.metersPerDp(z, 45.5) / 2 - 1.2
        /** Quanto sporge, a [x] metri dalla fine, dal ciglio della strada del viaggio. */
        fun out(x: Double) = s.joints.flatMap { it.points }.filter { Math.abs(it.lon - at(x, 0.0).lon) < 2e-5 }.maxOfOrNull { (it.lat - 45.5) * 111_320 - half } ?: 0.0
        assertTrue("${out(2.0)}, ${out(6.0)}, ${out(30.0)}", out(2.0) > 0.7 && out(6.0) in 0.1..out(2.0) && out(30.0) < 0.1)
    }

    /** Un viale che passa sotto una porta della città, o sotto una casa, resta una strada sola; una galleria vera, anche divisa in pezzi corti, no. */
    @Test
    fun aShortPassageOfABigRoadIsDrawnAsTheRoad() {
        fun road(from: Double, to: Double, tunnel: Boolean = false) = DrawnRoad(listOf(at(from, 0.0), at(to, 0.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = tunnel, private = false)
        fun tunnels(vararg r: DrawnRoad) = shapes(r.toList()).roads.count { it.tunnel }
        assertEquals(0, tunnels(road(-80.0, 0.0), road(0.0, 20.0, true), road(20.0, 90.0)))
        assertEquals(1, tunnels(road(-80.0, 0.0), road(0.0, 60.0, true), road(60.0, 90.0)))
        assertEquals(2, tunnels(road(-80.0, 0.0), road(0.0, 20.0, true), road(20.0, 40.0, true), road(40.0, 90.0)))
        assertEquals(1, tunnels(road(-80.0, 0.0), road(0.0, 20.0, true), road(20.0, 90.0), street(at(10.0, -60.0), at(10.0, 60.0))))
    }

    /** Se manca un riquadro che si vede, o la vista è uscita dal disegno, le strade dello stile devono tornare. */
    @Test
    fun theDrawingSaysWhenItIsNotEnough() {
        val view = RoadPicture.View(at(0.0, 0.0), 0.0, 16.0, 170.0, round = true)
        val p = RoadPicture.of(view, emptyList(), TripLine(listOf(at(0.0, -300.0), at(0.0, 300.0)), emptyList()), 300.0, 600.0, true, emptyList(), emptyList(), emptyList())
        val tiles = Geo.tilesAround(view.middle, view.reachM).toSet()
        assertTrue(p.fills(view, tiles))
        for (t in view.tiles()) assertFalse(p.fills(view, tiles - t))
        assertFalse(p.fills(view.copy(car = at(0.0, 900.0)), Geo.tilesAround(at(0.0, 900.0), 900.0).toSet() + tiles))
        assertFalse(p.fills(view.copy(round = false), tiles))
    }

    /** Una corsia già vista tiene la sua grandezza anche quando arriva un riquadro che cambierebbe la scelta: se no cambia davanti agli occhi. */
    @Test
    fun aLaneAlreadySeenDoesNotChangeSize() {
        val main = street(at(0.0, -300.0), at(0.0, 300.0))
        val beside = street(at(12.0, -50.0), at(12.0, 50.0), size = RoadWidths.SERVICE)
        fun tile(vararg r: DrawnRoad) = RoadTile(emptyList(), emptyList(), emptyList(), r.toList())
        val first = tile(main, beside)
        val second = tile(street(at(0.0, 0.0), at(12.0, 0.0), size = RoadWidths.SERVICE))
        fun Lanes.quiet() = roads.filter { it.size == RoadWidths.SERVICE && it.points.all { p -> p.lon > at(6.0, 0.0).lon } }.any { it.quiet }
        val before = Lanes.of(setOf(first), null)
        assertFalse(before.quiet())
        assertTrue(Lanes.of(setOf(first, second), before).quiet())
        assertFalse(Lanes.of(setOf(first, second), before) { true }.quiet())
    }

    /** Una rotonda che nei dati è in più pezzi, ognuno di poco meno di mezzo giro, ha la sua isola tonda come le altre. */
    @Test
    fun aRoundaboutInPiecesHasARoundIsland() {
        val r = 17.0
        fun on(k: Int) = (k * Math.PI / 16).let { at(r * Math.cos(it), r * Math.sin(it)) }
        val pieces = listOf(street(*(0..13).map(::on).toTypedArray(), at(-60.0, 60.0), size = RoadWidths.MAIN), street(*(13..23).map(::on).toTypedArray(), size = RoadWidths.MAIN),
            street(*(23..31).map(::on).toTypedArray(), on(0), size = RoadWidths.MAIN))
        val island = shapes(pieces, 16.4).islands.single()
        val far = island.points.map { meters(it, at(0.0, 0.0)) }
        assertTrue("$far", far.max() - far.min() < 1.5)
    }

    /** Dove due strade veloci entrano vicine in una rotonda, il raccordo grigio sopra al loro asfalto sarebbe una punta. */
    @Test
    fun noPointOfAnotherColourBetweenTwoRampsIntoARoundabout() {
        val r = 17.0
        val ring = (0..15).map { k -> (k * Math.PI / 8).let { at(r * Math.cos(it), r * Math.sin(it)) } }.let { street(*(it + it[0]).toTypedArray(), size = RoadWidths.MAIN) }
        fun ramp(y: Double) = street(at(r - 1, y * 0.7), at(90.0, y * 2.0), size = RoadWidths.FAST, half = true, ramp = true)
        fun flares(vararg ramps: DrawnRoad) = shapes(listOf(ring) + ramps, 16.4).joints.filter { j -> j.size == RoadWidths.MAIN && j.points.any { it.lon > at(r + 9, 0.0).lon } }
        assertEquals(2, flares(ramp(0.0)).size)
        // Restano solo quelli dei due lati di fuori.
        val two = flares(ramp(-3.0), ramp(3.0))
        assertEquals(2, two.size)
        assertTrue(two.flatMap { it.points }.all { Math.abs(it.lat - 45.5) * 111_320 > 5 })
    }

    /** Un pezzetto di stradina che spunta tra due strade grandi in mezzo a un incrocio prende il loro colore; più lungo resta com'è. */
    @Test
    fun aBitOfLaneInTheMiddleOfACrossingIsNotDarker() {
        fun patches(apart: Double) = shapes(listOf(street(at(-apart / 2, -80.0), at(-apart / 2, 80.0), size = RoadWidths.MAIN), street(at(apart / 2, -80.0), at(apart / 2, 80.0), size = RoadWidths.MAIN),
            street(at(-60.0, 0.0), at(60.0, 0.0), size = RoadWidths.SERVICE)), 16.5).joints.filter { j -> j.size == RoadWidths.MAIN && j.points.all { Math.abs(it.lat - 45.5) * 111_320 < 6 } }
        assertTrue(patches(24.0).isNotEmpty())
        assertTrue(patches(45.0).isEmpty())
    }

    /** Il viaggio arriva da una strada più larga e gira: quella, ripassata sopra la svolta, lungo il viaggio è larga come la sua strada. */
    @Test
    fun theRoadTheTripLeavesHasNoStepWhereItIsRidden() {
        val trip = listOf(at(-150.0, 0.0), at(0.0, 0.0), at(0.0, -150.0))
        val main = street(at(-150.0, 0.0), at(0.0, 0.0), at(150.0, 0.0), size = RoadWidths.MAIN)
        val z = 17.0
        val s = RoadShapes(45.5).build(listOf(main, street(at(0.0, 0.0), at(0.0, -150.0))), emptyList(), at(0.0, 0.0), z, 250.0, 250.0, trip,
            listOf(RoadShapes.Ridden(trip.take(2), RoadWidths.MAIN), RoadShapes.Ridden(trip.drop(1), RoadWidths.STREET))).passing
        assertTrue(s.isNotEmpty())
        for (p in s) if (p.points.any { meters(it, at(-150.0, 0.0)) < 142 }) assertEquals(RoadWidths.ridden.at(z), p.wide * RoadWidths.street.at(z), 0.1)
        assertTrue(s.any { p -> p.wide * RoadWidths.street.at(z) > RoadWidths.main.at(z) - 0.1 && p.points.any { meters(it, at(150.0, 0.0)) < 142 } })
    }

    /** Una rampa che entra in una strada grande le sta sotto: la sua punta non mette un tondo di un altro colore. */
    @Test
    fun rampsAndSmallerRoadsDoNotPutABallOnTheNextRoad() {
        fun balls(a: DrawnRoad, b: DrawnRoad) = shapes(listOf(a, b), 16.5).joints.filter { j -> j.size == a.size && j.points.all { meters(it, at(0.0, 0.0)) < 12 } }
        fun main(ramp: Boolean, vararg p: LL) = DrawnRoad(p.toList(), RoadWidths.MAIN, half = false, ramp = ramp, tunnel = false, private = false)
        val fast = DrawnRoad(listOf(at(0.0, 0.0), at(0.0, 100.0)), RoadWidths.FAST, half = false, ramp = true, tunnel = false, private = false)
        assertTrue(balls(main(false, at(-70.0, -70.0), at(0.0, 0.0)), fast).isEmpty())
        // All'ingresso di una galleria la strada è tagliata dritta.
        val under = DrawnRoad(listOf(at(0.0, 0.0), at(0.0, 100.0)), RoadWidths.MAIN, half = false, ramp = false, tunnel = true, private = false)
        assertTrue(balls(main(false, at(0.0, -100.0), at(0.0, 0.0)), under).isEmpty())
        assertEquals(1, balls(main(false, at(0.0, -100.0), at(0.0, 0.0)), under.let { DrawnRoad(listOf(at(50.0, 0.0), at(50.0, 90.0)), it.size, false, false, false, false) }).size)
    }

    /** Chiusa non vuol dire stretta: una via chiusa resta della sua grandezza se ha un nome, e solo senza nome diventa una stradina spenta. */
    @Test
    fun aClosedStreetWithANameKeepsTheWidthOfItsClass() {
        val line = listOf(at(0.0, 0.0), at(0.0, 60.0))
        val street = DrawnRoad(line, RoadWidths.STREET, half = false, ramp = false, tunnel = false, private = false, quiet = true, closed = true)
        fun drawn(names: List<NamedLine>, before: Lanes? = null) =
            Lanes.of(setOf(RoadTile(emptyList(), names, emptyList(), listOf(street))), before) { true }
        val named = drawn(listOf(NamedLine("Via di prova", line)))
        assertEquals(RoadWidths.STREET, named.roads.single().size)
        assertFalse(named.roads.single().quiet)
        // Al disegno dopo la scelta resta, anche se il nome non arriva.
        assertEquals(RoadWidths.STREET, drawn(emptyList(), named).roads.single().size)
        val nameless = drawn(emptyList())
        assertEquals(RoadWidths.SERVICE, nameless.roads.single().size)
        assertTrue(nameless.roads.single().quiet)
        assertTrue(MapStyle.isClosedStreet("minor", mapOf("access" to "no")))
    }

    /** Una stradina di servizio chiusa agli altri ma con il suo nome resta larga come una stradina; senza nome è sottile come i parcheggi. */
    @Test
    fun aPrivateStreetWithANameIsNotAParkingLane() {
        val line = listOf(at(0.0, 0.0), at(0.0, 60.0))
        fun quiet(names: List<NamedLine>, closed: Boolean) = Lanes.of(setOf(RoadTile(emptyList(), names, emptyList(),
            listOf(DrawnRoad(line, RoadWidths.SERVICE, half = false, ramp = false, tunnel = false, private = false, quiet = true, closed = closed)))), null).roads.single().quiet
        assertTrue(quiet(emptyList(), true))
        assertFalse(quiet(listOf(NamedLine("Via di prova", line)), true))
        // Una corsia di parcheggio resta sottile anche se vicino c'è scritto un nome.
        assertTrue(quiet(listOf(NamedLine("Via di prova", line)), false))
    }

    @Test
    fun optionsSavedByOlderVersionsKeepNewOnesAtTheirDefault() {
        val o = MapStyle.Option.values().associateBy { it.name }
        fun set(vararg n: String) = n.map { o.getValue(it) }.toSet()
        assertEquals(MapStyle.Option.DEFAULT, MapStyle.Option.load(null, null))
        // Salvate dalla 0.3, che non conosceva i palazzi: dopo l'aggiornamento restano accesi.
        assertEquals(set("GREEN", "MINOR_ROADS", "BUILDINGS", "LIGHTS", "DIRT_ROADS", "ONEWAY", "NAMES"), MapStyle.Option.load("ONEWAY,NAMES", null))
        assertEquals(set("GREEN", "MINOR_ROADS", "BUILDINGS", "LIGHTS", "DIRT_ROADS"), MapStyle.Option.load("", null))
        // Fino alla 0.5 le sterrate partivano spente, e da spente sono state salvate: ora si vedono anche lì. Gli altri interruttori restano com'erano.
        assertEquals(set("NAMES", "DIRT_ROADS"), MapStyle.Option.load("NAMES", MapStyle.Option.names(MapStyle.Option.values().toList()).replace("DIRT_ROADS", "TRACKS")))
        // Salvate da questa versione: se li ho spenti restano spenti.
        val known = MapStyle.Option.names(MapStyle.Option.values().toList())
        assertEquals(set("ONEWAY"), MapStyle.Option.load("ONEWAY", known))
        assertEquals(emptySet<MapStyle.Option>(), MapStyle.Option.load("", known))
        // La vista inclinata bocciata non c'è più: chi l'aveva accesa si ritrova la mappa dall'alto.
        assertEquals(MapStyle.Option.load("NAMES", null), MapStyle.Option.load("TILT,NAMES", null))
        // L'altezza accende anche i palazzi, e senza palazzi si spegne.
        assertEquals(set("BUILDINGS", "HEIGHTS"), MapStyle.Option.toggle(emptySet(), o.getValue("HEIGHTS")))
        assertEquals(emptySet<MapStyle.Option>(), MapStyle.Option.toggle(set("BUILDINGS", "HEIGHTS"), o.getValue("BUILDINGS")))
        assertEquals(set("BUILDINGS"), MapStyle.Option.toggle(set("BUILDINGS", "HEIGHTS"), o.getValue("HEIGHTS")))
    }

    @Test
    fun tallerBuildingsStandOutMoreAndNeverLookLikeRoads() {
        for (s in RadarStyle.ALL) {
            val steps = MapStyle.buildingColors(s, heights = true).map { MapStyle.light(it) }
            val away = if (MapStyle.light(s.building) > MapStyle.light(s.ground)) 1 else -1
            for ((a, b) in steps.zipWithNext()) assertTrue("${s.name}: $steps", (b - a) * away > 0.002f)
            // Il palazzo più alto resta ben distinto dalle vie.
            for (heights in listOf(true, false)) {
                val gap = abs(MapStyle.light(s.street) - MapStyle.light(MapStyle.buildingColors(s, heights).last()))
                assertTrue("${s.name}: $gap", gap > 0.03f)
            }
        }
    }

    @Test
    fun buildingsOfUnknownHeightKeepTheirNormalColor() {
        for (s in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(s, MapStyle.Detail.MED, setOf(MapStyle.Option.BUILDINGS, MapStyle.Option.HEIGHTS)))
                .getJSONArray("layers")
            val color = (0 until layers.length()).map { layers.getJSONObject(it) }.first { it.getString("id") == "palazzi" }
                .getJSONObject("paint").getJSONArray("fill-color")
            assertEquals("case", color.getString(0))
            // Altezza assente, oppure i 5 metri che nei dati vogliono dire "non si sa".
            assertEquals("""["==",["coalesce",["get","render_height"],5],5]""", color.getJSONArray(1).toString())
            // Sul nero le ombre non si vedono: i tetti sono più chiari dei muri, e i muri hanno il colore dei palazzi.
            val roof = MapStyle.buildingColors(s, true)[1]
            assertEquals(MapStyle.hex(roof), color.getString(2))
            if (s.name == "Notturna") assertTrue(MapStyle.light(roof) > MapStyle.light(s.building) * 1.4) else assertEquals(s.building, roof)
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
        assertTrue(fields["transportation"]!!.containsAll(listOf("class", "oneway", "brunnel", "ramp", "surface")))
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

    /** Una freccia coperta in parte dalla linea del percorso, o da un suo semaforo, si spegne: ne resterebbe una scheggia. Accanto resta intera. */
    @Test
    fun arrowsGiveWayToTheRouteAndItsLights() {
        val car = LL(45.48, 9.2)
        fun at(east: Double, north: Double) = Geo.move(car.lat, car.lon, 0.0, north).let { Geo.move(it.first, it.second, Math.PI / 2, east) }.let { LL(it.first, it.second) }
        val route = listOf(listOf(at(0.0, 0.0), at(0.0, 50.0)), listOf(at(0.0, 50.0), at(0.0, 200.0)))
        fun under(east: Double, dir: Double, north: Double = 100.0) = OneWayArrows.covered(OneWayArrow(at(east, north), dir, 100.0), route, 1.0, 7.5)
        for (side in listOf(1.0, -1.0)) {
            assertTrue("sotto la linea", under(0.0, 0.0) && under(8.0 * side, 0.0))
            assertTrue("spunta di lato", under(12.0 * side, 0.0))
            assertTrue("accanto", !under(14.0 * side, 0.0))
            assertTrue("di traverso la punta tocca la linea", under(14.0 * side, Math.PI / 2))
            assertTrue("di traverso ma lontana", !under(18.0 * side, Math.PI / 2))
        }
        assertTrue("oltre la fine della linea", !under(0.0, 0.0, north = 230.0))
        assertTrue("senza percorso", !OneWayArrows.covered(OneWayArrow(at(0.0, 100.0), 0.0, 100.0), emptyList(), 1.0, 7.5))

        fun seen(east: Double, heading: Double = 0.0) = OneWayArrows.visibility(OneWayArrow(at(east, 100.0), 0.0, 100.0), car, heading, 1.0, emptyList(),
            listOf(TrafficLights.box(LightIcon(at(19.0, 100.0), true), car, heading, 1.0)))
        assertEquals("sotto il semaforo", 0.0, seen(19.0), 0.0)
        assertEquals("tagliata a metà", 0.0, seen(29.0), 0.0)
        assertEquals("accanto resta intera", 1.0, seen(33.0), 0.0)
        assertEquals("la mappa girata", 0.0, seen(19.0, 2.0), 0.0)
    }

    /** Un passaggio sotto le case più corto della larghezza di una stradina si chiude, uno lungo resta un'interruzione. */
    @Test
    fun shortPassagesUnderHousesAreDrawnAsRoads() {
        fun lane(from: Double, to: Double, tunnel: Boolean = false) = DrawnRoad(listOf(at(from, 0.0), at(to, 0.0)), RoadWidths.SERVICE, half = false, ramp = false, tunnel = tunnel, private = false)
        fun passages(m: Double, vararg more: DrawnRoad) = RoadShapes(45.5).build(listOf(lane(-40.0, 0.0), lane(0.0, m, tunnel = true), lane(m, m + 60.0), *more), emptyList(),
            at(0.0, 0.0), 16.5, 200.0, 100.0, emptyList(), emptyList()) { true }.passages.size
        assertEquals(1, passages(12.0))
        assertEquals(0, passages(80.0))
        // Sotto una strada è una galleria, anche se è corta.
        assertEquals(0, passages(12.0, street(at(6.0, -50.0), at(6.0, 50.0))))
    }

    @Test
    fun smallRoadsJoinTheBigOnes() {
        for (s in RadarStyle.ALL) {
            val layers = JSONObject(MapStyle.build(s, MapStyle.Detail.MED, MapStyle.Option.DEFAULT)).getJSONArray("layers").let { l -> (0 until l.length()).map { l.getJSONObject(it).getString("id") } }
            fun at(id: String) = layers.indexOf(id).also { assertTrue("$id in ${s.name}", it >= 0) }
            // Le strade si disegnano sopra tutti i bordi: un bordo disegnato dopo la stradina la staccherebbe dalla via dove sbocca.
            for (small in listOf("servizio", "passaggi", "raccordi-servizio")) {
                assertTrue("$small in ${s.name}", at(small) < at("via"))
                for (rim in layers.filter { Regex("(via|principale|veloce|strada|raccordi)-(bordo|alone|orlo)").matches(it) })
                    assertTrue("$rim sopra $small in ${s.name}", at(rim) < at(small))
            }
        }
    }

    @Test
    fun shadowsReachTheCornersOfTheHouse() {
        // Una casa quadrata in senso orario, con l'ombra verso sud est: due strisce unite, sui muri a est e a sud.
        val house = Building(listOf(listOf(at(0.0, 0.0), at(0.0, 10.0), at(10.0, 10.0), at(10.0, 0.0), at(0.0, 0.0))), 9.0)
        val kx = cos(Math.toRadians(45.5))
        val shadow = house.shadow(3.0 / 111_320 / kx, -4.0 / 111_320, kx)
        assertEquals(1, shadow.size)
        assertEquals(6, shadow[0].size)
        for (corner in listOf(at(10.0, 10.0), at(10.0, 0.0), at(0.0, 0.0), at(13.0, 6.0), at(13.0, -4.0), at(3.0, -4.0)))
            assertTrue(shadow[0].any { meters(it, corner) < 0.1 })
    }

    private fun house(east: Double, north: Double, wide: Double = 10.0, deep: Double = 10.0) =
        Building(listOf(listOf(at(east, north), at(east, north + deep), at(east + wide, north + deep), at(east + wide, north))), 9.0)

    private fun houses(buildings: List<Building>, roads: List<DrawnRoad>, north: Double = 0.0, zoom: Double = 16.0, shown: Boolean = true, before: RoadPicture? = null, line: TripLine? = null,
                       tiles: List<RoadTile> = listOf(RoadTile(emptyList(), emptyList(), emptyList(), roads) { buildings })) =
        RoadPicture.of(RoadPicture.View(at(0.0, north), 0.0, zoom, 170.0, round = true), tiles, line, 0.0, line?.length ?: 0.0, true, emptyList(), emptyList(), emptyList(), shown, before)

    @Test
    fun housesAreMadeAgainOnlyWhenNeeded() {
        val tiles = listOf(RoadTile(emptyList(), emptyList(), emptyList()) { listOf(house(0.0, 0.0)) })
        fun picture(north: Double, zoom: Double, shown: Boolean = true, before: RoadPicture? = null) = houses(emptyList(), emptyList(), north, zoom, shown, before, tiles = tiles)
        val first = picture(0.0, 16.0)
        assertEquals(1, first.houses.shapes.size)
        assertEquals(1, first.houses.shadows.size)
        // Poco più avanti sono le stesse, e non vanno rimandate alla mappa; lontano o con un altro ingrandimento no.
        assertTrue(picture(60.0, 16.1, before = first).houses === first.houses)
        assertFalse(picture(200.0, 16.0, before = first).houses === first.houses)
        assertFalse(picture(0.0, 16.3, before = first).houses === first.houses)
        // Da lontano bastano quelle dei dati.
        assertTrue(picture(0.0, MapStyle.HOUSES_MIN_ZOOM - 0.4).houses.shapes.isEmpty())
        assertTrue(picture(0.0, 16.0, shown = false).houses.shapes.isEmpty())
    }

    /** Le strade disegnate sono più larghe del vero: la casa di fianco si scosta intera, non resta tagliata. */
    @Test
    fun houseBesideARoadStaysWhole() {
        val z = 16.0
        val mpd = Geo.metersPerDp(z, 45.5)
        val clear = (RoadWidths.street.at(z) + RoadWidths.edge(z)) / 2 * mpd
        val road = street(at(-100.0, 0.0), at(100.0, 0.0))
        fun north(b: Building) = b.rings[0].map { (it.lat - at(0.0, 0.0).lat) * 111_320 }
        fun wide(b: Building) = b.rings[0].let { r -> r.maxOf { it.lon } - r.minOf { it.lon } } * 111_320 * cos(Math.toRadians(45.5))
        val near = house(-5.0, 4.0)
        val far = house(40.0, 40.0)
        val (moved, still) = houses(listOf(near, far), listOf(road)).houses.shapes
        assertTrue("${north(moved)}", north(moved).min() >= clear)
        assertEquals("stessa grandezza", 10.0, north(moved).max() - north(moved).min(), 0.01)
        assertEquals(10.0, wide(moved), 0.05)
        assertTrue("lontano dalle strade non si tocca", still === far)
        // L'ombra segue la casa.
        assertTrue(houses(listOf(near), listOf(road)).houses.shadows.flatten().any { s -> moved.rings[0].any { meters(it, s) < 0.01 } })
        // Tra due strade dove non ci sta si rimpicciolisce, ma resta una casa.
        val between = houses(listOf(house(-5.0, 6.0, deep = 14.0)), listOf(road, street(at(-100.0, 36.0), at(100.0, 36.0)))).houses.shapes[0]
        assertTrue("${north(between)}", north(between).min() >= clear && north(between).max() <= 36 - clear)
        val tight = houses(listOf(house(-5.0, 6.0, deep = 14.0)), listOf(road, street(at(-100.0, 26.0), at(100.0, 26.0)))).houses.shapes[0]
        assertTrue("mai più piccola dell'85%", north(tight).max() - north(tight).min() > 14 * 0.849)
        // Una stradina che le entra dentro, come quella di un box, non la sposta.
        val garage = house(-5.0, 20.0)
        assertTrue(houses(listOf(garage), listOf(street(at(0.0, 0.0), at(0.0, 25.0), size = RoadWidths.SERVICE))).houses.shapes[0] === garage)
        // La strada del viaggio è più larga, e la casa si scosta di più.
        val trip = TripLine(listOf(at(-90.0, 0.0), at(90.0, 0.0)), listOf(road))
        assertTrue(north(houses(listOf(near), listOf(road), line = trip).houses.shapes[0]).min() > north(moved).min() + 1)
    }

    /** Due case tra due strade: allargate le strade, finirebbero una contro l'altra. Restano due, e non diventano un blocco solo. */
    @Test
    fun housesPushedTowardEachOtherStayApart() {
        val roads = listOf(street(at(-100.0, 0.0), at(100.0, 0.0)), street(at(-100.0, 40.0), at(100.0, 40.0)))
        fun north(b: Building) = b.rings[0].map { (it.lat - at(0.0, 0.0).lat) * 111_320 }
        val south = house(-5.0, 3.5, deep = 12.0)
        val other = house(-5.0, 24.5, deep = 12.0)
        for (z in listOf(16.0, 16.5, 17.0)) for (pair in listOf(listOf(south, other), listOf(other, south))) {
            val shapes = houses(pair, roads, zoom = z).houses.shapes
            val (a, b) = shapes.sortedBy { north(it).min() }
            assertTrue("zoom $z: ${north(a)} ${north(b)}", north(b).min() - north(a).max() > 1.0)
            assertTrue("strette, ma ancora case", shapes.all { north(it).max() - north(it).min() > 6 })
            assertTrue("larghe come prima", shapes.all { s -> s.rings[0].let { r -> r.maxOf { it.lon } - r.minOf { it.lon } } * 111_320 * cos(Math.toRadians(45.5)) > 9.9 })
        }
        // Se erano già attaccate restano attaccate: sono una fila di case.
        val row = houses(listOf(house(-5.0, 3.5), house(5.0, 3.5)), roads).houses.shapes
        assertEquals(row[0].rings[0].maxOf { it.lon }, row[1].rings[0].minOf { it.lon }, 1e-6)
    }

    @Test
    fun housesDoNotJumpWhileTheMapZooms() {
        val roads = listOf(street(at(-100.0, 0.0), at(100.0, 0.0)), street(at(-100.0, 33.0), at(100.0, 33.0)))
        var before: List<LL>? = null
        for (i in 0..24) {
            val z = 15.7 + i * 0.06
            val ring = houses(listOf(house(-5.0, 9.0)), roads, zoom = z).houses.shapes[0].rings[0]
            before?.let { b -> assertTrue("zoom $z", ring.zip(b).all { (p, q) -> meters(p, q) < 1.5 }) }
            before = ring
        }
    }

    @Test
    fun aBiggerRoadPassesWholeOverTheTrip() {
        val main = street(at(-100.0, 0.0), at(100.0, 0.0), size = RoadWidths.MAIN)
        val ours = street(at(0.0, -100.0), at(0.0, 100.0))
        fun passing(vararg roads: DrawnRoad) = RoadShapes(45.5).build(roads.toList(), emptyList(), at(0.0, 0.0), 17.0, 250.0, 250.0, ours.points, listOf(RoadShapes.Ridden(ours.points, RoadWidths.STREET))).passing
        val over = passing(main, ours).single()
        assertEquals(RoadWidths.MAIN, over.size)
        val half = RoadWidths.ridden.at(17.0) * Geo.metersPerDp(17.0, 45.5) / 2
        assertTrue(over.points.maxOf { meters(it, at(0.0, 0.0)) } > half)
        // Se il viaggio le passa sopra con un ponte, o se la strada finisce lì contro, non si ridisegna.
        assertTrue(passing(main, DrawnRoad(ours.points, RoadWidths.STREET, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)).isEmpty())
        assertTrue(passing(street(at(0.0, 0.0), at(100.0, 0.0), size = RoadWidths.MAIN), ours).isEmpty())
    }

    @Test
    fun iconsStayPutWhileTheMapZooms() {
        val roads = listOf(street(at(-100.0, 0.0), at(100.0, 0.0), size = RoadWidths.MAIN))
        val icon = at(0.0, 2.0)
        val step = Parkings.step(16.2)
        val first = RoadShapes(45.5).offTheRoad(listOf(icon), roads, emptyList(), emptyList(), Parkings.range(step), 45.5)[0]
        // La stessa icona, con un pezzo di mappa in più: resta dov'era anche se adesso sceglierebbe un altro posto.
        val more = roads + street(at(-60.0, 60.0), at(60.0, 60.0))
        assertEquals(first, RoadShapes(45.5).offTheRoad(listOf(icon), more, emptyList(), emptyList(), Parkings.range(step), 45.5, mapOf(icon to first))[0])
        val clear = (RoadWidths.main.at(16.45) / 2 + 12) * Geo.metersPerDp(16.45, 45.5)
        assertTrue("${meters(first, at(0.0, 0.0))} m", meters(first, at(0.0, 0.0)) >= clear)
    }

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
            assertTrue("${s.name}: freccia poco visibile", abs(light(road) - light(MapStyle.arrowColor(s, road))) > 70)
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
    fun roundViewDoesNotMoveInTownWhenTheSpeedDoesNot() {
        // In paese c'è una svolta ogni cento metri: a velocità fissa la mappa deve stare ferma, qualunque cosa ci sia davanti.
        for (share in listOf(0.6, 0.9)) for (kmh in 0..65) {
            val base = Geo.viewRadiusFor(kmh / 3.6f)
            for (m in 0..600) for (gap in listOf(null, 40.0, 150.0))
                assertEquals("$kmh km/h, svolta a $m m", base, Geo.radiusForTurn(base, m.toDouble(), share, gap?.let { m + it }), 1e-9)
        }
    }

    @Test
    fun fastRoadMapTightensUntilLanesShow() {
        val share = 300 / 360.0
        for (kmh in listOf(70, 88, 92, 110, 130)) for (gap in listOf(null, 150)) {
            val base = Geo.viewRadiusFor(kmh / 3.6f)
            val radii = (900 downTo 0).map { Geo.radiusForTurn(base, it.toDouble(), share, gap?.let { g -> it + g.toDouble() }) }
            assertEquals("$kmh km/h, lontano: decide la velocità", base, radii[0], 1e-9)
            if (gap == null) assertEquals("$kmh km/h, sulla manovra", Geo.LANES_RADIUS, radii.last(), 1e-9)
            // Si stringe soltanto, e senza scatti.
            assertTrue("$kmh km/h: si allarga", radii.zipWithNext().all { (a, b) -> b <= a + 1e-9 && a - b <= 1.21 })
            // La manovra non esce mai dallo schermo mentre la mappa si stringe.
            for (k in radii.indexOfFirst { it < base }..900) assertTrue(radii[k] * share >= 900 - k + 50 - 1e-6)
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
            // Entra intera negli ultimi metri, e da lì non esce più.
            for (m in 65 downTo 0) {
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

    /** Con il viaggio acceso su [trip], che è su una strada grande [size]. */
    private fun ridden(trip: List<LL>, size: Int, roads: List<DrawnRoad>, zoom: Double = 16.0) =
        RoadShapes(45.5).build(roads, emptyList(), at(0.0, 0.0), zoom, 300.0, 300.0, trip, listOf(RoadShapes.Ridden(trip, size)))

    /** Una rotonda sotto un viadotto resta sotto. Se però il viaggio ci gira l'isola si vede, e sopra ci passano i bordi del viadotto, che non è un incrocio. */
    @Test
    fun aRoundaboutUnderAViaductIsSeenByWhoGoesRoundIt() {
        val ring = (0..16).map { val a = 2 * PI * (it % 16) / 16; at(14 * cos(a), 14 * Math.sin(a)) }
        val trip = listOf(at(0.0, -150.0)) + ring.subList(12, 17) + ring.subList(1, 5) + at(0.0, 150.0)
        val roads = listOf(street(*ring.toTypedArray(), size = RoadWidths.MAIN, half = true), street(at(0.0, -150.0), at(0.0, -14.0), size = RoadWidths.MAIN), street(at(0.0, 14.0), at(0.0, 150.0), size = RoadWidths.MAIN))
        val viaduct = DrawnRoad(listOf(at(-150.0, 5.0), at(150.0, 5.0)), RoadWidths.FAST, half = false, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        assertTrue(shapesOf(roads + viaduct).let { s -> s.rings.single().low && s.islands.single().low })
        val seen = ridden(trip, RoadWidths.MAIN, roads + viaduct)
        assertFalse(seen.rings.single().low || seen.islands.single().low)
        val edge = RoadWidths.of(RoadWidths.FAST).at(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        for (side in intArrayOf(-1, 1)) {
            val over = seen.railsOver.filter { r -> r.all { abs((it.lat - 45.5) * 111_320 - 5 - side * edge) < 4 } && r.minOf { it.lon } < at(-8.0, 0.0).lon }
            assertTrue("$side", over.isNotEmpty())
        }
        // Senza il viadotto non c'è nessun bordo da ripassare.
        assertEquals(0, ridden(trip, RoadWidths.MAIN, roads).railsOver.size)
    }

    /** Un ponte va avanti un poco oltre i suoi capi: se il taglio cade a pochi centimetri da un punto dei dati, i due pezzi restano attaccati lo stesso. */
    @Test
    fun aBridgeStaysJoinedToTheRoadAfterIt() {
        val z = 15.918
        val beside = carriageway(at(250.0, 6.0), at(-250.0, 6.0))
        for (cm in 0..1200 step 10) {
            val bridge = DrawnRoad(listOf(at(-40.0, 0.0), at(0.0, 0.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
            val on = carriageway(at(0.0, 0.0), at(cm / 100.0 + 1, 0.0), at(200.0, 0.0))
            val drawn = RoadLines.of(listOf(bridge, on, beside), at(0.0, 0.0), 300.0, z).roads.filter { it.points.first().lat < at(0.0, 2.0).lat }
            for (r in drawn) if (r.points.last().lon < at(190.0, 0.0).lon) {
                val end = r.points.last()
                assertTrue("$cm", drawn.any { it !== r && Geo.distance(it.points.first().lat, it.points.first().lon, end.lat, end.lon) < 0.1 })
            }
        }
    }

    /** La strada accanto cambia livello, senza che intorno cambi niente: la riga tra le due va avanti intera, anche se l'ultimo pezzo è corto. */
    @Test
    fun theLineGoesOnWhereTheRoadBesideChangesLevel() {
        fun low(vararg p: LL, layer: Int) = DrawnRoad(p.toList(), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, layer = layer)
        val roads = listOf(low(at(-200.0, 7.0), at(60.0, 7.0), layer = 0), low(at(-200.0, 0.0), at(200.0, 0.0), layer = 0), low(at(60.0, 7.0), at(80.0, 7.0), layer = 1))
        val lines = shapesOf(roads).seams
        fun covers(x: Double) = lines.any { l -> l.points.minOf { it.lon } <= at(x, 0.0).lon && l.points.maxOf { it.lon } >= at(x, 0.0).lon }
        for (x in -150..70) assertTrue("$x", covers(x.toDouble()))
        assertFalse(covers(95.0))
    }

    /** Da lontano una rampa stretta non si allontana dalla sua strada più che da vicino: se no, tornando al suo posto, farebbe un'onda. */
    @Test
    fun aSlimRampDoesNotGoFartherFromAfar() {
        fun away(z: Double) = apart(Ramps.slim(rampUp()), z).let { it[0].y(-100.0) - it[1].y(-100.0) }
        fun wide(z: Double) = Ramps.slim(rampUp()).let { RoadWidths.drawn(it[0], z) + RoadWidths.drawn(it[1], z) } / 2 * Geo.metersPerDp(z, 45.5)
        assertTrue("${away(15.918)} ${away(14.758)}", away(14.758) < away(15.918))
        for (z in listOf(15.918, 15.36, 14.758)) assertTrue("$z ${away(z) - wide(z)}", away(z) - wide(z) in 3.0..7.5)
    }

    /** Un ponte fatto di due pezzi, che passa sopra al viaggio dove i due si toccano, si ripassa lo stesso: il pezzo dopo non è la strada di sotto. */
    @Test
    fun aBridgeInTwoPiecesIsWholeOverTheTrip() {
        val trip = listOf(at(0.0, -200.0), at(0.0, 200.0))
        fun piece(a: Double, b: Double) = DrawnRoad(listOf(at(a, 0.0), at(b, 0.0)), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        val road = street(*trip.toTypedArray(), size = RoadWidths.FAST)
        val over = ridden(trip, RoadWidths.FAST, listOf(road, piece(-150.0, 0.0), piece(0.0, 150.0))).passing
        assertEquals(1, over.size)
        assertTrue(over[0].points.minOf { it.lon } < at(-9.0, 0.0).lon && over[0].points.maxOf { it.lon } > at(9.0, 0.0).lon)
    }

    /** Due carreggiate che si dividono e poi tornano nello stesso punto sono due strade, non una che torna indietro: in mezzo hanno la riga. */
    @Test
    fun carriagewaysThatMeetAtTheirEndsAreNotOneRoad() {
        val one = carriageway(at(-80.0, 0.0), at(-50.0, 4.0), at(50.0, 4.0), at(80.0, 0.0))
        val other = carriageway(at(80.0, 0.0), at(50.0, -4.0), at(-50.0, -4.0), at(-80.0, 0.0))
        val lines = shapesOf(listOf(one, other)).seams
        assertTrue("${lines.size}", lines.isNotEmpty() && DemoRoute.length(lines[0].points) / 2 > 80)
    }

    /** Anche una via che corre accanto a una strada più bassa, in trincea, ne resta divisa da una riga. Alla stessa altezza, due strade a doppio senso così vicine no. */
    @Test
    fun aStreetBesideALowerRoadHasALineBetweenThem() {
        fun road(y: Double, layer: Int) = DrawnRoad(listOf(at(-150.0, y), at(150.0, y)), RoadWidths.MAIN, half = false, ramp = false, tunnel = false, private = false, bridge = false, layer = layer)
        assertEquals(1, shapesOf(listOf(road(0.0, 0), road(9.0, 1))).seams.size)
        assertEquals(0, shapesOf(listOf(road(0.0, 0), road(9.0, 0))).seams.size)
    }

    /** Accanto al viaggio, che è più largo, la riga può correre proprio lungo il centro della carreggiata vicina: quella non è una strada che attraversa. */
    @Test
    fun theLineBesideTheTripDoesNotTakeTheNextCarriagewayForACrossing() {
        val y = RoadWidths.ridden.at(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        // Ondeggia appena attorno alla riga, come nei dati veri.
        val next = carriageway(*(-10..10).map { at(it * 20.0, y + if (it % 2 == 0) 0.3 else -0.3) }.toTypedArray())
        val line = ridden(trip, RoadWidths.MAIN, listOf(carriageway(*trip.toTypedArray()), next)).borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat > 45.5 } }
        assertTrue("${line.size}", line.sumOf { DemoRoute.length(it.foot) } > 250)
    }

    /** Tra i due sensi di un ponte, dove altre due rampe del ponte li attraversano, non resta un quadratino scuro. A terra lo stesso spazio è un'isola vera. */
    @Test
    fun theHoleBetweenTheTwoWaysOfABridgeIsFilled() {
        fun filled(up: Boolean): Boolean {
            fun road(a: LL, b: LL) = DrawnRoad(listOf(a, b), RoadWidths.MAIN, half = true, ramp = false, tunnel = false, private = false, bridge = up, layer = if (up) 1 else 0)
            val s = RoadShapes(45.5).build(listOf(road(at(-60.0, -7.0), at(60.0, -7.0)), road(at(60.0, 7.0), at(-60.0, 7.0)), road(at(-8.0, -60.0), at(-8.0, 60.0)), road(at(8.0, 60.0), at(8.0, -60.0))),
                emptyList(), at(0.0, 0.0), 15.36, 300.0, 300.0, emptyList(), emptyList(), between = listOf(listOf(at(-60.0, 0.0), at(60.0, 0.0))))
            // Tutto lo spazio, non solo la parte sopra o sotto alla riga in mezzo.
            return s.gaps.any { g -> g.points.all { abs(it.lon - 9.1) < 6 / 78_000.0 } && g.points.minOf { it.lat } < 45.5 - 1 / 111_320.0 && g.points.maxOf { it.lat } > 45.5 + 1 / 111_320.0 }
        }
        assertTrue(filled(true))
        assertFalse(filled(false))
    }

    /** Dove il viaggio entra in una carreggiata più grande quella si ripassa sopra, e con lei la riga che la divide dall'altra: se no ne resterebbe metà. */
    @Test
    fun theLineBetweenCarriagewaysIsWholeWhereTheTripComesIn() {
        val trip = listOf(at(0.0, -150.0), at(0.0, 150.0))
        val roads = listOf(carriageway(at(-200.0, 0.0), at(200.0, 0.0)), carriageway(at(200.0, 9.0), at(-200.0, 9.0)), street(at(0.0, -150.0), at(0.0, 0.0)))
        val y = 4.5
        val over = ridden(trip.take(1) + at(0.0, 0.0), RoadWidths.STREET, roads).railsOver
        assertTrue("${over.size}", over.any { r -> r.all { abs((it.lat - 45.5) * 111_320 - y) < 0.5 } && DemoRoute.length(r) > 10 })
    }

    /** Il viaggio corre accanto a un viadotto, un po' sotto: si vede il bordo del viadotto, dritto fino in fondo, e la metà del viadotto verso il viaggio. */
    @Test
    fun theViaductBesideTheTripKeepsItsEdge() {
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        val half = RoadWidths.of(RoadWidths.FAST).at(16.0) * RoadWidths.half(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        fun viaduct(layer: Int) = DrawnRoad(listOf(at(-100.0, half + 7), at(100.0, half + 7)), RoadWidths.FAST, half = true, ramp = false, tunnel = false, private = false, bridge = layer > 0, layer = layer)
        val s = ridden(trip, RoadWidths.MAIN, listOf(carriageway(*trip.toTypedArray()), viaduct(1)))
        val rim = s.railsOver.single()
        assertTrue(DemoRoute.length(rim) in 180.0..201.0)
        val ys = rim.map { (it.lat - 45.5) * 111_320 }
        assertTrue("$ys", ys.max() - ys.min() < 0.2 && ys.all { it in 4.5..7.5 })
        // Non tutto il viadotto: dall'altra parte può esserci la riga che lo divide da quello accanto.
        val wide = s.passing.single { it.over }
        assertEquals(half, wide.wide * RoadWidths.street.at(16.0) * Geo.metersPerDp(16.0, 45.5), 0.3)
        assertEquals(0, ridden(trip, RoadWidths.MAIN, listOf(carriageway(*trip.toTypedArray()), viaduct(0))).railsOver.size)
    }

    /** Una carreggiata che si è scostata finisce in una rotonda piccola, che nei dati è a pezzi: chi la segue ci gira dentro senza mai allontanarsene. */
    @Test(timeout = 20_000)
    fun aSmallRoundaboutInPiecesDoesNotGoRoundForEver() {
        for (r in 8..24 step 4) for (parts in 1..4) for (gap in listOf(7.0, 9.0, 12.0)) for (z in listOf(14.7, 16.0, 16.6)) {
            fun ring(k: Int): LL { val a = 2 * PI * (k % 24) / 24; return at(r + r * -cos(a), -r * Math.sin(a)) }
            val roads = (0 until parts).map { p -> street(*(p * 24 / parts..(p + 1) * 24 / parts).map(::ring).toTypedArray(), size = RoadWidths.MAIN, half = true) }
            // Entra di fianco, nel senso in cui si gira.
            val arm = carriageway(at(0.0, 150.0), at(0.0, 0.0))
            val beside = carriageway(at(-gap, 14.0), at(-gap, 150.0))
            assertTrue(apart(roads + arm + beside, z).size >= 2)
        }
    }

    /** Accanto al viaggio corre un'uscita già unita a una seconda rampa: di asfalto se ne vede tanto, e senza riga sembrerebbe una strada sola con il viaggio. */
    @Test
    fun twoRampsJoinedBesideTheTripHaveTheLineToo() {
        val z = 14.758; val mpd = Geo.metersPerDp(z, 45.5)
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        val edge = RoadWidths.edge(z) / 2 * mpd
        val ramp = RoadWidths.of(RoadWidths.FAST).at(z) * RoadWidths.half(z) * mpd / 2
        // Della prima rampa, da sola, si vede troppo poco.
        val near = RoadWidths.ridden.at(z) * mpd / 2 - ramp + edge * 2
        fun beside(y: Double) = street(at(-200.0, -y), at(200.0, -y), size = RoadWidths.FAST, half = true, ramp = true)
        fun line(vararg ramps: DrawnRoad) = ridden(trip, RoadWidths.FAST, listOf(street(*trip.toTypedArray(), size = RoadWidths.FAST, half = true)) + ramps, z)
            .borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat < 45.5 } }.sumOf { DemoRoute.length(it.foot) }
        assertEquals(0.0, line(beside(near)), 0.0)
        assertTrue(line(beside(near), beside(near + edge * 2)) > 300)
        // La seconda lontana non conta: in mezzo c'è il terreno.
        assertEquals(0.0, line(beside(near), beside(near + ramp * 2 + edge * 6)), 0.0)
    }

    /** Uno spazio che resta aperto perché divide due strade resta aperto tutto, da un ciglio all'altro, con i lati dritti: non una striscia in mezzo. */
    @Test
    fun aSpaceKeptOpenIsOpenFromSideToSide() {
        val grid = RoadGaps(0.0, 0.0, 60.0, 0.6, 5.0)
        // Lo spazio è largo sette metri; di sbieco rispetto alla griglia, e corto, così da solo si riempirebbe.
        fun p(m: Double, side: Double) = Pair(m * 0.8 - side * 0.6, m * 0.6 + side * 0.8)
        fun road(a: Pair<Double, Double>, b: Pair<Double, Double>) = grid.road(a.first, a.second, b.first, b.second, 5.0, 4, false, false, 0.0)
        road(p(-40.0, 8.5), p(40.0, 8.5)); road(p(-40.0, -8.5), p(40.0, -8.5))
        road(p(-15.0, -20.0), p(-15.0, 20.0)); road(p(15.0, -20.0), p(15.0, 20.0))
        val (ax, ay) = p(-15.0, 0.0); val (bx, by) = p(15.0, 0.0)
        val middle = { g: RoadGaps.Gap -> g.outline.any { (x, y) -> abs(x * 0.8 + y * 0.6) < 6 && abs(-x * 0.6 + y * 0.8) < 3.0 } }
        grid.keep(ax, ay, bx, by)
        assertFalse(grid.gaps(1.3, { _, _ -> Double.MAX_VALUE }) { _, _ -> false }.any(middle))
    }

    /** Accanto al viaggio la carreggiata vicina finisce dove comincia la seguente: se ne resta un filo, la riga sarebbe una seconda riga storta. */
    @Test
    fun theLineBesideTheTripWantsARoadThatIsSeen() {
        val mpd = Geo.metersPerDp(16.0, 45.5)
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        // Da sola della carreggiata vicina si vede appena abbastanza.
        val near = RoadWidths.ridden.at(16.0) * mpd / 2 - RoadWidths.of(RoadWidths.MAIN).at(16.0) * RoadWidths.half(16.0) * mpd / 2 + RoadWidths.edge(16.0) / 2 * mpd * 2.3
        fun beside(y: Double) = carriageway(at(-200.0, y), at(200.0, y))
        fun line(vararg more: DrawnRoad) = ridden(trip, RoadWidths.MAIN, listOf(beside(0.0)) + more)
            .borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat > 45.5 } }.sumOf { DemoRoute.length(it.foot) }
        assertTrue(line(beside(near)) > 300)
        assertEquals(0.0, line(beside(near), beside(near + 3)), 0.0)
    }

    /** Una rotonda piccola, con l'isola appena visibile, tra due carreggiate divise: su un ponte l'isola resta, come a terra. */
    @Test
    fun aSmallRoundaboutOnABridgeKeepsItsIsland() {
        for ((size, radii) in listOf(RoadWidths.SERVICE to 5..10, RoadWidths.STREET to 8..14)) {
            var seen = 0
            for (r in radii) {
                fun island(bridge: Boolean): Boolean {
                    fun road(p: List<LL>) = DrawnRoad(p, size, half = false, ramp = false, tunnel = false, private = false, bridge = bridge, layer = if (bridge) 1 else 0)
                    val ring = road((0..16).map { k -> at(r * Math.cos(2 * PI * (k % 16) / 16), r * Math.sin(2 * PI * (k % 16) / 16)) })
                    val gaps = RoadShapes(45.5).build(listOf(ring, road(listOf(at(r.toDouble(), 0.0), at(150.0, 0.0)))), emptyList(), at(0.0, 0.0), 17.0, 300.0, 300.0, emptyList(), emptyList(),
                        between = listOf(listOf(at(-r.toDouble(), 0.0), at(r.toDouble(), 0.0)))).gaps
                    return gaps.none { g -> g.points.any { it.lon < 9.1 } && g.points.any { it.lon > 9.1 } && g.points.any { it.lat < 45.5 } && g.points.any { it.lat > 45.5 } }
                }
                if (island(false)) { seen++; assertTrue("$size $r", island(true)) }
            }
            assertTrue("$size", seen > 0)
        }
    }

    /** Tra due carreggiate vicine corre una via che piega un poco: prende il loro colore, ma non le attraversa, e la riga va avanti. */
    @Test
    fun aStreetBetweenTwoCarriagewaysDoesNotCutTheLine() {
        fun lines(vararg more: DrawnRoad) = shapesOf(listOf(carriageway(at(-150.0, 0.0), at(150.0, 0.0)), carriageway(at(150.0, 9.0), at(-150.0, 9.0))) + more).seams
        fun covers(l: List<RoadShapes.Shape>, x: Double) = l.any { s -> s.points.minOf { it.lon } <= at(x, 0.0).lon && s.points.maxOf { it.lon } >= at(x, 0.0).lon }
        val along = lines(street(at(-20.0, 3.0), at(20.0, 6.0), half = true))
        for (x in -100..100 step 2) assertTrue("$x", covers(along, x.toDouble()))
        // Una che passa davvero da una parte all'altra la apre.
        assertFalse(covers(lines(street(at(0.0, -60.0), at(0.0, 70.0))), 0.0))
    }

    /** Tra la riga di due carreggiate e il bordo del viaggio, che copre quasi tutta la più vicina, resterebbe un filo di strada: basta il bordo. */
    @Test
    fun theTripsOwnEdgeIsEnoughBesideTheLine() {
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        val viaduct = DrawnRoad(trip, RoadWidths.FAST, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        fun lines(y: Double) = ridden(trip, RoadWidths.FAST, listOf(viaduct, carriageway(at(-200.0, y), at(200.0, y)), carriageway(at(200.0, y + 8), at(-200.0, y + 8)))).seams
        assertEquals(0, lines(9.0).size)
        assertEquals(1, lines(26.0).size)
    }

    /** Sotto al fianco di un viadotto corrono due strade divise: la loro mezzeria non è lo spartitraffico del viadotto, e il suo bordo resta intero. */
    @Test
    fun theEdgeOfAViaductIsWholeOverTwoRoads() {
        val half = RoadWidths.of(RoadWidths.FAST).at(16.0) * RoadWidths.half(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        val viaduct = DrawnRoad(listOf(at(-150.0, 0.0), at(150.0, 0.0)), RoadWidths.FAST, half = true, ramp = false, tunnel = false, private = false, bridge = true, layer = 2)
        for (m in listOf(1.5, 4.0)) {
            fun below(y: Double) = street(at(-200.0, half + m + y), at(200.0, half + m + y), half = true)
            val rails = RoadShapes(45.5).build(listOf(viaduct, below(-7.0), below(7.0)), emptyList(), at(0.0, 0.0), 16.0, 300.0, 300.0, emptyList(), emptyList(),
                between = listOf(listOf(at(-200.0, half + m), at(200.0, half + m)))).rails.filter { r -> r.all { it.lat > 45.5 } }
            assertEquals("$m", 300.0, rails.sumOf { DemoRoute.length(it) }, 10.0)
        }
    }

    /** Una stradina che corre accanto a una strada, disegnata larga, ci finirebbe sotto: si scosta, piano, e si vede tutta. Dove si unisce resta ferma. */
    @Test
    fun aLaneBesideARoadIsSeen() {
        val z = 15.918; val mpd = Geo.metersPerDp(z, 45.5)
        val lane = street(at(-140.0, 0.0), at(-120.0, -7.0), at(120.0, -7.0), at(140.0, 0.0), size = RoadWidths.SERVICE)
        fun own(wide: Double) = (wide + RoadWidths.drawn(lane, z) * mpd) / 2 + RoadWidths.edge(z) / 2 * mpd
        val road = street(at(-250.0, 0.0), at(250.0, 0.0), size = RoadWidths.MAIN)
        apart(listOf(road, lane), z)[1].let { l ->
            assertEquals(-own(RoadWidths.drawn(road, z) * mpd), l.y(0.0), 0.7)
            assertEquals(0.0, l.first().second, 0.01)
            assertEquals(0.0, l.last().second, 0.01)
            for ((a, b) in l.filter { abs(it.first) < 118 }.zipWithNext()) assertTrue("$a $b", abs(a.second - b.second) <= 0.5 * abs(a.first - b.first) + 0.1)
        }
        // Se dall'altra parte non c'è posto si ferma prima; se è già lontana non si muove.
        val wall = street(at(-250.0, -29.0), at(250.0, -29.0), size = RoadWidths.MAIN)
        apart(listOf(road, lane, wall), z).let { assertEquals(own(RoadWidths.drawn(wall, z) * mpd), abs(it[1].y(0.0) - it[2].y(0.0)), 0.7) }
        val far = street(at(-120.0, -25.0), at(120.0, -25.0), size = RoadWidths.SERVICE)
        assertEquals(-25.0, apart(listOf(road, far), z)[1].y(0.0), 0.01)
        // Il viaggio è largo come sempre anche su una stradina: quella accanto si scosta anche da lui.
        val trip = listOf(at(-250.0, 0.0), at(250.0, 0.0))
        val beside = RoadLines.of(listOf(street(*trip.toTypedArray(), size = RoadWidths.SERVICE), lane), at(0.0, 0.0), 300.0, z, trip).roads[1].points
        val y = beside.zipWithNext().first { (a, b) -> 9.1 in a.lon..b.lon }.let { (a, b) -> a.lat + (b.lat - a.lat) * (9.1 - a.lon) / (b.lon - a.lon) }
        assertEquals(-own(RoadWidths.ridden.at(z) * mpd), (y - 45.5) * 111_320, 0.7)
    }

    /** Anche uno sterrato tratteggiato accanto a una strada si scosta quanto basta per vederlo. */
    @Test
    fun aDashedTrackBesideARoadIsSeen() {
        val z = 15.918; val mpd = Geo.metersPerDp(z, 45.5)
        val road = street(at(-300.0, 0.0), at(300.0, 0.0), size = RoadWidths.MAIN)
        val track = DrawnRoad(listOf(at(-120.0, 0.0), at(-100.0, -5.0), at(150.0, -5.0)), RoadWidths.TRACK, half = false, ramp = false, tunnel = false, private = false)
        val p = RoadPicture.of(RoadPicture.View(at(0.0, -40.0), 0.0, z, 150.0, true), listOf(RoadTile(emptyList(), emptyList(), emptyList(), listOf(road), tracks = listOf(track))), null, 0.0, 0.0, false, emptyList(), emptyList(), emptyList())
        val low = p.tracks.flatten().filter { it.lon in at(-40.0, 0.0).lon..at(100.0, 0.0).lon || it.lon > at(140.0, 0.0).lon }
        assertTrue(low.isNotEmpty() && low.all { (it.lat - 45.5) * 111_320 < -(RoadWidths.drawn(road, z) + RoadWidths.edge(z)) / 2 * mpd })
    }

    /** Un viale sterrato dentro a un parco di città è tratteggiato anche se ha un nome. Una strada che il parco lo attraversa soltanto resta una via. */
    @Test
    fun aNamedWalkInsideACityParkIsDashed() {
        fun box(x: Double, y: Double) = listOf(at(-x, -y), at(x, -y), at(x, y), at(-x, y), at(-x, -y))
        val walk = DrawnRoad(listOf(at(0.0, -100.0), at(0.0, 100.0)), RoadWidths.TRACK, half = false, ramp = false, tunnel = false, private = false)
        fun dashed(vararg greens: Green) = Lanes.of(setOf(RoadTile(emptyList(), listOf(NamedLine("Viale di prova", walk.points)), emptyList(), listOf(street(at(-300.0, 150.0), at(300.0, 150.0))), tracks = listOf(walk), greens = greens.toList())), null).tracks.size
        assertEquals(1, dashed(Green(listOf(box(120.0, 120.0)), park = true)))
        assertEquals(0, dashed(Green(listOf(box(120.0, 60.0)), park = true)))
        // Un prato, o un bosco, non è un parco di città.
        assertEquals(0, dashed(Green(listOf(box(120.0, 120.0)))))
        assertEquals(0, dashed())
    }

    /** Il viaggio sale su un viadotto per una rampa, che è già un ponte: tra lei e il viadotto c'è la riga, anche dove il viadotto è ancora più in alto. */
    @Test
    fun theTripClimbingOnAViaductHasALineBesideIt() {
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        fun up(p: List<LL>, layer: Int, ramp: Boolean) = DrawnRoad(p, RoadWidths.FAST, half = true, ramp = ramp, tunnel = false, private = false, bridge = true, layer = layer)
        for (layer in 1..2) {
            val line = ridden(trip, RoadWidths.FAST, listOf(up(trip, 1, true), up(listOf(at(-200.0, 11.0), at(200.0, 11.0)), layer, false)))
                .borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat > 45.5 } }
            assertTrue("$layer", line.sumOf { DemoRoute.length(it.foot) } > 250)
        }
    }

    /** Il bordo di un viadotto che passa quasi sopra al viaggio finirebbe sotto alla linea colorata: lì ha il suo bordo la strada del viaggio. */
    @Test
    fun theTripUnderTheSideOfAViaductHasItsOwnEdge() {
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        val half = RoadWidths.of(RoadWidths.FAST).at(16.0) * RoadWidths.half(16.0) * Geo.metersPerDp(16.0, 45.5) / 2
        fun over(y: Double, layer: Int = 1) = ridden(trip, RoadWidths.MAIN, listOf(carriageway(*trip.toTypedArray()),
            DrawnRoad(listOf(at(-250.0, y), at(250.0, y)), RoadWidths.FAST, half = true, ramp = false, tunnel = false, private = false, bridge = layer > 0, layer = layer)))
        fun own(s: RoadShapes.Shapes) = s.borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat > 45.5 } }.sumOf { DemoRoute.length(it.foot) }
        over(half - 1).let { s -> assertTrue("${own(s)}", own(s) > 350); assertEquals(0, s.railsOver.size) }
        // Più in là si vede il bordo del viadotto: due righe sarebbero di troppo.
        assertEquals(1, over(half + 7).railsOver.size)
    }

    /** Una rampa stretta che si unisce a una strada già scostata ci arriva piano: non torna al suo posto tutta insieme poco prima. */
    @Test
    fun aSlimRampJoinsWithoutASuddenBend() {
        for (z in listOf(15.918, 15.36, 14.758)) {
            val (road, ramp) = apart(Ramps.slim(rampUp()), z)
            for (x in -230..-160 step 5) {
                val gap = { m: Double -> road.y(m) - ramp.y(m) }
                // Piega da una parte sola: se piegasse anche dall'altra farebbe una S.
                assertTrue("$z $x", gap(x + 10.0) - 2 * gap(x + 0.0) + gap(x - 10.0) < 0.5)
            }
        }
    }

    /** La strada accanto al viaggio nei dati è fatta di tanti pezzi: quello dopo è sempre lei, e la riga tra le due non si interrompe. */
    @Test
    fun theLineBesideTheTripGoesOnWhereTheRoadBends() {
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        for (step in listOf(12.0, 15.0, 20.0)) {
            val bends = street(*(-10..10).map { k -> at(k * step, 15.0 + abs(k) * 0.05) }.toTypedArray(), size = RoadWidths.FAST, half = true)
            val lines = ridden(trip, RoadWidths.FAST, listOf(street(*trip.toTypedArray(), size = RoadWidths.FAST, half = true), bends), 15.918).borders.filter { b -> b.with == RoadShapes.RIDDEN && b.foot.all { it.lat > 45.5 } }
            assertTrue("$step ${lines.size}", lines.size == 1 && DemoRoute.length(lines[0].foot) > step * 20 - 20)
        }
    }

    /** Nei dati il capo di una stradina può restare a un metro o due dal centro della sua strada: se quella si scosta la segue lo stesso. */
    @Test
    fun aLaneFollowsTheRoadItTouches() {
        for (short in listOf(0.0, 0.7, 1.3, 2.0)) {
            val l = apart(listOf(carriageway(at(-200.0, -3.5), at(200.0, -3.5)), carriageway(at(200.0, 3.5), at(-200.0, 3.5)), street(at(0.0, -3.5 + short), at(0.0, -80.0), size = RoadWidths.SERVICE)), 15.918)
            assertTrue(l[0].y(0.0) < -6)
            assertEquals("$short", l[0].y(0.0), l[2].first().second, 0.1)
        }
    }

    /** Viaggio e strada accanto salgono insieme su un ponte, in curva: la riga tra i due resta una sola anche se sotto passa un'autostrada e i due ponti non cominciano insieme. */
    @Test
    fun theLineBesideTheTripIsWholeOverAMotorway() {
        fun arc(radius: Double, from: Int, to: Int) = (from..to).map { k -> (k * 0.02).let { a -> at(radius * sin(a), radius * cos(a) - 300) } }
        fun road(p: List<LL>, bridge: Boolean, ramp: Boolean) = DrawnRoad(p, RoadWidths.FAST, half = true, ramp = ramp, tunnel = false, private = false, bridge = bridge, layer = if (bridge) 1 else 0)
        for (late in 0..2) for (under in listOf(false, true)) {
            val motorway = if (under) listOf(80.0, 105.0).map { street(at(it, -200.0), at(it, 200.0), size = RoadWidths.FAST, half = true) } else emptyList()
            val s = ridden(arc(300.0, -35, 35), RoadWidths.FAST, motorway + listOf(road(arc(300.0, -35, late), false, true), road(arc(300.0, late, 35), true, true),
                road(arc(310.6, -35, 0), false, false), road(arc(310.6, 0, 35), true, false)), 15.918)
            val line = s.borders.filter { it.with == RoadShapes.RIDDEN }.flatMap { it.foot }
            val holes = arc(309.4, -32, 32).filter { p -> line.none { meters(it, p) < 3 } }
            assertTrue("$late $under ${holes.size}", holes.isEmpty())
        }
    }

    /** Una stradina che corre su un ponte suo accanto a quello del viaggio non è un'altra carreggiata: non apre il bordo. */
    @Test
    fun aLaneOnItsOwnBridgeDoesNotOpenTheTrip() {
        fun up(p: List<LL>, size: Int) = DrawnRoad(p, size, half = size > 0, ramp = false, tunnel = false, private = false, bridge = true, layer = 1)
        val trip = listOf(at(-200.0, 0.0), at(200.0, 0.0))
        for (y in listOf(13.0, 14.0, 15.0)) {
            val s = ridden(trip, RoadWidths.FAST, listOf(up(trip, RoadWidths.FAST), up(listOf(at(-20.0, -y), at(10.0, -y)), RoadWidths.SERVICE), street(at(-20.0, -y), at(-60.0, -y - 20), size = RoadWidths.SERVICE)), 15.918)
            assertEquals("$y", 0, s.mouths.count { it.with == RoadShapes.RIDDEN && it.road.size == RoadWidths.SERVICE })
        }
    }
}
