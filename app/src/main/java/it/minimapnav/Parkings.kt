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

    /** Quanto lo zoom deve uscire dal mezzo livello di prima perché si scelga di nuovo: se oscilla sul confine non cambia niente. */
    private const val MARGIN = 0.1

    /** Lo zoom arrotondato per cui si scelgono i parcheggi: la scelta cambia solo ogni mezzo livello. [before] è quello usato finora. */
    fun step(zoom: Double, before: Double = 0.0): Double =
        if (zoom > before - MARGIN && zoom < before + 0.5 + MARGIN) before else Math.floor(zoom * 2) / 2

    /** Gli ingrandimenti estremi per cui [step] resta lo stesso. */
    fun range(step: Double) = listOf(step - MARGIN, step + 0.5 + MARGIN)

    /**
     * Un parcheggio per ogni quadrato di terreno, il più importante. I quadrati sono fermi sul terreno e non seguono l'auto: così la
     * scelta resta la stessa mentre ci si muove. Quelli in [shown], già sullo schermo, passano avanti: quando cambia lo zoom alcuni
     * spariscono o si aggiungono, ma nessuno salta da un posto all'altro. [step] viene da [Parkings.step].
     */
    fun pick(all: List<Parking>, step: Double, shown: Set<LL> = emptySet()): List<Parking> {
        if (all.isEmpty()) return all
        val side = ROOM_DP * Geo.metersPerDp(step, 45.0)
        val kx = 111_320.0 * Math.cos(Math.toRadians(45.0))
        fun cell(p: LL) = Math.floor(p.lon * kx / side).toLong() to Math.floor(p.lat * 110_540.0 / side).toLong()
        val order = compareBy<Parking>({ it.at !in shown }, { it.rank }, { it.at.lat }, { it.at.lon })
        val best = HashMap<Pair<Long, Long>, Parking>()
        for (p in all) best.merge(cell(p.at), p) { a, b -> if (order.compare(a, b) <= 0) a else b }
        // Due quadrati vicini possono avere i loro parcheggi quasi attaccati sul confine: resta il più importante.
        val chosen = ArrayList<Parking>()
        for (p in best.values.sortedWith(order)) {
            if (chosen.none { Geo.distance(p.at.lat, p.at.lon, it.at.lat, it.at.lon) < side * 0.75 }) chosen.add(p)
        }
        return chosen
    }
}
