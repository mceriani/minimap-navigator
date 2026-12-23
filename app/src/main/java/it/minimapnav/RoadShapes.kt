package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Le forme che completano le strade sulla mappa. Lo stile sa solo disegnare linee larghe, e dove le strade si uniscono, girano o cambiano
 * larghezza resterebbero puntini scuri, spigoli e rotonde piene. Qui si calcolano i pezzi che mancano, come nelle immagini approvate:
 *  - [Shapes.rings] e [Shapes.islands]: le rotonde piccole ridisegnate tonde, con il centro sempre visibile;
 *  - [Shapes.joints]: imbocchi, curve e restringimenti morbidi;
 *  - [Shapes.crumbs]: gli avanzi di bordo tra due strade che si toccano, da riempire;
 *  - [Shapes.rails]: il bordo dei ponti, solo dove divide davvero il ponte da quello che c'è sotto.
 * Dipendono dallo zoom, perché le larghezze sono in punti di schermo. Si calcola fuori dal thread che disegna.
 */
class RoadShapes(lat: Double) {
    /** Un poligono o una linea da mandare alla mappa. */
    class Shape(val points: List<LL>, val size: Int, val tint: Double = 0.0, val wide: Double = 0.0, val green: Boolean = false)

    class Shapes(val rings: List<Shape>, val islands: List<Shape>, val joints: List<Shape>, val crumbs: List<Shape>, val rails: List<List<LL>>,
                 /** I passaggi corti sotto le case. */
                 val passages: List<List<LL>>)

    /** Un pezzo di strada percorsa, tutto della stessa grandezza. */
    class Ridden(val points: List<LL>, val size: Int)

    // Il terreno in metri. La scala est-ovest cambia solo ogni mezzo grado: così la griglia dei puntini resta ferma mentre ci si muove.
    private val kx = KY * cos(Math.toRadians(Math.round(lat * 2) / 2.0))
    private fun toXY(p: LL) = P(p.lon * kx, p.lat * KY)
    private fun toLL(p: P) = LL(p.y / KY, p.x / kx)

    /** Da lontano bastano meno punti: questi sono i metri di un punto dello schermo, poco meno. */
    private var finest = 0.0

    private class P(val x: Double, val y: Double)
    private fun dist(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)
    private fun toward(a: P, b: P): P { val l = dist(a, b).let { if (it == 0.0) 1.0 else it }; return P((b.x - a.x) / l, (b.y - a.y) / l) }
    private fun mix(a: P, b: P, t: Double) = P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    /** Una strada in metri, con metà della sua larghezza a questo zoom. */
    private class Line(val points: List<P>, val size: Int, val half: Double, val oneWay: Boolean, val tunnel: Boolean = false, val ridden: Boolean = false,
                       val bridge: Boolean = false)
    private class Seg(val a: P, val b: P, val size: Int, val half: Double)
    /** Un anello: centro, raggio della mezzeria, metà larghezza della strada. */
    private class Circle(val x: Double, val y: Double, val r: Double, val half: Double = 0.0) {
        fun from(p: P) = hypot(p.x - x, p.y - y)
    }

    /**
     * Tutte le forme entro [reachM] metri da [center] (i puntini entro [crumbsM]). [route] è la linea del viaggio lì attorno e [ridden] la
     * stessa divisa per grandezza di strada; [seen] dice se una stradina si disegna.
     */
    fun build(roads: List<DrawnRoad>, greens: List<Green>, center: LL, zoom: Double, reachM: Double, crumbsM: Double, route: List<LL>,
              ridden: List<Ridden>, seen: (DrawnRoad) -> Boolean = { true }): Shapes {
        val c = toXY(center)
        val mpd = Geo.metersPerDp(zoom, center.lat)
        finest = mpd * 0.7
        val lines = ArrayList<Line>()
        val passages = ArrayList<List<LL>>()
        for (r in roads) {
            if (r.size == RoadWidths.SERVICE && !seen(r)) continue
            val pts = r.points.map(::toXY)
            if (pts.maxOf { it.x } < c.x - reachM || pts.minOf { it.x } > c.x + reachM || pts.maxOf { it.y } < c.y - reachM || pts.minOf { it.y } > c.y + reachM) continue
            val big = r.size > RoadWidths.STREET
            val factor = when {
                r.ramp -> if (big) RoadWidths.half(zoom) else RoadWidths.RAMP
                big && r.half -> RoadWidths.half(zoom)
                else -> 1.0
            }
            val half = RoadWidths.of(r.size).at(zoom) * factor * mpd / 2
            // Un passaggio corto sotto le case si disegna come il resto della stradina, se no resterebbe spezzata in due.
            val short = r.tunnel && r.size == RoadWidths.SERVICE && pts.zipWithNext { a, b -> dist(a, b) }.sum() < PASSAGE_MAX_M && !under(pts, roads)
            if (short) passages.add(r.points)
            lines.add(Line(pts, r.size, half, r.half, r.tunnel && !short, bridge = r.bridge))
        }
        val riddenHalf = RoadWidths.ridden.at(zoom) * mpd / 2
        val ours = ridden.map { Line(it.points.map(::toXY), it.size, riddenHalf, oneWay = false, ridden = true) }
        val track = route.map(::toXY)
        val open = lines.filter { !it.tunnel }
        val drawn = open.filter { it.size >= RoadWidths.STREET }
        val (rings, islands, circles) = rings(drawn, greens, zoom, mpd, track)
        val joints = joints(drawn, ours, zoom, mpd, circles, track)
        return Shapes(rings, islands, joints, crumbs(open + ours, c, zoom, mpd, crumbsM), rails(drawn, ours, joints, zoom, mpd), passages)
    }

    /** true se la stradina [p] passa sotto una strada: quella è una galleria vera, e resta sbiadita. */
    private fun under(p: List<P>, roads: List<DrawnRoad>): Boolean = roads.any { r ->
        r.size >= RoadWidths.STREET && !r.tunnel && r.points.map(::toXY).zipWithNext().any { (a, b) ->
            p.zipWithNext().any { (c, d) ->
                fun side(o: P, u: P, v: P) = (u.x - o.x) * (v.y - o.y) - (u.y - o.y) * (v.x - o.x)
                side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0
            }
        }
    }

    // --- Ponti ---

    /**
     * Il bordo dei ponti si disegna sopra le altre strade, per far capire che il ponte passa sopra. Ma dove accanto corre l'altra carreggiata,
     * o una rampa si unisce, resterebbe un trattino scuro in mezzo all'asfalto: lì non si mette. Una strada che attraversa sotto non conta.
     * Negli svincoli fitti, tra una strada e l'altra, ne avanzano pezzetti che non dicono più niente: si scartano. Un ponticello corto ma
     * libero su tutto il lato tiene il suo bordo.
     */
    private fun rails(lines: List<Line>, ours: List<Line>, joints: List<Shape>, zoom: Double, mpd: Double): List<List<LL>> {
        val out = ArrayList<List<LL>>()
        val scraps = ArrayList<List<LL>>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val widest = RoadWidths.fast.at(zoom) * mpd
        val areas by lazy { joints.map { j -> j.points.map(::toXY) } }
        for (l in lines) if (l.bridge) {
            val x0 = l.points.minOf { it.x } - widest; val x1 = l.points.maxOf { it.x } + widest
            val y0 = l.points.minOf { it.y } - widest; val y1 = l.points.maxOf { it.y } + widest
            fun meets(p: List<P>) = p.minOf { it.x } < x1 && p.maxOf { it.x } > x0 && p.minOf { it.y } < y1 && p.maxOf { it.y } > y0
            /** Le altre strade qui attorno, e se si incontrano davvero con il ponte. */
            val others = lines.filter { it !== l && meets(it.points) }.map { o -> o to (o.points.any { away(it, l.points) < TOUCH_M } || l.points.any { away(it, o.points) < TOUCH_M }) }
            // La strada del viaggio, disegnata sopra a tutte, nasconde il bordo che attraversa: quello che avanza può essere un pezzetto.
            val above = ours.filter { meets(it.points) }
            val near = areas.filter(::meets)
            val (pts, _) = steps(l.points, max(1.5, finest))
            for (side in intArrayOf(1, -1)) {
                var rail = ArrayList<LL>()
                fun close() {
                    val scrap = rail.size < pts.size && DemoRoute.length(rail) < SCRAP_DP * mpd
                    if (rail.size > 1) (if (scrap) scraps else out).add(rail)
                    rail = ArrayList()
                }
                for (i in pts.indices) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    fun beside(m: Double) = P(pts[i].x - d.y * m * side, pts[i].y + d.x * m * side)
                    val p = beside(l.half + edge * 0.6)
                    val covered = near.any { inside(p, it) } || others.any { (o, joined) ->
                        (1 until o.points.size).any { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            away(p, a, b) < o.half && (joined || alike(toward(a, b), d))
                        }
                    } || above.any { o ->
                        (1 until o.points.size).any { k -> away(p, o.points[k - 1], o.points[k]) < o.half && !alike(toward(o.points[k - 1], o.points[k]), d) }
                    }
                    if (covered) close() else rail.add(toLL(beside(l.half)))
                }
                close()
            }
        }
        // Un ponte può essere diviso in più tratti: il pezzetto che continua un bordo lungo ne fa parte.
        val ends = out.flatMap { listOf(it.first(), it.last()) }
        return out + scraps.filter { r -> ends.any { e -> listOf(r.first(), r.last()).any { Geo.distance(it.lat, it.lon, e.lat, e.lon) < TOUCH_M } } }
    }

    /** Due direzioni quasi parallele, anche in versi opposti. */
    private fun alike(u: P, v: P) = abs(u.x * v.x + u.y * v.y) > 0.85

    private fun away(p: P, a: P, b: P): Double {
        val ex = b.x - a.x; val ey = b.y - a.y
        val len2 = (ex * ex + ey * ey).let { if (it == 0.0) 1.0 else it }
        return dist(p, mix(a, b, (((p.x - a.x) * ex + (p.y - a.y) * ey) / len2).coerceIn(0.0, 1.0)))
    }

    private fun away(p: P, line: List<P>): Double = (1 until line.size).minOf { away(p, line[it - 1], line[it]) }

    private fun inside(p: P, area: List<P>): Boolean {
        var odd = false
        var j = area.size - 1
        for (i in area.indices) {
            val a = area[i]; val b = area[j]
            if (a.y > p.y != b.y > p.y && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) odd = !odd
            j = i
        }
        return odd
    }

    // --- Puntini scuri tra strade che si uniscono ---

    /**
     * Griglia di mezzo metro attorno all'auto, ferma sul terreno. Per ogni cella: quanto dista dal ciglio della strada più vicina. Una macchia
     * libera e corta, dove non entra altro che il bordo, si riempie con il colore della strada. Gli spartitraffico lunghi restano, e il
     * centro di un anello non si riempie mai: è l'unica cosa che dice "rotonda".
     */
    private fun crumbs(lines: List<Line>, c: P, zoom: Double, mpd: Double, around: Double): List<Shape> {
        val x0 = floor((c.x - around) / CELL_M).toInt()
        val y0 = floor((c.y - around) / CELL_M).toInt()
        val n = ceil(2 * around / CELL_M).toInt()
        val cells = n * n
        val grid = Grid.of(cells)
        val away = grid.away
        val kind = grid.kind
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val segs = ArrayList<Seg>()
        val whole = ArrayList<Circle>()
        for (l in lines) {
            val reach = (l.half + edge * 3) / CELL_M
            if (!l.ridden && l.size >= RoadWidths.STREET) circle(l.points)?.let { whole.add(it) }
            for (i in 1 until l.points.size) {
                val a = l.points[i - 1]
                val b = l.points[i]
                segs.add(Seg(a, b, l.size, l.half))
                val ax = a.x / CELL_M - x0; val ay = a.y / CELL_M - y0
                val bx = b.x / CELL_M - x0; val by = b.y / CELL_M - y0
                val dx = bx - ax; val dy = by - ay
                val len2 = (dx * dx + dy * dy).let { if (it == 0.0) 1.0 else it }
                val top = min(n - 1.0, max(ay, by) + reach).toInt()
                for (y in max(0.0, floor(min(ay, by) - reach)).toInt()..top) {
                    // Solo la striscia attorno al tratto su questa riga, non tutto il rettangolo che lo contiene.
                    val (from, to) = span(ax, dx, ay, dy, y + 0.5, reach, n) ?: continue
                    for (x in from..to) {
                        val t = (((x + 0.5 - ax) * dx + (y + 0.5 - ay) * dy) / len2).coerceIn(0.0, 1.0)
                        val ex = x + 0.5 - ax - dx * t; val ey = y + 0.5 - ay - dy * t
                        val d = (sqrt(ex * ex + ey * ey) * CELL_M - l.half).toFloat()
                        val k = y * n + x
                        if (d < away[k]) {
                            away[k] = d
                            kind[k] = (kind[k].toInt() and SERVICE_NEAR or max(0, l.size)).toByte()
                        }
                        if (l.size == RoadWidths.SERVICE && d < edge * 3) kind[k] = (kind[k].toInt() or SERVICE_NEAR).toByte()
                    }
                }
            }
        }
        val out = ArrayList<Shape>()
        val stack = grid.stack
        val seen = grid.seen
        val far = edge * 1.8
        for (start in 0 until cells) {
            if (seen[start] || away[start] <= 0 || away[start] >= far) continue
            var size = 1
            stack[0] = start
            seen[start] = true
            var widest = 0f
            var type = 0
            var nearService = false
            var left = n; var right = 0; var low = n; var high = 0
            var next = 0
            // Una macchia troppo grande o troppo larga non interessa, ma si percorre lo stesso: così non si ricomincia da ogni sua cella.
            while (next < size) {
                val k = stack[next++]
                val x = k % n
                val y = k / n
                widest = max(widest, away[k])
                type = max(type, kind[k].toInt() and 3)
                nearService = nearService || kind[k].toInt() and SERVICE_NEAR != 0
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                for (side in 0..3) {
                    val j = when (side) {
                        0 -> if (x > 0) k - 1 else continue
                        1 -> if (x < n - 1) k + 1 else continue
                        2 -> if (y > 0) k - n else continue
                        else -> if (y < n - 1) k + n else continue
                    }
                    if (seen[j] || away[j] <= 0) continue
                    // Oltre il bordo la macchia è larga: basta saperlo, senza andare avanti in mezzo all'isolato.
                    if (away[j] >= far) { widest = Float.MAX_VALUE; continue }
                    seen[j] = true
                    stack[size++] = j
                }
            }
            // Una scheggia sottile, dove i due bordi si toccano e in mezzo non si vede altro, si riempie anche se è più lunga.
            val long = hypot((right - left).toDouble(), (high - low).toDouble()) * CELL_M > CRUMB_MAX_M
            val limit = if (long) edge * 1.1 else far
            if (widest >= limit || hypot((right - left).toDouble(), (high - low).toDouble()) * CELL_M > SLIVER_MAX_M ||
                left == 0 || low == 0 || right == n - 1 || high == n - 1) continue
            var sx = 0.0; var sy = 0.0
            val from = IntArray(high - low + 1) { n }
            val to = IntArray(high - low + 1)
            for (i in 0 until size) {
                val x = stack[i] % n; val y = stack[i] / n
                sx += x + 0.5; sy += y + 0.5
                from[y - low] = min(from[y - low], x); to[y - low] = max(to[y - low], x)
            }
            val mid = P((sx / size + x0) * CELL_M, (sy / size + y0) * CELL_M)
            if (whole.any { it.from(mid) < it.r * 0.6 } || ringAround(mid, segs) != null) continue
            val tint = Math.round(min(1.0, (limit - widest) / (edge * if (long) 0.3 else 0.6)) * 100) / 100.0
            out.add(Shape(swollen(from, to).map { (x, y) -> toLL(P((x + x0) * CELL_M, (y + low + y0) * CELL_M)) }, if (nearService) RoadWidths.SERVICE else type, tint))
        }
        return out
    }

    /** Da quale a quale cella della riga [y] il tratto è a meno di [reach]: un po' abbondante, ma molto meno di tutta la riga. */
    private fun span(ax: Double, dx: Double, ay: Double, dy: Double, y: Double, reach: Double, n: Int): Pair<Int, Int>? {
        var t0 = 0.0
        var t1 = 1.0
        if (abs(dy) > 1e-9) {
            val u = (y - reach - ay) / dy
            val v = (y + reach - ay) / dy
            t0 = max(0.0, min(u, v)); t1 = min(1.0, max(u, v))
            if (t0 > t1) return null
        } else if (abs(y - ay) > reach) return null
        val from = max(0.0, floor(min(ax + dx * t0, ax + dx * t1) - reach)).toInt()
        val to = min(n - 1.0, max(ax + dx * t0, ax + dx * t1) + reach).toInt()
        return if (from > to) null else from to to
    }

    /** Il contorno di una macchia data riga per riga, allargato di [GROW] celle: finisce sotto le strade, che la coprono. */
    private fun swollen(from: IntArray, to: IntArray): List<Pair<Int, Int>> {
        val left = ArrayList<Pair<Int, Int>>()
        val right = ArrayList<Pair<Int, Int>>()
        for (y in -GROW..from.size - 1 + GROW) {
            val near = max(0, y - GROW)..min(from.size - 1, y + GROW)
            val a = near.minOf { from[it] } - GROW
            val b = near.maxOf { to[it] } + GROW + 1
            if (left.isEmpty() || left.last().first != a) { left.lastOrNull()?.let { left.add(it.first to y) }; left.add(a to y) }
            if (right.isEmpty() || right.last().first != b) { right.lastOrNull()?.let { right.add(it.first to y) }; right.add(b to y) }
        }
        val end = from.size + GROW
        left.add(left.last().first to end)
        right.add(right.last().first to end)
        return left + right.reversed()
    }

    // --- Rotonde ---

    /** Un anello intero in un pezzo solo, se è chiuso, piccolo e quasi tondo. */
    private fun circle(l: List<P>): Circle? {
        val n = l.size - 1
        if (n < 5 || dist(l[0], l[n]) > 1e-3) return null
        var length = 0.0
        var area = 0.0
        var x = 0.0
        var y = 0.0
        for (i in 0 until n) {
            val a = l[i].x - l[0].x; val b = l[i].y - l[0].y
            val c = l[i + 1].x - l[0].x; val d = l[i + 1].y - l[0].y
            length += hypot(c - a, d - b)
            area += (a * d - c * b) / 2
            x += a; y += b
        }
        if (length <= 16 || length >= 450 || 4 * PI * abs(area) / length / length <= 0.85) return null
        return Circle(x / n + l[0].x, y / n + l[0].y, length / 2 / PI)
    }

    /**
     * L'anello attorno a [p], se c'è: guardando dal centro in 24 direzioni la prima strada sta sempre alla stessa distanza. Vale anche per gli
     * anelli divisi in pezzi o tagliati dal bordo dei riquadri.
     */
    private fun ringAround(p: P, segs: List<Seg>): Circle? {
        var x = p.x
        var y = p.y
        val near = segs.filter { min(it.a.x, it.b.x) < x + 45 && max(it.a.x, it.b.x) > x - 45 && min(it.a.y, it.b.y) < y + 45 && max(it.a.y, it.b.y) > y - 45 }
        repeat(4) {
            var closest = Double.MAX_VALUE
            var farthest = 0.0
            var sx = 0.0
            var sy = 0.0
            var sum = 0.0
            for (i in 0 until 24) {
                val u = cos(i * PI / 12)
                val v = sin(i * PI / 12)
                var t = Double.MAX_VALUE
                for (s in near) {
                    val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
                    val det = u * ey - v * ex
                    if (abs(det) < 1e-9) continue
                    val q = ((s.a.x - x) * ey - (s.a.y - y) * ex) / det
                    val w = ((s.a.x - x) * v - (s.a.y - y) * u) / det
                    if (q > 0 && w >= -0.02 && w <= 1.02) t = min(t, q)
                }
                if (t > 40) return null
                closest = min(closest, t); farthest = max(farthest, t)
                sx += u * t; sy += v * t; sum += t
            }
            if (farthest / closest < 1.3) return Circle(x, y, sum / 24)
            x += sx / 24; y += sy / 24
        }
        return null
    }

    /**
     * Le rotonde piccole nei dati sono poligoni con pochi lati: l'anello si ridisegna tondo, e al centro si mette un'isola grande quanto lo
     * spazio libero, mai sotto metà dell'anello, così il centro si vede anche quando la mappa si allarga.
     */
    private fun rings(lines: List<Line>, greens: List<Green>, zoom: Double, mpd: Double, route: List<P>): Triple<List<Shape>, List<Shape>, List<Circle>> {
        val rings = ArrayList<Shape>()
        val islands = ArrayList<Shape>()
        val circles = ArrayList<Circle>()
        val street = RoadWidths.street.at(zoom)
        fun put(l: Line, points: List<P>, c: Circle) {
            val ours = route.any { c.from(it) < c.r * 1.2 }
            val (middle, r, round) = rounded(points) ?: smoothed(points)
            val k = if (ours) RoadWidths.ridden.at(zoom) / street
                else (1 + l.size * 0.5) * (if (l.size > RoadWidths.STREET && l.oneWay) RoadWidths.half(zoom) else 1.0)
            val half = k * street * mpd / 2
            val free = max(0.52, max(min(0.75, 5 * mpd / r), 1 - half / r))
            // Se ci si gira attorno la linea del viaggio non deve coprirne un pezzo: meglio un'isola più piccola ma intera.
            val share = if (ours) min(free, max(0.3, (away(middle, route) - (RoadWidths.route.at(zoom) * 0.5 + RoadWidths.edge(zoom) * 0.17) * mpd) / r)) else free
            circles.add(Circle(middle.x, middle.y, r, half))
            rings.add(Shape(round.map(::toLL), l.size, wide = k))
            islands.add(Shape(round.map { toLL(mix(middle, it, share)) }, l.size, green = toLL(middle).let { p -> greens.any { p in it } }))
        }
        val found = ArrayList<Circle>()
        for (l in lines) {
            val c = circle(l.points) ?: continue
            if (c.r > RING_MAX_M || found.any { hypot(it.x - c.x, it.y - c.y) < 6 }) continue
            found.add(c)
            put(l, l.points, c)
        }
        // Anelli che nei dati non sono un pezzo solo: dove una strada gira di 150 gradi in meno di 70 metri si prova il centro del cerchio.
        val segs = lines.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        for (l in lines) {
            val q = l.points
            for (i in 0 until q.size - 3) {
                var turned = 0.0
                var length = 0.0
                var j = i + 1
                while (j < q.size - 1 && abs(turned) < 2.6 && length < 70) {
                    val before = atan2(q[j].y - q[j - 1].y, q[j].x - q[j - 1].x)
                    val after = atan2(q[j + 1].y - q[j].y, q[j + 1].x - q[j].x)
                    turned += Geo.angleDiff(after, before)
                    length += dist(q[j], q[j - 1])
                    j++
                }
                if (abs(turned) < 2.6) continue
                val center = through(q[i], q[(i + j) / 2], q[min(j, q.size - 1)]) ?: continue
                if (dist(center, q[i]) >= RING_MAX_M) continue
                val c = ringAround(center, segs) ?: continue
                if (c.r > RING_MAX_M || c.r < 3 || found.any { hypot(it.x - c.x, it.y - c.y) < c.r }) continue
                found.add(c)
                put(l, List(49) { k -> P(c.x + c.r * cos(k * PI / 24), c.y + c.r * sin(k * PI / 24)) }, c)
            }
        }
        return Triple(rings, islands, circles)
    }

    /** Il centro del cerchio che passa per tre punti. */
    private fun through(p: P, q: P, r: P): P? {
        val det = 2 * (p.x * (q.y - r.y) + q.x * (r.y - p.y) + r.x * (p.y - q.y))
        if (abs(det) < 1) return null
        fun far(w: P) = (w.x - p.x) * (w.x - p.x) + (w.y - p.y) * (w.y - p.y)
        return P(p.x + ((r.y - p.y) * far(q) - (q.y - p.y) * far(r)) / det, p.y + ((q.x - p.x) * far(r) - (r.x - p.x) * far(q)) / det)
    }

    /** Un poligono quasi rotondo diventa un cerchio vero che ne copre i vertici: centro, raggio e punti. */
    private fun rounded(l: List<P>): Triple<P, Double, List<P>>? {
        val p = l.dropLast(1)
        var area = 0.0
        var x = 0.0
        var y = 0.0
        for ((i, a) in p.withIndex()) {
            val b = p[(i + 1) % p.size]
            val c = (a.x - p[0].x) * (b.y - p[0].y) - (b.x - p[0].x) * (a.y - p[0].y)
            area += c
            x += (a.x + b.x - 2 * p[0].x) * c
            y += (a.y + b.y - 2 * p[0].y) * c
        }
        if (area == 0.0) return null
        val c = P(p[0].x + x / 3 / area, p[0].y + y / 3 / area)
        val r = p.maxOf { dist(it, c) }
        if (r / p.minOf { dist(it, c) } > 1.18) return null
        return Triple(c, r, List(65) { k -> P(c.x + r * cos(k * PI / 32), c.y + r * sin(k * PI / 32)) })
    }

    /** Un anello ovale tiene la sua forma, con gli angoli arrotondati. */
    private fun smoothed(l: List<P>): Triple<P, Double, List<P>> {
        var p = l.dropLast(1)
        val c = P(p.sumOf { it.x } / p.size, p.sumOf { it.y } / p.size)
        val r = p.sumOf { dist(it, c) } / p.size
        repeat(3) { p = p.flatMapIndexed { i, a -> val b = p[(i + 1) % p.size]; listOf(mix(a, b, 0.25), mix(a, b, 0.75)) } }
        val k = r / (p.sumOf { dist(it, c) } / p.size)
        val round = p.map { mix(c, it, k) }
        return Triple(c, r, round + round[0])
    }

    // --- Raccordi ---

    /**
     * Piccoli pezzi di strada in più, dove due larghezze o due direzioni si incontrano e i dati lascerebbero uno spigolo. Il loro bordo è una
     * linea sotto, come per le altre strade.
     */
    private fun joints(roads: List<Line>, ours: List<Line>, zoom: Double, mpd: Double, circles: List<Circle>, route: List<P>): List<Shape> {
        val out = ArrayList<Shape>()
        // Punti quasi uguali darebbero direzioni a caso.
        val lines = roads.mapNotNull { l ->
            val pts = ArrayList<P>()
            for (p in l.points) if (pts.isEmpty() || dist(p, pts.last()) > 0.3) pts.add(p)
            if (pts.size > 1) Line(pts, l.size, l.half, l.oneWay) else null
        }
        val segs = lines.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        val riddenHalf = RoadWidths.ridden.at(zoom) * mpd / 2
        mouths(out, lines + ours, segs, circles)
        narrowings(out, ours, segs, circles, route, riddenHalf, max(25.0, 13 * mpd))
        merges(out, lines, segs, max(12.0, 7 * mpd))
        bends(out, lines, segs, circles)
        return out.sortedBy { it.size }
    }

    /** Imbocchi delle rotonde piccole: un cerchio che tocca il ciglio della strada e l'anello, e si riempie lo spazio tra i tre. */
    private fun mouths(out: MutableList<Shape>, lines: List<Line>, segs: List<Seg>, circles: List<Circle>) {
        for (c in circles) {
            val rim = c.r + c.half
            val fillet = (rim * 0.5).coerceIn(3.0, 9.0)
            val center = P(c.x, c.y)
            for (l in lines) {
                val q = l.points
                if (q.none { c.from(it) < c.r + 3 }) continue
                for (i in 1 until q.size) for (v in intArrayOf(1, -1)) {
                    val a = if (v > 0) q[i - 1] else q[i]
                    val b = if (v > 0) q[i] else q[i - 1]
                    if (c.from(a) > rim || c.from(b) <= rim) continue
                    var inside = 0.0
                    var outside = 1.0
                    repeat(18) { ((inside + outside) / 2).let { m -> if (c.from(mix(a, b, m)) <= rim) inside = m else outside = m } }
                    val d = toward(a, b)
                    val start = mix(a, b, inside).let { P(it.x - d.x * 0.4, it.y - d.y * 0.4) }
                    if (((start.x - c.x) * d.x + (start.y - c.y) * d.y) / c.from(start) < 0.35) continue
                    val path = arrayListOf(start)
                    var j = if (v > 0) i else i - 1
                    var m = 0.0
                    while (j in q.indices && m < fillet + 0.4) {
                        val len = dist(q[j], path.last())
                        if (m + len >= fillet + 0.4) { path.add(mix(path.last(), q[j], (fillet + 0.4 - m) / len)); m = fillet + 0.4 }
                        else { path.add(q[j]); m += len }
                        j += v
                    }
                    if (m < fillet + 0.3) along(segs, path.last(), toward(path[path.size - 2], path.last()), fillet + 0.4 - m, l.size)?.let { path.addAll(it.points.drop(1)) }
                    val dir = toward(path[0], path.last())
                    val n = P(-dir.y, dir.x)
                    val aside = (path[0].x - center.x) * n.x + (path[0].y - center.y) * n.y
                    for (g in intArrayOf(1, -1)) {
                        val e = l.half + aside * g
                        val x2 = (rim + fillet) * (rim + fillet) - (e + fillet) * (e + fillet)
                        if (e <= -fillet || e > rim * 0.92 || x2 <= 0) continue
                        val x = sqrt(x2)
                        val end = atan2(-(e + fillet), -x)
                        val arc = (0..10).map { k -> (-PI / 2 + (end + PI / 2) * k / 10).let { P(x + fillet * cos(it), e + fillet + fillet * sin(it)) } }
                        val inner = sqrt(max(0.0, rim * rim - e * e))
                        val shape = arc + listOf(P(arc[10].x * 0.95, arc[10].y * 0.95), P(inner - 0.6, e - 0.6), P(x, e - 0.6))
                        out.add(Shape((shape + shape[0]).map { toLL(P(c.x + dir.x * it.x + n.x * it.y * g, c.y + dir.y * it.x + n.y * it.y * g)) }, l.size))
                    }
                }
            }
        }
    }

    /** Dopo una svolta la strada che si lascia, o da cui si arriva, torna alla sua larghezza piano e non di colpo. */
    private fun narrowings(out: MutableList<Shape>, ours: List<Line>, segs: List<Seg>, circles: List<Circle>, route: List<P>, riddenHalf: Double, over: Double) {
        if (route.size < 2) return
        val m = DoubleArray(route.size)
        for (i in 1 until route.size) m[i] = m[i - 1] + dist(route[i - 1], route[i])
        val length = m.last()
        fun at(d: Double): P {
            val x = d.coerceIn(0.0, length)
            val i = m.binarySearch(x).let { if (it < 0) -it - 1 else it }.coerceIn(1, route.size - 1)
            return mix(route[i - 1], route[i], if (m[i] > m[i - 1]) (x - m[i - 1]) / (m[i] - m[i - 1]) else 0.0)
        }
        fun turn(d: Double): Double {
            val a = toward(at(d - 16), at(d - 10))
            val b = toward(at(d + 10), at(d + 16))
            return abs(atan2(a.x * b.y - a.y * b.x, a.x * b.x + a.y * b.y))
        }
        fun sizeAt(p: P): Int = ours.minByOrNull { l -> l.points.minOf { dist(it, p) } }?.size ?: RoadWidths.STREET
        var before = turn(16.0)
        var d = 20.0
        var here = turn(d)
        while (d < length - 20) {
            val after = turn(d + 4)
            if (here >= 0.6 && here >= before && here > after) {
                val p = at(d)
                if (circles.none { it.from(p) < it.r + it.half + 4 }) for (v in intArrayOf(1, -1)) {
                    val q = at(d - 16 * v)
                    val size = sizeAt(q)
                    val road = along(segs, q, toward(q, at(d - 10 * v)), 16 + riddenHalf + over, size) ?: continue
                    if (road.length < 18 + riddenHalf || road.half >= riddenHalf * 0.98) continue
                    val from = 16 + riddenHalf * 0.6
                    val len = max(6.0, road.length - from)
                    ribbon(out, road.points, size, 1.5) { s -> riddenHalf + (road.half - riddenHalf) * ease((s - from) / len) }
                }
            }
            before = here
            here = after
            d += 4
        }
    }

    /** Dove due carreggiate diventano una strada sola la larghezza cambia piano. */
    private fun merges(out: MutableList<Shape>, lines: List<Line>, segs: List<Seg>, over: Double) {
        // Da ogni capo di una carreggiata: il punto e la direzione in cui se ne va.
        fun ends(l: Line) = listOf(l.points[0] to l.points[1], l.points.last() to l.points[l.points.size - 2])
        val halves = Near<Pair<Line, Pair<P, P>>>()
        for (l in lines) if (l.oneWay && l.size > RoadWidths.STREET) for (e in ends(l)) halves.add(e.first, l to e)
        for (l in lines) if (l.size > RoadWidths.STREET && !l.oneWay) for ((p, q) in ends(l)) {
            val d = toward(q, p)
            for ((s, e) in halves.around(p)) {
                if (s.size != l.size || s.half >= l.half || dist(e.first, p) >= 1.6) continue
                val dir = toward(e.first, e.second)
                if (dir.x * d.x + dir.y * d.y < 0.6) continue
                val road = along(segs, e.first, dir, over, l.size) ?: continue
                if (road.length <= 3) continue
                ribbon(out, listOf(P(p.x - d.x * 0.8, p.y - d.y * 0.8)) + road.points, l.size) { m -> l.half + (s.half - l.half) * ease((m - 0.8) / road.length) }
            }
        }
    }

    /** Le curve nei dati sono fatte di pochi tratti dritti: all'interno di ogni angolo si appoggia una curva larga come la strada. */
    private fun bends(out: MutableList<Shape>, lines: List<Line>, segs: List<Seg>, circles: List<Circle>) {
        // Gli angoli stanno anche dove finisce un pezzo di strada e comincia il seguente.
        val ends = LinkedHashMap<Triple<Int, Long, Long>, ArrayList<Triple<P, P, Double>>>()
        for (l in lines) if (l.size > RoadWidths.STREET) for ((p, q) in listOf(l.points[0] to l.points[1], l.points.last() to l.points[l.points.size - 2]))
            ends.getOrPut(Triple(l.size, Math.round(p.x), Math.round(p.y))) { ArrayList() }.add(Triple(q, p, l.half))
        val seams = ends.entries.filter { it.value.size == 2 }
            .map { (k, e) -> Line(listOf(e[0].first, e[0].second, e[1].first), k.first, min(e[0].third, e[1].third), oneWay = false) }
        // Una via che entra in una strada più grande non deve lasciarci sopra un pezzo del suo colore.
        val big = Near<P>()
        for (s in segs) if (s.size > RoadWidths.STREET) { big.add(s.a, s.a); big.add(s.b, s.b) }
        for (l in lines + seams) for (i in 1 until l.points.size - 1) {
            val a = l.points[i - 1]; val b = l.points[i]; val c = l.points[i + 1]
            val u = toward(a, b)
            val w = toward(b, c)
            val turn = abs(atan2(u.x * w.y - u.y * w.x, u.x * w.x + u.y * w.y))
            if (turn < 0.07 || turn > 1.4) continue
            if (circles.any { it.from(b) < it.r + 4 } || l.size == RoadWidths.STREET && big.around(b).any { dist(it, b) < 2 }) continue
            val e = minOf(14.0, dist(a, b) / 2, dist(b, c) / 2)
            if (e < 1.2) continue
            val p = P(b.x - u.x * e, b.y - u.y * e)
            val q = P(b.x + w.x * e, b.y + w.y * e)
            ribbon(out, (0..8).map { k -> mix(mix(p, b, k / 8.0), mix(b, q, k / 8.0), k / 8.0) }, l.size, 1.5) { l.half }
        }
    }

    private fun ease(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

    /** [path] con un punto almeno ogni [step] metri, e a quanti metri dall'inizio sta ognuno. */
    private fun steps(path: List<P>, step: Double): Pair<List<P>, List<Double>> {
        val pts = ArrayList<P>()
        val at = ArrayList<Double>()
        var m = 0.0
        for (i in 1 until path.size) {
            val len = dist(path[i - 1], path[i])
            val n = max(1, ceil(len / step).toInt())
            for (k in (if (i == 1) 0 else 1)..n) { pts.add(mix(path[i - 1], path[i], k.toDouble() / n)); at.add(m + len * k / n) }
            m += len
        }
        return pts to at
    }

    /** Una striscia attorno a [path], larga da ogni lato [half] (metri dall'inizio). */
    private fun ribbon(out: MutableList<Shape>, path: List<P>, size: Int, step: Double = 0.7, half: (Double) -> Double) {
        val (pts, at) = steps(path, max(step, finest))
        if (pts.size < 2) return
        val left = ArrayList<LL>()
        val right = ArrayList<LL>()
        for ((i, p) in pts.withIndex()) {
            val d = toward(pts[max(0, i - 2)], pts[min(pts.size - 1, i + 2)])
            val h = half(at[i])
            left.add(toLL(P(p.x - d.y * h, p.y + d.x * h)))
            right.add(toLL(P(p.x + d.y * h, p.y - d.x * h)))
        }
        out.add(Shape(left + right.reversed() + left[0], size))
    }

    private class Followed(val points: List<P>, val length: Double, val half: Double)

    /** Segue la strada di grandezza [size] da [p] verso [dir] per al massimo [most] metri, passando da un pezzo al successivo. */
    private fun along(segs: List<Seg>, p: P, dir: P, most: Double, size: Int): Followed? {
        val near = segs.filter { it.size == size && dist(it.a, p) < most + 400 && dist(it.b, p) < most + 400 }
        var best: Seg? = null
        var from = p
        var forward = true
        var gap = 4.0
        for (s in near) {
            val u = toward(s.a, s.b)
            val dot = u.x * dir.x + u.y * dir.y
            if (abs(dot) <= 0.8) continue
            val t = ((p.x - s.a.x) * u.x + (p.y - s.a.y) * u.y).coerceIn(0.0, dist(s.a, s.b))
            val q = P(s.a.x + u.x * t, s.a.y + u.y * t)
            if (dist(q, p) < gap) { gap = dist(q, p); best = s; from = q; forward = dot > 0 }
        }
        val first = best ?: return null
        val path = arrayListOf(from)
        val used = hashSetOf(first)
        var length = 0.0
        var heading = dir
        fun go(to: P) {
            val last = path.last()
            val len = dist(to, last)
            if (len < 0.05) return
            if (length + len > most) { path.add(mix(last, to, (most - length) / len)); length = most } else { path.add(to); length += len }
            heading = toward(last, to)
        }
        var end = if (forward) first.b else first.a
        var half = first.half
        go(end)
        while (length < most - 0.01) {
            var next: Seg? = null
            var to = end
            var straightest = 0.8
            for (s in near) if (s !in used) for (flip in booleanArrayOf(false, true)) {
                val a = if (flip) s.b else s.a
                val b = if (flip) s.a else s.b
                if (dist(a, end) >= 1.5) continue
                val u = toward(a, b)
                val dot = u.x * heading.x + u.y * heading.y
                if (dot > straightest) { straightest = dot; next = s; to = b }
            }
            val s = next ?: break
            used.add(s)
            half = s.half
            end = to
            go(to)
        }
        return Followed(path, length, half)
    }

    /** Cose vicine a un punto, per non cercarle ogni volta tra tutte. */
    private class Near<T> {
        private val cells = HashMap<Long, ArrayList<T>>()
        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        fun add(p: P, v: T) { cells.getOrPut(key(floor(p.x / SIDE).toInt(), floor(p.y / SIDE).toInt())) { ArrayList() }.add(v) }

        /** Tutte quelle a meno di [SIDE] metri, e qualcuna in più. */
        fun around(p: P): List<T> {
            val x = floor(p.x / SIDE).toInt()
            val y = floor(p.y / SIDE).toInt()
            val out = ArrayList<T>()
            for (dx in -1..1) for (dy in -1..1) cells[key(x + dx, y + dy)]?.let { out.addAll(it) }
            return out
        }

        private companion object { const val SIDE = 4.0 }
    }

    /** I vettori della griglia dei puntini: grandi, quindi si riusano da un calcolo all'altro. */
    private class Grid(cells: Int) {
        val away = FloatArray(cells)
        val kind = ByteArray(cells)
        val seen = BooleanArray(cells)
        val stack = IntArray(cells)

        companion object {
            private val last = ThreadLocal<Grid>()
            fun of(cells: Int): Grid {
                val g = last.get()?.takeIf { it.away.size >= cells } ?: Grid(cells).also { last.set(it) }
                g.away.fill(Float.MAX_VALUE, 0, cells)
                g.kind.fill(0, 0, cells)
                g.seen.fill(false, 0, cells)
                return g
            }
        }
    }

    // --- Icone ---

    /**
     * Sposta di lato le icone che cadono su una strada, quel tanto che basta per lasciarla libera. [lights] = i semafori disegnati, e se
     * sono quelli grandi del percorso. [before]: dov'erano nel disegno di prima; chi lì sta ancora bene non si muove.
     */
    fun offTheRoad(icons: List<LL>, roads: List<DrawnRoad>, ridden: List<Ridden>, lights: List<Pair<LL, Boolean>>, zooms: List<Double>, lat: Double,
                   before: Map<LL, LL> = emptyMap()): List<LL> {
        if (icons.isEmpty()) return icons
        /** Una misura in dp, in metri: la più grande tra quelle che ha a questi ingrandimenti. */
        fun metres(dp: (Double) -> Double) = zooms.maxOf { dp(it) * Geo.metersPerDp(it, lat) }
        val far = zooms.minOf { Geo.metersPerDp(it, lat) } * ICON_FAR_DP
        val at = icons.map { i -> toXY(before[i]?.takeIf { dist(toXY(it), toXY(i)) < far } ?: i) }
        fun near(p: List<P>) = at.any { i -> p.minOf { it.x } < i.x + 90 && p.maxOf { it.x } > i.x - 90 && p.minOf { it.y } < i.y + 90 && p.maxOf { it.y } > i.y - 90 }
        val segs = ArrayList<Seg>()
        fun add(points: List<LL>, size: Int, half: Double) {
            val p = points.map(::toXY)
            if (near(p)) p.zipWithNext { a, b -> segs.add(Seg(a, b, size, half)) }
        }
        for (r in roads) if (r.size >= RoadWidths.STREET && !r.tunnel)
            add(r.points, r.size, metres { z -> RoadWidths.of(r.size).at(z) * (if (r.size > RoadWidths.STREET && r.half) RoadWidths.half(z) else 1.0) / 2 + ICON_ROOM_DP })
        for (r in ridden) add(r.points, r.size, metres { RoadWidths.ridden.at(it) / 2 + 5 + ICON_ROOM_DP })
        val slack = metres { ICON_SLACK_DP }
        val posts = lights.map { (p, big) -> toXY(p) to metres { if (big) 31.0 else 24.0 } }
        return at.zip(icons).map { (start, icon) ->
            var p = start
            repeat(4) {
                var most = 0.0
                var push = P(0.0, 0.0)
                fun check(q: P, room: Double) {
                    val d = max(dist(p, q), 0.01)
                    if (room - d > most) { most = room - d; push = P((p.x - q.x) / d, (p.y - q.y) / d) }
                }
                for (s in segs) {
                    if (min(s.a.x, s.b.x) > p.x + 90 || max(s.a.x, s.b.x) < p.x - 90 || min(s.a.y, s.b.y) > p.y + 90 || max(s.a.y, s.b.y) < p.y - 90) continue
                    val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
                    val len2 = (ex * ex + ey * ey).let { if (it == 0.0) 1.0 else it }
                    check(mix(s.a, s.b, (((p.x - s.a.x) * ex + (p.y - s.a.y) * ey) / len2).coerceIn(0.0, 1.0)), s.half)
                }
                for ((q, room) in posts) check(q, room)
                if (most < 0.3 || it == 0 && most < slack && icon in before) return@map toLL(p)
                p = P(p.x + push.x * (most + 0.2), p.y + push.y * (most + 0.2))
            }
            // Troppe strade attorno: resta dov'era.
            toLL(start)
        }
    }

    private companion object {
        /** Quanto può stare lontana un'icona dal suo posto vero prima di rimettercela, e di quanto può sfiorare la strada senza spostarsi. */
        const val ICON_FAR_DP = 45.0
        const val ICON_SLACK_DP = 2.0
        const val KY = 111_320.0
        /** Un passaggio più lungo di così è una galleria. */
        const val PASSAGE_MAX_M = 40.0
        const val CELL_M = 0.5
        /** Di quante celle si allarga un puntino, per non lasciare fili tra lui e la strada. */
        const val GROW = 4
        /** Due strade con un punto così vicino sono unite; se no una passa sopra l'altra. */
        const val TOUCH_M = 1.5
        /** Un pezzo del bordo di un ponte più corto di così, in dp, è un avanzo. */
        const val SCRAP_DP = 16.0
        /** Un avanzo più lungo di così è uno spartitraffico: resta. */
        const val CRUMB_MAX_M = 30.0
        const val SLIVER_MAX_M = 60.0
        /** In [Grid.kind]: qui vicino passa una stradina. */
        const val SERVICE_NEAR = 4
        /** Raggio massimo delle rotonde da ridisegnare: in quelle più grandi il centro si vede da solo. */
        const val RING_MAX_M = 30.0
        /** Mezza icona e un filo, dal ciglio della strada. */
        const val ICON_ROOM_DP = 13.5
    }
}
