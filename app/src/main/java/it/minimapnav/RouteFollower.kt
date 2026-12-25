package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Una posizione del GPS. [heading] in radianti, null se il telefono non lo sa (da fermi). [timeMs] è un orologio che non torna indietro. */
class Fix(val at: LL, val heading: Double?, val speed: Double, val accuracyM: Double, val timeMs: Long)

/**
 * Segue l'auto lungo un percorso: a che punto è, e quando lo ha lasciato. [otherRoad] dice quanto è lontana, in metri, la strada della mappa
 * più vicina che va in una certa direzione: null se non ce n'è o non si sa.
 */
class RouteFollower(val route: Route, private val otherRoad: (LL, Double) -> Double? = { _, _ -> null }) {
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
    /** Ha già toccato la linea. Prima non può averla lasciata: sta ancora uscendo da un parcheggio, oppure se ne va da un'altra parte. */
    var joined = false
        private set
    /** Ci è stata davvero sopra: c'era già quando il percorso è arrivato, o l'ha seguito per un pezzo. Chi lo incrocia soltanto lo tocca e basta. */
    var followed = false
        private set
    private var followedM = 0.0
    private var onAt: LL? = null
    /** Prima di toccare la linea: quanto le è arrivata vicino, e quanta strada ha fatto lontano da lì, alla velocità di chi è già uscito. */
    private var nearestM = Double.MAX_VALUE
    private var roamedM = 0.0
    private var lastAt: LL? = null
    private var doubtSince = -1L
    private var backSince = -1L
    private var besideSince = -1L
    private var lastTime = -1L
    /** Fin quando il GPS è appena tornato dopo una galleria: lì dentro si può aver preso un'altra uscita, e basta poco per dirlo. */
    private var freshUntil = -1L

    private class Match(val m: Double, val aside: Double, val turned: Double)

    fun update(f: Fix) {
        val first = lastTime < 0
        val dt = if (first) 1.0 else ((f.timeMs - lastTime) / 1000.0).coerceIn(0.0, 60.0)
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
        // Al casello le corsie si allontanano molto dalla linea, ma vanno nello stesso verso.
        val gate = route.atGate(m.m)
        val farM = if (gate && m.turned < TURNED) GATE_FAR_M else FAR_M
        if (on) {
            joined = true
            onAt?.let { followedM += Geo.distance(it, f.at) }
            if (first || followedM > FOLLOWED_M) followed = true
            done = m.m
            // Sulla rampa di un'uscita l'auto resta per un po' a pochi metri dalla linea: di sicuro ci sta solo se è molto vicina.
            if (m.aside < SURE_M && (!moving || m.turned < SAME_WAY)) lastOnM = max(lastOnM.takeIf { it - m.m < BACK_M } ?: 0.0, m.m)
        } else {
            followedM = 0.0
            if (!off && m.m > done && m.aside < max(farM, f.accuracyM)) done = m.m
        }
        onAt = if (on) f.at else null

        if (f.accuracyM > POOR_GPS_M) return
        val far = m.aside > max(farM, 2.5 * f.accuracyM)
        val turned = moving && m.aside > max(SURE_M, f.accuracyM) && m.turned > TURNED
        val wrongWay = moving && m.turned > WRONG_WAY
        val elsewhere = !joined && moving && elsewhere(f, m, far)
        if (!off && joined && moving && !gate && beside(f, m)) {
            if (besideSince < 0) besideSince = f.timeMs
            if (f.timeMs - besideSince >= BESIDE_MS) {
                off = true
                backSince = -1L
                return
            }
        } else besideSince = -1L
        if (!off) {
            if (elsewhere || joined && (far || turned || wrongWay)) {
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

    /**
     * L'auto è su un'altra strada che corre accanto alla linea: la rampa di un'uscita, o la complanare di una tangenziale. Restano a meno di
     * [FAR_M] anche per chilometri, e senza la mappa non si distinguerebbero. Vale solo dove si va veloci: in città il GPS sbaglia di più.
     */
    private fun beside(f: Fix, m: Match): Boolean {
        if (m.aside <= max(BESIDE_M, 2.5 * f.accuracyM) || !route.fastAfter(route.crossingAt(m.m))) return false
        val other = otherRoad(f.at, f.heading ?: return false) ?: return false
        return other < ON_OTHER_M && m.aside - other > BETTER_M
    }

    /**
     * Partita da un parcheggio, l'auto non va verso la linea: ha preso un'altra uscita. Chi gira tra le corsie per uscire va piano, e può anche
     * allontanarsi un bel po'. Le corsie non sono tra le strade di [otherRoad]: starci sopra, lontano dalla linea, vuol dire essere usciti.
     */
    private fun elsewhere(f: Fix, m: Match, far: Boolean): Boolean {
        val quick = f.speed > OUTSIDE_MS
        nearestM = min(nearestM, m.aside)
        lastAt?.let { if (quick) roamedM += Geo.distance(it, f.at) }
        lastAt = f.at
        if (!far) {
            // Con un GPS cattivo, chi segue la linea sembra lontano solo ogni tanto.
            roamedM = 0.0
            return false
        }
        if (m.aside - nearestM > max(if (quick) LEAVING_M else LEAVING_SLOW_M, 2.5 * f.accuracyM) || quick && roamedM > ROAMING_M) return true
        val other = otherRoad(f.at, f.heading ?: return false) ?: return false
        return other < ON_OTHER_M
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
        besideSince = -1L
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
        /** Di quanto deve essere più lontana la linea, e più vicina l'altra strada, per dire che si è su quella. Provato su 300 bivi. */
        private const val BESIDE_M = 20.0
        private const val ON_OTHER_M = 8.0
        private const val BETTER_M = 10.0
        private const val BESIDE_MS = 3000L
        /** Metri di fila sulla linea per dire che la si segue: chi la incrocia ne fa meno. */
        private const val FOLLOWED_M = 50.0
        /** Tra le corsie di un parcheggio non si va più forte di così. */
        private const val OUTSIDE_MS = 25 / 3.6
        /** Quanto ci si può allontanare dalla linea prima di averla toccata, e quanta strada si può fare lontano da lì alla velocità di chi è già fuori. */
        private const val LEAVING_M = 40.0
        private const val LEAVING_SLOW_M = 150.0
        private const val ROAMING_M = 200.0
        private const val GATE_FAR_M = 80.0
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

        /** Quanto è lontana da [p] la più vicina delle strade [roads] su cui si può andare nella direzione [heading]. */
        fun nearest(roads: List<Road>, p: LL, heading: Double): Double? {
            var best = Double.MAX_VALUE
            for (r in roads) for (i in 0 until r.points.size - 1) {
                val a = r.points[i]
                val b = r.points[i + 1]
                if (max(a.lat, b.lat) < p.lat - CLOSE_DEG || minOf(a.lat, b.lat) > p.lat + CLOSE_DEG || max(a.lon, b.lon) < p.lon - CLOSE_DEG || minOf(a.lon, b.lon) > p.lon + CLOSE_DEG) continue
                val d = DemoRoute.project(p, a, b).second
                if (d >= best) continue
                val turned = abs(Geo.angleDiff(Geo.bearing(a.lat, a.lon, b.lat, b.lon), heading))
                if (r.forward && turned < SAME_WAY || r.backward && PI - turned < SAME_WAY) best = d
            }
            return best.takeIf { it < Double.MAX_VALUE }
        }

        private const val CLOSE_DEG = 0.0005
    }
}
