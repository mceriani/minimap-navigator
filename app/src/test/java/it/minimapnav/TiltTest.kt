package it.minimapnav

import kotlin.math.abs
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry

/** La vista inclinata su una città finta: vie a scacchiera ogni 150 metri, un viale verso nord e due palazzi. */
class TiltTest {
    private val tile = 8610 to 5862
    private val cell = CellId(17220, 11725)
    private val plane = FlatPlane.of(cell)
    private val size = TileLayer.GRID.toDouble()

    private fun grid(p: LL) = FlatPlane.of(CellId(0, 0)).let { o -> o.fromLL(p).let { Coordinate(CellId.SIDE / 2 + it.x / o.meters(1.0), CellId.SIDE / 2 - it.y / o.meters(1.0)) } }
    private fun at(x: Double, y: Double) = grid(plane.toLL(x, y))
    private fun box(x: Double, y: Double, half: Double): Geometry = Envelope(at(x - half, y - half), at(x + half, y + half)).let(FlatShapes.factory::toGeometry)

    /** Tutte le strade stanno in un riquadro solo, lunghe abbastanza da coprire anche i quadrati vicini. */
    private val land: LandTile = run {
        val streets = (-10..10).flatMap { i ->
            listOf(listOf(at(-1500.0, i * 150.0), at(1500.0, i * 150.0)), listOf(at(i * 150.0, -1500.0), at(i * 150.0, 1500.0)))
        }
        LandTile(streets.mapIndexed { i, l -> LandRoad(l, if (i == 21) "secondary" else "minor", false, false, false) }, emptyList(),
            listOf(LandBuilding(box(75.0, 75.0, 30.0), 40.0), LandBuilding(box(-75.0, 75.0, 30.0), 9.0)), emptyList(), emptyList())
    }
    private fun make(c: CellId) = BlockMaker.make(c, listOf(land))

    @Test
    fun streetsStayFreeAndOnlyTallBuildingsRise() {
        val b = make(cell)
        assertTrue(b.blocks.size > 20)
        for (x in -400..400 step 10) {
            val p = FlatShapes.factory.createPoint(Coordinate(x.toDouble(), 0.0))
            assertTrue("isolato sulla strada a $x", b.blocks.none { it.contains(p) })
        }
        assertEquals(1, b.towers.size)
        assertEquals(40.0, b.towers[0].heightM, .01)
        for (r in b.roads) assertTrue(b.towers.none { it.shape.intersects(FlatShapes.line(r.points)) })
    }

    @Test
    fun lanesReachTheStreetsWithoutGaps() {
        // Una viuzza tra due strade, spezzata in tre con un pezzo di mezzo corto, e un moncone che non porta da nessuna parte.
        val lanes = listOf(listOf(at(-150.0, -60.0), at(-90.0, -60.0)), listOf(at(-90.0, -60.0), at(-70.0, -60.0)), listOf(at(-70.0, -60.0), at(0.0, -60.0)),
            listOf(at(0.0, -100.0), at(-25.0, -100.0)))
        val b = BlockMaker.make(cell, listOf(LandTile(land.roads, lanes, emptyList(), emptyList(), emptyList())))
        fun drawn(x: Double, y: Double) = FlatShapes.factory.createPoint(Coordinate(x, y)).let { p -> b.lanes.any { it.contains(p) } || b.blocks.none { it.contains(p) } }
        for (x in -150..0 step 2) assertTrue("viuzza interrotta a $x", drawn(x.toDouble(), -60.0))
        assertTrue(!drawn(-20.0, -100.0))
    }

    @Test
    fun aSmallBridgeInAWideJunctionHasNoRim() {
        fun road(bridge: Boolean, vararg p: Pair<Double, Double>) = LandRoad(p.map { at(it.first, it.second) }, "minor", false, false, bridge)
        val street = listOf(road(false, -200.0 to 0.0, 0.0 to 0.0), road(true, 0.0 to 0.0, 14.0 to 0.0), road(false, 14.0 to 0.0, 200.0 to 0.0))
        val beside = listOf(road(false, -200.0 to 11.0, 200.0 to 11.0), road(false, -200.0 to -11.0, 200.0 to -11.0))
        fun rim(roads: List<LandRoad>) = BlockMaker.make(cell, listOf(LandTile(roads, emptyList(), emptyList(), emptyList(), emptyList()))).bridges.single().let { FlatShapes.minus(it.rim, it.deck).area }
        assertTrue("da solo i bordi ci sono", rim(street) > 30)
        assertTrue("in mezzo all'asfalto no", rim(street + beside) < 1)
        assertTrue("sopra un'altra strada sì", rim(street + beside + road(false, 7.0 to -200.0, 7.0 to 200.0)) > 30)
    }

    @Test
    fun neighbouringCellsMatch() {
        val a = make(cell)
        val b = make(CellId(cell.x + 1, cell.y))
        val h = a.plane.halfM
        val east = FlatShapes.line(listOf(Coordinate(h - .01, -h), Coordinate(h - .01, h)))
        val west = FlatShapes.line(listOf(Coordinate(-h + .01, -h), Coordinate(-h + .01, h)))
        val one = a.blocks.sumOf { it.intersection(east).length }
        assertTrue(one > h)
        assertEquals(one, b.blocks.sumOf { it.intersection(west).length }, .5)
    }

    private fun trip(): TiltTrip {
        val path = listOf(plane.toLL(0.0, -400.0), plane.toLL(0.0, 0.0), plane.toLL(400.0, 0.0))
        val trip = TiltTrip(path, { DemoRoute.at(path, it).first })
        val made = trip.cells(0.0, trip.endM).associateWith(::make)
        while (trip.work(0.0, trip.endM, made, { false })) Unit
        return trip
    }

    @Test
    fun lineKeepsToTheRightAndTurnsSmoothly() {
        val trip = trip()
        assertTrue(trip.ready(0.0) && trip.ready(trip.endM))
        // Verso nord la destra è a est, verso est è a sud.
        plane.fromLL(trip.at(200.0)).let { assertTrue("x ${it.x}", it.x > 1 && it.x < 6) }
        plane.fromLL(trip.at(600.0)).let { assertTrue("y ${it.y}", it.y < -1 && it.y > -6) }
        var last = trip.mapBearing(1.0)
        for (m in 2..790) {
            val b = trip.mapBearing(m.toDouble())
            assertTrue("giro a $m", abs(Math.toDegrees(Geo.angleDiff(b, last))) < 9)
            last = b
        }
    }

    /** Un viaggio vero si prepara a tratti, e ogni tratto conta i metri da capo: la linea già fatta deve restare dov'è, senza rifarla. */
    @Test
    fun aRealTripKeepsTheLineWhenTheStretchIsRemade() {
        val rows = listOf(-600.0, -300.0, 0.0, 300.0, 600.0)
        val points = rows.flatMapIndexed { i, y -> listOf(-1200.0, 1200.0).let { if (i % 2 == 0) it else it.reversed() }.map { plane.toLL(it, y) } }
        val turn = Maneuver(Turn.LEFT, 2400.0, points[1])
        val route = Route(1, points, listOf(Crossing(0.0, 0, 1, false, false, false, 60.0)), listOf(turn))
        val lights = listOf(3100.0)
        val blocks = HashMap<CellId, Blocks>()
        fun work(t: TiltTrip, m: Double) {
            for (c in t.cells(m - 60, m + 600)) blocks.getOrPut(c) { make(c) }
            while (t.work(m, 600.0, blocks, { false })) Unit
        }
        var live = LiveTrip(route, 1500.0, emptyList(), emptyList(), lights)
        var trip = TiltTrip.next(null, live, null).first!!
        var signs = TiltSigns(trip, live.lights.map { it + trip.startM }, live.plan)
        val light = signs.lights.single()
        var remade = 0
        var last: LL? = null
        var m = 1500.0
        while (m < 5000) {
            if (!live.goodFor(route, m) || m == 2300.0) {
                val new = LiveTrip(route, m, emptyList(), emptyList(), lights)
                val before = trip.at(live.lineM(m) + trip.startM)
                val (made, goesOn) = TiltTrip.next(live, new, trip)
                assertTrue(goesOn)
                live = new
                trip = made!!
                remade++
                // Subito pronta sotto l'auto e davanti, senza aspettare che si rifaccia.
                for (d in listOf(0.0, 100.0, 300.0)) assertTrue("a ${m + d}", trip.ready(live.lineM(m + d) + trip.startM))
                assertTrue(Geo.distance(before, trip.at(live.lineM(m) + trip.startM)) < 1.5)
                signs = TiltSigns(trip, live.lights.map { it + trip.startM }, live.plan, signs)
                if (m < 3100) assertEquals(light, signs.lights.single(), 0.0)
            }
            work(trip, live.lineM(m) + trip.startM)
            val p = trip.at(live.lineM(m) + trip.startM)
            last?.let { assertTrue("salto a $m: ${Geo.distance(it, p)}", Geo.distance(it, p) in 7.0..12.5) }
            last = p
            m += 10
        }
        assertTrue(remade >= 6)
        // Un percorso nuovo ricomincia da capo.
        val other = LiveTrip(Route(2, points, route.crossings, emptyList()), 4000.0, emptyList(), emptyList(), lights)
        assertTrue(!TiltTrip.next(live, other, trip).second)
        assertTrue(TiltTrip.next(live, null, trip).first == null)
    }

    /** Il motore della mappa scarta tutte le forme se una sola è vuota: sul telefono sparirebbero le strade. */
    @Test
    fun shapesAreNeverEmpty() {
        val trip = trip()
        val view = TiltView(trip.at(100.0), trip.mapBearing(100.0), TiltView.scaleFor(50.0, 720.0), 720.0, 720.0, 360.0, 498.0)
        val made = view.cells().associateWith(::make)
        fun points(a: JSONArray): Int = if (a.length() > 0 && a[0] !is JSONArray) 1 else (0 until a.length()).sumOf { points(a.getJSONArray(it)) }
        fun check(text: String, least: Int) {
            val all = JSONObject(text).getJSONArray("features")
            assertTrue(all.length() > 0)
            for (i in 0 until all.length()) {
                val g = all.getJSONObject(i).getJSONObject("geometry")
                val c = g.getJSONArray("coordinates")
                if (g.getString("type") == "Polygon") for (k in 0 until c.length()) assertTrue(c.getJSONArray(k).length() >= 4)
                assertTrue(points(c) >= least)
            }
        }
        // Un quadrato con i bordi degli isolati vuoti, come capita quando uno finisce proprio sul confine.
        val b = made.values.first()
        val odd = Blocks(b.cell, b.plane, b.roads, b.blocks, b.edges + FlatShapes.factory.createLineString(), b.greens + FlatShapes.factory.createPolygon(), b.waters, b.lanes, b.towers, b.bridges, b.names)
        check(TiltShapes.ground(made.values.toList() + odd, listOf(cell), trip), 2)
        check(TiltShapes.haze(view, TiltColors.NIGHT, trip.between(126.0, 700.0, 4.0), emptyList()), 4)
    }

    @Test
    fun lightsStayOutOfTheLabels() {
        val trip = trip()
        fun view(m: Double) = TiltView(trip.at(m), trip.mapBearing(m), 0.4, 720.0, 720.0, 360.0, 498.0)
        fun lights(areas: List<FloatArray>) = TiltSigns(trip, listOf(300.0), emptyList())
            .step(200.0, view(200.0), TiltSigns.Screen(true, 1.0, areas, 0.0), true, emptySet(), { 100.0 }, 22.0, 0.0, ::view)
            .filter { it.icon == TiltStyle.LIGHT_ICON }
        val seen = lights(emptyList())
        assertEquals(1, seen.size)
        val p = view(200.0).spot(seen[0].at)!!
        val (x, y) = (p.x - 360).toFloat() to (p.y - 498).toFloat()
        // Una scritta sopra il semaforo, vista dall'auto: sparisce. Una più in là non lo tocca.
        assertEquals(0, lights(listOf(floatArrayOf(x - 80, y - 30, x + 80, y - 5))).size)
        assertEquals(1, lights(listOf(floatArrayOf(x + 100, y - 30, x + 200, y - 5))).size)
    }

    @Test
    fun viewLooksAhead() {
        val v = TiltView(plane.toLL(0.0, 0.0), .5, 1.0, 412.0, 915.0, 206.0, 640.0)
        assertNotNull(v.spot(v.car))
        v.spot(v.car)!!.let { assertEquals(206.0, it.x, .01); assertEquals(640.0, it.y, .01); assertEquals(1.0, it.scale, .001) }
        for (d in listOf(50.0, 200.0, 600.0)) {
            val s = v.spot(v.ground(20.0, d))!!
            assertTrue(s.x > 206 && s.y < 640 && s.scale < 1)
            assertEquals(d, v.aheadAt(s.y), d * .01)
            assertEquals(20 / v.metersPerDpAt(d), s.x - 206, .2)
        }
        assertEquals(FlatPlane.cellAt(v.car), v.cells().first())
        // Il nord e la meta restano sul bordo della mappa rotonda.
        val r = TiltView(v.car, .5, 1.0, 720.0, 720.0, 360.0, 498.0)
        r.onCircle(700.0, 80.0).let { assertTrue(hypot(it.x - 360, it.y - 360) < 360) }
    }

    @Test
    fun topViewCoversWhatIsNotReady() {
        val s = TiltSwitch()
        var changes = 0
        var was = false
        fun run(from: Double, to: Double, state: (Double) -> Pair<Boolean, Boolean>) {
            var t = from
            while (t < to) { val (near, far) = state(t); if (s.step(t, near, far) != was) { was = !was; changes++ }; t += .2 }
        }
        run(0.0, 4.0) { false to false }
        assertTrue("si parte dall'alto", !s.tilted)
        run(4.0, 6.0) { true to false }
        assertTrue("manca ancora qualcosa lontano", !s.tilted)
        run(6.0, 8.0) { true to true }
        assertTrue(s.tilted)
        // Un quadrato in ritardo di un secondo, o uno lontano, non fanno cambiare vista.
        run(8.0, 40.0) { t -> (t % 10 > 1) to false }
        assertTrue(s.tilted && changes == 1)
        run(40.0, 42.0) { false to false }
        assertTrue("manca vicino", !s.tilted)
        run(42.0, 54.0) { true to true }
        assertTrue("prima di risalire si aspetta", !s.tilted)
        run(54.0, 60.0) { true to true }
        assertTrue(s.tilted)
        changes = 0
        // Nel caso peggiore, con la mappa che va e viene, i cambi restano pochi.
        run(60.0, 180.0) { t -> (t % 4 > 2).let { it to it } }
        assertTrue("$changes cambi in due minuti", changes <= 14)
    }

    @Test
    fun theLogTellsWhenDrawingStutters() {
        val pace = TiltPace()
        for (i in 0..9) assertEquals(null, pace.frame(i * 1000L + 1, if (i == 4) 40.0 else 8.0, if (i < 6) 2 else 0))
        pace.drawn(30.0, 2)
        assertEquals("fluidità: con 0 quadrati insieme app 5 (0 lenti, il peggiore 8 ms), mappa 0 (0 lenti, il peggiore 0 ms); " +
            "con 2 quadrati insieme app 6 (1 lenti, il peggiore 40 ms), mappa 1 (1 lenti, il peggiore 30 ms)", pace.frame(10_001, 8.0, 0))
        assertEquals(null, pace.frame(11_001, 8.0, 0))
    }

    @Test
    fun marksStayOffTheButtons() {
        val here = LL(45.48, 9.2)
        val view = TiltView(here, 0.0, 0.3, 412.0, 915.0, 206.0, 640.0)
        val open = TiltView.Free(20.0, 160.0, 392.0, 730.0)
        val busy = TiltView.Free(20.0, 160.0, 392.0, 730.0, 590.0, 620.0)
        // La meta alle spalle a sinistra: senza tasti va nell'angolo in basso, con i tasti si ferma sopra.
        val goal = LL(45.47, 9.19)
        assertEquals(730.0, view.goalDot(goal, 1.0, open, -1).y, .1)
        val dot = view.goalDot(goal, 1.0, busy, -1)
        assertEquals(590.0, dot.y, .1)
        assertEquals(20.0, dot.x, .1)
        assertEquals(620.0, view.goalDot(LL(45.47, 9.21), 1.0, busy, 1).y, .1)
        // Il nord dalla stessa parte: una sopra l'altra, senza toccarsi.
        val south = TiltView(here, Math.toRadians(140.0), 0.3, 412.0, 915.0, 206.0, 640.0)
        val north = south.northDot(1.0, busy, 1)
        val moved = south.apart(north, TiltView.Dot(north.x, north.y, 11.0, 1.0))
        assertTrue(north.y - moved.y > 22)
        assertEquals(north.y, south.apart(north, null).y, .001)
    }

    @Test
    fun cellsCoverTheirTiles() {
        assertEquals(tile, cell.tiles[0])
        assertEquals(4, cell.tiles.toSet().size)
        assertEquals(size, CellId.SIDE * 2, 0.0)
    }
}
