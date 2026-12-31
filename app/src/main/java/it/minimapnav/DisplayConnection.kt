package it.minimapnav

/**
 * Tiene aperto il collegamento con il display: i passi per aprirlo, uno alla volta come vuole Android, che cosa fare quando ne va male uno e l'invio dei pacchetti
 * di [DisplayLink]. Il Bluetooth vero sta dietro [Radio] ([DisplayDevice]); qui non c'è niente di Android, così si prova al computer. Un thread solo.
 */
class DisplayConnection(private val radio: Radio, private val link: DisplayLink, private val session: () -> Long, private val changed: (State) -> Unit = {}) {
    /** Quello che serve del Bluetooth. Ogni richiesta ha la sua risposta più tardi, con la funzione dallo stesso nome in [DisplayConnection]; false se non è nemmeno partita. */
    interface Radio {
        /** Cerca di collegarsi. [soon]: subito e con impegno, ma solo per una trentina di secondi; se no senza fretta e consumando poco, finché il display non c'è. */
        fun open(soon: Boolean): Boolean
        /** Il telefono e il display si sono già abbinati. */
        fun bonded(): Boolean
        fun bond(): Boolean
        fun longer(): Boolean
        fun find(): Boolean
        fun listen(): Boolean
        fun write(packet: ByteArray): Sent
        /** Chiude tutto. Dopo non deve arrivare più nessuna risposta di prima. */
        fun close()
    }

    enum class Sent { YES, LATER, NO }

    enum class State {
        OFF,
        /** Il display non si trova: è spento o lontano. */
        SEARCHING,
        /** Trovato, manca poco. */
        OPENING,
        /** Aspetta che si scriva il codice. */
        PAIRING,
        READY,
        /** Il codice era sbagliato o non è stato scritto. */
        NOT_PAIRED,
        /** Si trova ma non si lascia usare: uno dei due ha dimenticato l'altro. */
        FORGOTTEN,
    }

    private enum class Step { REST, OPEN, BOND, LONGER, FIND, LISTEN, READY }

    var state = State.OFF
        private set
    private var on = false
    private var pairing = false
    private var step = Step.REST
    private var since = 0L
    /** Quando riprovare, in [Step.REST]. */
    private var again = 0L
    /** Quante volte di fila non si è trovato, e quante volte di fila si è aperto senza arrivare in fondo. */
    private var missed = 0
    private var broken = 0
    private var writing = false
    private var writtenAt = 0L
    private var held: ByteArray? = null
    private var longest = SHORTEST

    /** Si collega e resta collegato. [pairing]: chi usa l'app ha chiesto di abbinarlo, quindi il telefono può chiedere il codice. */
    fun start(pairing: Boolean, now: Long) {
        if (on && !pairing) return
        stop()
        on = true
        this.pairing = pairing
        missed = 0
        broken = 0
        rest(0, now)
        show(State.SEARCHING)
        tick(now)
    }

    fun stop() {
        if (!on) return
        on = false
        // Anche se chiudere va male, da qui si deve poter ripartire.
        try { drop() } finally {
            step = Step.REST
            show(State.OFF)
        }
    }

    /** Il Bluetooth del telefono è stato riacceso, o il display si è appena fatto vedere: si riprova subito. */
    fun hurry(now: Long) {
        if (!on || step != Step.REST && !(step == Step.OPEN && missed >= QUICK_TRIES)) return
        drop()
        missed = 0
        rest(0, now)
        tick(now)
    }

    /** Da chiamare spesso: ogni volta che è successo qualcosa e almeno ogni [PUMP_MS]. */
    fun tick(now: Long) {
        if (!on) return
        when (step) {
            Step.REST -> if (now >= again) {
                step = Step.OPEN
                since = now
                // Dopo un po' che non si trova si aspetta senza consumare la batteria.
                if (!radio.open(missed < QUICK_TRIES)) fail(now)
            }
            Step.OPEN -> if (now - since > if (missed < QUICK_TRIES) OPEN_MS else WAIT_MS) fail(now)
            Step.BOND -> if (now - since > BOND_MS) notPaired()
            Step.READY -> if (writing && now - writtenAt > STUCK_MS) fail(now) else pump(now)
            else -> if (now - since > STEP_MS) fail(now)
        }
    }

    // ------------------------------------------------------------------ risposte

    fun opened(now: Long) {
        if (step != Step.OPEN) return
        missed = 0
        longest = SHORTEST
        when {
            radio.bonded() -> go(Step.LONGER, now) { radio.longer() }
            pairing -> {
                show(State.PAIRING)
                go(Step.BOND, now) { radio.bond() }
            }
            // Abbinamento tolto dalle impostazioni del telefono: non si chiede il codice a chi sta guidando.
            else -> notPaired()
        }
    }

    fun closed(now: Long) {
        if (on && step != Step.REST) fail(now)
    }

    fun bonded(good: Boolean, now: Long) {
        if (step != Step.BOND) return
        if (good) {
            pairing = false
            go(Step.LONGER, now) { radio.longer() }
        } else notPaired()
    }

    /** [most]: il pacchetto più lungo, l'MTU meno 3. Può cambiare anche dopo. */
    fun longer(most: Int, now: Long) {
        longest = most.coerceAtLeast(SHORTEST)
        if (step == Step.READY) link.packetSize = longest
        if (step == Step.LONGER) go(Step.FIND, now) { radio.find() }
    }

    fun found(good: Boolean, now: Long) {
        if (step == Step.FIND) if (good) go(Step.LISTEN, now) { radio.listen() } else fail(now)
    }

    fun listening(good: Boolean, now: Long) {
        if (step != Step.LISTEN) return
        if (!good) return fail(now)
        step = Step.READY
        broken = 0
        writing = false
        held = null
        link.packetSize = longest
        link.connected(session(), now)
        show(State.READY)
        pump(now)
    }

    fun written(now: Long) {
        writing = false
        if (step == Step.READY) pump(now)
    }

    fun received(p: ByteArray, now: Long) {
        if (step != Step.READY) return
        link.received(p, now)
        pump(now)
    }

    // ------------------------------------------------------------------

    /** Manda quello che c'è, un pacchetto alla volta: il prossimo si sceglie solo quando parte, così una posizione nuova passa davanti alla mappa. */
    private fun pump(now: Long) {
        while (!writing) {
            val p = held ?: link.next(now) ?: return
            held = null
            when (radio.write(p)) {
                Sent.YES -> {
                    writing = true
                    writtenAt = now
                }
                Sent.LATER -> {
                    held = p
                    return
                }
                Sent.NO -> return fail(now)
            }
        }
    }

    private fun go(next: Step, now: Long, start: () -> Boolean) {
        step = next
        since = now
        if (next != Step.BOND && broken < MOST_BROKEN) show(State.OPENING)
        // La risposta può arrivare già dentro [start]: allora il passo è un altro e non è un errore.
        if (!start() && step == next) fail(now)
    }

    private fun fail(now: Long) {
        if (step == Step.BOND) return notPaired()
        when (step) {
            Step.OPEN -> missed++
            Step.READY -> {}
            else -> broken++
        }
        val before = step
        drop()
        val wait = when {
            before == Step.READY -> 0L
            before == Step.OPEN -> if (missed < QUICK_TRIES) QUICK_MS else SLOW_MS
            else -> if (broken < MOST_BROKEN) QUICK_MS * broken else SLOW_MS
        }
        rest(wait, now)
        show(if (broken >= MOST_BROKEN && before != Step.OPEN) State.FORGOTTEN else State.SEARCHING)
    }

    /** Inutile insistere: serve chi usa l'app. */
    private fun notPaired() {
        on = false
        drop()
        step = Step.REST
        show(State.NOT_PAIRED)
    }

    private fun drop() {
        writing = false
        held = null
        if (step == Step.READY) link.disconnected()
        if (step != Step.REST) radio.close()
    }

    private fun rest(wait: Long, now: Long) {
        step = Step.REST
        again = now + wait
    }

    private fun show(s: State) {
        if (s == state) return
        state = s
        changed(s)
    }

    companion object {
        /** Ogni quanto chiamare [tick] a collegamento aperto. */
        const val PUMP_MS = 20L
        /** Il pacchetto che passa sempre, senza chiedere niente. */
        private const val SHORTEST = 20
        /** Android rinuncia da solo dopo circa 30 secondi, ma non sempre lo dice. */
        private const val OPEN_MS = 35_000L
        /** Anche l'attesa senza fretta ogni tanto si rifà: su qualche telefono, dopo ore, non si accorge più di niente. */
        private const val WAIT_MS = 300_000L
        private const val STEP_MS = 15_000L
        /** Il telefono lascia 30 secondi per scrivere il codice, e intanto si può sbagliare. */
        private const val BOND_MS = 90_000L
        private const val STUCK_MS = 5_000L
        private const val QUICK_MS = 500L
        private const val SLOW_MS = 10_000L
        private const val QUICK_TRIES = 4
        private const val MOST_BROKEN = 4
    }
}
