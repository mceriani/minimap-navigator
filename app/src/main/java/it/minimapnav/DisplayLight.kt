package it.minimapnav

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * La luce del display: piena di giorno, bassa di notte, e piano piano dall'una all'altra al tramonto e all'alba. La decide il sole nel punto in cui si trova
 * l'auto, non un sensore: in galleria e sotto gli alberi non cambia niente.
 *
 * TUTTI I VALORI DI PARTENZA SONO QUI, e vanno tarati in auto.
 */
object DisplayLight {
    /** Da 0 a 100. */
    const val DAY = 100.0
    const val NIGHT = 25.0
    /** Sotto questa il display non si legge più: vale anche con la correzione tutta in meno. */
    const val LEAST = 5.0
    /**
     * Quanti gradi è alto il sole quando la luce comincia a scendere e quando ha finito. A zero tramonta. In Italia vicino al tramonto fa da 8 a 10 gradi l'ora:
     * tre gradi e mezzo sono 20-25 minuti.
     */
    const val STARTS = -1.0
    const val ENDS = -4.5
    /** La correzione scelta da chi guida va da -[STEPS] a [STEPS]. In fondo la luce è [MOST] volte tanto, o tanto meno. */
    const val STEPS = 10
    const val MOST = 4.0

    fun percent(at: LL, utcMs: Long, correction: Int): Int {
        val dark = ((STARTS - sun(at, utcMs)) / (STARTS - ENDS)).coerceIn(0.0, 1.0)
        // A gradini uguali per l'occhio, non per la lampada: se no di sera sembrerebbe spegnersi tutta alla fine.
        val auto = DAY * (NIGHT / DAY).pow(dark)
        return (auto * MOST.pow(correction.coerceIn(-STEPS, STEPS) / STEPS.toDouble())).coerceIn(LEAST, 100.0).roundToInt()
    }

    fun words(correction: Int) = when {
        correction == 0 -> "Automatica: piena di giorno, bassa di notte"
        correction > 0 -> "Automatica, più luminosa di $correction"
        else -> "Automatica, più scura di ${-correction}"
    }

    /** Quanti gradi è alto il sole sull'orizzonte, senza contare l'aria che lo solleva di mezzo grado. Giusto entro un paio di decimi: qui basta. */
    fun sun(at: LL, utcMs: Long): Double {
        // Giorni dal mezzogiorno del primo gennaio 2000.
        val d = utcMs / 86_400_000.0 - 10957.5
        val mean = Math.toRadians(357.529 + 0.98560028 * d)
        val along = Math.toRadians(280.459 + 0.98564736 * d + 1.915 * sin(mean) + 0.020 * sin(2 * mean))
        val tilt = Math.toRadians(23.439 - 0.00000036 * d)
        val high = asin(sin(tilt) * sin(along))
        val right = kotlin.math.atan2(cos(tilt) * sin(along), cos(along))
        val turn = Math.toRadians((18.697374558 + 24.06570982441908 * d).mod(24.0) * 15 + at.lon) - right
        val lat = Math.toRadians(at.lat)
        return Math.toDegrees(asin(sin(lat) * sin(high) + cos(lat) * cos(high) * cos(turn)))
    }
}
