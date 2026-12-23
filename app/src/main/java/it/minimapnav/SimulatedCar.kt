package it.minimapnav

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * L'auto di un viaggio simulato: va da sola lungo il percorso, alla velocità che si tiene su ogni strada quando è libera, e rallenta per curve, svolte e
 * rotonde. Al viaggio dà le posizioni come farebbe il GPS: una al secondo, e in galleria nessuna.
 */
class SimulatedCar(from: Fix) {
    /** A che velocità si può andare lungo [route], ogni [STEP_M] metri. Su un viaggio lungo prende un po' di tempo: si prepara mentre si legge il percorso. */
    class Pace(val route: Route) {
        private val limits = DoubleArray((route.length / STEP_M).toInt() + 1)

        init {
            val n = limits.size
            val dir = DoubleArray(n) { route.at(it * STEP_M).second }
            val road = roads()
            for (i in 0 until n) {
                limits[i] = road[i]
                for (k in BEND_STEPS) {
                    val bend = abs(Geo.angleDiff(dir[min(n - 1, i + k)], dir[max(0, i - k)]))
                    if (bend > 1e-3) limits[i] = min(limits[i], sqrt(ASIDE_MS2 * 2 * k * STEP_M / bend))
                }
            }
            // Si frena prima: a ritroso, ogni punto non può essere più veloce di quanto serve per arrivare piano a quello dopo.
            limits[n - 1] = min(limits[n - 1], LAST_MS)
            for (i in n - 2 downTo 0) limits[i] = min(limits[i], sqrt(limits[i + 1] * limits[i + 1] + 2 * BRAKE_MS2 * STEP_M))
        }

        fun at(m: Double) = limits[(m / STEP_M).toInt().coerceIn(0, limits.size - 1)]

        /** La velocità delle strade. Si guarda un pezzo di qualche decina di metri: tra due incroci vicini i secondi del motore dicono poco. */
        private fun roads(): DoubleArray {
            val c = route.crossings
            // I secondi dall'inizio, a ogni passo.
            val time = DoubleArray(limits.size)
            var k = 0
            var before = 0.0
            for (i in time.indices) {
                val m = i * STEP_M
                while (k + 1 < c.size && c[k + 1].m <= m) before += c[k++].seconds
                val end = c.getOrNull(k + 1)?.m ?: route.length
                val part = if (end > c[k].m) ((m - c[k].m) / (end - c[k].m)).coerceIn(0.0, 1.0) else 0.0
                time[i] = before + c[k].seconds * part
            }
            return DoubleArray(time.size) { i ->
                val a = max(0, i - ROAD_STEPS)
                val b = min(time.size - 1, i + ROAD_STEPS)
                val s = time[b] - time[a]
                driven(if (s > 0) (b - a) * STEP_M / s else 0.0)
            }
        }

        /** Il motore dà la media di chi ci passa, soste e attese comprese: chi guida, quando va, va più forte. */
        private fun driven(average: Double): Double {
            val i = SPEEDS.indexOfLast { it.first <= average }
            if (i < 0) return SPEEDS.first().second
            val (a0, v0) = SPEEDS[i]
            val (a1, v1) = SPEEDS.getOrNull(i + 1) ?: return SPEEDS.last().second
            return v0 + (v1 - v0) * (average - a0) / (a1 - a0)
        }
    }

    private var pace: Pace? = null
    private val start = from.at
    /** Metri fatti lungo il percorso, e velocità. */
    var m = 0.0
        private set
    var speed = 0.0
        private set
    private var movedAt = from.timeMs
    private var toldAt = from.timeMs

    /**
     * È arrivato un altro percorso: si passa su quello, dal punto in cui si è. Se intanto l'auto ha superato il bivio va avanti su quello di
     * prima, come farebbe chi guida, e il viaggio se ne accorge da sé.
     */
    fun follow(next: Pace) {
        val old = pace
        if (old == null) {
            pace = next
            m = 0.0
            return
        }
        val here = old.route.at(m).first
        val r = next.route
        var best = Double.MAX_VALUE
        var at = 0.0
        for (i in 0 until r.points.size - 1) {
            if (r.along[i] > LOOK_M) break
            val (t, d) = DemoRoute.project(here, r.points[i], r.points[i + 1])
            if (d < best) {
                best = d
                at = r.along[i] + (r.along[i + 1] - r.along[i]) * t
            }
        }
        if (best > SAME_ROAD_M) return
        pace = next
        m = at
    }

    /** Va avanti fino all'ora [timeMs]. Dà la posizione, se è ora di darne una. */
    fun drive(timeMs: Long): Fix? {
        var left = ((timeMs - movedAt) / 1000.0).coerceIn(0.0, 1.0)
        movedAt = timeMs
        val p = pace
        // A passi brevi anche quando la simulazione va veloce, altrimenti arriverebbe lunga nelle curve.
        while (p != null && left > 0) {
            val dt = min(left, DRIVE_S)
            left -= dt
            val want = p.at(m)
            speed = if (want > speed) min(want, speed + PUSH_MS2 * dt) else max(want, speed - HARD_BRAKE_MS2 * dt)
            m = min(p.route.length, m + speed * dt)
            if (m >= p.route.length) speed = 0.0
        }
        if (timeMs - toldAt < 1000 || p != null && p.route.tunnels.any { m in it }) return null
        toldAt = timeMs
        val (at, dir) = p?.route?.at(m) ?: return Fix(start, null, 0.0, ACCURACY_M, timeMs)
        return Fix(at, dir.takeIf { speed > 0 }, speed, ACCURACY_M, timeMs)
    }

    private companion object {
        const val STEP_M = 5.0
        /** Le curve si misurano su questi passi prima e dopo: pochi per una svolta, di più per una rotonda. Le strade su questi altri. */
        val BEND_STEPS = intArrayOf(2, 4)
        const val ROAD_STEPS = 15
        /** Quanto si sente la curva di lato: a un angolo retto fa 20 km/h. */
        const val ASIDE_MS2 = 2.5
        const val PUSH_MS2 = 1.6
        const val BRAKE_MS2 = 1.6
        const val HARD_BRAKE_MS2 = 4.0
        /**
         * Dalla media di una strada a come ci si va quando è libera: strade private, vie di casa, vie di paese, strade principali di paese, provinciali,
         * superstrade, autostrade. Le medie sono quelle italiane che usa il motore.
         */
        val SPEEDS = listOf(5 to 25, 14 to 35, 19 to 43, 30 to 50, 42 to 65, 48 to 72, 66 to 85, 75 to 95, 88 to 115, 105 to 130)
            .map { (average, driven) -> average / 3.6 to driven / 3.6 }
        const val LAST_MS = 2.0
        const val ACCURACY_M = 4.0
        const val DRIVE_S = 0.2
        /** Il percorso nuovo parte da dove si era alla richiesta: l'auto è poco più avanti. */
        const val LOOK_M = 1500.0
        const val SAME_ROAD_M = 15.0
    }
}
