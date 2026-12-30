package it.minimapnav

import java.util.BitSet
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

    /**
     * Che spazi sono stati riempiti l'ultima volta. Uno al limite cambia per pochi centimetri, e mentre si guida si aprirebbe e si chiuderebbe:
     * finché la differenza è poca resta come era.
     */
    class Memory internal constructor(private val x: Double, private val y: Double, private val reach: Double) {
        private val filled = HashSet<Long>()
        /** Quelli rimasti solo perché arrivano al bordo della griglia: quanto sono lunghi non si sapeva. */
        private val unknown = HashSet<Long>()
        private fun key(px: Double, py: Double) = (floor(px / MEMORY_M).toLong() shl 32) xor (floor(py / MEMORY_M).toLong() and 0xffffffffL)
        internal fun add(px: Double, py: Double, full: Boolean) { (if (full) filled else unknown).add(key(px, py)) }
        /** Quanto conta di più o di meno quello che serve allo spazio che passa di qui. */
        internal fun factor(px: Double, py: Double): Double {
            fun near(s: Set<Long>) = s.isNotEmpty() && (-1..1).any { i -> (-1..1).any { j -> key(px + i * MEMORY_M, py + j * MEMORY_M) in s } }
            return if (near(filled)) 1 + SAME else if (max(kotlin.math.abs(px - x), kotlin.math.abs(py - y)) > reach - EDGE_M || near(unknown)) 1.0 else 1 - SAME
        }
    }

    private val middleX = x
    private val middleY = y
    private val reachM = reach
    private val x0 = floor((x - reach) / cell).toInt()
    private val y0 = floor((y - reach) / cell).toInt()
    private val n = ceil(2 * reach / cell).toInt()
    private val grid = Grid.of(n * n).also { it.columns(n) }
    private val away = grid.away
    /** Come [away], ma dalle strade larghe come sono disegnate. */
    private val drawn = grid.drawn
    /** Come [away], ma dal ciglio che si vede davvero, anche quando la strada è disegnata più larga. */
    private val seen = grid.seen
    private val kind = grid.kind
    private val beside = grid.beside
    /** Le strade contano un po' più strette del vero, e il cerchio un po' più grande: se no uno spazio più sottile di una cella non si vedrebbe. */
    private val slack = cell / 2
    private val room = most + slack + cell * 2

    /** Il più grande dei "less" di [road]. */
    private var under = 0.0

    /**
     * Una strada dritta da a verso b, larga [half] per lato. Un'estremità [flatA] o [flatB] è tagliata dritta, se no è tonda. [less]: di quanto è
     * disegnata più stretta, o se è negativo più larga. Che spazi restano si decide con [half], ma dove due strade così si toccano, disegnate no: anche lì va riempito.
     */
    fun road(ax: Double, ay: Double, bx: Double, by: Double, half: Double, type: Int, flatA: Boolean = false, flatB: Boolean = false, less: Double = 0.0) {
        under = max(under, less)
        strip(ax, ay, bx, by, half - slack, flatA, flatB) { k, d -> near(k, d, type, less.toFloat()) }
    }

    private val kept = BitSet()

    /** Che tipi di strada sono ponti (vedi [forgetSpecks]). */
    var bridge: (Int) -> Boolean = { false }
    /** Se un punto è in mezzo a una rotonda, anche di stradine. */
    var round: (Double, Double) -> Boolean = { _, _ -> false }

    /** Lungo questa riga resta terreno, anche se è stretto: finché non c'è una strada sopra. */
    fun keep(ax: Double, ay: Double, bx: Double, by: Double) {
        val steps = max(1, ceil(hypot(bx - ax, by - ay) / cell * 2).toInt())
        for (i in 0..steps) {
            val x = floor((ax + (bx - ax) * i / steps) / cell).toInt() - x0
            val y = floor((ay + (by - ay) * i / steps) / cell).toInt() - y0
            if (x in 0 until n && y in 0 until n) kept.set(y * n + x)
        }
    }

    /** Dove segnare che spazi si riempiono in questa griglia. */
    fun memory() = Memory(middleX, middleY, reachM)

    private inline fun strip(ax: Double, ay: Double, bx: Double, by: Double, side: Double, flatA: Boolean, flatB: Boolean, put: (Int, Float) -> Unit) {
        val px = ax / cell - x0; val py = ay / cell - y0
        val dx = bx / cell - x0 - px; val dy = by / cell - y0 - py
        val far = (side + room) / cell
        val len2 = (dx * dx + dy * dy).let { if (it == 0.0) 1.0 else it }
        val len = sqrt(len2) * cell
        for (j in max(0.0, floor(min(py, py + dy) - far)).toInt()..min(n - 1.0, max(py, py + dy) + far).toInt()) {
            // Solo la striscia attorno alla strada su questa riga, non tutto il rettangolo che la contiene.
            val (from, to) = span(px, dx, py, dy, j + 0.5, far) ?: continue
            for (i in from..to) {
                val t = ((i + 0.5 - px) * dx + (j + 0.5 - py) * dy) / len2
                if (flatA && t < 0 || flatB && t > 1) continue
                val s = t.coerceIn(0.0, 1.0)
                val ex = i + 0.5 - px - dx * s; val ey = j + 0.5 - py - dy * s
                var d = sqrt(ex * ex + ey * ey) * cell - side
                // Dentro la strada, vicino a dove finisce tagliata dritta, il bordo più vicino è quello.
                if (flatA) d = max(d, -t * len)
                if (flatB) d = max(d, (t - 1) * len)
                put(j * n + i, d.toFloat())
            }
        }
    }

    /** Un pezzo di strada in più, di forma qualsiasi, con il contorno chiuso [ring]: ha il tipo della strada a cui sta attaccato. */
    fun area(ring: List<DoubleArray>) {
        // Prima quanto dista ogni cella dal contorno, poi il segno: dentro è negativo.
        val room = ceil(this.room / cell).toInt() + 2
        val left = (floor(ring.minOf { it[0] } / cell).toInt() - x0 - room).coerceIn(0, n - 1)
        val right = (ceil(ring.maxOf { it[0] } / cell).toInt() - x0 + room).coerceIn(0, n - 1)
        val low = (floor(ring.minOf { it[1] } / cell).toInt() - y0 - room).coerceIn(0, n - 1)
        val high = (ceil(ring.maxOf { it[1] } / cell).toInt() - y0 + room).coerceIn(0, n - 1)
        val wide = right - left + 1
        val own = grid.own(wide * (high - low + 1))
        fun put(k: Int, d: Float) { val i = (k / n - low) * wide + xs(k) - left; if (d < own[i]) own[i] = d }
        fun at(k: Int) = own[(k / n - low) * wide + xs(k) - left]
        ring.zipWithNext { a, b -> strip(a[0], a[1], b[0], b[1], 0.0, false, false, ::put) }
        for (j in max(0.0, floor(ring.minOf { it[1] } / cell - y0)).toInt()..min(n - 1.0, ring.maxOf { it[1] } / cell - y0).toInt()) {
            val y = (j + 0.5 + y0) * cell
            val cuts = ring.zipWithNext().filter { (a, b) -> a[1] > y != b[1] > y }.map { (a, b) -> (a[0] + (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1])) / cell - x0 }.sorted()
            for (c in 0 until cuts.size - 1 step 2) for (i in max(0.0, ceil(cuts[c] - 0.5)).toInt()..min(n - 1.0, floor(cuts[c + 1] - 0.5)).toInt()) {
                val k = j * n + i
                put(k, -min(at(k), (cell * 4).toFloat()))
            }
        }
        for (i in 0 until wide * (high - low + 1)) if (own[i] != Float.MAX_VALUE) near((low + i / wide) * n + left + i % wide, own[i] + slack.toFloat(), -1, 0f)
    }

    /** Come quello di kotlin.math, che però è molto più lento e serve per numeri enormi. */
    private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)

    private fun near(k: Int, d: Float, type: Int, less: Float) {
        if (d + less < seen[k]) seen[k] = d + less
        if (d + max(0f, less) < drawn[k]) drawn[k] = d + max(0f, less)
        if (d >= away[k]) return
        if (away[k] == Float.MAX_VALUE) beside.set(k)
        away[k] = d
        if (type >= 0) kind[k] = type.toByte()
    }

    /** Le celle vicine a una strada, in ordine. Le altre sono terreno aperto, e sono la maggior parte: non si guardano mai. */
    private inline fun each(put: (Int) -> Unit) { var k = beside.nextSetBit(0); while (k >= 0) { put(k); k = beside.nextSetBit(k + 1) } }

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
    private fun distances(radius: Double, needed: (Double, Int) -> Double, before: Memory?, now: Memory?, sliver: ((Double, Int) -> Boolean)?) {
        val seed = grid.seed
        val core = (radius + slack).toFloat()
        val deep = (-cell * 2 - under).toFloat()
        forgetSpecks()
        each { k -> seed[k] = if (away[k] >= core) k else NONE }
        forgetNarrow(needed, before, now)
        if (sliver != null) forgetCovered(needed, sliver, before, now)
        var saved = kept.nextSetBit(0)
        while (saved >= 0) { if (away[saved] > 0) seed[saved] = saved; saved = kept.nextSetBit(saved + 1) }
        // Quanto dista la cella dal suo seme migliore, tenuto da parte: si confronta otto volte per cella.
        val far = grid.over
        each { k -> far[k] = if (seed[k] == k) 0f else Float.MAX_VALUE }
        val xs = grid.xs
        val side = cell.toFloat()
        fun look(k: Int, x: Int, y: Int, j: Int) {
            // Una cella di terreno aperto è il seme di se stessa.
            val s = if (away[j] == Float.MAX_VALUE) j else seed[j]
            if (s == NONE) return
            val dx = (x - xs[s]).toFloat(); val dy = (y - (s - xs[s]) / n).toFloat()
            // Quanto terreno c'è oltre il seme lo dicono i semi accanto, e ne basta una cella. Lungo una riga da tenere, invece, i semi accanto possono non
            // esserci: lì conta tutto, fino alle strade. Se no ne resterebbe una striscia, più stretta del vero e con i lati a gradini come la riga.
            val d = sqrt(dx * dx + dy * dy) * side - (away[s] - core).let { if (it <= side || kept.get(s)) it else side }
            if (d < far[k]) { far[k] = d; seed[k] = s }
        }
        for (y in 0 until n) {
            val from = y * n
            var k = beside.nextSetBit(from)
            while (k in from until from + n) {
                if (seed[k] != k && away[k] >= deep) {
                    val x = k - from
                    if (x > 0) look(k, x, y, k - 1)
                    if (y > 0) { look(k, x, y, k - n); if (x > 0) look(k, x, y, k - n - 1); if (x < n - 1) look(k, x, y, k - n + 1) }
                }
                k = beside.nextSetBit(k + 1)
            }
            k = beside.previousSetBit(from + n - 2)
            while (k >= from) { if (seed[k] != k && away[k] >= deep) look(k, k - from, y, k + 1); k = beside.previousSetBit(k - 1) }
        }
        for (y in n - 1 downTo 0) {
            val from = y * n
            var k = beside.previousSetBit(from + n - 1)
            while (k >= from) {
                if (seed[k] != k && away[k] >= deep) {
                    val x = k - from
                    if (x < n - 1) look(k, x, y, k + 1)
                    if (y < n - 1) { look(k, x, y, k + n); if (x > 0) look(k, x, y, k + n - 1); if (x < n - 1) look(k, x, y, k + n + 1) }
                }
                k = beside.previousSetBit(k - 1)
            }
            k = beside.nextSetBit(from + 1)
            while (k in from until from + n) { if (seed[k] != k && away[k] >= deep) look(k, k - from, y, k - 1); k = beside.nextSetBit(k + 1) }
        }
        val over = grid.over
        each { k -> over[k] = if (seed[k] == NONE) core * 4 else far[k] - core }
    }

    /** Di quanto la cella [k] è oltre il terreno che resta. Se la strada accanto è disegnata più stretta, quel terreno arriva più in là. */
    private fun over(k: Int) = if (away[k] == Float.MAX_VALUE) grid.over[k] else grid.over[k] - (drawn[k] - away[k])

    /** Se la cella [k] non è da riempire. Lungo il ciglio di una strada la distanza è incerta di mezza cella. */
    private fun stays(k: Int) = over(k) <= if (away[k] > 0) 0f else (cell / 2).toFloat()

    /**
     * Uno spazio resta terreno tutto intero se da qualche parte è abbastanza largo, se no si riempie tutto: decidere punto per punto lascerebbe
     * qua e là pezzetti scuri. [needed] dice che raggio ci deve stare nel punto più largo, da quanti metri è lungo e da che strade ha attorno (come
     * in [Gap.kinds]): più è lungo, meno ne serve, e più tipi di strada incontra, meno ne serve. [before] e [now]: cosa si è deciso
     * l'ultima volta, e dove si segna quello che si decide adesso.
     */
    private fun forgetNarrow(needed: (Double, Int) -> Double, before: Memory?, now: Memory?) {
        val seed = grid.seed
        val state = grid.state
        // Da un giro all'altro restano i segni di quello prima.
        state.fill(NEW, 0, n * n)
        each { start ->
            if (seed[start] == NONE || state[start] != NEW) return@each
            var size = 1
            put(0, start)
            state[start] = KEPT
            var left = n; var right = 0; var low = n; var high = 0
            var widest = 0f
            var where = start
            var known = -1
            var same = 1.0
            var kinds = 0
            var next = 0
            var edge = false
            // Appena si vede che resta ci si ferma: il resto del terreno lo riconosce perché tocca una cella già segnata.
            var stays = false
            while (next < size && !stays) {
                val k = grid.stack[next++]
                val x = xs(k); val y = k / n
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                if (away[k] > widest) { widest = away[k]; where = k }
                kinds = kinds or (1 shl kind[k].toInt())
                // Se arriva al bordo della griglia non si sa quanto va avanti.
                edge = left == 0 || low == 0 || right == n - 1 || high == n - 1
                val need = needed(if (edge) Double.MAX_VALUE else max(right - left, high - low) * cell, kinds)
                if (before != null && known != where && widest >= need * (1 - SAME) + slack && widest < need * (1 + SAME) + slack) {
                    known = where
                    same = before.factor((xs(where) + x0 + 0.5) * cell, (where / n + y0 + 0.5) * cell)
                }
                if (widest >= need * (if (known == where) same else 1.0) + slack) stays = true
                for (side in 0..3) {
                    val j = when (side) {
                        0 -> if (x > 0) k - 1 else continue
                        1 -> if (x < n - 1) k + 1 else continue
                        2 -> if (y > 0) k - n else continue
                        else -> if (y < n - 1) k + n else continue
                    }
                    // Lontano da ogni strada: è terreno aperto.
                    if (away[j] == Float.MAX_VALUE) { stays = true; continue }
                    if (seed[j] == NONE || state[j] == KEPT) continue
                    if (state[j] == LEFT) { stays = true; continue }
                    state[j] = KEPT
                    put(size++, j)
                }
            }
            if (now != null && (!stays || edge)) for (i in 0 until size) now.add((xs(grid.stack[i]) + x0 + 0.5) * cell, (grid.stack[i] / n + y0 + 0.5) * cell, !stays)
            for (i in 0 until size) if (stays) state[grid.stack[i]] = LEFT else seed[grid.stack[i]] = NONE
        }
        state.fill(NEW, 0, n * n)
    }

    /**
     * Anche in mezzo a due carreggiate divise, uno spazio che altre strade coprono quasi tutto non le divide più: ne resta un quadratino scuro
     * nell'asfalto, come tra i due sensi di un ponte corto, con una via per parte che gli passa sopra. Solo tra due ponti: a terra uno spazio così è
     * un'isola vera, come quella a triangolo dove si entra in una rotonda, e resta. Resta anche quella in mezzo a una rotonda, [round], che può essere lei stessa su un ponte.
     */
    private fun forgetSpecks() {
        val most = (KEPT_SPECK_M / cell).toInt()
        val met = BitSet()
        val large = BitSet()
        val found = ArrayList<Int>()
        var start = kept.nextSetBit(0)
        while (start >= 0) {
            if (!met.get(start) && away[start] > 0) {
                found.clear()
                found.add(start)
                met.set(start)
                var left = n; var right = -1; var low = n; var high = -1
                var next = 0
                var big = false
                while (next < found.size && !big) {
                    val k = found[next++]
                    val x = xs(k); val y = k / n
                    left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                    if (max(right - left, high - low) >= most || x == 0 || y == 0 || x == n - 1 || y == n - 1) { big = true; break }
                    for (dy in -1..1) for (dx in -1..1) {
                        val j = k + dy * n + dx
                        if (large.get(j) || away[j] == Float.MAX_VALUE) big = true
                        else if (away[j] > 0 && !met.get(j)) { met.set(j); found.add(j) }
                    }
                }
                val fill = !big && found.count { bridge(kind[it].toInt()) } * 2 > found.size && found.none { round((xs(it) + x0 + 0.5) * cell, (it / n + y0 + 0.5) * cell) }
                for (k in found) if (big) large.set(k) else if (fill) kept.clear(k)
            }
            start = kept.nextSetBit(start + 1)
        }
    }

    /**
     * Che spazi restano si decide con le strade larghe come da vicino. Da lontano sono disegnate più larghe, e di uno
     * spazio chiuso tutto attorno può restare solo una scheggia in mezzo all'asfalto: vale la stessa regola, con quello che se ne vede. Uno così
     * lungo che divide due strade invece resta, anche se è diventato una riga: [sliver] dice fino a che lunghezza è una scheggia.
     */
    private fun forgetCovered(needed: (Double, Int) -> Double, sliver: (Double, Int) -> Boolean, before: Memory?, now: Memory?) {
        val seed = grid.seed
        val state = grid.state
        each { start ->
            if (seed[start] != start || state[start] != NEW) return@each
            var size = 1
            put(0, start)
            state[start] = KEPT
            var widest = 0.0
            var where = start
            var next = 0
            var stays = false
            while (next < size) {
                val k = grid.stack[next++]
                val x = xs(k); val y = k / n
                if (kept.get(k)) stays = true
                if (x == 0 || y == 0 || x == n - 1 || y == n - 1) { stays = true; continue }
                if (seen[k] > widest) { widest = seen[k].toDouble(); where = k }
                for (dy in -1..1) for (dx in -1..1) {
                    val j = k + dy * n + dx
                    if (away[j] == Float.MAX_VALUE) { stays = true; continue }
                    if (seed[j] != j || state[j] != NEW) continue
                    state[j] = KEPT
                    put(size++, j)
                }
            }
            if (stays || widest <= 0) return@each
            // Quanto se ne vede si guarda fino in fondo alle punte, dove il cerchio non arriva.
            var kinds = 0
            var left = n; var right = -1; var low = n; var high = -1
            val met = BitSet()
            met.set(where)
            put(size, where)
            next = size
            var end = size + 1
            while (next < end) {
                val k = grid.stack[next++]
                val x = xs(k); val y = k / n
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                kinds = kinds or (1 shl kind[k].toInt())
                for (dy in -1..1) for (dx in -1..1) {
                    if (x + dx !in 0 until n || y + dy !in 0 until n) continue
                    val j = k + dy * n + dx
                    if (met.get(j) || away[j] == Float.MAX_VALUE || seen[j] <= 0) continue
                    met.set(j)
                    put(end++, j)
                }
            }
            val length = hypot((right - left).toDouble(), (high - low).toDouble()) * cell
            if (!sliver(length, kinds)) return@each
            val same = before?.factor((xs(where) + x0 + 0.5) * cell, (where / n + y0 + 0.5) * cell) ?: 1.0
            if (widest >= needed(length, kinds) * same + slack) return@each
            for (i in 0 until size) {
                val k = grid.stack[i]
                now?.add((xs(k) + x0 + 0.5) * cell, (k / n + y0 + 0.5) * cell, true)
                seed[k] = NONE
            }
        }
        state.fill(NEW, 0, n * n)
    }

    private fun xs(k: Int) = grid.xs[k].toInt()
    private fun put(i: Int, k: Int) { if (i == grid.stack.size) grid.stack = grid.stack.copyOf(i * 2); grid.stack[i] = k }

    /**
     * Gli spazi dove non ci sta un cerchio di raggio [radius], e quelli che per intero sono troppo stretti: [needed] dice quanto deve essere largo il
     * punto più largo di uno spazio lungo così. [spare] dice quali lasciare come sono, dal loro centro: quello di una rotonda non si riempie mai. [before]: vedi [Memory].
     * [sliver]: per guardare anche che cosa resta degli spazi con le strade larghe come sono disegnate (vedi [forgetCovered]).
     */
    fun gaps(radius: Double, needed: (Double, Int) -> Double, before: Memory? = null, now: Memory? = null, sliver: ((Double, Int) -> Boolean)? = null, spare: (Double, Double) -> Boolean): List<Gap> {
        distances(radius, needed, before, now, sliver)
        val least = max(radius * CORNER, cell * LEAST_CELLS)
        val over = grid.over
        val state = grid.state
        state.fill(NEW, 0, n * n)
        val lap = cell + under
        val out = ArrayList<Gap>()
        each { start ->
            if (state[start] != NEW || drawn[start] <= 0 || stays(start)) return@each
            var size = 1
            put(0, start)
            state[start] = KEPT
            val around = IntArray(32)
            var open = false
            var left = n; var right = 0; var low = n; var high = 0
            var sx = 0.0; var sy = 0.0
            var deepest = 0f
            var next = 0
            while (next < size) {
                val k = grid.stack[next++]
                val x = k % n; val y = k / n
                sx += x; sy += y
                deepest = max(deepest, over(k))
                around[kind[k].toInt()]++
                left = min(left, x); right = max(right, x); low = min(low, y); high = max(high, y)
                for (side in 0..3) {
                    val j = when (side) {
                        0 -> if (x > 0) k - 1 else continue
                        1 -> if (x < n - 1) k + 1 else continue
                        2 -> if (y > 0) k - n else continue
                        else -> if (y < n - 1) k + n else continue
                    }
                    // Conta anche la strada dall'altra parte, se lo spazio è così stretto che ogni cella è più vicina a una sola delle due.
                    if (drawn[j] <= 0) { around[kind[j].toInt()]++; continue }
                    if (state[j] != NEW) continue
                    if (stays(j)) { open = true; continue }
                    state[j] = KEPT
                    put(size++, j)
                }
            }
            // Lo spigolo tra due strade che si incrociano resta uno spigolo: si riempiono solo quelli stretti, a punta.
            val length = hypot((right - left + 1).toDouble(), (high - low + 1).toDouble()) * cell
            val keep = if (open) length > least && deepest > cell * DEEP
                else !spare((sx / size + x0 + 0.5) * cell, (sy / size + y0 + 0.5) * cell)
            if (!keep) { for (i in 0 until size) state[grid.stack[i]] = LEFT; return@each }
            var kinds = 0
            for (t in around.indices) if (around[t] > around.sum() * BARELY) kinds = kinds or (1 shl t)
            outlines(left, right, low, high, lap, open) { a, b -> out.add(Gap(a, b, kinds, length, open)) }
            for (i in 0 until size) state[grid.stack[i]] = DONE
        }
        return out
    }

    /** Il contorno dello spazio appena trovato, che va un po' sotto le strade attorno. Sul terreno che resta esce solo se è [open], dove finisce. */
    private fun outlines(left: Int, right: Int, low: Int, high: Int, lap: Double, open: Boolean, put: (List<DoubleArray>, List<List<DoubleArray>>) -> Unit) {
        // Può uscire dalla griglia: se no il contorno di uno spazio che arriva fino in fondo resterebbe aperto.
        val more = ceil(lap / cell).toInt() + 1
        val a = left - more - 1; val b = right + more + 1; val c = low - more - 1; val d = high + more + 1
        val w = b - a + 1; val h = d - c + 1
        val level = FloatArray(w * h) { -0.1f }
        val reached = if (open) reached(left, right, low, high, more) else emptySet()
        for (y in low..high) for (x in left..right) if (grid.state[y * n + x] == KEPT)
            for (v in max(0, y - more)..min(n - 1, y + more)) for (u in max(0, x - more)..min(n - 1, x + more)) {
                val k = v * n + u
                if (level[(v - c) * w + u - a] != -0.1f) continue
                val full = min(over(k) + slack, away[k] - slack + lap).toFloat()
                // Sul terreno che non è suo, come quello dall'altra parte di una stradina, si ferma al ciglio della strada: con la distanza
                // vera, se no il ciglio verrebbe a dentini.
                level[(v - c) * w + u - a] = if (grid.state[k] == KEPT || k in reached) full else min(full, -drawn[k])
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

    /** Le celle fuori dalle strade che si raggiungono dallo spazio appena trovato in [steps] passi, senza attraversarne una. */
    private fun reached(left: Int, right: Int, low: Int, high: Int, steps: Int): Set<Int> {
        val out = HashSet<Int>()
        var edge = ArrayList<Int>()
        for (y in low..high) for (x in left..right) if (grid.state[y * n + x] == KEPT) edge.add(y * n + x)
        repeat(steps) {
            val next = ArrayList<Int>()
            for (k in edge) for (v in max(0, k / n - 1)..min(n - 1, k / n + 1)) for (u in max(0, k % n - 1)..min(n - 1, k % n + 1)) {
                val j = v * n + u
                if (grid.state[j] != KEPT && drawn[j] > 0 && out.add(j)) next.add(j)
            }
            edge = next
        }
        return out
    }

    /** Senza i punti in linea con quelli accanto, chiuso. */
    private fun thinned(ring: List<DoubleArray>): List<DoubleArray> {
        val out = arrayListOf(ring[0])
        for (i in 1 until ring.size - 1) {
            val a = out.last(); val p = ring[i]; val b = ring[i + 1]
            val len = hypot(b[0] - a[0], b[1] - a[1])
            if (len > MAX_SIDE_M || len == 0.0 || kotlin.math.abs((p[0] - a[0]) * (b[1] - a[1]) - (p[1] - a[1]) * (b[0] - a[0])) / len > THIN_M) out.add(p)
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

    /** I vettori della griglia: con tre milioni di celle sono 60 MB, quindi si riusano da un calcolo all'altro e ce n'è una sola per volta. */
    private class Grid(size: Int) {
        val away = FloatArray(size)
        val drawn = FloatArray(size)
        val seen = FloatArray(size)
        val over = FloatArray(size)
        /** Le distanze da una forma sola, mentre la si mette: solo il rettangolo che la contiene. */
        private var own = FloatArray(0)
        fun own(size: Int): FloatArray { if (own.size < size) own = FloatArray(size); own.fill(Float.MAX_VALUE, 0, size); return own }
        val kind = ByteArray(size)
        val state = ByteArray(size)
        val seed = IntArray(size)
        /** In che colonna sta ogni cella, per non fare la divisione ogni volta. */
        val xs = ShortArray(size)
        private var width = 0
        fun columns(n: Int) { if (width != n) { width = n; for (y in 0 until n) for (x in 0 until n) xs[y * n + x] = x.toShort() } }
        /** Le celle dello spazio che si sta guardando: cresce quando serve. */
        var stack = IntArray(1 shl 16)
        val beside = BitSet(size)

        companion object {
            private val last = ThreadLocal<Grid>()
            fun forget() = last.remove()
            fun of(size: Int): Grid {
                var g = last.get()
                if (g == null || g.away.size < size) {
                    // Via quella vecchia prima di fare la nuova: insieme non ci stanno nella memoria che Android dà a un'app.
                    last.remove()
                    g = null
                    g = Grid(size).also { last.set(it) }
                }
                g.away.fill(Float.MAX_VALUE, 0, size)
                g.drawn.fill(Float.MAX_VALUE, 0, size)
                g.seen.fill(Float.MAX_VALUE, 0, size)
                g.kind.fill(0, 0, size)
                g.state.fill(NEW, 0, size)
                g.over.fill(-1f, 0, size)
                g.beside.clear()
                return g
            }
        }
    }

    companion object {
        /** Lascia libera la memoria della griglia di questo thread. */
        fun forget() = Grid.forget()

        /** Più corto di così, uno spazio non resta mai. */
        const val SPECK_M = 8.0
        /** Tra i due sensi di un ponte: sotto questa lunghezza, da ogni lato, di quello che le divide si vede solo un quadratino. */
        private const val KEPT_SPECK_M = 7.0
        private const val NONE = -1
        /** Cosa si sa di una cella: niente, fa parte dello spazio che si sta guardando, già riempita, da lasciare. */
        private const val NEW: Byte = 0
        private const val KEPT: Byte = 1
        private const val DONE: Byte = 2
        private const val LEFT: Byte = 3
        /** Quanto è lungo, in raggi, il pezzetto che il cerchio lascia fuori in un angolo retto: 1,4. */
        private const val CORNER = 1.7
        /** Lungo il ciglio delle strade la griglia fa dentini e strisce sottili meno di una cella: non sono spazi. */
        private const val LEAST_CELLS = 12.0
        private const val DEEP = 0.5
        /** Sotto questa parte del suo contorno, una strada tocca appena lo spazio. */
        private const val BARELY = 0.1
        private const val THIN_M = 0.04
        /** Quanto può essere più largo o più stretto del limite uno spazio che resta come era. */
        private const val SAME = 0.2
        private const val MEMORY_M = 1.0
        private const val EDGE_M = 20.0
        private const val MAX_SIDE_M = 12.0
    }
}
