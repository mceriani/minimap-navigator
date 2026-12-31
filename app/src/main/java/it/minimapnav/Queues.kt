package it.minimapnav

/**
 * Che cosa sa l'ora di arrivo delle code, e come lo si scrive. Parole e colori del traffico stanno solo qui; dove si mettono lo decidono [HudView]
 * (dialArrival nel cerchio, queueRow a tutto schermo) e [DisplayHud] per il display rotondo.
 *
 * Colore dell'ora e avviso sono indipendenti. L'ora è rossa se conta almeno 5 minuti di coda ([late]): può essere rossa anche quando si è
 * anticipata. L'avviso ([note]) dice che cosa l'ora non conta, in rosso se lì una coda si vede ([alert]). Mai scrivere "senza traffico": si
 * leggerebbe "la strada è libera".
 */
enum class Queues(
    /** Almeno una parte dei minuti è di Google: la scritta è obbligatoria, mai tradotta né abbreviata. */
    val google: Boolean,
    val late: Boolean, val note: String, val alert: Boolean,
) {
    /** Traffico spento: tutto come senza. */
    OFF(false, false, "", false),
    LATE(true, true, "", false),
    LATE_MORE(true, true, "forse altra coda", true),
    LATE_PART(true, true, "code contate in parte", false),
    FREE(true, false, "", false),
    FREE_MAYBE(true, false, "possibile coda", true),
    FREE_PART(true, false, "code contate in parte", false),
    MAYBE(false, false, "possibile coda", true),
    MISSING(false, false, "code non contate", false);

    /** Anche "possibile coda" senza minuti di Google nell'ora viene da lui, e va detto. */
    val label get() = if (google || alert) GOOGLE else ""
    val between get() = if (label.isNotEmpty() && note.isNotEmpty()) "  ·  " else ""
    /** L'avviso dove lo spazio è poco: nel cerchio con le barre, tra la velocità e i chilometri. */
    val brief get() = note.replace("code contate", "code")
    val red get() = late || alert

    companion object {
        const val GOOGLE = "Google Maps"
        /** Più chiaro del rosso del cartello, per leggersi sul nero. */
        val RED = 0xffff5b4d.toInt()

        /** [m] = l'ultima misura della strada, null se non c'è. [wasLate] = l'ora era già rossa: torna bianca solo quando la coda è quasi finita. */
        fun of(m: Measured?, wasLate: Boolean): Queues {
            if (m == null) return MISSING
            val late = m.queueS >= if (wasLate) LATE_OFF_S else LATE_S
            return when {
                m.lostQueueS >= LATE_S -> if (late) LATE_MORE else if (m.google) FREE_MAYBE else MAYBE
                !m.google -> MISSING
                m.lostShare > PART -> if (late) LATE_PART else FREE_PART
                else -> if (late) LATE else FREE
            }
        }

        private const val LATE_S = 300.0
        private const val LATE_OFF_S = 180.0
        private const val PART = 0.05
    }
}
