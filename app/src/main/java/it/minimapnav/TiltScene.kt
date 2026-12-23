package it.minimapnav

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.Polygon

/** Le forme della vista inclinata scritte come le vuole la mappa (GeoJSON). Si preparano fuori dal thread che disegna. */
object TiltShapes {
    const val NOTHING = "{\"type\":\"FeatureCollection\",\"features\":[]}"

    /** Isolati, verde, acqua, viette e ponti dei quadrati [cells]. Al posto di quelli in [missing], che non sono pronti, un isolato solo. */
    fun ground(cells: Collection<Blocks>, missing: Collection<CellId>, trip: TiltTrip?): String {
        val out = Features()
        for (b in cells) {
            for (q in b.blocks) out.area(b.plane, q, "\"k\":${TiltStyle.BLOCK}")
            for (q in b.edges) out.line(b.plane, q, "\"k\":${TiltStyle.EDGE}")
            for (q in b.greens) out.area(b.plane, q, "\"k\":${TiltStyle.GREEN}")
            for (q in b.waters) out.area(b.plane, q, "\"k\":${TiltStyle.WATER}")
            for (q in b.lanes) out.area(b.plane, q, "\"k\":${TiltStyle.LANE}")
            for ((over, bridges) in b.bridges.groupBy { trip?.goesOver(it.key) == true }) {
                val k = if (over) TiltStyle.BRIDGE_OVER else TiltStyle.BRIDGE
                // Piani uniti: tra due pezzi dello stesso ponte non deve restare un filo.
                val deck = FlatShapes.grow(FlatShapes.grow(FlatShapes.union(bridges.map { it.deck }), .6), -.6)
                val rims = FlatShapes.grow(FlatShapes.grow(FlatShapes.minus(FlatShapes.union(bridges.map { it.rim }), FlatShapes.grow(deck, .01)), -.25), .25)
                for (q in LandTile.polygonsOf(rims)) if (q.area > 9) out.area(b.plane, q, "\"k\":$k,\"o\":1")
                for (q in LandTile.polygonsOf(deck)) out.area(b.plane, q, "\"k\":$k,\"o\":2")
            }
        }
        for (c in missing) FlatPlane.of(c).let { p ->
            val h = p.halfM
            out.area(p, FlatShapes.factory.createPolygon(arrayOf(Coordinate(-h, -h), Coordinate(h, -h), Coordinate(h, h), Coordinate(-h, h), Coordinate(-h, -h))), "\"k\":${TiltStyle.BLOCK}")
        }
        return out.toString()
    }

    /** I palazzi: "h" l'altezza vera, che ne decide il colore, "a" quella disegnata. */
    fun towers(cells: Collection<Blocks>, trip: TiltTrip?): String {
        val out = Features()
        for (b in cells) for (t in b.towers) {
            val top = min(TiltStyle.drawnHeight(t.heightM), trip?.loweredTo(t.key) ?: Double.MAX_VALUE)
            out.area(b.plane, t.shape, "\"h\":${num(t.heightM, 1)},\"a\":${num(top, 2)}")
        }
        return out.toString()
    }

    fun line(points: List<LL>): String = if (points.size < 2) NOTHING else Features().apply { line(points) }.toString()

    /**
     * La foschia: strisce appoggiate a terra, ognuna un po' più fitta di quella prima, con il percorso [route] ritagliato fuori. Dove il percorso
     * svanisce ([fade], metri da [route] e quanto si vede ancora) la foschia torna piano.
     */
    fun haze(view: TiltView, colors: TiltColors, route: List<LL>, fade: List<Pair<List<LL>, Double>>): String {
        val out = Features()
        val end = TiltStyle.hazeEnd(view.carY)
        val plane = FlatPlane.around(view.car)
        fun ribbon(l: List<LL>, w: Double): Geometry =
            if (l.size < 2) FlatShapes.NOTHING else FlatShapes.growFlat(FlatShapes.line(l.map(plane::fromLL)), w)
        val hole = ribbon(route, TiltStyle.ROUTE_HALF_M - .05)
        val ends = fade.map { (l, seen) -> ribbon(l, TiltStyle.ROUTE_HALF_M - .05) to seen }
        for (i in 0 until BANDS) {
            val y0 = end * i / BANDS
            val y1 = end * (i + 1) / BANDS
            // Margini larghi in cima e ai lati: girando, prima che la foschia si rifaccia, non deve spuntare un pezzo senza.
            val a = view.aheadAt(if (i == 0) -.1 * view.height else y0)
            val b = view.aheadAt(y1)
            val v = TiltStyle.hazeAt(colors, (y0 + y1) / 2, view.carY)
            fun corner(right: Boolean, ahead: Double) = view.metersPerDpAt(ahead).let { m ->
                plane.fromLL(view.ground(if (right) (view.width * 2 - view.carX) * m else -(view.carX + view.width) * m, ahead))
            }
            val band = FlatShapes.factory.createPolygon(arrayOf(corner(false, a), corner(true, a), corner(true, b), corner(false, b), corner(false, a)))
            var rest: Geometry = band
            if (!hole.isEmpty && hole.intersects(band)) rest = FlatShapes.minus(rest, hole)
            for ((g, seen) in ends) if (!g.isEmpty && g.intersects(band)) {
                rest = FlatShapes.minus(rest, g)
                for (q in FlatShapes.polygons(FlatShapes.common(g, band))) out.area(plane, q, "\"v\":${num(v * (1 - seen), 3)}")
            }
            for (q in LandTile.polygonsOf(rest)) out.area(plane, q, "\"v\":${num(v, 3)}")
        }
        return out.toString()
    }

    /** Un segno in piedi sulla mappa: l'icona [icon], attaccata per [anchor] al punto [at]. */
    class Sign(val at: LL, val icon: String, val anchor: String, val size: Double, val seen: Double)

    fun signs(l: List<Sign>): String = Features().apply {
        for (s in l) point(s.at, "\"i\":${org.json.JSONObject.quote(s.icon)},\"p\":\"${s.anchor}\",\"s\":${num(s.size, 3)},\"v\":${num(s.seen, 2)}")
    }.toString()

    private const val BANDS = 36
    private fun num(v: Double, digits: Int): String = String.format(Locale.US, "%.${digits}f", v)

    /** Una sola forma vuota e il motore della mappa scarta tutte le altre insieme a lei: qui non deve entrare. */
    private class Features {
        private val s = StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[")
        private var first = true

        private fun open(props: String, type: String) {
            if (!first) s.append(',')
            first = false
            s.append("{\"type\":\"Feature\",\"properties\":{").append(props).append("},\"geometry\":{\"type\":\"").append(type).append("\",\"coordinates\":")
        }
        private fun put(p: LL) { s.append('['); put(p.lon); s.append(','); put(p.lat); s.append(']') }
        /** Otto cifre dopo la virgola: un millimetro. A mano, perché i punti sono decine di migliaia. */
        private fun put(v: Double) {
            var n = Math.round(abs(v) * 1e8)
            if (v < 0) s.append('-')
            s.append(n / 100_000_000).append('.')
            n %= 100_000_000
            var ten = 10_000_000L
            while (ten > 0) { s.append('0' + (n / ten % 10).toInt()); ten /= 10 }
        }
        private fun put(l: LineString, plane: FlatPlane) {
            s.append('[')
            val c = l.coordinateSequence
            for (i in 0 until c.size()) { if (i > 0) s.append(','); put(plane.toLL(c.getX(i), c.getY(i))) }
            s.append(']')
        }

        fun area(plane: FlatPlane, q: Polygon, props: String) {
            if (q.isEmpty) return
            open(props, "Polygon")
            s.append('[')
            put(q.exteriorRing, plane)
            for (i in 0 until q.numInteriorRing) { s.append(','); put(q.getInteriorRingN(i), plane) }
            s.append("]}}")
        }
        fun line(plane: FlatPlane, l: LineString, props: String) {
            if (l.numPoints < 2) return
            open(props, "LineString")
            put(l, plane)
            s.append("}}")
        }
        fun line(l: List<LL>) {
            if (l.size < 2) return
            open("", "LineString")
            s.append('[')
            for ((i, p) in l.withIndex()) { if (i > 0) s.append(','); put(p) }
            s.append("]}}")
        }
        fun point(p: LL, props: String) { open(props, "Point"); put(p); s.append("}}") }
        override fun toString() = s.toString() + "]}"
    }
}

/** Un semaforo sul percorso: a che metro, e il punto della strada. */
class TiltLight(val m: Double, val on: LL)

/**
 * I segni in piedi sulla vista inclinata: i prossimi tre semafori e i nomi delle vie grandi che si incrociano. Compaiono e spariscono piano, e
 * non coprono mai il percorso o le scritte.
 */
class TiltSigns(private val trip: TiltTrip, lights: List<Double>, private val plan: List<Maneuver>, before: TiltSigns? = null) {
    // Un semaforo già visto tiene i suoi metri anche se rifacendo la linea si spostano di poco: il lato e la dissolvenza si ricordano così.
    val lights: List<Double> = lights.map { m -> before?.lights?.minByOrNull { abs(it - m) }?.takeIf { abs(it - m) < SAME_LIGHT_M } ?: m }.sorted()

    /** Il lato di un semaforo: [far] da lontano, [near] negli ultimi [switchM] metri. 1 = destra. */
    class Side(val far: Int, val near: Int, val switchM: Double)

    /** Quanto è grande un punto del disegno approvato su questo schermo: 1 sul monitor. */
    class Screen(val round: Boolean, val unit: Double, val areas: List<FloatArray>, val topLimit: Double)

    // Quando il viaggio si allunga i lati già scelti restano, e niente ricompare da capo.
    private val sides: MutableMap<Double, Side> = before?.sides ?: ConcurrentHashMap()
    private val seen: MutableMap<String, Double> = before?.seen ?: ConcurrentHashMap()

    private fun baseOf(m: Double, side: Int): LL {
        val a = trip.at(m - 10)
        val b = trip.at(m)
        val dir = Geo.bearing(a.lat, a.lon, b.lat, b.lon)
        // Sul bordo della strada: dalla linea in mezzo sarebbero 8,5 metri, qui si conta quanto la linea è già a destra.
        return Geo.move(b.lat, b.lon, dir + Math.PI / 2, side * ASIDE_M - trip.offset(m)).let { LL(it.first, it.second) }
    }

    private fun heightOf(s: TiltView.Spot, screen: Screen) = BIG * max(30.0, 50 * s.scale.pow(.6)) * screen.unit * (if (screen.round) 1.0 else PHONE_LIGHT)

    /** true se un semaforo alto [h] con il piede in [p] copre il punto [r] della linea. */
    private fun covers(p: TiltView.Spot, h: Double, r: TiltView.Spot, metersPerDp: Double) =
        abs(r.x - p.x) < h * .21 + 2.6 * r.scale / metersPerDp && r.y > p.y - h && r.y < p.y - h * .2

    /**
     * Il lato si decide una volta sola guardando tutto l'avvicinamento, da 330 metri a 6: quello che copre meno il percorso, al massimo un cambio,
     * mai negli ultimi 50 metri.
     */
    private fun sideOf(m: Double, screen: Screen, viewAt: (Double) -> TiltView): Side = sides.getOrPut(m) {
        val turn = plan.firstOrNull { abs(it.distanceM - m) < 30 && it.turn != Turn.ARRIVE }
        val first = if (turn != null && (turn.turn in RIGHTS || turn.turn == Turn.ROUNDABOUT && m < turn.distanceM + 12) ||
            plan.any { it.turn == Turn.ROUNDABOUT && abs(it.distanceM + it.lengthM - m) < 25 }) -1 else 1
        class Look(val left: Double, val right: Int, val wrong: Int)
        val looks = ArrayList<Look>()
        val bases = listOf(1, -1).map { baseOf(m, it) }
        var u = SEEN_M
        while (u > 6) {
            if (m - u >= 0) {
                val view = viewAt(m - u)
                val line = generateSequence(10.0) { it + 6 }.takeWhile { it < 400 && m - u + it <= trip.endM }.mapNotNull { view.spot(trip.at(m - u + it)) }.toList()
                val c = bases.map { b -> view.spot(b)?.let { p -> val h = heightOf(p, screen); if (line.any { covers(p, h, it, view.metersPerDp) }) 1 else 0 } ?: 0 }
                looks.add(Look(u, c[0], c[1]))
            }
            u -= 6
        }
        var best = Side(first, first, 0.0)
        var cost = Double.MAX_VALUE
        fun attempt(far: Int, near: Int, at: Double, extra: Double) {
            val c = extra + looks.sumOf { l -> (if ((if (l.left > at) far else near) == 1) l.right else l.wrong) }
            if (c < cost) { cost = c; best = Side(far, near, at) }
        }
        attempt(first, first, 0.0, 0.0)
        attempt(-first, -first, 0.0, .5)
        var d = 300.0
        while (d >= 50) { attempt(1, -1, d, 2.0); attempt(-1, 1, d, 2.0); d -= 6 }
        best
    }

    private fun fade(key: String, show: Boolean, dt: Double): Double {
        val a = seen[key] ?: return (if (dt > 0) 0.0 else if (show) 1.0 else 0.0).also { seen[key] = it }
        return (if (dt > 0) a + ((if (show) 1.0 else 0.0) - a).coerceIn(-dt * 2.5, dt * 2.5) else if (show) 1.0 else 0.0).also { seen[key] = it }
    }

    /**
     * I segni con l'auto a [done] metri. [hidden]: nomi già scritti altrove. [widthOf]: quanto è lungo un nome, in punti; [nameHeight] quanto è alto.
     * [viewAt]: come si vedrà da un altro metro del viaggio. [dt]: secondi passati, 0 per comparire subito.
     */
    fun step(done: Double, view: TiltView, screen: Screen, showLights: Boolean, hidden: Set<String>, widthOf: (String) -> Double, nameHeight: Double, dt: Double,
             viewAt: (Double) -> TiltView): List<TiltShapes.Sign> {
        val out = ArrayList<TiltShapes.Sign>()
        val k = screen.unit
        val taken = ArrayList<DoubleArray>()
        for (a in screen.areas) taken.add(doubleArrayOf(view.carX + a[0], view.carY + a[1], view.carX + a[2], view.carY + a[3]))
        taken.add(if (screen.round) doubleArrayOf(view.width / 2 - 200 * k, 0.0, view.width / 2 + 200 * k, screen.topLimit) else doubleArrayOf(0.0, 0.0, view.width, screen.topLimit))
        val disc = 38 * (if (screen.round) k else .62)
        taken.add(doubleArrayOf(view.carX - disc, view.carY - disc, view.carX + disc, view.carY + disc))
        val line = generateSequence(10.0) { it + 6 }.takeWhile { it < 700 && done + it <= trip.endM }.mapNotNull { view.spot(trip.at(done + it)) }.toList()

        // Le righe in alto sono una, due o tre (indicazione, "Poi", semafori): un semaforo che ci finisce sotto aspetta, e ricompare più in basso.
        val labels = taken.take(screen.areas.size)
        fun underLabel(p: TiltView.Spot, h: Double) = labels.any { p.x - h * .3 < it[2] && it[0] < p.x + h * .3 && p.y - h < it[3] && it[1] < p.y }

        if (showLights) for (m in lights.filter { it >= done + 4 && it <= done + SEEN_M && trip.ready(it) }.take(3)) {
            val s = sideOf(m, screen, viewAt).let { if (m - done > it.switchM) it.far else it.near }
            for (side in listOf(1, -1)) {
                val at = baseOf(m, side)
                val p = view.spot(at) ?: continue
                val h = heightOf(p, screen)
                val fits = !underLabel(p, h) && p.y - h >= screen.topLimit - (if (screen.round) 2 * k else 0.0) &&
                    if (screen.round) hypot(p.x - view.width / 2, p.y - h / 2 - view.height / 2) <= 330 * k else p.x > 17 && p.x < view.width - 17
                val v = fade("$m/$side", side == s && fits, dt)
                if (v > .02) out.add(TiltShapes.Sign(at, TiltStyle.LIGHT_ICON, "bottom", h / LIGHT_DP / perspective(p), v))
                if (side == s) taken.add(doubleArrayOf(p.x - h * .3, p.y - h, p.x + h * .3, p.y))
            }
        }
        var n = 0
        for (c in trip.crossings(done + 18, done + 300)) {
            if (n >= 2) break
            if (c.name in hidden) continue
            val p = view.spot(c.at) ?: continue
            val w = widthOf(c.name)
            val left = if (c.side < 0) p.x - w else p.x
            val top = p.y - nameHeight / 2
            val free = taken.none { left < it[2] && it[0] < left + w && top < it[3] && it[1] < top + nameHeight } &&
                line.none { it.x > left - 16 * it.scale - 3 && it.x < left + w + 16 * it.scale + 3 && it.y > top - 4 && it.y < top + nameHeight + 4 } &&
                if (screen.round) listOf(left, left + w).all { x -> listOf(top, top + nameHeight).all { y -> hypot(x - view.width / 2, y - view.height / 2) < 346 * k } }
                else left > 8 && left + w < view.width - 8
            val v = fade("${c.name}/${c.m}", free, dt)
            if (free) { n++; taken.add(doubleArrayOf(left, top, left + w, top + nameHeight)) }
            val shown = min(v, min((done + 300 - c.m) / 40, (c.m - done - 18) / 12))
            if (shown > .02) out.add(TiltShapes.Sign(c.at, c.name, if (c.side < 0) "right" else "left", 1 / perspective(p), shown))
        }
        return out
    }

    companion object {
        private const val ASIDE_M = 8.5
        private const val SEEN_M = 330.0
        private const val BIG = 1.25
        private const val SAME_LIGHT_M = 3.0
        private const val PHONE_LIGHT = .78
        /** Altezza dell'icona del semaforo, in punti. */
        const val LIGHT_DP = 60
        private val RIGHTS = setOf(Turn.SLIGHT_RIGHT, Turn.RIGHT, Turn.SHARP_RIGHT, Turn.UTURN_RIGHT, Turn.FORK_RIGHT, Turn.EXIT_RIGHT)
        /** MapLibre rimpicciolisce da sola le icone lontane, ma la metà di quanto dovrebbe: qui la misura la decidiamo noi. */
        private fun perspective(p: TiltView.Spot) = .5 + .5 * p.scale
    }
}
