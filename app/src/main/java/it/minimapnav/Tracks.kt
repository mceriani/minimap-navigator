package it.minimapnav

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Le strade di campagna senza nome e sterrate, che si disegnano tratteggiate. Il tratteggio comincia dove finisce l'asfalto della strada da cui si
 * staccano, sempre con un tratto pieno: partendo dal centro della strada, come nei dati, proprio sul bordo può capitare uno spazio vuoto, e la
 * sterrata sembrerebbe non arrivarci.
 */
object Tracks {
    private const val KY = 111_320.0
    private const val STEP_M = 2.0
    private const val CELL_M = 40.0
    /** Di quanto il primo tratto resta sotto al bordo della strada. */
    private const val UNDER_M = 0.5
    /** Più corta di così, tra due strade, non è che una riga nell'erba. */
    private const val SCRAP_M = 3.0

    /** Un punto, e se lì la linea piega: gli altri sono solo i passi con cui la si percorre. */
    private class P(val x: Double, val y: Double, val bend: Boolean = true)
    private class Seg(val a: P, val b: P, val half: Double)

    /** Le linee da tratteggiare di [tracks], con le strade [roads] disegnate come a [zoom]. */
    fun dashes(tracks: List<DrawnRoad>, roads: List<DrawnRoad>, zoom: Double): List<List<LL>> {
        val origin = tracks.firstOrNull()?.points?.first() ?: return emptyList()
        val kx = KY * cos(Math.toRadians(origin.lat))
        val mpd = Geo.metersPerDp(zoom, origin.lat)
        fun xy(p: LL) = P((p.lon - origin.lon) * kx, (p.lat - origin.lat) * KY)
        fun back(p: P) = LL(origin.lat + p.y / KY, origin.lon + p.x / kx)
        fun cell(v: Double) = floor(v / CELL_M).toInt()
        fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        val near = HashMap<Long, ArrayList<Seg>>()
        for (r in roads) if (!r.tunnel) {
            val half = (RoadWidths.drawn(r, zoom) + RoadWidths.edge(zoom) * (if (r.size == RoadWidths.SERVICE) RoadWidths.SERVICE_EDGE else 1.0)) * mpd / 2 - UNDER_M
            r.points.map(::xy).zipWithNext { a, b ->
                for (x in cell(min(a.x, b.x) - half)..cell(max(a.x, b.x) + half)) for (y in cell(min(a.y, b.y) - half)..cell(max(a.y, b.y) + half)) near.getOrPut(key(x, y)) { ArrayList() }.add(Seg(a, b, half))
            }
        }
        fun covered(p: P) = near[key(cell(p.x), cell(p.y))].orEmpty().any { s ->
            val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
            val t = (((p.x - s.a.x) * ex + (p.y - s.a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
            hypot(p.x - s.a.x - ex * t, p.y - s.a.y - ey * t) < s.half
        }
        val out = ArrayList<List<LL>>()
        for (t in tracks) {
            val line = t.points.map(::xy)
            var now = ArrayList<P>()
            var starts = false
            fun close(ends: Boolean) {
                val l = now
                now = ArrayList()
                if (l.size < 2 || (starts || ends) && l.zipWithNext().sumOf { (a, b) -> hypot(b.x - a.x, b.y - a.y) } < SCRAP_M) return
                fun add(part: List<P>) { out.add(part.filterIndexed { i, p -> i == 0 || i == part.size - 1 || p.bend }.map(::back)) }
                // Se tocca una strada da tutte e due le parti si comincia da tutte e due, e i tratti si incontrano a metà.
                val middle = l.size / 2
                if (starts && ends && l.size > 2) { add(l.subList(0, middle + 1)); add(l.subList(middle, l.size).asReversed()) }
                else add(if (ends && !starts) l.asReversed() else l)
            }
            fun step(p: P, last: P?) {
                val under = covered(p)
                if (!under && now.isEmpty()) { starts = last != null; if (last != null) now.add(last) }
                if (!under || now.isNotEmpty()) now.add(p)
                if (under && now.isNotEmpty()) close(true)
            }
            var last: P? = null
            for ((a, b) in line.zipWithNext()) {
                val n = max(1, (hypot(b.x - a.x, b.y - a.y) / STEP_M).toInt())
                for (k in (if (last == null) 0 else 1)..n) P(a.x + (b.x - a.x) * k / n, a.y + (b.y - a.y) * k / n, k == n).let { step(it, last); last = it }
            }
            if (now.isNotEmpty()) close(false)
        }
        return out
    }
}
