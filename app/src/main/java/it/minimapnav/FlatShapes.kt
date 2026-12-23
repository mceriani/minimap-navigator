package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.locationtech.jts.algorithm.construct.MaximumInscribedCircle
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.CoordinateArrays
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.util.GeometryFixer
import org.locationtech.jts.operation.buffer.BufferOp
import org.locationtech.jts.operation.buffer.BufferParameters
import org.locationtech.jts.operation.overlayng.OverlayNG
import org.locationtech.jts.operation.overlayng.OverlayNGRobust
import org.locationtech.jts.simplify.DouglasPeuckerSimplifier

/** Conti su linee e aree in metri, usati da [BlockMaker] per disegnare gli isolati. */
internal object FlatShapes {
    val factory = GeometryFactory()
    val NOTHING: Geometry = factory.createPolygon()

    fun line(l: List<Coordinate>): LineString = factory.createLineString(l.toTypedArray())
    fun polygons(g: Geometry): List<Polygon> = LandTile.polygonsOf(g).filter { it.area > 1 }

    /** Dove due aree si toccano appena l'incrocio lascia anche linee e punti, che il conto dopo non accetta: si tengono solo le aree. */
    fun areas(g: Geometry?): Geometry = when (g) {
        null -> NOTHING
        is Polygon, is MultiPolygon -> g
        else -> LandTile.polygonsOf(g).let { if (it.isEmpty()) NOTHING else factory.createMultiPolygon(it.toTypedArray()) }
    }
    private fun apart(a: Geometry, b: Geometry) = a.isEmpty || b.isEmpty || !a.envelopeInternal.intersects(b.envelopeInternal)

    fun union(l: List<Geometry>): Geometry = when (l.size) {
        0 -> NOTHING
        1 -> l[0]
        else -> areas(OverlayNGRobust.union(l))
    }
    fun minus(a: Geometry, b: Geometry): Geometry = if (apart(a, b)) a else areas(OverlayNGRobust.overlay(a, b, OverlayNG.DIFFERENCE))
    fun common(a: Geometry, b: Geometry): Geometry = if (apart(a, b)) NOTHING else areas(OverlayNGRobust.overlay(a, b, OverlayNG.INTERSECTION))
    fun plus(a: Geometry, b: Geometry): Geometry = if (a.isEmpty) b else if (b.isEmpty) a else areas(OverlayNGRobust.overlay(a, b, OverlayNG.UNION))
    /** Linee unite, divise dove si incrociano. */
    fun network(l: List<Geometry>): Geometry = OverlayNGRobust.union(l) ?: NOTHING
    /** I pezzi della linea [l] dentro l'area [a]. */
    fun inside(l: Geometry, a: Geometry): List<LineString> = LandTile.linesOf(OverlayNGRobust.overlay(l, a, OverlayNG.INTERSECTION))

    fun grow(g: Geometry, m: Double, quarter: Int = 8): Geometry = BufferOp.bufferOp(g, m, BufferParameters(quarter))
    fun growFlat(g: Geometry, m: Double): Geometry = BufferOp.bufferOp(g, m, BufferParameters(8, BufferParameters.CAP_FLAT))
    fun growSharp(g: Geometry, m: Double): Geometry = BufferOp.bufferOp(g, m, BufferParameters(8, BufferParameters.CAP_ROUND, BufferParameters.JOIN_MITRE, 5.0))
    /** Senza i punti che spostano il bordo meno di [m]: i conti dopo costano molto meno. */
    fun lighter(g: Geometry, m: Double): Geometry = areas(DouglasPeuckerSimplifier.simplify(g, m))
    /** Toglie quello che è più stretto di 2 [m], e arrotonda gli angoli che sporgono. */
    fun open(g: Geometry, m: Double) = grow(grow(g, -m, 6), m, 6)
    /** Riempie le fessure più strette di 2 [m], e arrotonda gli angoli che rientrano. */
    fun close(g: Geometry, m: Double) = grow(grow(g, m), -m)

    /** Raggio del cerchio più grande che ci sta dentro. */
    fun innerRadius(q: Polygon): Double = MaximumInscribedCircle(q, max(.05, max(q.envelopeInternal.width, q.envelopeInternal.height) / 1000)).radiusLine.length

    /** true se un cerchio di raggio [m] ci sta di sicuro. [innerRadius] costa molto di più, e quasi sempre basta guardare dal centro. */
    fun surelyWider(q: Polygon, m: Double): Boolean {
        val edge = q.boundary
        return listOf(q.centroid, q.interiorPoint).any { q.contains(it) && !edge.isWithinDistance(it, m) }
    }

    fun length(l: List<Coordinate>): Double { var m = 0.0; for (i in 1 until l.size) m += l[i].distance(l[i - 1]); return m }

    /** Punti alla stessa distanza tra loro, circa [step] metri. */
    fun even(l: List<Coordinate>, step: Double): List<Coordinate> {
        val at = DoubleArray(l.size)
        for (i in 1 until l.size) at[i] = at[i - 1] + l[i].distance(l[i - 1])
        val n = max(2, (at.last() / step).toInt() + 1)
        val out = ArrayList<Coordinate>(n)
        var j = 1
        for (i in 0 until n) {
            val m = at.last() * i / (n - 1)
            while (j < l.size - 1 && at[j] < m) j++
            val seg = at[j] - at[j - 1]
            val t = if (seg == 0.0) 0.0 else (m - at[j - 1]) / seg
            out.add(Coordinate(l[j - 1].x + (l[j].x - l[j - 1].x) * t, l[j - 1].y + (l[j].y - l[j - 1].y) * t))
        }
        return out
    }

    private fun bell(sigma: Double): DoubleArray {
        val k = (3 * sigma).toInt()
        val w = DoubleArray(2 * k + 1) { exp(-.5 * ((it - k) / sigma) * ((it - k) / sigma)) }
        val sum = w.sum()
        return DoubleArray(w.size) { w[it] / sum }
    }

    /** Linea con un punto a metro, ammorbidita, con gli estremi fermi: angoli tondi, rotonde tonde. */
    fun smooth(l: List<Coordinate>, sigma: Double): List<Coordinate> {
        val p = even(l, 1.0)
        if (p.size < 4) return p
        val w = bell(sigma)
        val k = w.size / 2
        val n = p.size
        // Oltre i capi la linea prosegue ribaltata, così lì la media non la accorcia.
        fun x(i: Int) = when { i < 0 -> 2 * p[0].x - p[min(-i, n - 1)].x; i >= n -> 2 * p[n - 1].x - p[max(0, 2 * n - 2 - i)].x; else -> p[i].x }
        fun y(i: Int) = when { i < 0 -> 2 * p[0].y - p[min(-i, n - 1)].y; i >= n -> 2 * p[n - 1].y - p[max(0, 2 * n - 2 - i)].y; else -> p[i].y }
        return p.indices.map { i ->
            if (i == 0 || i == n - 1) p[i] else {
                var sx = 0.0
                var sy = 0.0
                for (j in -k..k) { sx += x(i + j) * w[j + k]; sy += y(i + j) * w[j + k] }
                Coordinate(sx, sy)
            }
        }
    }

    /** Media lungo un anello. */
    private fun around(v: DoubleArray, w: DoubleArray): DoubleArray {
        val k = w.size / 2
        val n = v.size
        val e = DoubleArray(n + 2 * k) { v[((it - k) % n + n) % n] }
        return DoubleArray(n) { i -> var s = 0.0; for (j in w.indices) s += e[i + j] * w[j]; s }
    }

    /** Media lungo un anello, corretta perché le curve larghe non si stringano. */
    private fun soft(v: DoubleArray, sigma: Double, corrected: Boolean): DoubleArray {
        val w = bell(sigma)
        val a = around(v, w)
        if (!corrected) return a
        val b = around(a, w)
        return DoubleArray(v.size) { 2 * a[it] - b[it] }
    }

    private class RingPoints(val x: DoubleArray, val y: DoubleArray)

    private fun ringPoints(q: Polygon, n: Int): RingPoints {
        // Il primo punto dell'anello dipende da come è stato calcolato: si parte sempre da quello più in basso, così due conti dello stesso isolato danno la stessa forma.
        val c: Array<Coordinate> = q.exteriorRing.coordinates.let { l -> Array(l.size - 1) { l[it] } }
        CoordinateArrays.scroll(c, CoordinateArrays.minCoordinate(c))
        val at = DoubleArray(c.size + 1)
        for (i in 1..c.size) at[i] = at[i - 1] + c[i % c.size].distance(c[i - 1])
        val x = DoubleArray(n)
        val y = DoubleArray(n)
        var j = 1
        for (i in 0 until n) {
            val m = at.last() * i / n
            while (j < c.size && at[j] < m) j++
            val a = c[j - 1]
            val b = c[j % c.size]
            val seg = at[j] - at[j - 1]
            val t = if (seg == 0.0) 0.0 else (m - at[j - 1]) / seg
            x[i] = a.x + (b.x - a.x) * t
            y[i] = a.y + (b.y - a.y) * t
        }
        return RingPoints(x, y)
    }

    /** [q] con un contorno nuovo e gli stessi buchi; se il contorno nuovo è venuto male resta [q]. */
    private fun withOutline(q: Polygon, x: DoubleArray, y: DoubleArray, keep: Double): Polygon {
        val ring = factory.createLinearRing(Array(x.size + 1) { Coordinate(x[it % x.size], y[it % x.size]) })
        val p = factory.createPolygon(ring, Array(q.numInteriorRing) { q.getInteriorRingN(it) })
        val best = if (p.isValid) p else polygons(GeometryFixer.fix(p)).maxByOrNull { it.area } ?: return q
        return if (best.area > keep * q.area) best else q
    }

    /** Dove il bordo è quasi dritto le piccole pieghe (cambi di larghezza, unioni tra tratti) si sciolgono; gli angoli veri restano. */
    fun straighten(q: Polygon): Polygon {
        val length = q.exteriorRing.length
        if (length < 110 || q.area < 90) return q
        val n = length.toInt()
        val p = ringPoints(q, n)
        val sigma = if (n > 90) 13.0 else 8.0
        val bend = DoubleArray(n) { i ->
            val a = (i + 9) % n
            val b = (i - 9 + n) % n
            val d = atan2(p.y[a] - p.y[i], p.x[a] - p.x[i]) - atan2(p.y[i] - p.y[b], p.x[i] - p.x[b]) + PI
            abs(d - floor(d / (2 * PI)) * 2 * PI - PI)
        }
        val calm = DoubleArray(n) { i ->
            var worst = 0.0
            for (k in -12..12 step 3) worst = max(worst, bend[((i + k) % n + n) % n])
            ((Math.toRadians(38.0) - worst) / Math.toRadians(14.0)).coerceIn(0.0, 1.0)
        }
        val w = around(calm, bell(5.0))
        val x = soft(p.x, sigma, n > 6 * sigma)
        val y = soft(p.y, sigma, n > 6 * sigma)
        return withOutline(q, DoubleArray(n) { p.x[it] * (1 - w[it]) + x[it] * w[it] }, DoubleArray(n) { p.y[it] * (1 - w[it]) + y[it] * w[it] }, .8)
    }

    /** Ultima passata, ogni mezzo metro: niente spigoli tra un segmento e l'altro. La forma non cambia. */
    fun polish(q: Polygon, most: Double = 6.0): Polygon {
        val length = q.exteriorRing.length
        if (length < 40) return q
        val n = (length * 2).toInt()
        val sigma = min(most, max(2, n / 24).toDouble())
        val p = ringPoints(q, n)
        return withOutline(q, soft(p.x, sigma, true), soft(p.y, sigma, true), .9)
    }

    /** Il punto più vicino a [p] su una linea: dove, a quanti metri dall'inizio e quanto dista. */
    class Nearest(val x: Double, val y: Double, val along: Double, val distance: Double)

    /** Una linea su cui si cercano molti punti. */
    class Track(val points: List<Coordinate>) {
        private val at = DoubleArray(points.size).also { for (i in 1 until points.size) it[i] = it[i - 1] + points[i].distance(points[i - 1]) }
        val length get() = at.last()

        fun pointAt(m: Double): Coordinate {
            var a = 0
            var b = at.size - 1
            while (b - a > 1) { val c = (a + b) / 2; if (at[c] <= m) a = c else b = c }
            val seg = at[b] - at[a]
            val t = if (seg == 0.0) 0.0 else ((m - at[a]) / seg).coerceIn(0.0, 1.0)
            return Coordinate(points[a].x + (points[b].x - points[a].x) * t, points[a].y + (points[b].y - points[a].y) * t)
        }

        fun nearest(p: Coordinate): Nearest {
            var best = Double.MAX_VALUE
            var bx = 0.0
            var by = 0.0
            var m = 0.0
            for (i in 1 until points.size) {
                val a = points[i - 1]
                val b = points[i]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
                val x = a.x + dx * t
                val y = a.y + dy * t
                val d = (p.x - x) * (p.x - x) + (p.y - y) * (p.y - y)
                if (d < best) { best = d; bx = x; by = y; m = at[i - 1] + (at[i] - at[i - 1]) * t }
            }
            return Nearest(bx, by, m, hypot(p.x - bx, p.y - by))
        }
    }
}
