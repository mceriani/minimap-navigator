package it.minimapnav

import kotlin.math.abs
import kotlin.math.sin

/** Il viaggio come si disegna sulla mappa: tutto, nella simulazione, o il pezzo attorno all'auto, in quello vero. */
interface ShownTrip {
    /** Da dove passa, con le rotonde arrotondate. */
    val path: List<LL>
    /** La stessa linea, tonda, come si disegna. */
    val line: TripLine
    /** Metri di [line] a cui finisce, anche se la linea è più lunga. */
    val tripM: Double
    /** Semafori e manovre, in metri di [line]. */
    val lights: List<Double>
    val plan: List<Maneuver>

    /** Fin dove colorare la linea quando l'auto è a [done] metri, vedi [ShownAhead.to]. */
    fun shownTo(done: Double, aheadM: Double): Double
}

/** Quanta linea colorare davanti all'auto. */
class ShownAhead(path: List<LL>, private val length: Double) {
    /** La linea a passi regolari, ognuno con la sua direzione: serve a vedere se ripassa sulla stessa strada. */
    private val track: List<Pair<LL, Double>> = DemoRoute.steps(path, STEP_M)
    private var shownFrom = Double.NEGATIVE_INFINITY
    private var shownEnd = 0.0

    /**
     * Fin dove colorare la linea quando l'auto è a [done] metri: [aheadM] più avanti, o prima se il viaggio ripassa sulla strada appena
     * fatta. Altrimenti quella, che non deve essere colorato, lo sarebbe di nuovo.
     */
    fun to(done: Double, aheadM: Double): Double {
        if (done - shownFrom in 0.0..STEP_M) return shownEnd
        shownFrom = done
        val end = minOf(length, done + aheadM)
        shownEnd = end
        val now = (done / STEP_M).toInt()
        val heading = track.getOrNull(now)?.second ?: return end
        val past = track.subList((now - BEHIND_STEPS).coerceIn(0, track.size), now)
        // Dopo una svolta la strada fatta non è più alle spalle ma di fianco: se ci si torna presto va colorata, se manca molto no.
        val behind = past.takeLastWhile { abs(Geo.angleDiff(it.second, heading)) < STILL_BEHIND }
        val last = (end / STEP_M).toInt().coerceAtMost(track.size - 1)
        // Un incrocio attraversato di traverso non conta: deve essere la stessa strada, in un verso o nell'altro.
        val back = (now + 2..last).firstOrNull { k ->
            val (p, dir) = track[k]
            (if (k - now > SOON_STEPS) past else behind).any { (q, was) ->
                abs(p.lat - q.lat) < 1e-4 && Geo.distance(p.lat, p.lon, q.lat, q.lon) < SAME_ROAD_M && abs(sin(dir - was)) < 0.5
            }
        }
        if (back != null) shownEnd = back * STEP_M
        return shownEnd
    }

    private companion object {
        const val STEP_M = 10.0
        /** Quanta strada già fatta può ancora vedersi dietro l'auto, in passi, ed entro quanti metri è la stessa strada. */
        const val BEHIND_STEPS = 60
        const val SAME_ROAD_M = 7.0
        /** Entro quanti passi si torna presto su una strada già fatta. */
        const val SOON_STEPS = 80
        /** Quanto può essere girata, in radianti, una strada già fatta che sta ancora dietro l'auto. */
        const val STILL_BEHIND = 1.0
    }
}
