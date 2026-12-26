package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
                /** Di una rotonda con un viadotto sopra: si disegna sopra le strade a terra e sotto i ponti. */
                val low: Boolean = false,
                val holes: List<List<LL>> = emptyList(),
                /** Se non è negativo, si ripassa anche sopra i bordi di queste strade (vedi [Border.with]): riempie l'angolo di uno sbocco. */
                val with: Int = -1)

    class Shapes(val rings: List<Shape>, val islands: List<Shape>, val joints: List<Shape>, val gaps: List<Shape>, val rails: List<List<LL>>,
                 /** I passaggi corti sotto le case. */
                 val passages: List<List<LL>>,
                 val borders: List<Border>, val mouths: List<Mouth>,
                 /** "wide" è quante volte sono larghe come una via. */
                 val passing: List<Shape>,
                 /** Le strade da disegnare: quelle dei dati senza il tratto che si percorre, che ha la sua (vedi [RoadShapes.withoutTrip]). */
                 val roads: List<DrawnRoad>,
                 /** I pezzi di ponte da ripassare sopra a tutte: solo dove sotto passa un'altra strada. */
                 val bridges: List<DrawnRoad>,
                 /** Il bordo dei ponti che passano sopra alla strada del viaggio: solo la metà di fuori, perché sta sopra a tutto. */
                 val railsOver: List<List<LL>>,
                 /** Lo spazio tra le due carreggiate divise di un ponte, sopra le strade che ci passano sotto. */
                 val seams: List<Shape>,
                 /** Che spazi si sono riempiti, per il prossimo disegno. */
                 val slits: Slits)

    /** Gli spazi riempiti tra le strade, e quelli tra le stradine (vedi [RoadGaps.Memory]). [scale]: vale solo se le coordinate sono le stesse. */
    class Slits internal constructor(internal val scale: Double, internal val roads: RoadGaps.Memory, internal val lanes: RoadGaps.Memory)

    /**
     * Un pezzo del bordo di una strada, da un lato solo, da ripassare sopra le più piccole. [inner] è la linea che resta nascosta sotto la strada,
     * [foot] il suo fianco e [tip] dove il bordo finisce: ai capi, dove l'altra strada entra piano in questa, i due si toccano e il bordo finisce
     * a punta. [with]: insieme a quali strade si disegna, le sue o [RIDDEN] per quella del viaggio; [size] è la grandezza, che dà il colore.
     */
    class Border(val inner: List<LL>, val foot: List<LL>, val tip: List<LL>, val with: Int, val size: Int) {
        /** Il contorno del pezzo, con il bordo largo [wide] volte: i giri del bagliore sono più stretti. */
        fun outline(wide: Double): List<LL> {
            val out = foot.zip(tip) { a, b -> LL(a.lat + (b.lat - a.lat) * wide, a.lon + (b.lon - a.lon) * wide) }
            return inner + out.reversed()
        }
    }

    /** Il pezzetto di [road] che apre il bordo della strada [with] dove le due si incontrano. */
    class Mouth(val points: List<LL>, val with: Int, val road: DrawnRoad, val halfM: Double)

    /** Un pezzo di strada percorsa, tutto della stessa grandezza. */
    class Ridden(val points: List<LL>, val size: Int)

    // Il terreno in metri. La scala est-ovest cambia solo ogni mezzo grado: così la griglia degli spazi stretti resta ferma mentre ci si muove.
    private val kx = KY * cos(Math.toRadians(Math.round(lat * 2) / 2.0))
    private fun toXY(p: LL) = P(p.lon * kx, p.lat * KY)
    private fun toLL(p: P) = LL(p.y / KY, p.x / kx)

    /** Da lontano bastano meno punti: questi sono i metri di un punto dello schermo, poco meno. */
    private var finest = 0.0
    /** Se di un punto si conoscono tutte le strade che ci arrivano: più in là di quanto si disegna no. */
    private var known: (P) -> Boolean = { true }

    private class P(val x: Double, val y: Double)
    /** Come quello di kotlin.math, che però è molto più lento e serve per numeri enormi. */
    private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)
    private fun dist(a: P, b: P) = hypot(a.x - b.x, a.y - b.y)
    private fun toward(a: P, b: P): P { val l = dist(a, b).let { if (it == 0.0) 1.0 else it }; return P((b.x - a.x) / l, (b.y - a.y) / l) }
    private fun mix(a: P, b: P, t: Double) = P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    /** Una strada in metri, con metà della sua larghezza a questo zoom. */
    private class Line(val points: List<P>, val size: Int, val half: Double, val oneWay: Boolean, val tunnel: Boolean = false, val ridden: Boolean = false,
                       val bridge: Boolean = false, val ramp: Boolean = false, val quiet: Boolean = false, val layer: Int = 0,
                       val road: DrawnRoad? = null,
                       /** All'inizio o alla fine non finisce davvero: va avanti come strada del viaggio. */
                       val goesOn: Pair<Boolean, Boolean> = false to false,
                       /** Un pezzo di strada più piccola con il colore di quelle che ha attorno (vedi [inTheMiddle]): si disegna come forma, larga come prima. */
                       val patch: Boolean = false,
                       /** Metà della larghezza che ha a [STILL_ZOOM], per le scelte che non devono cambiare quando la mappa si allarga. */
                       val still: Double = half) {
        fun along(points: List<P>, goesOn: Pair<Boolean, Boolean>) = Line(points, size, half, oneWay, tunnel, ridden, bridge, ramp, quiet, layer, road, goesOn, patch, still)
        /** In che ordine si disegnano: ogni strada copre quelle prima. Le rampe stanno sotto a tutte: dove entrano in un'altra è quella che si vede intera. */
        val rank = if (ramp && size >= RoadWidths.STREET) size - 10 else size
    }
    private class Seg(val a: P, val b: P, val size: Int, val half: Double)
    /** Una strada che parte da un incrocio: verso dove va, e metà della sua larghezza. */
    private class Arm(val x: Double, val y: Double, val half: Double, val size: Int, val rank: Int)
    /** Dove finisce una strada: il punto, da dove arriva, e le altre strade che passano o finiscono lì. */
    private class End(val line: Line, val p: P, val from: P) { val arms = ArrayList<Arm>() }
    /** Un anello: centro, raggio della mezzeria, metà larghezza della strada e la sua grandezza. */
    private class Circle(val x: Double, val y: Double, val r: Double, val half: Double = 0.0, val size: Int = RoadWidths.STREET) {
        fun from(p: P) = sqrt((p.x - x) * (p.x - x) + (p.y - y) * (p.y - y))
    }

    /**
     * Tutte le forme entro [reachM] metri da [center] (gli spazi stretti entro [gapsM]). [route] è la linea del viaggio lì attorno, [sharp] la stessa
     * con gli spigoli dei dati e [ridden] divisa per grandezza di strada; [before] sono gli spazi riempiti nel disegno di prima; [seen] dice se
     * una stradina si disegna.
     */
    fun build(roads: List<DrawnRoad>, greens: List<Green>, center: LL, zoom: Double, reachM: Double, gapsM: Double, route: List<LL>,
              ridden: List<Ridden>, sharp: List<LL> = route, before: Slits? = null, between: List<List<LL>> = emptyList(), open: List<List<LL>> = emptyList(), seen: (DrawnRoad) -> Boolean = { true }): Shapes {
        val bare = open.map { it.map(::toXY) }
        val c = toXY(center)
        val mpd = Geo.metersPerDp(zoom, center.lat)
        finest = mpd * 0.7
        known = { abs(it.x - c.x) < reachM && abs(it.y - c.y) < reachM }
        val still = Geo.metersPerDp(STILL_ZOOM, center.lat)
        val lines = ArrayList<Line>()
        val passages = ArrayList<List<LL>>()
        val far = ArrayList<DrawnRoad>()
        for (r in roads) {
            if (r.size == RoadWidths.SERVICE && !seen(r)) continue
            val pts = r.points.map(::toXY)
            fun out(m: Double) = pts.maxOf { it.x } < c.x - m || pts.minOf { it.x } > c.x + m || pts.maxOf { it.y } < c.y - m || pts.minOf { it.y } > c.y + m
            if (out(reachM)) {
                // Un po' più in là le strade restano come nei dati: servono solo se la vista si sposta di colpo.
                if (r.size >= RoadWidths.STREET && !out(reachM * FAR_REACH)) far.add(r)
                continue
            }
            val half = RoadWidths.drawn(r, zoom) * mpd / 2
            // Un passaggio corto sotto le case, o sotto una porta della città, si disegna come il resto della strada, se no resterebbe spezzata in due.
            val short = r.tunnel && !r.ramp && pts.zipWithNext { a, b -> dist(a, b) }.sum() < PASSAGE_MAX_M && !under(pts, roads) && (r.size == RoadWidths.SERVICE || !longer(r, pts, roads))
            if (short && r.size == RoadWidths.SERVICE) passages.add(r.points)
            lines.add(Line(pts, r.size, half, r.half, r.tunnel && !short, bridge = r.bridge, ramp = r.ramp, quiet = r.quiet, layer = r.layer, road = if (short && r.size != RoadWidths.SERVICE) r.open() else r, still = RoadWidths.drawn(r, STILL_ZOOM) * still / 2))
        }
        val ours = ridden.map { Line(it.points.map(::toXY), it.size, RoadWidths.ridden.at(zoom) * mpd / 2, oneWay = false, ridden = true, still = RoadWidths.ridden.at(STILL_ZOOM) * still / 2) }
        val track = route.map(::toXY)
        val wedges = ArrayList<Shape>()
        val cuts = ArrayList<Cut>()
        val open = atTheEdge(inTheMiddle(lines.filter { !it.tunnel }, RoadWidths.edge(STILL_ZOOM) / 2 * still * GAP_EDGES * 2), wedges, cuts)
        val drawn = open.filter { it.size >= RoadWidths.STREET }
        // Dove il viaggio va dalla strada grande in quella piccola c'è la sua strada, che è più stretta del cuneo.
        wedges.removeAll { w -> w.points.map(::toXY).let { l -> val n = l.size / 2; listOf(mix(l[0], l[2 * n - 1], 0.5), mix(l[n - 1], l[n], 0.5)).all { p -> track.size > 1 && away(p, track) < TOUCH_M } } }
        val under = ArrayList<Circle>()
        val (rings, islands, circles) = rings(drawn, greens, zoom, mpd, track, under)
        val left = withoutTrip(open, sharp.map(::toXY), RoadWidths.ridden.at(zoom) * mpd / 2)
        val joints = (joints(left.filter { it.size >= RoadWidths.STREET }, drawn, open.filter { it.size == RoadWidths.SERVICE }, ours, zoom, mpd, circles, track, drawn.mapNotNull { l -> circle(l.points)?.takeIf { it.r > RING_MAX_M }?.let { rounded(l.points) }?.let { (c, r) -> Circle(c.x, c.y, r, l.half, l.size) } }, bare) +
            tips(left, open, lines.filter { it.tunnel }, c, reachM, RoadWidths.edge(zoom) / 2 * mpd) + tripEnds(open, ours, track, max(12.0, 14 * mpd)) + tapers(left, track, RoadWidths.ridden.at(zoom) * mpd / 2) +
            wedges + ArrayList<Shape>().also { out -> for (l in left) if (l.patch) ribbon(out, l.points, l.size, step = 2.0) { l.half } }).map { underBridges(it, open, ours) }.sortedBy { it.size }
        val (borders, mouths) = borders(left, open, ours, zoom, mpd, still)
        val openings = Openings(mouths, zoom, mpd)
        // Anche i pezzi in più di una strada che sbocca aprono il bordo, come lei.
        val opening = joints.mapNotNull { j -> if (j.with >= 0) null else openings.piece(j, ours) }
        val middles = between.map { it.map(::toXY) }
        val (gaps, slits) = gaps(left, ours, lines.filter { it.tunnel && it.ramp && it.size >= RoadWidths.STREET }, joints, openings, circles, c, still, mpd, gapsM, before?.takeIf { it.scale == kx }, middles + bare + besideRamps(left + ours))
        val rims = borders.flatMap { rims(it, mouths, joints + opening + gaps, left + ours, zoom, mpd) }
        val passing = passing(open, ours, circles, zoom, mpd)
        val railsOver = ArrayList<List<LL>>()
        val covered = ArrayList<Border>()
        val beside = underTheEdge(open, ours, under, zoom, mpd, railsOver, covered)
        overTheRing(under, open, ours, gaps, zoom, mpd, railsOver)
        val seams = uncovered(left, middles, RoadWidths.edge(zoom) / 2 * mpd)
        val strips = strips(left, ours, open.filter { it.ramp && it.bridge && it.size >= RoadWidths.STREET }, middles, passing, rims, zoom, mpd, still, seams, railsOver)
        val twins = twins(left, ours, open.filter { it.bridge && !it.ramp && it.size >= RoadWidths.STREET }, zoom, mpd, still, seams)
        return Shapes(rings, islands, joints, gaps, rails(left, open, ours, joints, gaps, passing, zoom, mpd, railsOver, seams, middles), passages, rims + twins + strips + covered, mouths,
            passing + beside + across(cuts, open, RoadWidths.edge(zoom) / 2 * mpd, RoadWidths.street.at(zoom) * mpd), (left + lines.filter { it.tunnel }).filter { it.size >= RoadWidths.STREET && !it.patch }.flatMap { l -> (if (l.tunnel) seen(l, open, middles, RoadWidths.edge(zoom) / 2 * mpd) else listOf(l.points)).map { l.road!!.along(it.map(::toLL)) } + (if (l.tunnel) entrances(l, open).map { l.road!!.along(it.map(::toLL)).open() } else emptyList()) } + far, bridges(left, open, zoom, mpd), railsOver, seams, slits)
    }

    /**
     * Una via o una stradina che passa tra due strade più grandi così vicine che lo spazio in mezzo si riempie: lì è asfalto loro, e ne prende la
     * grandezza e il colore (della più piccola delle due). Se no resterebbe una macchia più scura in mezzo. [room]: quanto è largo lo spazio che si riempie.
     */
    private fun inTheMiddle(roads: List<Line>, room: Double): List<Line> {
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        val cells = Cells<Triple<Line, P, P>>()
        for (l in roads) if (l.size >= RoadWidths.STREET && !l.ramp) l.points.zipWithNext { a, b -> if (dist(a, b) > 0.05) cells.add(a, b, l.still + room + l.still * 2, Triple(l, a, b)) }
        class Side(val line: Line, val x: Double, val y: Double, val far: Double, val dir: P)
        return roads.flatMap { l ->
            if (l.size > RoadWidths.STREET || steps(l.points, BORDER_STEP_M).first.none { cells.at(it).isNotEmpty() }) return@flatMap listOf(l)
            val (pts, at) = steps(l.points, 1.5)
            /** Dove le due carreggiate la coprono quasi: se ne vedrebbe solo una scheggia. */
            val covered = BooleanArray(pts.size)
            /** La strada grande che c'è da tutte e due le parti del punto [i], o niente. */
            fun around(i: Int): Line? {
                val p = pts[i]
                val t = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                val sides = cells.at(p).filter { (o) -> o.size > l.size && level(o) == level(l) }.mapNotNull { (o, a, b) ->
                    val u = toward(a, b)
                    val m = ((p.x - a.x) * u.x + (p.y - a.y) * u.y).coerceIn(0.0, dist(a, b))
                    val x = a.x + u.x * m - p.x; val y = a.y + u.y * m - p.y
                    val d = hypot(x, y)
                    val beside = abs(u.x * t.x + u.y * t.y) > SAME_ROAD
                    if (d < 0.3 || beside && d - o.still - l.still > room) null else Side(o, x / d, y / d, d - o.still - (if (beside) l.still else 0.0), u)
                }.sortedBy { it.far }
                val one = sides.firstOrNull() ?: return null
                val other = sides.firstOrNull { it.x * one.x + it.y * one.y < -0.8 && abs(it.dir.x * one.dir.x + it.dir.y * one.dir.y) > SAME_ROAD } ?: return null
                val beside = abs(one.dir.x * t.x + one.dir.y * t.y) > SAME_ROAD
                // Una via che attraversa tra due carreggiate un poco più lontane fa ancora parte dell'incrocio.
                if (!beside && one.far + other.far > room + (if (l.size == RoadWidths.STREET) l.still * 2 else 0.0)) return null
                covered[i] = beside && l.still * 2 + one.far + other.far < l.still * 2 * SLIVER
                return if (one.line.size <= other.line.size) one.line else other.line
            }
            val found = pts.indices.map(::around).toMutableList()
            // Un pezzetto che spunta appena tra due strade grandi, sotto cui passa prima e dopo: è in mezzo all'incrocio.
            val on = pts.map { p -> cells.at(p).filter { (o, a, b) -> o.size > l.size && level(o) == level(l) && away(p, a, b) < o.still }.maxByOrNull { it.first.size } }
            // Una stradina solo tra due carreggiate: se le due strade si allontanano, in mezzo c'è un'isola, e del loro colore la cancellerebbe.
            fun carriageways(a: Triple<Line, P, P>, b: Triple<Line, P, P>) = toward(a.second, a.third).let { u -> toward(b.second, b.third).let { v -> abs(u.x * v.x + u.y * v.y) > SAME_ROAD } }
            on.indices.filter { on[it] != null }.zipWithNext { a, b ->
                if (b - a > 1 && at[b] - at[a] < PEEK_M && (l.size > RoadWidths.SERVICE || carriageways(on[a]!!, on[b]!!)))
                    for (i in a..b) if (found[i] == null) found[i] = listOf(on[a]!!.first, on[b]!!.first).minByOrNull { it.size }
            }
            val out = ArrayList<Line>()
            var from = 0
            var k = 0
            while (k < pts.size) {
                if (found[k] == null) { k++; continue }
                val first = max(0, k - 1)
                while (k < pts.size && found[k] != null) k++
                val last = min(pts.size - 1, k)
                // Deve andare da una carreggiata all'altra: una che ci corre in mezzo, o finisce lì, è una strada a parte.
                fun touches(i: Int) = cells.at(pts[i]).any { (o, a, b) -> o.size > l.size && away(pts[i], a, b) < o.still }
                /** Finisce in mezzo, ma da lì ne parte un'altra uguale: nei dati la via che attraversa può essere in due pezzi. */
                fun halfway(i: Int) = (i == 0 || i == pts.size - 1) && l.size == RoadWidths.STREET && !covered[i.coerceIn(1, pts.size - 2)] &&
                    cells.at(pts[i]).any { (o) -> o !== l && o.size == l.size && (dist(o.points.first(), pts[i]) < TOUCH_M || dist(o.points.last(), pts[i]) < TOUCH_M) }
                fun ends(i: Int) = touches(i) || halfway(i)
                if (at[last] - at[first] > MIDDLE_M || (!ends(first) || !ends(last)) && (first + 1 until last).none { covered[it] }) continue
                val big = found[(first + 1..last - 1).firstOrNull { found[it] != null } ?: last] ?: found[first]!!
                if (first > from) out.add(l.along(pts.subList(from, first + 1), false to false))
                val road = DrawnRoad(pts.subList(first, last + 1).map(::toLL), big.size, half = true, ramp = false, tunnel = false, private = false, bridge = l.bridge, layer = l.layer)
                out.add(Line(pts.subList(first, last + 1), big.size, l.half, oneWay = true, bridge = l.bridge, layer = l.layer, road = road, patch = true, still = l.still))
                from = last
            }
            if (out.isEmpty()) return@flatMap listOf(l)
            if (from < pts.size - 1) out.add(l.along(pts.subList(from, pts.size), false to false))
            out
        }
    }

    /**
     * Una strada grande che finisce tra due più piccole, o contro una che passa, si ferma al loro ciglio: se arrivasse fino in mezzo, come nei
     * dati, ci lascerebbe sopra un pezzo del suo colore. Dove va avanti dritta in una più piccola si stringe piano (vedi [tips]).
     */
    private fun atTheEdge(roads: List<Line>, wedges: MutableList<Shape>, cuts: MutableList<Cut>): List<Line> {
        val cells = Cells<Triple<Line, P, P>>()
        for (l in roads) if (l.size >= RoadWidths.STREET) l.points.zipWithNext { a, b -> if (dist(a, b) >= 0.3) cells.add(a, b, TOUCH_M, Triple(l, a, b)) }
        return roads.map { l ->
            if (l.size <= RoadWidths.STREET || l.bridge) return@map l
            /** Quanto accorciarla in fondo a [p], o niente se lì non finisce così. */
            fun over(p: List<P>): Double? {
                val end = p.last()
                val back = toward(end, p.lastOrNull { dist(it, end) > 2 } ?: return null)
                val arms = cells.at(end).filter { (o, a, b) -> o !== l && away(end, a, b) < TOUCH_M }.flatMap { (o, a, b) ->
                    val u = toward(a, b)
                    listOfNotNull(if (dist(end, b) > TOUCH_M) Arm(u.x, u.y, o.half, o.size, o.rank) else null, if (dist(end, a) > TOUCH_M) Arm(-u.x, -u.y, o.half, o.size, o.rank) else null)
                }
                val under = l.ramp && arms.none { it.rank == l.rank }
                if (!under && arms.any { it.rank >= l.rank }) return null
                val turns = arms.map { atan2(back.x * it.y - back.y * it.x, back.x * it.x + back.y * it.y) }
                val passes = arms.any { a -> arms.any { b -> a.x * b.x + a.y * b.y < -TIP_PASSES } }
                // Una rampa sta sotto: si accorcia solo perché non spunti dall'altra parte di una strada che passa.
                if (under && !passes) return null
                val ahead = arms.zip(turns).filter { (_, turn) -> cos(turn) < -TIP_STRAIGHT }
                if (if (ahead.isEmpty()) turns.none { it > 0 } || turns.none { it < 0 } else !passes && ahead.any { (a) -> l.half > a.half * 1.15 }) return null
                // Si accorcia finché tutti e due gli spigoli restano sotto le altre: in mezzo non deve aprirsi niente.
                val others = cells.at(end).map { it.first }.filter { o -> o !== l && away(end, o.points) < TOUCH_M }.distinct()
                val (pts, at) = steps(p.reversed(), 0.5)
                var m = 0.0
                for (i in 1 until pts.size) {
                    if (at[i] > l.half * 3) break
                    val d = toward(pts[i - 1], pts[i])
                    if (intArrayOf(1, -1).all { side -> P(pts[i].x - d.y * l.half * side, pts[i].y + d.x * l.half * side).let { q -> others.any { o -> away(q, o.points) < o.half - 0.2 } } }) m = at[i]
                    else if (m > 0) break
                }
                // Se arriva di sbieco ed è più larga di quella che passa, uno spigolo spunterebbe dall'altra parte: si stringe prima.
                val thin = arms.maxOf { it.half }
                if (m == 0.0 && passes && l.half > thin * 1.1) {
                    val most = min(max(TAPER_M, (l.half - thin) * 5), at.last() / 2)
                    val path = pts.indices.filter { at[it] <= most }.map { pts[it] }
                    if (path.size > 2) {
                        ribbon(wedges, path, l.size, ramp = l.ramp) { d -> thin * 0.95 + (l.half - thin * 0.95) * ease(d / at[path.size - 1]) }
                        if (!l.ramp) cells.at(end).filter { (o, a, b) -> o !== l && away(end, a, b) < TOUCH_M }.maxByOrNull { (o) -> o.half }?.let { (o, a, b) -> cuts.add(Cut(end, back, l.half, o, toward(a, b))) }
                        // Un po' una sull'altra, se no in curva tra le due si apre una crepa.
                        return max(0.0, at[path.size - 1] - 2)
                    }
                }
                return m
            }
            val first = over(l.points.reversed())
            val last = over(l.points)
            if (first == null && last == null) return@map l
            val length = l.points.zipWithNext { a, b -> dist(a, b) }.sum()
            l.along(trimmed(trimmed(l.points, min(last ?: 0.0, length / 3)).reversed(), min(first ?: 0.0, length / 3)).reversed(), (first != null) to (last != null))
        }
    }

    /**
     * Dove una strada entra di fianco in quella del viaggio e ci finisce sotto, il suo lato di fuori può sporgere ancora un poco: si stringe piano,
     * se no il bordo farebbe un gradino.
     */
    private fun tapers(left: List<Line>, trip: List<P>, half: Double): List<Shape> {
        if (trip.size < 2) return emptyList()
        val out = ArrayList<Shape>()
        val (pts, at) = steps(trip, 1.5)
        for (l in left) for (last in booleanArrayOf(false, true)) {
            if (l.size < RoadWidths.STREET) continue
            val path = if (last) l.points else l.points.reversed()
            val p = path.last()
            val u = toward(path.lastOrNull { dist(it, p) > 2 } ?: path[0], p)
            val k = pts.indices.minByOrNull { dist(pts[it], p) }!!
            val t = toward(pts[max(0, k - 1)], pts[min(pts.size - 1, k + 1)])
            val way = if (t.x * u.x + t.y * u.y > 0) 1 else -1
            if (dist(pts[k], p) > half || abs(t.x * u.x + t.y * u.y) < SAME_ROAD) continue
            // Oppure finisce proprio lì, e il viaggio, che arriva da un'altra parte, prosegue al suo posto.
            if (!(if (last) l.goesOn.second else l.goesOn.first) && (dist(pts[k], p) > TOUCH_M * 2 || (if (way > 0) at.last() - at[k] else at[k]) < TAPER_M ||
                    left.any { o -> o !== l && listOf(o.points, o.points.asReversed()).any { q -> dist(q[0], p) < TOUCH_M && toward(q[0], q[1]).let { it.x * u.x + it.y * u.y } > 0.5 } })) continue
            for (side in intArrayOf(1, -1)) {
                val beside = ((p.x - pts[k].x) * -t.y + (p.y - pts[k].y) * t.x) * side + l.half
                val more = beside - half
                if (more < 0.2) continue
                val length = max(TAPER_M, more * 8)
                // Comincia sotto la strada che entra: se no in mezzo resterebbe un filo scuro.
                val from = P(p.x - u.x, p.y - u.y)
                val edge = (l.half - 0.1) * side * way
                val outer = arrayListOf(P(from.x - u.y * edge, from.y + u.x * edge))
                val inner = arrayListOf(from)
                var i = k
                while (i in pts.indices && abs(at[i] - at[k]) <= length) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    val off = (half + more * (1 - ease(abs(at[i] - at[k]) / length)) - 0.1) * side
                    outer.add(P(pts[i].x - d.y * off, pts[i].y + d.x * off))
                    inner.add(pts[i])
                    i += way
                }
                if (outer.size > 2) out.add(Shape((outer + inner.reversed() + outer[0]).map(::toLL), l.size, ramp = l.ramp))
            }
        }
        return out
    }

    /**
     * Le strade senza il tratto che si percorre: quello lo disegna la strada del viaggio, che ha un'altra larghezza e curve più tonde. Tutte e due
     * insieme farebbero gradini e scaglie sul bordo. Quelle che restano entrano un po' sotto la strada del viaggio, così in mezzo non c'è un filo.
     */
    private fun withoutTrip(roads: List<Line>, trip: List<P>, half: Double): List<Line> {
        if (trip.size < 2) return roads
        val cells = Cells<Pair<P, P>>()
        trip.zipWithNext { a, b -> if (dist(a, b) > 0.05) cells.add(a, b, UNDER_M, a to b) }
        return roads.flatMap { l ->
            if (l.size < RoadWidths.STREET) return@flatMap listOf(l)
            val (pts, at) = steps(l.points, 2.0)
            val away = DoubleArray(pts.size) { Double.MAX_VALUE }
            for (i in pts.indices) {
                // In uno spigolo vale la direzione di prima o quella di dopo: quella in mezzo non è di nessuna delle due.
                val ways = listOfNotNull(if (i > 0) toward(pts[i - 1], pts[i]) else null, if (i < pts.size - 1) toward(pts[i], pts[i + 1]) else null)
                for ((a, b) in cells.at(pts[i])) if (toward(a, b).let { t -> ways.any { abs(it.x * t.x + it.y * t.y) > SAME_ROAD } }) away[i] = min(away[i], away(pts[i], a, b))
            }
            val on = BooleanArray(pts.size) { away[it] < TOUCH_M }
            if (on.none { it }) return@flatMap listOf(l)
            // Se si scosta appena e poi torna è sempre lei: i punti del percorso non sono proprio quelli della mappa.
            pts.indices.filter { on[it] }.zipWithNext { p, q -> if ((p + 1 until q).all { away[it] < UNDER_M }) on.fill(true, p, q) }
            for (i in pts.indices) if (away[i] < UNDER_M && ((0..i).all { away[it] < UNDER_M } || (i until pts.size).all { away[it] < UNDER_M })) on[i] = true
            // Una rampa più larga che finisce qui di fianco: da dove sporgerebbe dall'altra parte non serve più.
            val wider = l.ramp && l.half > half
            if (wider) for (way in listOf(pts.indices, pts.indices.reversed())) if (on[way.first]) way.takeWhile { away[it] < l.half - half + 0.3 }.forEach { on[it] = true }
            if (on.all { it }) return@flatMap emptyList()
            val out = ArrayList<Line>()
            var k = 0
            var from = 0
            fun keep(to: Int) {
                // Un pezzetto sotto la strada del viaggio, dalla parte in cui ci si attacca: fin dove le sta tutto sotto, se no in fondo ne spunta uno spigolo.
                fun lap(start: Int, towards: IntProgression): Int {
                    val inside = towards.takeWhile { abs(at[it] - at[start]) < LAP_UNDER_MAX_M }
                    // Una rampa più larga si ferma prima di arrivare in mezzo, se no sporgerebbe dall'altra parte. Da questa si stringe: vedi [tapers].
                    if (wider) inside.firstOrNull { abs(at[it] - at[start]) >= LAP_UNDER_M && away[it] < l.half - half + 0.3 }?.let { return it }
                    return inside.firstOrNull { abs(at[it] - at[start]) >= LAP_UNDER_M && (away[it] < LAP_CLOSE_M || away[it] + l.half < half) }
                        ?: inside.filter { abs(at[it] - at[start]) >= LAP_UNDER_M }.minByOrNull { away[it] } ?: towards.last
                }
                val a = if (from == 0) 0 else lap(from, from downTo 0)
                val z = if (to == pts.size - 1) to else lap(to, to until pts.size)
                if (z > a) out.add(l.along(pts.subList(a, z + 1), (a > 0 || l.goesOn.first) to (z < pts.size - 1 || l.goesOn.second)))
            }
            while (k < pts.size) {
                if (!on[k]) { k++; continue }
                val first = k
                while (k < pts.size && on[k]) k++
                // Una strada che attraversa di sbieco, o ci arriva di fianco, le sta addosso per poco: resta intera.
                if (at[k - 1] - at[first] < SAME_ROAD_M && !(wider && (first == 0 || k == pts.size))) continue
                if (first > from) keep(first)
                from = k - 1
            }
            if (from < pts.size - 1) keep(pts.size - 1)
            out
        }
    }

    /** true se la strada [p] passa sotto una strada: quella è una galleria vera, e resta sbiadita. */
    private fun under(p: List<P>, roads: List<DrawnRoad>): Boolean = roads.any { r ->
        r.size >= RoadWidths.STREET && !r.tunnel && r.points.map(::toXY).zipWithNext().any { (a, b) ->
            p.zipWithNext().any { (c, d) ->
                fun side(o: P, u: P, v: P) = (u.x - o.x) * (v.y - o.y) - (u.y - o.y) * (v.x - o.x)
                side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0
            }
        }
    }

    /** true se la galleria [r] va avanti in un'altra: è un pezzo di una più lunga. */
    private fun longer(r: DrawnRoad, p: List<P>, roads: List<DrawnRoad>): Boolean = roads.any { o ->
        o !== r && o.tunnel && o.points.map(::toXY).let { q -> away(p[0], q) < TOUCH_M || away(p.last(), q) < TOUCH_M }
    }

    // --- Estremità ---

    /**
     * Le estremità delle strade. Lo stile le disegna dritte, perché una punta tonda è larga come la sua strada: dove ne incontra una più stretta
     * sporgerebbe dall'altra parte. La punta tonda si aggiunge qui solo dove serve: in fondo alle strade chiuse, e dove un pezzo di
     * strada continua in un altro largo uguale. Se va avanti in una strada più stretta si stringe piano; se ci finisce contro si ferma al suo ciglio.
     */
    private fun tips(left: List<Line>, lines: List<Line>, tunnels: List<Line>, c: P, reach: Double, edge: Double): List<Shape> {
        val ends = left.filter { it.size >= RoadWidths.STREET }.flatMap { l ->
            val p = l.points
            listOfNotNull(if (l.goesOn.first) null else End(l, p[0], p.firstOrNull { dist(it, p[0]) > 0.3 } ?: p[0]),
                if (l.goesOn.second) null else End(l, p.last(), p.lastOrNull { dist(it, p.last()) > 0.3 } ?: p.last()))
        }.filter { e ->
            // All'ingresso di una galleria la strada non finisce: va avanti sotto. Nemmeno poco prima, se no il tondo spunterebbe di là.
            abs(e.p.x - c.x) < reach && abs(e.p.y - c.y) < reach && e.from !== e.p &&
                tunnels.none { t -> t.size == e.line.size && min(dist(t.points[0], e.p), dist(t.points.last(), e.p)) < max(TOUCH_M, e.line.half) }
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
        // Se invece finisce contro una strada che passa di traverso, si ferma al suo ciglio. Una stradina che le torna indietro di fianco non passa.
        val across = turns.filter { (turn) -> abs(cos(turn)) < TIP_STRAIGHT }
        val passes = across.any { (_, a) -> across.any { (_, b) -> a.x * b.x + a.y * b.y < -TIP_PASSES } }
        val ahead = turns.filter { (turn, a) -> !passes && -h * cos(turn) > a.half * 1.15 }.maxWithOrNull(compareBy({ it.second.half }, { abs(it.first) }))
        if (turns.isEmpty()) return listOf(shape(disc, false))
        // Un incrocio intero di strade più strette, una anche dritta davanti: l'asfalto c'è già, e la punta sarebbe una macchia dell'altro colore.
        if (passes && turns.any { (turn) -> cos(turn) < -TIP_STRAIGHT }) return emptyList()
        if (ahead != null) return ArrayList<Shape>().apply {
            val (turn, a) = ahead
            val wide = -h * cos(turn)
            // Se gira, la punta riempie lo spigolo di fuori. Dritta, sarebbe un tondo in mezzo alla strada.
            if (cos(turn) > -TIP_STRAIGHT) add(shape(before(turn, a, wide, disc), false))
            val road = follow(a, max(4 * (wide - a.half), h)) ?: return@apply
            val length = road.zipWithNext { p, q -> dist(p, q) }.sum()
            // Comincia un poco prima, nella direzione di questa: se la stradina parte storta, dalla parte di fuori resterebbe una crepa.
            val lead = max(1.5, finest * 3)
            val first = P(e.p.x + back.x * lead, e.p.y + back.y * lead)
            if (length > h * 0.5) ribbon(this, listOf(first) + road, e.line.size, ramp = e.line.ramp) { m -> wide + (side(a) - wide) * ease((m - lead) / length) }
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
     * grande si ridisegna sopra, e l'incrocio è come tutti gli altri. Se il viaggio le passa sopra con un ponte resta com'è. Un ponte che passa sopra
     * al viaggio si ridisegna sempre, anche se è di una strada più piccola.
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
            for (o in roads) if (o.size >= RoadWidths.STREET && (!o.ramp || o.bridge) && !o.tunnel) for (k in 1 until o.points.size) {
                val a = o.points[k - 1]; val b = o.points[k]
                if (max(a.x, b.x) < x0 - PASS_END_M || min(a.x, b.x) > x1 + PASS_END_M || max(a.y, b.y) < y0 - PASS_END_M || min(a.y, b.y) > y1 + PASS_END_M) continue
                val i = pts.indices.minByOrNull { away(pts[it], a, b) }!!
                // In fondo a questo tratto la linea sta già girando sulla strada più grande.
                if (away(pts[i], a, b) > if (i == 0 || i == last) PASS_END_M else PASS_STEP_M) continue
                val d = when { i < 3 -> toward(pts[min(last, 3)], pts[min(last, 8)]); i > last - 3 -> toward(pts[max(0, last - 8)], pts[max(0, last - 3)]); else -> toward(pts[max(0, i - 4)], pts[min(last, i + 4)]) }
                val u = toward(a, b)
                val sin = abs(d.x * u.y - d.y * u.x)
                // Il viaggio viene da una rampa, che sta sotto a tutte le strade in cui entra?
                val ramp = !o.ramp && o.size <= r.size && pts[(if (i > last / 2) i - PASS_BACK else i + PASS_BACK).coerceIn(0, last)].let { p -> roads.filter { it.size == r.size }.minByOrNull { away(p, it.points) } }?.ramp == true
                val bridge = (o.ramp || o.size <= r.size) && !ramp && o.bridge
                if (!o.ramp && o.size <= r.size && !ramp && !bridge || sin < if (ramp) RAMP_ASIDE else PASS_ASIDE) continue
                val t = ((pts[i].x - a.x) * u.x + (pts[i].y - a.y) * u.y).coerceIn(0.0, dist(a, b))
                val q = P(a.x + u.x * t, a.y + u.y * t)
                if (done.any { (size, p) -> size == o.size && dist(p, q) < PASS_END_M }) continue
                // L'altezza della strada del viaggio: quella che va come lui. Quel che passa sopra può essere fatto di più pezzi, e il pezzo dopo non è sotto.
                val under = roads.filter { l -> l !== o && l.size <= r.size && (1 until l.points.size).any { e -> away(q, l.points[e - 1], l.points[e]) < PASS_STEP_M * 2 && alike(toward(l.points[e - 1], l.points[e]), d) } }.maxOfOrNull(::level) ?: 0
                if (level(o) < under || bridge && level(o) == under) continue
                // In una rotonda nessuna strada passa dritta sopra l'altra, se non con un ponte.
                if (level(o) <= under && circles.any { it.from(q) < it.r + it.half + 2 }) continue
                // Fin dove arriva una via che sbocca lì di fianco sulla strada del viaggio, e che si disegna sopra a tutte le altre.
                val most = (r.half + edge + street / 2 + o.half * sqrt(1 - sin * sin)) / sin
                val near = roads.filter { it.size == o.size }.flatMap { l -> l.points.zipWithNext { p, s -> Seg(p, s, l.size, l.half) } }
                // Una strada che qui finisce non passa: ci passa sopra il viaggio.
                val on = along(near, q, u, most, o.size)?.takeIf { it.length > most * 0.9 } ?: continue
                val back = along(near, q, P(-u.x, -u.y), most, o.size)?.takeIf { it.length > most * 0.9 } ?: continue
                // Dove il viaggio arriva da questa strada, o la prende, resta larga come quella del viaggio: se no finirebbe con un gradino.
                fun apart(l: List<P>) = steps(l, PASS_STEP_M).let { (all, at) ->
                    fun shared(j: Int) = ours.any { w -> w.size == o.size && (1 until w.points.size).any { e -> away(all[j], w.points[e - 1], w.points[e]) < TOUCH_M && alike(toward(w.points[e - 1], w.points[e]), toward(all[j - 1], all[j])) } }
                    // Da lì fino in fondo: vicino all'incrocio la linea che gira le passa accanto comunque.
                    val along = (all.size - 1 downTo 1).takeWhile(::shared).lastOrNull()?.takeIf { it < all.size - PASS_SHARED }
                    if (along == null) return@let l
                    out.add(Shape(all.map(::toLL), o.size, wide = r.half * 2 / street, over = ramp || bridge))
                    all.filterIndexed { j, _ -> at[j] <= at[along] }
                }
                // Se poco più in là questa strada passa sotto un ponte, ci si ferma prima: ripassata fin lì lo cancellerebbe.
                val bridges = roads.filter { b -> b !== o && b.bridge && level(b) > level(o) && b.points.minOf { it.x } < q.x + most * 2 && b.points.maxOf { it.x } > q.x - most * 2 && b.points.minOf { it.y } < q.y + most * 2 && b.points.maxOf { it.y } > q.y - most * 2 }
                fun until(l: List<P>) = if (bridges.isEmpty()) l else steps(l, 1.0).first.let { all -> all.takeWhile { p -> bridges.none { away(p, it.points) < it.half + o.half + edge } }.ifEmpty { all.take(1) } }
                // Tutta sotto un altro ponte non se ne ripassa niente, e si guarda quello: di un punto solo la mappa non saprebbe che fare.
                val again = until(apart(back.points)).reversed() + until(apart(on.points)).drop(1)
                if (again.size < 2) continue
                done.add(o.size to q)
                out.add(Shape(again.map(::toLL), o.size, wide = o.half * 2 / street, over = ramp || bridge))
            }
        }
        return out
    }

    /**
     * Una rotonda sotto un viadotto si vede anche attraverso di lui, quando il viaggio ci gira (vedi [rings]). Perché si capisca che il viadotto le
     * passa sopra, e che lì non c'è un incrocio, i suoi bordi continuano sopra l'anello. [gaps]: dove due ponti sono una strada sola non c'è bordo.
     */
    private fun overTheRing(under: List<Circle>, roads: List<Line>, ours: List<Line>, gaps: List<Shape>, zoom: Double, mpd: Double, rails: MutableList<List<LL>>) {
        if (under.isEmpty()) return
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        for (c in under) {
            val reach = c.r + c.half
            val bridges = roads.filter { o -> o.bridge && o.size >= RoadWidths.STREET && away(P(c.x, c.y), o.points) < reach + o.half }
            val filled = gaps.map { it.points.map(::toXY) }.filter { g -> g.any { c.from(it) < reach * 2 } }
            for (o in bridges) for (side in intArrayOf(-1, 1)) {
                val (pts, _) = steps(o.points, 1.0)
                val run = ArrayList<P>()
                fun close() { if (run.size > BESIDE_STEPS) rails.add(run.map(::toLL)); run.clear() }
                for ((i, p) in pts.withIndex()) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    val q = P(p.x - d.y * side * (o.half + edge / 2), p.y + d.x * side * (o.half + edge / 2))
                    if (c.from(q) < reach + edge * 2 && ours.none { away(q, it.points) < it.half * 0.7 } && bridges.none { it !== o && away(q, it.points) < it.half } && filled.none { inside(q, it) }) run.add(q) else close()
                }
                close()
            }
        }
    }

    /**
     * Dove il viaggio corre accanto a un viadotto, un poco sotto: la sua strada, più larga e disegnata sopra a tutte, ne coprirebbe il bordo, e
     * sembrerebbe che il viadotto e lei siano la stessa strada. Lì il viadotto si ripassa sopra, con il suo bordo in [rails]. Se invece il viaggio gli sta
     * proprio sotto la sua strada resta in vista, con il suo bordo in [own]: se no la linea sembrerebbe correre sul viadotto.
     */
    private fun underTheEdge(roads: List<Line>, ours: List<Line>, under: List<Circle>, zoom: Double, mpd: Double, rails: MutableList<List<LL>>, own: MutableList<Border>): List<Shape> {
        val out = ArrayList<Shape>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val route = RoadWidths.route.at(zoom) * mpd / 2
        val street = RoadWidths.street.at(zoom) * mpd
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        fun Line.near(p: P, room: Double) = points.minOf { it.x } < p.x + room && points.maxOf { it.x } > p.x - room && points.minOf { it.y } < p.y + room && points.maxOf { it.y } > p.y - room
        val bridges = roads.filter { it.bridge && it.size >= RoadWidths.STREET }
        /** Un tratto della strada del viaggio, passo per passo. */
        class Ridden(val r: Line, val pts: List<P>, val hides: IntArray, val close: BooleanArray)
        val all = ArrayList<Ridden>()
        for (r in ours) {
            val (pts, _) = steps(r.points, PASS_STEP_M)
            /** Da che parte sta il viadotto dove il suo bordo finirebbe sotto alla linea colorata: 1 a sinistra, -1 a destra, 0 dove non succede. */
            val hides = IntArray(pts.size)
            /** Dove il viadotto è abbastanza vicino da toccare la strada del viaggio. */
            val close = BooleanArray(pts.size)
            for (o in bridges) {
                val room = o.half + r.half + edge
                if (pts.none { o.near(it, room) }) continue
                /** Il punto del viadotto accanto a ogni passo, da che parte sta e quanto dista: dove il suo bordo si ripassa, o dove finirebbe sotto alla linea. */
                class Foot(val q: P, val far: Double, val side: Int, val hidden: Boolean)
                val feet = arrayOfNulls<Foot>(pts.size)
                for ((i, p) in pts.withIndex()) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    val k = if (o.near(p, room)) (1 until o.points.size).minByOrNull { away(p, o.points[it - 1], o.points[it]) }!! else 0
                    if (k == 0) continue
                    val a = o.points[k - 1]; val u = toward(a, o.points[k])
                    val far = away(p, a, o.points[k])
                    if (far > room || !alike(u, d)) continue
                    close[i] = true
                    val along = (p.x - a.x) * u.x + (p.y - a.y) * u.y
                    val ground = roads.filter { l -> l !== o && (1 until l.points.size).any { away(p, l.points[it - 1], l.points[it]) < TOUCH_M && alike(toward(l.points[it - 1], l.points[it]), d) } }.maxOfOrNull(::level)
                    if (ground == null || ground >= level(o) || bridges.any { level(it) > level(o) && it.near(p, room) && away(p, it.points) < it.half + room }) continue
                    // Oltre la fine del viadotto il bordo piegherebbe verso l'ultimo punto: non c'è più niente da ripassare.
                    val over = if (k == 1 && along < 0) -along else if (k == o.points.size - 1) max(0.0, along - dist(a, o.points[k])) else 0.0
                    val q = P(a.x + u.x * along, a.y + u.y * along)
                    val hidden = far < o.half + edge / 2 + route
                    // La strada del viaggio invece tiene il suo bordo ancora un poco, se quella accanto continua a terra: lì comincia la riga tra le due.
                    if (over > 0 && !(hidden && over < RIM_TAPER_M && roads.any { l -> l !== o && l.near(q, TOUCH_M) && away(q, l.points) < TOUCH_M && level(l) < level(o) })) continue
                    // Se il viadotto sporge appena da sotto alla strada del viaggio non c'è niente da dividere.
                    if (hidden && far + o.half - r.half < edge * STRIP_SEEN) continue
                    // Sopra una rotonda in cui il viaggio gira non si ripassa: la nasconderebbe (vedi [overTheRing]).
                    if (under.any { if (hidden) it.from(p) < it.r + it.half + r.half else it.from(q) < it.r + it.half + o.half / 2 }) continue
                    feet[i] = Foot(q, far, if ((q.y - p.y) * d.x - (q.x - p.x) * d.y > 0) 1 else -1, hidden)
                }
                var i = 0
                while (i < pts.size) {
                    if (feet[i]?.hidden != false) { feet[i]?.let { hides[i] = it.side }; i++; continue }
                    val from = i
                    while (i < pts.size && feet[i]?.hidden == false) i++
                    // Un pezzetto accanto a dove il bordo non si vedrebbe fa come lui: se no la riga passerebbe dall'uno all'altro per pochi metri.
                    if ((i - from) * PASS_STEP_M < BESIDE_M && (feet.getOrNull(from - 1) != null || feet.getOrNull(i) != null)) { for (k in from until i) hides[k] = feet[k]!!.side; continue }
                    // Solo la metà verso il viaggio: dall'altra parte coprirebbe la riga tra questo ponte e quello accanto.
                    val on = (from until i).filter { k -> k == from || dist(feet[k - 1]!!.q, feet[k]!!.q) >= 0.1 }
                    val axis = on.map { k -> mix(feet[k]!!.q, pts[k], o.half / 2 / feet[k]!!.far) }
                    val rim = on.map { k -> mix(feet[k]!!.q, pts[k], (o.half + edge / 2) / feet[k]!!.far) }
                    // Dove a questo ponte se ne unisce un altro il bordo si apre, se no taglierebbe in due l'asfalto: lì accanto al viaggio c'è l'altro.
                    val others = if (axis.size > BESIDE_STEPS) bridges.filter { it !== o && level(it) >= level(o) } else emptyList()
                    val bare = rim.map { p -> others.none { it.near(p, it.half) && away(p, it.points) < it.half } }
                    var a = 0
                    while (a < rim.size) {
                        if (!bare[a]) { a++; continue }
                        var to = a
                        while (to < rim.size && bare[to]) to++
                        if (to - a > BESIDE_STEPS) {
                            out.add(Shape(axis.subList(a, to).map(::toLL), o.size, wide = o.half / street, over = true))
                            rails.add(rim.subList(a, to).map(::toLL))
                        }
                        a = to
                    }
                }
            }
            all.add(Ridden(r, pts, hides, close))
        }
        // Lì la strada del viaggio, che sta sopra, ha il suo bordo: se no sembrerebbe di essere sul viadotto.
        for (e in all) {
            val r = e.r; val pts = e.pts; val hides = e.hides
            /** Vero dove il bordo deve finire a punta: il viadotto continua sopra, e il tratto dopo del viaggio non ha un bordo suo. */
            fun ends(k: Int, at: P) = if (k in pts.indices) e.close[k] else all.none { o -> o !== e && o.pts.indices.any { o.hides[it] != 0 && dist(o.pts[it], at) < PASS_STEP_M } }
            var i = 0
            while (i < pts.size) {
                if (hides[i] == 0) { i++; continue }
                val a = i
                while (i < pts.size && hides[i] == hides[a]) i++
                val z = i - 1
                if (z - a < BESIDE_STEPS) continue
                fun line(off: (Int) -> Double) = (a..z).map { k ->
                    val d = toward(pts[max(0, k - 1)], pts[min(pts.size - 1, k + 1)])
                    toLL(P(pts[k].x - d.y * hides[a] * off(k), pts[k].y + d.x * hides[a] * off(k)))
                }
                // Dove il viadotto si allontana il bordo c'è già e continua intero; dove passa sopra finisce a punta.
                val first = ends(a - 1, pts[a]); val last = ends(z + 1, pts[z])
                fun full(k: Int) = min(if (first) k - a else pts.size, if (last) z - k else pts.size).let { (1 - it * PASS_STEP_M / RIM_TAPER_M).coerceIn(0.0, 1.0) }.let { 1 - it * it }
                own.add(Border(line { r.half * 0.6 }, line { r.half }, line { r.half + edge * full(it) }, RIDDEN, r.size))
            }
        }
        return out
    }

    /**
     * Le strade che passano davanti a una più grande che ci finisce contro di sbieco (vedi [atTheEdge]), ripassate sopra la sua punta: si ferma al
     * loro ciglio, anche in curva come attorno a una rotonda.
     */
    private fun across(cuts: List<Cut>, roads: List<Line>, edge: Double, street: Double): List<Shape> = cuts.mapNotNull { c ->
        val most = (c.half + edge + c.over.half * abs(c.dir.x * c.back.x + c.dir.y * c.back.y)) / max(0.3, abs(c.dir.x * c.back.y - c.dir.y * c.back.x))
        if (!c.over.bridge && roads.any { it.bridge && away(c.p, it.points) < most + it.half }) return@mapNotNull null
        val near = roads.filter { it.size == c.over.size }.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        val (on, back) = listOf(1, -1).map { v -> along(near, c.p, P(c.dir.x * v, c.dir.y * v), most, c.over.size)?.takeIf { it.length > most * 0.9 } ?: return@mapNotNull null }
        Shape((back.points.reversed() + on.points.drop(1)).map(::toLL), c.over.size, wide = c.over.half * 2 / street)
    }

    /** Dove il viaggio comincia e dove finisce la strada torna piano alla sua larghezza, se va avanti; se è chiusa, finisce tonda. */
    private fun tripEnds(roads: List<Line>, ours: List<Line>, route: List<P>, over: Double): List<Shape> {
        val out = ArrayList<Shape>()
        if (route.size < 2) return out
        for ((l, path) in listOf(ours.firstOrNull() to route, ours.lastOrNull() to route.reversed())) {
            val r = l ?: continue
            val p = path[0]
            val dir = toward(path.firstOrNull { dist(it, p) > 4 } ?: path.last(), p)
            /** Comincia un po' prima, sotto la strada del viaggio: se no tra le due resterebbe una fessura scura. */
            fun from(points: List<P>, length: Double) = listOf(P(p.x - dir.x * TOUCH_M, p.y - dir.y * TOUCH_M)) + startingAt(p, points, 0.0, length)
            val near = roads.filter { o -> o.points.minOf { it.x } < p.x + over && o.points.maxOf { it.x } > p.x - over && o.points.minOf { it.y } < p.y + over && o.points.maxOf { it.y } > p.y - over }
            val segs = near.flatMap { o -> o.points.zipWithNext { a, b -> Seg(a, b, o.size, o.half) } }
            val road = listOf(r.size, RoadWidths.SERVICE).firstNotNullOfOrNull { along(segs, p, dir, over, it) }
            fun round(p: P) = Shape((0..TIP_POINTS).map { k -> (2 * PI * k / TIP_POINTS).let { toLL(P(p.x + r.half * cos(it), p.y + r.half * sin(it))) } }, r.size)
            if (road != null && road.length > 2) {
                val end = road.points.last()
                if (road.half < r.half && road.length < (r.half - road.half) * SHORT_END) {
                    // Finisce subito: stringersi in pochi metri farebbe una punta. Resta larga fino in fondo.
                    ribbon(out, from(road.points, road.length), r.size, over = true, with = RIDDEN) { r.half }
                    if (near.count { o -> o.points.any { dist(it, end) < TOUCH_M } } < 2) out.add(round(end))
                } else {
                    // Se lì accanto c'è una strada che di solito la copre, resta sopra finché le due non si separano: se no si vedrebbe un gradino.
                    val rank = near.filter { it.size == r.size && away(p, it.points) < TOUCH_M }.maxOfOrNull { it.rank } ?: r.rank
                    val above = roads.filter { it.rank > rank }
                    fun covered(q: P) = above.any { o -> away(q, o.points) < o.half + road.half }
                    val longer = if (!covered(end)) road else along(roads.flatMap { o -> o.points.zipWithNext { a, b -> Seg(a, b, o.size, o.half) } }, p, dir, OVER_MAX_M, r.size) ?: road
                    val (pts, at) = steps(longer.points, 2.0)
                    val until = pts.indices.firstOrNull { at[it] >= road.length && !covered(pts[it]) } ?: (pts.size - 1)
                    if (road.half < r.half || until > 0 && at[until] > road.length) ribbon(out, from(pts.subList(0, until + 1), road.length), r.size, over = true, with = RIDDEN) { m -> r.half + (road.half - r.half) * ease(m / road.length) }
                    else {
                        // È più larga di quella del viaggio: si allarga piano già sulla strada del viaggio.
                        val length = max(TAPER_M, (road.half - r.half) * 8)
                        var next = 0.0
                        // I punti del percorso sono fitti: uno ogni due metri, se no il ciglio verrebbe a dentini.
                        val into = steps(path, 2.0).let { (q, m) -> q.filterIndexed { i, _ -> (m[i] in next..length).also { if (it) next = m[i] + 2 } } }
                        ribbon(out, startingAt(p, pts.take(2), 0.0, at[1]).reversed() + into.drop(1), r.size, over = true, with = RIDDEN) { m -> r.half + (road.half - r.half) * (1 - ease((m - at[1]) / length)) }
                    }
                }
            } else {
                // In mezzo a un'altra strada, o a un incrocio, non c'è nessuna estremità: tonda sporgerebbe dall'altra parte.
                val arms = near.filter { it.size >= RoadWidths.STREET && away(p, it.points) < r.half }.sumOf { o ->
                    listOf(o.points.first(), o.points.last()).count { dist(it, p) < TOUCH_M }.let { ends -> if (ends == 0) 2 else ends }
                }
                if (arms < 2) out.add(round(p))
            }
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
                // Quella che va più avanti, anche se gira.
                val next = met.flatMap { (_, a, b) -> listOfNotNull(if (dist(end, b) > TOUCH_M) toward(a, b) else null, if (dist(end, a) > TOUCH_M) toward(b, a) else null) }.maxByOrNull { it.x * dir.x + it.y * dir.y }
                val on = if (next == null || next.x * dir.x + next.y * dir.y < LANE_TURNS) null
                    else along(met.map { it.first }.distinct().flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }, end, next, most, RoadWidths.SERVICE)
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

    /**
     * I pezzi da disegnare della galleria [l]. Dove passa sotto due carreggiate divise, se in mezzo se ne vedrebbe un pezzo più corto di quanto è
     * larga sarebbe solo una righina dentro lo spartitraffico ([middles]): quello non si disegna.
     */
    private fun seen(l: Line, roads: List<Line>, middles: List<List<P>>, edge: Double): List<List<P>> {
        val reach = roads.maxOfOrNull { it.half } ?: 0.0
        val x0 = l.points.minOf { it.x } - reach; val x1 = l.points.maxOf { it.x } + reach
        val y0 = l.points.minOf { it.y } - reach; val y1 = l.points.maxOf { it.y } + reach
        fun near(p: List<P>) = p.minOf { it.x } < x1 && p.maxOf { it.x } > x0 && p.minOf { it.y } < y1 && p.maxOf { it.y } > y0
        val amid = middles.filter { it.size > 1 && near(it) }
        if (amid.isEmpty()) return listOf(l.points)
        val over = roads.filter { near(it.points) }
        val (pts, _) = steps(l.points, 1.0)
        val open = pts.map { p -> over.none { away(p, it.points) < it.half } }
        // Ognuno dei pezzi che restano finisce con una punta tonda: anche lei va sotto la carreggiata.
        val cap = ceil(l.half + edge).toInt()
        val hidden = BooleanArray(pts.size)
        var i = 0
        while (i < pts.size) {
            if (!open[i]) { i++; continue }
            val from = i
            while (i < pts.size && open[i]) i++
            if (from > 0 && i < pts.size && dist(pts[from], pts[i]) < l.half * 2 && (from until i).any { k -> amid.any { away(pts[k], it) < TOUCH_M } }) hidden.fill(true, max(0, from - cap), min(pts.size, i + cap))
        }
        if (hidden.none { it }) return listOf(l.points)
        val out = ArrayList<List<P>>()
        var from = 0
        for (k in 0..pts.size) if (k == pts.size || hidden[k]) {
            if (k - from > 1) out.add(pts.subList(from, k))
            from = k + 1
        }
        return out
    }

    /**
     * I due capi della galleria [l] che si vedono solo per pochi metri, tra l'imbocco e la strada che ci passa sopra: lì sotto l'incrocio la strada
     * continua, se no tra l'uno e l'altra resterebbe una macchia scura. Si disegnano come la strada fuori.
     */
    private fun entrances(l: Line, roads: List<Line>): List<List<P>> {
        if (l.points.size < 2) return emptyList()
        return listOf(l.points, l.points.asReversed()).mapNotNull { way ->
            val e = way.first()
            val outside = roads.filter { o -> o.size == l.size && o.road?.ramp == l.road?.ramp && min(dist(o.points.first(), e), dist(o.points.last(), e)) < TOUCH_M }
            if (outside.isEmpty()) return@mapNotNull null
            val above = roads.filter { it !in outside && !it.bridge && it.size >= RoadWidths.STREET }
            val (pts, _) = steps(way, 1.0)
            var long = 0.0
            for (i in 1 until pts.size) {
                long += dist(pts[i - 1], pts[i])
                if (long > ENTRANCE_M) break
                val u = toward(pts[i - 1], pts[i])
                // Tutta quanta è larga, non solo da una parte.
                if (floatArrayOf(-0.8f, 0f, 0.8f).all { k -> P(pts[i].x - u.y * l.half * k, pts[i].y + u.x * l.half * k).let { p -> above.any { away(p, it.points) < it.half } } }) {
                    // Comincia un poco prima, sotto la strada fuori: se no tra i due tagli resterebbe un filo scuro.
                    val d = toward(pts[1], e)
                    return@mapNotNull listOf(P(e.x + d.x * TOUCH_M, e.y + d.y * TOUCH_M)) + pts.subList(0, i + 1)
                }
            }
            null
        }
    }

    // --- Ponti ---

    /**
     * Se il ponte [l] e [o] si uniscono. A un'altezza diversa può succedere solo dove uno dei due finisce: altrove, se un punto di uno cade per caso
     * sull'altro, è solo un incrocio visto dall'alto. Una strada a terra che si interrompe a metà del ponte ci si unisce solo se finisce davvero lì:
     * se un'altra di [all] riparte dallo stesso punto, o ci passa, nei dati è divisa in due pezzi o sbocca lì, e sotto prosegue.
     */
    private fun meet(l: Line, o: Line, all: List<Line>): Boolean {
        fun ends(l: Line) = listOf(l.points.first(), l.points.last())
        if (l.layer == o.layer && l.bridge == o.bridge) return o.points.any { away(it, l.points) < TOUCH_M } || l.points.any { away(it, o.points) < TOUCH_M }
        fun goesOn(e: P) = !o.bridge && ends(l).none { dist(it, e) < TOUCH_M } && (!known(e) || all.any { r -> r !== o && r.road !== o.road && !r.bridge && r.layer == o.layer && away(e, r.points) < TOUCH_M })
        // Lo stesso per il ponte: dove va avanti con un altro ponte, anche se nei dati è a un piano diverso, non è finito, e una strada che lì gli passa
        // sotto senza fermarsi resta sotto. Per tutti e due, così anche dove finiscono troppo lontano per sapere che cosa viene dopo.
        // E dove va avanti a terra con un'altra strada, se quella che passa lì accanto non ha lì nessun punto: si incontrerebbero in un punto di tutte e due.
        fun carriesOn(e: P) = l.bridge && ends(o).none { dist(it, e) < TOUCH_M } && (!known(e) || (o.size >= RoadWidths.STREET && o.points.none { dist(it, e) < SAME_M }).let { passes -> all.any { r -> r !== l && r.road !== l.road && (r.bridge || r !== o && passes) && ends(r).any { dist(it, e) < TOUCH_M } } })
        return ends(l).any { away(it, o.points) < TOUCH_M && !carriesOn(it) } || ends(o).any { away(it, l.points) < TOUCH_M && !goesOn(it) }
    }

    /**
     * I ponti si ripassano sopra le altre strade solo dove ne attraversano una più in basso, e un poco oltre. Altrove, sopra un fiume o accanto a
     * una strada in cui si uniscono, ne coprirebbero un pezzo.
     */
    private fun bridges(left: List<Line>, all: List<Line>, zoom: Double, mpd: Double): List<DrawnRoad> {
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val out = ArrayList<DrawnRoad>()
        for (l in left) if (l.bridge && l.size >= RoadWidths.STREET) {
            val room = RoadWidths.fast.at(zoom) * mpd + edge
            val x0 = l.points.minOf { it.x } - room; val x1 = l.points.maxOf { it.x } + room
            val y0 = l.points.minOf { it.y } - room; val y1 = l.points.maxOf { it.y } + room
            val below = all.filter { o -> o.road !== l.road && level(o) < level(l) && o.points.minOf { it.x } < x1 && o.points.maxOf { it.x } > x0 && o.points.minOf { it.y } < y1 && o.points.maxOf { it.y } > y0 &&
                !meet(l, o, all) }
            if (below.isEmpty()) continue
            val (pts, _) = steps(l.points, 1.5)
            // Sopra una rotonda passa anche in mezzo: la sua isola si disegna dopo le strade, e lì il ponte resterebbe tagliato.
            val rounds = below.filter { it.points.size > 3 && dist(it.points.first(), it.points.last()) < 0.01 }
            val over = BooleanArray(pts.size) { i ->
                val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                rounds.any { inside(pts[i], it.points) } || below.any { o -> (1 until o.points.size).any { k -> away(pts[i], o.points[k - 1], o.points[k]) < o.half + l.half + edge * 2 && !alike(toward(o.points[k - 1], o.points[k]), d) } }
            }
            val segs by lazy { all.filter { it.size == l.size && it.ramp == l.ramp }.flatMap { o -> o.points.zipWithNext { a, b -> Seg(a, b, o.size, o.half) } } }
            // Se dopo l'incrocio le corre sopra o quasi, resta sopra anche lì: se no sparirebbe sotto a metà, con uno scalino.
            val beside = BooleanArray(pts.size) { i -> below.any { o -> away(pts[i], o.points) < o.half + l.half } }
            val across = over.copyOf()
            // Le rampe si disegnano sotto a tutte le strade. Ma il ponte di una rampa sta sopra alla strada più piccola che gli corre accanto a terra, come
            // ci starebbe quello di una strada della sua grandezza.
            val higher = BooleanArray(pts.size) { i ->
                val d by lazy { toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)]) }
                l.ramp && below.any { o -> !o.ramp && o.size < l.size && (1 until o.points.size).any { k -> away(pts[i], o.points[k - 1], o.points[k]) < o.half + l.half && alike(toward(o.points[k - 1], o.points[k]), d) } }
            }
            for (i in pts.indices) if (higher[i]) over[i] = true
            for (way in listOf(1 until pts.size, pts.size - 2 downTo 0)) for (i in way) if (beside[i] && over[i - way.step]) over[i] = true
            var k = 0
            while (k < pts.size) {
                if (!over[k]) { k++; continue }
                val first = k
                while (k < pts.size && over[k]) k++
                // Se la strada di sotto la sfiora soltanto, o ci corre accanto, non le passa sopra. Conta la larghezza a un ingrandimento fisso, e solo
                // dove si incrociano: una carreggiata che si è scostata (vedi [RoadLines]) può arrivarle sotto anche se nella realtà le sta di fianco.
                if ((first until k).none { i -> higher[i] || across[i] && below.any { o -> away(pts[i], o.points) < o.still } }) continue
                val part = ArrayList(pts.subList(max(0, first - 1), min(pts.size, k + 1)))
                if (part.size < 2) continue
                // Se il ponte nei dati finisce prima, va avanti sulla sua strada.
                fun on(p: P, dir: P): List<P> = along(segs, p, dir, l.half + edge * 2, l.size)?.points?.drop(1).orEmpty()
                if (first == 0) part.addAll(0, on(pts[0], toward(pts[1], pts[0])).reversed())
                if (k == pts.size) part.addAll(on(pts.last(), toward(pts[pts.size - 2], pts.last())))
                out.add(l.road!!.along(part.map(::toLL)))
            }
        }
        return out
    }

    /** Tra le strade [all] che ha attorno, tutte tranne quella del ponte [l], quali si incontrano davvero con lui. */
    private fun around(l: Line, all: List<Line>, lines: List<Line>): List<Pair<Line, Boolean>> {
        fun ends(o: Line) = listOf(o.points.first(), o.points.last())
        /** I pezzi di questo ponte, uno di seguito all'altro. */
        val bridge = arrayListOf(l)
        do { val more = all.filter { o -> o.bridge && o.layer == l.layer && o !in bridge && ends(o).any { e -> bridge.any { b -> ends(b).any { dist(it, e) < TOUCH_M } } } }; bridge += more } while (more.isNotEmpty())
        val after = all.filter { o -> !o.bridge && ends(o).any { e -> bridge.any { b -> ends(b).any { dist(it, e) < TOUCH_M } } } }
        // Una che si stacca di lato appena finito il ponte gli arriva accanto, non sotto: è un incrocio come gli altri.
        fun apart(o: Line, e: P) = o.points.let { p -> if (e === p.first()) toward(p[0], p[1]) else toward(p[p.size - 2], p.last()) }.let { u ->
            after.any { a -> a !== o && away(e, a.points) < TOUCH_M && (1 until a.points.size).none { k -> away(e, a.points[k - 1], a.points[k]) < TOUCH_M && alike(toward(a.points[k - 1], a.points[k]), u) } }
        }
        fun leaves(o: Line) = !o.bridge && ends(o).any { apart(o, it) } && bridge.any { b -> ends(b).any { away(it, o.points) < o.half + l.half } } && bridge.none { b -> steps(b.points, 1.5).first.any { away(it, o.points) < o.still } }
        return all.map { o -> o to (meet(l, o, lines) || leaves(o)) }
    }

    /**
     * Se in [m] la mezzeria, che va verso [d], divide due strade che passano sotto al ponte [l]: sta giusto in mezzo a loro, e più lontana da lui. Non è lo
     * spartitraffico del ponte, anche se gli corre accanto.
     */
    private fun amidst(m: P, d: P, l: Line, beneath: List<Line>): Boolean {
        val sides = doubleArrayOf(away(m, l.points) - RIM_M, away(m, l.points) - RIM_M)
        val most = sides[0]
        for (o in beneath) for (k in 1 until o.points.size) {
            val a = o.points[k - 1]; val b = o.points[k]
            val far = away(m, a, b)
            if (far < most && alike(toward(a, b), d)) (if ((a.x - m.x) * d.y < (a.y - m.y) * d.x) 0 else 1).let { sides[it] = min(sides[it], far) }
        }
        return max(sides[0], sides[1]) < most && abs(sides[0] - sides[1]) < RIM_M
    }

    /**
     * Dove una strada attraversa sotto, il bordo del ponte si disegna sopra di lei, per far capire che il ponte passa sopra. Altrove basta il
     * bordo di tutte le strade: uno in più sarebbe più grosso e più netto, e si vedrebbe dove comincia e dove finisce. Dove accanto corre
     * l'altra carreggiata, o una rampa si unisce, non si mette: resterebbe un trattino scuro in mezzo all'asfalto.
     * Negli svincoli fitti, tra una strada e l'altra, ne avanzano pezzetti che non dicono più niente: si scartano. Un ponticello corto ma
     * libero su tutto il lato tiene il suo bordo.
     */
    private fun rails(left: List<Line>, lines: List<Line>, ours: List<Line>, joints: List<Shape>, gaps: List<Shape>, passing: List<Shape>, zoom: Double, mpd: Double, overTrip: MutableList<List<LL>>, seams: MutableList<Shape>, between: List<List<P>>): List<List<LL>> {
        /**
         * Il bordo di un pezzo di ponte. [hidden] e [covered]: se subito prima e subito dopo il fianco è coperto da un'altra strada. [starts] e [ends]:
         * se arriva fino in fondo al pezzo; [on] e [off]: se lì il ponte va avanti con un altro pezzo. [crossing]: quanto è larga la strada che passa
         * sotto. [plain]: se è dello stesso tipo. [flank]: se sotto c'è solo una strada che corre come il ponte. [ridden]: se passa sopra il viaggio.
         * [from] e [to]: se a coprirlo è la strada, alta come lui, da cui il ponte parte o a cui arriva: il bordo va da un ciglio all'altro.
         */
        class Side(val line: List<LL>, val hidden: Boolean, val covered: Boolean, val starts: Boolean, val ends: Boolean, val on: Boolean, val off: Boolean, val crossing: Double, val plain: Boolean, val flank: Boolean, val ridden: Boolean,
            val from: Boolean, val to: Boolean) {
            fun back() = Side(line.asReversed(), covered, hidden, ends, starts, off, on, crossing, plain, flank, ridden, to, from)
        }
        val sides = ArrayList<Side>()
        /** I pezzi che passano sopra la strada del viaggio, ognuno con il bordo di cui fa parte: se quello non si disegna, neanche loro. */
        val highs = ArrayList<Pair<List<LL>, List<LL>>>()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        /** Fin dove guardare: la strada più larga, e lo spazio tra due ponti. */
        val widest = RoadWidths.fast.at(zoom) * mpd + edge * SEAM
        val areas by lazy { joints.filter { !(it.over && it.with == RIDDEN) }.map { j -> j.points.map(::toXY) } }
        // A pezzi: una funzione troppo lunga non viene compilata, e girerebbe molte volte più piano.
        fun edges(l: Line) {
            val x0 = l.points.minOf { it.x } - widest; val x1 = l.points.maxOf { it.x } + widest
            val y0 = l.points.minOf { it.y } - widest; val y1 = l.points.maxOf { it.y } + widest
            fun meets(p: List<P>) = p.minOf { it.x } < x1 && p.maxOf { it.x } > x0 && p.minOf { it.y } < y1 && p.maxOf { it.y } > y0
            /** Le altre strade qui attorno, e se si incontrano davvero con il ponte. */
            val others = around(l, lines.filter { it.road !== l.road && meets(it.points) }, lines)
            // La strada del viaggio, disegnata sopra a tutte, nasconde il bordo che attraversa: quello che avanza può essere un pezzetto.
            val above = ours.filter { meets(it.points) }
            // Se però è il ponte a passarle sopra, ripassato (vedi [passing]), il suo bordo attraversa anche lei.
            // Ma non se il ponte ha lì un incrocio con la strada del viaggio.
            val over = if (above.isEmpty() || above.any { o -> l.points.any { p -> away(p, o.points) < TOUCH_M && others.any { (w, joined) -> joined && away(p, w.points) < TOUCH_M } } }) emptyList() else passing.filter { it.size == l.size }.map { it.points.map(::toXY) }.filter(::meets)
            // Anche dove la strada del viaggio è appena cominciata o finita, e torna alla sua larghezza (vedi [tripEnds]).
            val further = if (over.isEmpty()) emptyList() else above.map { o -> o.half to o.points.let { q -> listOf(beyond(q[1], q[0])) + q + beyond(q[q.size - 2], q.last()) } }
            // Le altre carreggiate dello stesso ponte.
            val twins = others.filter { (o, _) -> o.bridge && o.layer == l.layer }.map { it.first }
            fun goesOn(e: P) = twins.any { o -> dist(o.points.first(), e) < TOUCH_M || dist(o.points.last(), e) < TOUCH_M }
            // I raccordi delle strade di sotto non c'entrano: solo quelli dove un'altra strada si unisce al ponte, o alla sua altra carreggiata.
            val meeting = others.filter { it.second }.map { it.first }
            // Visti dall'alto sono tutti e due sotto al ponte: un raccordo è delle strade di cui segue il ciglio.
            val beneath = others.filter { (o, joined) -> !joined && (!o.bridge || o.layer < l.layer) }.map { it.first }
            fun follows(j: List<P>, of: List<Line>) = of.maxOfOrNull { o -> j.count { q -> abs(away(q, o.points) - o.half) < RIM_M } } ?: 0
            val (near, below) = areas.filter(::meets).partition { j -> j.any { q -> (meeting + twins).any { away(q, it.points) < it.half / 2 } } && follows(j, meeting + twins + l) >= follows(j, beneath) }
            val middles = between.filter(::meets)
            /** I tratti di mezzeria abbastanza vicini al ponte da contare (vedi "divided" qui sotto), con la loro direzione. */
            val beside = l.half + edge * SEAM / 2 + 0.01
            val halves = middles.flatMap { m -> m.zipWithNext { a, b -> Triple(a, b, toward(a, b)) } }.filter { (a, b) ->
                min(a.x, b.x) < x1 - widest + beside && max(a.x, b.x) > x0 + widest - beside && min(a.y, b.y) < y1 - widest + beside && max(a.y, b.y) > y0 + widest - beside
            }.filterNot { (a, b, u) -> amidst(mix(a, b, 0.5), u, l, beneath) }
            // Le strade in cui un ponte accanto continua, già a terra.
            val landed = others.map { it.first }.filter { o -> !o.bridge && listOf(o.points.first(), o.points.last()).any { e -> others.any { (b, _) -> b.bridge && min(dist(b.points.first(), e), dist(b.points.last(), e)) < TOUCH_M } } }.toSet()
            // Lo spazio riempito tra le due carreggiate dello stesso ponte: lì sono una strada sola, senza bordo in mezzo.
            val filled = if (twins.isEmpty()) emptyList() else gaps.map { it.points.map(::toXY) }.filter(::meets)
            val (pts, _) = steps(l.points, max(1.5, finest))
            fun edge(side: Int) {
                var rail = ArrayList<LL>()
                /** Lo spazio tra le due carreggiate: il fianco di questa e quello dell'altra. */
                var seam = ArrayList<Pair<LL, LL>>()
                fun endSeam() { if (seam.size > 1) seams.add(Shape(seam.map { it.first } + seam.asReversed().map { it.second } + seam[0].first, l.size)); seam = ArrayList() }
                var high = ArrayList<LL>()
                var plain = true
                /** Se prima del pezzo il fianco del ponte era coperto da un'altra strada, e se il pezzo passa sopra il viaggio. */
                var hidden = false
                var ridden = false
                /** Quanto è larga la strada che passa sotto. */
                var crossing = 0.0
                /** Se sotto al pezzo c'è solo una strada che corre come il ponte. */
                var flank = true
                /** L'ultimo punto dove il bordo c'era, e se subito dopo il fianco del ponte è coperto da un'altra strada. */
                var last = -1
                var stopped = false
                var halted = false
                var from = false
                /** Da che punto comincia il pezzo di bordo che si sta seguendo: da 0 vuol dire dal capo del ponte. */
                var first = 0
                fun close(covered: Boolean, to: Boolean) {
                    if (rail.size > 1) sides.add(Side(rail, hidden, covered, first == 0, last == pts.size - 1, goesOn(l.points.first()), goesOn(l.points.last()), crossing, plain, flank, ridden, from, to))
                    flank = true; plain = true; hidden = covered; from = to; ridden = false; crossing = 0.0
                    rail = ArrayList()
                }
                for (i in pts.indices) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    fun beside(m: Double) = P(pts[i].x - d.y * m * side, pts[i].y + d.x * m * side)
                    val p = beside(l.half + edge * 0.6)
                    // Tra due carreggiate divise ognuna ha il suo ponte: il bordo resta anche se lo spazio è poco, e continua la riga che le divide.
                    val rim = beside(l.half)
                    var amid = Double.MAX_VALUE
                    for ((a, b, u) in halves) if (alike(u, d)) amid = min(amid, away(rim, a, b))
                    // Lo spartitraffico è di chi gli sta accanto: non della rampa che entra, con il fianco già dentro una delle due carreggiate.
                    val divided = amid < edge * SEAM / 2 && others.none { (o, _) ->
                        o.bridge && o.layer >= l.layer && (1 until o.points.size).any { k -> away(rim, o.points[k - 1], o.points[k]) < o.half - RIM_M && alike(toward(o.points[k - 1], o.points[k]), d) }
                    }
                    // Il bordo può essere più grosso dello spazio tra le due carreggiate, o più sottile: si riempie proprio lo spazio, se no sarebbe una
                    // riga che a ogni ponte si fa più spessa, o ci si vedrebbe in mezzo una striscia della strada di sotto. Vedi [SEAM].
                    // Il viaggio è più largo della strada che ha sotto: se l'altra carreggiata è la sua, lo spazio finisce al suo fianco.
                    val space = if (!divided) 0.0 else ((others.map { it.first } + above).minOfOrNull { o ->
                        (1 until o.points.size).minOf { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            val u = toward(a, b)
                            val aside = ((a.x - rim.x) * -u.y + (a.y - rim.y) * u.x) * (if (u.x * d.x + u.y * d.y > 0) side else -side)
                            val far = away(rim, a, b) - o.half
                            // L'altra carreggiata può essere già scesa a terra: allora la riga sta giusto in mezzo.
                            if (aside > 0 && alike(u, d) && (o.bridge || (o.ridden || o in landed) && abs(far - amid * 2) < RIM_M)) far else Double.MAX_VALUE
                        }
                    } ?: 0.0).let { far ->
                        /** Se lì in mezzo corre un'altra strada, anche solo con il ciglio. */
                        fun taken() = beside(l.half + far / 2).let { m -> others.any { (o, _) -> (1 until o.points.size).any { k -> alike(toward(o.points[k - 1], o.points[k]), d) && away(m, o.points[k - 1], o.points[k]) < o.half + far / 2 - RIM_M } } }
                        if (far > 0 && (far < edge * SEAM_THIN || far < edge * SEAM && !taken())) far else 0.0
                    }
                    val split = divided && (space > 0 || amid < edge * SEAM_THIN / 2)
                    val middle = beside(l.half + space / 2)
                    fun trip(room: Double) = (if (room > 0) further else above.map { it.half to it.points }).any { (half, o) -> (1 until o.size).any { k -> away(p, o[k - 1], o[k]) < half + room && !alike(toward(o[k - 1], o[k]), d) } }
                    /** Se la strada da a verso b corre dalla parte dove guarda il bordo. Se no sta sotto al ponte: è una che continua il ponte, o che ci si unisce. */
                    fun outside(a: P, b: P) = toward(a, b).let { u -> ((a.x - p.x) * -u.y + (a.y - p.y) * u.x) * (if (u.x * d.x + u.y * d.y > 0) side else -side) > 0 }
                    /** Se la strada da a verso b comincia dove il ponte finisce e gira dall'altra parte: da questa il fianco del ponte resta scoperto fino in fondo. */
                    fun turns(a: P, b: P) = listOf(a to b, b to a).any { (e, o) -> (dist(e, pts[0]) < TOUCH_M || dist(e, pts.last()) < TOUCH_M) && ((o.x - e.x) * -d.y + (o.y - e.y) * d.x) * side < 0 }
                    // Tra due ponti affiancati, quando in mezzo c'è posto per poco più di un bordo, sarebbe un trattino isolato.
                    fun twin(shortest: Double, only: List<Line>? = null, joints: Boolean = true, which: (Boolean, P) -> Boolean) = joints && near.any { inside(p, it) } || others.any { (o, joined) ->
                        (only == null || o in only) && (1 until o.points.size).any { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            // Nei dati un ponte è fatto anche di pezzi di pochi metri: il seguente ha lo stesso ciglio, non lo copre.
                            away(p, a, b) < o.half + edge * (if (if (alike(toward(a, b), d)) !outside(a, b) else turns(a, b)) 0.25 else 0.8) && dist(a, b) >= shortest && which(joined, toward(a, b))
                        }
                    }
                    /** Le strade che qui passano sotto: un poco prima e un poco dopo, perché il loro bordo non resti interrotto.
                     *  Anche una che corre come il ponte, se il suo bordo le sta proprio sopra e non lì accanto. */
                    fun crossed(room: Double) = others.filter { (o, joined) ->
                        !joined && (!o.bridge || o.layer < l.layer) && (1 until o.points.size).any { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            // Lo spazio tra le due carreggiate si riempie anche se ne spunta solo il ciglio: metà asfalto e metà no sarebbe una striscia seghettata.
                            // Una più grande che gli corre accanto si disegna sopra: lì il fianco del ponte non si vede. Così la strada accanto alla sua rampa, e tra le due c'è già la riga (vedi [twins]).
                            if (!split && (o.size > l.size || o.size == l.size && l.ramp && !o.ramp) && alike(toward(a, b), d)) return@any false
                            space > 0 && alike(toward(a, b), d) && away(middle, a, b) < o.half + space / 2 - RIM_M || away(p, a, b).let { it < o.half + (if (alike(toward(a, b), d)) (if (split) -edge else 0.0) else room) }
                        }
                    }
                    /** Accanto a pochi metri corre un altro ponte, e sotto c'è una strada dello stesso colore: in mezzo si vedrebbero solo due trattini. */
                    fun slit(under: List<Pair<Line, Boolean>>) = under.isNotEmpty() && under.all { (o, _) -> o.size == l.size } && twins.any { o ->
                        (1 until o.points.size).any { k ->
                            val a = o.points[k - 1]; val b = o.points[k]
                            // Da questa parte, non sotto o dall'altra: lì il bordo è quello di fuori.
                            outside(a, b) && away(p, a, b) < o.half + SLIT_M && alike(toward(a, b), d)
                        }
                    }
                    fun between() = filled.any { inside(p, it) } && twins.any { o -> (1 until o.points.size).any { k -> away(p, o.points[k - 1], o.points[k]) < o.half + TWIN_M && outside(o.points[k - 1], o.points[k]) && alike(toward(o.points[k - 1], o.points[k]), d) } }
                    // Sotto il ponte la strada del viaggio può finire e continuare quella dei dati, con uno scalino corto di traverso: non è un incrocio.
                    val under = !between() && over.any { away(p, it) < l.half + edge } && trip(edge * 2) && (split || !twin(l.half * 3, if (middles.isEmpty()) null else twins.let { t -> others.map { it.first } - t.toSet() }) { _, u -> alike(u, d) })
                    // Anche tra due che corrono come il ponte, vicine: lì sotto non c'è terreno, e il bordo andrebbe via per pochi metri.
                    val roads = crossed(edge * 2).ifEmpty { others.filter { (o) -> o in beneath && (1 until o.points.size).any { k -> away(p, o.points[k - 1], o.points[k]) < o.half + edge && alike(toward(o.points[k - 1], o.points[k]), d) } }.takeIf { !split && it.size > 1 }.orEmpty() }
                    val across = under || roads.any { (o, _) -> (1 until o.points.size).any { k -> away(p, o.points[k - 1], o.points[k]) < o.half + edge * 2 && !alike(toward(o.points[k - 1], o.points[k]), d) } }
                    // Una strada di sotto che corre quasi come il ponte non è la sua altra carreggiata, se lì sotto ne passa anche una di traverso.
                    val ground = roads.isNotEmpty()
                    // Una rampa che sale fin qui apre il bordo solo dove si vede: non nella metà che resta sotto alla sua strada.
                    val lower = if (!ground) emptyList() else meeting.filter { o -> o.ramp && roads.any { (w, _) -> !w.ramp && w.size == o.size && (1 until w.points.size).any { k ->
                        away(p, w.points[k - 1], w.points[k]) < w.half + edge && toward(w.points[k - 1], w.points[k]).let { u -> (1 until o.points.size).any { j -> away(p, o.points[j - 1], o.points[j]) < o.half + edge && alike(toward(o.points[j - 1], o.points[j]), u) } }
                    } } }
                    val covered = !under && !split && (between() || trip(0.0) || slit(roads) || (!ground && below.any { inside(p, it) }) ||
                        twin(0.0, if (ground) twins + meeting - lower.toSet() else null, lower.isEmpty()) { joined, u -> joined || alike(u, d) })
                    val open = !covered && (under || roads.isNotEmpty())
                    // Se su quella strada passa il viaggio, a coprirlo è lui, che è più largo e può correre un poco di lato.
                    val wide = if (covered && trip(0.0)) above.maxOf { it.half } else 0.0
                    val held = covered && l.layer > 0 && meeting.any { o -> !o.bridge && o.layer == l.layer && (1 until o.points.size).any { k ->
                        away(p, o.points[k - 1], o.points[k]) < max(o.half + edge * 0.8, if (wide > 0) wide + o.half / 2 else 0.0) && !alike(toward(o.points[k - 1], o.points[k]), d)
                    } }
                    if (open && !under && roads.any { (o, _) -> o.size != l.size }) plain = false
                    if (under) high.add(toLL(beside(l.half + edge / 2))) else { if (high.size > 1) highs.add(high to rail); high = ArrayList() }
                    if (open && space > 0) seam.add(toLL(rim) to toLL(beside(l.half + space))) else endSeam()
                    // Tra una strada di sotto e la seguente può esserci mezzo passo vuoto: il bordo è uno solo.
                    if (open) last = i else if (i == last + 1) { stopped = covered; halted = held }
                    if (!open) { if (rail.isEmpty()) close(covered, held) else if (dist(pts[last], pts[i]) > HOP_M) close(stopped, halted) } else { if (rail.isEmpty()) first = i; if (space == 0.0) rail.add(toLL(beside(l.half + edge * RAIL_ASIDE))); if (across) flank = false; if (under) ridden = true; crossing = max(crossing, roads.maxOfOrNull { it.first.half * 2 } ?: 0.0) }
                }
                if (high.size > 1) highs.add(high to rail)
                endSeam()
                close(last < pts.size - 1 && stopped, last < pts.size - 1 && halted)
            }
            edge(1)
            edge(-1)
        }
        for (l in left) if (l.bridge && l.size >= RoadWidths.STREET) edges(l)
        // Nei dati un ponte è fatto di più pezzi, anche di pochi metri: il bordo è uno solo, e si guarda intero.
        val rails = ArrayList<List<LL>>()
        val drawn = HashSet<List<LL>>()
        val rest = sides.toMutableList()
        while (rest.isNotEmpty()) {
            val chain = ArrayDeque(listOf(rest.removeAt(0)))
            fun next(e: LL, before: LL): Side? {
                val p = toXY(e); val d = toward(toXY(before), p)
                for (o in rest) for (w in listOf(o, o.back())) if (Geo.distance(w.line[0].lat, w.line[0].lon, e.lat, e.lon) < TOUCH_M && toward(toXY(w.line[0]), toXY(w.line[1])).let { it.x * d.x + it.y * d.y > 0.85 }) { rest.remove(o); return w }
                return null
            }
            while (true) chain.addLast(chain.last().line.let { next(it.last(), it[it.size - 2]) } ?: break)
            while (true) chain.addFirst(chain.first().line.let { next(it[0], it[1]) }?.back() ?: break)
            val from = chain.first(); val to = chain.last()
            val ridden = chain.any { it.ridden }
            val line = chain.flatMap { it.line }
            // Accanto a una strada che corre come il ponte per poco è una rampa che gli si avvicina o se ne va: la riga taglierebbe l'asfalto.
            if (!ridden && chain.all { it.flank } && DemoRoute.length(line) < FLANK_M) continue
            val hidden = from.hidden || from.starts && from.on
            val covered = to.covered || to.ends && to.off
            val crossing = chain.maxOf { it.crossing }
            // Se lì finisce dentro un'altra strada, resta solo se attraversa tutta quella di sotto: se no è una riga che entra nell'asfalto e si ferma.
            // Se invece va da un ciglio all'altro resta sempre, anche da lontano, quando sullo schermo è corta.
            val least = if (chain.any { !it.plain }) SCRAP_DP * mpd else if (hidden && !from.from || covered && !to.to) crossing else min(SCRAP_DP * mpd, crossing * 0.7)
            // Sopra strade del suo stesso colore, nel mezzo di uno svincolo, un pezzo corto è solo una riga scura. Se invece da tutte e due le parti il
            // bordo del ponte si vede, sopra il viaggio lo unisce. E un ponticello libero su tutto il lato tiene il suo.
            if (ridden && !hidden && !covered || from.starts && !from.on && to.ends && !to.off || DemoRoute.length(line) >= least) { rails.add(line); chain.mapTo(drawn) { it.line } }
        }
        highs.filter { (_, whole) -> whole in drawn }.mapTo(overTrip) { it.first }
        return rails
    }

    /**
     * Una rampa può essere più larga della strada in cui entra: in fondo, con la mezzeria quasi sulla sua, sporge dall'altra parte e copre lo
     * spartitraffico. Lì lo spazio tra le due carreggiate si ripassa.
     */
    private fun uncovered(lines: List<Line>, between: List<List<P>>, edge: Double): MutableList<Shape> {
        val seams = ArrayList<Shape>()
        if (between.isEmpty()) return seams
        fun close(l: Line, p: P, d: P) = (1 until l.points.size).minOf { k -> if (alike(toward(l.points[k - 1], l.points[k]), d)) away(p, l.points[k - 1], l.points[k]) else Double.MAX_VALUE }
        fun Line.around(p: P, room: Double) = points.minOf { it.x } < p.x + room && points.maxOf { it.x } > p.x - room && points.minOf { it.y } < p.y + room && points.maxOf { it.y } > p.y - room
        for (l in lines) if (l.ramp && l.size > RoadWidths.STREET) for (o in lines) {
            // Un riempimento tra due strade non è una carreggiata: di là da lui non c'è lo spartitraffico, c'è altro asfalto.
            if (o.ramp || o.patch || o.size < RoadWidths.STREET || o.half > l.half - RIM_M || o.layer != l.layer || listOf(l.points.first(), l.points.last()).none { o.around(it, l.half * 2) }) continue
            val (pts, _) = steps(o.points, 1.0)
            for (side in intArrayOf(1, -1)) {
                var seam = ArrayList<Pair<LL, LL>>()
                fun end() { if (seam.size > 1) seams.add(Shape(seam.map { it.first } + seam.asReversed().map { it.second } + seam[0].first, o.size)); seam = ArrayList() }
                for (i in pts.indices) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    fun beside(m: Double) = P(pts[i].x - d.y * m * side, pts[i].y + d.x * m * side)
                    val rim = beside(o.half)
                    val out = l.half - close(l, rim, d)
                    val space = if (out < THIN_M || close(l, pts[i], d) > o.half || between.none { m -> away(rim, m) < edge * 2.6 }) 0.0 else lines.minOf { t ->
                        if (t === o || t === l || t.ramp || t.layer != o.layer || !t.around(rim, t.half + edge * 5.2)) Double.MAX_VALUE else (close(t, rim, d) - t.half).let {
                            // Una strada diversa che arriva già fin qui chiude lo spazio: oltre a lei ce n'è un altro, non questo.
                            if (it > THIN_M && close(t, pts[i], d) > it + t.half) it else if (it <= THIN_M && close(t, pts[i], d) > o.half / 2) 0.0 else Double.MAX_VALUE
                        }
                    }
                    val over = space > 0 && lines.any { t -> t.layer > o.layer && t.around(rim, t.half) && away(rim, t.points) < t.half + space }
                    if (space > 0 && space < edge * 5.2 && !over) seam.add(toLL(rim) to toLL(beside(o.half + space))) else end()
                }
                end()
            }
        }
        return seams
    }

    /** Il punto [ENDS_M] metri oltre [b], venendo da [a]. */
    private fun beyond(a: P, b: P) = toward(a, b).let { P(b.x + it.x * ENDS_M, b.y + it.y * ENDS_M) }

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
    private fun borders(roads: List<Line>, all: List<Line>, ours: List<Line>, zoom: Double, mpd: Double, still: Double): Pair<List<Beside>, List<Mouth>> {
        // Più lontano di così le strade non le disegna più l'app.
        if (zoom < BORDER_MIN_ZOOM) return emptyList<Beside>() to emptyList()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        class Big(val line: Line, val level: Int) {
            val points = steps(line.points, BORDER_STEP_M).first
            /** I tratti, da un punto all'altro, dove il bordo si ripassa. */
            val again = BooleanArray(points.size - 1)
            /** Quelli dove sotto passa un'altra strada: nessun pezzo di incrocio di laggiù apre il bordo del ponte. */
            val shut = BooleanArray(points.size - 1)
            val mouths = ArrayList<Mouth>()
            fun mark(k: Int, more: Int = 1) { for (j in max(0, k - more)..min(again.size - 1, k + more)) again[j] = true }
            fun over(k: Int, more: Int = 1) { mark(k, more); for (j in max(0, k - more)..min(shut.size - 1, k + more)) shut[j] = true }
            fun marked(k: Int) = (max(0, k - 2)..min(again.size - 1, k + 2)).any { again[it] }
        }
        fun level(l: Line) = if (l.layer == 0 && l.bridge) 1 else l.layer
        val biggest = roads.maxOfOrNull { it.half } ?: return emptyList<Beside>() to emptyList()
        val big = ours.map { Big(it, 0) } + roads.filter { it.size >= RoadWidths.STREET && !it.ramp && !it.bridge }.map { Big(it, level(it)) }
        val cells = Cells<Pair<Big, Int>>()
        for (b in big) for (k in b.again.indices) if (dist(b.points[k], b.points[k + 1]) > 0.05) cells.add(b.points[k], b.points[k + 1], b.line.half + edge + biggest, b to k)
        // Gli sbocchi si mettono alla fine, quando si sa dove il bordo si ripassa.
        val later = ArrayList<() -> Unit>()
        // Tra la strada del viaggio e un'altra carreggiata, o una rampa, si è sulla stessa strada: niente bordo in mezzo. Una stradina no, neanche su un ponte.
        fun same(b: Big, o: Line) = b.line.ridden && (o.size > RoadWidths.STREET || o.ramp || o.bridge && o.size == RoadWidths.STREET)
        for (o in chains(roads)) {
            val (pts, _) = steps(o.points, 2.0)
            /** Per ogni strada grande vicina: quanto dista da ogni punto di questa, e se lì vanno nella stessa direzione. */
            class Near(val away: DoubleArray, val along: BooleanArray, val close: Array<P?>, val at: IntArray)
            val near = HashMap<Big, Near>()
            fun along(i: Int, s: P) = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)]).let { t -> abs(t.x * s.x + t.y * s.y) }
            // Serve solo fin sopra il bordo: più in là coprirebbe le altre strade. In fondo è dritto, e di sbieco un angolo arriva più vicino del centro.
            fun reach(b: Big, along: Double) = b.line.half + edge + o.half * min(1.0, along + 0.05)
            /** Le strade più grandi che le corrono di fianco così vicine che lo spazio in mezzo si riempie. Anche lì il bordo si ripassa. */
            val lined = HashMap<Big, HashMap<Int, Pair<Double, Int>>>()
            // Alle larghezze a cui si decide quali spazi riempire, se no il bordo andrebbe e verrebbe con lo zoom.
            fun slit(b: Big, o: Line) = (b.line.still + o.still + RoadWidths.edge(STILL_ZOOM) / 2 * still * GAP_EDGES * 2 * (if (o.size == RoadWidths.SERVICE) RoadWidths.SERVICE_EDGE else 1.0)).let {
                if (o.size == RoadWidths.SERVICE) it else max(it, b.line.half + o.half + edge * GAP_EDGES * 2)
            }
            for ((i, p) in pts.withIndex()) for ((b, k) in cells.at(p)) {
                if (!b.line.ridden && b.line.size <= o.size) continue
                val u = b.points[k]; val v = b.points[k + 1]
                val d = away(p, u, v)
                val s = toward(u, v)
                val along = along(i, s)
                if (along > PARALLEL && !o.ramp && level(o) == b.level && !same(b, o) && d < slit(b, o)) lined.getOrPut(b) { HashMap() }.let { at -> if (d < (at[i]?.first ?: Double.MAX_VALUE)) at[i] = d to k }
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
            for ((b, at) in lined) if (at.size * 2 > if (o.size == RoadWidths.SERVICE) BESIDE_M else LEAVE_MAX_M) {
                val w = near[b]
                if (w?.away?.any { it < TOUCH_M * 2 } != true) for ((_, k) in at.values) b.mark(k)
            }
            for ((b, w) in near) {
                val touch = if (b.line.ridden) TOUCH_M * 2 else TOUCH_M
                val beside = b.line.half * 0.8
                /** Un tratto, da [from] a prima di [end], dove questa strada resta sul bordo di quella grande. */
                fun stretch(from: Int, end: Int) {
                    var a = (from until end).minByOrNull { w.away[it] }!!
                    var z = a
                    val same = same(b, o)
                    // Una via che comincia o finisce sotto un viadotto del viaggio non lo tocca: ci resta sotto, e il suo bordo ci passa sopra intero.
                    if (b.line.ridden && (!same || !o.ramp && o.size != b.line.size) && w.away[a] > touch && level(o) < under(b.line, all, pts[a])) { for (k in from until end) b.over(w.at[k]); return }
                    if (w.away[a] > touch && !same) { if ((from until end).count { w.along[it] } * 2 > BESIDE_M) for (k in from until end) b.mark(w.at[k]); return }
                    // Un ponte del viaggio passa sopra: lì il suo bordo resta intero. Se prima o dopo gli corre anche accanto, quello è un tratto a parte.
                    // Una rampa che comincia o finisce lì, invece, si unisce al viaggio dove il ponte comincia: è un incrocio.
                    val ends = same && (a <= 1 || a >= pts.size - 2) && w.away[a] < touch
                    if (b.line.ridden && !ends && level(o) < under(b.line, all, pts[a]) && !w.along[a]) {
                        while (a > from && !w.along[a - 1]) a--
                        while (z < end - 1 && !w.along[z + 1]) z++
                        val (before, after) = listOf(from until a, z + 1 until end).map { it.takeIf { l -> same && l.count() * 2 > BESIDE_M } }
                        // Da un ciglio all'altro della strada che passa sotto, anche se è larga o passa di sbieco.
                        val along = along(a, toward(b.points[w.at[a]], b.points[w.at[a] + 1]))
                        val more = ceil((o.half + edge * 2) / max(0.5, sqrt(1 - min(1.0, along * along))) / BORDER_STEP_M).toInt()
                        for (k in from until end) if ((before == null || k !in before) && (after == null || k !in after)) b.over(w.at[k], more)
                        for (l in listOfNotNull(before, after)) stretch(l.first, l.last + 1)
                        return
                    }
                    // Si stacca poco a poco: resta aperto finché non se n'è andata. Se invece le resta accanto, solo dove si toccano.
                    fun goesOn(k: Int, last: Int) = !same && abs(k - last) * 2 > LEAVE_MAX_M && w.along[k] && w.away[k] > beside
                    // Conta anche dove non arriva più sul bordo ma lo spazio in mezzo è riempito: se no la riga andrebbe e verrebbe con lo zoom.
                    var first = from
                    var last = end - 1
                    if (o.size != RoadWidths.SERVICE && b.line.ridden) lined[b]?.let { l -> while (first - 1 in l) first--; while (last + 1 in l) last++ }
                    while (a > from && !goesOn(a - 1, first)) a--
                    while (z < end - 1 && !goesOn(z + 1, last)) z++
                    for (k in from until end) if (k !in a..z) b.mark(w.at[k])
                    // La strada su cui si viaggia sta sotto quella del viaggio, che può essere più stretta: il bordo si apre solo dove se ne va.
                    val under = BooleanArray(pts.size) { b.line.ridden && it in a..z && w.along[it] && w.away[it] < TOUCH_M }
                    // Se si scosta appena e poi torna è sempre lei: la linea del percorso, nelle curve, è più tonda.
                    if (o.size == b.line.size) (a..z).filter { under[it] }.zipWithNext { p, q -> for (j in p + 1 until q) under[j] = w.along[j] && w.away[j] < UNDER_M }
                    later.add {
                        if ((from until end).none { b.marked(w.at[it]) }) return@add
                        var k = a
                        while (k <= z) {
                            if (under[k]) { k++; continue }
                            val first = k
                            while (k <= z && !under[k]) k++
                            val path = ArrayList((max(a, first - 2)..min(z, k + 1)).map { if (same) w.close[it] ?: pts[it] else pts[it] })
                            // In fondo è dritto: va avanti fin sotto l'altra strada, se no di sbieco ne resterebbe chiuso un angolo.
                            val more = min(b.line.half, o.half)
                            if (path.size > 1) {
                                if (first - 2 <= a && a == from) leaves(b, a, a - 1)?.let { path.add(0, it) }
                                if (k + 1 >= z && z == end - 1) leaves(b, z, end)?.let { path.add(it) }
                                if (first - 2 <= 0 && w.away[0] < touch) path.add(0, toward(path[1], path[0]).let { d -> P(path[0].x + d.x * more, path[0].y + d.y * more) })
                                if (k + 1 >= pts.size - 1 && w.away[pts.size - 1] < touch) path.add(toward(path[path.size - 2], path.last()).let { d -> P(path.last().x + d.x * more, path.last().y + d.y * more) })
                            }
                            b.mouths.add(Mouth(path.map(::toLL), if (b.line.ridden) RIDDEN else b.line.size, o.road!!, o.half))
                        }
                    }
                }
                var i = 0
                while (i < pts.size) {
                    if (w.away[i] == Double.MAX_VALUE) { i++; continue }
                    val from = i
                    while (i < pts.size && w.away[i] < Double.MAX_VALUE) i++
                    stretch(from, i)
                }
                // Una stradina che sbocca e poi le resta accanto: solo dove non sta più sul bordo, e un po' dopo lo sbocco, che resta aperto.
                val beyond = lined[b]
                if ((o.size == RoadWidths.SERVICE || b.line.ridden) && beyond != null && beyond.size * 2 > (if (o.size == RoadWidths.SERVICE) BESIDE_M else LEAVE_MAX_M) && w.away.any { it < TOUCH_M * 2 }) {
                    val free = pts.indices.filter { w.away[it] < Double.MAX_VALUE && !b.again[w.at[it]] }.map { w.at[it] }.toSet()
                    for ((j, v) in beyond) if (w.away[j] == Double.MAX_VALUE && free.none { abs(it - v.second) <= MOUTH_STEPS }) b.mark(v.second)
                }
            }
        }
        // Tra due tratti ripassati uno più corto di così sarebbe un gradino: la strada di sotto è appena più larga di quella del viaggio.
        for (b in big) b.again.indices.filter { b.again[it] }.zipWithNext { p, q -> if ((q - p - 1) * BORDER_STEP_M <= BESIDE_M) b.again.fill(true, p, q) }
        for (put in later) put()
        val out = ArrayList<Beside>()
        for (b in big) {
            var k = 0
            while (k < b.again.size) {
                val first = k
                while (k < b.again.size && b.again[k]) k++
                if (k > first) out.add(Beside(b.line, b.points.subList(first, k + 1), (first until k).filter { b.shut[it] }.map { b.points[it] to b.points[it + 1] }))
                k++
            }
        }
        return out to big.flatMap { it.mouths }
    }

    /**
     * La riga tra una strada e una rampa grande come lei che le corre accanto. Alle larghezze disegnate la rampa le finisce sotto molto prima di dove
     * si uniscono davvero: senza riga sarebbe una strada sola, più larga, e non si capirebbe da che parte stare. Comincia dove lo spazio in mezzo è
     * troppo stretto per restare terreno, e finisce a punta dove della rampa si vedrebbe solo un filo. Dove sono tutte e due su un ponte, che si
     * ridisegna sopra ai bordi, la riga va anche tra le fessure dei ponti ([seams]).
     */
    private fun twins(roads: List<Line>, ours: List<Line>, decks: List<Line>, zoom: Double, mpd: Double, still: Double, seams: MutableList<Shape>): List<Border> {
        if (zoom < BORDER_MIN_ZOOM) return emptyList()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val ramps = roads.filter { it.ramp && it.size >= RoadWidths.STREET }
        if (ramps.isEmpty()) return emptyList()
        val big = roads.filter { !it.ramp && it.size >= RoadWidths.STREET }
        val most = roads.maxOf { it.half }
        val cells = Cells<Pair<Line, Int>>()
        for (o in ramps + big + ours) for (k in 1 until o.points.size) if (dist(o.points[k - 1], o.points[k]) > 0.05) cells.add(o.points[k - 1], o.points[k], o.half + most + edge * (GAP_EDGES * 2 + 1), o to k)
        val out = ArrayList<Border>()
        /** Se in [p] la strada che va verso [d] è su un ponte: il suo, non uno che le passa sopra di traverso. */
        fun deck(p: P, d: P) = decks.any { o -> o.points.zipWithNext().any { (u, v) -> away(p, u, v) < TOUCH_M / 4 && toward(u, v).let { abs(it.x * d.x + it.y * d.y) > PARALLEL } } }
        // Anche il pezzo sul ponte fa parte della strada: da solo può essere più corto della riga più corta.
        // Vale anche per la strada del viaggio: è lì che serve di più sapere che l'uscita è un'altra strada.
        val chains = chains(big, levels = false) + ours
        for (b in chains) {
            val (pts, _) = steps(b.points, TWIN_STEP_M)
            val dirs = List(pts.size) { i -> toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)]) }
            for (side in intArrayOf(1, -1)) {
                /** Quanto della rampa resta fuori dalla strada: niente se lì non ce n'è una, o se in mezzo c'è ancora terreno. */
                val apart = BooleanArray(pts.size)
                val above = BooleanArray(pts.size)
                val flank = ArrayList<Pair<Double, Double>>()
                val rest = Array(pts.size) { i ->
                    val p = pts[i]; val d = dirs[i]
                    var best = Double.MAX_VALUE; var left: Double? = null
                    var street = Double.MAX_VALUE
                    flank.clear()
                    for ((o, k) in cells.at(p)) {
                        if (o === b || o.ramp && o.size != b.size) continue
                        val u = o.points[k - 1]; val v = o.points[k]
                        val s = toward(u, v)
                        // La rampa si segue anche mentre comincia a girare, fino a dove in mezzo si apre il terreno.
                        if (abs(s.x * d.x + s.y * d.y) <= (if (o.ramp) TWIN_TURN else PARALLEL)) continue
                        val far = away(p, u, v)
                        val aside = ((u.x - p.x) * s.y - (u.y - p.y) * s.x) * (if (s.x * d.x + s.y * d.y > 0) -side else side)
                        // Solo ciò che le sta di fianco, non più avanti. Se da quel lato c'è prima un'altra strada, o quella del viaggio, la rampa sta accanto a lei.
                        if (aside <= 0 || aside < far * (if (o.ramp) 0.5 else 0.9) || !o.ramp && far < TOUCH_M) continue
                        if (!o.ramp) street = min(street, far) else if (aside > far * 0.9) flank.add(aside to o.half)
                        if (far >= best) continue
                        val room = max(b.still + o.still + RoadWidths.edge(STILL_ZOOM) / 2 * still * GAP_EDGES * 2, b.half + o.half + edge * GAP_EDGES * 2)
                        best = far
                        if (!o.ramp) { apart[i] = false; above[i] = false; left = null; continue }
                        apart[i] = far >= room
                        above[i] = o.bridge && deck(p, d)
                        left = if (apart[i]) null else far + o.half - b.half
                    }
                    // Una seconda rampa che si unisce alla prima fa con lei un asfalto solo: quello che si vede accanto alla strada arriva fino al suo ciglio.
                    left?.let { flank.filter { (far) -> far < street }.sortedBy { it.first }.fold(it + b.half) { rim, (far, half) -> if (far - half < rim) max(rim, far + half) else rim } - b.half }
                }
                val on = BooleanArray(pts.size) { i -> rest[i].let { it != null && it > edge * TWIN_EDGES } }
                on.indices.filter { on[it] }.zipWithNext { p, q -> if ((q - p) * TWIN_STEP_M <= TWIN_HOLE_M) on.fill(true, p, q) }
                var i = 0
                while (i < pts.size) {
                    if (!on[i]) { i++; continue }
                    val a = i
                    while (i < pts.size && on[i]) i++
                    val z = i - 1
                    // Una rampa che da terra sale sul suo ponte accanto al viadotto: finché è a terra tra le due c'è già il bordo del viadotto, e la riga lo continua.
                    val climbs = (a..z).any { above[it] } && (a..z).any { k -> !above[k] && deck(pts[k], dirs[k]) && rest[k] != null }
                    if ((z - a) * TWIN_STEP_M < BESIDE_M || !climbs && (a..z).count { k -> rest[k].let { it != null && it > edge * TWIN_SEEN } } * TWIN_STEP_M < BESIDE_M) continue
                    // Dove comincia il terreno la riga gli si attacca intera; dove le due si uniscono finisce a punta.
                    fun merges(k: Int) = if (k in rest.indices) !apart[k] else pts[k.coerceIn(rest.indices)].let { p ->
                        // La strada finisce qui: se non ne continua un'altra, anche la riga.
                        chains.none { it !== b && it.size == b.size && (dist(it.points.first(), p) < TOUCH_M || dist(it.points.last(), p) < TOUCH_M) }
                    }
                    val ends = listOf(merges(a - 1), merges(z + 1))
                    fun full(k: Int): Double {
                        fun narrows(m: Double) = (1 - m / RIM_TAPER_M).coerceIn(0.0, 1.0).let { 1 - it * it }
                        return min(if (ends[0]) narrows((k - a) * TWIN_STEP_M) else 1.0, if (ends[1]) narrows((z - k) * TWIN_STEP_M) else 1.0)
                    }
                    fun line(part: IntRange = a..z, off: (Int) -> Double) = part.map { k -> toLL(P(pts[k].x - dirs[k].y * side * off(k), pts[k].y + dirs[k].x * side * off(k))) }
                    out.add(Border(line { b.half * 0.6 }, line { b.half }, line { b.half + edge * full(it) }, if (b.ridden) RIDDEN else b.size, b.size))
                    var j = a
                    while (j <= z) {
                        if (!above[j]) { j++; continue }
                        val from = j
                        while (j <= z && above[j]) j++
                        // Il ponte ridisegnato va un po' oltre il suo pezzo (vedi [bridges]).
                        val more = (TWIN_HOLE_M / TWIN_STEP_M).toInt()
                        val part = max(a, from - more)..min(z, j - 1 + more)
                        val foot = line(part) { b.half }
                        seams.add(Shape(foot + line(part) { b.half + edge * full(it) }.asReversed() + foot[0], b.size, over = true))
                    }
                }
            }
        }
        return out
    }

    /** Un tratto della riga di [strips], accanto alla strada [b]: da [a] a [z], tutta larga tra [from] e [until]. */
    private class Run(val b: Line, val side: Int, val mids: Array<P?>, val sides: Array<P?>, val cut: BooleanArray, val apart: BooleanArray, val from: Int, val until: Int, val a: Int, val z: Int) {
        fun aside(k: Int, m: Double) = P(mids[k]!!.x + sides[k]!!.x * m, mids[k]!!.y + sides[k]!!.y * m)
    }

    /**
     * La riga tra due carreggiate che non hanno il posto per scostarsi: disegnate larghe come le altre si toccano, e senza niente in mezzo sarebbero una
     * strada sola, larga il doppio. Le larghezze restano quelle; la riga sta a metà tra le due, si interrompe dove un'altra strada le attraversa, e
     * finisce a punta dove si uniscono davvero. Così anche tra due strade qualsiasi ad altezze diverse, come una via e il corso in trincea che ha accanto. Accanto alla strada del viaggio, che è più larga e sta sopra, la riga è il suo bordo.
     * Anche mentre sale su un viadotto, [climbs]: i ponti la loro riga ce l'hanno già, ma non accanto al viaggio, e sembrerebbe di essere già arrivati in cima.
     */
    private fun strips(roads: List<Line>, ours: List<Line>, climbs: List<Line>, between: List<List<P>>, passing: List<Shape>, rims: List<Border>, zoom: Double, mpd: Double, still: Double, seams: MutableList<Shape>, railsOver: MutableList<List<LL>>): List<Border> {
        if (zoom < BORDER_MIN_ZOOM) return emptyList()
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val big = chains(roads.filter { !it.ramp && !it.patch && !it.bridge && it.size >= RoadWidths.STREET })
        if (big.isEmpty() && climbs.isEmpty()) return emptyList()
        val out = ArrayList<Border>()
        val most = (roads + ours).maxOf { it.half }
        val order = HashMap<Line, Int>()
        for ((i, l) in big.withIndex()) order[l] = i
        val chain = HashMap<Pair<P, P>, Line>()
        for (l in big) l.points.zipWithNext { a, b -> chain[a to b] = l; chain[b to a] = l }
        val beside = Cells<Triple<Line, P, P>>()
        for (l in big) l.points.zipWithNext { a, b -> if (dist(a, b) > 0.05) beside.add(a, b, l.half + most + edge * (GAP_EDGES * 2 + 3), Triple(l, a, b)) }
        val decks = Cells<Triple<Line, P, P>>()
        if (climbs.isNotEmpty()) for (l in chains(roads.filter { it.bridge && it.oneWay && !it.ramp && !it.patch && it.size >= RoadWidths.STREET })) l.points.zipWithNext { a, b ->
            chain[a to b] = l; chain[b to a] = l
            if (dist(a, b) > 0.05) decks.add(a, b, l.half + most + edge * (GAP_EDGES * 2 + 3), Triple(l, a, b))
        }
        val open = Cells<Pair<P, P>>()
        for (l in between) l.zipWithNext { a, b -> if (dist(a, b) > 0.05) open.add(a, b, SLIT_M, a to b) }
        /** Le strade ripassate sopra a quella del viaggio, con quanto sono larghe da ogni lato. */
        val again = Cells<Triple<Double, P, P>>()
        for (s in passing) (s.wide * RoadWidths.street.at(zoom) * mpd / 2).let { h -> s.points.map(::toXY).zipWithNext { a, b -> if (dist(a, b) > 0.05) again.add(a, b, h + edge, Triple(h, a, b)) } }
        val across = Cells<Triple<Line, P, P>>()
        for (l in roads + ours) if (l.size >= RoadWidths.STREET) l.points.zipWithNext { a, b -> if (dist(a, b) > 0.05) across.add(a, b, l.half * STRIP_LOOK, Triple(l, a, b)) }
        /**
         * Se in [m] un'altra strada passa da una parte all'altra della riga, che va verso [d]: lì c'è un varco. Una via che finisce contro la prima delle due
         * non arriva alla riga e non la apre. Una rampa che le unisce passa di sbieco: il varco è largo quanto è larga davvero, se no sarebbe lungo il doppio.
         * Quelle più basse di [layer] passano sotto e non contano: anche un'autostrada, sotto a una rampa.
         * Accanto al viaggio la riga può correre proprio lungo il centro della carreggiata vicina, [beside]: quella non è una strada che attraversa.
         * Nemmeno una stradina che corre in mezzo alle due e ne ha preso il colore, anche se piega un poco.
         */
        fun gate(m: P, d: P, layer: Int, beside: Line) = across.at(m).any { (t, u, v) ->
            val from = (u.y - m.y) * d.x - (u.x - m.x) * d.y
            val to = (v.y - m.y) * d.x - (v.x - m.x) * d.y
            t.layer >= layer && chain[u to v] !== beside && !(t.patch && alike(toward(u, v), d)) && from * to <= 0 && from != to && abs(((u.x - m.x) * d.x + (u.y - m.y) * d.y) * to - ((v.x - m.x) * d.x + (v.y - m.y) * d.y) * from) < STRIP_AHEAD_M * abs(to - from) &&
                toward(u, v).let { w -> abs((u.x - m.x) * w.y - (u.y - m.y) * w.x) < if (alike(w, d)) STRIP_GATE_M else t.half }
        }
        /** Dove finisce la strada [o], a [near] metri da [p] di fianco a [d], se dietro ce n'è un'altra che la tocca: a metà tra le due. Dove [o] piega, il suo pezzo dopo non è un'altra. */
        fun beyond(p: P, d: P, side: Int, near: Double, o: Line): Double = beside.at(p).filter { (t, u, v) -> t !== o && alike(toward(u, v), d) }.map { (_, u, v) -> away(p, u, v).let { far ->
            val s = toward(u, v); val t = (p.x - u.x) * s.x + (p.y - u.y) * s.y
            if (far > near + TOUCH_M && ((u.y + s.y * t - p.y) * d.x - (u.x + s.x * t - p.x) * d.y) * side > far * 0.9) (near + far) / 2 else Double.MAX_VALUE
        } }.minOrNull() ?: Double.MAX_VALUE
        val runs = ArrayList<Run>()
        for (b in big + ours) {
            val (pts, _) = steps(b.points, TWIN_STEP_M)
            /** A che altezza va il viaggio: quella della strada che ha sotto. */
            val layers = if (!b.ridden) null else IntArray(pts.size) { i ->
                val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                across.at(pts[i]).filter { (t, u, v) -> !t.ridden && alike(toward(u, v), d) && away(pts[i], u, v) < TOUCH_M }.maxOfOrNull { it.first.layer } ?: 0
            }
            /** Il ponte su cui il viaggio sale. */
            val on = arrayOfNulls<Line>(pts.size)
            if (b.ridden && climbs.isNotEmpty()) for ((i, p) in pts.withIndex()) toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)]).let { d ->
                on[i] = climbs.firstOrNull { l -> l.points.zipWithNext().any { (u, v) -> away(p, u, v) < TOUCH_M && alike(toward(u, v), d) } }
            }
            for (side in intArrayOf(1, -1)) {
                val mids = arrayOfNulls<P>(pts.size)
                val sides = arrayOfNulls<P>(pts.size)
                /** Dove un'altra strada le attraversa. */
                val cut = BooleanArray(pts.size)
                /** Dove tra le due si vede già il terreno. */
                val apart = BooleanArray(pts.size)
                for ((i, p) in pts.withIndex()) {
                    val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                    var best = Double.MAX_VALUE; var other: Line? = null; var foot = p
                    // Di due strade che salgono insieme una comincia il ponte qualche metro prima dell'altra: la riga è la stessa.
                    val climb = on[i] ?: (1..CLIMB_STEPS).firstNotNullOfOrNull { k -> on.getOrNull(i - k) ?: on.getOrNull(i + k) }
                    for ((o, u, v) in if (climb == null) beside.at(p) else beside.at(p) + decks.at(p).filter { it.first.layer >= climb.layer }) {
                        if (o === b || !alike(toward(u, v), d)) continue
                        val far = away(p, u, v)
                        if (far >= best) continue
                        val s = toward(u, v)
                        val f = P(u.x + s.x * ((p.x - u.x) * s.x + (p.y - u.y) * s.y), u.y + s.y * ((p.x - u.x) * s.x + (p.y - u.y) * s.y))
                        val aside = ((f.y - p.y) * d.x - (f.x - p.x) * d.y) * side
                        if (aside < far * 0.9) continue
                        best = far; other = o; foot = f
                    }
                    val o = other ?: continue
                    val layer = climb?.layer ?: layers?.get(i) ?: b.layer
                    // Alla stessa altezza, due strade a doppio senso che si toccano sono un incrocio o una piazza.
                    if (o.size != b.size || o.layer == layer && !(o.oneWay && (b.ridden || b.oneWay)) || !b.ridden && order.getValue(o) < order.getValue(b)) continue
                    if (best < STRIP_M) continue
                    // Della strada accanto deve vedersi abbastanza, oltre alla riga. Se subito dopo ce n'è un'altra finisce prima, alla riga tra le due.
                    if (b.ridden && min(best + o.half, beyond(p, d, side, best, o) - edge / 2) - b.half < edge * STRIP_SEEN) continue
                    val m = if (b.ridden) P(p.x - d.y * b.half * side, p.y + d.x * b.half * side) else mix(p, foot, 0.5)
                    // Sotto a un viadotto la riga non si vede: se ne vedrebbe spuntare solo un pezzetto.
                    if (across.at(m).any { (t, u, v) -> t.bridge && t.layer > max(layer, o.layer) && away(m, u, v) < t.half }) continue
                    if (gate(m, d, if (b.ridden) on[i]?.layer ?: b.layer else max(b.layer, o.layer), o)) { cut[i] = true; continue }
                    apart[i] = best >= max(b.still + o.still + RoadWidths.edge(STILL_ZOOM) / 2 * still * GAP_EDGES * 2, b.half + o.half + edge * GAP_EDGES * 2) ||
                        best > b.half + o.half + THIN_M && open.at(m).any { (u, v) -> away(m, u, v) < STRIP_OPEN_M && alike(toward(u, v), d) }
                    mids[i] = m
                    sides[i] = P(-d.y, d.x)
                }
                var i = 0
                while (i < pts.size) {
                    if (mids[i] == null || apart[i]) { i++; continue }
                    var a = i++
                    // Dove le due si aprono molto la strada accanto più vicina cambia di colpo, e la riga farebbe uno scalino: finisce lì.
                    fun follows(k: Int) = mids[k] != null && mids[k - 1] != null && dist(mids[k - 1]!!, mids[k]!!) < STRIP_JUMP_M
                    while (i < pts.size && follows(i) && !apart[i]) i++
                    var z = i - 1
                    val from = a; val until = z
                    // Un poco oltre dove si apre il terreno, sempre più sottile: così la riga gli si attacca senza un gradino.
                    repeat(STRIP_ON) { if (a > 0 && apart[a - 1] && follows(a)) a--; if (z < pts.size - 1 && apart[z + 1] && follows(z + 1)) z++ }
                    runs.add(Run(b, side, mids, sides, cut, apart, from, until, a, z))
                }
            }
        }
        // Una strada cambia pezzo dove sale, anche se intorno non cambia niente: la riga che ha accanto è una sola, e conta tutta insieme.
        val kept = runs.filterTo(ArrayList()) { (it.until - it.from) * TWIN_STEP_M >= BESIDE_M }
        fun Run.ends() = listOf(mids[a]!!, mids[z]!!)
        /** Il capo del tratto che continua [r] oltre [end]. */
        fun next(r: Run, end: P) = kept.filter { it !== r && !it.b.ridden }.flatMap { it.ends() }.filter { dist(it, end) < STRIP_JUMP_M }.minByOrNull { dist(it, end) }
        while (kept.addAll(runs.filter { r -> r !in kept && !r.b.ridden && r.ends().any { next(r, it) != null } })) Unit
        /** Il bordo del viaggio, dove ne ha uno: ripassato accanto a una strada più piccola, o la riga di [Run]. */
        val rim = Cells<Pair<P, P>>()
        for (l in rims.filter { it.with == RIDDEN }.map { b -> b.foot.zip(b.tip) { u, v -> mix(toXY(u), toXY(v), 0.5) } } + kept.filter { it.b.ridden }.map { r -> (r.from..r.until).map { r.aside(it, r.side * edge / 2) } })
            l.zipWithNext { u, v -> rim.add(u, v, edge * STRIP_SAME, u to v) }
        for (r in kept) {
            /** Finisce a punta se lì le due si uniscono; intera dove comincia il terreno, passa un'altra strada o va avanti con un altro pezzo. */
            fun merges(k: Int, end: Int) = (k !in r.mids.indices || !r.cut[k] && !r.apart[k]) && (r.b.ridden || next(r, r.mids[end]!!) == null)
            val first = merges(r.a - 1, r.a); val last = merges(r.z + 1, r.z)
            fun full(k: Int): Double {
                fun narrows(m: Double) = (1 - m / RIM_TAPER_M).coerceIn(0.0, 1.0).let { 1 - it * it }
                if (k < r.from) return (k - r.a).toDouble() / (r.from - r.a)
                if (k > r.until) return (r.z - k).toDouble() / (r.z - r.until)
                return min(if (first) narrows((k - r.a) * TWIN_STEP_M) else 1.0, if (last) narrows((r.z - k) * TWIN_STEP_M) else 1.0)
            }
            if (r.b.ridden) {
                fun line(off: (Int) -> Double) = (r.a..r.z).map { k -> toLL(r.aside(k, r.side * off(k))) }
                out.add(Border(line { -r.b.half * 0.4 }, line { 0.0 }, line { edge * full(it) }, RIDDEN, r.b.size))
                continue
            }
            val before = next(r, r.mids[r.a]!!); val after = next(r, r.mids[r.z]!!)
            fun line(way: Int): List<LL> {
                fun at(k: Int) = r.aside(k, edge / 2 * full(k) * way)
                /** Arriva a metà strada dal tratto dopo, che fa lo stesso: tra i due non resta un buco. */
                fun reach(k: Int, to: P) = at(k).let { p -> toLL(P(p.x + (to.x - r.mids[k]!!.x) / 2, p.y + (to.y - r.mids[k]!!.y) / 2)) }
                return listOfNotNull(before?.let { reach(r.a, it) }) + (r.a..r.z).map { toLL(at(it)) } + listOfNotNull(after?.let { reach(r.z, it) })
            }
            // Tra la riga e il bordo del viaggio della strada in mezzo si vedrebbe solo un filo: basta il bordo.
            fun doubled(k: Int) = r.mids[k]!!.let { m -> rim.at(m).any { (u, v) -> away(m, u, v) < edge * STRIP_SAME } }
            val whole = line(-1).zip(line(1))
            val skip = if (before != null) 1 else 0
            val shown = whole.indices.map { !doubled((r.a + it - skip).coerceIn(r.a, r.z)) }
            var n = 0
            while (n < whole.size) {
                if (!shown[n]) { n++; continue }
                val start = n
                while (n < whole.size && shown[n]) n++
                if (n - start > 1) whole.subList(start, n).let { part -> seams.add(Shape(part.map { it.first } + part.asReversed().map { it.second } + part[0].first, r.b.size)) }
            }
            // Vicino a dove ci entra il viaggio una delle due è ripassata sopra a tutto (vedi [passing]), e coprirebbe mezza riga: lì si ripassa anche lei.
            fun covered(k: Int) = r.mids[k]!!.let { m -> full(k) > 0.99 && again.at(m).any { (h, u, v) -> away(m, u, v) < h + edge / 2 && alike(toward(u, v), P(r.sides[k]!!.y, -r.sides[k]!!.x)) } }
            var k = r.a
            while (k <= r.z) {
                if (!covered(k)) { k++; continue }
                val start = k
                while (k <= r.z && covered(k)) k++
                if (k - start > 1) railsOver.add((start until k).map { toLL(r.mids[it]!!) })
            }
        }
        return out
    }

    /** Le strade con i pezzi uguali che si seguono uniti in uno solo: nei dati una strada cambia pezzo anche dove non cambia niente. [levels]: un ponte è un pezzo a parte. */
    private fun chains(roads: List<Line>, levels: Boolean = true): List<Line> {
        fun same(a: Line, b: Line) = a.size == b.size && a.quiet == b.quiet && a.ramp == b.ramp && a.oneWay == b.oneWay && (!levels || a.layer == b.layer && a.bridge == b.bridge)
        fun key(p: P) = Math.round(p.x * 5) to Math.round(p.y * 5)
        val ends = HashMap<Pair<Long, Long>, ArrayList<Line>>()
        for (l in roads) for (p in listOf(l.points[0], l.points.last())) ends.getOrPut(key(p)) { ArrayList(2) }.add(l)
        val used = HashSet<Line>()
        /** I punti che vengono dopo [l], che finisce in [end]. */
        fun after(l: Line, before: P, end: P): List<P> {
            val out = ArrayList<P>()
            var from = before
            var last = end
            while (true) {
                val next = ends[key(last)].orEmpty().filter { same(it, l) }.takeIf { it.size == 2 }?.firstOrNull { it !in used } ?: return out
                val points = if (key(next.points[0]) == key(last)) next.points else next.points.reversed()
                // Due carreggiate che finiscono nello stesso punto si uniscono: una non è il seguito dell'altra, e la strada non torna indietro.
                if (toward(from, last).let { u -> toward(points[0], points[1]).let { v -> u.x * v.x + u.y * v.y } } < 0) return out
                used.add(next)
                out.addAll(points.drop(1))
                from = points[points.size - 2]
                last = points.last()
            }
        }
        return roads.mapNotNull { l ->
            if (!used.add(l)) return@mapNotNull null
            val on = after(l, l.points[l.points.size - 2], l.points.last())
            val back = after(l, l.points[1], l.points[0])
            if (on.isEmpty() && back.isEmpty()) l
            else Line(back.reversed() + l.points + on, l.size, l.half, l.oneWay, bridge = l.bridge, ramp = l.ramp, quiet = l.quiet, layer = l.layer, road = l.road, still = l.still)
        }
    }

    /** A che piano sta la strada del viaggio [ours] vicino a [p]. */
    private fun under(ours: Line, roads: List<Line>, p: P): Int {
        val q = ours.points.minByOrNull { dist(it, p) } ?: return 0
        return roads.filter { it.bridge && away(q, it.points) < TOUCH_M * 2 && it.points.any { e -> away(e, ours.points) < TOUCH_M * 2 } }.maxOfOrNull { if (it.layer == 0) 1 else it.layer } ?: 0
    }

    /** Un tratto di [line] a cui corre accanto un'altra strada: lì il suo bordo si ripassa. In [shut] passa su un ponte sopra a quella. */
    private class Beside(val line: Line, val points: List<P>, val shut: List<Pair<P, P>>)

    /**
     * Il bordo ripassato lungo [b], un lato alla volta e solo dove niente lo apre: gli sbocchi [mouths] e i pezzi di incrocio [shapes]. Dove l'altra
     * strada entra di sbieco finisce a punta; i pezzetti che resterebbero soli tra due aperture non si disegnano.
     */
    private fun rims(b: Beside, mouths: List<Mouth>, shapes: List<Shape>, roads: List<Line>, zoom: Double, mpd: Double): List<Border> {
        val half = b.line.half
        val edge = RoadWidths.edge(zoom) / 2 * mpd
        val with = if (b.line.ridden) RIDDEN else b.line.size
        val far = half + edge
        val x0 = b.points.minOf { it.x } - far; val x1 = b.points.maxOf { it.x } + far
        val y0 = b.points.minOf { it.y } - far; val y1 = b.points.maxOf { it.y } + far
        fun close(l: List<P>, room: Double) = l.maxOf { it.x } > x0 - room && l.minOf { it.x } < x1 + room && l.maxOf { it.y } > y0 - room && l.minOf { it.y } < y1 + room
        /** Le linee larghe che coprono un punto: quelle che aprono il bordo, e tutte le altre strade. */
        class Wide(val points: List<P>, val half: Double, val size: Int, val ramp: Boolean)
        val open = mouths.filter { it.with == with }.map { m -> Wide(m.points.map(::toXY), m.halfM, m.road.size, m.road.ramp) }.filter { it.points.size > 1 && close(it.points, it.half) }
        val areas = shapes.filter { it.with == with }.map { it.points.map(::toXY) }.filter { close(it, 0.0) }
        val others = roads.filter { it !== b.line && !it.ridden && close(it.points, it.half) }.map { Wide(it.points, it.half, it.size, it.ramp) }
        // Con il loro bordo, che è la riga che le divide dalle rampe.
        val besides = others.filter { !it.ramp }.map { Wide(it.points, it.half + edge, it.size, false) }
        /** Dentro la linea larga, senza le sue estremità, che sono dritte. */
        fun Wide.over(p: P): P? {
            for (i in 1 until points.size) {
                val u = points[i - 1]; val v = points[i]
                val l = dist(u, v)
                if (l < 1e-6) continue
                val t = ((p.x - u.x) * (v.x - u.x) + (p.y - u.y) * (v.y - u.y)) / l
                if ((t < 0 && i == 1) || (t > l && i == points.size - 1)) continue
                // Metà della larghezza di quella che copre, non di [b]: il nome è lo stesso.
                if (away(p, u, v) < this.half) return toward(u, v)
            }
            return null
        }
        // Il fianco della strada punto per punto; negli spigoli la direzione gira un poco alla volta.
        class Spot(val p: P, val n: P, val t: P)
        val (pts, _) = steps(b.points, max(RIM_STEP_M, finest))
        val out = ArrayList<Border>()
        for (side in intArrayOf(1, -1)) {
            val spots = ArrayList<Spot>()
            for ((i, p) in pts.withIndex()) {
                val before = if (i > 0) toward(pts[i - 1], p) else toward(p, pts[1])
                val after = if (i < pts.size - 1) toward(p, pts[i + 1]) else before
                val turn = atan2(before.x * after.y - before.y * after.x, before.x * after.x + before.y * after.y)
                val n = ceil(abs(turn) / RIM_TURN).toInt()
                for (k in 0..n) {
                    val a = if (n == 0) 0.0 else turn * k / n
                    val t = P(before.x * cos(a) - before.y * sin(a), before.x * sin(a) + before.y * cos(a))
                    spots.add(Spot(p, P(-t.y * side, t.x * side), t))
                }
            }
            // Nell'interno di una curva stretta il fianco dei due tratti si incrocia: i punti che cadono dentro la strada non servono.
            val clear = spots.filter { s -> P(s.p.x + s.n.x * far, s.p.y + s.n.y * far).let { q -> away(q, b.points) > far - 0.2 } }
            val rim = BooleanArray(clear.size) { i ->
                val s = clear[i]
                val q = P(s.p.x + s.n.x * (half + edge * 0.5), s.p.y + s.n.y * (half + edge * 0.5))
                val opened = open.mapNotNull { o -> o.over(q)?.let { o to it } }
                // Una rampa apre il bordo solo dove si vede: non nella metà che resta sotto alla sua strada, se quella passa sotto a [b].
                val lower = opened.isNotEmpty() && opened.all { (o, u) -> o.ramp && besides.any { w -> w.size == o.size && w.over(q)?.let { alike(it, u) } == true } }
                lower || opened.isEmpty() && (areas.none { inside(q, it) } || b.shut.any { (u, v) -> away(s.p, u, v) < 0.5 })
            }
            fun gap(i: Int, j: Int) = dist(clear[i].p, clear[j].p)
            var i = 0
            while (i < clear.size) {
                if (!rim[i]) { i++; continue }
                val a = i
                while (i < clear.size && rim[i]) i++
                val z = i - 1
                /** Se il bordo si ferma qui perché un'altra strada entra in questa: null se non si ferma, se no quanto va nella stessa direzione. */
                fun stops(k: Int, next: Int): Double? {
                    val s = clear[k.coerceIn(clear.indices)]
                    val g = clear.getOrNull(next) ?: s
                    val shift = if (next in clear.indices) 0.0 else if (next < 0) -2.0 else 2.0
                    val q = P(g.p.x + g.n.x * (half + edge * 0.5) + s.t.x * shift, g.p.y + g.n.y * (half + edge * 0.5) + s.t.y * shift)
                    val along = (open + others).mapNotNull { it.over(q) }.maxOfOrNull { abs(it.x * s.t.x + it.y * s.t.y) }
                    return along ?: if (areas.any { inside(q, it) }) 0.0 else null
                }
                val first = stops(a, a - 1)
                val last = stops(z, z + 1)
                val at = DoubleArray(z - a + 1)
                for (k in a + 1..z) at[k - a] = at[k - a - 1] + gap(k - 1, k)
                val long = at.last()
                val aslant = listOf(first, last).map { it != null && it > RIM_ASLANT }
                if (z == a || (first != null && last != null && long < if (aslant.all { it }) RIM_TAPER_M * 2 else RIM_ALONE_M)) continue
                // Si stringe prima poco e poi di più: così dal bordo intero non si vede lo spigolo.
                val taper = min(RIM_TAPER_M, long)
                fun narrows(m: Double) = (1 - m / taper).coerceIn(0.0, 1.0).let { 1 - it * it }
                fun full(k: Int): Double {
                    val u = if (aslant[0]) narrows(at[k - a]) else 1.0
                    val v = if (aslant[1]) narrows(long - at[k - a]) else 1.0
                    return min(u, v)
                }
                fun line(off: (Int) -> Double) = (a..z).map { k -> clear[k].let { s -> toLL(P(s.p.x + s.n.x * off(k), s.p.y + s.n.y * off(k))) } }
                out.add(Border(line { half * 0.6 }, line { half }, line { half + edge * full(it) }, with, b.line.size))
            }
        }
        return out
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
            if (which(m) && away(p, a, b) < m.halfM + room) m.with else -1
        } ?: -1
    }

    // --- Spazi stretti tra le strade ---

    /**
     * Prima tra le strade vere e proprie, poi anche tra le stradine, che hanno un bordo più sottile e quindi si chiudono solo quando sono più vicine
     * (vedi [RoadGaps]). Il colore è quello della strada più piccola, o della corsia spenta, che c'è attorno.
     */
    private fun kind(size: Int, quiet: Boolean, ramp: Boolean) = if (quiet) 0 else if (ramp && size >= RoadWidths.STREET) RAMP_KIND + size else size + 2
    private fun kind(l: Line) = kind(l.size, l.quiet, l.ramp) + if (l.bridge) BRIDGE_KIND else 0

    /** In mezzo a una rampa disegnata stretta e alla strada accanto, dove non si toccano: è stata scostata apposta, e quello spazio non si riempie. */
    private fun besideRamps(roads: List<Line>): List<List<P>> {
        val out = ArrayList<List<P>>()
        for (l in roads) if (l.road?.slim == true) {
            val big = roads.filter { !it.ramp && !it.tunnel && it.size >= l.size && it !== l }
            val (pts, _) = steps(l.points, 1.0)
            var run = ArrayList<P>()
            fun close() { if (run.size > 1) out.add(run); run = ArrayList() }
            for ((i, p) in pts.withIndex()) {
                val d = toward(pts[max(0, i - 1)], pts[min(pts.size - 1, i + 1)])
                val foot = big.flatMap { o -> o.points.zipWithNext { a, b -> Triple(o, a, b) } }.filter { (_, a, b) -> alike(toward(a, b), d) }.minByOrNull { (o, a, b) -> away(p, a, b) - o.half }
                val room = foot?.let { (o, a, b) -> away(p, a, b) - o.half - l.half } ?: 0.0
                if (foot == null || room < THIN_M || room > SLIM_KEEP_M) { close(); continue }
                val (_, a, b) = foot
                val u = toward(a, b)
                val t = ((p.x - a.x) * u.x + (p.y - a.y) * u.y).coerceIn(0.0, dist(a, b))
                val q = P(a.x + u.x * t, a.y + u.y * t)
                run.add(mix(p, q, (l.half + room / 2) / dist(p, q)))
            }
            close()
        }
        return out
    }

    private fun gaps(roads: List<Line>, ours: List<Line>, tunnels: List<Line>, joints: List<Shape>, openings: Openings, circles: List<Circle>, c: P, still: Double, mpd: Double, around: Double, before: Slits?, between: List<List<P>>): Pair<List<Shape>, Slits> {
        val out = ArrayList<Shape>()
        val edge = RoadWidths.edge(STILL_ZOOM) / 2 * still
        val room = edge * GAP_EDGES
        // A gradini: con celle un filo più grandi a ogni disegno, uno spazio al limite si aprirebbe e si chiuderebbe di continuo.
        val cell = CELL_M * 2.0.pow(floor(log2((mpd / 3).coerceIn(CELL_M, CELL_FAR_M) / CELL_M) * CELL_STEPS + 1e-6) / CELL_STEPS)
        val grid = RoadGaps(c.x, c.y, around, cell, room)
        // Le stradine no: tra due stradine su un ponte non ci sono carreggiate, ma può esserci una rotonda piccola.
        val lanes = booleanArrayOf(false, true).map { kind(RoadWidths.SERVICE, it, false) + BRIDGE_KIND }
        grid.bridge = { it >= BRIDGE_KIND && it !in lanes }
        grid.round = { x, y -> circles.any { it.from(P(x, y)) < it.r } }
        val now = Slits(kx, grid.memory(), grid.memory())
        // Quanto deve essere largo uno spazio lungo così perché resti: uno piccolo non resta mai, uno lungo divide due strade e gli basta meno.
        // Tra due carreggiate veloci e le loro rampe anche uno di cento metri sembra un trattino scuro in mezzo all'asfalto.
        // Fino a mezzo isolato si riempie anche se è un po' più largo; oltre no, perché può esserci davvero qualcosa in mezzo, come un canale.
        fun fast(kinds: Int) = kinds and (FAST_KINDS or (FAST_KINDS shl BRIDGE_KIND)).inv() == 0
        fun needed(k: Double) = { length: Double, kinds: Int ->
            val fast = fast(kinds)
            when {
                length < RoadGaps.SPECK_M -> Double.MAX_VALUE
                length < SHORT_M -> k * room * WIDE
                fast && length < FAST_SHORT_M -> k * room * FAST_WIDE
                length < if (fast) FAST_LONG_M else LONG_M -> k * room
                else -> k * room * NARROW
            }
        }
        val sliver = { length: Double, kinds: Int -> length < if (fast(kinds)) FAST_SHORT_M else LONG_M }
        val beside = Cells<Triple<Line, P, P>>()
        for (l in roads + ours) if (l.size >= RoadWidths.STREET && !l.ramp && !l.bridge) l.points.zipWithNext { a, b -> beside.add(a, b, l.still + edge, Triple(l, a, b)) }
        /**
         * Se una stradina ci finisce appena dentro e tutto attorno ci sono strade grandi: la più piccola di quelle. Strade grandi solo da una parte
         * non bastano: è la fessura tra una strada e la stradina che le corre accanto, ed è della stradina.
         */
        fun among(outline: List<DoubleArray>): Int? {
            val c = P(outline.sumOf { it[0] } / outline.size, outline.sumOf { it[1] } / outline.size)
            val big = outline.mapNotNull { o -> P(o[0], o[1]).let { p -> beside.at(p).filter { (l, a, b) -> away(p, a, b) < l.still + cell * 1.5 }.minByOrNull { (l, a, b) -> away(p, a, b) - l.still } } }
            if (big.size <= outline.size * AMONG) return null
            // Da che parte sta lo spazio, visto da ogni strada.
            val sides = big.map { (_, a, b) -> toward(a, b).let { u -> if ((c.x - a.x) * -u.y + (c.y - a.y) * u.x > 0) P(-u.y, u.x) else P(u.y, -u.x) } }
            val apart = sides.count { it.x * sides[0].x + it.y * sides[0].y < 0.5 }
            return if (min(apart, big.size - apart) > big.size * AMONG_SIDE) big.minOf { it.first.size } else null
        }
        val below = Cells<Triple<Line, P, P>>()
        for (l in tunnels) l.points.zipWithNext { a, b -> below.add(a, b, l.still, Triple(l, a, b)) }
        // In mezzo a due carreggiate divise lo spazio resta, stretto o largo che sia: è quello che le divide.
        for (l in between) l.zipWithNext { a, b -> grid.keep(a.x, a.y, b.x, b.y) }
        for (lanes in booleanArrayOf(false, true)) {
            if (lanes && roads.none { it.size == RoadWidths.SERVICE }) break
            // Le stradine si aggiungono alla stessa griglia, che ha già tutto il resto.
            for (l in roads + ours) {
                if (lanes != (l.size == RoadWidths.SERVICE)) continue
                val flat = l.size >= RoadWidths.STREET || l.ridden
                val kind = kind(l)
                val pts = l.points
                val last = pts.size - 1
                // Vicino all'estremità anche un vertice in linea è tagliato dritto: tondo, sporgerebbe oltre la fine.
                fun flat(i: Int, end: Int, next: Int) = flat && (i == end || dist(pts[i], pts[end]) < l.still && toward(pts[i], pts[i + next]).let { u -> toward(pts[end], pts[i]).let { it.x * u.x + it.y * u.y > PARALLEL } })
                for (i in 1..last) grid.road(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, l.still, kind, flat(i - 1, 0, 1), flat(i, last, -1), l.still - l.half)
            }
            if (!lanes) for (j in joints) grid.area(j.points.map { p -> toXY(p).let { doubleArrayOf(it.x, it.y) } })
            val k = if (lanes) RoadWidths.SERVICE_EDGE else 1.0
            for (g in grid.gaps(room / 2 * k, needed(k), if (lanes) before?.lanes else before?.roads, if (lanes) now.lanes else now.roads, if (lanes) null else sliver) { x, y -> circles.any { it.from(P(x, y)) < it.r * 0.6 } }) {
                // Accanto a un ponte il colore è della strada di sotto, che ci passa davvero.
                val low = g.kinds and ((1 shl BRIDGE_KIND) - 1)
                val kinds = if (low != 0) low else g.kinds shr BRIDGE_KIND
                // Quelli tra le strade sono già stati riempiti, con il loro raggio.
                if (lanes && kinds and 3 == 0) continue
                // Tra un ponte e la strada che ci passa sotto non c'è nessun angolo.
                if (g.open && low != 0 && low != g.kinds && g.length < edge * GAP_EDGES * 6) continue
                // Nemmeno tra una strada e la rampa che le passa sotto, dove la rampa entra in galleria. Uno spazio chiuso tutto attorno si riempie lo stesso.
                if (g.open && kinds shr RAMP_KIND != 0 && g.outline.count { o -> P(o[0], o[1]).let { p -> below.at(p).any { (l, a, b) -> away(p, a, b) < l.still } } } > g.outline.size * UNDER_SHARE) continue
                fun ring(l: List<DoubleArray>) = l.map { toLL(P(it[0], it[1])) }
                // Accanto a una rampa è della rampa, che sta sotto alle altre: così non ne copre un pezzo.
                val ramps = kinds shr RAMP_KIND and 7
                val among = if (lanes && g.length < AMONG_M) among(g.outline) else null
                val ramp = ramps != 0 && (!lanes || among != null)
                val size = when {
                    ramp -> Integer.numberOfTrailingZeros(ramps)
                    lanes -> among ?: RoadWidths.SERVICE
                    else -> Integer.numberOfTrailingZeros(kinds) - 2
                }
                val quiet = lanes && among == null && kinds and 1 != 0
                // Tra due carreggiate, o accanto a una rampa, si è sulla stessa strada: si riempie tutto. Se no il bordo si apre solo allo sbocco.
                val with = g.outline.map { P(it[0], it[1]) }.let { if (ramp || size > RoadWidths.STREET) openings.at(it) else openings.around(it, quiet) }
                out.add(Shape(ring(g.outline), size, ramp = ramp, quiet = quiet, with = with, holes = g.holes.map(::ring)))
            }
        }
        return out to now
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
    private fun rings(lines: List<Line>, greens: List<Green>, zoom: Double, mpd: Double, route: List<P>, under: MutableList<Circle>): Triple<List<Shape>, List<Shape>, List<Circle>> {
        val rings = ArrayList<Shape>()
        val islands = ArrayList<Shape>()
        val circles = ArrayList<Circle>()
        val street = RoadWidths.street.at(zoom)
        fun put(l: Line, points: List<P>, c: Circle) {
            // Se ci passa sopra su un viadotto il viaggio non ci gira: la rotonda resta sotto, come per chiunque.
            fun above(p: P) = lines.any { o -> o.bridge && o.layer > l.layer && away(p, o.points) < TOUCH_M }
            val ours = route.any { c.from(it) < c.r * 1.2 && !above(it) }
            val (middle, r, round) = rounded(points) ?: smoothed(points)
            val k = if (ours) RoadWidths.ridden.at(zoom) / street
                else (1 + l.size * 0.5) * (if (l.size > RoadWidths.STREET && l.oneWay) RoadWidths.half(zoom) else 1.0)
            val half = k * street * mpd / 2
            val free = max(0.52, max(min(0.75, 5 * mpd / r), 1 - half / r))
            // Se ci si gira attorno la linea del viaggio non deve coprirne un pezzo: meglio un'isola più piccola ma intera.
            val share = if (ours) min(free, (away(middle, route) - (RoadWidths.route.at(zoom) * 0.5 + RoadWidths.edge(zoom) * 0.17) * mpd) / r) else free
            circles.add(Circle(middle.x, middle.y, r, half, l.size))
            // L'anello si ripassa sopra a tutte le strade: un viadotto che ci passa sopra ne sarebbe tagliato, come se la rotonda fosse lassù. Se però il
            // viaggio ci gira, chi guida deve vedere l'isola e da che parte starle: l'anello resta in vista, e ci passano sopra i bordi del viadotto.
            val below = lines.any { o -> o.bridge && o.layer > l.layer && (1 until o.points.size).any { i -> away(middle, o.points[i - 1], o.points[i]) < r + half + o.half } }
            val low = below && !ours
            if (below && ours) under.add(circles.last())
            // La linea si chiude ripassando il suo primo tratto: se no sul ciglio di fuori, tra i due capi, resta una crepa scura.
            rings.add(Shape((round + round[1]).map(::toLL), l.size, wide = k, low = low))
            // Dove non ci sta nemmeno un puntino, niente isola: metà coperta dal percorso sembrerebbe un difetto.
            if (!ours || share * r > ISLAND_MIN_DP * mpd) islands.add(Shape(round.map { toLL(mix(middle, it, share)) }, l.size, green = toLL(middle).let { p -> greens.any { p in it } }, low = low))
        }
        val found = ArrayList<Circle>()
        for (l in lines) {
            val c = circle(l.points) ?: continue
            if (c.r > RING_MAX_M || found.any { hypot(it.x - c.x, it.y - c.y) < 6 }) continue
            found.add(c)
            put(l, l.points, c)
        }
        // Anelli che nei dati non sono un pezzo solo: dove una strada gira di 125 gradi in meno di 70 metri si prova il centro del cerchio.
        val segs = lines.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        for (l in lines) {
            val q = l.points
            for (i in 0 until q.size - 3) {
                var turned = 0.0
                var length = 0.0
                var j = i + 1
                while (j < q.size - 1 && abs(turned) < 2.2 && length < 70) {
                    val before = atan2(q[j].y - q[j - 1].y, q[j].x - q[j - 1].x)
                    val after = atan2(q[j + 1].y - q[j].y, q[j + 1].x - q[j].x)
                    turned += Geo.angleDiff(after, before)
                    length += dist(q[j], q[j - 1])
                    j++
                }
                if (abs(turned) < 2.2) continue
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
    private fun joints(roads: List<Line>, all: List<Line>, lanes: List<Line>, ours: List<Line>, zoom: Double, mpd: Double, circles: List<Circle>, route: List<P>, wide: List<Circle>, bare: List<List<P>>): List<Shape> {
        val out = ArrayList<Shape>()
        // Punti quasi uguali darebbero direzioni a caso.
        val lines = roads.mapNotNull { l ->
            val pts = ArrayList<P>()
            for (p in l.points) if (pts.isEmpty() || dist(p, pts.last()) > 0.3) pts.add(p)
            if (pts.size > 1) Line(pts, l.size, l.half, l.oneWay, ramp = l.ramp) else null
        }
        val segs = all.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }
        val bridges = all.filter { it.bridge && it.layer >= 0 }
        mouths(out, lines, segs, circles + wide, bare, bridges)
        val ridden = ArrayList<Shape>()
        mouths(ridden, ours, segs, circles + wide, bare, bridges)
        narrowings(ridden, ours, segs, lanes.flatMap { l -> l.points.zipWithNext { a, b -> Seg(a, b, l.size, l.half) } }, circles, route, max(25.0, 13 * mpd))
        merges(out, lines, segs, max(12.0, 7 * mpd))
        bends(out, lines, segs, circles)
        // Se tocca una strada più grande resta sotto di lei.
        return out + ridden.map { s ->
            val near = s.points.map(::toXY)
            Shape(s.points, s.size, with = if (segs.none { g -> g.size > s.size && near.any { away(it, g.a, g.b) < g.half } }) RIDDEN else -1)
        }
    }

    /** Un raccordo della strada del viaggio si disegna sopra a tutto. Se però ci passa sopra il ponte di un'altra strada, va con le strade di sotto: se no cancellerebbe il ponte. */
    private fun underBridges(s: Shape, roads: List<Line>, ours: List<Line>): Shape {
        if (s.with != RIDDEN) return s
        val l = s.points.map(::toXY)
        val x0 = l.minOf { it.x }; val x1 = l.maxOf { it.x }; val y0 = l.minOf { it.y }; val y1 = l.maxOf { it.y }
        val over = roads.any { b ->
            b.bridge && b.layer >= 0 && b.size >= RoadWidths.STREET && b.points.minOf { it.x } < x1 && b.points.maxOf { it.x } > x0 && b.points.minOf { it.y } < y1 && b.points.maxOf { it.y } > y0 &&
                steps(b.points, 2.0).first.any { inside(it, l) } && ours.none { o -> away(b.points.first(), o.points) < TOUCH_M || away(b.points.last(), o.points) < TOUCH_M }
        }
        return if (over) Shape(s.points, s.size, s.wide, bare = s.bare, over = s.over, ramp = s.ramp) else s
    }

    /** Imbocchi delle rotonde piccole: un cerchio che tocca il ciglio della strada e l'anello, e si riempie lo spazio tra i tre. */
    private fun mouths(out: MutableList<Shape>, lines: List<Line>, segs: List<Seg>, circles: List<Circle>, bare: List<List<P>>, bridges: List<Line>) {
        for (c in circles) {
            val rim = c.r + c.half
            val fillet = (rim * 0.5).coerceIn(3.0, 9.0)
            val center = P(c.x, c.y)
            val reach = fillet * 3
            // Un ponte che scavalca l'anello non ci sbocca.
            val over = bridges.filter { b -> abs(c.from(b.points.first()) - c.r) > TOUCH_M && abs(c.from(b.points.last()) - c.r) > TOUCH_M && b.points.any { c.from(it) < rim } }
            for (l in lines) {
                val q = l.points
                if (q.none { c.from(it) < c.r + max(3.0, c.half) }) continue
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
                    if (over.any { away(start, it.points) < TOUCH_M }) continue
                    val path = arrayListOf(start)
                    var j = if (v > 0) i else i - 1
                    var m = 0.0
                    while (j in q.indices && m < reach) {
                        val len = dist(q[j], path.last())
                        if (m + len >= reach) { path.add(mix(path.last(), q[j], (reach - m) / len)); m = reach }
                        else { path.add(q[j]); m += len }
                        j += v
                    }
                    if (m < reach - 0.1) {
                        val more = along(segs, path.last(), toward(path[path.size - 2], path.last()), reach - m, l.size)
                        more?.let { path.addAll(it.points.drop(1)) }
                    }
                    // La strada può girare subito fuori dall'anello: il cerchio si cerca lungo il suo ciglio vero, non lungo una retta.
                    val m0 = DoubleArray(path.size)
                    for (k in 1 until path.size) m0[k] = m0[k - 1] + dist(path[k - 1], path[k])
                    val first = toward(path[0], path[1])
                    val last = toward(path[path.size - 2], path.last())
                    fun on(s: Double): P {
                        if (s <= 0) return P(path[0].x + first.x * s, path[0].y + first.y * s)
                        if (s >= m0.last()) return P(path.last().x + last.x * (s - m0.last()), path.last().y + last.y * (s - m0.last()))
                        val k = m0.indexOfFirst { it >= s }.coerceAtLeast(1)
                        return mix(path[k - 1], path[k], (s - m0[k - 1]) / (m0[k] - m0[k - 1]).coerceAtLeast(1e-9))
                    }
                    // Si parte dal punto più vicino al centro: da lì il ciglio esce dall'anello una volta sola.
                    val nearest = -((path[0].x - c.x) * first.x + (path[0].y - c.y) * first.y)
                    for (g in intArrayOf(1, -1)) {
                        /** Il punto a [far] metri dal centro della strada, dalla parte che si guarda. */
                        fun side(s: Double, far: Double): P {
                            val d2 = toward(on(s - 1.5), on(s + 1.5))
                            return on(s).let { P(it.x - d2.y * g * far, it.y + d2.x * g * far) }
                        }
                        fun leaves(far: Double, r: Double): Double? {
                            var s = nearest
                            if (c.from(side(s, far)) > r) return null
                            while (s < m0.last() && c.from(side(s, far)) <= r) s += 0.5
                            if (s >= m0.last()) return null
                            var lo = s - 0.5
                            repeat(12) { ((lo + s) / 2).let { if (c.from(side(it, far)) <= r) lo = it else s = it } }
                            return s
                        }
                        val foot = leaves(l.half + fillet, rim + fillet) ?: continue
                        val corner = leaves(l.half - 0.6, rim - 0.6) ?: continue
                        if (corner >= foot) continue
                        val o = side(foot, l.half + fillet)
                        val from = side(foot, l.half).let { atan2(it.y - o.y, it.x - o.x) }
                        val sweep = (atan2(c.y - o.y, c.x - o.x) - from).let { atan2(sin(it), cos(it)) }
                        val arc = (0..10).map { k -> (from + sweep * k / 10).let { P(o.x + fillet * cos(it), o.y + fillet * sin(it)) } }
                        val shape = arc + mix(arc[10], center, 0.05) + (0..4).map { k -> side(corner + (foot - corner) * k / 4, l.half - 0.6) }
                        // Dove due strade più grandi entrano vicine lì è già asfalto loro: il raccordo sarebbe una punta di un altro colore.
                        val middle = arc[5]
                        // Dalla parte di un'isola niente curva: ne coprirebbe metà.
                        if (bare.any { b -> b.any { dist(it, middle) < fillet } || b.size == 2 && (1..3).any { k -> inside(mix(b[0], b[1], k / 4.0), shape) } }) continue
                        // Prende il colore della più piccola delle due: quello di una strada grande sull'anello di una via sarebbe una scheggia chiara.
                        val size = min(l.size, c.size)
                        if (segs.any { it.size > size && away(middle, it.a, it.b) < it.half }) continue
                        out.add(Shape((shape + shape[0]).map(::toLL), size, ramp = l.ramp && size == l.size))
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
                    ribbon(out, startingAt(q, road.points, from, from + len), size, 1.5) { s -> riddenHalf + (road.half - riddenHalf) * ease((s - from) / len) }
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

    /**
     * [path] che comincia proprio da [p]: la linea del viaggio non sta mai esattamente su quella della mappa, e anche mezzo metro farebbe un
     * gradino. Fino a [keep] metri resta spostata così, poi torna piano al suo posto entro [back].
     */
    private fun startingAt(p: P, path: List<P>, keep: Double, back: Double): List<P> {
        val (pts, at) = steps(path, 1.5)
        val x = p.x - path[0].x
        val y = p.y - path[0].y
        return pts.mapIndexed { i, q -> (1 - ease((at[i] - keep) / max(1.0, back - keep))).let { k -> P(q.x + x * k, q.y + y * k) } }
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

    /** Dove una strada larga il doppio di [half] finisce contro una più piccola che passa, [over], che lì va verso [dir]; [back] è da dove arriva. */
    private class Cut(val p: P, val back: P, val half: Double, val over: Line, val dir: P)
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
        /** Fino a quanto può essere lungo un pezzetto di stradina che si vede solo in mezzo a un incrocio. */
        private const val PEEK_M = 17.0
        /** Un passaggio più lungo di così è una galleria. */
        const val PASSAGE_MAX_M = 40.0
        /** Due strade corrono accanto se fanno meno di 10 gradi. */
        private const val PARALLEL = 0.985
        /** Fin dove si disegnano le strade, rispetto alle altre forme. */
        const val FAR_REACH = 1.5
        /** Coseno dell'angolo entro cui una stradina va avanti in un'altra. */
        private const val LANE_TURNS = 0.2
        private const val TIP_CELL_M = 32.0
        private const val TIP_POINTS = 24
        private const val CELL_M = 0.5
        private const val CELL_FAR_M = 1.0
        /** In quanti gradini la cella raddoppia. */
        private const val CELL_STEPS = 3
        /** Due strade con un punto così vicino sono unite; se no una passa sopra l'altra. */
        private const val TOUCH_M = 1.5
        /** Due strade che si incontrano hanno un punto in comune, a meno degli arrotondamenti. */
        private const val SAME_M = 0.3
        /** Quanto spazio può esserci, al massimo, tra le due carreggiate di un ponte. */
        private const val TWIN_M = 8.0
        /** Fino a quanti metri lo spazio tra due ponti affiancati, sopra una strada del loro stesso colore, si vede come una strada sola. */
        private const val SLIT_M = 5.5
        /** Il bordo dei ponti sta dove sta quello di tutte le strade, che è appena sotto: entra nella strada solo di un filo, se no sembra più grosso. */
        private const val RAIL_ASIDE = 0.4
        /** Per quanti metri un viadotto deve correre accanto a una strada a terra perché il suo bordo si veda anche lì. */
        private const val FLANK_M = 80.0
        /** Fino a quanti metri dall'imbocco una galleria si disegna ancora come la strada fuori, se lì comincia l'incrocio che ha sopra. */
        private const val ENTRANCE_M = 20.0
        /** Se il bordo di un ponte si interrompe per meno di così è sempre lo stesso. */
        private const val HOP_M = 4.0
        /** Un raccordo comincia sul ciglio della sua strada, a meno di così. */
        private const val RIM_M = 0.5
        /**
         * Tra due ponti affiancati lo spazio fino a quattro bordi, contati a metà, è tutto bordo: della strada che ci passa sotto si vedrebbero solo dei
         * trattini chiari. Se però lì in mezzo ne corre una, solo finché ci stanno i due bordi e poco più.
         */
        private const val SEAM = 8.0
        private const val SEAM_THIN = 5.2
        private const val THIN_M = 0.1
        /** La sua larghezza, rispetto a quella che ogni strada ha in più da tutte e due le parti. */
        const val RAIL_WIDE = 0.6
        /** Quanto può starle di fianco, nelle curve, la linea del percorso alla strada su cui si viaggia. */
        private const val UNDER_M = 4.0
        /** Coseno dell'angolo tra il viaggio e la strada su cui sta, per quanti metri almeno ci sta, e quanto le altre le entrano sotto. */
        private const val SAME_ROAD = 0.94
        private const val TAPER_M = 14.0
        private const val SAME_ROAD_M = 20.0
        private const val LAP_UNDER_M = 6.0
        private const val LAP_UNDER_MAX_M = 60.0
        private const val LAP_CLOSE_M = 0.6
        /** Una strada in mezzo a due carreggiate per più di così è una strada a parte, e ha il suo colore. */
        private const val MIDDLE_M = 60.0
        /** Per quanto, dove il viaggio comincia, la sua strada resta sopra a quella che di solito la copre. */
        private const val OVER_MAX_M = 250.0
        private const val SLIVER = 0.7
        private const val AMONG = 0.55
        private const val AMONG_M = 25.0
        /** Quanta parte del contorno deve avere una strada grande da un'altra parte. */
        private const val AMONG_SIDE = 0.15
        /** Quanta parte del contorno di uno spazio sta sopra una rampa in galleria perché sia lo spazio tra lei e la strada sotto cui passa. */
        private const val UNDER_SHARE = 0.2
        /** Una strada si stringe in almeno tanti metri per ogni metro di larghezza. */
        private const val SHORT_END = 6.0
        /** Due strade che si sfiorano per meno di così non hanno un bordo in mezzo, che resterebbe un segno da solo. */
        private const val BESIDE_M = 30.0
        /** Quanto di una rampa deve restare fuori da una strada grande come lei, in bordi: il suo, e un po' di strada. */
        private const val TWIN_EDGES = 1.7
        /** E quanto deve restarne per almeno [BESIDE_M] metri: se la rampa non si vede bene da nessuna parte, la riga lascerebbe solo un filo, che sembra un graffio. */
        private const val TWIN_SEEN = 3.0
        private const val TWIN_STEP_M = 2.0
        /** Due linee più vicine di così possono essere una strada sola (vedi [RoadLines]). */
        private const val STRIP_M = 5.8
        /** Quanto può stare lontana la mezzeria dello spartitraffico dal mezzo delle due strade, e per quanti passi la riga ci entra. */
        private const val STRIP_OPEN_M = 3.0
        /** Quanto deve restare visibile della carreggiata accanto al viaggio, riga compresa, in bordi: almeno quanto è larga la riga. */
        private const val STRIP_SEEN = 2.0
        private const val STRIP_JUMP_M = 4.0
        /** Entro quante volte la sua larghezza due righe vicine sono la stessa. */
        private const val STRIP_SAME = 2.0
        private const val STRIP_ON = 4
        /** Metà di quanto è larga davvero una rampa, e in quante mezze larghezze cercare chi passa attraverso la riga. */
        private const val STRIP_GATE_M = 3.5
        /** Per quanti passi prima e dopo un ponte del viaggio la strada accanto può essere già, o ancora, sul suo. */
        private const val CLIMB_STEPS = 7
        /** Oltre questi metri un'altra strada attraversa la riga più avanti, non qui: in curva una quasi parallela la incontra sempre, prima o poi. */
        private const val STRIP_AHEAD_M = 20.0
        private const val STRIP_LOOK = 2.5
        private const val TWIN_TURN = 0.9
        /** La riga tra le due non si interrompe per meno di così. */
        private const val TWIN_HOLE_M = 12.0
        /** Ogni quanto si decide se ripassare il bordo. */
        private const val BORDER_STEP_M = 6.0
        private const val MOUTH_STEPS = 2
        /** Il bordo ripassato si calcola ogni tanti metri, e negli spigoli ogni tanti radianti. */
        private const val RIM_STEP_M = 1.0
        private const val RIM_TURN = 0.2
        /** In quanti metri finisce a punta, dove l'altra strada va nella stessa direzione almeno così. */
        private const val RIM_TAPER_M = 14.0
        private const val RIM_ASLANT = 0.6
        /** Tra due aperture, un pezzo più corto di così sarebbe solo un trattino. */
        private const val RIM_ALONE_M = 20.0
        /** Un pezzo del bordo di un ponte più corto di così, in dp, è un avanzo. */
        private const val SCRAP_DP = 16.0
        /** Coseno dell'angolo oltre cui una strada va avanti dritta. */
        private const val TIP_STRAIGHT = 0.94
        private const val TIP_PASSES = 0.85
        /** Ogni quanti metri si guarda che strade incontra il viaggio, e quanto può restare lontano da quella su cui si immette. */
        private const val PASS_STEP_M = 2.0
        private const val PASS_END_M = 7.0
        private const val ENDS_M = 20.0
        /** Seno dell'angolo sotto cui due strade si uniscono di fianco e non si attraversano. */
        private const val PASS_ASIDE = 0.57
        private const val RAMP_ASIDE = 0.2
        /** Quanti passi più in là si guarda se il viaggio è su una rampa. */
        private const val PASS_BACK = 6
        private const val PASS_SHARED = 2
        /** Per quanti passi il viaggio deve correre accanto a un viadotto. */
        private const val BESIDE_STEPS = 5
        /** Oltre questi metri lo spazio accanto a una rampa stretta resta da solo. */
        private const val SLIM_KEEP_M = 12.0
        /** I tipi di strada per [RoadGaps]: 0 le corsie spente, poi le altre dalla più piccola, e da qui le rampe. */
        private const val RAMP_KIND = 5
        /** Si somma se la strada è un ponte. */
        private const val BRIDGE_KIND = 8
        /** Le strade veloci e tutte le rampe. */
        private const val FAST_KINDS = (1 shl RoadWidths.FAST + 2) or (7 shl RAMP_KIND)
        private const val BORDER_MIN_ZOOM = MapStyle.ROADS_MIN_ZOOM - 0.3
        /** In quanti metri una strada che si stacca da un'altra se ne va davvero; se no le resta accanto. */
        private const val LEAVE_MAX_M = 60.0
        /** Raggio del cerchio che deve starci in mezzo perché tra due strade resti il terreno: quanti bordi. */
        const val GAP_EDGES = 1.5
        /** Lo zoom a cui si decide quali spazi riempire: sempre lo stesso, così quando la mappa si allarga o si avvicina niente si apre o si chiude. */
        const val STILL_ZOOM = 16.8
        /** Quanto deve essere lungo uno spazio per restare. Se è lungo divide due strade: a riempirlo diventerebbero una lastra sola. */
        private const val SHORT_M = 16.0
        private const val LONG_M = 30.0
        private const val FAST_SHORT_M = 65.0
        private const val FAST_LONG_M = 130.0
        private const val WIDE = 1.5
        private const val FAST_WIDE = 1.35
        private const val NARROW = 0.7
        /** Raggio dell'isola più piccola. */
        private const val ISLAND_MIN_DP = 2.0
        /** Raggio massimo delle rotonde da ridisegnare: in quelle più grandi il centro si vede da solo. */
        private const val RING_MAX_M = 30.0
        /** Mezza icona e un filo, dal ciglio della strada. */
        private const val ICON_ROOM_DP = 13.5
    }
}
