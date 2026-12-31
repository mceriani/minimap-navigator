package it.minimapnav

import kotlin.math.max
import kotlin.math.min

/** Perché si sta chiedendo un percorso. */
enum class Ask { START, OFF_ROUTE, CLOSED, CHANGED }

/** Quello che succede durante il viaggio, per lo schermo e per la voce. */
interface NavigationListener {
    /** Un percorso nuovo è pronto. Con [closedAnyway] passa lo stesso da una strada segnalata chiusa: non ce n'è un'altra. */
    fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) {}
    /** Il percorso chiesto non è arrivato. Se la risposta manca si riprova da soli; se la richiesta è stata rifiutata no. */
    fun routeFailed(why: Why, ask: Ask) {}
    fun closedNoted(closed: ClosedRoad) {}
    /** La strada chiusa era un'altra: si aggiorna il nome sullo schermo, senza rifare l'avviso. */
    fun closedCorrected(closed: ClosedRoad) {}
    fun gpsLost(inTunnel: Boolean) {}
    fun gpsFound() {}
    fun arrived() {}
}

/** Come sta andando il viaggio in questo momento. */
class Trip(
    val route: Route,
    /** Metri percorsi lungo il percorso, e punto e direzione corrispondenti: è lì che va disegnata l'auto. */
    val done: Double, val at: LL, val heading: Double,
    val speed: Double, val now: Maneuver?, val then: Maneuver?,
    val leftM: Double, val leftS: Double,
    /** L'auto è fuori dal percorso: si disegna dove dice il GPS e non sulla linea. */
    val offRoute: Boolean,
    /** Posizione stimata, senza GPS. */
    val guessed: Boolean,
    /** Fuori dalle gallerie il GPS manca da un po': non si sa dove sia l'auto né a che velocità vada, e distanze e indicazioni sono ferme. */
    val blind: Boolean = false,
    /**
     * Ha lasciato una strada del percorso: è quella che il tasto "strada chiusa" chiuderebbe. Falso per chi esce da un parcheggio da un'altra
     * parte, e per chi è da un po' su una strada che il motore non conosce.
     */
    val leftRoad: Boolean = offRoute,
)

/**
 * Il viaggio verso una destinazione: chiede il percorso, lo segue, lo ricalcola quando l'auto lo lascia, evita le strade segnalate
 * chiuse e va avanti da solo nelle gallerie. Non sa niente di Android: chi lo usa gli passa le posizioni e l'ora, ed esegue le richieste
 * ([ask]) in un altro thread, ridandogli la risposta con [answer] o [failed]. Tutto il resto va chiamato da un thread solo.
 */
class Navigator(
    private val ask: (Int, RouteRequest) -> Unit,
    private val listener: NavigationListener,
    /** I semafori lungo una linea, in metri dall'inizio. */
    private val lightsOn: (List<LL>) -> List<Double> = { emptyList() },
    /** La strada della mappa più vicina a un punto, per una direzione: vedi [RouteFollower]. */
    private val otherRoad: (LL, Double) -> Double? = { _, _ -> null },
) {
    var follower: RouteFollower? = null
        private set
    val route get() = follower?.route
    var destination: LL? = null
        private set
    var tolls = true
        private set
    /** Le strade chiuse segnalate. Ogni pressione del tasto può chiuderne più di una, e "Annulla" le toglie insieme. */
    private val presses = ArrayList<List<ClosedRoad>>()
    private val closed get() = presses.flatten()
    val closedRoads: List<ClosedRoad> get() = closed
    /** Quante volte si può annullare. */
    val closedPresses get() = presses.size
    /** Il percorso che si aspetta, o che si sta per richiedere. Null se non serve niente. */
    val wanted: Ask? get() = asking ?: retry
    private var lights = emptyList<Double>()
    /** La strada lasciata scegliendone una più veloce, e dove finisce: finché non ci si arriva i ricalcoli non devono riportarci lì. */
    private var leaving: Pair<Avoid, LL>? = null

    private var fix: Fix? = null
    /** Ultima direzione conosciuta: da fermi il GPS non la dà. */
    private var heading: Double? = null
    private var speed = 0.0
    private var arrived = false

    // Richiesta in corso.
    private var asking: Ask? = null
    private var number = 0
    private var tries = 0
    private var askedAt = Long.MIN_VALUE / 2
    private var retryAt = -1L
    private var failures = 0
    private var retry: Ask? = null
    /**
     * Quanti ricalcoli di fila hanno dato un percorso che l'auto non ha mai seguito: la strada dov'è il motore non la conosce (appena aperta,
     * porto, cantiere) e insistere darebbe ogni volta una linea sbagliata. Si richiede sempre più di rado, finché non se ne segue uno.
     */
    private var missed = 0

    /**
     * Le strade lasciate che il tasto "strada chiusa" segnalerebbe: la prima e l'ultima. Chi ignora i ricalcoli parla della prima, e
     * contare dall'ultima lo riporterebbe lì. Chi ha sbagliato una svolta e poi trova chiuso parla dell'ultima. Non si sa quale dei due
     * casi sia, e chiuderle entrambe va bene per tutti e due.
     */
    private val left = ArrayList<ClosedRoad>()
    /** Metri sul percorso nuovo dopo cui i distacchi di prima non contano più. */
    private var leftUntilM = Double.MAX_VALUE

    /**
     * Il tasto è stato premuto stando ancora sul percorso, ma forse l'auto era già su una rampa che gli corre accanto. Per un po' si
     * continua a seguire il percorso di allora: se l'auto risulta staccata da prima, la strada chiusa è quella e non quella davanti.
     */
    private class Watch(val follower: RouteFollower, val pressedM: Double, val untilMs: Long, val press: List<ClosedRoad>)
    private var watch: Watch? = null

    private var gpsLost = false

    fun start(to: LL, tolls: Boolean, from: Fix) {
        stop()
        destination = to
        this.tolls = tolls
        see(from)
        request(Ask.START, from.timeMs)
    }

    fun stop() {
        follower = null
        destination = null
        presses.clear()
        leaving = null
        lights = emptyList()
        left.clear()
        watch = null
        // La direzione di un viaggio finito ieri non vale per quello di oggi.
        fix = null
        heading = null
        speed = 0.0
        asking = null
        retry = null
        retryAt = -1L
        failures = 0
        missed = 0
        arrived = false
        gpsLost = false
        // Una risposta ancora in viaggio non deve far ripartire niente.
        number++
    }

    fun setTolls(on: Boolean, timeMs: Long) {
        if (tolls == on) return
        tolls = on
        if (destination != null && !arrived) request(Ask.CHANGED, timeMs)
    }

    /**
     * Il tasto "strada chiusa". Se l'auto ha lasciato il percorso da poco si evita quel percorso dal punto in cui l'ha lasciato, anche se
     * intanto si è già ricalcolato. Se ci sta ancora sopra, si evita la strada davanti. Null se non c'è un percorso.
     */
    fun closeRoad(timeMs: Long): ClosedRoad? {
        val f = follower ?: return null
        if (arrived) return null
        // Fuori dal percorso, con la risposta al tasto ancora in arrivo: è la stessa strada, già segnalata.
        if (f.off && left.isEmpty() && (asking == Ask.CLOSED || retry == Ask.CLOSED)) {
            if (retry != null) request(Ask.CLOSED, timeMs)
            return presses.lastOrNull()?.last()
        }
        val press = left.toList().ifEmpty { listOf(ClosedRoad.ahead(f.route, f.done) ?: return null) }
        // Se dopo il primo distacco si è seguito per un po' il percorso nuovo, la strada trovata chiusa è l'ultima.
        val said = if (press.last().fromM > FOLLOWED_M) press.last() else press.first()
        watch = if (press[0].left) null else Watch(f, f.done, timeMs + WATCH_MS, press)
        presses.add(press)
        left.clear()
        listener.closedNoted(said)
        request(Ask.CLOSED, timeMs)
        return said
    }

    /** Toglie quello che ha segnalato l'ultima pressione del tasto. */
    fun undoClosed(timeMs: Long) {
        val press = presses.removeLastOrNull() ?: return
        watch = null
        // Se poi si preme di nuovo, si parla ancora di quelle.
        if (left.isEmpty()) left.addAll(press.filter { it.left })
        request(Ask.CHANGED, timeMs)
    }

    fun onFix(f: Fix) {
        val follow = follower
        val t = follow?.route?.let { tunnelAt(it, follow.done) }
        // In galleria il telefono a volte inventa posizioni con le antenne dei cellulari: valgono solo quelle precise e vicine alla linea.
        if (follow != null && t != null && f.accuracyM > TUNNEL_ACCURACY_M) return
        see(f)
        if (gpsLost) {
            gpsLost = false
            follow?.gpsBack(f.timeMs)
            listener.gpsFound()
        }
        if (follow == null || arrived) return
        val wasOff = follow.off
        follow.update(f)
        if (leaving?.let { Geo.distance(it.second, f.at) < REJOINED_M } == true) leaving = null
        val r = follow.route
        if (!follow.off) {
            if (wasOff) {
                // È rientrata da sola: né il ricalcolo né il distacco servono più.
                if (asking == Ask.OFF_ROUTE || retry == Ask.OFF_ROUTE) forget()
                left.removeAll { it.isFrom(r) }
            }
            if (follow.done > leftUntilM) left.clear()
        } else {
            // Dopo il tasto si resta fuori dal percorso vecchio finché non arriva quello nuovo: non è un altro distacco.
            // Chi non c'era ancora salito, uscendo da un parcheggio, non ha lasciato nessuna strada.
            if (!wasOff && follow.joined && asking != Ask.CLOSED && retry != Ask.CLOSED) leftAt(r, follow.lastOnM)?.let {
                if (left.size > 1) left.removeAt(1)
                left.add(it)
                leftUntilM = Double.MAX_VALUE
            }
            if (asking == null && retry == null && f.timeMs - askedAt >= gapMs(follow)) request(Ask.OFF_ROUTE, f.timeMs)
        }
        rethink(f)
        // Con un GPS cattivo gli ultimi metri possono sembrare fuori dal percorso: conta anche essere vicini alla fine.
        val leftM = r.length - follow.done
        if (!follow.off && leftM < ARRIVED_M || leftM < NEAR_END_M && Geo.distance(f.at, r.points.last()) < max(ARRIVED_M, f.accuracyM)) arrive()
    }

    /** Quanto deve passare dall'ultima richiesta prima di ricalcolare. */
    private fun gapMs(f: RouteFollower) = if (f.followed || missed < QUICK) MIN_GAP_MS else min(LOST_GAP_MS shl min(missed - QUICK, 8), LOST_GAP_MAX_MS)

    /** Vede se chi ha premuto il tasto "sul percorso" lo aveva in realtà già lasciato, e in quel caso chiude la strada giusta. */
    private fun rethink(f: Fix) {
        val w = watch ?: return
        if (f.timeMs > w.untilMs || w.press !in presses) {
            watch = null
            return
        }
        // Finché non arriva il percorso nuovo è lo stesso che segue il viaggio, già aggiornato.
        if (w.follower !== follower) w.follower.update(f)
        if (!w.follower.off || !w.follower.joined) return
        watch = null
        val c = ClosedRoad.leftAt(w.follower.route, w.follower.lastOnM) ?: return
        // Se si è staccata a un bivio dopo la pressione, sta seguendo il percorso nuovo: va bene così.
        if (c.fromM > w.pressedM + ClosedRoad.TURN_OFF_M) return
        presses[presses.indexOf(w.press)] = listOf(c)
        left.clear()
        if (c.name != w.press[0].name) listener.closedCorrected(c)
        request(Ask.CLOSED, f.timeMs)
    }

    private fun arrive() {
        arrived = true
        asking = null
        retry = null
        number++
        listener.arrived()
    }

    /** La strada lasciata. Dentro una galleria l'uscita presa può essere una qualunque tra l'ultima posizione vera e quella stimata. */
    private fun leftAt(r: Route, lastOnM: Double) =
        if (guessedFromM in 0.0..lastOnM && lastOnM - guessedToM < GUESS_USED_M) ClosedRoad.leftAt(r, max(lastOnM, guessedToM), guessedFromM)
        else ClosedRoad.leftAt(r, lastOnM)

    private fun see(f: Fix) {
        fix = f
        if (f.heading != null && f.speed > RouteFollower.MOVING_MS) heading = f.heading
        // Il GPS a volte dà una velocità sballata per un attimo: la media degli ultimi secondi è quella buona per le gallerie.
        speed += (f.speed - speed) * if (f.speed > speed) 0.4 else 0.6
    }

    /** Va chiamata spesso, anche senza posizioni nuove. Dà lo stato del viaggio, o null se non c'è un percorso. */
    fun tick(timeMs: Long): Trip? {
        retry?.let { if (timeMs >= retryAt) request(it, timeMs) }
        val f = follower ?: return null
        val last = fix ?: return null
        val quiet = timeMs - last.timeMs
        val r = f.route
        var guessed = false
        if (quiet > LOST_MS && !arrived && !f.off) {
            val t = tunnelAt(r, f.done)
            if (t != null) {
                if (!gpsLost) {
                    gpsLost = true
                    listener.gpsLost(true)
                }
                if (guessedAt < last.timeMs) guessedFromM = f.done
                // Avanza da dove si era, alla velocità che si aveva, ma non oltre la fine: lì il GPS deve tornare.
                val dt = (timeMs - max(guessedAt, last.timeMs)).coerceIn(0L, 5000L) / 1000.0
                f.assume(min(f.done + speed * dt, max(f.done, min(t.endInclusive + BEYOND_TUNNEL_M, r.length - ARRIVED_M))))
                guessedToM = f.done
                guessedAt = timeMs
                guessed = true
                // La destinazione è sotto terra: il GPS non torna più.
                if (r.length - f.done < ARRIVED_M + 1) arrive()
            } else if (quiet > LOST_OUTSIDE_MS && !gpsLost) {
                gpsLost = true
                listener.gpsLost(false)
            }
        }
        val blind = quiet > LOST_OUTSIDE_MS && !arrived && (f.off || tunnelAt(r, f.done) == null)
        val (now, then) = Guidance.upcoming(r.plan, f.done)
        val (at, dir) = r.at(f.done)
        return Trip(r, f.done, at, dir, speed, now?.let { counted(it, f.done) }, then, r.length - f.done, r.timeLeft(f.done), f.off, guessed || gpsLost, blind,
            f.off && (f.followed || missed == 0 && (f.joined || left.isNotEmpty())))
    }

    /** Quando si è stimata la posizione l'ultima volta, e il pezzo di percorso fatto senza vedere dove si era. */
    private var guessedAt = Long.MIN_VALUE
    private var guessedFromM = -1.0
    private var guessedToM = -1.0

    private fun counted(m: Maneuver, done: Double) = if (lights.isEmpty()) m else m.copy(lights = TrafficLights.countTo(lights, done, done + m.distanceM))

    /** La galleria in cui si è o in cui si sta per entrare: il GPS spesso si ferma poco prima e torna poco dopo. */
    private fun tunnelAt(r: Route, m: Double) = r.tunnels.firstOrNull { m > it.start - BEFORE_TUNNEL_M && m < it.endInclusive + BEYOND_TUNNEL_M }

    private fun request(why: Ask, timeMs: Long) {
        tries = 0
        send(why, timeMs, emptyList())
    }

    /** Richiede dopo una risposta che non andava bene. */
    private fun again(why: Ask, timeMs: Long, forbid: List<LL> = emptyList()) {
        tries++
        send(why, timeMs, forbid)
    }

    private fun send(why: Ask, timeMs: Long, forbid: List<LL>) {
        val to = destination ?: return
        val from = fix ?: return
        asking = why
        retry = null
        askedAt = timeMs
        number++
        ask(number, requestFrom(from, to, forbid))
    }

    private fun requestFrom(from: Fix, to: LL, forbid: List<LL>) =
        RouteRequest(from.at, heading, to, tolls, closed.flatMap { it.avoid() } + listOfNotNull(leaving?.first), forbid)

    /** La domanda che farebbe un ricalcolo adesso. Null senza una destinazione. */
    fun request(): RouteRequest? = fix?.let { f -> destination?.let { requestFrom(f, it, emptyList()) } }

    /**
     * Passa a una strada già pronta, scelta da chi guida. [leaves] è il pezzo che si lascia, fino a [rejoin]. False se intanto l'auto non è più sul
     * percorso, se ne sta arrivando un altro o se questa strada non parte da qui: allora non cambia niente.
     */
    fun switchTo(r: Route, leaves: Avoid, rejoin: LL): Boolean {
        val f = follower ?: return false
        val from = fix ?: return false
        if (arrived || f.off || wanted != null || closed.any { it.check(r) != ClosedRoad.Check.GOOD }) return false
        val next = RouteFollower(r, otherRoad).also { it.update(from) }
        if (next.off || Geo.distance(r.at(next.done).first, f.route.at(f.done).first) > SAME_PLACE_M) return false
        follower = next
        leaving = leaves to rejoin
        left.clear()
        watch = null
        missed = 0
        guessedFromM = -1.0
        lights = lightsOn(r.points)
        listener.routeReady(r, Ask.CHANGED, false)
        return true
    }

    /** La rete è tornata: si riprova subito, senza aspettare. */
    fun retryNow(timeMs: Long) {
        retry?.let { request(it, timeMs) }
    }

    private fun forget() {
        asking = null
        retry = null
        number++
    }

    /** La risposta alla richiesta [id]. Quelle vecchie non contano più. */
    fun answer(id: Int, r: Route, timeMs: Long) {
        val why = asking
        if (id != number || why == null) return
        val checks = closed.map { it to it.check(r) }
        val through = checks.filter { it.second == ClosedRoad.Check.THROUGH }.map { it.first }
        if (tries < MAX_TRIES) {
            val returning = checks.filter { it.second == ClosedRoad.Check.BACK_TO_GATE }.map { it.first }
            if (through.any { it.extend() }) return again(why, timeMs)
            // O il motore non conosce i pesi, o non c'è altra strada: con il divieto secco si vede quale delle due.
            if (through.isNotEmpty()) return again(why, timeMs, through.flatMap { it.middles() }.takeLast(FORBID_MAX))
            if (returning.isNotEmpty()) {
                returning.forEach { it.blockReturn(r) }
                return again(why, timeMs)
            }
        }
        asking = null
        failures = 0
        guessedFromM = -1.0
        if (why == Ask.OFF_ROUTE) missed = if (follower?.followed == false) missed + 1 else 0
        follower = RouteFollower(r, otherRoad).also { f -> fix?.let { f.update(it) } }
        // Il distacco conta finché il percorso nuovo ripassa dalla strada lasciata, e in ogni caso per un pezzo: chi preme il tasto
        // subito dopo parla di quella. Se intanto si è rientrati più avanti, il tasto riguarda di nuovo la strada davanti.
        leftUntilM = left.maxOfOrNull { max(it.lastUse(r), min(it.rejoins(r) ?: LEFT_MEMORY_M, LEFT_MEMORY_M)) } ?: Double.MAX_VALUE
        lights = lightsOn(r.points)
        listener.routeReady(r, why, through.isNotEmpty())
    }

    fun failed(id: Int, why: Why, timeMs: Long) {
        val what = asking
        if (id != number || what == null) return
        // Il divieto secco può non lasciare strade: allora si torna al peso, che ne trova sempre una.
        if (why == Why.NO_ROUTE && tries in 1 until MAX_TRIES) {
            tries = MAX_TRIES
            return send(what, timeMs, emptyList())
        }
        asking = null
        failures++
        listener.routeFailed(why, what)
        if (why == Why.NO_ANSWER) {
            retry = what
            retryAt = timeMs + min(RETRY_MAX_MS, 5_000L * failures)
        } else askedAt = timeMs + NO_ROUTE_PAUSE_MS
    }

    companion object {
        /** Tra due ricalcoli: il server pubblico va usato con misura, e cambiare idea ogni secondo confonde chi guida. */
        private const val MIN_GAP_MS = 5_000L
        /** Dopo questi percorsi mai seguiti si aspettano 15 secondi, poi 30, poi sempre 60. */
        private const val QUICK = 2
        private const val LOST_GAP_MS = 15_000L
        private const val LOST_GAP_MAX_MS = 60_000L
        /** Senza rete si riprova almeno ogni tanto così, anche se il telefono non avvisa che è tornata. */
        private const val RETRY_MAX_MS = 15_000L
        private const val NO_ROUTE_PAUSE_MS = 30_000L
        /** Dopo questi metri su un percorso nuovo che non ripassa dalla strada lasciata, il tasto riguarda la strada davanti. */
        const val LEFT_MEMORY_M = 3000.0
        /** Seguito un percorso nuovo per questi metri, il distacco dopo è una faccenda diversa. */
        private const val FOLLOWED_M = 300.0
        private const val WATCH_MS = 60_000L
        private const val ARRIVED_M = 25.0
        private const val NEAR_END_M = 100.0
        private const val LOST_MS = 1_800L
        private const val LOST_OUTSIDE_MS = 5_000L
        private const val BEFORE_TUNNEL_M = 100.0
        private const val BEYOND_TUNNEL_M = 200.0
        /** Dopo questi metri visti dal GPS fuori dalla galleria, il distacco non è avvenuto lì dentro. */
        private const val GUESS_USED_M = 30.0
        private const val TUNNEL_ACCURACY_M = 35.0
        private const val MAX_TRIES = 4
        private const val FORBID_MAX = 40
        private const val REJOINED_M = 60.0
        private const val SAME_PLACE_M = 30.0
    }
}
