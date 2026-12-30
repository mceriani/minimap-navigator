package it.minimapnav

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Le strade di più riquadri come sono davvero: ogni riquadro va un po' oltre il suo bordo e ripete un pezzo di quelle dei riquadri accanto. Qui
 * ognuna resta una volta sola, e quelle divise dal bordo tornano intere. Con i pezzi doppi sembrerebbe che accanto a ogni strada ne corra
 * un'altra uguale: mancherebbero estremità e bordi dei ponti.
 */
object WholeRoads {
    private const val KY = 111_320.0
    /** Quanto possono distare i due pezzi della stessa strada sul bordo tra due riquadri. */
    private const val SEAM_M = 1.2

    private class P(val x: Double, val y: Double)
    /** Un pezzo di strada dentro il suo riquadro, e se il bordo lo taglia all'inizio e alla fine. */
    private class Piece(val road: DrawnRoad, val points: List<P>, val cutStart: Boolean, val cutEnd: Boolean)

    fun of(tiles: Collection<RoadTile>, roads: (RoadTile) -> List<DrawnRoad> = { it.drawn }): List<DrawnRoad> {
        val origin = tiles.firstNotNullOfOrNull { roads(it).firstOrNull() }?.points?.first() ?: return emptyList()
        val kx = KY * cos(Math.toRadians(origin.lat))
        fun xy(p: LL) = P((p.lon - origin.lon) * kx, (p.lat - origin.lat) * KY)
        val out = ArrayList<DrawnRoad>()
        val cut = ArrayList<Piece>()
        fun back(r: DrawnRoad, l: List<P>) = r.along(l.map { LL(origin.lat + it.y / KY, origin.lon + it.x / kx) })
        for (t in tiles) {
            val s = t.square
            if (s == null) { out.addAll(roads(t)); continue }
            for (r in roads(t)) {
                if (r.points.all { it in s }) { out.add(r); continue }
                for (p in inside(r, r.points.map(::xy), xy(LL(s.south, s.west)), xy(LL(s.north, s.east)))) if (p.cutStart || p.cutEnd) cut.add(p) else out.add(back(r, p.points))
            }
        }
        for ((r, l) in joined(cut)) out.add(back(r, l))
        return out
    }

    /** La parte della strada tra gli angoli [low] e [high] del riquadro. */
    private fun inside(road: DrawnRoad, l: List<P>, low: P, high: P): List<Piece> {
        val out = ArrayList<Piece>()
        var now = ArrayList<P>()
        var cut = false
        fun close(end: Boolean) { if (now.size > 1) out.add(Piece(road, now, cut, end)); now = ArrayList() }
        for ((a, b) in l.zipWithNext()) {
            var t0 = 0.0
            var t1 = 1.0
            for ((d, room) in listOf(a.x - b.x to a.x - low.x, b.x - a.x to high.x - a.x, a.y - b.y to a.y - low.y, b.y - a.y to high.y - a.y)) {
                if (d == 0.0) { if (room < 0) t1 = -1.0 } else if (d < 0) t0 = max(t0, room / d) else t1 = min(t1, room / d)
            }
            if (t0 >= t1) { close(true); continue }
            fun at(t: Double) = P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            if (now.isEmpty()) { cut = t0 > 0 || a !== l.first(); now.add(at(t0)) }
            now.add(at(t1))
            if (t1 < 1) close(true)
        }
        close(false)
        return out
    }

    /** I pezzi tagliati, riattaccati: il verso di una strada è lo stesso in tutti i riquadri, quindi la fine di uno va con l'inizio di un altro. */
    private fun joined(pieces: List<Piece>): List<Pair<DrawnRoad, List<P>>> {
        fun gap(a: Piece, b: Piece) = hypot(a.points.last().x - b.points.first().x, a.points.last().y - b.points.first().y)
        val starts = pieces.filter { it.cutStart }.groupBy { it.road.kind }
        val next = HashMap<Piece, Piece>()
        val taken = HashSet<Piece>()
        for (p in pieces) if (p.cutEnd) starts[p.road.kind].orEmpty().filter { it !in taken && it.road !== p.road && gap(p, it) < SEAM_M }.minByOrNull { gap(p, it) }?.let { next[p] = it; taken.add(it) }
        val done = HashSet<Piece>()
        // Prima chi ha un inizio vero, poi gli anelli, che un inizio non ce l'hanno.
        return (pieces.filter { it !in taken } + pieces).mapNotNull { first ->
            if (!done.add(first)) return@mapNotNull null
            val l = ArrayList(first.points)
            var p = next[first]
            while (p != null && done.add(p)) { l.addAll(p.points.drop(1)); p = next[p] }
            // Un anello finisce esattamente dove comincia.
            if (p === first) l[l.size - 1] = l[0]
            first.road to l
        }
    }
}
