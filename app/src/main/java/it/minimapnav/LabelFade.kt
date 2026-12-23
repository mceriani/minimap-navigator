package it.minimapnav

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Come si spengono e si riaccendono le frecce dei sensi unici e i semafori sul percorso accanto alle scritte. Si spengono subito, ma
 * tornano solo dopo [waitS] secondi passati lontano da tutte le scritte: quando l'auto gira o cambia lo zoom, un disegno che sfiora un
 * riquadro lampeggerebbe.
 */
class LabelFade(private val waitS: Double) {
    private class State(var seen: Double, var clearS: Double)
    private var states = HashMap<Any, State>()

    /** [keys]: quello che distingue ogni disegno, di solito il suo punto sulla mappa. [targets]: quanto si vedrebbe per la sua posizione ([near]). [dt]: secondi passati. */
    fun step(keys: List<Any>, targets: List<Double>, dt: Double): List<Double> {
        val now = HashMap<Any, State>(keys.size * 2)
        val out = keys.indices.map { i ->
            val target = targets[i]
            val s = states[keys[i]]?.also { s ->
                s.clearS = if (target == 1.0) s.clearS + dt else 0.0
                if (target < s.seen) s.seen = maxOf(target, s.seen - dt / OFF_S)
                else if (s.clearS >= waitS) s.seen = minOf(1.0, s.seen + dt / ON_S)
            } ?: State(target, if (target == 1.0) waitS else 0.0)
            now[keys[i]] = s
            (s.seen * 10).roundToInt() / 10.0
        }
        states = now
        return out
    }

    companion object {
        private const val OFF_S = 0.15
        private const val ON_S = 0.4
        /** Quanto manca, in dp, dal bordo di una scritta perché il disegno sparisca del tutto e perché si veda intero. */
        private const val GONE_DP = 4.0
        private const val FULL_DP = 12.0
        private const val M_PER_DEG = 111_320.0

        /** Quanto si vede un disegno che ha il bordo a [dp] dalla scritta più vicina, da 0 a 1 a passi di un decimo. */
        fun near(dp: Double): Double = (((dp - GONE_DP) / (FULL_DP - GONE_DP)).coerceIn(0.0, 1.0) * 10).roundToInt() / 10.0

        /** Dove sta [p] sullo schermo rispetto all'auto, in dp: a destra e in basso. [heading]: la direzione verso l'alto, in radianti. */
        fun onScreen(p: LL, car: LL, heading: Double, metersPerDp: Double): Pair<Double, Double> {
            val east = (p.lon - car.lon) * cos(Math.toRadians(car.lat)) * M_PER_DEG / metersPerDp
            val north = (p.lat - car.lat) * M_PER_DEG / metersPerDp
            return east * cos(heading) - north * sin(heading) to -(east * sin(heading) + north * cos(heading))
        }
    }
}
