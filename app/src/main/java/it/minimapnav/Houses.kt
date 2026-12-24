package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * I palazzi attorno a [middle], fino a [reachM] metri, come si disegnano. Sulla mappa le strade sono più larghe del vero e taglierebbero le
 * case che hanno di fianco: qui ogni casa si scosta quanto basta, intera, e solo se tra due strade non ci sta si rimpicciolisce un po'.
 * Dove mettere una casa si decide una volta sola, per tutti gli ingrandimenti: scelto da capo a ogni passo dello zoom, da un passo all'altro
 * salterebbe dall'altra parte. Avvicinandosi le strade si stringono, e la casa torna piano verso il suo posto.
 * In centro sono migliaia: finché bastano resta lo stesso oggetto, così chi disegna sa che non li deve rimandare alla mappa.
 */
class Houses private constructor(private val middle: LL, private val reachM: Double, private val zoom: Double, private val ground: Ground, val shapes: List<Building>) {
    private fun covers(view: RoadPicture.View) = abs(view.zoom - zoom) < ZOOM_STEP && Geo.distance(view.middle.lat, view.middle.lon, middle.lat, middle.lon) + view.reachM < reachM

    /** Le ombre cadono sempre a sud est, come se il sole fosse fermo: girano con la mappa e con i palazzi. */
    val shadows: List<List<LL>> by lazy {
        val kx = cos(Math.toRadians(middle.lat))
        shapes.flatMap { b ->
            val m = min(SHADOW_MAX_M, SHADOW_MIN_M + b.heightM * SHADOW_SLOPE) / KY
            b.shadow(m * 0.6 / kx, -m * 0.8, kx)
        }
    }

    private class P(val x: Double, val y: Double)
    /** Un pezzo di strada, con metà della larghezza che occupa disegnato, bordo compreso: a [FAR_ZOOM] e a [NEAR_ZOOM]. */
    private class Wall(val a: P, val b: P, val half: Double, val near: Double)

    /** Dove va una casa a [FAR_ZOOM]: di quanto si sposta e quanto resta grande. A [NEAR_ZOOM] ne basta la parte [least]. */
    private class Fit(val center: P, val move: P, val scale: Double, val least: Double)

    /** Le strade e le case di questi riquadri, e dove si è deciso di mettere ognuna. */
    private class Ground(val tiles: Set<RoadTile>, val line: TripLine?, val minor: Boolean, val walls: Walls, val houses: List<Building>, val cut: Set<Building>) {
        val fits = HashMap<Building, Fit?>()
    }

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
        /** Come quello di kotlin.math, che però è molto più lento e serve per numeri enormi. */
        private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)
        private const val ZOOM_STEP = 0.15
        /** Quanto terreno in più coprono, in parti del raggio della vista: di più vuol dire rifarli meno spesso, ma più grandi. */
        private const val SPARE = 0.6
        private const val CELL_M = 25.0
        /** Quanto è lunga l'ombra di un palazzo, in metri. Una corta ce l'hanno anche le case basse, se no in paese non si noterebbe niente. */
        private const val SHADOW_MIN_M = 4.5
        private const val SHADOW_SLOPE = 0.3
        private const val SHADOW_MAX_M = 20.0
        private const val GAP_DP = 1.5
        /** Qui le strade coprono più terreno che mai. Più da vicino, fino a [NEAR_ZOOM], sempre meno. */
        private const val FAR_ZOOM = 16.0
        private const val NEAR_ZOOM = 17.0
        /** Più in là di così una casa non si scosta: sembrerebbe in un altro posto. */
        private const val MOVE_MAX_M = 10.0
        /** Più piccola di così sembrerebbe un'altra casa: piuttosto la strada ne copre un filo. */
        private const val SMALLEST = 0.85
        private const val TRIES = 12
        /** Quanto può restare sotto il bordo della strada senza che si noti. */
        private const val SPILL_M = 0.4
        /** Una strada che entra davvero nella casa di più di così ci passa sotto o ci finisce dentro: non la sposta. */
        private const val THROUGH_M = 1.0
        val NONE = Houses(LL(0.0, 0.0), 0.0, 0.0, Ground(emptySet(), null, false, Walls(), emptyList(), emptySet()), emptyList())

        fun of(view: RoadPicture.View, tiles: Set<RoadTile>, roads: List<DrawnRoad>, line: TripLine?, minor: Boolean, before: Houses?): Houses {
            val known = before?.ground?.takeIf { it.tiles == tiles && it.line === line && it.minor == minor }
            if (known != null && before.covers(view)) return before
            val reachM = view.reachM + view.radiusM * SPARE
            val middle = view.middle
            val kx = KY * cos(Math.toRadians(Math.round(middle.lat * 2) / 2.0))
            fun xy(p: LL) = P(p.lon * kx, p.lat * KY)
            fun near(p: LL, more: Double) = Geo.distance(p.lat, p.lon, middle.lat, middle.lon) < reachM + more
            val ground = known ?: ground(tiles, roads, line, minor, middle.lat, ::xy)
            val close = ((view.drawnAt - FAR_ZOOM) / (NEAR_ZOOM - FAR_ZOOM)).coerceIn(0.0, 1.0)
            val shapes = ground.houses.filter { near(it.rings[0][0], 80.0) }.map { b ->
                val fit = (if (b in ground.cut) null else ground.fits.getOrPut(b) { fit(b.rings[0].map(::xy), ground.walls) }) ?: return@map b
                val part = 1 + (fit.least - 1) * close
                val k = 1 + (fit.scale - 1) * part
                Building(b.rings.map { r ->
                    r.map { q -> xy(q).let { LL((fit.center.y + (it.y - fit.center.y) * k + fit.move.y * part) / KY, (fit.center.x + (it.x - fit.center.x) * k + fit.move.x * part) / kx) } }
                }, b.heightM)
            }
            return Houses(middle, reachM, view.zoom, ground, shapes)
        }

        private fun ground(tiles: Set<RoadTile>, roads: List<DrawnRoad>, line: TripLine?, minor: Boolean, lat: Double, xy: (LL) -> P): Ground {
            val walls = Walls()
            /** Metà di quello che una strada occupa, con [dp] la sua larghezza e [edges] quanta parte ha del bordo delle altre. */
            fun half(zoom: Double, dp: Double, edges: Double): Double {
                // Il contorno che tiene insieme i palazzi li allarga un po', e tra la casa e la strada resta un filo di terreno.
                return (dp / 2 + RoadWidths.edge(zoom) / 2 * edges + MapStyle.bodyWidth(zoom) / 2 + GAP_DP) * Geo.metersPerDp(zoom, lat)
            }
            fun add(points: List<LL>, edges: Double, dp: (Double) -> Double) {
                val far = half(FAR_ZOOM, dp(FAR_ZOOM), edges)
                val near = half(NEAR_ZOOM, dp(NEAR_ZOOM), edges)
                points.map(xy).zipWithNext { a, b -> walls.add(Wall(a, b, far, near)) }
            }
            for (r in roads) if (!r.tunnel && (minor || !r.private)) add(r.points, if (r.size == RoadWidths.SERVICE) RoadWidths.SERVICE_EDGE else 1.0) { RoadWidths.drawn(r, it) }
            // La strada del viaggio è più larga di una via.
            if (line != null) parts(line) { p -> tiles.any { t -> t.square.let { it == null || p in it } } }
                .forEach { add(it, 1.0) { z -> RoadWidths.ridden.at(z) } }
            val (entire, cut) = tiles.flatMap { it.buildings }.partition { it.whole }
            // Una casa tagliata dal margine di un riquadro di solito c'è intera in quello accanto: vale quella, che si può spostare.
            val pieces = cut.filter { piece -> entire.none { holds(it, piece) } }
            return Ground(tiles, line, minor, walls, pieces + entire, pieces.toSet())
        }

        /** true se [piece] è un pezzo della casa [b]. */
        private fun holds(b: Building, piece: Building): Boolean {
            val o = b.rings[0][0]
            if (abs(piece.rings[0][0].lat - o.lat) * KY > 300 || abs(piece.rings[0][0].lon - o.lon) * KY > 300) return false
            val kx = KY * cos(Math.toRadians(o.lat))
            val ring = b.rings[0].map { P((it.lon - o.lon) * kx, (it.lat - o.lat) * KY) }
            return piece.rings[0].all { q -> P((q.lon - o.lon) * kx, (q.lat - o.lat) * KY).let { p -> inside(p, ring) || ring.indices.any { i -> val n = nearest(p, Wall(ring[i], ring[(i + 1) % ring.size], 0.0, 0.0)); hypot(n.x - p.x, n.y - p.y) < 0.6 } } }
        }

        /** I pezzi di [line] dove [here] dice sì. */
        private fun parts(line: TripLine, here: (LL) -> Boolean): List<List<LL>> {
            val out = ArrayList<List<LL>>()
            var part = ArrayList<LL>()
            for (i in 0..(line.length / LINE_STEP_M).toInt() + 1) {
                val p = line.at(min(line.length, i * LINE_STEP_M))
                if (here(p)) part.add(p) else if (part.isNotEmpty()) { out.add(part); part = ArrayList() }
            }
            if (part.isNotEmpty()) out.add(part)
            return out
        }
        private const val LINE_STEP_M = 8.0

        /** Come va spostata la casa di contorno [ring] perché nessuna strada la tagli; null se sta bene dov'è. */
        private fun fit(ring: List<P>, all: Walls): Fit? {
            val x0 = ring.minOf { it.x }; val x1 = ring.maxOf { it.x }
            val y0 = ring.minOf { it.y }; val y1 = ring.maxOf { it.y }
            val touching = all.around(x0, y0, x1, y1)
            if (touching.isEmpty()) return null
            val points = dense(ring)
            if (touching.none { w -> points.any { depth(it, w, w.half) > SPILL_M } }) return null
            val walls = all.around(x0 - MOVE_MAX_M, y0 - MOVE_MAX_M, x1 + MOVE_MAX_M, y1 + MOVE_MAX_M).filter { !enters(it, ring) }
            if (walls.isEmpty()) return null
            val c = P((x0 + x1) / 2, (y0 + y1) / 2)
            fun placed(k: Double, x: Double, y: Double) = points.map { P(c.x + (it.x - c.x) * k + x, c.y + (it.y - c.y) * k + y) }
            // Se non ci sta nemmeno più piccola vale il posto dove la strada ne copre meno.
            var best = P(0.0, 0.0)
            var scale = 1.0
            var least = Double.MAX_VALUE
            var k = 1.0
            while (k > SMALLEST - 0.01) {
                val (move, left) = push(placed(k, 0.0, 0.0), walls)
                if (left < least - 0.1) { least = left; best = move; scale = k }
                if (left <= SPILL_M) break
                k -= 0.05
            }
            fun left(part: Double) = placed(1 + (scale - 1) * part, best.x * part, best.y * part).let { l -> walls.maxOf { w -> l.maxOf { depth(it, w, w.near) } } }
            val enough = max(SPILL_M, left(1.0))
            return Fit(c, best, scale, (0..9).map { it / 10.0 }.firstOrNull { left(it) <= enough } ?: 1.0)
        }

        /** Di quanto spostare [points], al massimo di [MOVE_MAX_M], per uscire dalle strade, e quanto ne resta sotto. */
        private fun push(points: List<P>, walls: List<Wall>): Pair<P, Double> {
            var dx = 0.0
            var dy = 0.0
            var best = P(0.0, 0.0)
            var least = Double.MAX_VALUE
            for (n in 0..TRIES) {
                var worst = 0.0
                var by = P(0.0, 0.0)
                for (w in walls) for (p in points) {
                    val q = P(p.x + dx, p.y + dy)
                    val o = nearest(q, w)
                    val d = hypot(q.x - o.x, q.y - o.y)
                    if (d >= w.half - worst || d < 0.01) continue
                    worst = w.half - d
                    by = P((q.x - o.x) / d * worst, (q.y - o.y) / d * worst)
                }
                if (worst < least) { least = worst; best = P(dx, dy) }
                if (worst <= SPILL_M) break
                dx += by.x
                dy += by.y
                // Oltre non si va: resta il posto migliore entro quella distanza.
                hypot(dx, dy).let { if (it > MOVE_MAX_M) { dx *= MOVE_MAX_M / it; dy *= MOVE_MAX_M / it } }
            }
            return best to least
        }

        private fun nearest(p: P, w: Wall): P {
            val x = w.b.x - w.a.x
            val y = w.b.y - w.a.y
            val l = x * x + y * y
            val t = if (l == 0.0) 0.0 else (((p.x - w.a.x) * x + (p.y - w.a.y) * y) / l).coerceIn(0.0, 1.0)
            return P(w.a.x + x * t, w.a.y + y * t)
        }

        private fun depth(p: P, w: Wall, half: Double): Double = nearest(p, w).let { half - hypot(p.x - it.x, p.y - it.y) }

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
