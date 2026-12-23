package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Una freccia di senso unico: dove sta, verso dove punta, quanto è lungo il suo pezzo di strada e di che tipo è. */
class OneWayArrow(val at: LL, val bearing: Double, val blockM: Double, val cls: String = "")

/**
 * Come si spengono e si riaccendono le frecce accanto alle scritte. Si spengono subito, ma tornano solo dopo due secondi passati
 * lontano da tutte le scritte: quando l'auto gira o cambia lo zoom, una freccia che sfiora un riquadro lampeggerebbe.
 */
class ArrowFade {
    private class State(var seen: Double, var clearS: Double)
    private var states = HashMap<LL, State>()

    /** [targets]: quanto si vedrebbe ogni freccia per la sua posizione ([OneWayArrows.visibility]). [dt]: secondi passati. */
    fun step(arrows: List<OneWayArrow>, targets: List<Double>, dt: Double): List<Double> {
        val now = HashMap<LL, State>(arrows.size * 2)
        val out = arrows.indices.map { i ->
            val target = targets[i]
            val s = states[arrows[i].at]?.also { s ->
                s.clearS = if (target == 1.0) s.clearS + dt else 0.0
                if (target < s.seen) s.seen = maxOf(target, s.seen - dt / OFF_S)
                else if (s.clearS >= WAIT_S) s.seen = minOf(1.0, s.seen + dt / ON_S)
            } ?: State(target, if (target == 1.0) WAIT_S else 0.0)
            now[arrows[i].at] = s
            (s.seen * 10).roundToInt() / 10.0
        }
        states = now
        return out
    }

    private companion object {
        const val OFF_S = 0.15
        const val ON_S = 0.4
        const val WAIT_S = 2.0
    }
}

/**
 * Decide dove mettere le frecce dei sensi unici: una sola a metà di ogni isolato, cioè tra un incrocio e il
 * successivo. Se la mappa le mettesse da sola le conterebbe sui pezzi di strada dei dati, e un isolato
 * corto diviso in due pezzi ne avrebbe due.
 */
object OneWayArrows {
    /** Sotto questa lunghezza niente freccia (per esempio tra le due carreggiate di un viale). */
    const val MIN_BLOCK_M = 30.0
    /** Un isolato più lungo di così ha più frecce, a distanze uguali. */
    private const val EVERY_M = 250.0
    /** Direzioni più vicine di così, nello stesso punto, sono la stessa strada disegnata due volte. */
    private val SAME_DIR = Math.toRadians(10.0)
    /** Quanto può distare un pezzo di strada dal suo seguito nel riquadro di mappa accanto. */
    private const val JOIN_M = 1.0
    /** Distanza minima tra due frecce qualsiasi. */
    private const val MIN_GAP_M = 25.0
    /** Due sensi unici opposti più vicini di così sono le due metà della stessa strada. */
    private const val TWIN_ROAD_M = 16.0
    /** Metà della freccia sul terreno, allo zoom in cui è più grande; quanto stare lontani da un incrocio e da un'altra strada. */
    private const val HALF_ARROW_M = 6.0
    private const val FROM_CROSSING_M = 10.0
    private const val TOUCH_M = 9.0
    private const val M_PER_DEG = 111_320.0
    /** Lunghezza della freccia sullo schermo, e spazio che le serve attorno perché la mappa resti leggibile. */
    private const val ARROW_DP = 14.0
    private const val ROOM_DP = 50.0
    /** Sagoma: quanto avanti e quanto di lato, in parti della lunghezza (metà freccia, l'altra è speculare). */
    private val SHAPE = listOf(-0.5 to 0.1, 0.05 to 0.1, 0.05 to 0.27, 0.5 to 0.0)

    /**
     * Contorno della freccia, chiuso, grande [metersPerDp] x 14 metri così sullo schermo ha sempre la stessa
     * misura; null se a questo zoom l'isolato è troppo corto per averne una senza affollare.
     */
    fun outline(a: OneWayArrow, metersPerDp: Double): List<LL>? {
        if (a.blockM < ROOM_DP * metersPerDp) return null
        val half = SHAPE + SHAPE.dropLast(1).reversed().map { (f, s) -> f to -s }
        val pts = half.map { (forward, side) ->
            val (la, lo) = Geo.move(a.at.lat, a.at.lon, a.bearing, forward * ARROW_DP * metersPerDp)
            Geo.move(la, lo, a.bearing + PI / 2, side * ARROW_DP * metersPerDp).let { LL(it.first, it.second) }
        }
        return pts + pts[0]
    }

    /** Quanto manca, in dp, dal bordo di una scritta perché la freccia sparisca del tutto e perché si veda intera. */
    private const val GONE_DP = 4.0
    private const val FULL_DP = 12.0
    /** Metà della larghezza della freccia, in parti della lunghezza. */
    private const val HALF_WIDTH = 0.27

    /**
     * Quanto si vede la freccia, da 0 a 1 a passi di un decimo. Si spegne poco a poco mentre si avvicina a una scritta: tagliata a
     * metà dal riquadro disturberebbe la lettura. [areas]: riquadri delle scritte rispetto
     * all'auto, in dp, sinistra, alto, destra, basso. [heading]: direzione verso l'alto dello schermo, in radianti.
     */
    fun visibility(a: OneWayArrow, car: LL, heading: Double, metersPerDp: Double, areas: List<FloatArray>): Double {
        if (areas.isEmpty()) return 1.0
        val east = (a.at.lon - car.lon) * cos(Math.toRadians(car.lat)) * M_PER_DEG / metersPerDp
        val north = (a.at.lat - car.lat) * M_PER_DEG / metersPerDp
        val x = east * cos(heading) - north * sin(heading)
        val y = -(east * sin(heading) + north * cos(heading))
        val dx = sin(a.bearing - heading) * ARROW_DP / 2
        val dy = -cos(a.bearing - heading) * ARROW_DP / 2
        val nearest = areas.minOf { r ->
            (-1..1).minOf { k ->
                val px = x + dx * k
                val py = y + dy * k
                hypot(maxOf(r[0] - px, px - r[2], 0.0), maxOf(r[1] - py, py - r[3], 0.0))
            }
        } - HALF_WIDTH * ARROW_DP
        return (((nearest - GONE_DP) / (FULL_DP - GONE_DP)).coerceIn(0.0, 1.0) * 10).roundToInt() / 10.0
    }

    /** Le frecce entro [meters] dall'auto. */
    fun near(all: List<OneWayArrow>, car: LL, meters: Double): List<OneWayArrow> =
        all.filter { Geo.distance(car.lat, car.lon, it.at.lat, it.at.lon) < meters }

    fun place(all: List<Road>): List<OneWayArrow> {
        val roads = markCrossings(all.filter { it.points.size >= 2 }.distinctBy { it.points to it.oneway })
        val crossings = crossings(roads)
        val pieces = ArrayList<List<LL>>()
        val classes = ArrayList<String>()
        for (r in roads) if (r.oneway != 0)
            for (piece in split(if (r.oneway > 0) r.points else r.points.reversed(), crossings)) {
                pieces.add(piece)
                classes.add(r.cls)
            }
        val grid = Grid(pieces)
        val lines = roads.map { it.points }
        val nearby = Grid(lines)
        // I pezzi che continuano un altro pezzo non sono l'inizio di un isolato: li raggiungo dal precedente.
        val starts = pieces.indices.filter { i ->
            pieces[i].first() in crossings || next(pieces[i].first(), startDir(pieces[i]), i, pieces, grid, before = true) == null
        }
        val found = ArrayList<OneWayArrow>()
        for (s in starts) {
            val block = ArrayList(pieces[s])
            val seen = hashSetOf(s)
            while (block.last() !in crossings) {
                val (index, rest) = next(block.last(), DemoRoute.endBearing(block), -1, pieces, grid, before = false) ?: break
                if (!seen.add(index)) break
                block.addAll(rest)
            }
            val length = DemoRoute.length(block)
            if (length < MIN_BLOCK_M) continue
            val n = (length / EVERY_M).roundToInt().coerceAtLeast(1)
            for (k in 0 until n) {
                val at = goodSpot(block, length * (k + 0.5) / n, length / n, lines, nearby) ?: continue
                val (p, dir) = DemoRoute.at(block, at)
                if (!besideOpposite(p, dir, pieces, grid)) found.add(OneWayArrow(p, dir, length / n, classes[s]))
            }
        }
        // Mai due frecce vicine: tra due che si toccherebbero resta quella dell'isolato più lungo.
        val out = ArrayList<OneWayArrow>()
        for (a in found.sortedByDescending { it.blockM })
            if (out.none { Geo.distance(it.at.lat, it.at.lon, a.at.lat, a.at.lon) < MIN_GAP_M }) out.add(a)
        return out
    }

    /**
     * Il punto più vicino a [middle] (metri lungo l'isolato) dove la freccia si vede al centro della strada: su un tratto
     * dritto, e senza un'altra strada così vicina che le due, disegnate, si toccano. null se non ce n'è uno.
     */
    private fun goodSpot(block: List<LL>, middle: Double, slotM: Double, lines: List<List<LL>>, grid: Grid): Double? {
        val reach = slotM / 2 - FROM_CROSSING_M
        var off = 0.0
        while (off <= reach) {
            for (at in if (off == 0.0) listOf(middle) else listOf(middle + off, middle - off))
                if (isStraight(block, at) && !touchesAnother(block, at, lines, grid)) return at
            off += 4.0
        }
        return null
    }

    private fun isStraight(block: List<LL>, at: Double): Boolean {
        val (p, dir) = DemoRoute.at(block, at)
        return listOf(-HALF_ARROW_M, HALF_ARROW_M).all { d ->
            val end = Geo.move(p.lat, p.lon, dir, d).let { LL(it.first, it.second) }
            block.zipWithNext().any { (a, b) -> DemoRoute.project(end, a, b).second < 0.6 }
        }
    }

    private fun touchesAnother(block: List<LL>, at: Double, lines: List<List<LL>>, grid: Grid): Boolean {
        val p = DemoRoute.at(block, at).first
        return grid.near(p).any { index ->
            lines[index].zipWithNext().any { (a, b) ->
                val (t, d) = DemoRoute.project(p, a, b)
                // La strada stessa, e quelle che partono da lei, hanno il punto più vicino sull'isolato.
                d < TOUCH_M && d > 0.7 && LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t).let { q ->
                    block.zipWithNext().none { (u, v) -> DemoRoute.project(q, u, v).second < 0.7 }
                }
            }
        }
    }

    /**
     * true se accanto c'è la carreggiata opposta: le due insieme si leggono come una strada normale a doppio
     * senso, e due frecce contrarie appiccicate confonderebbero soltanto.
     */
    private fun besideOpposite(p: LL, dir: Double, pieces: List<List<LL>>, grid: Grid): Boolean =
        grid.near(p).any { index ->
            pieces[index].zipWithNext().any { (a, b) ->
                DemoRoute.project(p, a, b).second < TWIN_ROAD_M &&
                    abs(Geo.angleDiff(Geo.bearing(a.lat, a.lon, b.lat, b.lon), dir)) > PI - 0.35
            }
        }

    /**
     * Aggiunge un punto dove due strade si incrociano: nei dati della mappa, semplificati, a volte quel punto
     * manca, e i due isolati sembrerebbero uno solo con la freccia in mezzo all'incrocio.
     */
    private fun markCrossings(roads: List<Road>): List<Road> {
        val lines = roads.map { it.points }
        val grid = Grid(lines)
        val extra = HashMap<Pair<Int, Int>, ArrayList<Pair<Double, LL>>>()
        for ((r, l) in lines.withIndex()) for (i in 1 until l.size) {
            val a = l[i - 1]
            val b = l[i]
            for ((r2, i2) in grid.segments(a, b)) {
                if (r2 <= r) continue
                val c = lines[r2][i2 - 1]
                val d = lines[r2][i2]
                val (t, u) = crossing(a, b, c, d) ?: continue
                // Se una delle due ha già un punto lì, uso quello: i due punti devono essere identici.
                val p = listOf(a, b, c, d).firstOrNull { q -> onBoth(q, a, b, c, d) }
                    ?: LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
                if (p != a && p != b) extra.getOrPut(r to i) { ArrayList() }.add(t to p)
                if (p != c && p != d) extra.getOrPut(r2 to i2) { ArrayList() }.add(u to p)
            }
        }
        if (extra.isEmpty()) return roads
        return roads.mapIndexed { r, road ->
            val pts = arrayListOf(road.points[0])
            for (i in 1 until road.points.size) {
                extra[r to i]?.sortedBy { it.first }?.forEach { if (it.second != pts.last()) pts.add(it.second) }
                if (road.points[i] != pts.last()) pts.add(road.points[i])
            }
            if (pts.size < 2) road else Road(pts, road.oneway, road.cls)
        }
    }

    private fun onBoth(q: LL, a: LL, b: LL, c: LL, d: LL) =
        DemoRoute.project(q, a, b).second < JOIN_M && DemoRoute.project(q, c, d).second < JOIN_M

    /** Dove si tagliano i tratti a-b e c-d (frazioni lungo l'uno e l'altro), null se non si toccano o sono quasi paralleli. */
    private fun crossing(a: LL, b: LL, c: LL, d: LL): Pair<Double, Double>? {
        val kx = cos(Math.toRadians(a.lat)) * M_PER_DEG
        val bx = (b.lon - a.lon) * kx; val by = (b.lat - a.lat) * M_PER_DEG
        val cx = (c.lon - a.lon) * kx; val cy = (c.lat - a.lat) * M_PER_DEG
        val ex = (d.lon - c.lon) * kx; val ey = (d.lat - c.lat) * M_PER_DEG
        val lb = hypot(bx, by)
        val le = hypot(ex, ey)
        val det = bx * ey - by * ex
        if (lb == 0.0 || le == 0.0 || abs(det) < lb * le * sin(SAME_DIR)) return null
        val t = (cx * ey - cy * ex) / det
        val u = (cx * by - cy * bx) / det
        // Tolleranza di un metro: una strada che finisce appena prima dell'altra ci arriva lo stesso.
        if (t < -JOIN_M / lb || t > 1 + JOIN_M / lb || u < -JOIN_M / le || u > 1 + JOIN_M / le) return null
        return t.coerceIn(0.0, 1.0) to u.coerceIn(0.0, 1.0)
    }

    /** I punti da cui partono almeno tre strade in direzioni diverse. */
    private fun crossings(roads: List<Road>): Set<LL> {
        val dirs = HashMap<LL, ArrayList<Double>>()
        fun add(a: LL, b: LL) {
            if (a == b) return
            val d = Geo.bearing(a.lat, a.lon, b.lat, b.lon)
            val known = dirs.getOrPut(a) { ArrayList() }
            if (known.none { abs(Geo.angleDiff(it, d)) < SAME_DIR }) known.add(d)
        }
        for (r in roads) for (i in 1 until r.points.size) {
            add(r.points[i - 1], r.points[i])
            add(r.points[i], r.points[i - 1])
        }
        return dirs.filterValues { it.size > 2 }.keys
    }

    private fun split(l: List<LL>, crossings: Set<LL>): List<List<LL>> {
        val out = ArrayList<List<LL>>()
        var from = 0
        for (i in 1 until l.size) if (i == l.size - 1 || l[i] in crossings) {
            out.add(l.subList(from, i + 1).toList())
            from = i
        }
        return out
    }

    private fun startDir(l: List<LL>) = DemoRoute.endBearing(l.reversed()) + PI

    /**
     * Il pezzo che passa per [p] andando verso [dir], con i punti che restano da lì in poi. Serve dove i dati
     * dividono una strada senza che ci sia un incrocio: tra due vie con nomi diversi, o al bordo dei riquadri
     * di mappa, dove i due pezzi si sovrappongono. Con [before] cerco invece un pezzo che arriva fino a [p].
     */
    private fun next(p: LL, dir: Double, self: Int, pieces: List<List<LL>>, grid: Grid, before: Boolean): Pair<Int, List<LL>>? {
        for (index in grid.near(p)) {
            if (index == self) continue
            val l = pieces[index]
            for (i in 1 until l.size) {
                val (t, d) = DemoRoute.project(p, l[i - 1], l[i])
                if (d > JOIN_M) continue
                val here = DemoRoute.at(listOf(l[i - 1], l[i]), Geo.distance(l[i - 1].lat, l[i - 1].lon, l[i].lat, l[i].lon) * t).first
                val rest = if (before) l.subList(0, i) + here else listOf(here) + l.subList(i, l.size)
                if (DemoRoute.length(rest) < JOIN_M) continue
                val d2 = if (before) DemoRoute.endBearing(rest) else startDir(rest)
                if (abs(Geo.angleDiff(d2, dir)) < PI / 2) return index to rest.drop(1)
            }
        }
        return null
    }

    /** Elenco dei pezzi per zona (quadretti di circa 100 m), per non confrontare ogni pezzo con tutti gli altri. */
    private class Grid(pieces: List<List<LL>>) {
        private val cells = HashMap<Pair<Int, Int>, LinkedHashSet<Int>>()
        private val bySegment = HashMap<Pair<Int, Int>, ArrayList<Pair<Int, Int>>>()
        private val kx = if (pieces.isEmpty()) 1.0 else cos(Math.toRadians(pieces[0][0].lat))

        private fun cell(p: LL) = floor(p.lat / STEP).toInt() to floor(p.lon * kx / STEP).toInt()

        init {
            for ((n, l) in pieces.withIndex()) for (i in 1 until l.size) {
                val (a0, a1) = cell(l[i - 1])
                val (b0, b1) = cell(l[i])
                for (y in minOf(a0, b0)..maxOf(a0, b0)) for (x in minOf(a1, b1)..maxOf(a1, b1)) {
                    cells.getOrPut(y to x) { LinkedHashSet() }.add(n)
                    bySegment.getOrPut(y to x) { ArrayList() }.add(n to i)
                }
            }
        }

        /** I tratti (strada, indice del secondo punto) che passano negli stessi quadretti del tratto a-b. */
        fun segments(a: LL, b: LL): Set<Pair<Int, Int>> {
            val (a0, a1) = cell(a)
            val (b0, b1) = cell(b)
            val out = HashSet<Pair<Int, Int>>()
            for (y in minOf(a0, b0)..maxOf(a0, b0)) for (x in minOf(a1, b1)..maxOf(a1, b1))
                bySegment[y to x]?.let { out.addAll(it) }
            return out
        }

        fun near(p: LL): Set<Int> {
            val (y, x) = cell(p)
            val out = LinkedHashSet<Int>()
            for (dy in -1..1) for (dx in -1..1) cells[y + dy to x + dx]?.let { out.addAll(it) }
            return out
        }

        private companion object { const val STEP = 0.0009 }
    }
}
