package it.minimapnav

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Polygon

/** Una via grande che si incrocia: [side] è il lato (1 destra, -1 sinistra) e [at] dove comincia la scritta, [m] a che metro del viaggio. */
class TiltCross(val m: Double, val name: String, val side: Int, val at: LL)

/**
 * Tutto quello che nella vista inclinata dipende dal viaggio: la linea nella corsia giusta, i palazzi da abbassare perché non la coprano, i
 * ponti che ci passano sopra e le vie che si incrociano. Si calcola a pezzi di [PIECE_M] metri, man mano che i quadrati di mappa sono pronti.
 *
 * [drawn] dà la linea del viaggio dove il pezzo non c'è ancora, in metri dal suo inizio.
 *
 * Di un viaggio vero si prepara solo il tratto attorno all'auto, che si rifà di continuo e ogni volta comincia più avanti: [startM] è il metro
 * a cui comincia questo, contando da dove cominciava il primo. Così un punto della strada ha sempre gli stessi metri, e i pezzi già fatti in
 * [before] restano buoni.
 */
class TiltTrip(private val path: List<LL>, private val drawn: (Double) -> LL, before: TiltTrip? = null, val startM: Double = 0.0) {
    val endM = startM + DemoRoute.length(path)
    /** A che metro è ogni punto di [path]. */
    private val metres = DoubleArray(path.size).also { l -> l[0] = startM; for (i in 1 until l.size) l[i] = l[i - 1] + Geo.distance(path[i - 1], path[i]) }

    private fun rough(m: Double) = drawn(m - startM)

    class Piece(val line: TiltPiece, val lowered: Map<Pair<Int, Int>, Double>, val over: Set<Pair<Int, Int>>, val crossings: List<TiltCross>, val made: Map<CellId, Blocks>)

    private val first = floor(startM / PIECE_M).toInt()
    private val count = max(1, ceil(endM / PIECE_M).toInt() - first)
    /** Li scrive un thread solo, li leggono anche quelli che disegnano. */
    private val pieces = AtomicReferenceArray<Piece?>(count)
    /** Quadrati attraversati da ogni pezzo, con il tratto prima e dopo che la linea guarda. */
    private val around = AtomicReferenceArray<List<CellId>?>(count)
    /** Cresce a ogni pezzo nuovo. */
    @Volatile var version = 0
        private set

    init {
        if (before != null) {
            version = before.version + 1
            for (i in 0 until count) before.pieces.takeIf { first + i - before.first in 0 until before.count }?.get(first + i - before.first)?.let { if (sameAs(before, fromOf(i))) pieces[i] = it }
        }
    }

    /** true se il pezzo che comincia a [from] metri verrebbe come in [old]: la strada è la stessa, anche dove la linea guarda più avanti. */
    private fun sameAs(old: TiltTrip, from: Double): Boolean {
        val need = from + PIECE_M + AHEAD_M + TiltLineMaker.AROUND_M
        // Dove finiva il viaggio la linea si fermava: se adesso va avanti è un'altra.
        if (need > min(old.endM, endM) && (abs(old.endM - endM) > SAME_ROAD_M || Geo.distance(old.path.last(), path.last()) > SAME_ROAD_M)) return false
        // Dietro invece può mancare un tratto: quello di prima ne vedeva di più, ed era fatto meglio.
        var m = max(max(old.startM, startM), from - TiltLineMaker.AROUND_M)
        val end = min(min(old.endM, endM), need)
        if (m >= end) return false
        while (m < end) {
            if (Geo.distance(old.onPath(m), onPath(m)) > SAME_ROAD_M) return false
            m += 5
        }
        return true
    }

    private fun onPath(m: Double): LL {
        val i = metres.binarySearch(m).let { if (it < 0) -it - 2 else it }.coerceIn(0, max(0, path.size - 2))
        val b = path.getOrNull(i + 1) ?: return path[0]
        val a = path[i]
        val t = if (metres[i + 1] > metres[i]) ((m - metres[i]) / (metres[i + 1] - metres[i])).coerceIn(0.0, 1.0) else 0.0
        return LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    /** A che metro di questo viaggio passa da [p], cercando attorno a [near]; null se non ci passa. */
    fun metreOf(p: LL, near: Double): Double? {
        var best = SAME_PLACE_M
        var at: Double? = null
        for (i in 0 until path.size - 1) {
            if (metres[i + 1] < near - LOOK_M || metres[i] > near + LOOK_M) continue
            val (t, d) = DemoRoute.project(p, path[i], path[i + 1])
            if (d < best) { best = d; at = metres[i] + (metres[i + 1] - metres[i]) * t }
        }
        return at
    }

    private fun index(m: Double) = (floor(m / PIECE_M).toInt() - first).coerceIn(0, count - 1)
    private fun fromOf(i: Int) = (first + i) * PIECE_M

    fun ready(m: Double) = pieces[index(m)] != null
    fun at(m: Double): LL = m.coerceIn(startM, endM).let { pieces[index(it)]?.line?.at(it) ?: rough(it) }
    /** Di quanti metri la linea è a destra del centro strada. */
    fun offset(m: Double): Double = pieces[index(m)]?.line?.offset(m) ?: 0.0

    /** La linea da [from] a [to] metri, un punto ogni [step]. */
    fun between(from: Double, to: Double, step: Double = 1.0): List<LL> {
        val a = max(startM, from)
        val b = min(endM, to)
        if (b <= a) return emptyList()
        val out = ArrayList<LL>()
        // I punti stanno sempre agli stessi metri: così la linea non trema mentre si avanza.
        out.add(at(a))
        var m = (floor(a / step) + 1) * step
        while (m < b - .01) { out.add(at(m)); m += step }
        out.add(at(b))
        return out
    }

    /**
     * Verso dove girare la mappa: la media di dove punta la strada attorno all'auto, quasi tutta dietro. In curva la freccia si piega verso la
     * svolta e la mappa la segue, mai il contrario.
     */
    fun mapBearing(m: Double): Double {
        var x = 0.0
        var y = 0.0
        for (k in -18..8) {
            val d = direction(m + k, 3.0) ?: continue
            val w = exp(-((k + 3) / 9.0) * ((k + 3) / 9.0))
            x += Math.sin(d) * w
            y += Math.cos(d) * w
        }
        return if (x == 0.0 && y == 0.0) 0.0 else atan2(x, y)
    }

    /** Verso dove punta l'auto. */
    fun carBearing(m: Double): Double = direction(m, 4.0) ?: mapBearing(m)

    private fun direction(m: Double, half: Double): Double? {
        val a = at(m - half)
        val b = at(m + half)
        return if (a == b) null else Geo.bearing(a.lat, a.lon, b.lat, b.lon)
    }

    private fun all() = (0 until count).mapNotNull { pieces[it] }

    /** Fin dove alzare un palazzo, se davanti all'auto coprirebbe il percorso. */
    fun loweredTo(key: Pair<Int, Int>): Double? = all().mapNotNull { it.lowered[key] }.minOrNull()
    fun goesOver(key: Pair<Int, Int>): Boolean = all().any { key in it.over }
    fun crossings(from: Double, to: Double): List<TiltCross> {
        // Un viale a due carreggiate a cavallo di due pezzi lo trovano tutti e due: si parte da un po' prima, così la scritta scelta non cambia.
        val all = (index(max(startM, from - SAME_M))..index(max(startM, to))).flatMap { i -> pieces[i]?.crossings.orEmpty() }
        return all.filterIndexed { i, c -> c.m > from && c.m < to && (0 until i).none { all[it].name == c.name && c.m - all[it].m < SAME_M } }
    }

    /** I quadrati che servono per la linea da [from] a [to] metri, dal più vicino a [from]. */
    fun cells(from: Double, to: Double): List<CellId> =
        (index(max(startM, from))..index(min(endM, to))).flatMap(::cellsOf).distinct()

    private fun cellsOf(i: Int): List<CellId> = around[i] ?: run {
        val out = LinkedHashSet<CellId>()
        var m = max(startM, fromOf(i) - TiltLineMaker.AROUND_M)
        val end = min(endM, fromOf(i + 1) + AHEAD_M + TiltLineMaker.AROUND_M)
        while (true) {
            val p = rough(m)
            for (h in 0..3) Geo.move(p.lat, p.lon, h * Math.PI / 2 + Math.PI / 4, SIDE_M).let { out.add(FlatPlane.cellAt(LL(it.first, it.second))) }
            if (m >= end) break
            m = min(end, m + 40)
        }
        out.toList()
    }.also { around[i] = it }

    /**
     * Fa il prossimo pezzo che manca davanti a [done], o rifà quello i cui quadrati sono cambiati. [blocks]: i quadrati pronti; [coming]: se un
     * quadrato sta per arrivare e conviene aspettarlo. Ritorna false se non c'era niente da fare. Va chiamato da un thread solo.
     */
    fun work(done: Double, aheadM: Double, blocks: Map<CellId, Blocks>, coming: (CellId) -> Boolean): Boolean {
        for (i in index(max(startM, done - 60))..index(min(endM, done + aheadM))) {
            val cells = cellsOf(i)
            val made = cells.mapNotNull { c -> blocks[c]?.let { c to it } }.toMap()
            val old = pieces[i]
            if (made.isEmpty() || old != null && made.size == old.made.size && made.all { old.made[it.key] === it.value }) continue
            // Se un pezzo c'è già non si rifà perché l'auto si è allontanata e qualche quadrato non è più in memoria.
            if (old != null && old.made.keys.any { it !in made }) continue
            val soon = fromOf(i) < done + 250
            if (cells.any { it !in made && coming(it) } && !(soon && old == null)) continue
            pieces[i] = make(i, made) ?: continue
            version++
            return true
        }
        return false
    }

    private fun make(i: Int, made: Map<CellId, Blocks>): Piece? {
        val from = max(startM, fromOf(i))
        val to = min(endM, fromOf(i + 1))
        val line = TiltLineMaker.make(path, startM, max(startM, from - 25), min(endM, to + AHEAD_M), made.values.toList()) ?: return null
        val plane = FlatPlane.around(line.at((from + to) / 2))
        fun spot(m: Double) = plane.fromLL(line.at(m))
        val near = Envelope()
        for (p in line.between(from, min(endM, to + AHEAD_M))) near.expandToInclude(plane.fromLL(p))
        near.expandBy(SIGHT_M)
        return Piece(line, lowered(from, to, made, plane, near, ::spot), over(from, to, made, plane, line), crossings(from, to, made, plane, line), made)
    }

    /**
     * I palazzi che, visti dall'auto, coprirebbero i prossimi 100 metri di percorso si abbassano quanto basta. Vale per tutto il viaggio: un
     * palazzo che cresce o cala mentre si passa si noterebbe.
     */
    private fun lowered(from: Double, to: Double, made: Map<CellId, Blocks>, plane: FlatPlane, near: Envelope, spot: (Double) -> Coordinate): Map<Pair<Int, Int>, Double> {
        val towers = made.values.flatMap { b -> val move = b.plane.to(plane); b.towers.map { it to move.transform(it.shape) as Polygon } }.filter { near.intersects(it.second.envelopeInternal) }
        val out = HashMap<Pair<Int, Int>, Double>()
        if (towers.isEmpty()) return out
        for (cameraM in CAMERAS_M) {
            var m = ceil((from - 4) / 6) * 6 + 4
            while (m < to && m < endM - 6) {
                val car = spot(m)
                val a = spot(m - 18)
                val b = spot(m + 8)
                val l = hypot(b.x - a.x, b.y - a.y) + 1e-9
                val eyeX = car.x - (b.x - a.x) / l * cameraM * .866
                val eyeY = car.y - (b.y - a.y) / l * cameraM * .866
                var k = 4.0
                while (k < 104 && m + k <= endM) {
                    val q = spot(m + k)
                    val far = hypot(eyeX - q.x, eyeY - q.y)
                    val reach = min(far * .9, SIGHT_M)
                    val e = Coordinate(q.x + (eyeX - q.x) / far * reach, q.y + (eyeY - q.y) / far * reach)
                    val sight = FlatShapes.factory.createLineString(arrayOf(q, e))
                    for ((t, shape) in towers) if (sight.envelopeInternal.intersects(shape.envelopeInternal) && sight.intersects(shape)) {
                        val d = FlatShapes.factory.createPoint(q).distance(sight.intersection(shape))
                        val top = max(.8, (d - 3) * .5 * cameraM / far)
                        out.merge(t.key, top) { x, y -> min(x, y) }
                    }
                    k += 7
                }
                m += 6
            }
        }
        return out
    }

    /** I ponti che scavalcano davvero il percorso: gli altri, anche quelli su cui si passa, stanno sotto la linea. */
    private fun over(from: Double, to: Double, made: Map<CellId, Blocks>, plane: FlatPlane, line: TiltPiece): Set<Pair<Int, Int>> {
        val out = HashSet<Pair<Int, Int>>()
        val way = line.between(max(startM, from - 5), min(endM, to + 5)).map(plane::fromLL)
        if (way.size < 2) return out
        val track = FlatShapes.Track(way)
        val whole = FlatShapes.line(way)
        for (b in made.values) {
            val move = b.plane.to(plane)
            for (g in b.bridges) {
                val road = FlatShapes.line(g.road.map { move.transform(it, Coordinate()) })
                if (!road.envelopeInternal.intersects(whole.envelopeInternal) || !road.crosses(whole)) continue
                val p = road.intersection(whole).coordinates.first()
                val c = track.nearest(p).along
                fun dir(t: FlatShapes.Track, m: Double) = t.pointAt(m - 6).let { u -> t.pointAt(m + 6).let { v -> atan2(v.y - u.y, v.x - u.x) } }
                val r = FlatShapes.Track(road.coordinates.toList())
                // Una strada quasi parallela che si incrocia in un punto è la nostra, disegnata un po' di fianco.
                if (abs(Math.sin(dir(track, c) - dir(r, r.nearest(p).along))) > .42) out.add(g.key)
            }
        }
        return out
    }

    /** Le vie grandi che si incrociano: la scritta comincia di fianco al percorso, dal lato dove il percorso non va. */
    private fun crossings(from: Double, to: Double, made: Map<CellId, Blocks>, plane: FlatPlane, line: TiltPiece): List<TiltCross> {
        val start = max(startM, from - 25)
        val end = min(endM, to + AHEAD_M)
        val points = line.between(start, end).map(plane::fromLL)
        if (points.size < 3) return emptyList()
        val track = FlatShapes.Track(points)
        val k = (end - start) / track.length
        val box = Envelope().also { e -> points.forEach(e::expandToInclude) }.apply { expandBy(25.0) }
        val found = ArrayList<TiltCross>()
        /** Dove il viaggio corre proprio su quella via, il suo nome non serve. */
        val own = ArrayList<Pair<String, Double>>()
        for (b in made.values) {
            val move = b.plane.to(plane)
            for (n in b.names) {
                val l = n.points.map { move.transform(it, Coordinate()) }
                if (!box.intersects(Envelope().also { e -> l.forEach(e::expandToInclude) })) continue
                val road = FlatShapes.even(l, 3.0)
                for ((i, p) in road.withIndex()) {
                    if (!box.contains(p)) continue
                    val c = track.nearest(p)
                    if (c.along <= 0 || c.along >= track.length) continue
                    val u = track.pointAt(c.along - 6)
                    val v = track.pointAt(c.along + 6)
                    val m = start + c.along * k
                    val r0 = road[max(0, i - 1)]
                    val r1 = road[min(road.size - 1, i + 1)]
                    val parallel = abs(((r1.x - r0.x) * (v.x - u.x) + (r1.y - r0.y) * (v.y - u.y)) / (hypot(r1.x - r0.x, r1.y - r0.y) * hypot(v.x - u.x, v.y - u.y) + 1e-9))
                    if (c.distance < 9 && parallel > .9) own.add(n.name to m)
                    if (c.distance <= 17 || c.distance >= 20 || m < from || m >= to) continue
                    val cos = abs(((p.x - c.x) * (v.x - u.x) + (p.y - c.y) * (v.y - u.y)) / (c.distance * hypot(v.x - u.x, v.y - u.y) + 1e-6))
                    if (cos < .5) found.add(TiltCross(m, n.name, if ((v.x - u.x) * (p.y - u.y) - (v.y - u.y) * (p.x - u.x) > 0) -1 else 1, plane.toLL(p)))
                }
            }
        }
        val out = ArrayList<TiltCross>()
        for (c in found.sortedBy { it.m }) if (own.none { it.first == c.name && abs(it.second - c.m) < OWN_M } && out.none { it.name == c.name && c.m - it.m < SAME_M }) out.add(c)
        return out
    }

    companion object {
        /** La linea inclinata di [now], e true se continua [line], quella di [was]: lo stesso viaggio allungato o un altro tratto dello stesso percorso. */
        fun next(was: ShownTrip?, now: ShownTrip?, line: TiltTrip?): Pair<TiltTrip?, Boolean> {
            if (now == null) return null to false
            val path = DemoRoute.cut(now.path, now.tripM)
            if (line == null || was == null) return TiltTrip(path, now.line::at) to false
            if (now is DemoTrip && was is DemoTrip) return TiltTrip(path, now.line::at, line) to true
            if (now !is LiveTrip || was !is LiveTrip || now.route !== was.route) return TiltTrip(path, now.line::at) to false
            // Il punto in cui è l'auto deve avere gli stessi metri di prima.
            val m = now.lineM(now.madeAt)
            val start = line.metreOf(DemoRoute.at(path, m).first, line.startM + was.lineM(now.madeAt))?.minus(m) ?: return TiltTrip(path, now.line::at) to false
            return TiltTrip(path, now.line::at, line, start) to true
        }

        const val PIECE_M = 400.0
        /** Ogni pezzo guarda la linea anche un po' più avanti, per i palazzi. */
        private const val AHEAD_M = 115.0
        private const val SIDE_M = 60.0
        private const val SIGHT_M = 60.0
        private const val OWN_M = 140.0
        /** Lo stesso nome una volta sola, se le due vie sono più vicine di così. */
        private const val SAME_M = 120.0
        /** Due linee più vicine di così sono la stessa strada; un punto più lontano di così dalla linea non ci sta sopra. */
        private const val SAME_ROAD_M = .3
        private const val SAME_PLACE_M = 5.0
        private const val LOOK_M = 40.0
        /** A quanti metri dall'auto sta la telecamera fino a 50 all'ora, con la mappa rotonda e sul telefono. */
        private val CAMERAS_M = listOf(183.6, 281.4)
    }
}
