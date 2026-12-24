package it.minimapnav

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Gli spazi troppo stretti tra le strade: fessure, puntini scuri, isole dove ci starebbe solo il bordo. Si riempiono con una regola sola: resta
 * terreno dove ci sta un cerchio di un certo raggio, al massimo [most] metri, il resto diventa strada. Così uno spartitraffico che si stringe finisce in modo
 * graduale, invece di spezzarsi, e zoomando gli spazi si chiudono piano.
 * È una griglia attorno a ([x], [y]), larga [reach] metri per lato e ferma sul terreno, con la distanza di ogni cella dalla strada più vicina.
 */
class RoadGaps(x: Double, y: Double, reach: Double, private val cell: Double, most: Double) {
    /** Uno spazio da riempire, lungo [length] metri. [kinds]: un bit per ogni tipo di strada che ha attorno, se non la tocca appena. [open]: da qualche parte dà sul terreno. */
    class Gap(val outline: List<DoubleArray>, val holes: List<List<DoubleArray>>, val kinds: Int, val length: Double, val open: Boolean)

    private val x0 = floor((x - reach) / cell).toInt()
    private val y0 = floor((y - reach) / cell).toInt()
    private val n = ceil(2 * reach / cell).toInt()
    private val grid = Grid.of(n * n).also { it.columns(n) }
    private val away = grid.away
    private val kind = grid.kind
    /** Le strade contano un po' più strette del vero, e il cerchio un po' più grande: se no uno spazio più sottile di una cella non si vedrebbe. */
    private val slack = cell / 2
    private val room = most + slack + cell * 2

    /** Una strada dritta da a verso b, larga [half] per lato. Un'estremità [flatA] o [flatB] è tagliata dritta, se no è tonda. */
    fun road(ax: Double, ay: Double, bx: Double, by: Double, half: Double, type: Int, flatA: Boolean = false, flatB: Boolean = false) =
        strip(ax, ay, bx, by, half - slack, flatA, flatB) { k, d -> near(k, d, type) }

    private inline fun strip(ax: Double, ay: Double, bx: Double, by: Double, half: Double, flatA: Boolean, flatB: Boolean, put: (Int, Float) -> Unit) {
        val px = ax / cell - x0; val py = ay / cell - y0
        val dx = bx / cell - x0 - px; val dy = by / cell - y0 - py
        val far = (half + room) / cell
        val len2 = (dx * dx + dy * dy).let { if (it == 0.0) 1.0 else it }
        for (j in max(0.0, floor(min(py, py + dy) - far)).toInt()..min(n - 1.0, max(py, py + dy) + far).toInt()) {
            // Solo la striscia attorno alla strada su questa riga, non tutto il rettangolo che la contiene.
            val (from, to) = span(px, dx, py, dy, j + 0.5, far) ?: continue
            for (i in from..to) {
                val t = ((i + 0.5 - px) * dx + (j + 0.5 - py) * dy) / len2
                if (flatA && t < 0 || flatB && t > 1) continue
                val s = t.coerceIn(0.0, 1.0)
                val ex = i + 0.5 - px - dx * s; val ey = j + 0.5 - py - dy * s
                put(j * n + i, (sqrt(ex * ex + ey * ey) * cell - half).toFloat())
            }
        }
    }

    /** Un pezzo di strada di forma qualsiasi, con il contorno chiuso. Con [type] negativo resta il tipo della strada a cui sta attaccato. */
    fun area(outline: List<DoubleArray>, type: Int) {
        val ring = thinned(outline, AREA_THIN_M, Double.MAX_VALUE)
        val xs = DoubleArray(ring.size) { ring[it][0] }
        val ys = DoubleArray(ring.size) { ring[it][1] }
        // Prima quanto dista ogni cella dal contorno, poi il segno: dentro è negativo.
        val own = grid.own
        val seen = grid.stack
        var count = 0
        for (k in 1 until xs.size) strip(xs[k - 1], ys[k - 1], xs[k], ys[k], 0.0, false, false) { c, d ->
            if (own[c] == Float.MAX_VALUE) seen[count++] = c
            if (d < own[c]) own[c] = d
        }
        for (j in max(0.0, floor(ys.min() / cell - y0)).toInt()..min(n - 1.0, ys.max() / cell - y0).toInt()) {
            val y = (j + 0.5 + y0) * cell
            val cuts = ArrayList<Double>()
            for (k in 1 until xs.size) if (ys[k - 1] > y != ys[k] > y) cuts.add((xs[k - 1] + (xs[k] - xs[k - 1]) * (y - ys[k - 1]) / (ys[k] - ys[k - 1])) / cell - x0)
            cuts.sort()
            for (c in 0 until cuts.size - 1 step 2) for (i in max(0.0, ceil(cuts[c] - 0.5)).toInt()..min(n - 1.0, floor(cuts[c + 1] - 0.5)).toInt()) (j * n + i).let { k ->
                if (own[k] == Float.MAX_VALUE) seen[count++] = k
                own[k] = -min(own[k], (cell * 4).toFloat())
            }
        }
        for (i in 0 until count) { near(seen[i], own[seen[i]] + slack.toFloat(), type); own[seen[i]] = Float.MAX_VALUE }
    }

    /** Come quello di kotlin.math, che però è molto più lento e serve per numeri enormi. */
    private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)

    private fun near(k: Int, d: Float, type: Int) { if (d < away[k]) { away[k] = d; if (type >= 0) kind[k] = type.toByte() } }

    /** Da quale a quale cella della riga [y] il tratto è a meno di [reach]: un po' abbondante, ma molto meno di tutta la riga. */
    private fun span(ax: Double, dx: Double, ay: Double, dy: Double, y: Double, reach: Double): Pair<Int, Int>? {
        var t0 = 0.0
        var t1 = 1.0
        if (kotlin.math.abs(dy) > 1e-9) {
            val u = (y - reach - ay) / dy
            val v = (y + reach - ay) / dy
            t0 = max(0.0, min(u, v)); t1 = min(1.0, max(u, v))
            if (t0 > t1) return null
        } else if (kotlin.math.abs(y - ay) > reach) return null
        val from = max(0.0, floor(min(ax + dx * t0, ax + dx * t1) - reach)).toInt()
        val to = min(n - 1.0, max(ax + dx * t0, ax + dx * t1) + reach).toInt()
        return if (from > to) null else from to to
    }

    /** Quanto dista la cella [k] dal terreno che resta sicuramente, cioè dove il cerchio ci sta con il centro. */
    private fun distances(radius: Double, speck: Double) {
        val seed = grid.seed
        val core = (radius + slack).toFloat()
        val deep = (-cell * 4).toFloat()
        for (k in 0 until n * n) seed[k] = if (away[k] >= core) k else NONE
        forgetSpecks(speck)
        // Quanto dista la cella dal suo seme migliore, tenuto da parte: si confronta otto volte per cella.
        val far = grid.over
        for (k in 0 until n * n) far[k] = if (seed[k] == k) 0f else Float.MAX_VALUE
        val xs = grid.xs
        val side = cell.toFloat()
        fun look(k: Int, x: Int, y: Int, j: Int) {
            val s = seed[j]
            if (s == NONE) return
            val dx = (x - xs[s]).toFloat(); val dy = (y - (s - xs[s]) / n).toFloat()
            val d = sqrt(dx * dx + dy * dy) * side - min(away[s] - core, side)
            if (d < far[k]) { far[k] = d; seed[k] = s }
        }
        for (y in 0 until n) {
            for (x in 0 until n) {
                val k = y * n + x
                if (seed[k] == k || away[k] < deep) continue
                if (x > 0) look(k, x, y, k - 1)
                if (y > 0) { look(k, x, y, k - n); if (x > 0) look(k, x, y, k - n - 1); if (x < n - 1) look(k, x, y, k - n + 1) }
            }
            for (x in n - 2 downTo 0) (y * n + x).let { k -> if (seed[k] != k && away[k] >= deep) look(k, x, y, k + 1) }
        }
        for (y in n - 1 downTo 0) {
            for (x in n - 1 downTo 0) {
                val k = y * n + x
                if (seed[k] == k || away[k] < deep) continue
                if (x < n - 1) look(k, x, y, k + 1)
                if (y < n - 1) { look(k, x, y, k + n); if (x > 0) look(k, x, y, k + n - 1); if (x < n - 1) look(k, x, y, k + n + 1) }
            }
            for (x in 1 until n) (y * n + x).let { k -> if (seed[k] != k && away[k] >= deep) look(k, x, y, k - 1) }
        }
        val over = grid.over
        for (k in 0 until n * n) over[k] = if (seed[k] == NONE) core else far[k] - core
    }

    /** Un'isola dove del terreno si vedrebbe solo un puntino in mezzo al bordo si riempie anche lei. */
    private fun forgetSpecks(speck: Double) {
        val seed = grid.seed
        val stack = grid.stack
        val state = grid.state
        val most = speck / cell
        // Da un giro all'altro restano i segni di quello prima.
        state.fill(NEW, 0, n * n)
        for (start in 0 until n * n) {
            if (seed[start] == NONE || state[start] != NEW) continue
            var size = 1
            stack[0] = start
            state[start] = KEPT
            var left = n; var right = 0; var low = n; var high = 0
            var next = 0
            // Appena si vede che è grande ci si ferma: il resto del terreno lo riconosce perché tocca una cella già segnata.
            var big = false
            while (next < size && !big) {
                val k = stack[next++]
                val x = k % n; val y = k / n
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                if (right - left >= most || high - low >= most) big = true
                for (side in 0..3) {
                    val j = when (side) {
                        0 -> if (x > 0) k - 1 else continue
                        1 -> if (x < n - 1) k + 1 else continue
                        2 -> if (y > 0) k - n else continue
                        else -> if (y < n - 1) k + n else continue
                    }
                    if (seed[j] == NONE || state[j] == KEPT) continue
                    if (state[j] == LEFT) { big = true; continue }
                    state[j] = KEPT
                    stack[size++] = j
                }
            }
            for (i in 0 until size) if (big) state[stack[i]] = LEFT else seed[stack[i]] = NONE
        }
        state.fill(NEW, 0, n * n)
    }

    /** Gli spazi dove non ci sta un cerchio di raggio [radius]. [spare] dice quali lasciare come sono, dal loro centro: quello di una rotonda non si riempie mai.
     * Con [apart] uno spazio lungo, che divide due strade affiancate, si riempie solo se è ancora più stretto. */
    fun gaps(radius: Double, apart: Boolean, spare: (Double, Double) -> Boolean): List<Gap> =
        if (!apart) filled(radius, max(radius * SPECK, SPECK_M), radius * CORNER, Double.MAX_VALUE, spare)
        else filled(radius, max(radius * SPECK, SPECK_M), radius * CORNER, LONG_M, spare) + filled(radius * NARROW, ALONE_M, radius * CORNER, Double.MAX_VALUE, spare)

    /** Gli spazi più corti di [most] metri, e più lunghi di [least] se danno sul terreno. Dove il cerchio ci sta per meno di [speck] metri non conta. */
    private fun filled(radius: Double, speck: Double, least: Double, most: Double, spare: (Double, Double) -> Boolean): List<Gap> {
        distances(radius, speck)
        val over = grid.over
        val state = grid.state
        state.fill(NEW, 0, n * n)
        val stack = grid.stack
        val lap = cell
        val out = ArrayList<Gap>()
        for (start in 0 until n * n) {
            if (state[start] != NEW || away[start] <= 0 || over[start] <= 0) continue
            var size = 1
            stack[0] = start
            state[start] = KEPT
            val beside = IntArray(32)
            var open = false
            var left = n; var right = 0; var low = n; var high = 0
            var sx = 0.0; var sy = 0.0
            var next = 0
            while (next < size) {
                val k = stack[next++]
                val x = k % n; val y = k / n
                sx += x; sy += y
                beside[kind[k].toInt()]++
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                for (side in 0..3) {
                    val j = when (side) {
                        0 -> if (x > 0) k - 1 else continue
                        1 -> if (x < n - 1) k + 1 else continue
                        2 -> if (y > 0) k - n else continue
                        else -> if (y < n - 1) k + n else continue
                    }
                    // Conta anche la strada dall'altra parte, se lo spazio è così stretto che ogni cella è più vicina a una sola delle due.
                    if (away[j] <= 0) { beside[kind[j].toInt()]++; continue }
                    if (state[j] != NEW) continue
                    if (over[j] <= 0) { open = true; continue }
                    state[j] = KEPT
                    stack[size++] = j
                }
            }
            // Lo spigolo tra due strade che si incrociano resta uno spigolo: si riempiono solo quelli stretti, a punta.
            val length = hypot((right - left + 1).toDouble(), (high - low + 1).toDouble()) * cell
            val keep = if (open) length > least
                else !spare((sx / size + x0 + 0.5) * cell, (sy / size + y0 + 0.5) * cell)
            if (!keep || length >= most) { for (i in 0 until size) state[stack[i]] = LEFT; continue }
            var kinds = 0
            for (t in beside.indices) if (beside[t] > beside.sum() * BARELY) kinds = kinds or (1 shl t)
            outlines(left, right, low, high, lap) { a, b -> out.add(Gap(a, b, kinds, length, open)) }
            for (i in 0 until size) state[stack[i]] = DONE
        }
        return out
    }

    /** Il contorno dello spazio appena trovato, che va un po' sotto le strade attorno. */
    private fun outlines(left: Int, right: Int, low: Int, high: Int, lap: Double, put: (List<DoubleArray>, List<List<DoubleArray>>) -> Unit) {
        // Può uscire dalla griglia: se no il contorno di uno spazio che arriva fino in fondo resterebbe aperto.
        val a = left - 3; val b = right + 3; val c = low - 3; val d = high + 3
        val w = b - a + 1; val h = d - c + 1
        val level = FloatArray(w * h) { -0.1f }
        for (y in low..high) for (x in left..right) if (grid.state[y * n + x] == KEPT)
            for (v in max(0, y - 2)..min(n - 1, y + 2)) for (u in max(0, x - 2)..min(n - 1, x + 2)) {
                val k = v * n + u
                if (level[(v - c) * w + u - a] == -0.1f && (away[k] <= 0 || grid.state[k] == KEPT || over(k) <= 0)) level[(v - c) * w + u - a] = min(over(k) + slack, away[k] - slack + lap).toFloat()
            }
        // Da un lato all'altro di ogni quadretto, con il pieno a sinistra. Un lato è due volte il suo punto, più uno se è verticale.
        val next = HashMap<Int, Int>()
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val k = y * w + x
            val code = (if (level[k] > 0) 1 else 0) or (if (level[k + 1] > 0) 2 else 0) or (if (level[k + w + 1] > 0) 4 else 0) or (if (level[k + w] > 0) 8 else 0)
            if (code == 0 || code == 15) continue
            val south = 2 * k; val east = 2 * (k + 1) + 1; val north = 2 * (k + w); val west = 2 * k + 1
            when (code) {
                1 -> next[south] = west; 2 -> next[east] = south; 4 -> next[north] = east; 8 -> next[west] = north
                3 -> next[east] = west; 6 -> next[north] = south; 12 -> next[west] = east; 9 -> next[south] = north
                7 -> next[north] = west; 14 -> next[west] = south; 13 -> next[south] = east; 11 -> next[east] = north
                5 -> { next[south] = west; next[north] = east }
                10 -> { next[east] = south; next[west] = north }
            }
        }
        fun at(e: Int): DoubleArray {
            val k = e / 2
            val j = if (e % 2 == 0) k + 1 else k + w
            val t = (level[k] / (level[k] - level[j])).toDouble()
            return doubleArrayOf((k % w + a + x0 + 0.5 + if (e % 2 == 0) t else 0.0) * cell, (k / w + c + y0 + 0.5 + if (e % 2 == 0) 0.0 else t) * cell)
        }
        val outer = ArrayList<List<DoubleArray>>()
        val holes = ArrayList<List<DoubleArray>>()
        while (next.isNotEmpty()) {
            val first = next.keys.first()
            val ring = ArrayList<DoubleArray>()
            var e = first
            while (true) { ring.add(at(e)); e = next.remove(e) ?: break; if (e == first) break }
            val thin = thinned(ring)
            if (thin.size > 3) (if (turn(thin) > 0) outer else holes).add(thin)
        }
        for (o in outer) put(o, if (outer.size == 1) holes else holes.filter { inside(it[0], o) })
    }

    private fun over(k: Int) = grid.over[k]

    /** Senza i punti in linea con quelli accanto, chiuso. */
    private fun thinned(ring: List<DoubleArray>, most: Double = THIN_M, longest: Double = MAX_SIDE_M): List<DoubleArray> {
        val out = arrayListOf(ring[0])
        for (i in 1 until ring.size - 1) {
            val a = out.last(); val p = ring[i]; val b = ring[i + 1]
            val len = hypot(b[0] - a[0], b[1] - a[1])
            if (len > longest || len == 0.0 || kotlin.math.abs((p[0] - a[0]) * (b[1] - a[1]) - (p[1] - a[1]) * (b[0] - a[0])) / len > most) out.add(p)
        }
        if (ring.size > 1) out.add(ring.last())
        out.add(ring[0])
        return out
    }

    private fun turn(r: List<DoubleArray>) = r.zipWithNext { a, b -> (a[0] - r[0][0]) * (b[1] - r[0][1]) - (b[0] - r[0][0]) * (a[1] - r[0][1]) }.sum()

    private fun inside(p: DoubleArray, ring: List<DoubleArray>): Boolean {
        var odd = false
        for (i in 1 until ring.size) {
            val a = ring[i - 1]; val b = ring[i]
            if (a[1] > p[1] != b[1] > p[1] && p[0] < (b[0] - a[0]) * (p[1] - a[1]) / (b[1] - a[1]) + a[0]) odd = !odd
        }
        return odd
    }

    /** I vettori della griglia: grandi, quindi si riusano da un calcolo all'altro. */
    private class Grid(size: Int) {
        val away = FloatArray(size)
        val over = FloatArray(size)
        /** Le distanze da una forma sola, mentre la si mette. */
        val own = FloatArray(size) { Float.MAX_VALUE }
        val kind = ByteArray(size)
        val state = ByteArray(size)
        val seed = IntArray(size)
        /** In che colonna sta ogni cella, per non fare la divisione ogni volta. */
        val xs = IntArray(size)
        private var width = 0
        fun columns(n: Int) { if (width != n) { width = n; for (k in xs.indices) xs[k] = k % n } }
        val stack = IntArray(size)

        companion object {
            private val last = ThreadLocal<Grid>()
            fun of(size: Int): Grid {
                val g = last.get()?.takeIf { it.away.size >= size } ?: Grid(size).also { last.set(it) }
                g.away.fill(Float.MAX_VALUE, 0, size)
                g.kind.fill(0, 0, size)
                g.state.fill(NEW, 0, size)
                return g
            }
        }
    }

    private companion object {
        const val NONE = -1
        /** Cosa si sa di una cella: niente, fa parte dello spazio che si sta guardando, già riempita, da lasciare. */
        const val NEW: Byte = 0
        const val KEPT: Byte = 1
        const val DONE: Byte = 2
        const val LEFT: Byte = 3
        /** Quanto è lungo, in raggi, il pezzetto che il cerchio lascia fuori in un angolo retto: 1,4. */
        const val CORNER = 1.7
        /** Quanto deve essere grande, in raggi, il posto dove il cerchio può stare. */
        const val SPECK = 1.8
        const val SPECK_M = 4.0
        /** Uno spazio lungo così divide due strade: a riempirlo diventerebbero una lastra sola. */
        const val LONG_M = 30.0
        const val NARROW = 0.7
        /** Tra due strade affiancate uno spazio più corto di così sarebbe un puntino. */
        const val ALONE_M = 16.0
        /** Sotto questa parte del suo contorno, una strada tocca appena lo spazio. */
        const val BARELY = 0.1
        const val THIN_M = 0.04
        const val AREA_THIN_M = 0.06
        const val MAX_SIDE_M = 12.0
    }
}
