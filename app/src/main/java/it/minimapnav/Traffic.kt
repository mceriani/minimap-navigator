package it.minimapnav

import kotlin.math.max

/**
 * Il traffico durante un viaggio: ogni tanto fa cronometrare la strada che manca, così l'ora di arrivo conta le code, e cerca una strada più veloce
 * da proporre. Spento finché chi guida non lo accende. Non sa niente di Android, e si usa da un thread solo: i lavori lunghi li fa fare a [work], che
 * torna con [back].
 *
 * I minuti di Google stanno solo qui, in memoria: ognuno sostituisce il precedente, vale al massimo [KEEP_MS] e sparisce con il viaggio.
 */
class Traffic(private val clock: TrafficClock, private val engine: (RouteRequest) -> Route?, private val left: () -> Int,
              private val work: (() -> Unit) -> Unit, private val back: (() -> Unit) -> Unit,
              private val lightsOn: (List<LL>) -> List<Double> = { emptyList() }) {
    /** Quello che serve sapere del viaggio. */
    interface Ride {
        val tolls: Boolean
        /** Sta aspettando un percorso, che viene prima di tutto. */
        val busy: Boolean
        /** La richiesta che farebbe un ricalcolo adesso. Null se non si può. */
        fun request(): RouteRequest?
        /** Riconosce le strade che passano da una segnalata chiusa: lo si usa da un altro thread. Null se non ce ne sono. */
        fun closed(): ((Route) -> Boolean)?
    }

    var on = false
        set(v) {
            if (field == v) return
            field = v
            trouble = ""
            clear()
            searchAt = 0L
        }
    /** Perché il traffico non arriva, per il menu. Vuoto se va tutto bene. */
    var trouble = ""
        private set
    /** Che cosa sa l'ora di arrivo delle code. */
    var queues = Queues.OFF
        private set
    /** La strada più veloce da proporre adesso. */
    var offer: FasterRoute? = null
        private set
    private var offerUntil = 0L
    /** Quando è stata cronometrata [offer]. */
    private var offerAt = 0L
    /** La proposta appena accettata, finché non diventa il percorso. */
    private var accepted: FasterRoute? = null

    private var route: Route? = null
    private var measured: Measured? = null
    /** Quando è arrivata l'ultima misura, l'ora di arrivo che ne viene, e quanto mancava allora secondo noi. */
    private var measuredAt = 0L
    private var arrivalAt = 0L
    private var oursThen = 0.0
    private var askedAt = NEVER
    private var nextAt = 0L
    private var searchAt = 0L
    /** Con quanta differenza si è già cercato senza trovare, e quanto guadagnava la strada già rifiutata. */
    private var searchedS: Double? = null
    private var refusedS: Double? = null
    private var working = false
    /** Cambia quando quello che si sta chiedendo non serve più. */
    @Volatile private var turn = 0

    /** Il viaggio è finito, o ne comincia un altro. */
    fun stop() {
        clear()
        // Un viaggio nuovo chiede subito: comincia quando lo vuole chi guida, non da solo come i ricalcoli.
        askedAt = NEVER
        searchAt = 0L
        accepted = null
        refusedS = null
        trouble = ""
    }

    private fun clear() {
        turn++
        working = false
        route = null
        measured = null
        offer = null
        searchedS = null
        queues = Queues.OFF
    }

    /** I secondi che mancano, con le code se si sanno. Tra due controlli l'ora di arrivo resta ferma. */
    fun leftS(trip: Trip, timeMs: Long): Double =
        if (measured == null) trip.leftS else max((arrivalAt - timeMs) / 1000.0, trip.leftS * LEAST)

    /** Va chiamata spesso durante un viaggio vero. Nelle simulazioni no: non c'è nessuna coda da vedere. */
    fun tick(trip: Trip?, ride: Ride, timeMs: Long) {
        if (!on) return
        busy = ride.busy
        if (trip == null) { queues = Queues.OFF; return }
        if (trip.route !== route) {
            // L'ora di prima parlava di un'altra strada: finché non si misura questa le code non sono contate, e si dice. Chi va per conto suo fa ricalcolare
            // di continuo: ogni volta una richiesta, e quelle di un giorno finirebbero in mezz'ora. Si aspetta come dopo una misura, e la ricerca tiene il suo passo.
            val refused = refusedS
            clear()
            refusedS = refused
            route = trip.route
            nextAt = max(timeMs, askedAt + AGAIN_MS)
            // La strada scelta con "Cambia" invece Google l'ha appena cronometrata. Se la misura è vecchia o copre poco se ne fa una subito: qui non ci sono
            // ricalcoli uno dietro l'altro, ha scelto chi guida.
            accepted?.takeIf { it.route === trip.route }?.let { o ->
                if (o.sure && timeMs - offerAt <= AGAIN_MS) {
                    arrived(o.measured!!, o.route.timeLeft(0.0), offerAt)
                    nextAt = offerAt + if (left() < FEW) SLOW_MS else EVERY_MS
                } else nextAt = timeMs
            }
            accepted = null
        }
        if (measured != null && timeMs - measuredAt > KEEP_MS) measured = null
        queues = Queues.of(measured, queues.late)
        checkOffer(trip, timeMs)
        if (working || trouble.isNotEmpty() || trip.offRoute || trip.guessed || trip.blind || busy || trip.leftS < LAST_S) return
        val lost = measured != null && (timeMs - measuredAt) / 1000.0 - (oursThen - trip.leftS) >= LOST_S && timeMs - askedAt >= AGAIN_MS
        if (timeMs < nextAt && !lost) return
        ask(trip, ride, timeMs)
    }

    private fun ask(trip: Trip, ride: Ride, timeMs: Long) {
        working = true
        askedAt = timeMs
        val few = left() < FEW
        nextAt = timeMs + if (few) SLOW_MS else EVERY_MS
        val mine = turn
        val r = trip.route
        val from = trip.done
        val tolls = ride.tolls
        val search = !few && offer == null && timeMs >= searchAt && trip.leftS > SEARCH_LAST_S
        // Contata da adesso: se un ricalcolo la interrompe a metà, le richieste fatte restano fatte.
        if (search) searchAt = timeMs + SEARCH_MS
        // Le richieste al motore si preparano adesso: dopo, in un altro thread, il viaggio non si può guardare.
        val plain = if (search) ride.request() else null
        val closed = ride.closed()
        val before = searchedS
        val stopped = { turn != mine || busy }
        work {
            var m: Measured? = null
            var found: FasterRoute? = null
            var gap: Double? = null
            var failure: TrafficFailure? = null
            try {
                m = Stretches.measure(r, from, r.length, clock, stopped)
                val now = m
                back { if (turn == mine) arrived(now, trip.leftS, timeMs) }
                if (plain != null && !stopped()) {
                    // Il tempo di Google da qui alla meta per la strada che vuole lui: se non è più corto non c'è niente da cercare.
                    val best = clock.times(listOf(r.at(from).let { Stop(it.first, it.second) }, Stop(r.points.last(), null)), tolls).sumOf { it.seconds }
                    gap = now.aboutS - best
                    if (gap >= GAP_S && (before == null || gap >= before + GAP_MORE_S)) {
                        // Vale come "già cercato senza trovare" solo se è arrivata in fondo: fermata a metà, o con un errore, va rifatta.
                        val searched = gap
                        gap = null
                        val s = FasterSearch(engine, clock, stopped, lightsOn)
                        found = s.find(r, from, now, tolls, plain::with) { closed?.invoke(it) != true }
                        if (s.whole) gap = searched
                    } else gap = null
                }
            } catch (e: TrafficFailure) {
                failure = e
            } catch (e: RuntimeException) {
                // Una risposta che non ci si aspettava non deve fermare il viaggio: si riprova al controllo dopo.
                failure = TrafficFailure(TrafficFailure.Why.MISSED, e.javaClass.simpleName)
            }
            back { if (turn == mine) done(m, found, gap, failure, closed != null, search) }
        }
    }

    /** Serve un ricalcolo: la ricerca in corso si ferma. Lo legge anche il thread che cerca. */
    @Volatile private var busy = false

    private fun arrived(m: Measured, ours: Double, timeMs: Long) {
        // Meglio l'ora di qualche minuto fa, giusta, di una che di Google non ha niente.
        if (!m.google && measured?.google == true) return
        measured = m
        measuredAt = timeMs
        oursThen = ours
        arrivalAt = timeMs + (m.seconds * 1000).toLong()
        queues = Queues.of(m, queues.late)
    }

    private fun done(m: Measured?, found: FasterRoute?, gap: Double?, failure: TrafficFailure?, anyClosed: Boolean, searched: Boolean) {
        working = false
        when (failure?.why) {
            TrafficFailure.Why.REFUSED -> trouble = "Google non accetta la chiave per il traffico"
            TrafficFailure.Why.FINISHED -> trouble = "Richieste di oggi finite, riprende domani"
            else -> {}
        }
        if (gap != null) searchedS = gap
        // Fermato da un ricalcolo che poi non è arrivato: la strada è ancora questa, e non si aspettano cinque minuti per misurarla.
        if (failure?.why == TrafficFailure.Why.STOPPED && m == null) nextAt = askedAt + AGAIN_MS
        // Senza una misura non si è cercato niente: al prossimo controllo.
        if (searched && m == null) searchAt = 0L
        if (gap != null && found == null && anyClosed) searchAt = askedAt + CLOSED_SEARCH_MS
        if (found == null || refusedS?.let { found.gainS < it + REFUSED_MORE_S } == true) return
        offer = found
        offerAt = askedAt
        offerUntil = 0L
    }

    private fun checkOffer(trip: Trip, timeMs: Long) {
        val o = offer ?: return
        val toFork = trip.route.timeLeft(trip.done) - trip.route.timeLeft(o.forkM)
        if (offerUntil == 0L) {
            // Appena trovata: se il bivio è troppo vicino non c'è il tempo di leggerla e decidere.
            if (toFork < READ_S) { offer = null; return }
            offerUntil = timeMs + SHOWN_MS
        }
        // Chi non risponde ha detto di no.
        if (timeMs >= offerUntil || trip.done > o.forkM || toFork < TOO_LATE_S || trip.offRoute) refuse()
    }

    fun refuse() {
        refusedS = offer?.gainS ?: return
        offer = null
    }

    /** Chi guida ha detto di sì. Null se intanto la proposta è scaduta. */
    fun accept(): FasterRoute? = offer?.also { offer = null; refusedS = null; accepted = it }

    private companion object {
        /** Mai, ma sommandoci qualcosa non deve fare il giro. */
        const val NEVER = Long.MIN_VALUE / 2
        const val EVERY_MS = 300_000L
        const val KEEP_MS = 600_000L
        /** Con poche richieste rimaste l'ora si aggiorna la metà delle volte e non si cercano strade. */
        const val SLOW_MS = 600_000L
        const val FEW = 40
        /** Persi 2 minuti rispetto ai nostri tempi si controlla subito, ma non più di una volta ogni due minuti. */
        const val LOST_S = 120.0
        const val AGAIN_MS = 120_000L
        const val LAST_S = 300.0
        const val SEARCH_MS = 600_000L
        /** Google non sa della strada chiusa, e la sua può passarci. */
        const val CLOSED_SEARCH_MS = 1_200_000L
        const val SEARCH_LAST_S = 600.0
        /** Quanto deve metterci di meno la strada di Google perché valga la pena di cercare, e quanto di più se si è già cercato. */
        const val GAP_S = 180.0
        const val GAP_MORE_S = 180.0
        const val REFUSED_MORE_S = 300.0
        const val READ_S = 40.0
        const val SHOWN_MS = 20_000L
        const val TOO_LATE_S = 15.0
        /** Più in fretta di così non si arriva nemmeno se l'ultima misura era sbagliata. */
        const val LEAST = 0.5
    }
}
