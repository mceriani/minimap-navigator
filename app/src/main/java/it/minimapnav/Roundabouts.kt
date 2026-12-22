package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max

/**
 * L'anello di una rotonda: i punti nel verso di marcia (l'ultimo è uguale al primo) e dove partono le strade in uscita,
 * in metri lungo l'anello dal primo punto.
 */
class Ring(val points: List<LL>, val exits: List<Double>) {
    val length = DemoRoute.length(points)
}

/**
 * Il pezzo di percorso dentro una rotonda: da dove entra a dove esce (metri dall'inizio) e quale uscita prende. Per il
 * disegno anche la direzione dell'uscita e quelle delle altre, viste arrivando: 0 è dritto, 90 a destra.
 */
class RingPass(val fromM: Double, val toM: Double, val exit: Int, val degrees: Double = 0.0, val others: List<Double> = emptyList())

/** Il percorso con le rotonde arrotondate, e dove sono. */
class Shaped(val path: List<LL>, val rings: List<RingPass>)

/**
 * Le rotonde. Nei dati della mappa non c'è scritto quali siano: si riconoscono dalla forma, un piccolo anello quasi
 * tondo a senso unico in cui si gira sempre a sinistra. Senza riconoscerle il viaggio demo annuncerebbe due svolte.
 */
object Roundabouts {
    private const val MIN_M = 25.0
    private const val MAX_M = 450.0
    /** Quanto deve essere tondo: 1 è un cerchio, un quadrato (il giro di un isolato) fa 0,79. */
    private const val MIN_ROUND = 0.85
    /** Quanto può distare un pezzo dal suo seguito: al bordo dei riquadri di mappa i pezzi non hanno punti in comune. */
    private const val JOIN_M = 1.0
    private const val MAX_BOTH_WAYS_M = 25.0
    private const val MAX_STEPS = 40
    /** Ogni quanti metri mettere un punto sulla curva. */
    private const val STEP_M = 1.5
    private const val MAX_BOW_M = 1.5
    /** Due strade più vicine di così lungo l'anello sono la stessa uscita. */
    private const val SAME_EXIT_M = 6.0

    fun find(roads: List<Road>): List<Ring> {
        val (oneWay, both) = DemoRoute.splitAtCrossings(roads).partition { it.oneway != 0 }
        val directed = oneWay.map { if (it.oneway > 0) it.points else it.points.reversed() }.filter { DemoRoute.length(it) in 0.5..MAX_M }
        // Ogni tanto un pezzetto dell'anello è segnato a doppio senso: vale anche quello, purché sia corto.
        val short = both.map { it.points }.filter { DemoRoute.length(it) in 0.5..MAX_BOTH_WAYS_M }
        val pieces = directed + short + short.map { it.reversed() }
        val index = Index(pieces)
        val out = ArrayList<Ring>()
        for (first in directed) {
            if (out.any { onRing(first[0], it) && onRing(first.last(), it) }) continue
            val loop = follow(first, pieces, index) ?: continue
            if (roundness(loop) < MIN_ROUND) continue
            out.add(Ring(loop, exits(loop, roads)))
        }
        return out
    }

    /** Prosegue da [first] tenendo sempre la sinistra finché torna al punto di partenza; null se non è un anello. */
    private fun follow(first: List<LL>, pieces: List<List<LL>>, index: Index): List<LL>? {
        val loop = ArrayList(first)
        var length = DemoRoute.length(first)
        if (closes(loop, first)) return loop
        repeat(MAX_STEPS) {
            val end = loop.last()
            val dir = DemoRoute.endBearing(loop)
            val next = index.near(end).mapNotNull { rest(end, pieces[it]) }
                // Nella rotonda si gira a sinistra: a destra si uscirebbe. Un po' di tolleranza per i disegni imprecisi.
                .map { it to Geo.angleDiff(DemoRoute.startBearing(it), dir) }
                .filter { it.second < 0.35 && it.second > -PI * 0.6 }
                .minByOrNull { it.second }?.first ?: return null
            // Il pezzo può ripassare dalla partenza a metà: al bordo dei riquadri si sovrappongono.
            for ((a, b) in next.zipWithNext()) {
                if (length > MIN_M * 0.7 && DemoRoute.project(first[0], a, b).second < JOIN_M) {
                    loop.add(first[0])
                    return loop
                }
                length += Geo.distance(a.lat, a.lon, b.lat, b.lon)
                loop.add(b)
            }
            if (length > MAX_M) return null
        }
        return null
    }

    private fun closes(loop: List<LL>, first: List<LL>) = loop.size > 3 && loop.last() == first[0]

    /** Quello che resta del pezzo [l] da [p] in poi, se ci passa. */
    private fun rest(p: LL, l: List<LL>): List<LL>? {
        for (i in 1 until l.size) {
            val (t, d) = DemoRoute.project(p, l[i - 1], l[i])
            if (d > JOIN_M || t >= 1.0) continue
            val r = listOf(p) + l.subList(i, l.size)
            if (DemoRoute.length(r) > 0.5) return r
        }
        return null
    }

    /** Area per 4 pi greco diviso il perimetro al quadrato. Vale 0 se si gira in senso orario: in Italia non è una rotonda. */
    private fun roundness(loop: List<LL>): Double {
        val length = DemoRoute.length(loop)
        if (length !in MIN_M..MAX_M) return 0.0
        val kx = cos(Math.toRadians(loop[0].lat)) * 111_320.0
        var area = 0.0
        for ((a, b) in loop.zipWithNext()) {
            val ax = (a.lon - loop[0].lon) * kx; val ay = (a.lat - loop[0].lat) * 111_320.0
            val bx = (b.lon - loop[0].lon) * kx; val by = (b.lat - loop[0].lat) * 111_320.0
            area += (ax * by - bx * ay) / 2
        }
        return max(0.0, area) * 4 * PI / (length * length)
    }

    /** Metri lungo la linea del punto più vicino a [p], e quanto dista. */
    private fun along(p: LL, line: List<LL>): Pair<Double, Double> {
        var best = 0.0 to Double.MAX_VALUE
        var m = 0.0
        for ((a, b) in line.zipWithNext()) {
            val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
            val (t, d) = DemoRoute.project(p, a, b)
            if (d < best.second) best = (m + seg * t) to d
            m += seg
        }
        return best
    }

    fun onRing(p: LL, r: Ring) = along(p, r.points).second < JOIN_M

    /** Dove partono le strade in cui si può uscire. Le due metà di una strada divisa contano una volta: una entra soltanto. */
    private fun exits(loop: List<LL>, roads: List<Road>): List<Double> {
        val c = loop[0]
        val found = ArrayList<Double>()
        for (r in roads) {
            if (r.points.none { Geo.distance(c.lat, c.lon, it.lat, it.lon) < MAX_M }) continue
            for ((i, p) in r.points.withIndex()) {
                if (Geo.distance(c.lat, c.lon, p.lat, p.lon) > MAX_M) continue
                val (m, d) = along(p, loop)
                if (d > JOIN_M) continue
                val leaves = listOf(i + 1 to r.forward, i - 1 to r.backward).any { (n, allowed) ->
                    allowed && n in r.points.indices && r.points[n].let { q ->
                        val mid = LL((p.lat + q.lat) / 2, (p.lon + q.lon) / 2)
                        along(q, loop).second > JOIN_M || along(mid, loop).second > 3.0
                    } && !inside(r.points[n], loop)
                }
                if (leaves) found.add(m)
            }
        }
        val length = DemoRoute.length(loop)
        val out = ArrayList<Double>()
        for (m in found.sorted()) if (out.isEmpty() || m - out.last() > SAME_EXIT_M) out.add(m)
        if (out.size > 1 && out.first() + length - out.last() < SAME_EXIT_M) out.removeAt(out.size - 1)
        return out
    }

    /** true se il punto è dentro l'anello: le stradine nell'aiuola non sono uscite. */
    private fun inside(p: LL, loop: List<LL>): Boolean {
        var odd = false
        for ((a, b) in loop.zipWithNext())
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) odd = !odd
        return odd
    }

    /** Trova le rotonde attraversate da [path] e ci disegna dentro una curva morbida al posto dei tratti dritti dei dati. */
    fun shape(path: List<LL>, rings: List<Ring>): Shaped {
        if (path.size < 3 || rings.isEmpty()) return Shaped(path, emptyList())
        val ringOf = path.map { p -> rings.firstOrNull { r -> Geo.distance(p.lat, p.lon, r.points[0].lat, r.points[0].lon) < r.length && onRing(p, r) } }
        val out = arrayListOf(path[0])
        val passes = ArrayList<RingPass>()
        var i = 0
        while (i < path.size - 1) {
            val ring = ringOf[i]
            var j = i
            while (ring != null && j + 1 < path.size && ringOf[j + 1] === ring) j++
            if (ring == null || j == i) {
                out.add(path[i + 1])
                i++
                continue
            }
            val from = DemoRoute.length(out)
            val inside = path.subList(i, j + 1)
            val m = DemoRoute.length(inside)
            val start = along(path[i], ring.points).first
            fun fromStart(e: Double) = (e - start + ring.length) % ring.length
            val exit = ring.exits.count { e -> fromStart(e).let { it > 2.0 && it < m - 2.0 } } + 1
            // Si gira in senso antiorario partendo dal basso: a metà giro si esce dritti.
            fun degrees(e: Double) = 180 - fromStart(e) / ring.length * 360
            out.addAll(curve(inside, ring).drop(1))
            passes.add(RingPass(from, DemoRoute.length(out), exit, degrees(start + m),
                ring.exits.filter { e -> fromStart(e).let { it > 2.0 && it < ring.length - 2.0 && abs(it - m) > 2.0 } }.map(::degrees)))
            i = j
        }
        return Shaped(out, passes)
    }

    /**
     * Curva che passa per gli stessi punti (Catmull-Rom). Per le direzioni agli estremi uso i punti dell'anello prima
     * dell'entrata e dopo l'uscita, non la strada che arriva: altrimenti la curva inizierebbe storta.
     */
    private fun curve(l: List<LL>, ring: Ring): List<LL> {
        fun beyond(p: LL, step: Double): LL {
            val m = (along(p, ring.points).first + step + ring.length) % ring.length
            return DemoRoute.at(ring.points, m).first
        }
        val first = Geo.distance(l[0].lat, l[0].lon, l[1].lat, l[1].lon)
        val last = Geo.distance(l[l.size - 2].lat, l[l.size - 2].lon, l.last().lat, l.last().lon)
        val p = listOf(beyond(l[0], -first)) + l + beyond(l.last(), last)
        val out = arrayListOf(l[0])
        for (i in 1 until p.size - 2) {
            val seg = Geo.distance(p[i].lat, p[i].lon, p[i + 1].lat, p[i + 1].lon)
            val before = Geo.distance(p[i - 1].lat, p[i - 1].lon, p[i].lat, p[i].lon).coerceAtLeast(0.1)
            val after = Geo.distance(p[i + 1].lat, p[i + 1].lon, p[i + 2].lat, p[i + 2].lon).coerceAtLeast(0.1)
            val n = ceil(seg / STEP_M).toInt().coerceAtLeast(1)
            // Tangenti pesate sulle distanze: con punti a distanze molto diverse la curva non fa anse.
            fun tangent(a: Double, b: Double, c: Double, da: Double, dc: Double) = (((b - a) / da) * dc + ((c - b) / dc) * da) / (da + dc) * seg
            val tLat0 = tangent(p[i - 1].lat, p[i].lat, p[i + 1].lat, before, seg.coerceAtLeast(0.1))
            val tLon0 = tangent(p[i - 1].lon, p[i].lon, p[i + 1].lon, before, seg.coerceAtLeast(0.1))
            val tLat1 = tangent(p[i].lat, p[i + 1].lat, p[i + 2].lat, seg.coerceAtLeast(0.1), after)
            val tLon1 = tangent(p[i].lon, p[i + 1].lon, p[i + 2].lon, seg.coerceAtLeast(0.1), after)
            val bow = (1..n).map { k ->
                val t = k.toDouble() / n
                val h0 = 2 * t * t * t - 3 * t * t + 1
                val h1 = t * t * t - 2 * t * t + t
                val h2 = -2 * t * t * t + 3 * t * t
                val h3 = t * t * t - t * t
                LL(h0 * p[i].lat + h1 * tLat0 + h2 * p[i + 1].lat + h3 * tLat1,
                    h0 * p[i].lon + h1 * tLon0 + h2 * p[i + 1].lon + h3 * tLon1)
            }
            // La curva si stacca dai dati al massimo di MAX_BOW_M: la strada disegnata sotto segue i tratti dritti.
            val most = bow.maxOf { DemoRoute.project(it, p[i], p[i + 1]).second }
            val keep = if (most > MAX_BOW_M) MAX_BOW_M / most else 1.0
            for (k in 1 until n) {
                val t = DemoRoute.project(bow[k - 1], p[i], p[i + 1]).first
                val flat = LL(p[i].lat + (p[i + 1].lat - p[i].lat) * t, p[i].lon + (p[i + 1].lon - p[i].lon) * t)
                out.add(LL(flat.lat + (bow[k - 1].lat - flat.lat) * keep, flat.lon + (bow[k - 1].lon - flat.lon) * keep))
            }
            out.add(p[i + 1])
        }
        return out
    }

    /** I pezzi per zona (quadretti di circa 100 m), per trovare in fretta quelli che passano da un punto. */
    private class Index(pieces: List<List<LL>>) {
        private val cells = HashMap<Pair<Int, Int>, LinkedHashSet<Int>>()
        private fun cell(p: LL) = Math.floor(p.lat / STEP).toInt() to Math.floor(p.lon / STEP).toInt()

        init {
            for ((n, l) in pieces.withIndex()) for ((a, b) in l.zipWithNext()) {
                val (y0, x0) = cell(a)
                val (y1, x1) = cell(b)
                for (y in minOf(y0, y1)..maxOf(y0, y1)) for (x in minOf(x0, x1)..maxOf(x0, x1))
                    cells.getOrPut(y to x) { LinkedHashSet() }.add(n)
            }
        }

        fun near(p: LL): Set<Int> {
            val e = JOIN_M / 70_000.0
            val out = LinkedHashSet<Int>()
            for (dy in listOf(-e, e)) for (dx in listOf(-e, e)) cells[cell(LL(p.lat + dy, p.lon + dx))]?.let { out.addAll(it) }
            return out
        }

        private companion object { const val STEP = 0.001 }
    }
}
