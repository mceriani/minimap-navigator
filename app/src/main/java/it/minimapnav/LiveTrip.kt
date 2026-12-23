package it.minimapnav

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Le rotonde qui attorno. Trovarle è la parte lenta di una linea nuova: si cercano solo quando i riquadri cambiano, così dopo un ricalcolo
 * sono già pronte. Si usa da un thread solo.
 */
class RingsAround {
    private var tiles: Set<RoadTile> = emptySet()
    private var rings: List<Ring> = emptyList()

    fun of(here: Collection<RoadTile>): List<Ring> {
        // Contano i riquadri, non il loro nome: uno riscaricato può avere strade diverse. RoadTile si confronta per identità.
        val now = here.toSet()
        if (now != tiles) {
            rings = Roundabouts.find(here.flatMap { it.roads })
            tiles = now
        }
        return rings
    }
}

/**
 * Il pezzo di percorso vero attorno all'auto, pronto da disegnare. Un viaggio può essere lungo centinaia di chilometri: si prepara solo
 * quello che si vede, e si rifà andando avanti ([goodFor]). Si prepara fuori dal thread che disegna.
 *
 * I metri del percorso e quelli della linea non sono gli stessi, perché le rotonde vengono arrotondate: [lineM] passa dagli uni agli altri.
 */
class LiveTrip(val route: Route, done: Double, rings: List<Ring>, drawn: List<DrawnRoad>, lights: List<Double>) : ShownTrip {
    /** A che metro del percorso era l'auto quando è stato preparato. */
    val madeAt = done
    private val from = max(0.0, done - BEHIND_M)
    private val to = min(route.length, done + AHEAD_M)
    /** La linea arriva fino alla destinazione. */
    private val atEnd = to >= route.length

    override val path: List<LL> = Roundabouts.shape(DemoRoute.easeSteps(piece()) { p -> rings.any { Roundabouts.onRing(p, it) } }, rings).path
    override val line = TripLine(path, drawn)
    override val tripM = line.length

    /** I metri della linea ogni [MAP_STEP_M] metri di percorso. */
    private val metres: DoubleArray = run {
        val fine = DemoRoute.steps(path, FINE_M).map { it.first }
        val out = DoubleArray(((to - from) / MAP_STEP_M).toInt() + 1)
        var i = 0
        for (k in 1 until out.size) {
            val p = route.at(from + k * MAP_STEP_M).first
            // Sempre avanti, e più o meno di quanto ci si aspetta: con un'inversione si ripassa dallo stesso punto poco dopo.
            i = (i..min(fine.size - 1, i + REACH)).minByOrNull { Geo.distance(fine[it], p) + abs(it - i - MAP_STEP_M / FINE_M) * NEAR_EXPECTED } ?: i
            out[k] = i * FINE_M
        }
        out
    }
    private val bearings = DemoRoute.mapBearings(path, BEARING_STEP_M)
    private val ahead = ShownAhead(path, tripM)

    /** I semafori di questo pezzo, in metri della linea. */
    override val lights: List<Double> = lights.filter { it in from..to }.map(::lineM)
    /** Le manovre di questo pezzo, in metri della linea. */
    override val plan: List<Maneuver> = route.plan.filter { it.distanceM in from..to }
        .map { m -> lineM(m.distanceM).let { at -> m.copy(distanceM = at, lengthM = lineM(m.distanceM + m.lengthM) - at) } }

    /** Il punto della linea quando l'auto è a [m] metri dall'inizio del percorso. */
    fun lineM(m: Double): Double {
        val x = ((m - from) / MAP_STEP_M).coerceAtLeast(0.0)
        val i = min(x.toInt(), metres.size - 1)
        val next = metres.getOrElse(i + 1) { tripM }
        // L'ultimo pezzetto è più corto degli altri.
        val span = if (i + 1 < metres.size) 1.0 else ((to - from) / MAP_STEP_M - i).coerceAtLeast(1e-6)
        return min(tripM, metres[i] + (next - metres[i]) * min(1.0, (x - i) / span))
    }

    /** Direzione in cui girare la mappa, a [m] metri della linea. */
    fun mapBearing(m: Double): Double {
        val x = (m / BEARING_STEP_M).coerceIn(0.0, bearings.size - 1.0)
        val i = min(x.toInt(), max(0, bearings.size - 2))
        return bearings[i] + (bearings.getOrElse(i + 1) { bearings[i] } - bearings[i]) * (x - i)
    }

    /** Fin dove colorare la linea, vedi [ShownAhead.to]. */
    override fun shownTo(done: Double, aheadM: Double): Double = ahead.to(done, aheadM)

    /** Il punto d'arrivo, se è in questo pezzo. */
    val end: LL? = if (atEnd) path.last() else null

    /** true se va ancora bene quando l'auto è a [done] metri di [r]. */
    fun goodFor(r: Route, done: Double) = r === route && done > madeAt - BEHIND_M / 2 && (atEnd || done < madeAt + REDO_M)

    private fun piece(): List<LL> {
        val a = route.segmentAt(from)
        val b = route.segmentAt(to)
        val out = arrayListOf(route.at(from).first)
        for (p in route.points.subList(a + 1, b + 1) + route.at(to).first) if (p != out.last()) out.add(p)
        // Una linea ha almeno due punti anche se si è già arrivati.
        if (out.size < 2) out.add(route.points.last().let { LL(it.lat + 1e-6, it.lon) })
        return out
    }

    companion object {
        /** Quanta strada preparare dietro e davanti all'auto, e dopo quanti metri rifarla. */
        const val BEHIND_M = 700.0
        const val AHEAD_M = 5000.0
        const val REDO_M = 500.0
        private const val MAP_STEP_M = 10.0
        private const val FINE_M = 1.0
        private const val REACH = 45
        private const val NEAR_EXPECTED = 0.02
        private const val BEARING_STEP_M = 2.0
    }
}
