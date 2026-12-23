package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * I palazzi attorno a [middle], fino a [reachM] metri, come si disegnano. Sulla mappa le strade sono più larghe del vero e taglierebbero le
 * case che hanno di fianco: qui ogni casa si scosta quanto basta, intera, e solo se tra due strade non ci sta si rimpicciolisce un po'.
 * In centro sono migliaia: finché bastano resta lo stesso oggetto, così chi disegna sa che non li deve rimandare alla mappa.
 */
class Houses private constructor(private val middle: LL, private val reachM: Double, private val zoom: Double, private val tiles: Set<RoadTile>,
                                 private val line: TripLine?, private val minor: Boolean, val shapes: List<Building>) {
    private fun covers(view: RoadPicture.View, now: Set<RoadTile>, line: TripLine?, minor: Boolean) = now == tiles && this.line === line && this.minor == minor &&
        abs(view.zoom - zoom) < ZOOM_STEP && Geo.distance(view.middle.lat, view.middle.lon, middle.lat, middle.lon) + view.reachM < reachM

    /** Le ombre cadono sempre a sud est, come se il sole fosse fermo: girano con la mappa e con i palazzi. */
    val shadows: List<List<LL>> by lazy {
        val kx = cos(Math.toRadians(middle.lat))
        shapes.flatMap { b ->
            val m = min(SHADOW_MAX_M, SHADOW_MIN_M + b.heightM * SHADOW_SLOPE) / KY
            b.shadow(m * 0.6 / kx, -m * 0.8, kx)
        }
    }

    private class P(val x: Double, val y: Double)
    /** Un pezzo di strada, con metà della larghezza che occupa disegnato, bordo compreso. */
    private class Wall(val a: P, val b: P, val half: Double)

    /** Le strade divise in zone, per trovare subito quelle vicine a un punto. */
    private class Walls {
        private val cells = HashMap<Long, ArrayList<Wall>>()
        private fun key(i: Int, j: Int) = i * 1_000_003L + j
        private fun cell(v: Double) = floor(v / CELL_M).toInt()

        fun add(w: Wall) {
            for (i in cell(min(w.a.x, w.b.x) - w.half)..cell(max(w.a.x, w.b.x) + w.half)) for (j in cell(min(w.a.y, w.b.y) - w.half)..cell(max(w.a.y, w.b.y) + w.half))
                cells.getOrPut(key(i, j)) { ArrayList(4) }.add(w)
        }

        fun around(x0: Double, y0: Double, x1: Double, y1: Double): Set<Wall> {
            var out: LinkedHashSet<Wall>? = null
            for (i in cell(x0)..cell(x1)) for (j in cell(y0)..cell(y1)) cells[key(i, j)]?.let { (out ?: LinkedHashSet<Wall>().also { o -> out = o }).addAll(it) }
            return out ?: emptySet()
        }
    }

    companion object {
        private const val KY = 111_320.0
        private const val ZOOM_STEP = 0.15
        /** Quanto terreno in più coprono, in parti del raggio della vista: di più vuol dire rifarli meno spesso, ma più grandi. */
        private const val SPARE = 0.6
        private const val CELL_M = 25.0
        /** Quanto è lunga l'ombra di un palazzo, in metri. Una corta ce l'hanno anche le case basse, se no in paese non si noterebbe niente. */
        private const val SHADOW_MIN_M = 4.5
        private const val SHADOW_SLOPE = 0.3
        private const val SHADOW_MAX_M = 20.0
        private const val GAP_DP = 1.5
        /** Più in là di così una casa non si scosta: sembrerebbe in un altro posto. */
        private const val MOVE_MAX_M = 10.0
        private const val SMALLEST = 0.5
        private const val TRIES = 12
        /** Quanto può restare sotto il bordo della strada senza che si noti. */
        private const val SPILL_M = 0.4
        /** Una strada che entra davvero nella casa di più di così ci passa sotto o ci finisce dentro: non la sposta. */
        private const val THROUGH_M = 1.0
        val NONE = Houses(LL(0.0, 0.0), 0.0, 0.0, emptySet(), null, false, emptyList())

        fun of(view: RoadPicture.View, tiles: Set<RoadTile>, roads: List<DrawnRoad>, line: TripLine?, minor: Boolean, before: Houses?): Houses {
            if (before?.covers(view, tiles, line, minor) == true) return before
            val reachM = view.reachM + view.radiusM * SPARE
            val middle = view.middle
            val kx = KY * cos(Math.toRadians(middle.lat))
            fun xy(p: LL) = P((p.lon - middle.lon) * kx, (p.lat - middle.lat) * KY)
            val mpd = Geo.metersPerDp(view.zoom, middle.lat)
            val edge = (RoadWidths.edge(view.zoom) / 2) * mpd
            // Il contorno che tiene insieme i palazzi li allarga un po', e tra la casa e la strada resta un filo di terreno.
            val body = (MapStyle.bodyWidth(view.zoom) / 2 + GAP_DP) * mpd
            val walls = Walls()
            fun add(points: List<LL>, half: Double) {
                val p = points.map(::xy)
                for (i in 1 until p.size) if (min(abs(p[i].x), abs(p[i - 1].x)) < reachM + 100 && min(abs(p[i].y), abs(p[i - 1].y)) < reachM + 100) walls.add(Wall(p[i - 1], p[i], half + body))
            }
            for (r in roads) if (!r.tunnel && (minor || !r.private)) add(r.points, RoadWidths.drawn(r, view.zoom) * mpd / 2 + if (r.size == RoadWidths.SERVICE) edge * RoadWidths.SERVICE_EDGE else edge)
            // La strada del viaggio è più larga di una via.
            if (line != null) near(line, middle, reachM).forEach { add(it, RoadWidths.ridden.at(view.zoom) * mpd / 2 + edge) }
            val (entire, cut) = tiles.flatMap { it.buildings }.filter { Geo.distance(it.rings[0][0].lat, it.rings[0][0].lon, middle.lat, middle.lon) < reachM + 80 }.partition { it.whole }
            // Una casa tagliata dal margine di un riquadro di solito c'è intera in quello accanto: vale quella, che si può spostare.
            val shapes = cut.filter { piece -> entire.none { holds(it, piece) } } + entire.map { b ->
                val move = clear(b.rings[0].map(::xy), walls) ?: return@map b
                Building(b.rings.map { r -> r.map { q -> xy(q).let(move).let { LL(middle.lat + it.y / KY, middle.lon + it.x / kx) } } }, b.heightM)
            }
            return Houses(middle, reachM, view.zoom, tiles, line, minor, shapes)
        }

        /** true se [piece] è un pezzo della casa [b]. */
        private fun holds(b: Building, piece: Building): Boolean {
            val o = b.rings[0][0]
            if (abs(piece.rings[0][0].lat - o.lat) * KY > 300 || abs(piece.rings[0][0].lon - o.lon) * KY > 300) return false
            val kx = KY * cos(Math.toRadians(o.lat))
            val ring = b.rings[0].map { P((it.lon - o.lon) * kx, (it.lat - o.lat) * KY) }
            return piece.rings[0].all { q -> P((q.lon - o.lon) * kx, (q.lat - o.lat) * KY).let { p -> inside(p, ring) || ring.indices.any { i -> val n = nearest(p, Wall(ring[i], ring[(i + 1) % ring.size], 0.0)); hypot(n.x - p.x, n.y - p.y) < 0.6 } } }
        }

        /** I pezzi di [line] entro [reachM] metri da [middle]. */
        private fun near(line: TripLine, middle: LL, reachM: Double): List<List<LL>> {
            val out = ArrayList<List<LL>>()
            var part = ArrayList<LL>()
            for (i in 0..(line.length / LINE_STEP_M).toInt() + 1) {
                val p = line.at(min(line.length, i * LINE_STEP_M))
                if (Geo.distance(p.lat, p.lon, middle.lat, middle.lon) < reachM + 80) part.add(p)
                else if (part.isNotEmpty()) { out.add(part); part = ArrayList() }
            }
            if (part.isNotEmpty()) out.add(part)
            return out
        }
        private const val LINE_STEP_M = 8.0

        /** Come va spostata la casa di contorno [ring] perché nessuna strada la tagli; null se sta bene dov'è, o se non c'è modo. */
        private fun clear(ring: List<P>, all: Walls): ((P) -> P)? {
            val x0 = ring.minOf { it.x }; val x1 = ring.maxOf { it.x }
            val y0 = ring.minOf { it.y }; val y1 = ring.maxOf { it.y }
            val touching = all.around(x0, y0, x1, y1)
            if (touching.isEmpty()) return null
            val points = dense(ring)
            if (touching.none { w -> points.any { depth(it, w) > SPILL_M } }) return null
            val walls = all.around(x0 - MOVE_MAX_M, y0 - MOVE_MAX_M, x1 + MOVE_MAX_M, y1 + MOVE_MAX_M).filter { !enters(it, ring) }
            if (walls.isEmpty()) return null
            val c = P((x0 + x1) / 2, (y0 + y1) / 2)
            var k = 1.0
            while (k >= SMALLEST) {
                val small = if (k == 1.0) points else points.map { P(c.x + (it.x - c.x) * k, c.y + (it.y - c.y) * k) }
                val d = push(small, c, walls)
                if (d != null) return { p -> P(c.x + (p.x - c.x) * k + d.x, c.y + (p.y - c.y) * k + d.y) }
                k -= 0.05
            }
            return null
        }

        /** Di quanto spostare [points] per uscire da tutte le strade; null se non basta [MOVE_MAX_M]. */
        private fun push(points: List<P>, c: P, walls: List<Wall>): P? {
            var dx = 0.0
            var dy = 0.0
            repeat(TRIES) {
                var worst = SPILL_M
                var by: P? = null
                for (w in walls) for (p in points) {
                    val q = P(p.x + dx, p.y + dy)
                    val o = nearest(q, w)
                    val d = hypot(q.x - o.x, q.y - o.y)
                    if (d >= w.half - worst || d < 0.01) continue
                    worst = w.half - d
                    by = P((q.x - o.x) / d * worst, (q.y - o.y) / d * worst)
                }
                val b = by ?: return P(dx, dy)
                dx += b.x
                dy += b.y
                if (hypot(dx, dy) > MOVE_MAX_M) return null
            }
            return null
        }

        private fun nearest(p: P, w: Wall): P {
            val x = w.b.x - w.a.x
            val y = w.b.y - w.a.y
            val l = x * x + y * y
            val t = if (l == 0.0) 0.0 else (((p.x - w.a.x) * x + (p.y - w.a.y) * y) / l).coerceIn(0.0, 1.0)
            return P(w.a.x + x * t, w.a.y + y * t)
        }

        private fun depth(p: P, w: Wall): Double = nearest(p, w).let { w.half - hypot(p.x - it.x, p.y - it.y) }

        /** true se la strada [w] entra davvero nella casa: un portico, o una stradina che arriva a un box. */
        private fun enters(w: Wall, ring: List<P>): Boolean = dense(listOf(w.a, w.b)).any { inside(it, ring) && dense(ring).none { r -> hypot(r.x - it.x, r.y - it.y) < THROUGH_M } }

        private fun inside(p: P, ring: List<P>): Boolean {
            var odd = false
            for (i in ring.indices) {
                val a = ring[i]
                val b = ring[(i + 1) % ring.size]
                if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) odd = !odd
            }
            return odd
        }

        /** Gli stessi punti, e altri in mezzo ai muri lunghi. */
        private fun dense(ring: List<P>): List<P> {
            val out = ArrayList<P>(ring.size * 2)
            for (i in ring.indices) {
                out.add(ring[i])
                val b = ring.getOrNull(i + 1) ?: break
                val n = (hypot(b.x - ring[i].x, b.y - ring[i].y) / 4).toInt()
                for (j in 1..n) (j / (n + 1.0)).let { t -> out.add(P(ring[i].x + (b.x - ring[i].x) * t, ring[i].y + (b.y - ring[i].y) * t)) }
            }
            return out
        }
    }
}
