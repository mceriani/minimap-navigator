package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max

/**
 * Una strada in uscita: a quanti metri lungo l'anello dal primo punto, verso dove va vista dal centro (radianti dal nord), e i
 * suoi primi metri [line].
 */
class RingExit(val m: Double, val bearing: Double, val line: List<LL>)

/** L'anello di una rotonda: i punti nel verso di marcia (l'ultimo è uguale al primo) e le strade in uscita. */
class Ring(val points: List<LL>, val exits: List<RingExit>) {
    val length = DemoRoute.length(points)
    val center = LL((points.minOf { it.lat } + points.maxOf { it.lat }) / 2, (points.minOf { it.lon } + points.maxOf { it.lon }) / 2)
}

/**
 * Il pezzo di percorso dentro una rotonda: da dove entra a dove esce (metri dall'inizio) e quale uscita prende. Per il
 * disegno anche la direzione dell'uscita e quelle delle altre, viste arrivando: 0 è dritto, 90 a destra.
 */
class RingPass(val fromM: Double, val toM: Double, val exit: Int, val degrees: Double = 0.0, val others: List<Double> = emptyList())

/** Le strade con le rotonde rimesse a senso unico, e le rotonde. */
class Directed(val roads: List<Road>, val rings: List<Ring>)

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
    /** Un anello con più di così a doppio senso deve essere tondo davvero: 0,90 è un esagono. */
    private const val MAX_BOTH_WAYS_M = 25.0
    private const val MIN_ROUND_BOTH_WAYS = 0.90
    /** Quanto deve girare un pezzo a doppio senso per provare se fa parte di un anello. */
    private const val MIN_BEND = 0.35
    private const val MAX_STEPS = 40
    /** Ogni quanti metri mettere un punto sulla curva. */
    private const val STEP_M = 1.5
    private const val MAX_BOW_M = 1.5
    /**
     * Una strada può arrivare in più pezzi, attaccati all'anello in punti diversi: se partono entro questi metri e il più corto
     * finisce sull'altro, sono la stessa uscita. Due carreggiate affiancate invece sono due.
     */
    private const val SAME_EXIT_M = 15.0
    private const val SAME_LINE_M = 3.0
    /** Un pezzo più corto di così non dice ancora dove va: conta la direzione. */
    private const val STUB_M = 8.0
    private const val STUB_DEG = 25.0
    /** Dopo questi metri un'uscita è fuori dall'anello, e la strada da cui si arriva si riconosce guardando questi metri indietro. */
    private const val LEAVES_M = 6.0
    private const val CAME_M = 8.0
    /** Una strada entro questi gradi dalle spalle è quella da cui si arriva. */
    private const val BEHIND_DEG = 25.0
    /** Più vicine di così all'entrata o alla propria uscita, i metri non dicono quale strada viene prima: lo dice il lato. */
    private const val SIDE_BY_SIDE_M = 3.0
    /** A quanti metri dall'anello guardare da che parte va una strada: più vicino le due metà divise ingannano. */
    private const val ARM_M = 45.0

    fun find(roads: List<Road>): List<Ring> {
        val (oneWay, both) = DemoRoute.splitAtCrossings(roads).filter { DemoRoute.length(it.points) in 0.5..MAX_M }.partition { it.oneway != 0 }
        val directed = oneWay.map { if (it.oneway > 0) it.points else it.points.reversed() }
        // Molte rotonde nei dati sono segnate a doppio senso, intere o a pezzi: che si giri a sinistra è sottinteso.
        val twoWay = both.map { it.points }.flatMap { listOf(it, it.reversed()) }
        val pieces = directed + twoWay
        val index = Index(pieces)
        val out = ArrayList<Ring>()
        for (first in directed + twoWay.filter { turned(it) < -MIN_BEND }) {
            if (out.any { onRing(first[0], it) && onRing(first.last(), it) }) continue
            val loop = follow(first, pieces, index) ?: continue
            val round = roundness(loop)
            if (round < MIN_ROUND) continue
            if (round < MIN_ROUND_BOTH_WAYS && both.filter { on(it.points, loop, box(loop)) }.sumOf { DemoRoute.length(it.points) } > MAX_BOTH_WAYS_M) continue
            out.add(Ring(loop, exits(loop, roads)))
        }
        return out
    }

    /**
     * Le stesse strade, divise agli incroci, con le rotonde segnate a doppio senso rimesse a senso unico: altrimenti il
     * percorso potrebbe girarci al contrario.
     */
    fun direct(roads: List<Road>): Directed {
        val rings = find(roads)
        val boxes = rings.map { box(it.points) }
        // Un pezzo può fare un tratto di anello e poi proseguire nella strada che esce: solo il tratto sull'anello è a senso unico.
        val pieces = DemoRoute.splitAtCrossings(roads).flatMap { r ->
            if (r.oneway != 0) listOf(r) else rings.indices.fold(listOf(r)) { parts, n -> parts.flatMap { splitAtRing(it, rings[n].points, boxes[n]) } }
        }
        return Directed(pieces.map { r ->
            val ring = if (r.oneway != 0) null else rings.indices.firstOrNull { on(r.points, rings[it].points, boxes[it]) }?.let { rings[it] }
            if (ring == null) r else {
                val from = along(r.points[0], ring.points).first
                val step = along(r.points[1], ring.points).first - from
                val ahead = (step + ring.length) % ring.length < ring.length / 2
                Road(r.points, if (ahead) 1 else -1, r.cls)
            }
        }, rings)
    }

    /** Divide [r] dove comincia e dove finisce di percorrere l'anello. */
    private fun splitAtRing(r: Road, loop: List<LL>, box: Box): List<Road> {
        if (r.points.count { it in box } < 2) return listOf(r)
        // Per ogni tratto tra due punti: sta sull'anello? Conta anche il punto a metà, perché una strada può attraversarlo.
        val along = r.points.zipWithNext { a, b -> on(listOf(a, b), loop, box) && along(LL((a.lat + b.lat) / 2, (a.lon + b.lon) / 2), loop).second < 3.0 }
        if (along.none { it } || along.all { it }) return listOf(r)
        val out = ArrayList<Road>()
        var from = 0
        for (i in 1..along.size) if (i == along.size || along[i] != along[i - 1]) {
            out.add(Road(r.points.subList(from, i + 1).toList(), r.oneway, r.cls))
            from = i
        }
        return out
    }

    private fun on(l: List<LL>, loop: List<LL>, box: Box) = l.all { it in box } && l.all { along(it, loop).second < JOIN_M }

    /** Il rettangolo che contiene un anello, con un margine di qualche metro: scarta in fretta le strade lontane. */
    private class Box(val south: Double, val north: Double, val west: Double, val east: Double) {
        operator fun contains(p: LL) = p.lat in south..north && p.lon in west..east
    }

    private fun box(l: List<LL>): Box {
        val e = JOIN_M * 3 / 70_000.0
        return Box(l.minOf { it.lat } - e, l.maxOf { it.lat } + e, l.minOf { it.lon } - e, l.maxOf { it.lon } + e)
    }

    /** Di quanto gira la linea dall'inizio alla fine: negativo a sinistra. */
    private fun turned(l: List<LL>): Double {
        var sum = 0.0
        for (i in 1 until l.size - 1) sum += Geo.angleDiff(Geo.bearing(l[i].lat, l[i].lon, l[i + 1].lat, l[i + 1].lon),
            Geo.bearing(l[i - 1].lat, l[i - 1].lon, l[i].lat, l[i].lon))
        return sum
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
            // Un anello non si allontana dalla partenza più del suo diametro.
            if (length > MAX_M || Geo.distance(first[0].lat, first[0].lon, loop.last().lat, loop.last().lon) > MAX_M / PI) return null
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
    private fun exits(loop: List<LL>, roads: List<Road>): List<RingExit> {
        val box = box(loop)
        val center = Ring(loop, emptyList()).center
        val found = ArrayList<RingExit>()
        for (r in roads) {
            for ((i, p) in r.points.withIndex()) {
                if (p !in box) continue
                val (m, d) = along(p, loop)
                if (d > JOIN_M) continue
                val after = r.points.subList(i, r.points.size).takeIf { r.forward }
                val before = r.points.subList(0, i + 1).takeIf { r.backward }?.reversed()
                val out = listOfNotNull(after, before).firstOrNull { l ->
                    l.size > 1 && l[1].let { q ->
                        val mid = LL((p.lat + q.lat) / 2, (p.lon + q.lon) / 2)
                        along(q, loop).second > JOIN_M || along(mid, loop).second > 3.0
                    } && !inside(l[1], loop) && !inside(DemoRoute.cut(l, LEAVES_M).last(), loop)
                } ?: continue
                val line = DemoRoute.cut(out, ARM_M)
                found.add(RingExit(m, Geo.bearing(center.lat, center.lon, line.last().lat, line.last().lon), line))
            }
        }
        val length = DemoRoute.length(loop)
        val out = ArrayList<RingExit>()
        for (e in found.sortedBy { it.m }) if (out.none { o ->
            val apart = abs(e.m - o.m)
            minOf(apart, length - apart) < SAME_EXIT_M && sameLine(e.line, o.line)
        }) out.add(e)
        return out
    }

    /** true se due strade che partono vicine sono la stessa: la fine della più corta sta sull'altra. */
    private fun sameLine(a: List<LL>, b: List<LL>): Boolean {
        val (short, long) = listOf(a, b).sortedBy { DemoRoute.length(it) }
        if (DemoRoute.length(short) < STUB_M) return abs(Math.toDegrees(Geo.angleDiff(DemoRoute.startBearing(short), DemoRoute.startBearing(long)))) < STUB_DEG
        return along(short.last(), long).second < SAME_LINE_M
    }

    /** true se il punto è dentro l'anello: le stradine nell'aiuola, e una strada che attraversa la piazza, lì non escono. */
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
        /** Metri fatti fino al punto [i] sul percorso di partenza. */
        var done = 0.0
        while (i < path.size - 1) {
            val ring = ringOf[i]
            var j = i
            while (ring != null && j + 1 < path.size && ringOf[j + 1] === ring) j++
            if (ring == null || j == i) {
                out.add(path[i + 1])
                done += Geo.distance(path[i].lat, path[i].lon, path[i + 1].lat, path[i + 1].lon)
                i++
                continue
            }
            val from = DemoRoute.length(out)
            val inside = path.subList(i, j + 1)
            val m = DemoRoute.length(inside)
            val start = along(path[i], ring.points).first
            // Direzioni viste arrivando, misurate dal centro verso le strade e non lungo l'anello: con le strade divise si entra
            // e si esce sullo stesso lato, e andando dritti si percorre solo un quarto di giro.
            val enters = DemoRoute.at(path, (done - ARM_M).coerceAtLeast(0.0)).first
            val leaves = DemoRoute.at(path, done + m + ARM_M).first
            val c = ring.center
            val dir = Geo.bearing(enters.lat, enters.lon, c.lat, c.lon)
            fun side(b: Double) = Math.toDegrees(Geo.angleDiff(b, dir))
            fun degrees(b: Double) = side(b).let { if (it > 150) it - 360 else it }
            val toExit = Geo.bearing(c.lat, c.lon, leaves.lat, leaves.lon)
            // In qualche piazza si può anche attraversare l'anello: contano comunque le strade lungo il giro.
            val around = (along(path[j], ring.points).first - start + ring.length) % ring.length
            val (passed, others) = passed(ring, start, if (around < SIDE_BY_SIDE_M && m > ring.length / 2) ring.length else around, ::side, side(toExit),
                if (done > CAME_M) DemoRoute.at(path, done - CAME_M).first else null, DemoRoute.cut(DemoRoute.remaining(path, done + m), ARM_M))
            out.addAll(curve(inside, ring).drop(1))
            passes.add(RingPass(from, DemoRoute.length(out), passed + 1, degrees(toExit),
                others.map { degrees(it.bearing) }))
            done += m
            i = j
        }
        return Shaped(out, passes)
    }

    /**
     * Quante uscite si superano entrando a [start] metri e uscendo dopo [m], e quali sono le altre strade oltre a quella da cui
     * si arriva e a quella che si prende. [side] dà il lato di una direzione vista arrivando (gradi, destra positiva, 180 è
     * alle spalle), [leaves] è quello dell'uscita presa, che prosegue lungo [road]; [came] è un punto
     * della strada appena fatta (manca se il viaggio parte da qui). Si gira a sinistra: le strade a destra si incontrano per prime.
     */
    private fun passed(ring: Ring, start: Double, m: Double, side: (Double) -> Double, leaves: Double,
                       came: LL?, road: List<LL>): Pair<Int, List<RingExit>> {
        fun from(e: RingExit) = (e.m - start + ring.length) % ring.length
        fun nearStart(e: RingExit) = from(e).let { minOf(it, ring.length - it) }
        fun nearEnd(e: RingExit) = abs(from(e) - m).let { minOf(it, ring.length - it) }
        fun apart(e: RingExit, to: Double) = abs(side(e.bearing) - to).let { minOf(it, 360 - it) }
        val taken = ring.exits.filter { nearEnd(it) < SAME_EXIT_M && road.size > 1 && sameLine(it.line, road) }.minByOrNull(::nearEnd)
            ?: ring.exits.filter { nearEnd(it) < SIDE_BY_SIDE_M }.minByOrNull { apart(it, leaves) }
        val behind = ring.exits.filter { came != null && it !== taken && nearStart(it) < SAME_EXIT_M && along(came, it.line).second < SAME_LINE_M }.minByOrNull(::nearStart)
            ?: ring.exits.filter { it !== taken && nearStart(it) < SIDE_BY_SIDE_M && apart(it, 180.0) < BEHIND_DEG }.minByOrNull { apart(it, 180.0) }
        val others = ring.exits.filter { it !== taken && it !== behind }
        return others.count { e ->
            when {
                nearEnd(e) < SIDE_BY_SIDE_M && nearEnd(e) <= nearStart(e) -> Geo.angleDiff(Math.toRadians(side(e.bearing)), Math.toRadians(leaves)) > 0
                nearStart(e) < SIDE_BY_SIDE_M -> side(e.bearing) > 0
                else -> from(e) < m
            }
        } to others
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

    /** I pezzi per zona (quadretti di circa 30 m), per trovare in fretta quelli che passano da un punto. */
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

        private companion object { const val STEP = 0.0003 }
    }
}
