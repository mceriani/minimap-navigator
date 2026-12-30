package it.minimapnav

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Le rampe che, larghe come le altre, non si distinguerebbero mai dalla strada da cui salgono: portano sul ponte che le passa sopra, nella realtà hanno
 * del terreno accanto, ma così vicine le due strade disegnate lo coprono dal primo all'ultimo metro. Sembrerebbero corsie in più, e il ponte un incrocio.
 * Queste si disegnano più strette, tutte intere, e [RoadLines] le scosta. Una rampa che da qualche parte si vede da sola resta com'è.
 */
object Ramps {
    private const val KY = 111_320.0
    private const val CELL_M = 40.0
    private const val STEP_M = 3.0
    /** Quanto può distare il capo di un pezzo da quello dopo. */
    private const val SAME_M = 0.5
    private const val PARALLEL = 0.8
    /** Quanto terreno deve esserci davvero perché siano due strade una di fianco all'altra. */
    private const val CLEAR_M = 1.0
    /** Quanto spazio, bordi compresi, deve restare attorno alla rampa disegnata perché si riconosca, e per quanti metri. */
    private const val SEEN_M = 5.0
    private const val SHOWN_M = 10.0
    /** Per quanta parte della rampa ce n'è, e per quanti metri. */
    private const val MOSTLY = 0.4
    /** Per quanti metri una strada deve starle accanto perché sia la sua. */
    private const val BESIDE_M = 20.0
    /** Quanto può distare dal ponte il punto dove ci sale. */
    private const val CLIMB_M = 30.0
    private const val LONG_M = 80.0
    /** Larghe come a 50 all'ora sul monitor: la scelta non deve cambiare con la velocità. */
    private const val ZOOM = 15.918

    private class P(val x: Double, val y: Double)
    private class Seg(val a: P, val b: P, val road: DrawnRoad)

    /** Metà della larghezza che una strada ha più o meno davvero. */
    fun real(r: DrawnRoad): Double = if (r.half || r.ramp) 2.5 + r.size * 1.25 else 3.5 + r.size * 2.0

    /** Le stesse strade, con le rampe così segnate. */
    fun slim(roads: List<DrawnRoad>): List<DrawnRoad> {
        val ramps = roads.filter { it.ramp && !it.tunnel && it.size > RoadWidths.STREET && it.points.size > 1 }
        if (ramps.isEmpty()) return roads
        val origin = ramps[0].points[0]
        val kx = KY * cos(Math.toRadians(origin.lat))
        val mpd = Geo.metersPerDp(ZOOM, origin.lat)
        fun xy(p: LL) = P((p.lon - origin.lon) * kx, (p.lat - origin.lat) * KY)
        fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        fun cell(v: Double) = floor(v / CELL_M).toInt()
        val near = HashMap<Long, ArrayList<Seg>>()
        for (r in roads) if (!r.ramp && !r.tunnel && r.size > RoadWidths.STREET) r.points.map(::xy).zipWithNext { a, b ->
            if (hypot(b.x - a.x, b.y - a.y) > 0.05) for (x in cell(min(a.x, b.x)) - 1..cell(max(a.x, b.x)) + 1) for (y in cell(min(a.y, b.y)) - 1..cell(max(a.y, b.y)) + 1)
                near.getOrPut(key(x, y)) { ArrayList() }.add(Seg(a, b, r))
        }
        val ends = ramps.associateWith { r -> listOf(xy(r.points.first()), xy(r.points.last())) }
        val left = LinkedHashSet(ramps)
        val slim = HashSet<DrawnRoad>()
        while (left.isNotEmpty()) {
            // Nei dati una rampa è fatta di più pezzi in fila: si guarda intera, fino a dove si unisce ad altre.
            val chain = arrayListOf(left.first().also { left.remove(it) })
            var i = 0
            while (i < chain.size) for (e in ends.getValue(chain[i++])) {
                val here = ramps.filter { r -> ends.getValue(r).any { hypot(it.x - e.x, it.y - e.y) < SAME_M } }
                if (here.size == 2) for (r in here) if (left.remove(r)) chain.add(r)
            }
            var long = 0.0; var clear = 0.0
            val beside = LinkedHashMap<DrawnRoad, Double>()
            var seen = 0.0
            for (r in chain) r.points.map(::xy).zipWithNext { a, b ->
                val l = hypot(b.x - a.x, b.y - a.y)
                val n = ceil(l / STEP_M).toInt()
                long += l
                for (k in 0 until n) {
                    val p = P(a.x + (b.x - a.x) * (k + 0.5) / n, a.y + (b.y - a.y) * (k + 0.5) / n)
                    var free = true
                    var best: Seg? = null; var d = 1e9
                    for (s in near[key(cell(p.x), cell(p.y))].orEmpty()) {
                        val to = away(p, s)
                        if (to - (RoadWidths.drawn(r, ZOOM) + RoadWidths.drawn(s.road, ZOOM)) * mpd / 2 < SEEN_M) free = false
                        val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
                        if (to < d && abs(ex * (b.x - a.x) + ey * (b.y - a.y)) / hypot(ex, ey) / l > PARALLEL) { d = to; best = s }
                    }
                    if (free) seen += l / n
                    best?.let {
                        beside.merge(it.road, l / n, Double::plus)
                        if (d - real(r) - real(it.road) >= CLEAR_M) clear += l / n
                    }
                }
            }
            if (seen > SHOWN_M || clear < LONG_M || clear < long * MOSTLY) continue
            beside.values.removeAll { it < BESIDE_M }
            val tips = chain.flatMap { ends.getValue(it) }
            fun below(o: DrawnRoad) = beside.keys.any { it.layer < o.layer && it.size > o.size }
            val over = roads.filter { o -> o.bridge && !o.ramp && o.size > RoadWidths.STREET && below(o) }.flatMap { o -> o.points.map(::xy).zipWithNext { a, b -> Seg(a, b, o) } }
                .filter { s -> tips.any { away(it, s) < CLIMB_M } }
            // La strada sotto al ponte può essere il pezzo dopo di quella che ha accanto.
            if (over.any { o -> roads.any { b -> !b.ramp && !b.tunnel && b.layer < o.road.layer && beside.keys.any { it.size == b.size && it.half == b.half } &&
                    b.points.map(::xy).zipWithNext().any { (p, q) -> crosses(p, q, o.a, o.b) } } }) slim.addAll(chain)
        }
        return if (slim.isEmpty()) roads else roads.map { if (it in slim) it.slim() else it }
    }

    private fun away(p: P, s: Seg): Double {
        val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
        val t = (((p.x - s.a.x) * ex + (p.y - s.a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        return hypot(p.x - s.a.x - ex * t, p.y - s.a.y - ey * t)
    }

    /** Se il tratto da [a] a [b] attraversa quello da [c] a [d]. */
    private fun crosses(a: P, b: P, c: P, d: P): Boolean {
        fun side(p: P, q: P, r: P) = (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)
        return side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0
    }
}
