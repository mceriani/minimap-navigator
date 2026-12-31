package it.minimapnav

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Un pezzo del nostro percorso, da [from] a [to] metri: i nostri secondi, quelli cronometrati, e se la strada cronometrata è proprio la nostra. */
class Stretch(val from: Double, val to: Double, val ours: Double, val theirs: LegTime, val same: Boolean) {
    val queueS get() = max(0.0, theirs.seconds - theirs.freeSeconds)
}

/** Quanto ci vuole adesso per un percorso: dove Google passa dalla nostra strada valgono i suoi secondi, dove passa altrove i nostri. */
class Measured(val stretches: List<Stretch>) {
    val seconds = stretches.sumOf { if (it.same) it.theirs.seconds else it.ours }
    /** Coda già contata in [seconds], e coda vista dove Google passa altrove: lì può essere sulla nostra strada oppure no. */
    val queueS = stretches.sumOf { if (it.same) it.queueS else 0.0 }
    val lostQueueS = stretches.sumOf { if (it.same) 0.0 else it.queueS }
    /** Quanta parte dei nostri secondi Google non ha cronometrato. */
    val lostShare = stretches.sumOf { it.ours }.let { all -> if (all <= 0) 0.0 else stretches.sumOf { if (it.same) 0.0 else it.ours } / all }
    /** Almeno un pezzo ha i secondi di Google. */
    val google = stretches.any { it.same }
    /**
     * Il tempo che darebbe Google per la nostra strada, all'incirca: per scegliere che cosa vale la pena di guardare meglio. Dove passa altrove il suo
     * giro può essere molto più lungo, e non dice niente della nostra: lì vale il nostro tempo più la coda che vede.
     */
    val aboutS = stretches.sumOf { if (it.same) it.theirs.seconds else min(it.theirs.seconds, it.ours + it.queueS) }
    /** Il meno e il più che può volerci, dove non si sa di chi fidarsi. */
    val leastS = stretches.sumOf { if (it.same) it.theirs.seconds else min(it.ours, it.theirs.seconds) }
    val mostS = stretches.sumOf { if (it.same) it.theirs.seconds else max(it.ours, it.theirs.seconds) }
}

/**
 * Cronometra un percorso a pezzi. Una richiesta con alcuni punti che dividono la strada dà i tempi e la linea di ogni pezzo, e ogni pezzo si controlla
 * da solo. Quelli che non combaciano si chiedono una seconda volta, tagliati più fini: così resta fuori solo il punto dove Google passa davvero
 * altrove. Al massimo due richieste.
 */
object Stretches {
    private const val PIECES = 12
    private const val PIECE_M = 400.0
    private const val FINE_M = 150.0
    /** Un punto più vicino di così a un incrocio può finire sull'altra strada. */
    private const val CLEAR_M = 20.0

    /** Prima di ogni richiesta guarda [stopped]: se la prima non parte è un errore, se non parte la seconda vale quello che si sa già. */
    @Throws(TrafficFailure::class)
    fun measure(route: Route, from: Double, to: Double, clock: TrafficClock, stopped: () -> Boolean): Measured {
        val spots = spots(route, from, to)
        val cuts = divide(from, to, spots, PIECES, PIECE_M)
        var all = ask(route, listOf(from) + cuts + to, passing(route, from, to, cuts, GoogleRoutes.BETWEEN_MAX - cuts.size), clock, stopped)
        val lost = all.filter { !it.same }
        if (lost.isEmpty()) return Measured(all)
        val a = lost.first().from
        val b = lost.last().to
        val inside = all.filter { it.from >= a && it.to <= b }
        val room = GoogleRoutes.BETWEEN_MAX - inside.size
        // Dentro i pezzi persi solo divisioni fini, senza punti di passaggio: spesso sono loro a deviare.
        val fine = lost.flatMap { divide(it.from, it.to, spots, max(2, room / lost.size), FINE_M) }
        val bounds = (inside.map { it.from } + b + fine).distinct().sorted()
        val free = max(0, GoogleRoutes.BETWEEN_MAX - (bounds.size - 2))
        val pass = inside.filter { it.same }.flatMap { s -> passing(route, s.from, s.to, emptyList(), 4).filter { it > s.from + NEAR_CUT_M && it < s.to - NEAR_CUT_M } }.take(free)
        val again = try { ask(route, bounds, pass, clock, stopped) } catch (e: TrafficFailure) {
            // Quello che si sa già vale lo stesso, ma se la chiave non va o le richieste sono finite chi chiama lo deve sapere.
            if (e.why != TrafficFailure.Why.MISSED && e.why != TrafficFailure.Why.STOPPED) throw e
            return Measured(all)
        }
        val good = inside.filter { it.same }
        all = (all - inside.toSet() + good + again.filter { n -> good.none { it.from <= n.from && n.to <= it.to } }).sortedBy { it.from }
        return Measured(all)
    }

    /**
     * La misura di tutta la strada nuova, senza chiedere altro: [go] è il suo pezzo diverso, e il resto è in comune con la vecchia, già misurata in [now]. Quando un
     * pezzo di [now] è in comune solo in parte, si toglie la parte che si lascia, che sta in [stay]: la misura della vecchia [old] da [fork] a [end] metri. Dove uno
     * dei due non è cronometrato, quello che resta vale come non misurato.
     */
    fun joined(old: Route, now: Measured, fork: Double, end: Double, stay: Measured, go: Measured): Measured {
        fun ours(a: Double, b: Double) = old.timeLeft(a) - old.timeLeft(b)
        return Measured(go.stretches + now.stretches.mapNotNull { s ->
            val a = max(s.from, fork)
            val b = min(s.to, end)
            if (a >= b) return@mapNotNull s
            val left = s.ours - ours(a, b)
            if (left < 1) return@mapNotNull null
            var seconds = s.theirs.seconds
            var free = s.theirs.freeSeconds
            var same = s.same
            for (t in stay.stretches) {
                val x = max(a, t.from)
                val y = min(b, t.to)
                if (x >= y || t.ours <= 0) continue
                val part = ours(x, y) / t.ours
                seconds -= t.theirs.seconds * part
                free -= t.theirs.freeSeconds * part
                same = same && t.same
            }
            free = max(0.0, free)
            Stretch(s.from, s.to, left, LegTime(max(free, seconds), free, emptyList()), same)
        })
    }

    /** Una richiesta sola e senza controlli, per sfoltire le candidate. Null se non risponde. */
    @Throws(TrafficFailure::class)
    fun rough(route: Route, clock: TrafficClock): Double? {
        val pass = passing(route, 0.0, route.length, emptyList(), 23).map { it to true }
        val stops = (listOf(0.0 to false) + pass + (route.length to false)).map { (m, via) -> route.at(m).let { (p, dir) -> Stop(p, dir, via) } }
        return try { clock.times(stops, true).sumOf { it.seconds } } catch (e: TrafficFailure) { if (e.why == TrafficFailure.Why.MISSED) null else throw e }
    }

    private fun ask(route: Route, bounds: List<Double>, pass: List<Double>, clock: TrafficClock, stopped: () -> Boolean): List<Stretch> {
        if (stopped()) throw TrafficFailure(TrafficFailure.Why.STOPPED, "")
        val stops = (bounds.map { it to false } + pass.map { it to true }).sortedBy { it.first }.map { (m, via) -> route.at(m).let { (p, dir) -> Stop(p, dir, via) } }
        val times = clock.times(stops, true)
        return bounds.zipWithNext().zip(times) { (a, b), t ->
            Stretch(a, b, route.timeLeft(a) - route.timeLeft(b), t, Lines.same(piece(route, a, b), t.points))
        }
    }

    fun piece(r: Route, a: Double, b: Double): List<LL> {
        val out = arrayListOf(r.at(a).first)
        var i = r.segmentAt(a) + 1
        while (i < r.points.size && r.along[i] < b) { if (r.along[i] > a) out.add(r.points[i]); i++ }
        out.add(r.at(b).first)
        return out
    }

    private class Spot(val m: Double, val clear: Double)

    /** I punti lontani dagli incroci e dalle gallerie, dove si può dividere la strada. */
    private fun spots(r: Route, from: Double, to: Double): List<Spot> {
        val at = (listOf(from) + r.crossings.map { it.m }.filter { it > from && it < to } + to).distinct()
        return at.zipWithNext().flatMap { (a, b) ->
            val n = max(1, ((b - a) / 100).toInt())
            (1..n).map { a + (b - a) * (it - 0.5) / n }.map { Spot(it, min(min(it - a, b - it), 60.0)) }
        }.filter { s -> s.clear >= CLEAR_M && r.tunnels.none { s.m > it.start - 100 && s.m < it.endInclusive + 100 } }
    }

    /** Dove dividere: il più vicino possibile alle parti uguali, ma lontano dagli incroci. */
    private fun divide(from: Double, to: Double, spots: List<Spot>, pieces: Int, shortest: Double): List<Double> {
        val n = min(pieces, max(1, ((to - from) / shortest / 2).toInt()))
        val wide = (to - from) / n
        val out = ArrayList<Double>()
        for (i in 1 until n) {
            val want = from + wide * i
            val best = spots.filter { abs(it.m - want) < wide * 0.45 && it.m >= from + shortest && it.m <= to - shortest }
                .maxByOrNull { it.clear - 30 * abs(it.m - want) / wide }?.m ?: continue
            if (out.isEmpty() || best - out.last() >= shortest) out.add(best)
        }
        return out
    }

    private const val NEAR_CUT_M = 100.0

    /** Punti di passaggio nel resto della strada: in ognuna delle [count] parti uguali, il centro del tratto più lungo senza incroci. */
    private fun passing(r: Route, from: Double, to: Double, cuts: List<Double>, count: Int): List<Double> {
        val at = (listOf(from) + r.crossings.map { it.m }.filter { it > from && it < to } + to).distinct()
        val gaps = at.zipWithNext()
        return (0 until count).mapNotNull { k ->
            val a = from + (to - from) * k / count
            val b = from + (to - from) * (k + 1) / count
            gaps.filter { it.second > a && it.first < b }.map { max(it.first, a) to min(it.second, b) }.maxByOrNull { it.second - it.first }
                ?.takeIf { it.second - it.first > 5 }?.let { (it.first + it.second) / 2 }
        }.filter { m -> cuts.all { abs(it - m) > NEAR_CUT_M } }
    }
}

/** Confronta due linee disegnate da mappe diverse: gli stessi posti possono distare qualche metro. */
object Lines {
    /** Metri di lato entro cui è la stessa strada. */
    private const val WIDE_M = 30.0
    /** La deviazione più lunga che si accetta, e quanta strada diversa in tutto. */
    private const val DETOUR_M = 300.0
    private const val SHARE = 0.03
    private const val LEAST_M = 100.0
    /** Un ritorno sulla linea più corto di così non spezza la deviazione. */
    private const val BACK_M = 100.0

    /** Metri di una linea lontani dall'altra: in tutto, e il pezzo più lungo. */
    class Apart(val total: Double, val longest: Double)

    fun length(l: List<LL>) = (1 until l.size).sumOf { Geo.distance(l[it - 1], l[it]) }

    /**
     * [theirs] è la strada [ours]. Conta anche la lunghezza: chi va avanti, inverte e torna indietro passa dagli stessi posti, ma fa più metri.
     */
    fun same(ours: List<LL>, theirs: List<LL>): Boolean {
        if (theirs.size < 2) return false
        val long = length(ours)
        val most = max(LEAST_M, SHARE * long)
        if (abs(length(theirs) - long) >= most) return false
        val a = apart(ours, theirs)
        return a.longest < DETOUR_M && a.total < most
    }

    /** Lo scarto peggiore nei due versi. */
    fun apart(a: List<LL>, b: List<LL>): Apart {
        val x = away(a, b)
        val y = away(b, a)
        return Apart(max(x.total, y.total), max(x.longest, y.longest))
    }

    private fun away(a: List<LL>, b: List<LL>): Apart {
        val near = Near(b)
        var total = 0.0
        var longest = 0.0
        var run = 0.0
        var back = Double.MAX_VALUE
        var last: LL? = null
        for (p in dense(a, 40.0)) {
            val d = last?.let { Geo.distance(it, p) } ?: 0.0
            last = p
            if (p in near) back += d else {
                run = (if (back < BACK_M) run + back else 0.0) + d
                back = 0.0
                total += d
                longest = max(longest, run)
            }
        }
        return Apart(total, longest)
    }

    private fun dense(l: List<LL>, step: Double): List<LL> {
        val out = arrayListOf(l[0])
        for ((a, b) in l.zipWithNext()) {
            val n = max(1, (Geo.distance(a, b) / step).toInt())
            for (k in 1..n) out.add(LL(a.lat + (b.lat - a.lat) * k / n, a.lon + (b.lon - a.lon) * k / n))
        }
        return out
    }

    /** I punti di una linea divisi in quadretti, per sapere in fretta se un altro ci passa vicino. */
    private class Near(l: List<LL>) {
        private val wide = Math.cos(Math.toRadians(l[0].lat))
        private val cells = HashMap<Long, ArrayList<LL>>()

        init { for (p in dense(l, 15.0)) cells.getOrPut(key(row(p), column(p))) { ArrayList() }.add(p) }

        private fun row(p: LL) = Math.floor(p.lat * M / WIDE_M).toLong()
        private fun column(p: LL) = Math.floor(p.lon * M * wide / WIDE_M).toLong()
        private fun key(r: Long, c: Long) = r * 10_000_000L + c

        operator fun contains(p: LL): Boolean {
            val r = row(p)
            val c = column(p)
            for (i in r - 1..r + 1) for (j in c - 1..c + 1) if (cells[key(i, j)]?.any { Geo.distance(it, p) < WIDE_M } == true) return true
            return false
        }

        private companion object { const val M = 111_195.0 }
    }
}
