package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/** Una posizione del GPS. [heading] in radianti, null se il telefono non lo sa (da fermi). [timeMs] è un orologio che non torna indietro. */
class Fix(val at: LL, val heading: Double?, val speed: Double, val accuracyM: Double, val timeMs: Long)

/** Segue l'auto lungo un percorso: a che punto è, e quando lo ha lasciato. */
class RouteFollower(val route: Route) {
    /** Metri percorsi lungo la linea. */
    var done = 0.0
        private set
    /** Dove l'auto è stata vista l'ultima volta di sicuro sulla linea. Se poi la lascia, il distacco è lì vicino. */
    var lastOnM = 0.0
        private set
    /** Quanto è lontana dalla linea, in metri. */
    var asideM = 0.0
        private set
    /** L'auto ha lasciato il percorso. Torna falso se ci rientra. */
    var off = false
        private set
    /** Ha già toccato la linea: prima non può averla lasciata, sta ancora uscendo da un parcheggio. */
    private var joined = false
    private var doubtSince = -1L
    private var backSince = -1L
    private var lastTime = -1L
    /** Fin quando il GPS è appena tornato dopo una galleria: lì dentro si può aver preso un'altra uscita, e basta poco per dirlo. */
    private var freshUntil = -1L

    private class Match(val m: Double, val aside: Double, val turned: Double)

    fun update(f: Fix) {
        val dt = if (lastTime < 0) 1.0 else ((f.timeMs - lastTime) / 1000.0).coerceIn(0.0, 60.0)
        lastTime = f.timeMs
        // Prima si guarda qui attorno: se la strada ripassa vicino a sé stessa non si salta avanti di chilometri.
        var match = best(f, done - BACK_M, done + max(AHEAD_M, f.speed * dt * 2 + 50))
        if (match == null || match.aside > max(FAR_M, f.accuracyM)) best(f, 0.0, route.length)?.let { all ->
            // Più avanti ci si può arrivare da un'altra strada, ma allora l'auto deve andare nello stesso verso della linea.
            if (match == null || !joined || all.aside < SURE_M && all.turned < SAME_WAY && f.heading != null) match = all
        }
        val m = match ?: return
        asideM = m.aside
        val moving = f.speed > MOVING_MS && f.heading != null
        val on = m.aside < max(SURE_M, f.accuracyM.coerceAtMost(FAR_M)) && (!moving || m.turned < TURNED)
        if (on) {
            joined = true
            done = m.m
            // Sulla rampa di un'uscita l'auto resta per un po' a pochi metri dalla linea: di sicuro ci sta solo se è molto vicina.
            if (m.aside < SURE_M && (!moving || m.turned < SAME_WAY)) lastOnM = max(lastOnM.takeIf { it - m.m < BACK_M } ?: 0.0, m.m)
        } else if (!off && m.m > done && m.aside < max(FAR_M, f.accuracyM)) done = m.m

        if (f.accuracyM > POOR_GPS_M) return
        val far = m.aside > max(FAR_M, 2.5 * f.accuracyM)
        val turned = moving && m.aside > max(SURE_M, f.accuracyM) && m.turned > TURNED
        val wrongWay = moving && m.turned > WRONG_WAY
        if (!off) {
            if (joined && (far || turned || wrongWay)) {
                if (doubtSince < 0) doubtSince = f.timeMs
                if (f.timeMs - doubtSince >= if (f.timeMs < freshUntil && far) FRESH_DOUBT_MS else if (wrongWay && !far) WRONG_WAY_MS else DOUBT_MS) {
                    off = true
                    backSince = -1L
                }
            } else doubtSince = -1L
        } else if (on && m.turned < SAME_WAY) {
            if (backSince < 0) backSince = f.timeMs
            if (f.timeMs - backSince >= DOUBT_MS) {
                off = false
                doubtSince = -1L
            }
        } else backSince = -1L
    }

    /** Il GPS è tornato dopo una galleria. */
    fun gpsBack(timeMs: Long) {
        freshUntil = timeMs + FRESH_MS
    }

    /** Senza GPS, in galleria: l'auto è a [m] metri perché ci dovrebbe essere, non perché si è vista. */
    fun assume(m: Double) {
        done = m.coerceIn(0.0, route.length)
        lastOnM = done
        doubtSince = -1L
    }

    private fun best(f: Fix, from: Double, to: Double): Match? {
        var best: Match? = null
        var score = Double.MAX_VALUE
        var i = route.segmentAt(from.coerceAtLeast(0.0))
        while (i < route.points.size - 1 && route.along[i] <= to) {
            val a = route.points[i]
            val b = route.points[i + 1]
            // Le strade lontane si saltano senza fare il conto: un viaggio lungo ha decine di migliaia di punti.
            if (abs(a.lat - f.at.lat) < NEAR_DEG || abs(b.lat - f.at.lat) < NEAR_DEG || to - from < 1000) {
                val (t, d) = DemoRoute.project(f.at, a, b)
                val turned = if (f.heading == null || f.speed < MOVING_MS) 0.0 else abs(Geo.angleDiff(Geo.bearing(a.lat, a.lon, b.lat, b.lon), f.heading))
                val m = route.along[i] + (route.along[i + 1] - route.along[i]) * t
                // A parità di distanza vince il tratto nel verso giusto e più vicino a dove si era.
                val s = d + (if (turned > TURNED) 20.0 else 0.0) + abs(m - done) * 0.01
                if (s < score) {
                    score = s
                    best = Match(m, d, turned)
                }
            }
            i++
        }
        return best
    }

    companion object {
        /** Di sicuro sulla linea fin qui, di sicuro fuori da qui. */
        const val SURE_M = 12.0
        const val FAR_M = 30.0
        private const val BACK_M = 40.0
        private const val AHEAD_M = 150.0
        private const val NEAR_DEG = 0.02
        /** Con un GPS peggiore di così non si decide niente. */
        const val POOR_GPS_M = 60.0
        const val MOVING_MS = 2.5
        private const val SAME_WAY = PI / 6
        private const val TURNED = PI / 4
        private const val WRONG_WAY = PI * 0.75
        /** Quanto deve durare il dubbio prima di dire che l'auto è altrove: un rimbalzo del GPS passa prima. */
        private const val DOUBT_MS = 3000L
        private const val WRONG_WAY_MS = 5000L
        private const val FRESH_MS = 10_000L
        private const val FRESH_DOUBT_MS = 1000L
    }
}
