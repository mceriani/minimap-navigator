package it.minimapnav

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Una strada più veloce di quella che si sta seguendo, da proporre: non si cambia mai senza il sì di chi guida. I secondi sono di Google: si mostrano
 * con la sua scritta e non si dicono a voce.
 */
class FasterRoute(
    val route: Route,
    /** Dove le due strade si dividono, in metri su quella di adesso, e dove si ritrovano. */
    val forkM: Double, val rejoin: LL,
    /** Quanto manca restando, e quanto si guadagna cambiando. */
    val nowS: Double, val gainS: Double,
    /** La strada più lunga che si fa solo cambiando, vuoto se non ha un nome. */
    val by: String,
    /** Cambiando si trova un pedaggio che adesso non c'è (1), o lo si evita (-1). */
    val toll: Int,
    /** Il pezzo che si lascia: i ricalcoli dopo non devono riportarci lì. */
    val leaves: Avoid,
    /** I semafori, in metri dall'inizio di [route]. */
    val lights: List<Double> = emptyList(),
    /** Quanto ci vuole per tutta [route], con le code: è già stato cronometrato per proporla. */
    val measured: Measured? = null,
) {
    /** [measured] copre abbastanza strada per dirla come ora di arrivo. */
    val sure get() = measured != null && measured.google && measured.lostShare <= UNSURE
    val newS get() = nowS - gainS
}

/** Il pezzo non cronometrato conta già nel modo peggiore per chi cambia: oltre questa parte, però, è una strada che Google non conosce. */
private const val UNSURE = 0.2

/**
 * Cerca una strada più veloce. Le candidate le trova il nostro motore, sempre con le stesse 9 ricerche dovunque sia la coda: nessun dato di Google
 * decide che cosa calcola. Google cronometra poi quelle strade, che sono nostre.
 */
class FasterSearch(private val engine: (RouteRequest) -> Route?, private val clock: TrafficClock,
                   /** Il viaggio è cambiato, o serve un ricalcolo: quello viene prima. */
                   private val stopped: () -> Boolean, private val lightsOn: (List<LL>) -> List<Double> = { emptyList() }) {
    /** L'ultima ricerca è arrivata in fondo: ha guardato tutte le candidate, senza che la fermassero e senza domande rimaste senza risposta. */
    var whole = false
        private set

    /**
     * [route] da [from] metri, con [now] appena misurato. [ask] = la richiesta di adesso, da dove si è, più un pezzo da evitare. [good] scarta le
     * strade che non vanno bene per altri motivi, come quelle segnalate chiuse. Null se non ce n'è una migliore.
     */
    @Throws(TrafficFailure::class)
    fun find(route: Route, from: Double, now: Measured, tolls: Boolean, ask: (Avoid) -> RouteRequest, good: (Route) -> Boolean): FasterRoute? {
        whole = false
        var missed = false
        val here = Stretches.piece(route, from, route.length)
        val found = ArrayList<Pair<Route, List<LL>>>()
        for (a in avoids(route, from)) {
            if (stopped()) return null
            val r = try { engine(ask(a)) } catch (e: RouteFailure) { if (e.why == Why.NO_ANSWER) missed = true; null } ?: continue
            if (tolls || !r.hasTolls) if (good(r)) found.add(r to r.points)
        }
        val other = ArrayList<Pair<Route, List<LL>>>()
        for (c in found.sortedBy { it.first.seconds }) {
            if (other.size == TIMED) break
            if ((other.map { it.second } + listOf(here)).none { Lines.apart(c.second, it).total < SAME_M }) other.add(c)
        }
        val quick = other.mapNotNull { (r, _) ->
            val parts = split(route, from, r) ?: return@mapNotNull null
            if (stopped()) return null
            val t = Stretches.rough(r, clock)
            if (t == null) {
                missed = true
                return@mapNotNull null
            }
            (now.aboutS - t).takeIf { it >= GAIN_S }?.let { Triple(it, r, parts) }
        }.sortedByDescending { it.first }.take(CONFIRMED)
        // La conferma guarda solo il pezzo diverso, tutte e due le strade nello stesso momento, e le controlla tutte e due.
        for ((_, r, p) in quick) {
            if (stopped()) return null
            val stay = Stretches.measure(route, p.fork, p.end, clock, stopped)
            val go = Stretches.measure(r, p.newFork, p.newEnd, clock, stopped)
            if (stay.lostShare > UNSURE || go.lostShare > UNSURE) continue
            // Dove non si sa, vale il caso peggiore per chi cambia.
            val gain = stay.leastS - go.mostS
            if (gain < GAIN_S || gain < GAIN_SHARE * now.seconds) continue
            whole = true
            return FasterRoute(r, p.fork, route.at(p.end).first, now.seconds, gain, by(r, p), toll(route, r, p),
                Avoid(whole(route, p.fork, p.end), SOFT), lightsOn(r.points),
                Stretches.joined(route, now, p.fork, p.end, stay, go))
        }
        // L'ultima candidata può essere stata fermata a metà della misura: allora non si sa se andava bene.
        whole = !missed && !stopped()
        return null
    }

    /** La strada di adesso tutta intera con un peso leggero, e otto volte un pezzo solo, con un peso più forte. I pezzi si coprono un po'. */
    private fun avoids(r: Route, from: Double): List<Avoid> {
        val wide = (r.length - from) / PIECES
        return listOf(Avoid(whole(r, from, r.length), SOFT)) +
            (0 until PIECES).map { Avoid(whole(r, max(from, from + wide * (it - 0.25)), min(r.length, from + wide * (it + 1.25))), HARD) }.filter { it.points.size > 2 }
    }

    /** Solo i punti veri della linea: con punti in mezzo il motore ignora il peso, senza dirlo. */
    private fun whole(r: Route, a: Double, b: Double) = r.points.indices.filter { r.along[it] in a..b }.map { r.points[it] }

    private class Parts(val fork: Double, val end: Double, val newFork: Double, val newEnd: Double)

    /** Dove [new] lascia [old] e dove ci torna. Null se è la stessa strada o se si divide già da qui. */
    private fun split(old: Route, from: Double, new: Route): Parts? {
        val first = old.segmentAt(from) + 1
        val at = HashMap<LL, Int>()
        for (i in old.points.size - 1 downTo first) at[old.points[i]] = i
        var i = new.points.indexOfFirst { it in at }
        if (i < 0) return null
        var j = at.getValue(new.points[i])
        // Il primo punto in comune è lontano lo stesso da qui, se fin lì la strada è la stessa.
        if (abs(old.along[j] - from - new.along[i]) > START_M) return null
        while (i + 1 < new.points.size && j + 1 < old.points.size && new.points[i + 1] == old.points[j + 1]) { i++; j++ }
        var a = new.points.size - 1
        var b = old.points.size - 1
        while (a > i && b > j && new.points[a - 1] == old.points[b - 1]) { a--; b-- }
        if (a <= i || b <= j) return null
        return Parts(old.along[j], old.along[b], new.along[i], new.along[a])
    }

    private fun by(r: Route, p: Parts): String {
        // La strada più lunga del pezzo nuovo: la prima è spesso una rampa o una via di passaggio.
        val meters = LinkedHashMap<String, Double>()
        for ((i, c) in r.crossings.withIndex()) {
            val end = r.crossings.getOrNull(i + 1)?.m ?: r.length
            if (c.road.isNotEmpty() && c.m >= p.newFork - 1 && c.m < p.newEnd) meters.merge(c.road, end - c.m, Double::plus)
        }
        return meters.maxByOrNull { it.value }?.key.orEmpty()
    }

    private fun toll(old: Route, new: Route, p: Parts): Int {
        fun pays(r: Route, a: Double, b: Double) = r.crossings.any { it.toll && it.m >= a - 1 && it.m < b }
        val was = pays(old, p.fork, p.end)
        val will = pays(new, p.newFork, p.newEnd)
        return if (will == was) 0 else if (will) 1 else -1
    }

    private companion object {
        const val PIECES = 8
        /** Pesi fissi, scelti da noi: non dipendono da nessun tempo di Google. */
        const val SOFT = 1.5
        const val HARD = 4.0
        /** Quante candidate si cronometrano per intero, e quante si confermano. */
        const val TIMED = 6
        const val CONFIRMED = 2
        const val SAME_M = 300.0
        const val START_M = 50.0
        /** Vale la pena di dirlo: almeno 3 minuti e il 5% del tempo che manca. */
        const val GAIN_S = 180.0
        const val GAIN_SHARE = 0.05
    }
}
