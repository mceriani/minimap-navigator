package it.minimapnav

/**
 * Sulla vista tonda, quando si esce dal percorso, il tasto "strada chiusa" compare da solo per qualche secondo: chi ha trovato la strada
 * chiusa lo dice senza prendere in mano il telefono. Chi ha solo sbagliato non fa niente, il ricalcolo va avanti lo stesso.
 */
class ClosedOffer {
    /** Da che parte dell'auto sta il tasto: -1 a sinistra, 1 a destra, 0 non c'è. Una volta comparso non si sposta, altrimenti il dito lo mancherebbe. */
    var side = 0
        private set
    private var off = false
    private var since = 0L
    private var until = 0L
    private var route = 0
    private var pressed = false
    /** Era già comparso prima di quest'uscita: chi trova chiuso ignora il percorso nuovo ed esce di nuovo. */
    private var kept = false

    /** [off] = l'auto è fuori dal percorso numero [route]. [turn] = la prossima svolta, che il tasto non deve coprire. */
    fun tick(off: Boolean, route: Int, turn: Turn?, timeMs: Long) {
        if (off) {
            if (!this.off) {
                since = timeMs
                this.route = route
                pressed = false
                kept = side != 0
            }
            until = timeMs + SHOWN_MS
            // Il percorso nuovo di solito arriva in un paio di secondi, e dice da che parte si gira: lo si aspetta, ma non troppo.
            // Se c'era già resta dov'è.
            if (timeMs - since < MOST_MS && (kept || timeMs - since >= WAIT_MS)) show(turn) else side = 0
        } else if (this.off) {
            // Rientrata da sola sul percorso di prima: la strada non era chiusa.
            if (route != this.route) show(turn) else if (!kept) side = 0
        } else if (timeMs >= until) side = 0
        this.off = off
    }

    private fun show(turn: Turn?) {
        if (pressed) side = 0 else if (side == 0) side = if (turn != null && turn in LEFT) 1 else -1
    }

    /** Il tasto è stato premuto, questo o quello di sempre. */
    fun taken() {
        pressed = true
        side = 0
    }

    fun reset() {
        off = false
        until = 0L
        side = 0
    }

    private companion object {
        const val WAIT_MS = 3_000L
        const val SHOWN_MS = 12_000L
        /** Senza rete il percorso nuovo può non arrivare per un pezzo: il tasto non resta lì per sempre. */
        const val MOST_MS = 30_000L
        val LEFT = setOf(Turn.LEFT, Turn.SHARP_LEFT, Turn.SLIGHT_LEFT, Turn.UTURN_LEFT, Turn.EXIT_LEFT, Turn.FORK_LEFT)
    }
}
