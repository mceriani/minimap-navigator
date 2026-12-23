package it.minimapnav

/**
 * Quando mostrare la vista inclinata e quando quella dall'alto. Dove i quadrati attorno all'auto non sono pronti si passa dall'alto, e si
 * torna appena lo sono. Per non andare avanti e indietro: si scende solo se manca qualcosa vicino e per un po', si risale solo se è pronto
 * anche più lontano, e dopo essere scesi si aspetta.
 */
class TiltSwitch {
    /** true se tocca alla vista inclinata. Si parte dall'alto, che è pronta subito. */
    var tilted = false
        private set
    private var since = Double.NaN
    private var backAt = Double.NEGATIVE_INFINITY

    /** [now] in secondi. [near]: è pronto tutto attorno all'auto; [far]: è pronto anche più lontano, linea compresa. */
    fun step(now: Double, near: Boolean, far: Boolean): Boolean {
        val change = if (tilted) !near else far && now >= backAt
        if (!change) { since = Double.NaN; return tilted }
        if (since.isNaN()) since = now
        if (now - since < (if (tilted) MISSING_S else READY_S)) return tilted
        since = Double.NaN
        tilted = !tilted
        if (!tilted) backAt = now + REST_S
        return tilted
    }

    companion object {
        /** Fin dove guardare, in metri dall'auto, per scendere e per risalire. */
        const val NEAR_M = 150.0
        const val FAR_M = 600.0
        const val MISSING_S = 1.5
        const val READY_S = 1.0
        const val REST_S = 15.0
    }
}
