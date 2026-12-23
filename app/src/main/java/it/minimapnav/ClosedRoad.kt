package it.minimapnav

/**
 * Una strada chiusa segnalata con il tasto: il pezzo di percorso da non riproporre. Comincia dove l'auto ha lasciato il percorso, non
 * dove si trova quando si preme il tasto.
 */
class ClosedRoad private constructor(
    private val old: Route, private val start: Int,
    /** L'auto aveva già lasciato il percorso. Altrimenti il tasto riguarda la strada davanti. */
    val left: Boolean,
    /** L'ultimo incrocio da cui l'auto può aver lasciato il percorso, o il primo da cui potrà lasciarlo. */
    last: Int = start,
) {
    /** Incrocio in cui finisce il pezzo chiuso, null se arriva in fondo al percorso. */
    private var end: Int? = next(last)

    /** Dove comincia, in metri sul percorso di allora. */
    val fromM: Double get() = old.crossings[start].m

    /** È un distacco da [route]. */
    fun isFrom(route: Route) = old === route

    /** Il pezzo chiuso, dal punto di distacco in avanti. */
    val points: List<LL> get() = old.points.subList(old.crossings[start].index, lastIndex + 1)
    private val lastIndex get() = end?.let { old.crossings[it].index } ?: (old.points.size - 1)

    /**
     * Il pezzo che porta al punto di distacco: evitarlo impedisce di essere riportati lì. Copre anche il caso in cui l'auto si è staccata
     * un po' prima, su una strada così vicina che il GPS non le distingue. A chi ci è già passato non toglie niente.
     */
    private val approach: Int = old.crossings.subList(0, start).let { b ->
        (b.lastOrNull { old.crossings[start].m - it.m >= APPROACH_M } ?: b.firstOrNull())?.index
    } ?: old.crossings[start].index

    /** Il punto in cui l'auto ha lasciato il percorso. */
    val gate: LL? = if (left) old.points[old.crossings[start].index] else null

    /** Nome o sigla della strada, per dire cosa si evita. Vuoto se non ne ha. */
    val name: String get() = old.crossings[start].road

    /** Altri pezzi aggiunti perché riportavano al punto di distacco. */
    private val more = ArrayList<Avoid>()

    fun avoid(): List<Avoid> = listOf(Avoid(old.points.subList(approach, lastIndex + 1).toList(), FACTOR)) + more

    /** Un punto in mezzo a ogni tratto chiuso, per i motori che non conoscono i pesi. */
    fun middles(): List<LL> = (old.crossings.subList(start, end ?: old.crossings.size).map { it.m } + old.along[lastIndex])
        .zipWithNext().filter { (a, b) -> b - a > 5 }.map { (a, b) -> old.at((a + b) / 2).first }

    /** Com'è un percorso nuovo rispetto alla strada chiusa. */
    enum class Check { GOOD, THROUGH, BACK_TO_GATE }

    /** Fin dove [route] passa ancora dalla strada chiusa, in metri. 0 se non ci passa. */
    fun lastUse(route: Route): Double {
        val pieces = points.zipWithNext().toSet()
        return (route.points.size - 1 downTo 1).firstOrNull { route.points[it - 1] to route.points[it] in pieces }?.let { route.along[it] } ?: 0.0
    }

    /** Dove [route] rientra sul percorso vecchio più avanti della strada chiusa, in metri. Null se non ci rientra. */
    fun rejoins(route: Route): Double? {
        val after = old.points.subList(lastIndex, old.points.size).zipWithNext().toSet()
        return (1 until route.points.size).firstOrNull { route.points[it - 1] to route.points[it] in after }?.let { route.along[it] }
    }

    /**
     * Guarda se [route] evita la strada chiusa. Chi preme il tasto restando sul percorso deve comunque arrivare a un incrocio per
     * lasciarlo: in quel caso basta che non lo segua fino in fondo.
     */
    fun check(route: Route): Check {
        val closed = points.zipWithNext()
        val pieces = (if (left) closed else closed.takeLast(1)).toSet()
        val meters = (1 until route.points.size).sumOf { i ->
            if (route.points[i - 1] to route.points[i] in pieces) route.along[i] - route.along[i - 1] else 0.0
        }
        if (meters > if (left) IGNORED_M else 0.0) return Check.THROUGH
        return if (returning(route) != null) Check.BACK_TO_GATE else Check.GOOD
    }

    /**
     * Allunga il pezzo chiuso fino al bivio dopo. Serve quando si preme il tasto in autostrada tra due caselli: il primo pezzo non si
     * può evitare, e la strada chiusa è quella dopo la prossima uscita. False se non si può.
     */
    fun extend(): Boolean {
        val e = end ?: return false
        if (left) return false
        end = next(e)
        return true
    }

    /** Evita anche la strada che in [route] riporta al punto di distacco. */
    fun blockReturn(route: Route) {
        returning(route)?.let { (a, b) -> more.add(Avoid(route.points.subList(a, b + 1).toList(), FACTOR)) }
    }

    /** Il tratto di [route] che riporta al punto di distacco. I primi metri non contano: l'auto può essere ancora lì. */
    private fun returning(route: Route): Pair<Int, Int>? {
        val g = gate ?: return null
        val at = route.crossings.indexOfFirst { it.m > AT_GATE_M && Geo.distance(route.points[it.index], g) < GATE_M }
        if (at < 1) return null
        return (route.crossings[at - 1].index to route.crossings[at].index).takeIf { it.second > it.first }
    }

    /** Il primo incrocio da cui si può lasciare la strada, abbastanza lontano da [from]. */
    private fun next(from: Int): Int? {
        val need = if (old.crossings[from].motorway || old.fastAfter(from) && !dense(from)) FAST_MIN_M else TOWN_MIN_M
        return old.crossings.indices.firstOrNull { it > from && old.crossings[it].m - old.crossings[from].m >= need && old.crossings[it].ways > 1 }
    }

    /** Un viale veloce di città: ha un bivio ogni poco, e chiuderne più di un chilometro costa un giro lungo per niente. */
    private fun dense(from: Int): Boolean {
        val m = old.crossings[from].m
        return old.crossings.subList(from + 1, old.crossings.size).count { it.ways > 1 && it.m > m + 1 && it.m <= m + DENSE_OVER_M } >= DENSE_WAYS
    }

    companion object {
        /** Un metro di strada chiusa vale come mille: si fa qualunque giro sensato pur di non passarci. */
        private const val FACTOR = 1000.0
        /** In autostrada si evita fino al primo bivio dopo questi metri: prima si rientrerebbe dallo stesso casello. */
        private const val FAST_MIN_M = 1500.0
        private const val TOWN_MIN_M = 200.0
        private const val DENSE_OVER_M = 1000.0
        private const val DENSE_WAYS = 5
        /** Un bivio più vicino di così non si fa in tempo a prenderlo. */
        const val TURN_OFF_M = 30.0
        private const val APPROACH_M = 250.0
        private const val GATE_M = 12.0
        private const val AT_GATE_M = 20.0
        private const val IGNORED_M = 30.0
        /** L'auto si riconosce fuori dalla linea un po' dopo il bivio, ma il GPS può anche essere indietro di qualche metro. */
        private const val LATE_M = 25.0

        /**
         * L'auto ha lasciato [route], e l'ultima volta che ci stava sopra era a [lastOnM] metri: il distacco è all'ultimo bivio
         * lì vicino. Se non si sa di preciso, è tra [sinceM] e lì.
         */
        fun leftAt(route: Route, lastOnM: Double, sinceM: Double = lastOnM): ClosedRoad? {
            fun fork(m: Double): Int {
                var i = route.crossingAt(m)
                while (i > 0 && route.crossings[i].ways < 2) i--
                return i
            }
            val last = fork(lastOnM + LATE_M)
            return of(route, if (sinceM < lastOnM) minOf(fork(sinceM), last) else last, true, last)
        }

        /**
         * Il tasto premuto mentre si è ancora sul percorso, a [m] metri: vale la strada davanti. Il pezzo comincia da dove si è e va
         * oltre il primo bivio da cui la si può lasciare, altrimenti da lì si tirerebbe dritto.
         */
        fun ahead(route: Route, m: Double): ClosedRoad? {
            val way = route.crossings.indices.firstOrNull { route.crossings[it].m > m + TURN_OFF_M && route.crossings[it].ways > 1 }
            return of(route, route.crossingAt(m), false, way ?: route.crossingAt(m))
        }

        private fun of(route: Route, i: Int, left: Boolean, last: Int = i) =
            if (route.crossings[last].index < route.points.size - 1) ClosedRoad(route, i, left, last) else null
    }
}
