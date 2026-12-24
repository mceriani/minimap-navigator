package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Le forme che completano le strade sulla mappa. Lo stile sa solo disegnare linee larghe, e dove le strade si uniscono, girano o cambiano
 * larghezza resterebbero fessure scure, spigoli e rotonde piene. Qui si calcolano i pezzi che mancano, come nelle immagini approvate:
 *  - [Shapes.rings] e [Shapes.islands]: le rotonde piccole ridisegnate tonde, con il centro sempre visibile;
 *  - [Shapes.joints]: imbocchi, curve, restringimenti morbidi e le estremità delle strade, che lo stile disegna dritte;
 *  - [Shapes.gaps]: gli spazi troppo stretti tra due strade, da riempire (vedi [RoadGaps]);
 *  - [Shapes.rails]: il bordo dei ponti, solo dove divide davvero il ponte da quello che c'è sotto;
 *  - [Shapes.borders] e [Shapes.mouths]: il bordo di una strada dove le corre attaccata una più piccola, e gli sbocchi che lo aprono;
 *  - [Shapes.passing]: le strade più grandi che il viaggio attraversa, ripassate sopra la sua.
 * Dipendono dallo zoom, perché le larghezze sono in punti di schermo. Si calcola fuori dal thread che disegna.
 */
class RoadShapes(lat: Double) {
    /** Un poligono o una linea da mandare alla mappa. */
    class Shape(val points: List<LL>, val size: Int, val wide: Double = 0.0, val green: Boolean = false,
                /** Solo il colore della strada, senza il suo bordo attorno. */
                val bare: Boolean = false,
                /** Dove una stradina si stringe in una corsia spenta: sopra tutte e due. Tra le [Shapes.passing], sopra il viaggio anche se è su una strada più grande. */
                val over: Boolean = false,
                /** È di una rampa, che sta sotto alle strade in cui entra. */
                val ramp: Boolean = false,
                /** Sta accanto a una corsia spenta, e ha il suo colore. */
                val quiet: Boolean = false,
                val holes: List<List<LL>> = emptyList(),
                /** Se non è negativo, si ripassa anche sopra i bordi di queste strade (vedi [Border.with]): riempie l'angolo di uno sbocco. */
                val with: Int = -1)

    class Shapes(val rings: List<Shape>, val islands: List<Shape>, val joints: List<Shape>, val gaps: List<Shape>, val rails: List<List<LL>>,
                 /** I passaggi corti sotto le case. */
                 val passages: List<List<LL>>,
                 val borders: List<Border>, val mouths: List<Mouth>,
                 /** "wide" è quante volte sono larghe come una via. */
                 val passing: List<Shape>)

    /**
     * Il bordo di una strada da ripassare sopra le più piccole. [with]: insieme a quali strade si disegna, le sue o [RIDDEN] per quella del
     * viaggio; [size] è la grandezza, che dà il colore. Le altre cose servono per la larghezza, come in [DrawnRoad].
     */
    class Border(val points: List<LL>, val with: Int, val size: Int, val ramp: Boolean, val half: Boolean)

    /** Il pezzetto di [road] che apre il bordo della strada [with] dove le due si incontrano. */
    class Mouth(val points: List<LL>, val with: Int, val road: DrawnRoad)

    /** Un pezzo di strada percorsa, tutto della stessa grandezza. */
    class Ridden(val points: List<LL>, val size: Int)

    // Il terreno in metri. La scala est-ovest cambia solo ogni mezzo grado: così la griglia degli spazi stretti resta ferma mentre ci si muove.
    private val kx = KY * cos(Math.toRadians(Math.round(lat * 2) / 2.0))
    private fun toXY(p: LL) = P(p.lon * kx, p.lat * KY)
    private fun toLL(p: P) = LL(p.y / KY, p.x / kx)

    /** Da lontano bastano meno punti: questi sono i metri di un punto dello schermo, poco meno. */
    private var finest = 0.0

    private class P(val x: Double, val y: Double)
    /** Come quello di kotlin.math, che però è molto più lento e serve per numeri enormi. */
    private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)
    private fun dist(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)
    private fun toward(a: P, b: P): P { val l = dist(a, b).let { if (it == 0.0) 1.0 else it }; return P((b.x - a.x) / l, (b.y - a.y) / l) }
    private fun mix(a: P, b: P, t: Double) = P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    /** Una strada in metri, con metà della sua larghezza a questo zoom. */
    private class Line(val points: List<P>, val size: Int, val half: Double, val oneWay: Boolean, val tunnel: Boolean = false, val ridden: Boolean = false,
                       val bridge: Boolean = false, val ramp: Boolean = false, val quiet: Boolean = false, val layer: Int = 0,
                       val road: DrawnRoad? = null) {
        /** In che ordine si disegnano: ogni strada copre quelle prima. Le rampe stanno sotto a tutte: dove entrano in un'altra è quella che si vede intera. */
        val rank = if (ramp && size >= RoadWidths.STREET) size - 10 else size
    }
    private class Seg(val a: P, val b: P, val size: Int, val half: Double)
    /** Una strada che parte da un incrocio: verso dove va, e metà della sua larghezza. */
    private class Arm(val x: Double, val y: Double, val half: Double, val size: Int, val rank: Int)
    /** Dove finisce una strada: il punto, da dove arriva, e le altre strade che passano o finiscono lì. */
    private class End(val line: Line, val p: P, val from: P) { val arms = ArrayList<Arm>() }
    /** Un anello: centro, raggio della mezzeria, metà larghezza della strada. */
    private class Circle(val x: Double, val y: Double, val r: Double, val half: Double = 0.0) {
        fun from(p: P) = sqrt((p.x - x) * (p.x - x) + (p.y - y) * (p.y - y))
    }

    /**
     * Tutte le forme entro [reachM] metri da [center] (gli spazi stretti entro [gapsM]). [route] è la linea del viaggio lì attorno e [ridden] la
     * stessa divisa per grandezza di strada; [seen] dice se una stradina si disegna.
     */
    fun build(roads: List<DrawnRoad>, greens: List<Green>, center: LL, zoom: Double, reachM: Double, gapsM: Double, route: List<LL>,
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
            val half = RoadWidths.drawn(r, zoom) * mpd / 2
            // Un passaggio corto sotto le case si disegna come il resto della stradina, se no resterebbe spezzata in due.
            val short = r.tunnel && r.size == RoadWidths.SERVICE && pts.zipWithNext { a, b -> dist(a, b) }.sum() < PASSAGE_MAX_M && !under(pts, roads)
            if (short) passages.add(r.points)
            lines.add(Line(pts, r.size, half, r.half, r.tunnel && !short, bridge = r.bridge, ramp = r.ramp, quiet = r.quiet, layer = r.layer, road = r))
        }
        val ours = ridden.map { Line(it.points.map(::toXY), it.size, RoadWidths.ridden.at(zoom) * mpd / 2, oneWay = false, ridden = true) }
        val track = route.map(::toXY)
        val open = lines.filter { !it.tunnel }
        val drawn = open.filter { it.size >= RoadWidths.STREET }
        val (rings, islands, circles) = rings(drawn, greens, zoom, mpd, track)
        val joints = (joints(drawn, open.filter { it.size == RoadWidths.SERVICE }, ours, zoom, mpd, circles, track) + tips(open, lines.filter { it.tunnel }, c, reachM, RoadWidths.edge(zoom) / 2 * mpd) +
            tripEnds(open, ours, track, max(12.0, 14 * mpd))).sortedBy { it.size }
        val (borders, mouths) = borders(open, ours, zoom, mpd)
        val openings = Openings(mouths, zoom, mpd)
        // Anche i pezzi in più di una strada che sbocca aprono il bordo, come lei.
        val opening = joints.mapNotNull { j -> if (j.with >= 0) null else openings.piece(j, ours) }
        return Shapes(rings, islands, joints + opening, gaps(open, ours, joints, openings, c, zoom, mpd, gapsM), rails(open, ours, joints, zoom, mpd), passages, borders, mouths,
            passing(open, ours, circles, zoom, mpd))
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

    // --- Estremità ---

    /**
     * Le estremità delle strade. Lo stile le disegna dritte, perché una punta tonda è larga come la sua strada: dove ne incontra una più stretta
     * sporgerebbe dall'altra parte. La punta tonda si aggiunge qui solo dove serve: in fondo alle strade chiuse, e dove un pezzo di
     * strada continua in un altro largo uguale. Se va avanti in una strada più stretta si stringe piano; se ci finisce contro si ferma al suo ciglio.
     */
    private fun tips(lines: List<Line>, tunnels: List<Line>, c: P, reach: Double, edge: Double): List<Shape> {
        val ends = lines.filter { it.size >= RoadWidths.STREET }.flatMap { l ->
            val p = l.points
            listOf(End(l, p[0], p.firstOrNull { dist(it, p[0]) > 0.3 } ?: p[0]), End(l, p.last(), p.lastOrNull { dist(it, p.last()) > 0.3 } ?: p.last()))
        }.filter { e ->
            // All'ingresso di una galleria la strada non finisce: va avanti sotto.
            abs(e.p.x - c.x) < reach && abs(e.p.y - c.y) < reach && e.from !== e.p &&
                tunnels.none { t -> t.size == e.line.size && (dist(t.points[0], e.p) < TOUCH_M || dist(t.points.last(), e.p) < TOUCH_M) }
        }
        val cells = Cells<Pair<Line, Int>>()
        val around = ends.map { it.p }.let { all -> if (all.isEmpty()) return emptyList() else listOf(all.minOf { it.x }, all.maxOf { it.x }, all.minOf { it.y }, all.maxOf { it.y }) }
        for (l in lines) for (i in 1 until l.points.size) {
            val a = l.points[i - 1]; val b = l.points[i]
            if (max(a.x, b.x) < around[0] - 5 || min(a.x, b.x) > around[1] + 5 || max(a.y, b.y) < around[2] - 5 || min(a.y, b.y) > around[3] + 5) continue
            if (dist(a, b) >= 0.3) cells.add(a, b, TOUCH_M, l to i)
        }
        for (e in ends) for ((l, i) in cells.at(e.p)) {
            val a = l.points[i - 1]; val b = l.points[i]
            if (away(e.p, a, b) > TOUCH_M || e.line === l && (a === e.p || b === e.p || a === e.from || b === e.from)) continue
            val d = toward(a, b)
            if (dist(e.p, b) > TOUCH_M) e.arms.add(Arm(d.x, d.y, l.half, l.size, l.rank))
            if (dist(e.p, a) > TOUCH_M) e.arms.add(Arm(-d.x, -d.y, l.half, l.size, l.rank))
        }
        val closed = ends.filter { it.arms.isEmpty() }
        // Due strade chiuse una contro l'altra, con le punte che si toccano: due tondi farebbero una strozzatura.
        val facing = closed.flatMapIndexed { i, a -> closed.drop(i + 1).mapNotNull { b ->
            val u = toward(a.p, a.from); val v = toward(b.p, b.from)
            val h = min(a.line.half, b.line.half)
            if (a.line === b.line || a.line.size != b.line.size || dist(a.p, b.p) > h * 2 || u.x * v.x + u.y * v.y > -TIP_STRAIGHT) null
            else ArrayList<Shape>().also { ribbon(it, listOf(a.p, b.p), a.line.size) { h } }.firstOrNull()
        } }
        return facing + ends.flatMap { tip(it, edge) { a, most -> ahead(lines, it, a, most) } }
    }

    /** La strada che da [e] se ne va nella direzione di [a], per [most] metri. */
    private fun ahead(lines: List<Line>, e: End, a: Arm, most: Double): List<P>? {
        val near = lines.filter { l -> l.size == a.size && l.points.minOf { q -> q.x } < e.p.x + most && l.points.maxOf { q -> q.x } > e.p.x - most &&
            l.points.minOf { q -> q.y } < e.p.y + most && l.points.maxOf { q -> q.y } > e.p.y - most }
        return along(near.flatMap { l -> l.points.zipWithNext { p, q -> Seg(p, q, l.size, l.half) } }, e.p, P(a.x, a.y), most, a.size)?.points
    }

    private fun tip(e: End, edge: Double, follow: (Arm, Double) -> List<P>?): List<Shape> {
        val h = e.line.half
        val back = toward(e.p, e.from)
        val alike = e.arms.filter { it.half >= h * 0.9 }
        // Dove cambia il tipo di strada, la punta la mette solo quella che resta sotto: se la mettesse l'altra le coprirebbe un pezzo.
        if (alike.isNotEmpty() && alike.all { it.rank < e.line.rank }) return emptyList()
        // Dentro un'altra strada larga almeno così, che passa dritta, la punta non si vedrebbe.
        if (alike.any { a -> alike.any { b -> a.x * b.x + a.y * b.y < -0.99 } }) return emptyList()
        val disc = (0 until TIP_POINTS).map { k -> (2 * PI * k / TIP_POINTS).let { P(h * cos(it), h * sin(it)) } }
        fun shape(area: List<P>, bare: Boolean) = Shape((area + area[0]).map { toLL(P(e.p.x + it.x, e.p.y + it.y)) }, e.line.size, bare = bare, ramp = e.line.ramp)
        val turns = if (alike.isEmpty()) e.arms.map { atan2(back.x * it.y - back.y * it.x, back.x * it.x + back.y * it.y) to it } else emptyList()
        fun before(turn: Double, a: Arm, most: Double, area: List<P>) = if (turn >= 0) clipped(area, P(-a.y, a.x), most) else clipped(area, P(a.y, -a.x), most)
        // Il bordo delle stradine è più sottile: ci si ferma poco prima del loro ciglio, così i due bordi finiscono quasi insieme.
        fun side(a: Arm) = if (a.size == RoadWidths.SERVICE) a.half - edge * (1 - RoadWidths.SERVICE_EDGE) / 2 else a.half
        // Una strada più stretta che va avanti: lo spigolo di questa resta comunque oltre il suo ciglio, e da lì si stringe piano.
        // Se invece finisce contro una strada che passa, si ferma al suo ciglio.
        val passes = turns.any { (_, a) -> turns.any { (_, b) -> a.x * b.x + a.y * b.y < -TIP_PASSES } }
        val ahead = turns.filter { (turn, a) -> !passes && -h * cos(turn) > a.half * 1.15 }.maxWithOrNull(compareBy({ it.second.half }, { abs(it.first) }))
        if (turns.isEmpty()) return listOf(shape(disc, false))
        if (ahead != null) return ArrayList<Shape>().apply {
            val (turn, a) = ahead
            val wide = -h * cos(turn)
            // Se gira, la punta riempie lo spigolo di fuori. Dritta, sarebbe un tondo in mezzo alla strada.
            if (cos(turn) > -TIP_STRAIGHT) add(shape(before(turn, a, wide, disc), false))
            val road = follow(a, max(4 * (wide - a.half), h)) ?: return@apply
            val length = road.zipWithNext { p, q -> dist(p, q) }.sum()
            if (length > h * 0.5) ribbon(this, road, e.line.size, ramp = e.line.ramp) { m -> wide + (side(a) - wide) * ease(m / length) }
        }
        // Le prime strade che si incontrano girando dalle due parti: quello che c'è in mezzo, davanti, è il lato dove non si deve sporgere.
        val left = turns.filter { it.first >= 0 }.minByOrNull { it.first }
        val right = turns.filter { it.first < 0 }.maxByOrNull { it.first }
        if (left == null || right == null) {
            // C'è un angolo, e il bordo gli va attorno.
            val (turn, a) = (left ?: right)!!
            return listOf(shape(before(turn, a, max(side(a), -h * cos(turn)), disc), false))
        }
        fun cut(t: Pair<Double, Arm>, area: List<P>) = before(t.first, t.second, t.second.half, area)
        val parts = if (left.first - right.first < PI) listOf(cut(left, cut(right, disc))) else listOf(cut(left, disc), cut(right, disc))
        return parts.filter { it.size > 2 }.map { shape(it, true) }
    }

    /** La parte di [area] che verso [n] non va oltre [most]. */
    private fun clipped(area: List<P>, n: P, most: Double): List<P> {
        val out = ArrayList<P>()
        for ((i, b) in area.withIndex()) {
            val a = area[if (i == 0) area.size - 1 else i - 1]
            val u = a.x * n.x + a.y * n.y - most
            val v = b.x * n.x + b.y * n.y - most
            if (u * v < 0) out.add(mix(a, b, u / (u - v)))
            if (v <= 0) out.add(b)
        }
        return out
    }

    // --- La strada del viaggio ---

    /**
     * La strada del viaggio sta sopra le altre: dove ne attraversa una più grande, o ci si immette, la taglierebbe con il suo colore. Quella più
     * grande si ridisegna sopra, e l'incrocio è come tutti gli altri. Se il viaggio le passa sopra con un ponte resta com'è.
     */
    private fun passing(roads: List<Line>, ours: List<Line>, circles: List<Circle>, zoom: Double, mpd: Double): List<Shape> {
        val out = ArrayList<Shape>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val street = RoadWidths.street.at(zoom) * mpd
        val done = ArrayList<Pair<Int, P>>()
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        for (r in ours) {
            val (pts, _) = steps(r.points, PASS_STEP_M)
            val last = pts.size - 1
            if (last < 4) continue
            val x0 = pts.minOf { it.x }; val x1 = pts.maxOf { it.x }; val y0 = pts.minOf { it.y }; val y1 = pts.maxOf { it.y }
            for (o in roads) if (o.size >= RoadWidths.STREET && !o.ramp && !o.tunnel) for (k in 1 until o.points.size) {
                val a = o.points[k - 1]; val b = o.points[k]
                if (max(a.x, b.x) < x0 - PASS_END_M || min(a.x, b.x) > x1 + PASS_END_M || max(a.y, b.y) < y0 - PASS_END_M || min(a.y, b.y) > y1 + PASS_END_M) continue
                val i = pts.indices.minByOrNull { away(pts[it], a, b) }!!
                // In fondo a questo tratto la linea sta già girando sulla strada più grande.
                if (away(pts[i], a, b) > if (i == 0 || i == last) PASS_END_M else PASS_STEP_M) continue
                val d = when { i < 3 -> toward(pts[min(last, 3)], pts[min(last, 8)]); i > last - 3 -> toward(pts[max(0, last - 8)], pts[max(0, last - 3)]); else -> toward(pts[max(0, i - 4)], pts[min(last, i + 4)]) }
                val u = toward(a, b)
                val sin = abs(d.x * u.y - d.y * u.x)
                // Il viaggio viene da una rampa, che sta sotto a tutte le strade in cui entra?
                val ramp = o.size <= r.size && pts[(if (i > last / 2) i - PASS_BACK else i + PASS_BACK).coerceIn(0, last)].let { p -> roads.filter { it.size == r.size && it !== o }.minByOrNull { away(p, it.points) } }?.ramp == true
                if (o.size <= r.size && !ramp || sin < if (ramp) RAMP_ASIDE else PASS_ASIDE) continue
                val t = ((pts[i].x - a.x) * u.x + (pts[i].y - a.y) * u.y).coerceIn(0.0, dist(a, b))
                val q = P(a.x + u.x * t, a.y + u.y * t)
                if (done.any { (size, p) -> size == o.size && dist(p, q) < PASS_END_M } || circles.any { it.from(q) < it.r + it.half + 2 }) continue
                val under = roads.filter { l -> l !== o && l.size <= r.size && away(q, l.points) < PASS_STEP_M * 2 }.maxOfOrNull(::level) ?: 0
                if (level(o) < under) continue
                // Fin dove arriva una via che sbocca lì di fianco sulla strada del viaggio, e che si disegna sopra a tutte le altre.
                val most = (r.half + edge + street / 2 + o.half * sqrt(1 - sin * sin)) / sin
                val near = roads.filter { it.size == o.size }.flatMap { l -> l.points.zipWithNext { p, s -> Seg(p, s, l.size, l.half) } }
                // Una strada che qui finisce non passa: ci passa sopra il viaggio.
                val on = along(near, q, u, most, o.size)?.takeIf { it.length > most * 0.9 } ?: continue
                val back = along(near, q, P(-u.x, -u.y), most, o.size)?.takeIf { it.length > most * 0.9 } ?: continue
                done.add(o.size to q)
                out.add(Shape((back.points.reversed() + on.points.drop(1)).map(::toLL), o.size, wide = o.half * 2 / street, over = ramp))
            }
        }
        return out
    }

    /** Dove il viaggio comincia e dove finisce la strada torna piano alla sua larghezza, se va avanti; se è chiusa, finisce tonda. */
    private fun tripEnds(roads: List<Line>, ours: List<Line>, route: List<P>, over: Double): List<Shape> {
        val out = ArrayList<Shape>()
        if (route.size < 2) return out
        for ((l, path) in listOf(ours.firstOrNull() to route, ours.lastOrNull() to route.reversed())) {
            val r = l ?: continue
            val p = path[0]
            val dir = toward(path.firstOrNull { dist(it, p) > 4 } ?: path.last(), p)
            val near = roads.filter { o -> o.points.minOf { it.x } < p.x + over && o.points.maxOf { it.x } > p.x - over && o.points.minOf { it.y } < p.y + over && o.points.maxOf { it.y } > p.y - over }
            val segs = near.flatMap { o -> o.points.zipWithNext { a, b -> Seg(a, b, o.size, o.half) } }
            val road = listOf(r.size, RoadWidths.SERVICE).firstNotNullOfOrNull { along(segs, p, dir, over, it) }
            fun round(p: P) = Shape((0..TIP_POINTS).map { k -> (2 * PI * k / TIP_POINTS).let { toLL(P(p.x + r.half * cos(it), p.y + r.half * sin(it))) } }, r.size)
            if (road != null && road.length > 2) {
                val end = road.points.last()
                if (road.half < r.half && road.length < (r.half - road.half) * SHORT_END) {
                    // Finisce subito: stringersi in pochi metri farebbe una punta. Resta larga fino in fondo.
                    ribbon(out, road.points, r.size, with = RIDDEN) { r.half }
                    if (near.count { o -> o.points.any { dist(it, end) < TOUCH_M } } < 2) out.add(round(end))
                } else if (road.half < r.half) ribbon(out, road.points, r.size, with = RIDDEN) { m -> r.half + (road.half - r.half) * ease(m / road.length) }
            } else if (near.none { o -> o.size >= RoadWidths.STREET && away(p, o.points) < r.half && o.points.none { dist(it, p) < TOUCH_M } })
                out.add(round(p))
        }
        return out
    }

    // --- Stradine ---

    /**
     * Dove una stradina finisce in una corsia spenta, che è più stretta: se va avanti dritta si stringe piano, se ci finisce contro si accorcia
     * quel tanto che basta a non sporgere dall'altra parte. Restituisce le stradine da disegnare e i pezzi che si stringono.
     */
    fun lanes(roads: List<DrawnRoad>, around: List<DrawnRoad>, zoom: Double): Pair<List<DrawnRoad>, List<Shape>> {
        val mpd = Geo.metersPerDp(zoom, around.firstOrNull()?.points?.first()?.lat ?: return roads to emptyList())
        finest = mpd * 0.7
        fun line(r: DrawnRoad) = Line(r.points.map(::toXY), r.size, RoadWidths.drawn(r, zoom) * mpd / 2, r.half, quiet = r.quiet)
        val lines = around.filter { !it.tunnel }.map(::line)
        val cells = Cells<Triple<Line, P, P>>()
        for (l in lines) l.points.zipWithNext { a, b -> cells.add(a, b, TOUCH_M, Triple(l, a, b)) }
        val out = ArrayList<Shape>()
        return roads.map { r ->
            if (r.quiet || r.tunnel) return@map r
            val own = line(r)
            fun short(p: List<P>): Double {
                val end = p.last()
                val met = cells.at(end).filter { (l, a, b) -> away(end, a, b) < TOUCH_M && !(l.points.size == p.size && l.points.first().let { dist(it, p[0]) < 0.01 || dist(it, end) < 0.01 } && l.points.last().let { dist(it, p[0]) < 0.01 || dist(it, end) < 0.01 }) }
                if (met.isEmpty() || met.any { !it.first.quiet }) return 0.0
                val dir = toward(p.lastOrNull { dist(it, end) > 1 } ?: p[0], end)
                val most = own.half * 3
                val on = along(met.map { it.first }.distinct().flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }, end, dir, most, RoadWidths.SERVICE)
                if (on == null || on.length < own.half) return own.half - met[0].first.half
                ribbon(out, on.points, RoadWidths.SERVICE, over = true) { m -> own.half + (on.half - own.half) * ease(m / on.length) }
                return 0.0
            }
            val cut = short(own.points.reversed()) to short(own.points)
            if (cut.first == 0.0 && cut.second == 0.0) return@map r
            val path = own.points.zipWithNext { a, b -> dist(a, b) }.sum()
            r.along(trimmed(trimmed(own.points, min(cut.second, path / 3)).reversed(), min(cut.first, path / 3)).reversed().map(::toLL))
        } to out
    }

    /** [path] senza gli ultimi [m] metri. */
    private fun trimmed(path: List<P>, m: Double): List<P> {
        val out = ArrayList(path)
        var left = m
        while (left > 0 && out.size > 1) {
            val b = out.removeAt(out.size - 1)
            val len = dist(out.last(), b)
            if (len > left) { out.add(mix(b, out.last(), left / len)); break }
            left -= len
        }
        return if (out.size > 1) out else path
    }

    // --- Ponti ---

    /**
     * Dove una strada attraversa sotto, il bordo del ponte si disegna sopra di lei, per far capire che il ponte passa sopra. Altrove basta il
     * bordo di tutte le strade: uno in più sarebbe più grosso e più netto, e si vedrebbe dove comincia e dove finisce. Dove accanto corre
     * l'altra carreggiata, o una rampa si unisce, non si mette: resterebbe un trattino scuro in mezzo all'asfalto.
     * Negli svincoli fitti, tra una strada e l'altra, ne avanzano pezzetti che non dicono più niente: si scartano. Un ponticello corto ma
     * libero su tutto il lato tiene il suo bordo.
     */
    private fun rails(lines: List<Line>, ours: List<Line>, joints: List<Shape>, zoom: Double, mpd: Double): List<List<LL>> {
        val out = ArrayList<List<LL>>()
        val scraps = ArrayList<List<LL>>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val widest = RoadWidths.fast.at(zoom) * mpd
        val areas by lazy { joints.map { j -> j.points.map(::toXY) } }
        for (l in lines) if (l.bridge && l.size >= RoadWidths.STREET) {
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
                            // Tra due ponti affiancati, quando in mezzo c'è posto per poco più di un bordo, sarebbe un trattino isolato.
                            away(p, a, b) < o.half + edge * 0.8 && (joined || alike(toward(a, b), d))
                        }
                    } || above.any { o ->
                        (1 until o.points.size).any { k -> away(p, o.points[k - 1], o.points[k]) < o.half && !alike(toward(o.points[k - 1], o.points[k]), d) }
                    }
                    // Un poco prima e un poco dopo, perché il bordo della strada di sotto non resti interrotto.
                    val crossed = !covered && others.any { (o, joined) ->
                        !joined && (!o.bridge || o.layer < l.layer) && (1 until o.points.size).any { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            away(p, a, b) < o.half + edge * 2 && !alike(toward(a, b), d)
                        }
                    }
                    if (!crossed) close() else rail.add(toLL(beside(l.half)))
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

    // --- Strade che corrono attaccate ---

    /**
     * Una stradina o una via che corre accanto a una strada più grande, o a quella del viaggio, a questi ingrandimenti le finisce contro: senza
     * niente in mezzo sembrerebbero una strada sola, larga e storta. Lì il bordo della più grande si ripassa sopra le più piccole, e si riapre
     * solo dove una di loro ci sbocca davvero, con un pezzetto di quella: come in tutti gli altri incroci. Altrove basta il bordo di tutte le
     * strade, che sta sotto a tutte: ripassarlo dove la strada è una sola lascerebbe righe doppie e gradini.
     */
    private fun borders(roads: List<Line>, ours: List<Line>, zoom: Double, mpd: Double): Pair<List<Border>, List<Mouth>> {
        // Da più lontano il bordo è di uno o due punti, e le strade affiancate non si toccano quasi mai.
        if (zoom < BORDER_MIN_ZOOM) return emptyList<Border>() to emptyList()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        class Big(val line: Line, val level: Int) {
            val points = steps(line.points, BORDER_STEP_M).first
            /** I tratti, da un punto all'altro, dove il bordo si ripassa. */
            val again = BooleanArray(points.size - 1)
            val mouths = ArrayList<Mouth>()
            fun mark(k: Int) { for (j in max(0, k - 1)..min(again.size - 1, k + 1)) again[j] = true }
            fun marked(k: Int) = (max(0, k - 2)..min(again.size - 1, k + 2)).any { again[it] }
        }
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        val biggest = roads.maxOfOrNull { it.half } ?: return emptyList<Border>() to emptyList()
        val big = ours.map { Big(it, 0) } + roads.filter { it.size >= RoadWidths.STREET && !it.ramp && !it.bridge }.map { Big(it, level(it)) }
        val cells = Cells<Pair<Big, Int>>()
        for (b in big) for (k in b.again.indices) if (dist(b.points[k], b.points[k + 1]) > 0.05) cells.add(b.points[k], b.points[k + 1], b.line.half + edge + biggest, b to k)
        // Gli sbocchi si mettono alla fine, quando si sa dove il bordo si ripassa.
        val later = ArrayList<() -> Unit>()
        // Tra la strada del viaggio e un'altra carreggiata, o una rampa, si è sulla stessa strada: niente bordo in mezzo.
        fun same(b: Big, o: Line) = b.line.ridden && (o.size > RoadWidths.STREET || o.ramp || o.bridge)
        for (o in chains(roads)) {
            val (pts, _) = steps(o.points, 2.0)
            /** Per ogni strada grande vicina: quanto dista da ogni punto di questa, e se lì vanno nella stessa direzione. */
            class Near(val away: DoubleArray, val along: BooleanArray, val close: Array<P?>, val at: IntArray)
            val near = HashMap<Big, Near>()
            fun along(i: Int, s: P) = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)]).let { t -> abs(t.x * s.x + t.y * s.y) }
            // Serve solo fin sopra il bordo: più in là coprirebbe le altre strade. In fondo è dritto, e di sbieco un angolo arriva più vicino del centro.
            fun reach(b: Big, along: Double) = b.line.half + edge + o.half * min(1.0, along + 0.05)
            /** Se questa è una strada vera: quelle più grandi che le corrono di fianco così vicine che lo spazio in mezzo si riempie. Anche lì il bordo si ripassa. */
            val lined = HashMap<Big, HashMap<Int, Pair<Double, Int>>>()
            for ((i, p) in pts.withIndex()) for ((b, k) in cells.at(p)) {
                if (!b.line.ridden && b.line.size <= o.size) continue
                val u = b.points[k]; val v = b.points[k + 1]
                val d = away(p, u, v)
                val s = toward(u, v)
                val along = along(i, s)
                if (along > PARALLEL && o.size >= RoadWidths.STREET && !o.ramp && level(o) == b.level && !same(b, o) && d < b.line.half + o.half + edge * GAP_EDGES * 2) lined.getOrPut(b) { HashMap() }.let { at -> if (d < (at[i]?.first ?: Double.MAX_VALUE)) at[i] = d to k }
                if (d >= reach(b, along)) continue
                val w = near.getOrPut(b) { Near(DoubleArray(pts.size) { Double.MAX_VALUE }, BooleanArray(pts.size), arrayOfNulls(pts.size), IntArray(pts.size)) }
                if (d < w.away[i]) {
                    w.away[i] = d
                    w.at[i] = k
                    w.along[i] = along > PARALLEL
                    // Appena accanto: si sposta fino a toccarla, se no in mezzo resta un filo di bordo.
                    val apart = d - b.line.half - o.half + edge
                    w.close[i] = if (!w.along[i] || apart <= 0) null else ((p.x - u.x) * -s.y + (p.y - u.y) * s.x).let { side -> if (side > 0) P(p.x + s.y * apart, p.y - s.x * apart) else P(p.x - s.y * apart, p.y + s.x * apart) }
                }
            }
            /** Dove, tra il punto [k] che è ancora sopra il bordo di [b] e il [next] che non lo è più, finisce di coprirlo. */
            fun leaves(b: Big, k: Int, next: Int): P? {
                if (next !in pts.indices) return null
                fun left(i: Int): Double {
                    val l = b.line.points
                    val j = (1 until l.size).minByOrNull { away(pts[i], l[it - 1], l[it]) } ?: return 0.0
                    return away(pts[i], l[j - 1], l[j]) - reach(b, along(i, toward(l[j - 1], l[j])))
                }
                val u = left(k); val v = left(next)
                return if (u < 0 && v > 0) mix(pts[k], pts[next], u / (u - v)) else null
            }
            for ((b, at) in lined) if (at.size * 2 > LEAVE_MAX_M && near[b]?.away?.any { it < TOUCH_M * 2 } != true) for ((_, k) in at.values) b.mark(k)
            for ((b, w) in near) {
                val touch = if (b.line.ridden) TOUCH_M * 2 else TOUCH_M
                val beside = b.line.half * 0.8
                var i = 0
                while (i < pts.size) {
                    if (w.away[i] == Double.MAX_VALUE) { i++; continue }
                    val from = i
                    while (i < pts.size && w.away[i] < Double.MAX_VALUE) i++
                    var a = (from until i).minByOrNull { w.away[it] }!!
                    var z = a
                    val same = same(b, o)
                    if (w.away[a] > touch && !same) { if ((from until i).count { w.along[it] } * 2 > BESIDE_M) for (k in from until i) b.mark(w.at[k]); continue }
                    // Un ponte del viaggio passa sopra: il suo bordo resta intero.
                    if (b.line.ridden && level(o) < under(b.line, roads, pts[a]) && (a until z + 1).none { w.along[it] }) { for (k in from until i) b.mark(w.at[k]); continue }
                    // Si stacca poco a poco: resta aperto finché non se n'è andata. Se invece le resta accanto, solo dove si toccano.
                    fun goesOn(k: Int, last: Int) = !same && abs(k - last) * 2 > LEAVE_MAX_M && w.along[k] && w.away[k] > beside
                    while (a > from && !goesOn(a - 1, from)) a--
                    while (z < i - 1 && !goesOn(z + 1, i - 1)) z++
                    for (k in from until i) if (k !in a..z) b.mark(w.at[k])
                    // La strada su cui si viaggia sta sotto quella del viaggio, che può essere più stretta: il bordo si apre solo dove se ne va.
                    val under = BooleanArray(pts.size) { b.line.ridden && it in a..z && w.along[it] && w.away[it] < TOUCH_M }
                    // Se si scosta appena e poi torna è sempre lei: la linea del percorso, nelle curve, è più tonda.
                    if (o.size == b.line.size) (a..z).filter { under[it] }.zipWithNext { p, q -> for (j in p + 1 until q) under[j] = w.along[j] && w.away[j] < UNDER_M }
                    fun below(k: Int) = under[k]
                    val end = i
                    later.add {
                        if ((from until end).none { b.marked(w.at[it]) }) return@add
                        var k = a
                        while (k <= z) {
                            if (below(k)) { k++; continue }
                            val first = k
                            while (k <= z && !below(k)) k++
                            val path = ArrayList((max(a, first - 2)..min(z, k + 1)).map { if (same) w.close[it] ?: pts[it] else pts[it] })
                            // In fondo è dritto: va avanti fin sotto l'altra strada, se no di sbieco ne resterebbe chiuso un angolo.
                            val more = min(b.line.half, o.half)
                            if (path.size > 1) {
                                if (first - 2 <= a && a == from) leaves(b, a, a - 1)?.let { path.add(0, it) }
                                if (k + 1 >= z && z == end - 1) leaves(b, z, end)?.let { path.add(it) }
                                if (first - 2 <= 0 && w.away[0] < touch) path.add(0, toward(path[1], path[0]).let { d -> P(path[0].x + d.x * more, path[0].y + d.y * more) })
                                if (k + 1 >= pts.size - 1 && w.away[pts.size - 1] < touch) path.add(toward(path[path.size - 2], path.last()).let { d -> P(path.last().x + d.x * more, path.last().y + d.y * more) })
                            }
                            b.mouths.add(Mouth(path.map(::toLL), if (b.line.ridden) RIDDEN else b.line.size, o.road!!))
                        }
                    }
                }
            }
        }
        // Tra due tratti ripassati uno più corto di così sarebbe un gradino: la strada di sotto è appena più larga di quella del viaggio.
        for (b in big) b.again.indices.filter { b.again[it] }.zipWithNext { p, q -> if ((q - p - 1) * BORDER_STEP_M <= BESIDE_M) b.again.fill(true, p, q) }
        for (put in later) put()
        val out = ArrayList<Border>()
        for (b in big) {
            var k = 0
            while (k < b.again.size) {
                val first = k
                while (k < b.again.size && b.again[k]) k++
                if (k > first) out.add(Border(b.points.subList(first, k + 1).map(::toLL), if (b.line.ridden) RIDDEN else b.line.size, b.line.size, b.line.ramp, b.line.oneWay))
                k++
            }
        }
        return out to big.flatMap { it.mouths }
    }

    /** Le strade con i pezzi uguali che si seguono uniti in uno solo: nei dati una strada cambia pezzo anche dove non cambia niente. */
    private fun chains(roads: List<Line>): List<Line> {
        fun same(a: Line, b: Line) = a.size == b.size && a.quiet == b.quiet && a.ramp == b.ramp && a.oneWay == b.oneWay && a.layer == b.layer && a.bridge == b.bridge
        fun key(p: P) = Math.round(p.x * 5) to Math.round(p.y * 5)
        val ends = HashMap<Pair<Long, Long>, ArrayList<Line>>()
        for (l in roads) for (p in listOf(l.points[0], l.points.last())) ends.getOrPut(key(p)) { ArrayList(2) }.add(l)
        val used = HashSet<Line>()
        /** I punti che vengono dopo [l], che finisce in [end]. */
        fun after(l: Line, end: P): List<P> {
            val out = ArrayList<P>()
            var last = end
            while (true) {
                val next = ends[key(last)].orEmpty().filter { same(it, l) }.takeIf { it.size == 2 }?.firstOrNull { it !in used } ?: return out
                used.add(next)
                val points = if (key(next.points[0]) == key(last)) next.points else next.points.reversed()
                out.addAll(points.drop(1))
                last = points.last()
            }
        }
        return roads.mapNotNull { l ->
            if (!used.add(l)) return@mapNotNull null
            val on = after(l, l.points.last())
            val back = after(l, l.points[0])
            if (on.isEmpty() && back.isEmpty()) l
            else Line(back.reversed() + l.points + on, l.size, l.half, l.oneWay, bridge = l.bridge, ramp = l.ramp, quiet = l.quiet, layer = l.layer, road = l.road)
        }
    }

    /** A che piano sta la strada del viaggio [ours] vicino a [p]. */
    private fun under(ours: Line, roads: List<Line>, p: P): Int {
        val q = ours.points.minByOrNull { dist(it, p) } ?: return 0
        return roads.filter { it.bridge && away(q, it.points) < TOUCH_M * 2 && it.points.any { e -> away(e, ours.points) < TOUCH_M * 2 } }.maxOfOrNull { if (it.layer == 0) 1 else it.layer } ?: 0
    }

    /** Dove gli sbocchi [mouths] aprono il bordo di una strada più grande. */
    private inner class Openings(mouths: List<Mouth>, private val zoom: Double, private val mpd: Double) {
        private val cells = Cells<Triple<Mouth, P, P>>()
        /** Fin dove uno spazio fa ancora parte dell'incrocio. */
        private val beside = RoadWidths.edge(zoom) * mpd * 2
        init {
            val room = RoadWidths.fast.at(zoom) * mpd / 2 + beside
            for (m in mouths) m.points.map(::toXY).zipWithNext { a, b -> cells.add(a, b, room, Triple(m, a, b)) }
        }

        /** Con quali strade va ripassato un pezzo che ha il contorno [l] (vedi [Shape.with]): se è di una strada, come [of], contano solo gli sbocchi di quelle uguali. */
        fun at(l: List<P>, of: Shape? = null): Int = l.maxOfOrNull { p -> near(p, 0.3) { of == null || of.size == it.road.size && of.ramp == it.road.ramp } } ?: -1

        /**
         * Lo stesso per uno spazio vuoto. Se è lungo e va avanti oltre lo sbocco, divide due strade che corrono affiancate: lì il bordo resta.
         */
        fun around(l: List<P>, quiet: Boolean): Int = l.maxOf { p -> near(p, 0.3) { it.road.quiet || !quiet } }.let { w -> if (w >= 0 && l.all { p -> near(p, beside) { it.with == w } == w }) w else -1 }

        /** Il pezzo di [j] che sta sul bordo della strada del viaggio, se lì si apre. Il resto coprirebbe le altre strade. */
        fun piece(j: Shape, ours: List<Line>): Shape? {
            val l = j.points.map(::toXY)
            if (at(l, j) != RIDDEN) return null
            val c = P(l.sumOf { it.x } / l.size, l.sumOf { it.y } / l.size)
            val (a, b, r) = ours.flatMap { o -> o.points.zipWithNext { a, b -> Triple(a, b, o) } }.minByOrNull { (a, b) -> away(c, a, b) } ?: return null
            val u = toward(a, b)
            val side = if ((c.x - a.x) * -u.y + (c.y - a.y) * u.x < 0) P(u.y, -u.x) else P(-u.y, u.x)
            val part = clipped(l.dropLast(1).map { P(it.x - a.x, it.y - a.y) }, side, r.half + (RoadWidths.edge(zoom) / 2 + 0.5) * mpd)
            return if (part.size < 3) null else Shape((part + part[0]).map { toLL(P(it.x + a.x, it.y + a.y)) }, j.size, bare = true, ramp = j.ramp, with = RIDDEN)
        }

        private inline fun near(p: P, room: Double, which: (Mouth) -> Boolean): Int = cells.at(p).maxOfOrNull { (m, a, b) ->
            if (which(m) && away(p, a, b) < RoadWidths.drawn(m.road, zoom) * mpd / 2 + room) m.with else -1
        } ?: -1
    }

    // --- Spazi stretti tra le strade ---

    /**
     * Prima tra le strade vere e proprie, poi anche tra le stradine, che hanno un bordo più sottile e quindi si chiudono solo quando sono più vicine
     * (vedi [RoadGaps]). Il colore è quello della strada più piccola, o della corsia spenta, che c'è attorno.
     */
    private fun kind(size: Int, quiet: Boolean, ramp: Boolean) = if (quiet) 0 else if (ramp && size >= RoadWidths.STREET) RAMP_KIND + size else size + 2

    private fun gaps(roads: List<Line>, ours: List<Line>, joints: List<Shape>, openings: Openings, c: P, zoom: Double, mpd: Double, around: Double): List<Shape> {
        val out = ArrayList<Shape>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val cell = max(CELL_M, mpd)
        val whole = roads.filter { it.size >= RoadWidths.STREET }.mapNotNull { circle(it.points) }
        val segs by lazy { (roads + ours).flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } } }
        val grid = RoadGaps(c.x, c.y, around, cell, edge * GAP_EDGES)
        for (lanes in booleanArrayOf(false, true)) {
            if (lanes && roads.none { it.size == RoadWidths.SERVICE }) break
            // Le stradine si aggiungono alla stessa griglia, che ha già tutto il resto.
            for (l in roads + ours) {
                if (lanes != (l.size == RoadWidths.SERVICE)) continue
                val flat = l.size >= RoadWidths.STREET || l.ridden
                val kind = kind(l.size, l.quiet, l.ramp) + if (l.bridge) BRIDGE_KIND else 0
                val last = l.points.size - 1
                // La strada sotto quella del viaggio può essere più larga: ne sporgerebbe un filo che non è di nessuna delle due.
                val under = l.points.map { p -> !l.ridden && ours.any { away(p, it.points) < if (it.size == l.size) UNDER_M else TOUCH_M } }
                for (i in 1..last) if (!under[i - 1] || !under[i]) grid.road(l.points[i - 1].x, l.points[i - 1].y, l.points[i].x, l.points[i].y, l.half, kind, flat && i == 1, flat && i == last)
            }
            if (!lanes) for (j in joints) grid.area(j.points.map { p -> toXY(p).let { doubleArrayOf(it.x, it.y) } }, -1)
            for (g in grid.gaps(edge * GAP_EDGES * if (lanes) RoadWidths.SERVICE_EDGE else 1.0) { x, y -> P(x, y).let { p -> whole.any { it.from(p) < it.r * 0.6 } || ringAround(p, segs) != null } }) {
                // Accanto a un ponte il colore è della strada di sotto, che ci passa davvero.
                val low = g.kinds and ((1 shl BRIDGE_KIND) - 1)
                val kinds = if (low != 0) low else g.kinds shr BRIDGE_KIND
                // Quelli tra le strade sono già stati riempiti, con il loro raggio.
                if (lanes && kinds and 3 == 0) continue
                // Tra un ponte e la strada che ci passa sotto non c'è nessun angolo.
                if (g.open && low != 0 && low != g.kinds && g.length < edge * GAP_EDGES * 6) continue
                fun ring(l: List<DoubleArray>) = l.map { toLL(P(it[0], it[1])) }
                // Accanto a una rampa è della rampa, che sta sotto alle altre: così non ne copre un pezzo.
                val ramps = kinds shr RAMP_KIND and 7
                val ramp = !lanes && ramps != 0
                val kind = if (ramp) RAMP_KIND + Integer.numberOfTrailingZeros(ramps) else Integer.numberOfTrailingZeros(kinds)
                val size = if (lanes) RoadWidths.SERVICE else kind - if (ramp) RAMP_KIND else 2
                val quiet = lanes && kinds and 1 != 0
                // Tra due carreggiate, o accanto a una rampa, si è sulla stessa strada: si riempie tutto. Se no il bordo si apre solo allo sbocco.
                val with = g.outline.map { P(it[0], it[1]) }.let { if (ramp || size > RoadWidths.STREET) openings.at(it) else openings.around(it, quiet) }
                out.add(Shape(ring(g.outline), size, ramp = ramp, quiet = quiet, with = with, holes = g.holes.map(::ring)))
            }
        }
        return out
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
            val share = if (ours) min(free, (away(middle, route) - (RoadWidths.route.at(zoom) * 0.5 + RoadWidths.edge(zoom) * 0.17) * mpd) / r) else free
            circles.add(Circle(middle.x, middle.y, r, half))
            rings.add(Shape(round.map(::toLL), l.size, wide = k))
            // Dove non ci sta nemmeno un puntino, niente isola: metà coperta dal percorso sembrerebbe un difetto.
            if (!ours || share * r > ISLAND_MIN_DP * mpd) islands.add(Shape(round.map { toLL(mix(middle, it, share)) }, l.size, green = toLL(middle).let { p -> greens.any { p in it } }))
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
    private fun joints(roads: List<Line>, lanes: List<Line>, ours: List<Line>, zoom: Double, mpd: Double, circles: List<Circle>, route: List<P>): List<Shape> {
        val out = ArrayList<Shape>()
        // Punti quasi uguali darebbero direzioni a caso.
        val lines = roads.mapNotNull { l ->
            val pts = ArrayList<P>()
            for (p in l.points) if (pts.isEmpty() || dist(p, pts.last()) > 0.3) pts.add(p)
            if (pts.size > 1) Line(pts, l.size, l.half, l.oneWay, ramp = l.ramp) else null
        }
        val segs = lines.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        mouths(out, lines, segs, circles)
        val ridden = ArrayList<Shape>()
        mouths(ridden, ours, segs, circles)
        narrowings(ridden, ours, segs, lanes.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }, circles, route, max(25.0, 13 * mpd))
        merges(out, lines, segs, max(12.0, 7 * mpd))
        bends(out, lines, segs, circles)
        // Se tocca una strada più grande resta sotto di lei.
        return out + ridden.map { s ->
            val near = s.points.map(::toXY)
            Shape(s.points, s.size, with = if (segs.none { g -> g.size > s.size && near.any { away(it, g.a, g.b) < g.half } }) RIDDEN else -1)
        }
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
                    if (m < fillet + 0.3) {
                        val more = along(segs, path.last(), toward(path[path.size - 2], path.last()), fillet + 0.4 - m, l.size)
                        more?.let { path.addAll(it.points.drop(1)) }
                    }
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
                        fun place(q: P) = P(c.x + dir.x * q.x + n.x * q.y * g, c.y + dir.y * q.x + n.y * q.y * g)
                        // Se la strada gira subito, il raccordo non la tocca più e resterebbe da solo, a punta.
                        val foot = place(P(x, e - 0.6))
                        if (segs.none { away(foot, it.a, it.b) < it.half } && away(foot, path) >= l.half) continue
                        out.add(Shape((shape + shape[0]).map { toLL(place(it)) }, l.size, ramp = l.ramp))
                    }
                }
            }
        }
    }

    /** Dopo una svolta la strada che si lascia, o da cui si arriva, torna alla sua larghezza piano e non di colpo. */
    private fun narrowings(out: MutableList<Shape>, ours: List<Line>, segs: List<Seg>, lanes: List<Seg>, circles: List<Circle>, route: List<P>, over: Double) {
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
        fun under(p: P): Line? = ours.minByOrNull { away(p, it.points) }
        var before = turn(16.0)
        var d = 20.0
        var here = turn(d)
        while (d < length - 20) {
            val after = turn(d + 4)
            if (here >= 0.6 && here >= before && here > after) {
                val p = at(d)
                if (circles.none { it.from(p) < it.r + it.half + 4 }) for (v in intArrayOf(1, -1)) {
                    val q = at(d - 16 * v)
                    val size = under(q)?.size ?: RoadWidths.STREET
                    val riddenHalf = under(p)?.half ?: continue
                    val dir = toward(q, at(d - 10 * v))
                    // Una stradina percorsa vale come una via, ma è un'altra strada.
                    val road = along(segs, q, dir, 16 + riddenHalf + over, size) ?: along(lanes, q, dir, 16 + riddenHalf + over, RoadWidths.SERVICE) ?: continue
                    if (road.length < 18 + riddenHalf || road.half >= riddenHalf * 0.98) continue
                    // In una curva la strada che va avanti è ancora quella del viaggio.
                    if (away(road.points.last(), route) < TOUCH_M * 2) continue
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
        val ends = LinkedHashMap<Triple<Pair<Int, Boolean>, Long, Long>, ArrayList<Triple<P, P, Double>>>()
        for (l in lines) if (l.size > RoadWidths.STREET) for ((p, q) in listOf(l.points[0] to l.points[1], l.points.last() to l.points[l.points.size - 2]))
            ends.getOrPut(Triple(l.size to l.ramp, Math.round(p.x), Math.round(p.y))) { ArrayList() }.add(Triple(q, p, l.half))
        val seams = ends.entries.filter { it.value.size == 2 }
            .map { (k, e) -> Line(listOf(e[0].first, e[0].second, e[1].first), k.first.first, min(e[0].third, e[1].third), oneWay = false, ramp = k.first.second) }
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
            ribbon(out, (0..8).map { k -> mix(mix(p, b, k / 8.0), mix(b, q, k / 8.0), k / 8.0) }, l.size, 1.5, ramp = l.ramp) { l.half }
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
    private fun ribbon(out: MutableList<Shape>, path: List<P>, size: Int, step: Double = 0.7, over: Boolean = false, ramp: Boolean = false, with: Int = -1, half: (Double) -> Double) {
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
        out.add(Shape(left + right.reversed() + left[0], size, over = over, ramp = ramp, with = with))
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

    /** I tratti che passano vicino a un punto, per zona. */
    private class Cells<T> {
        private val cells = HashMap<Long, ArrayList<T>>()
        private fun cell(v: Double) = floor(v / TIP_CELL_M).toInt()
        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        /** Mette [v] in ogni zona entro [room] metri dal rettangolo che contiene il tratto. */
        fun add(a: P, b: P, room: Double, v: T) {
            for (x in cell(min(a.x, b.x) - room)..cell(max(a.x, b.x) + room)) for (y in cell(min(a.y, b.y) - room)..cell(max(a.y, b.y) + room))
                cells.getOrPut(key(x, y)) { ArrayList() }.add(v)
        }
        fun at(p: P): List<T> = cells[key(cell(p.x), cell(p.y))].orEmpty()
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

    companion object {
        const val RIDDEN = 3
        /** Quanto può stare lontana un'icona dal suo posto vero prima di rimettercela, e di quanto può sfiorare la strada senza spostarsi. */
        private const val ICON_FAR_DP = 45.0
        private const val ICON_SLACK_DP = 2.0
        private const val KY = 111_320.0
        /** Un passaggio più lungo di così è una galleria. */
        private const val PASSAGE_MAX_M = 40.0
        /** Due strade corrono accanto se fanno meno di 10 gradi. */
        private const val PARALLEL = 0.985
        private const val TIP_CELL_M = 32.0
        private const val TIP_POINTS = 24
        private const val CELL_M = 0.5
        /** Due strade con un punto così vicino sono unite; se no una passa sopra l'altra. */
        private const val TOUCH_M = 1.5
        /** Quanto può starle di fianco, nelle curve, la linea del percorso alla strada su cui si viaggia. */
        private const val UNDER_M = 4.0
        /** Una strada si stringe in almeno tanti metri per ogni metro di larghezza. */
        private const val SHORT_END = 6.0
        /** Due strade che si sfiorano per meno di così non hanno un bordo in mezzo, che resterebbe un segno da solo. */
        private const val BESIDE_M = 30.0
        /** Ogni quanto si decide se ripassare il bordo. */
        private const val BORDER_STEP_M = 6.0
        /** Un pezzo del bordo di un ponte più corto di così, in dp, è un avanzo. */
        private const val SCRAP_DP = 16.0
        /** Coseno dell'angolo oltre cui una strada va avanti dritta. */
        private const val TIP_STRAIGHT = 0.94
        private const val TIP_PASSES = 0.85
        /** Ogni quanti metri si guarda che strade incontra il viaggio, e quanto può restare lontano da quella su cui si immette. */
        private const val PASS_STEP_M = 2.0
        private const val PASS_END_M = 7.0
        /** Seno dell'angolo sotto cui due strade si uniscono di fianco e non si attraversano. */
        private const val PASS_ASIDE = 0.57
        private const val RAMP_ASIDE = 0.2
        /** Quanti passi più in là si guarda se il viaggio è su una rampa. */
        private const val PASS_BACK = 6
        /** I tipi di strada per [RoadGaps]: 0 le corsie spente, poi le altre dalla più piccola, e da qui le rampe. */
        private const val RAMP_KIND = 5
        /** Si somma se la strada è un ponte. */
        private const val BRIDGE_KIND = 8
        private const val BORDER_MIN_ZOOM = 14.9
        /** In quanti metri una strada che si stacca da un'altra se ne va davvero; se no le resta accanto. */
        private const val LEAVE_MAX_M = 60.0
        /** Raggio del cerchio che deve starci in mezzo perché tra due strade resti il terreno: quanti bordi. */
        private const val GAP_EDGES = 1.5
        /** Raggio dell'isola più piccola. */
        private const val ISLAND_MIN_DP = 3.0
        /** Raggio massimo delle rotonde da ridisegnare: in quelle più grandi il centro si vede da solo. */
        private const val RING_MAX_M = 30.0
        /** Mezza icona e un filo, dal ciglio della strada. */
        private const val ICON_ROOM_DP = 13.5
    }
}
