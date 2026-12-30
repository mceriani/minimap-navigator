package it.minimapnav

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * La linea del viaggio come si disegna: la strada dei dati con gli angoli arrotondati, e per ogni tratto la grandezza della strada sotto,
 * che ne decide il colore. I metri sono quelli del percorso di partenza, così indicazioni e disegno vanno insieme.
 */
class TripLine private constructor(path: List<LL>, roads: List<DrawnRoad>, before: TripLine?, move: ((LL, LL) -> LL?)?) {
    constructor(path: List<LL>, roads: List<DrawnRoad>, before: TripLine? = null) : this(path, roads, before, null)

    /** Un tratto della linea. [size] è la grandezza della strada (vedi [RoadWidths]); per il bagliore ha i decimali. */
    class Part(val points: List<LL>, val size: Double)
    private class Span(val from: Double, val to: Double, val size: Double)

    val length = DemoRoute.length(path)
    private val n = max(1, ceil(length).toInt())
    private val step = length / n
    private val plain: List<LL> = DemoRoute.steps(path, step).map { it.first }.take(n).plus(path.takeLast(1))
    private val sharp: List<LL> = if (move == null) plain else shifted(plain, move)
    private val line: List<LL> = soften(sharp)
    private val keep = corners(line)

    private val kx = KY * Math.cos(Math.toRadians(path.firstOrNull()?.lat ?: 0.0))
    /** Grandezza della strada ogni [SIZE_STEP_M] metri, -1 dove non si trova. */
    private val sizes: IntArray = IntArray(ceil(length / SIZE_STEP_M).toInt()) { -1 }.also { s ->
        val index = Index(roads)
        for (i in s.indices) {
            // I riquadri delle strade già passate possono non esserci più: vale quello che si era trovato allora.
            val known = before?.sizes?.getOrNull(i) ?: -1
            s[i] = if (known >= 0) known else index.sizeUnder(at(i * SIZE_STEP_M), at((i + 1) * SIZE_STEP_M))
        }
    }
    private val spans = spans()
    private val glow = glow()

    private val from = path

    /** La stessa linea, con gli stessi metri, spostata punto per punto: [by] dice di quanto, dal punto e da quello dopo, o niente se lì non c'è una strada. */
    fun moved(by: (LL, LL) -> LL?): TripLine = TripLine(from, emptyList(), this, by)

    /** Dove la strada non si trova si passa piano da uno spostamento all'altro. */
    private fun shifted(l: List<LL>, by: (LL, LL) -> LL?): List<LL> {
        val d = l.indices.map { i -> if (l.size < 2) null else by(l[i], if (i < l.size - 1) l[i + 1] else LL(2 * l[i].lat - l[i - 1].lat, 2 * l[i].lon - l[i - 1].lon)) }
        val known = d.indices.filter { d[it] != null }
        if (known.isEmpty()) return l
        var k = 0
        return l.indices.map { i ->
            while (k < known.size - 1 && known[k + 1] <= i) k++
            val a = known[k]
            val b = known[min(k + 1, known.size - 1)]
            val t = if (i <= a || a == b) 0.0 else ((i - a).toDouble() / (b - a)).coerceIn(0.0, 1.0)
            LL(l[i].lat + d[a]!!.lat + (d[b]!!.lat - d[a]!!.lat) * t, l[i].lon + d[a]!!.lon + (d[b]!!.lon - d[a]!!.lon) * t)
        }
    }

    /** Dove si è a [m] metri dall'inizio. */
    fun at(m: Double): LL {
        if (line.size < 2 || step == 0.0) return line.first()
        val x = (m / step).coerceIn(0.0, line.size - 1.0)
        val i = min(x.toInt(), line.size - 2)
        val a = line[i]
        val b = line[i + 1]
        return LL(a.lat + (b.lat - a.lat) * (x - i), a.lon + (b.lon - a.lon) * (x - i))
    }

    /** La linea da [from] a [to] metri, con i soli punti che servono. */
    fun between(from: Double, to: Double): List<LL> {
        val a = from.coerceIn(0.0, length)
        val b = to.coerceIn(0.0, length)
        if (b <= a) return emptyList()
        val out = arrayListOf(at(a))
        for (i in floor(a / step).toInt() + 1 until min(ceil(b / step).toInt(), line.size)) if (keep[i]) out.add(line[i])
        out.add(at(b))
        return out
    }

    /** La strada percorsa da [from] a [to] metri, divisa per grandezza. La più piccola va un po' sotto la più grande: tra le due non resta un filo. */
    fun road(from: Double, to: Double): List<Part> = spans.mapIndexedNotNull { i, s ->
        fun lap(next: Span?) = if (next != null && next.size > s.size) LAP_M else 0.0
        val p = between(max(from, s.from - lap(spans.getOrNull(i - 1))), min(to, s.to + lap(spans.getOrNull(i + 1))))
        if (p.size < 2) null else Part(p, s.size)
    }

    /** La strada dei dati da [from] a [to] metri, con i suoi spigoli. */
    fun sharp(from: Double, to: Double): List<LL> =
        if (step == 0.0) sharp else sharp.subList(floor(from / step).toInt().coerceIn(0, sharp.size - 1), (ceil(to / step).toInt() + 1).coerceIn(1, sharp.size))

    /** Lo stesso per il bagliore attorno alla linea: dove cambia la strada la tinta passa in una ventina di metri. */
    fun glow(from: Double, to: Double): List<Part> = cut(glow, from, to)

    private fun cut(l: List<Span>, from: Double, to: Double) = l.mapNotNull { s ->
        val p = between(max(from, s.from), min(to, s.to))
        if (p.size < 2) null else Part(p, s.size)
    }

    /** Media a campana di circa 5 metri: la linea resta sulla strada ma non ha più spigoli. */
    private fun soften(l: List<LL>): List<LL> = l.indices.map { i ->
        val k = minOf(SOFT_REACH, i, l.size - 1 - i)
        var lat = 0.0
        var lon = 0.0
        var sum = 0.0
        for (d in -k..k) {
            val w = SOFT[abs(d)]
            lat += l[i + d].lat * w; lon += l[i + d].lon * w; sum += w
        }
        LL(lat / sum, lon / sum)
    }

    /** I punti da tenere perché la linea non si sposti più di 3 centimetri. */
    private fun corners(l: List<LL>): BooleanArray {
        val out = BooleanArray(l.size)
        if (l.isEmpty()) return out
        out[0] = true
        out[l.size - 1] = true
        val todo = arrayListOf(0 to l.size - 1)
        while (todo.isNotEmpty()) {
            val (a, b) = todo.removeAt(todo.size - 1)
            var far = CORNER_M
            var at = -1
            for (i in a + 1 until b) DemoRoute.project(l[i], l[a], l[b]).second.let { if (it > far) { far = it; at = i } }
            if (at < 0) continue
            out[at] = true
            todo.add(a to at)
            todo.add(at to b)
        }
        return out
    }

    /** I tratti di strada della stessa grandezza. Chi non ha trovato niente segue il vicino, e un cambio più corto di 30 metri non conta. */
    private fun spans(): List<Span> {
        class Run(var size: Int, var to: Int) { var count = 1 }
        val runs = ArrayList<Run>()
        for ((i, s) in sizes.withIndex()) {
            val last = runs.lastOrNull()
            if (last != null && (last.size == s || s < 0)) { last.to = i + 1; last.count++ } else runs.add(Run(s, i + 1))
        }
        var i = 1
        while (i < runs.size) {
            val a = runs[i - 1]
            val b = runs[i]
            if (b.count * SIZE_STEP_M < SHORT_M && i < runs.size - 1 || b.size == a.size || a.size < 0) {
                if (a.size < 0) a.size = b.size
                a.to = b.to
                a.count += b.count
                runs.removeAt(i)
            } else i++
        }
        var from = 0
        return runs.map { r -> Span(from * SIZE_STEP_M, min(length, r.to * SIZE_STEP_M), max(0, r.size).toDouble()).also { from = r.to } }
    }

    private fun glow(): List<Span> {
        val flat = DoubleArray(sizes.size)
        for (s in spans) for (i in (s.from / SIZE_STEP_M).toInt() until min(flat.size, ceil(s.to / SIZE_STEP_M).toInt())) flat[i] = s.size
        val out = ArrayList<Span>()
        for (i in flat.indices) {
            val near = max(0, i - GLOW_EASE)..min(flat.size - 1, i + GLOW_EASE)
            val v = Math.round(near.sumOf { flat[it] } / near.count() * 10) / 10.0
            val to = min(length, (i + 1) * SIZE_STEP_M)
            val last = out.lastOrNull()
            if (last != null && last.size == v) out[out.size - 1] = Span(last.from, to, v) else out.add(Span(i * SIZE_STEP_M, to, v))
        }
        return out
    }

    /** Le strade per zona, per trovare quella che passa sotto un tratto della linea. */
    private inner class Index(roads: List<DrawnRoad>) {
        private inner class Seg(val ax: Double, val ay: Double, val bx: Double, val by: Double, val size: Int, val flat: Boolean, val ramp: Boolean)
        private val cells = HashMap<Pair<Int, Int>, ArrayList<Seg>>()
        private fun cell(v: Double) = floor(v / CELL_M).toInt()

        init {
            // Solo quelle che passano nei quadretti della linea.
            for (p in line) cells.getOrPut(cell(p.lon * kx) to cell(p.lat * KY)) { ArrayList() }
            for (r in roads) for ((a, b) in r.points.zipWithNext()) {
                val s = Seg(a.lon * kx, a.lat * KY, b.lon * kx, b.lat * KY, max(0, r.size), !r.tunnel && !r.bridge && !r.ramp, r.ramp)
                for (x in cell(min(s.ax, s.bx) - UNDER_M)..cell(max(s.ax, s.bx) + UNDER_M))
                    for (y in cell(min(s.ay, s.by) - UNDER_M)..cell(max(s.ay, s.by) + UNDER_M)) cells[x to y]?.add(s)
            }
        }

        /** La grandezza della strada più vicina che va nella stessa direzione, o -1. */
        fun sizeUnder(from: LL, to: LL): Int {
            val x = (from.lon + to.lon) / 2 * kx
            val y = (from.lat + to.lat) / 2 * KY
            val u = (to.lon - from.lon) * kx
            val v = (to.lat - from.lat) * KY
            val len = hypot(u, v)
            var best = UNDER_M
            var size = -1
            // Le strade più grandi che corrono ai due lati, a sinistra e a destra.
            val beside = intArrayOf(-1, -1)
            if (len > 0) for (s in cells[cell(x) to cell(y)].orEmpty()) {
                val ex = s.bx - s.ax
                val ey = s.by - s.ay
                val l = hypot(ex, ey)
                if (l == 0.0 || abs((ex * u + ey * v) / l / len) < 0.88) continue
                val t = (((x - s.ax) * ex + (y - s.ay) * ey) / l / l).coerceIn(0.0, 1.0)
                val d = hypot(x - s.ax - ex * t, y - s.ay - ey * t)
                // Chi è già sull'asfalto di una strada più grande è su quella, anche se accanto ne corre una più piccola.
                // Una rampa no: sta sotto alla strada in cui entra, che resta del suo colore.
                val far = if (s.size > RoadWidths.STREET && !s.ramp && d < ON_M) d - ON_M * s.size else d
                if (d < UNDER_M && far < best) { best = far; size = s.size }
                if (s.flat && d < BESIDE_M) (if (u * (s.ay + ey * t - y) - v * (s.ax + ex * t - x) > 0) 0 else 1).let { side -> beside[side] = max(beside[side], s.size) }
            }
            // In mezzo a due carreggiate, a pochi metri, si è sulla stessa strada: del suo colore sarebbe una striscia.
            return if (size < 0) size else max(size, min(beside[0], beside[1]))
        }
    }

    private companion object {
        const val KY = 111_320.0
        const val SOFT_REACH = 15
        val SOFT = DoubleArray(SOFT_REACH + 1) { d -> exp(-(d / 5.0) * (d / 5.0) / 2) }
        const val CORNER_M = 0.03
        const val SIZE_STEP_M = 2.0
        const val SHORT_M = 30.0
        const val LAP_M = 1.5
        /** Su quanti passi prima e dopo passa la tinta del bagliore. */
        const val GLOW_EASE = 5
        /** Quanto può essere lontana la strada sotto la linea. */
        const val UNDER_M = 16.0
        /** Entro quanti metri dal suo centro si è di sicuro sull'asfalto di una strada grande. */
        const val ON_M = 5.0
        /** Quanto sono lontane, al massimo, due carreggiate che da vicino la coprono. */
        const val BESIDE_M = 13.0
        const val CELL_M = 64.0
    }
}
