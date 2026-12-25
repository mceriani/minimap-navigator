package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Le linee delle strade, prima di dar loro una larghezza. Nei dati sono punti uniti da segmenti dritti, al centro di ogni carreggiata. Qui:
 *  - le curve tornano curve, passando per gli stessi punti;
 *  - un anello è a senso unico anche se i dati non lo dicono: ha la larghezza di una carreggiata, non di una strada intera;
 *  - due carreggiate divise restano divise: se larghe come le disegniamo si toccherebbero, si scostano tutte e due di quel poco che serve. La
 *    larghezza non cambia. Vale per tutto il tratto, ponti compresi: qui non si guarda che tipo di strada è, solo dove sono le due linee.
 *  - un'isola vera, con le strade tutte attorno, resta visibile: se le strade larghe la coprirebbero, le fanno posto come sopra.
 * Il viaggio segue la strada su cui sta (vedi [onto]).
 */
class RoadLines private constructor(val roads: List<DrawnRoad>, /** La mezzeria tra due carreggiate divise: lì in mezzo resta sempre terreno. */ val between: List<List<LL>>,
                                    /** Righe fitte dentro alle isole piccole: anche lì resta terreno, dove non c'è una strada. */ val islands: List<List<LL>>,
                                    private val kx: Double, private val moved: Map<Long, List<Step>>) {
    private class P(val x: Double, val y: Double)
    /** Un pezzetto di strada, da [a] a [b] nei dati, e di quanto si sono spostati i suoi due capi. */
    private class Step(val a: P, val b: P, val da: P, val db: P)

    /** La linea del viaggio, spostata come la strada che ha sotto. */
    fun onto(line: TripLine): TripLine = if (moved.isEmpty()) line else line.moved { p, q ->
        val x = p.lon * kx; val y = p.lat * KY
        val dx = q.lon * kx - x; val dy = q.lat * KY - y
        val l = sqrt(dx * dx + dy * dy)
        var best = UNDER_M
        var out: LL? = null
        for (s in moved[key(floor(x / CELL_M).toInt(), floor(y / CELL_M).toInt())].orEmpty()) {
            val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
            val m = sqrt(ex * ex + ey * ey)
            if (m < 0.01 || l > 0.01 && abs(ex * dx + ey * dy) / m / l < 0.8) continue
            val t = (((x - s.a.x) * ex + (y - s.a.y) * ey) / m / m).coerceIn(0.0, 1.0)
            val d = sqrt((x - s.a.x - ex * t).let { it * it } + (y - s.a.y - ey * t).let { it * it })
            if (d < best) { best = d; out = LL((s.da.y + (s.db.y - s.da.y) * t) / KY, (s.da.x + (s.db.x - s.da.x) * t) / kx) }
        }
        out
    }

    /** Un punto delle linee. Quello dove si incontrano più strade è uno solo, così restano attaccate. */
    private class Node(val x: Double, val y: Double) {
        var dx = 0.0; var dy = 0.0
        val near = ArrayList<Node>(2)
        var held = false
        /** Il punto della rotonda dove questa strada si attacca, e la rotonda: può scorrere lungo di lei, non staccarsi. */
        var site = this
        var rail: List<P>? = null
        var sx = 0.0; var sy = 0.0
    }

    /** Una strada a passi corti. [half]: metà della larghezza disegnata. */
    private class Path(val road: DrawnRoad, val nodes: List<Node>, private val plain: Double, val level: Int) {
        /** Dove ci passa il viaggio, che si disegna più largo. */
        val ridden = BooleanArray(nodes.size)
        fun half(i: Int, trip: Double) = if (ridden[i]) max(plain, trip) else plain
        fun along(i: Int): P { val a = nodes[max(0, i - 1)]; val b = nodes[min(nodes.size - 1, i + 1)]; val l = sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)).coerceAtLeast(1e-9); return P((b.x - a.x) / l, (b.y - a.y) / l) }
    }

    companion object {
        private const val KY = 111_320.0
        private const val CELL_M = 32.0
        private const val STEP_M = 4.0
        /** Quanto spazio si lascia vedere tra due carreggiate, in punti dello schermo. */
        const val GAP_DP = 3.0
        /** Di quanto si può scostare al massimo una carreggiata: di più la strada non sarebbe più dov'è. */
        private const val MOST_M = 4.0
        /** Coseno dell'angolo entro cui due strade corrono affiancate: 10 gradi. */
        private const val PARALLEL = 0.985
        /** Coseno oltre cui una linea piega ed è una curva; sotto è un angolo vero. */
        private const val CURVE = 0.64
        /** Quanto può stare lontano il viaggio dalla strada dei dati. */
        private const val UNDER_M = 5.0
        /** Fino a quanto spazio in più si segna che due carreggiate sono divise: oltre, il terreno in mezzo resta da solo. */
        private const val WIDE_M = 8.0
        /** Quanto prima dell'altra può cominciare il ponte di una carreggiata. */
        private const val RISE_M = 40.0
        /** Da che distanza in poi, rispetto a quella che serve, due strade a piani diversi sono una di fianco all'altra. */
        private const val BESIDE = 0.7
        private const val ROUND = 0.9
        private const val RING_MAX_M = 700.0
        /** Il raggio che deve restare visibile di un'isola, in punti dello schermo. */
        private const val ISLAND_DP = 3.5
        /** Il giro più lungo attorno a un'isola: quelle più grandi si vedono da sole. */
        private const val ISLAND_ROUND_M = 240.0
        /** Quanto deve essere grande davvero un'isola, come raggio: sotto è solo il modo in cui i dati uniscono due linee. */
        private const val ISLAND_REAL_M = 1.5
        /** Quanta parte del raggio vero di un'isola deve restare, e fin dove se ne vedono le punte rispetto a quello. */
        private const val ISLAND_PART = 0.7
        private const val ISLAND_SEEN = 2.5
        private const val ROW_M = 0.4
        private const val ROUNDS = 14
        private const val PASSES = 24

        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        private fun level(r: DrawnRoad) = if (r.layer == 0 && r.bridge) 1 else r.layer
        private fun smooth(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

        /** [around] e [reachM]: dove guardare; più in là le strade restano come nei dati. */
        fun of(all: List<DrawnRoad>, around: LL, reachM: Double, zoom: Double, trip: List<LL> = emptyList()): RoadLines {
            val kx = KY * cos(Math.toRadians(Math.round(around.lat * 2) / 2.0))
            val mpd = Geo.metersPerDp(zoom, around.lat)
            val cx = around.lon * kx; val cy = around.lat * KY
            fun near(r: DrawnRoad): Boolean {
                val p = r.points
                return p.maxOf { it.lon * kx } > cx - reachM && p.minOf { it.lon * kx } < cx + reachM && p.maxOf { it.lat * KY } > cy - reachM && p.minOf { it.lat * KY } < cy + reachM
            }
            val (roads, far) = all.partition { it.size >= RoadWidths.STREET && !it.tunnel && near(it) }
            val rings = roads.map { it.half || ring(it, kx) }
            val shaped = roads.mapIndexed { i, r -> if (rings[i] == r.half) r else r.oneWay() }
            val curves = curved(shaped, kx)

            // Le stradine si attaccano alle altre: se la strada si scosta, il loro capo la segue.
            val nodes = HashMap<Long, Node>()
            fun node(x: Double, y: Double): Node = nodes.getOrPut(key(Math.round(x * 4).toInt(), Math.round(y * 4).toInt())) { Node(x, y) }
            val rounds = HashMap<Node, List<P>>()
            fun path(r: DrawnRoad, pts: List<P>): Path {
                val closed = closed(pts)
                val out = ArrayList<Node>()
                for ((i, p) in pts.withIndex()) {
                    if (i > 0) {
                        val a = pts[i - 1]
                        val n = ceil(sqrt((p.x - a.x) * (p.x - a.x) + (p.y - a.y) * (p.y - a.y)) / STEP_M).toInt()
                        for (k in 1 until n) out.add(Node(a.x + (p.x - a.x) * k / n, a.y + (p.y - a.y) * k / n))
                    }
                    val end = i == 0 || i == pts.size - 1
                    val n = node(p.x, p.y)
                    val along = if (end && !closed) rounds[n] else null
                    if (along != null) out.add(Node(p.x, p.y).also { it.site = n; it.rail = along }) else if (out.lastOrNull() !== n) out.add(n)
                }
                out.zipWithNext { a, b -> a.near.add(b); b.near.add(a) }
                return Path(r, out, RoadWidths.drawn(r, zoom) * mpd / 2, level(r))
            }
            for (l in curves) if (closed(l)) for (p in l) rounds[node(p.x, p.y)] = l
            val paths = shaped.mapIndexed { i, r -> path(r, curves[i]) }
            val lanes = far.filter { !it.tunnel && near(it) }.associateWith { r -> path(r, r.points.map { P(it.lon * kx, it.lat * KY) }) }
            val under = HashMap<Long, ArrayList<P>>()
            for (p in DemoRoute.steps(trip, STEP_M)) P(p.first.lon * kx, p.first.lat * KY).let { under.getOrPut(key(floor(it.x / CELL_M).toInt(), floor(it.y / CELL_M).toInt())) { ArrayList() }.add(it) }
            fun onTrip(n: Node): Boolean {
                for (x in floor((n.x - UNDER_M) / CELL_M).toInt()..floor((n.x + UNDER_M) / CELL_M).toInt()) for (y in floor((n.y - UNDER_M) / CELL_M).toInt()..floor((n.y + UNDER_M) / CELL_M).toInt())
                    if (under[key(x, y)].orEmpty().any { (it.x - n.x) * (it.x - n.x) + (it.y - n.y) * (it.y - n.y) < STEP_M * STEP_M / 2 + 0.5 }) return true
                return false
            }
            if (under.isNotEmpty()) for (p in paths) {
                for (i in p.nodes.indices) p.ridden[i] = onTrip(p.nodes[i])
                // Una strada che il viaggio attraversa soltanto non è la sua.
                for (i in p.nodes.indices) if (p.ridden[i] && listOf(i - 1, i + 1).none { p.ridden.getOrElse(it) { false } }) p.ridden[i] = false
            }
            val (between, islands) = divide(paths, RoadWidths.ridden.at(zoom) * mpd / 2, nodes.values + paths.flatMap { it.nodes } + lanes.values.flatMap { it.nodes }, GAP_DP * mpd, ISLAND_DP * mpd)

            val moved = HashMap<Long, ArrayList<Step>>()
            fun points(p: Path, from: List<LL>): List<LL> = if (p.nodes.all { abs(it.dx) + abs(it.dy) < 0.02 } && from.size == p.nodes.size) from else
                p.nodes.filterIndexed { i, _ -> i == 0 || i == p.nodes.size - 1 || needed(p.nodes, i) }.map { LL((it.y + it.dy) / KY, (it.x + it.dx) / kx) }
            for (p in paths) p.nodes.zipWithNext { a, b ->
                val s = Step(P(a.x, a.y), P(b.x, b.y), P(a.dx, a.dy), P(b.dx, b.dy))
                for (x in floor((min(a.x, b.x) - UNDER_M) / CELL_M).toInt()..floor((max(a.x, b.x) + UNDER_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - UNDER_M) / CELL_M).toInt()..floor((max(a.y, b.y) + UNDER_M) / CELL_M).toInt()) moved.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
            return RoadLines(paths.map { it.road.along(points(it, emptyList())) } + far.map { r -> lanes[r]?.let { r.along(points(it, r.points)) } ?: r },
                between.map { l -> l.map { LL(it.y / KY, it.x / kx) } }, islands.map { l -> l.map { LL(it.y / KY, it.x / kx) } }, kx, moved)
        }

        /** Un punto dove la linea piega appena si può togliere. */
        private fun needed(n: List<Node>, i: Int): Boolean {
            val a = n[i - 1]; val b = n[i]; val c = n[i + 1]
            if (b.near.size > 2) return true
            val ux = b.x + b.dx - a.x - a.dx; val uy = b.y + b.dy - a.y - a.dy
            val vx = c.x + c.dx - b.x - b.dx; val vy = c.y + c.dy - b.y - b.dy
            return abs(ux * vy - uy * vx) > 0.004 * sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
        }

        /** Una linea chiusa e tonda: una rotonda, che i dati non segnano a senso unico perché lo è sempre. */
        private fun ring(r: DrawnRoad, kx: Double): Boolean {
            val p = r.points
            if (p.size < 6 || Geo.distance(p.first().lat, p.first().lon, p.last().lat, p.last().lon) > 1) return false
            val long = p.zipWithNext { a, b -> Geo.distance(a.lat, a.lon, b.lat, b.lon) }.sum()
            val area = abs(p.zipWithNext { a, b -> (a.lon * b.lat - b.lon * a.lat) - p[0].lon * (b.lat - a.lat) + p[0].lat * (b.lon - a.lon) }.sum()) / 2 * kx * KY
            return long < RING_MAX_M && 4 * PI * area / (long * long) > ROUND
        }

        /** Ogni strada con le curve tonde. Anche dove una continua nell'altra: nei dati un ponte, o un anello, è diviso in più pezzi. */
        private fun curved(roads: List<DrawnRoad>, kx: Double): List<List<P>> {
            val lines = roads.map { r -> r.points.map { P(it.lon * kx, it.lat * KY) }.let { l -> l.filterIndexed { i, p -> i == 0 || dist(p, l[i - 1]) > 0.3 } } }
            fun at(p: P) = key(Math.round(p.x * 4).toInt(), Math.round(p.y * 4).toInt())
            val ends = HashMap<Long, ArrayList<P>>()
            // I punti accanto a ogni incrocio: chi arriva da una strada cerca chi prosegue dritto.
            for (l in lines) if (l.size > 1) for ((i, p) in l.withIndex()) {
                val k = ends.getOrPut(at(p)) { ArrayList() }
                if (i > 0) k.add(l[i - 1])
                if (i < l.size - 1) k.add(l[i + 1])
            }
            return lines.map { l ->
                if (l.size < 2) return@map l
                fun on(p: P, from: P): P? = ends[at(p)].orEmpty().filter { it !== from && dist(it, from) > 0.3 && dist(it, p) > 0.3 }.maxByOrNull { cosine(from, p, it) }?.takeIf { cosine(from, p, it) > CURVE }
                /** Il punto di controllo accanto a [p], dalla parte di [side]: la direzione è quella media tra chi c'è prima e chi c'è dopo. */
                fun handle(before: P?, p: P, after: P?, towards: Boolean): P {
                    if (before == null || after == null || cosine(before, p, after) < CURVE) return p
                    val a = dist(before, p); val b = dist(p, after)
                    var x = (p.x - before.x) / a * b + (after.x - p.x) / b * a
                    var y = (p.y - before.y) / a * b + (after.y - p.y) / b * a
                    val m = sqrt(x * x + y * y).coerceAtLeast(1e-9)
                    val h = min(if (towards) b else a, 2 * min(a, b)) * 0.36 * (if (towards) 1 else -1)
                    x *= h / m; y *= h / m
                    return P(p.x + x, p.y + y)
                }
                val out = arrayListOf(l[0])
                for (i in 1 until l.size) {
                    val a = l[i - 1]; val b = l[i]
                    val c = handle(l.getOrNull(i - 2) ?: on(a, b), a, b, true)
                    val d = handle(a, b, l.getOrNull(i + 1) ?: on(b, a), false)
                    val n = max(1, ceil(dist(a, b) / STEP_M).toInt())
                    if (c !== a || d !== b) for (k in 1 until n) {
                        val t = k.toDouble() / n; val s = 1 - t
                        out.add(P(s * s * s * a.x + 3 * s * s * t * c.x + 3 * s * t * t * d.x + t * t * t * b.x, s * s * s * a.y + 3 * s * s * t * c.y + 3 * s * t * t * d.y + t * t * t * b.y))
                    }
                    out.add(b)
                }
                out
            }
        }
        private fun closed(l: List<P>) = l.size > 3 && dist(l.first(), l.last()) < 0.3
        private fun dist(a: P, b: P) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
        private fun cosine(a: P, p: P, b: P) = ((p.x - a.x) * (b.x - p.x) + (p.y - a.y) * (b.y - p.y)) / (dist(a, p) * dist(p, b)).coerceAtLeast(1e-9)

        /** Scosta le carreggiate che corrono affiancate, finché tra una e l'altra non c'è [gap]. Restituisce le mezzerie tra quelle divise. */
        private fun divide(paths: List<Path>, trip: Double, all: Collection<Node>, gap: Double, island: Double): Pair<List<List<P>>, List<List<P>>> {
            class Seg(val path: Path, val order: Int, val i: Int, val a: Node, val b: Node) { val half = path.half(i, trip) }
            class Pair2(val n: Node, val path: Path, val seg: Seg, val t: Double, val need: Double, val much: Double, val facing: Boolean, val i: Int)
            val cells = HashMap<Long, ArrayList<Seg>>()
            val reach = paths.maxOfOrNull { p -> p.nodes.indices.maxOf { p.half(it, trip) } }?.let { it * 2 + gap + WIDE_M } ?: return Pair(emptyList(), emptyList())
            val single = paths.filter { it.road.half || it.road.ramp }
            for ((o, p) in single.withIndex()) for (i in 0 until p.nodes.size - 1) {
                val a = p.nodes[i]; val b = p.nodes[i + 1]
                val s = Seg(p, o, i, a, b)
                for (x in floor((min(a.x, b.x) - reach) / CELL_M).toInt()..floor((max(a.x, b.x) + reach) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - reach) / CELL_M).toInt()..floor((max(a.y, b.y) + reach) / CELL_M).toInt()) cells.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
            // Una carreggiata può salire sul ponte qualche metro prima dell'altra: restano affiancate anche lì.
            val levels = HashMap<Node, HashSet<Int>>()
            for (p in single) for (e in listOf(p.nodes.first(), p.nodes.last())) levels.getOrPut(e) { HashSet() }.add(p.level)
            fun continues(p: Path, n: Node, o: Path) = listOf(p.nodes.first(), p.nodes.last(), o.nodes.first(), o.nodes.last()).any { e ->
                abs(e.x - n.x) < RISE_M && abs(e.y - n.y) < RISE_M && levels[e].orEmpty().let { p.level in it && o.level in it }
            }
            val pairs = ArrayList<Pair2>()
            val between = ArrayList<List<Pair2>>()
            for ((order, p) in single.withIndex()) {
                var run = ArrayList<Pair2>()
                fun close() { if (run.size > 1) between.add(run); run = ArrayList() }
                for ((i, n) in p.nodes.withIndex()) {
                    val u = p.along(i)
                    // Da ogni parte conta solo la prima strada che si incontra.
                    val best = arrayOfNulls<Pair2>(2)
                    val far = doubleArrayOf(1e9, 1e9)
                    for (s in cells[key(floor(n.x / CELL_M).toInt(), floor(n.y / CELL_M).toInt())].orEmpty()) {
                        if (s.path === p) continue
                        val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
                        val l = sqrt(ex * ex + ey * ey)
                        if (l < 0.01) continue
                        val c = (ex * u.x + ey * u.y) / l
                        if (abs(c) < PARALLEL) continue
                        // Un poco oltre i capi: dove la linea piega, tra un pezzetto e il seguente c'è uno spicchio che non è davanti a nessuno dei due.
                        val t = (((n.x - s.a.x) * ex + (n.y - s.a.y) * ey) / l / l).let { if (it * l < -1 || it * l > l + 1) null else it } ?: continue
                        val qx = s.a.x + ex * t - n.x; val qy = s.a.y + ey * t - n.y
                        val d = sqrt(qx * qx + qy * qy)
                        val sum = p.half(i, trip) + s.half + gap
                        if (d < 0.5 || d > sum + WIDE_M) continue
                        // Una strada che passa sopra l'altra non le fa posto. Se invece le corre di fianco, sì: anche se una delle due è già sul ponte.
                        if (s.path.level != p.level && d < sum * BESIDE && !continues(p, n, s.path)) continue
                        val side = if (u.x * qy - u.y * qx > 0) 0 else 1
                        // Due sensi opposti sono sempre due carreggiate. Nello stesso verso può essere un ramo che si stacca: finché è quasi tutto dentro
                        // l'altra strada sono ancora una cosa sola.
                        val much = if (c < 0) smooth((d / sum - 0.5) / 0.15) else smooth((d / sum - 0.75) / 0.15)
                        if (d < far[side]) { far[side] = d; best[side] = if (much > 0) Pair2(n, p, s, t, sum, much, c < 0, i) else null }
                    }
                    for (b in best) if (b != null) pairs.add(b)
                    // La mezzeria si segna da una carreggiata sola delle due.
                    val f = best.firstOrNull { it != null && it.facing && it.much > 0.5 }
                    if (f != null && order < f.seg.order) run.add(f) else close()
                }
                close()
            }
            for (q in pairs) if (q.much > 0.5) q.n.held = true
            val islands = islands(paths, trip, island)
            for (l in islands) for ((n, need) in l.around) if (dist(P(n.x, n.y), l.center) < need) n.held = true
            // Una rotonda resta tonda e dov'è: le altre si spostano attorno a lei.
            val still = paths.filter { it.nodes.first() === it.nodes.last() }.flatMapTo(HashSet()) { it.nodes }
            val moving = all.toSet() - still
            val sliding = moving.filter { it.rail != null }
            if (pairs.isNotEmpty() || islands.isNotEmpty()) repeat(ROUNDS) {
                for (q in pairs) {
                    val s = q.seg
                    val ox = s.a.x + (s.b.x - s.a.x) * q.t + s.a.dx + (s.b.dx - s.a.dx) * q.t - q.n.x - q.n.dx
                    val oy = s.a.y + (s.b.y - s.a.y) * q.t + s.a.dy + (s.b.dy - s.a.dy) * q.t - q.n.y - q.n.dy
                    val d = sqrt(ox * ox + oy * oy).coerceAtLeast(0.1)
                    val miss = (q.need - d) * q.much
                    if (miss <= 0) continue
                    // Ognuna delle due fa metà della strada.
                    if (q.n !in still) { q.n.dx -= ox / d * miss / 2; q.n.dy -= oy / d * miss / 2 }
                }
                // Chi si attacca tira indietro: quello che manca ancora si chiede in più al giro dopo.
                for (l in islands) for ((k, side) in l.around.withIndex()) {
                    val (n, need) = side
                    if (l.fixed[k]) continue
                    val ox = n.x + n.dx - l.center.x; val oy = n.y + n.dy - l.center.y
                    val d = sqrt(ox * ox + oy * oy).coerceAtLeast(0.1)
                    if (d < need) l.more[k] += need - d
                    val push = if (d < need || l.more[k] > 0 && d < need + 0.3) l.more[k].coerceAtMost(MOST_M * 3) else 0.0
                    n.dx += ox / d * push / 2; n.dy += oy / d * push / 2
                }
                // Lo spostamento passa piano da un punto all'altro: nessuna gobba, e chi si attacca segue.
                repeat(PASSES) {
                    for (n in moving) {
                        if (n.near.isEmpty()) continue
                        val k = 1.0 / n.near.size
                        var x = 0.0; var y = 0.0
                        for (m in n.near) { x += m.dx; y += m.dy }
                        val fade = if (n.held) 1.0 else 0.985
                        n.sx = (n.dx + x * k) / 2 * fade; n.sy = (n.dy + y * k) / 2 * fade
                    }
                    for (n in moving) if (n.near.isNotEmpty()) { n.dx = n.sx; n.dy = n.sy }
                    for (n in sliding) onRail(n)
                }
                for (n in moving) { val m = sqrt(n.dx * n.dx + n.dy * n.dy); if (m > MOST_M) { n.dx *= MOST_M / m; n.dy *= MOST_M / m } }
            }
            return Pair(between.map { l -> l.map { q ->
                val s = q.seg
                val x = q.n.x + q.n.dx; val y = q.n.y + q.n.dy
                val ox = s.a.x + (s.b.x - s.a.x) * q.t + s.a.dx + (s.b.dx - s.a.dx) * q.t - x
                val oy = s.a.y + (s.b.y - s.a.y) * q.t + s.a.dy + (s.b.dy - s.a.dy) * q.t - y
                // A metà del terreno che si vede, non delle due linee: una delle due può essere più larga.
                val d = sqrt(ox * ox + oy * oy).coerceAtLeast(0.1)
                val k = ((q.path.half(q.i, trip) - s.half) / d + 1) / 2
                P(x + ox * k, y + oy * k)
            } }, islands.flatMap { it.rows(it.room * ISLAND_SEEN) })
        }

        /** Riporta il capo di una strada sulla sua rotonda. */
        private fun onRail(n: Node) {
            val l = n.rail ?: return
            if (n.dx == 0.0 && n.dy == 0.0) return
            val x = n.x + n.dx; val y = n.y + n.dy
            var best = 1e9; var bx = x; var by = y
            for (i in 1 until l.size) {
                val a = l[i - 1]; val b = l[i]
                val ex = b.x - a.x; val ey = b.y - a.y
                val t = (((x - a.x) * ex + (y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                val qx = a.x + ex * t; val qy = a.y + ey * t
                val d = (x - qx) * (x - qx) + (y - qy) * (y - qy)
                if (d < best) { best = d; bx = qx; by = qy }
            }
            n.dx = bx - n.x; n.dy = by - n.y
        }

        /** Un'isola che le strade coprirebbero: il centro, e quanto deve starne lontano ogni punto delle strade attorno. */
        private class Island(val center: P, val room: Double, val around: List<Pair<Node, Double>>, val fixed: BooleanArray) {
            val more = DoubleArray(around.size)

            /** Righe da un lato all'altro, entro [reachM] dal centro: nelle punte più lontane le strade si toccano davvero. */
            fun rows(reachM: Double): List<List<P>> {
                val p = around.map { (n, _) -> P(n.x + n.dx, n.y + n.dy) }
                val out = ArrayList<List<P>>()
                var y = center.y - reachM
                while (y < center.y + reachM) {
                    val w = sqrt(reachM * reachM - (y - center.y) * (y - center.y))
                    val cuts = p.indices.mapNotNull { i -> val a = p[i]; val b = p[(i + 1) % p.size]; if (a.y > y != b.y > y) (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x else null }.sorted()
                    for (k in 0 until cuts.size - 1 step 2) { val a = max(cuts[k], center.x - w); val b = min(cuts[k + 1], center.x + w); if (b > a) out.add(listOf(P(a, y), P(b, y))) }
                    y += ROW_M
                }
                return out
            }
        }

        /** Le isole piccole: si va attorno a ogni spazio chiuso dalle strade girando sempre dalla stessa parte. */
        private fun islands(paths: List<Path>, trip: Double, least: Double): List<Island> {
            class Way(val from: Node, val end: Node, val to: Node, val half: Double, val real: Double, val angle: Double, val fixed: Boolean)
            val ways = HashMap<Node, ArrayList<Way>>()
            for (p in paths) {
                val real = if (p.road.half || p.road.ramp) 2.5 + p.road.size * 1.25 else 3.5 + p.road.size * 2.0
                // Una rotonda resta tonda: si spostano le altre.
                val fixed = p.nodes.first() === p.nodes.last()
                for (i in 0 until p.nodes.size - 1) {
                    val a = p.nodes[i]; val b = p.nodes[i + 1]
                    if (a === b) continue
                    val h = p.half(i, trip)
                    ways.getOrPut(a.site) { ArrayList(2) }.add(Way(a, b, b.site, h, real, atan2(b.y - a.y, b.x - a.x), fixed))
                    ways.getOrPut(b.site) { ArrayList(2) }.add(Way(b, a, a.site, h, real, atan2(a.y - b.y, a.x - b.x), fixed))
                }
            }
            for (l in ways.values) if (l.size > 2) l.sortBy { it.angle }
            val done = HashSet<Way>()
            val out = ArrayList<Island>()
            for ((start, l) in ways) if (l.size > 2) for (first in l) {
                if (first in done) continue
                val nodes = arrayListOf(start); val sides = arrayListOf(first)
                var at = start; var way = first; var long = 0.0
                while (true) {
                    long += sqrt((way.to.x - at.x) * (way.to.x - at.x) + (way.to.y - at.y) * (way.to.y - at.y))
                    if (long > ISLAND_ROUND_M) break
                    val next = ways[way.to]!!
                    val k = next.indexOfFirst { it.to === at }
                    val turn = next[(k + next.size - 1) % next.size]
                    at = way.to; way = turn
                    if (way === first) break
                    nodes.add(at); sides.add(way)
                }
                if (long > ISLAND_ROUND_M) continue
                done.addAll(sides)
                var area = 0.0
                for (i in nodes.indices) { val a = nodes[i]; val b = nodes[(i + 1) % nodes.size]; area += (a.x - start.x) * (b.y - start.y) - (b.x - start.x) * (a.y - start.y) }
                if (area < 20) continue
                /** Quanto terreno resta attorno a un punto, con le strade larghe [wide]; fuori dall'isola niente. */
                var room = least
                fun free(x: Double, y: Double, fixed: Boolean, wide: (Way) -> Double): Double {
                    var least = 1e9
                    var inside = false
                    for (i in nodes.indices) {
                        val a = nodes[i]; val b = nodes[(i + 1) % nodes.size]
                        if (a.y > y != b.y > y && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
                        val ex = b.x - a.x; val ey = b.y - a.y
                        val t = (((x - a.x) * ex + (y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                        val d = sqrt((x - a.x - ex * t).let { it * it } + (y - a.y - ey * t).let { it * it }) - wide(sides[i])
                        // Accanto a chi non si sposta lo spazio deve esserci già.
                        least = min(least, if (fixed && sides[i].fixed && d < room) (d - room) * 10 else d)
                    }
                    return if (inside) least else -1e9
                }
                fun best(fixed: Boolean, wide: (Way) -> Double): Pair<P, Double> {
                    var c = P(0.0, 0.0); var v = -1e9
                    val x0 = nodes.minOf { it.x }; val x1 = nodes.maxOf { it.x }; val y0 = nodes.minOf { it.y }; val y1 = nodes.maxOf { it.y }
                    var step = max(1.0, max(x1 - x0, y1 - y0) / 16)
                    var x = x0
                    while (x <= x1) { var y = y0; while (y <= y1) { val f = free(x, y, fixed, wide); if (f > v) { v = f; c = P(x, y) }; y += step }; x += step }
                    while (step > 0.2) {
                        step /= 2
                        for (i in -2..2) for (j in -2..2) free(c.x + i * step, c.y + j * step, fixed, wide).let { f -> if (f > v) { v = f; c = P(c.x + i * step, c.y + j * step) } }
                    }
                    return c to v
                }
                val real = best(false) { it.real }.second
                if (real < ISLAND_REAL_M) continue
                room = max(least, real * ISLAND_PART)
                if (best(false) { it.half }.second >= room) continue
                val c = best(true) { it.half }.first
                val around = ArrayList<Pair<Node, Double>>(); val fixed = ArrayList<Boolean>()
                for ((i, s) in sides.withIndex()) {
                    around.add(s.from to s.half + room); fixed.add(s.fixed)
                    if (s.end !== sides[(i + 1) % sides.size].from) { around.add(s.end to s.half + room); fixed.add(s.fixed) }
                }
                out.add(Island(c, room, around, fixed.toBooleanArray()))
            }
            return out
        }
    }
}
