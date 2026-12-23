package it.minimapnav

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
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
 * [rough] dà la linea del viaggio dove il pezzo non c'è ancora.
 */
class TiltTrip(private val path: List<LL>, private val rough: (Double) -> LL, before: TiltTrip? = null) {
    val lengthM = DemoRoute.length(path)

    class Piece(val line: TiltPiece, val lowered: Map<Pair<Int, Int>, Double>, val over: Set<Pair<Int, Int>>, val crossings: List<TiltCross>, val made: Map<CellId, Blocks>)

    private val count = max(1, Math.ceil(lengthM / PIECE_M).toInt())
    /** Li scrive un thread solo, li leggono anche quelli che disegnano. */
    private val pieces = AtomicReferenceArray<Piece?>(count)
    /** Quadrati attraversati da ogni pezzo, con il tratto prima e dopo che la linea guarda. */
    private val around = AtomicReferenceArray<List<CellId>?>(count)
    /** Cresce a ogni pezzo nuovo. */
    @Volatile var version = 0
        private set

    init {
        // Il viaggio si allunga in fondo: i pezzi lontani dalla vecchia fine restano buoni.
        if (before != null && before.path.size > 1) {
            val same = path.zip(before.path).takeWhile { (a, b) -> a == b }.size
            val sameM = DemoRoute.length(path.take(same))
            for (i in 0 until count) if ((i + 1) * PIECE_M + AHEAD_M + TiltLineMaker.AROUND_M < sameM && i < before.count) pieces[i] = before.pieces[i]
        }
    }

    private fun index(m: Double) = (m / PIECE_M).toInt().coerceIn(0, count - 1)

    fun ready(m: Double) = pieces[index(m)] != null
    fun at(m: Double): LL = m.coerceIn(0.0, lengthM).let { pieces[index(it)]?.line?.at(it) ?: rough(it) }
    /** Di quanti metri la linea è a destra del centro strada. */
    fun offset(m: Double): Double = pieces[index(m)]?.line?.offset(m) ?: 0.0

    /** La linea da [from] a [to] metri, un punto ogni [step]. */
    fun between(from: Double, to: Double, step: Double = 1.0): List<LL> {
        val a = max(0.0, from)
        val b = min(lengthM, to)
        if (b <= a) return emptyList()
        val out = ArrayList<LL>()
        // I punti stanno sempre agli stessi metri: così la linea non trema mentre si avanza.
        out.add(at(a))
        var m = (Math.floor(a / step) + 1) * step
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
        val all = (index(max(0.0, from - SAME_M))..index(max(0.0, to))).flatMap { i -> pieces[i]?.crossings.orEmpty() }
        return all.filterIndexed { i, c -> c.m > from && c.m < to && (0 until i).none { all[it].name == c.name && c.m - all[it].m < SAME_M } }
    }

    /** I quadrati che servono per la linea da [from] a [to] metri, dal più vicino a [from]. */
    fun cells(from: Double, to: Double): List<CellId> =
        (index(max(0.0, from))..index(min(lengthM, to))).flatMap(::cellsOf).distinct()

    private fun cellsOf(i: Int): List<CellId> = around[i] ?: run {
        val out = LinkedHashSet<CellId>()
        var m = max(0.0, i * PIECE_M - TiltLineMaker.AROUND_M)
        val end = min(lengthM, (i + 1) * PIECE_M + AHEAD_M + TiltLineMaker.AROUND_M)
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
        for (i in index(max(0.0, done - 60))..index(min(lengthM, done + aheadM))) {
            val cells = cellsOf(i)
            val made = cells.mapNotNull { c -> blocks[c]?.let { c to it } }.toMap()
            val old = pieces[i]
            if (made.isEmpty() || old != null && made.size == old.made.size && made.all { old.made[it.key] === it.value }) continue
            // Se un pezzo c'è già non si rifà perché l'auto si è allontanata e qualche quadrato non è più in memoria.
            if (old != null && old.made.keys.any { it !in made }) continue
            val soon = i * PIECE_M < done + 250
            if (cells.any { it !in made && coming(it) } && !(soon && old == null)) continue
            pieces[i] = make(i, made) ?: continue
            version++
            return true
        }
        return false
    }

    private fun make(i: Int, made: Map<CellId, Blocks>): Piece? {
        val from = i * PIECE_M
        val to = min(lengthM, from + PIECE_M)
        val line = TiltLineMaker.make(path, max(0.0, from - 25), min(lengthM, to + AHEAD_M), made.values.toList()) ?: return null
        val plane = FlatPlane.around(line.at((from + to) / 2))
        fun spot(m: Double) = plane.fromLL(line.at(m))
        val near = Envelope()
        for (p in line.between(from, min(lengthM, to + AHEAD_M))) near.expandToInclude(plane.fromLL(p))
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
            var m = Math.ceil((from - 4) / 6) * 6 + 4
            while (m < to && m < lengthM - 6) {
                val car = spot(m)
                val a = spot(m - 18)
                val b = spot(m + 8)
                val l = hypot(b.x - a.x, b.y - a.y) + 1e-9
                val eyeX = car.x - (b.x - a.x) / l * cameraM * .866
                val eyeY = car.y - (b.y - a.y) / l * cameraM * .866
                var k = 4.0
                while (k < 104 && m + k <= lengthM) {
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
        val way = line.between(max(0.0, from - 5), min(lengthM, to + 5)).map(plane::fromLL)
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
        val start = max(0.0, from - 25)
        val end = min(lengthM, to + AHEAD_M)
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
        const val PIECE_M = 400.0
        /** Ogni pezzo guarda la linea anche un po' più avanti, per i palazzi. */
        private const val AHEAD_M = 115.0
        private const val SIDE_M = 60.0
        private const val SIGHT_M = 60.0
        private const val OWN_M = 140.0
        /** Lo stesso nome una volta sola, se le due vie sono più vicine di così. */
        private const val SAME_M = 120.0
        /** A quanti metri dall'auto sta la telecamera fino a 50 all'ora, con la mappa rotonda e sul telefono. */
        private val CAMERAS_M = listOf(183.6, 281.4)
    }
}
