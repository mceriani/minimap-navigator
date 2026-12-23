package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.Location
import org.locationtech.jts.index.strtree.STRtree

/**
 * Un pezzo della linea del viaggio come si disegna nella vista inclinata, da [fromM] a [toM] metri del percorso: morbida, nella metà di destra
 * delle strade a doppio senso, dritta dove la strada è quasi dritta. Un punto a metro circa.
 */
class TiltPiece(val fromM: Double, val toM: Double, private val meters: DoubleArray, private val points: List<LL>, private val offsets: DoubleArray) {
    private fun index(m: Double): Pair<Int, Double> {
        var a = 0
        var b = meters.size - 1
        while (b - a > 1) { val c = (a + b) / 2; if (meters[c] <= m) a = c else b = c }
        val seg = meters[b] - meters[a]
        return a to if (seg <= 0) 0.0 else ((m - meters[a]) / seg).coerceIn(0.0, 1.0)
    }

    fun at(m: Double): LL {
        val (i, t) = index(m)
        val p = points[i]
        val q = points[min(i + 1, points.size - 1)]
        return LL(p.lat + (q.lat - p.lat) * t, p.lon + (q.lon - p.lon) * t)
    }

    /** Di quanti metri la linea è a destra del centro strada. */
    fun offset(m: Double): Double = index(m).let { (i, t) -> offsets[i] + (offsets[min(i + 1, offsets.size - 1)] - offsets[i]) * t }

    /** I punti tra [from] e [to], estremi compresi. */
    fun between(from: Double, to: Double): List<LL> {
        if (to <= from) return emptyList()
        val a = index(from).first + 1
        val b = index(to).first
        return listOf(at(from)) + (if (b >= a) points.subList(a, b + 1).filterIndexed { i, _ -> meters[a + i] > from && meters[a + i] < to } else emptyList()) + at(to)
    }
}

/** Fa i pezzi di linea ([TiltPiece]). È la stessa ricetta della prova I8 approvata. */
class TiltLineMaker private constructor(private val plane: FlatPlane, private val path: List<Coordinate>, private val startM: Double, blocks: List<Blocks>,
                                        private val realStart: Boolean, private val realEnd: Boolean) {
    private val lengthM = FlatShapes.length(path)

    // --- Cosa c'è attorno: isolati e strade ---

    private class Edge(val a: Coordinate, val b: Coordinate)
    private val edges = STRtree()
    private val inside: List<Pair<Envelope, IndexedPointInAreaLocator>>
    private val roads: List<Near>

    private class Near(val road: BlockRoad, points: List<Coordinate>) {
        val track = FlatShapes.Track(points)
        val box = Envelope().also { e -> points.forEach(e::expandToInclude) }.apply { expandBy(UNDER_M) }
    }

    init {
        val here = STRtree()
        for (i in 1 until path.size) here.insert(Envelope(path[i - 1], path[i]).apply { expandBy(25.0) }, i)
        val close = ArrayList<Geometry>()
        for (b in blocks) {
            val move = b.plane.to(plane)
            for (q in b.blocks) {
                val g = move.transform(q)
                if (here.query(g.envelopeInternal).isEmpty()) continue
                close.add(g)
                for (r in listOf(g as org.locationtech.jts.geom.Polygon).flatMap { p -> listOf(p.exteriorRing) + (0 until p.numInteriorRing).map { p.getInteriorRingN(it) } }) {
                    val c = r.coordinates
                    for (i in 1 until c.size) Envelope(c[i - 1], c[i]).let { e -> if (here.query(e).isNotEmpty()) edges.insert(e, Edge(c[i - 1], c[i])) }
                }
            }
        }
        inside = close.map { it.envelopeInternal to IndexedPointInAreaLocator(it) }
        roads = blocks.flatMap { b -> val move = b.plane.to(plane); b.roads.map { r -> Near(r, r.points.map { move.transform(it, Coordinate()) }) } }
            .filter { here.query(it.box).isNotEmpty() }
    }

    /** Quanto dista un punto dall'isolato più vicino, fino a [FAR_M]; 0 se ci sta sopra. */
    private fun room(x: Double, y: Double): Double {
        val p = Coordinate(x, y)
        if (inside.any { it.first.contains(p) && it.second.locate(p) != Location.EXTERIOR }) return 0.0
        var best = FAR_M
        for (e in edges.query(Envelope(p).apply { expandBy(FAR_M) })) {
            e as Edge
            val dx = e.b.x - e.a.x
            val dy = e.b.y - e.a.y
            val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (((x - e.a.x) * dx + (y - e.a.y) * dy) / l2).coerceIn(0.0, 1.0)
            best = min(best, hypot(x - e.a.x - dx * t, y - e.a.y - dy * t))
        }
        return best
    }

    // --- Attrezzi per le serie di numeri lungo la linea, un valore a metro ---

    private fun bell(sigma: Double, reach: Int) = DoubleArray(2 * reach + 1) { exp(-.5 * ((it - reach) / sigma) * ((it - reach) / sigma)) }.let { w -> val s = w.sum(); DoubleArray(w.size) { w[it] / s } }
    private fun flat(n: Int) = DoubleArray(n) { 1.0 / n }
    private fun spread(v: DoubleArray, w: DoubleArray): DoubleArray {
        val k = w.size / 2
        return DoubleArray(v.size) { i -> var s = 0.0; for (j in w.indices) s += v[(i + j - k).coerceIn(0, v.size - 1)] * w[j]; s }
    }
    private fun highest(v: DoubleArray, reach: Int) = DoubleArray(v.size) { i -> var m = v[i]; for (j in max(0, i - reach)..min(v.size - 1, i + reach)) m = max(m, v[j]); m }
    private fun lowest(v: DoubleArray, reach: Int) = DoubleArray(v.size) { i -> var m = v[i]; for (j in max(0, i - reach)..min(v.size - 1, i + reach)) m = min(m, v[j]); m }
    private fun turn(a: Double, b: Double): Double { val d = a - b + PI; return abs(d - floor(d / (2 * PI)) * 2 * PI - PI) }

    /** Una linea con un punto a metro. */
    private inner class Row(val x: DoubleArray, val y: DoubleArray) {
        val n = x.size
        constructor(l: List<Coordinate>) : this(DoubleArray(l.size) { l[it].x }, DoubleArray(l.size) { l[it].y })

        fun dir(i: Int, j: Int): Double { val a = i.coerceIn(0, n - 1); val b = j.coerceIn(0, n - 1); return atan2(y[b] - y[a], x[b] - x[a]) }
        fun along(): DoubleArray { val d = DoubleArray(n); for (i in 1 until n) d[i] = d[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]); return d }
        fun room() = DoubleArray(n) { room(x[it], y[it]) }
        /** Verso destra, in ogni punto. */
        fun right(): Row {
            val rx = DoubleArray(n)
            val ry = DoubleArray(n)
            for (i in 0 until n) {
                val a = max(0, i - 1)
                val b = min(n - 1, i + 1)
                val l = hypot(x[b] - x[a], y[b] - y[a]) + 1e-9
                rx[i] = (y[b] - y[a]) / l
                ry[i] = -(x[b] - x[a]) / l
            }
            return Row(rx, ry)
        }
        /** Quanto si gira a destra in 18 metri attorno a ogni punto, in radianti. */
        fun rightTurn(): DoubleArray {
            val r = right()
            val a = DoubleArray(n) { atan2(r.x[it], -r.y[it]) }
            for (i in 1 until n) { var d = a[i] - a[i - 1]; while (d > PI) d -= 2 * PI; while (d < -PI) d += 2 * PI; a[i] = a[i - 1] + d }
            return DoubleArray(n) { a[max(0, it - 9)] - a[min(n - 1, it + 9)] }
        }
    }

    // --- La ricetta ---

    private fun make(fromM: Double, toM: Double): TiltPiece {
        val soft = Row(FlatShapes.smooth(path, 5.5))
        val n = soft.n
        val wide = Row(FlatShapes.smooth(path, 17.0)).let { g ->
            // Senza questa correzione nelle curve larghe la linea taglierebbe verso l'interno.
            val w = bell(17.0, 51)
            fun fix(v: DoubleArray): DoubleArray {
                fun e(i: Int) = when { i < 0 -> 2 * v[0] - v[min(-i, n - 1)]; i >= n -> 2 * v[n - 1] - v[max(0, 2 * n - 2 - i)]; else -> v[i] }
                return DoubleArray(n) { i -> var s = 0.0; for (j in w.indices) s += e(i + j - 51) * w[j]; 2 * v[i] - s }
            }
            Row(fix(g.x), fix(g.y))
        }
        // Dove la strada è quasi dritta la linea si raddrizza di più (niente zig-zag tra una carreggiata e l'altra); nelle svolte no.
        val calm = spread(DoubleArray(n) { i ->
            var worst = 0.0
            for (k in -24..24 step 8) worst = max(worst, turn(soft.dir(i + k, i + k + 8), soft.dir(i + k - 8, i + k)))
            ((Math.toRadians(34.0) - worst) / Math.toRadians(14.0)).coerceIn(0.0, 1.0)
        }, flat(25))
        var base = Row(DoubleArray(n) { soft.x[it] * (1 - calm[it]) + wide.x[it] * calm[it] }, DoubleArray(n) { soft.y[it] * (1 - calm[it]) + wide.y[it] * calm[it] })
        // Piazze e incroci: dove prima e dopo si va nella stessa direzione ma l'asse scarta di qualche metro la linea va diritta, al massimo a 3,4 m dall'asse.
        val free = base.room()
        var slack = spread(DoubleArray(n) { i ->
            var bend = turn(base.dir(i - 90, i - 45), base.dir(i + 45, i + 90))
            for (k in -70..70 step 14) bend = max(bend, .8 * turn(base.dir(i + k, i + k + 14), base.dir(i - 80, i + 80)))
            min(3.4 * ((Math.toRadians(20.0) - bend) / Math.toRadians(7.0)).coerceIn(0.0, 1.0), (free[i] - 4.2).coerceIn(0.0, 9.0))
        }, flat(41))
        if (realStart) { base.x[0] = path.first().x; base.y[0] = path.first().y }
        if (realEnd) { base.x[n - 1] = path.last().x; base.y[n - 1] = path.last().y }
        // Il punto i viene dal metro i del percorso vero: così due pezzi vicini danno lo stesso punto allo stesso metro.
        var at = DoubleArray(n) { it * lengthM / (n - 1) }

        var side = lanes(base, at)
        val right = base.right()
        side = spread(side, bell(14.0, 42))
        // Nelle svolte strette a destra si stringe un po' meno, come fa un'auto vera: sennò la linea farebbe uno spigolo.
        val tight = highest(base.rightTurn(), 3)
        for (i in 0 until n) side[i] *= 1 - .1 * ((tight[i] - Math.toRadians(35.0)) / Math.toRadians(35.0)).coerceIn(0.0, 1.0)
        // Mai a meno di 3,9 m da un isolato.
        repeat(3) { for (i in 0 until n) if (side[i] > 0) side[i] = max(0.0, side[i] - max(0.0, 3.9 - room(base.x[i] + right.x[i] * side[i], base.y[i] + right.y[i] * side[i]))) }
        val least = lowest(side, 5)
        for (i in 0 until n) side[i] = if (side[i] > 0) least[i] else 0.0
        val gentle = bell(8.0, 27)
        val mx = spread(DoubleArray(n) { right.x[it] * side[it] }, gentle)
        val my = spread(DoubleArray(n) { right.y[it] * side[it] }, gentle)
        side = spread(side, gentle)
        base = Row(DoubleArray(n) { base.x[it] + mx[it] }, DoubleArray(n) { base.y[it] + my[it] })

        // Di nuovo un punto a metro.
        val step = base.along()
        val k = step.last().toInt() + 1
        val to = DoubleArray(k) { step.last() * it / max(1, k - 1) }
        fun again(v: DoubleArray): DoubleArray { var j = 1; return DoubleArray(k) { i -> while (j < n - 1 && step[j] < to[i]) j++; val seg = step[j] - step[j - 1]; val t = if (seg <= 0) 0.0 else ((to[i] - step[j - 1]) / seg).coerceIn(0.0, 1.0); v[j - 1] + (v[j] - v[j - 1]) * t } }
        side = again(side); slack = again(slack); at = again(at)
        base = Row(again(base.x), again(base.y))
        val near = base.room()
        slack = DoubleArray(k) { max(slack[it], min(1.6, near[it] - 3.6).coerceIn(.35, 1.6)) }
        slack = spread(lowest(slack, 6), flat(13))
        slack = DoubleArray(k) { min(slack[it], (near[it] - 3.2).coerceIn(.3, 9.0)) }
        // Nelle svolte strette a destra la molla è più morbida: sennò la linea si sposta prima verso il centro e poi gira.
        val bends = highest(base.rightTurn(), 16)
        val stiff = spread(DoubleArray(k) { 11 - 4 * ((bends[it] - Math.toRadians(35.0)) / Math.toRadians(30.0)).coerceIn(0.0, 1.0) }, flat(21))
        var line = spring(base, slack, stiff)
        // Se dopo la molla la linea sfiora un isolato che sporge, solo lì si riavvicina piano al centro strada.
        for (turn in 0 until 4) {
            val r = line.right()
            val close = line.room()
            val short = DoubleArray(k) { if (side[it] > .5) max(0.0, 2.75 - min(close[it], close[min(k - 1, it + 1)])) else 0.0 }
            if (short.max() < .02) break
            val push = spread(highest(short, 10), bell(8.0, 24))
            line = Row(DoubleArray(k) { line.x[it] - r.x[it] * push[it] * 1.1 }, DoubleArray(k) { line.y[it] - r.y[it] * push[it] * 1.1 })
        }
        return TiltPiece(fromM, toM, DoubleArray(k) { startM + at[it] }, List(k) { plane.toLL(line.x[it], line.y[it]) }, side)
    }

    /**
     * La linea è una molla: segue l'asse [base] ma paga ogni cambio brusco di curvatura. Dove si allontana più di [slack] la molla tira di più, e la
     * forza cambia piano lungo la strada: con un limite secco nascerebbero spigoli.
     */
    private fun spring(base: Row, slack: DoubleArray, stiff: DoubleArray): Row {
        val n = base.n
        if (n < 8) return base
        // La matrice ha solo la diagonale e tre fasce per lato: [i][d] è il termine tra i e i-d.
        val k = Array(n) { DoubleArray(4) }
        val c = doubleArrayOf(-1.0, 3.0, -3.0, 1.0)
        for (r in 0 until n - 3) { val e = stiff[r + 1].let { it * it * it * it * it * it }; for (a in 0..3) for (b in 0..a) k[r + a][a - b] += e * c[a] * c[b] }
        var pull = DoubleArray(n)
        var out = base
        for (turn in 0 until 14) {
            val w = DoubleArray(n) { if (it == 0 || it == n - 1) 1e7 else exp(pull[it]) }
            // Cholesky a fasce, poi due sostituzioni.
            val l = Array(n) { DoubleArray(4) }
            for (i in 0 until n) for (d in min(3, i) downTo 0) {
                val j = i - d
                var s = k[i][d] + if (d == 0) w[i] else 0.0
                for (m in max(0, i - 3) until j) if (j - m <= 3) s -= l[i][i - m] * l[j][j - m]
                l[i][d] = if (d == 0) Math.sqrt(s) else s / l[j][0]
            }
            fun solve(v: DoubleArray): DoubleArray {
                val z = DoubleArray(n) { w[it] * v[it] }
                for (i in 0 until n) { for (d in 1..min(3, i)) z[i] -= l[i][d] * z[i - d]; z[i] /= l[i][0] }
                for (i in n - 1 downTo 0) { for (d in 1..min(3, n - 1 - i)) z[i] -= l[i + d][d] * z[i + d]; z[i] /= l[i][0] }
                return z
            }
            out = Row(solve(base.x), solve(base.y))
            val e = DoubleArray(n) { hypot(out.x[it] - base.x[it], out.y[it] - base.y[it]) / slack[it] }
            if (e.max() < 1.08) break
            val more = spread(highest(DoubleArray(n) { max(0.0, ln(max(e[it], 1e-3)) * 2.2) }, 9), bell(8.0, 24))
            pull = DoubleArray(n) { min(pull[it] + more[it], 13.0) }
        }
        return out
    }

    /**
     * La corsia: di quanti metri stare a destra dell'asse, in ogni punto. A doppio senso si sta nella metà di destra; a senso unico la
     * carreggiata è tutta nostra e si resta in mezzo; in autostrada, da 400 m prima di un'uscita, nella corsia più a destra.
     */
    private fun lanes(base: Row, at: DoubleArray): DoubleArray {
        val n = base.n
        val under = arrayOfNulls<Near>(n)
        var last: Near? = null
        for (i in 0 until n) {
            val p = Coordinate(base.x[i], base.y[i])
            val dir = base.dir(i - 3, i + 3)
            fun fits(r: Near): Double? {
                if (!r.box.contains(p)) return null
                val c = r.track.nearest(p)
                if (c.distance > UNDER_M) return null
                // La direzione della strada lì sotto deve essere quella della linea.
                val a = r.track.pointAt(c.along - 3)
                val b = r.track.pointAt(c.along + 3)
                val off = turn(atan2(b.y - a.y, b.x - a.x), dir)
                return if (min(off, PI - off) < .5 && (!r.road.oneWay || off < PI / 2)) c.distance else null
            }
            // Finché la strada di prima resta sotto non si cambia: agli incroci ce ne sono altre che vanno quasi uguale.
            val keep = last?.let(::fits)
            under[i] = if (keep != null && keep < 1.5) last else roads.mapNotNull { r -> fits(r)?.let { r to it } }.minByOrNull { it.second }?.first ?: last
            last = under[i]
        }
        val out = DoubleArray(n)
        var rampTo = -1
        var i = 0
        while (i < n) {
            val r = under[i]?.road
            var j = i
            while (j < n && under[j] === under[i]) j++
            if (r != null) {
                val fast = r.cls == "motorway" || r.cls == "trunk"
                if (i > rampTo && !r.oneWay && !r.ring && r.cls != "motorway") for (m in i until j) out[m] = r.widthM / 4
                if (i > rampTo && fast && !r.link) {
                    val exit = (j until min(n, j + 450)).firstOrNull { under[it]?.road?.link == true }
                    if (exit != null) for (m in max(i, exit - 400) until j) out[m] = rightLane(r)
                }
                if (r.link && i > 0) {
                    val before = under[i - 1]?.road
                    if (before != null && !before.link && (before.cls == "motorway" || before.cls == "trunk")) {
                        // Sulla mappa la rampa parte dal centro della carreggiata: la linea resta a destra finché la rampa non la raggiunge.
                        val main = roads.filter { it.road.cls == before.cls && !it.road.link && it.road.oneWay }
                        rampTo = min(n - 1, i + 350)
                        for (m in i..rampTo) {
                            val p = Coordinate(base.x[m], base.y[m])
                            out[m] = max(0.0, rightLane(before) - (main.minOfOrNull { it.track.nearest(p).distance } ?: 99.0))
                        }
                    }
                }
            }
            i = j
        }
        return out
    }

    private fun rightLane(r: BlockRoad) = (r.lanes - 1) / 2.0 * 3.7 * r.widthM / (r.lanes * 3.7 + 5)

    companion object {
        /** Quanto percorso in più guardare prima e dopo il pezzo: la molla e le corsie di uscita guardano lontano. */
        const val AROUND_M = 520.0
        private const val FAR_M = 12.0
        private const val UNDER_M = 16.0

        /**
         * Il pezzo da [fromM] a [toM] del percorso [path]; [blocks] sono i quadrati attorno, anche per [AROUND_M] prima e dopo. Il primo punto di
         * [path] è a [startM] metri.
         */
        fun make(path: List<LL>, startM: Double, fromM: Double, toM: Double, blocks: List<Blocks>): TiltPiece? {
            val endM = startM + DemoRoute.length(path)
            val a = max(startM, fromM - AROUND_M)
            val b = min(endM, toM + AROUND_M)
            if (b - a < 12) return null
            val part = DemoRoute.cut(DemoRoute.remaining(path, a - startM), b - a)
            val plane = FlatPlane.around(part[part.size / 2])
            val flat = part.map(plane::fromLL).let { l -> l.filterIndexed { i, p -> i == 0 || p.distance(l[i - 1]) > 1e-6 } }
            return TiltLineMaker(plane, flat, a, blocks, a == startM, b == endM).make(fromM, toM)
        }
    }
}
