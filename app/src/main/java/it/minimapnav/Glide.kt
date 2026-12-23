package it.minimapnav

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Fa scorrere l'auto lungo il percorso tra una posizione del GPS e l'altra: le posizioni arrivano una volta al secondo, lo schermo si
 * ridisegna sessanta. Rallenta o accelera un po' per ritrovarsi dove dice il GPS, e non torna indietro per un errore di pochi metri.
 */
class Glide {
    /** Metri dall'inizio del percorso. */
    var m = 0.0
        private set

    /** Su un altro percorso, o ripreso dopo un po': ci si va di colpo. */
    fun reset(at: Double) {
        m = at
    }

    /** Un passo di [dt] secondi. L'auto era a [seenM] metri [ago] secondi fa, e va a [speed] metri al secondo. */
    fun step(seenM: Double, ago: Double, speed: Double, dt: Double): Double {
        // Senza notizie per più di qualche secondo non si va avanti a caso.
        val target = seenM + speed * ago.coerceIn(0.0, MAX_AGO_S)
        val off = target - m
        if (abs(off) > JUMP_M) {
            m = target
            return m
        }
        val pull = off * (1 - exp(-dt * PULL))
        m += if (off < -BACK_M) pull else max(0.0, (if (ago < MAX_AGO_S) speed * dt else 0.0) + pull)
        return m
    }

    companion object {
        private const val MAX_AGO_S = 3.0
        private const val PULL = 1.5
        private const val JUMP_M = 250.0
        /** Fermi a un semaforo il GPS può andare indietro di qualche metro: sotto questa misura si aspetta. */
        private const val BACK_M = 15.0

        /** Quanto resta, dopo [dt] secondi, di uno spostamento di lato che va sparendo. */
        fun fade(dt: Double) = min(1.0, exp(-dt * 3))
    }
}
