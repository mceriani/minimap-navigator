package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Le strade dei riquadri attorno all'auto, con le corsie di parcheggio riconosciute. Nei dati spesso non c'è scritto che lo sono: sembrano
 * stradine come le altre, e accanto alla strada vera confondono. Una lo è nel tratto in cui corre dritta di fianco a una strada, a pochi metri,
 * senza un nome suo, e da quella strada ci si entra. Il resto della stradina resta com'è: può essere una vera strada di paese.
 */
class Lanes private constructor(private val tiles: Set<RoadTile>, val roads: List<DrawnRoad>) {
    private class P(val x: Double, val y: Double)
    private class Seg(val a: P, val b: P, val of: Any?) {
        val length = hypot(b.x - a.x, b.y - a.y)
        val ux = (b.x - a.x) / length; val uy = (b.y - a.y) / length
        /** Quanto avanti lungo il segmento sta [p], e quanto di lato. */
        fun ahead(p: P) = (p.x - a.x) * ux + (p.y - a.y) * uy
        fun aside(p: P) = abs((p.x - a.x) * uy - (p.y - a.y) * ux)
        fun distance(p: P): Double { val t = ahead(p).coerceIn(0.0, length); return hypot(p.x - a.x - ux * t, p.y - a.y - uy * t) }
    }

    /** I segmenti per zona: in ogni quadretto quelli che passano entro [BESIDE_M] metri. */
    private class Near {
        private val cells = HashMap<Long, ArrayList<Seg>>()
        private fun cell(v: Double) = floor(v / CELL_M).toInt()
        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        fun add(points: List<P>, of: Any? = null) {
            for ((a, b) in points.zipWithNext()) {
                if (hypot(b.x - a.x, b.y - a.y) < 0.05) continue
                val s = Seg(a, b, of)
                for (x in cell(min(a.x, b.x) - BESIDE_M)..cell(max(a.x, b.x) + BESIDE_M)) for (y in cell(min(a.y, b.y) - BESIDE_M)..cell(max(a.y, b.y) + BESIDE_M))
                    cells.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
        }
        fun at(p: P): List<Seg> = cells[key(cell(p.x), cell(p.y))].orEmpty()
    }

    /** Una stradina a passi di [STEP_M] metri, e per ogni passo se è corsia di parcheggio. [shape]: i suoi punti nei dati. */
    private class Lane(val road: DrawnRoad, val shape: List<P>) {
        private val bend = ArrayList<Boolean>()
        val points: List<P> = ArrayList<P>().also { out ->
            out.add(shape.first())
            bend.add(true)
            for ((a, b) in shape.zipWithNext()) {
                val length = hypot(b.x - a.x, b.y - a.y)
                val n = max(1, Math.round(length / STEP_M).toInt())
                if (length > 0.05) for (k in 1..n) { out.add(P(a.x + (b.x - a.x) * k / n, a.y + (b.y - a.y) * k / n)); bend.add(k == n) }
            }
        }
        /** Il tratto [from]..[to] con i soli punti dove piega. */
        fun part(from: Int, to: Int) = (from..to).filter { it == from || it == to || bend[it] }.map { points[it] }
        val quiet = BooleanArray(points.size)
        fun quietAt(p: P): Boolean = quiet[points.indices.minBy { hypot(points[it].x - p.x, points[it].y - p.y) }]

        /** I tratti dove vale [yes], colmando i vuoti più corti di [gap] passi. */
        fun runs(gap: Int, yes: (Int) -> Boolean): List<IntRange> {
            val out = ArrayList<IntRange>()
            for (i in points.indices) if (yes(i)) {
                val last = out.lastOrNull()
                if (last != null && i - last.last <= gap + 1) out[out.size - 1] = last.first..i else out.add(i..i)
            }
            return out
        }
    }

    companion object {
        private const val KY = 111_320.0
        private const val STEP_M = 3.0
        private const val CELL_M = 40.0
        /** Fin dove una corsia sta "di fianco": strada, marciapiede o aiuola, e i posti auto. */
        private const val BESIDE_M = 16.0
        private const val CLOSE_M = 5.0
        /** Coseno dell'angolo tra due strade parallele: 12 gradi. */
        private const val PARALLEL = 0.978
        private const val SHORTEST_M = 24.0
        private const val GAP_M = 12.0
        /** Quanto si allunga una corsia riconosciuta, per arrivare all'incrocio dopo. */
        private const val STRETCH_M = 45.0
        /** Lunghezza massima dei passaggi tra la strada e la corsia. */
        private const val LINK_M = 32.0
        private const val TOUCH_M = 2.0
        /** Quanto possono distare i due pezzi della stessa strada sul bordo tra due riquadri. */
        private const val SEAM_M = 0.8

        fun of(tiles: Set<RoadTile>, before: Lanes?): Lanes {
            if (before != null && before.tiles == tiles) return before
            val all = tiles.flatMap { it.drawn }
            val origin = all.firstOrNull()?.points?.first() ?: return Lanes(tiles, all)
            val kx = KY * cos(Math.toRadians(origin.lat))
            fun xy(p: LL) = P((p.lon - origin.lon) * kx, (p.lat - origin.lat) * KY)
            val streets = Near()
            for (r in all) if (r.size >= RoadWidths.STREET && !r.tunnel && !r.bridge) streets.add(r.points.map(::xy))
            val names = Near()
            for (t in tiles) for (n in t.names) names.add(n.points.map(::xy))
            fun unknown(r: DrawnRoad) = r.size == RoadWidths.SERVICE && !r.quiet && !r.tunnel && !r.bridge
            val lanes = whole(tiles.flatMap { t ->
                val s = t.square?.let { listOf(xy(LL(it.south, it.west)), xy(LL(it.north, it.east))) }
                t.drawn.filter(::unknown).flatMap { r -> r.points.map(::xy).let { l -> if (s == null) listOf(Piece(r, l, false, false)) else inside(r, l, s[0], s[1]) } }
            })

            // Dove una stradina tocca o attraversa una strada (il punto in comune può mancare: chi fa i riquadri toglie quelli in linea retta).
            val doors = Near()
            for (l in lanes) for (p in l.points) if (streets.at(p).any { it.distance(p) < TOUCH_M }) doors.add(listOf(p, P(p.x + 0.1, p.y)))
            val every = Near()
            for (l in lanes) every.add(l.points, l)
            val found = Near()
            for (l in lanes) {
                if (l.points.size < 2) continue
                val middle = l.points[l.points.size / 2]
                if (names.at(middle).any { it.distance(middle) < TOUCH_M }) continue
                for (run in l.runs((GAP_M / STEP_M).toInt()) { i -> beside(l.points, i, streets) }) {
                    if ((run.last - run.first) * STEP_M < SHORTEST_M) continue
                    if (run.none { i -> doors.at(l.points[i]).any { it.distance(l.points[i]) < BESIDE_M } }) continue
                    // Cambia aspetto solo a un incrocio o in fondo, mai a metà di un tratto senza niente attorno.
                    val stops = l.points.indices.filter { i -> i == 0 || i == l.points.size - 1 || crossing(l, l.points[i], streets, every) }
                    val from = stops.lastOrNull { it <= run.first && (run.first - it) * STEP_M <= STRETCH_M } ?: stops.first { it >= run.first }
                    val to = stops.firstOrNull { it >= run.last && (it - run.last) * STEP_M <= STRETCH_M } ?: stops.last { it <= run.last }
                    if ((to - from) * STEP_M < SHORTEST_M || goesOn(l, from, to, streets, every)) continue
                    for (i in from..to) l.quiet[i] = true
                    found.add(l.points.subList(from, to + 1))
                }
            }
            for (r in all) if (r.quiet && r.size == RoadWidths.SERVICE) found.add(r.points.map(::xy))
            // I passaggi corti tra la strada e la corsia sono fatti come lei, se non portano anche da un'altra parte.
            repeat(2) {
                for (l in lanes) for (run in l.runs(0) { !l.quiet[it] }) {
                    if ((run.last - run.first) * STEP_M > LINK_M) continue
                    val piece = l.points.subList(run.first, run.last + 1)
                    if (piece.any { p -> every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M && !(it.of as Lane).quietAt(p) } }) continue
                    if (piece.none { p -> found.at(p).any { it.distance(p) < TOUCH_M } }) continue
                    for (i in run) l.quiet[i] = true
                    found.add(piece)
                }
            }
            return Lanes(tiles, all.filterNot(::unknown) + lanes.flatMap { l -> split(l) { p -> LL(origin.lat + p.y / KY, origin.lon + p.x / kx) } })
        }

        /** Un pezzo di strada dentro il suo riquadro, e se il bordo lo taglia all'inizio e alla fine. */
        private class Piece(val road: DrawnRoad, val points: List<P>, val cutStart: Boolean, val cutEnd: Boolean)

        /** La parte della strada tra gli angoli [low] e [high] del riquadro. */
        private fun inside(road: DrawnRoad, l: List<P>, low: P, high: P): List<Piece> {
            val out = ArrayList<Piece>()
            var now = ArrayList<P>()
            var cut = false
            fun close(end: Boolean) { if (now.size > 1) out.add(Piece(road, now, cut, end)); now = ArrayList() }
            for ((a, b) in l.zipWithNext()) {
                var t0 = 0.0
                var t1 = 1.0
                for ((d, room) in listOf(a.x - b.x to a.x - low.x, b.x - a.x to high.x - a.x, a.y - b.y to a.y - low.y, b.y - a.y to high.y - a.y)) {
                    if (d == 0.0) { if (room < 0) t1 = -1.0 } else if (d < 0) t0 = max(t0, room / d) else t1 = min(t1, room / d)
                }
                if (t0 >= t1) { close(true); continue }
                fun at(t: Double) = P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                if (now.isEmpty()) { cut = t0 > 0 || a !== l.first(); now.add(at(t0)) }
                now.add(at(t1))
                if (t1 < 1) close(true)
            }
            close(false)
            return out
        }

        /** Le stradine intere: i pezzi tagliati dal bordo dei riquadri, riattaccati. */
        private fun whole(pieces: List<Piece>): List<Lane> {
            val open = pieces.filter { it.cutStart || it.cutEnd }.toMutableList()
            val out = pieces.filterNot { it.cutStart || it.cutEnd }.map { Lane(it.road, it.points) }.toMutableList()
            fun near(a: P, b: P) = hypot(a.x - b.x, a.y - b.y) < SEAM_M
            while (open.isNotEmpty()) {
                val first = open.removeAt(open.size - 1)
                var l = first.points
                // Prima si va avanti dalla fine, poi dall'inizio.
                for ((turn, cut) in listOf(first.cutEnd, first.cutStart).withIndex()) {
                    if (turn == 1) l = l.asReversed()
                    var more = cut
                    while (more) {
                        val next = open.firstOrNull { it.road.ramp == first.road.ramp && (it.cutStart && near(it.points.first(), l.last()) || it.cutEnd && near(it.points.last(), l.last())) } ?: break
                        open.remove(next)
                        val ahead = next.cutStart && near(next.points.first(), l.last())
                        l = l + (if (ahead) next.points else next.points.asReversed()).drop(1)
                        more = if (ahead) next.cutEnd else next.cutStart
                    }
                }
                out.add(Lane(first.road, l.asReversed()))
            }
            return out
        }

        /**
         * Se il tratto [from]..[to] fa parte di una stradina che porta altrove: accompagna la strada per un po' e poi se ne va. Una corsia di
         * parcheggio invece finisce lì accanto, oppure torna sulla strada da tutte e due le parti.
         */
        private fun goesOn(l: Lane, from: Int, to: Int, streets: Near, every: Near): Boolean {
            var on = false
            for (i in listOf(from, to)) {
                val p = l.points[i]
                if (streets.at(p).any { it.distance(p) < TOUCH_M }) continue
                val inside = i != 0 && i != l.points.size - 1
                if (inside || every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M }) on = true else return false
            }
            return on
        }

        /** Se in [p] la stradina [l] incontra una strada o un'altra stradina. */
        private fun crossing(l: Lane, p: P, streets: Near, every: Near) =
            streets.at(p).any { it.distance(p) < TOUCH_M } || every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M }

        private fun beside(points: List<P>, i: Int, streets: Near): Boolean {
            val a = points[max(0, i - 1)]; val b = points[min(points.size - 1, i + 1)]
            val l = hypot(b.x - a.x, b.y - a.y)
            if (l < 0.1) return false
            val p = points[i]
            return streets.at(p).any { s -> s.ahead(p) in -STEP_M..s.length + STEP_M && s.aside(p) in CLOSE_M..BESIDE_M && abs((b.x - a.x) * s.ux + (b.y - a.y) * s.uy) / l > PARALLEL }
        }

        /** La stradina divisa dove comincia e dove finisce la corsia di parcheggio. */
        private fun split(l: Lane, back: (P) -> LL): List<DrawnRoad> {
            val out = ArrayList<DrawnRoad>()
            var from = 0
            for (i in 1..l.points.size) if (i == l.points.size || l.quiet[i] != l.quiet[from]) {
                val to = min(i, l.points.size - 1)
                if (to > from) out.add(l.road.quieted(l.part(from, to).map(back), l.quiet[from]))
                from = i
            }
            return out
        }
    }
}
