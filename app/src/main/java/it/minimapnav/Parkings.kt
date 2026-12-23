package it.minimapnav

/** Un parcheggio della mappa. [rank]: quanto conta tra i luoghi vicini, 1 il più importante. */
class Parking(val at: LL, val rank: Int)

/**
 * Quali parcheggi mostrare. Nei dati ci sono tutti, anche 26 in 200 metri: se ne tiene uno per zona. Non basta lasciare spazio attorno
 * alle icone, perché lo spazio varrebbe anche verso il percorso e il bordo dello schermo, e sparirebbero proprio quelli lungo la strada.
 */
object Parkings {
    /** Distanza sullo schermo tra un parcheggio e l'altro, in dp. */
    private const val ROOM_DP = 200.0

    /** Lo zoom arrotondato per cui si scelgono i parcheggi: la scelta cambia solo ogni mezzo livello. */
    fun step(zoom: Double): Double = Math.floor(zoom * 2) / 2

    /**
     * Un parcheggio per ogni quadrato di terreno, il più importante. I quadrati sono fermi sul terreno e non seguono l'auto: così la
     * scelta resta la stessa mentre ci si muove.
     */
    fun pick(all: List<Parking>, zoom: Double): List<Parking> {
        if (all.isEmpty()) return all
        val side = ROOM_DP * Geo.metersPerDp(step(zoom), 45.0)
        val kx = 111_320.0 * Math.cos(Math.toRadians(45.0))
        fun cell(p: LL) = Math.floor(p.lon * kx / side).toLong() to Math.floor(p.lat * 110_540.0 / side).toLong()
        val order = compareBy<Parking>({ it.rank }, { it.at.lat }, { it.at.lon })
        val best = HashMap<Pair<Long, Long>, Parking>()
        for (p in all) best.merge(cell(p.at), p) { a, b -> if (order.compare(a, b) <= 0) a else b }
        // Due quadrati vicini possono avere i loro parcheggi quasi attaccati sul confine: resta il più importante.
        return best.entries.filter { (c, p) ->
            (-1L..1L).none { dx ->
                (-1L..1L).any { dy ->
                    val q = best[c.first + dx to c.second + dy]
                    q != null && order.compare(q, p) < 0 && Geo.distance(p.at.lat, p.at.lon, q.at.lat, q.at.lon) < side * 0.75
                }
            }
        }.map { it.value }.sortedWith(order)
    }
}
