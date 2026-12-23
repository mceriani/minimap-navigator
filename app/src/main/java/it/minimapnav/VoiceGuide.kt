package it.minimapnav

/** Una manovra vista dalla voce. [key] resta la stessa finché è la stessa svolta dello stesso percorso. */
data class Cue(
    val key: String, val turn: Turn, val distanceM: Double,
    val street: String = "", val ref: String = "",
    /** Direzione del cartello, come nei dati: "Milano;Venezia". */
    val toward: String = "",
    /** Numero dell'uscita in rotonda, 0 = non si sa. */
    val exit: Int = 0,
    /** A quale semaforo da qui è la svolta, 0 = non si sa. */
    val lights: Int = 0,
    /** Si arriva da un'autostrada o superstrada: bisogna avvisare molto prima. */
    val fast: Boolean = false,
    /** Metri dentro la rotonda, tra l'entrata e l'uscita. */
    val lengthM: Double = 0.0,
    val inside: Boolean = false,
)

/** Cose che succedono durante il viaggio e che chi guida deve sapere. */
enum class VoiceEvent {
    OFF_ROUTE, ROAD_CLOSED,
    /** Non esiste una strada che eviti quella chiusa. */
    CLOSED_ANYWAY,
    /** Il percorso non arriva: manca la rete, o il servizio non risponde. Si continua a riprovare. */
    NO_ANSWER,
    /** Non esiste un'altra strada, e alla partenza nemmeno una. */
    NO_ROUTE, NO_WAY,
    /** Senza GPS fuori da una galleria: lì la posizione non si può stimare. */
    GPS_LOST, ARRIVED,
}

/**
 * Le parole di un avviso. [full] ha il nome della via o il cartello, e va creata con la rete; [plain] è la stessa frase senza nomi, già
 * registrata dentro l'app ([VoicePhrases]), quindi si può dire sempre.
 */
data class Words(val full: String, val plain: String) {
    constructor(both: String) : this(both, both)
}

/** Una frase da dire. Una [urgent] ferma quella in corso; dopo [untilMs] non serve più e non va detta. */
data class Phrase(val words: Words, val urgent: Boolean, val untilMs: Long)

/**
 * Decide quando parlare e cosa dire. Non sa niente di Android né di come si crea la voce: riceve la prossima manovra a ogni
 * aggiornamento e restituisce una frase, oppure null.
 *
 * Ogni manovra ha al massimo tre avvisi: da lontano (solo strade veloci), di preparazione, e "adesso". Ognuno si dice una volta
 * sola, anche se il GPS torna indietro di qualche metro. Se manca il tempo per finire una frase prima della svolta, si salta
 * quella di preparazione: conta che "gira a destra" arrivi in tempo.
 */
class VoiceGuide {
    private enum class Stage { NONE, FAR, NEAR, NOW }

    private var key = ""
    /**
     * L'avviso più vicino già dato per ogni manovra. Le ultime si tengono anche dopo averle passate: proprio sulla svolta il GPS
     * può tornare indietro di qualche metro, e senza questo ricordo la voce la ripeterebbe.
     */
    private val given = object : LinkedHashMap<String, Stage>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Stage>) = size > 12
    }
    private var stage: Stage
        get() = given[key] ?: Stage.NONE
        set(v) { given[key] = v }
    /** Velocità smorzata: al semaforo si è fermi, ma la distanza giusta per avvisare è quella di quando si riparte. */
    private var pace = 0.0
    private var busyUntil = 0L
    private var lastRecalc = -RECALC_QUIET_MS
    /** La manovra appena annunciata con "poi subito": il suo avviso di preparazione è già stato dato. */
    private var chained = ""
    /** Da quando è cominciata questa manovra, per il "prosegui per dieci chilometri". */
    private var keySince = 0L
    private var greeted = ""
    /** "Sei arrivato" è già stato detto dalla manovra di arrivo. */
    private var ended = false
    private var lastGpsLost = -GPS_QUIET_MS

    fun reset() {
        key = ""; given.clear(); pace = 0.0; busyUntil = 0; chained = ""; greeted = ""; ended = false
        lastRecalc = -RECALC_QUIET_MS; lastGpsLost = -GPS_QUIET_MS
    }

    /** [then] è la manovra dopo, con la distanza sempre misurata dall'auto. */
    fun update(now: Cue?, then: Cue?, speedMs: Double, timeMs: Long): Phrase? {
        val v = if (speedMs.isFinite()) speedMs.coerceIn(0.0, 60.0) else 0.0
        pace = if (pace == 0.0) v else pace + (v - pace) * (if (v > pace) 0.3 else 0.05)
        if (now == null || now.turn == Turn.STRAIGHT) return null
        if (now.key != key) {
            key = now.key
            if (key == chained && stage == Stage.NONE) stage = Stage.NEAR
            keySince = timeMs
        }
        // Dentro la rotonda l'uscita è già stata detta all'entrata.
        if (now.inside) return null
        val speed = pace.coerceAtLeast(if (now.fast) 16.0 else 8.0)
        val d = now.distanceM

        val nowM = nowDistance(now, speed)
        if (d <= nowM) {
            if (stage == Stage.NOW) return null
            stage = Stage.NOW
            ended = now.turn == Turn.ARRIVE
            val next = then?.takeIf { follows(now, it, speed) }
            chained = next?.key ?: ""
            return say(immediate(now, next), true, timeMs, 4_000)
        }
        if (timeMs < busyUntil) return null

        val nearM = nearDistance(now, speed)
        if (d <= nearM) {
            if (stage >= Stage.NEAR) return null
            stage = Stage.NEAR
            // Meno del tempo di dirla più un respiro: meglio aspettare e dire solo quella che conta.
            if ((d - nowM) / speed < PHRASE_S) return null
            return say(ahead(now, d), false, timeMs, 3_000)
        }
        val farM = if (now.fast) 2_000.0 else 1_000.0
        // Fuori città un avviso a un chilometro serve solo se si va forte.
        if (d <= farM + speed && (now.fast || speed > 17) && stage == Stage.NONE && now.turn != Turn.ARRIVE) {
            stage = Stage.FAR
            // Troppo vicino all'avviso di preparazione: sarebbero due frasi uguali di fila.
            if ((d - nearM) / speed < 20) return null
            return say(ahead(now, d), false, timeMs, 6_000)
        }
        // Appena fatta una svolta, se la prossima è lontana lo dico: il silenzio lungo fa venire il dubbio di aver sbagliato.
        if (d > farM + 1_000 && greeted != key && timeMs - keySince >= 4_000) {
            greeted = key
            return say(Words(onward(d)), false, timeMs, 6_000)
        }
        return null
    }

    fun event(e: VoiceEvent, timeMs: Long): Phrase? = when (e) {
        // Due ricalcoli di fila sono la stessa storia: lo dico una volta e poi parlano le nuove indicazioni.
        VoiceEvent.OFF_ROUTE -> if (timeMs - lastRecalc < RECALC_QUIET_MS) null else say(Words(RECALC), false, timeMs, 3_000)
        VoiceEvent.ROAD_CLOSED -> say(Words(CLOSED), true, timeMs, 6_000)
        VoiceEvent.CLOSED_ANYWAY -> say(Words(CLOSED_ANYWAY), false, timeMs, 12_000)
        VoiceEvent.NO_ANSWER -> say(Words(NO_ANSWER), false, timeMs, 10_000)
        VoiceEvent.NO_ROUTE -> say(Words(NO_ROUTE), false, timeMs, 10_000)
        VoiceEvent.NO_WAY -> say(Words(NO_WAY), false, timeMs, 10_000)
        // Tra i palazzi alti il segnale va e viene.
        VoiceEvent.GPS_LOST -> if (timeMs - lastGpsLost < GPS_QUIET_MS) null else say(Words(GPS_LOST), false, timeMs, 8_000).also { lastGpsLost = timeMs }
        VoiceEvent.ARRIVED -> if (ended) null else say(Words(ARRIVED), true, timeMs, 10_000).also { ended = true }
    }.also { if (e == VoiceEvent.OFF_ROUTE || e == VoiceEvent.ROAD_CLOSED) lastRecalc = timeMs }

    /**
     * Le frasi che serviranno tra poco, così la voce è già pronta quando arriva il momento. La distanza è quella a cui verrà detta.
     */
    fun soon(now: Cue?, then: Cue?): List<Words> {
        if (now == null || now.turn == Turn.STRAIGHT || now.inside) return emptyList()
        val speed = pace.coerceAtLeast(if (now.fast) 16.0 else 8.0)
        val out = ArrayList<Words>()
        val nearM = nearDistance(now, speed)
        if (now.fast && now.distanceM > 2_000) out.add(ahead(now, 2_000.0))
        if (now.distanceM > nearM) out.add(ahead(now, nearM))
        val chain = then?.takeIf { follows(now, it, speed) }
        out.add(immediate(now, chain))
        // Anche quella dopo: due svolte vicine non lasciano il tempo di preparare la seconda.
        if (then != null && then.turn != Turn.STRAIGHT) {
            if (chain == null) out.add(ahead(then, nearDistance(then, speed)))
            out.add(immediate(then, null))
        }
        return out
    }

    private fun say(words: Words, urgent: Boolean, timeMs: Long, validMs: Long): Phrase {
        // Circa 14 lettere al secondo, più un respiro prima della frase dopo.
        // Una frase normale aspetta la fine di quella in corso, una urgente la ferma.
        busyUntil = (if (urgent) timeMs else maxOf(timeMs, busyUntil)) + words.full.length * 1_000L / 14 + 1_000
        return Phrase(words, urgent, timeMs + validMs)
    }

    /** Dove dire "gira adesso": il tempo di sentirlo e agire. In autostrada prima che cominci la corsia di uscita. */
    private fun nowDistance(c: Cue, speed: Double): Double = when {
        c.turn == Turn.ARRIVE -> 25.0
        c.fast -> (speed * 11).coerceIn(250.0, 400.0)
        else -> (speed * 4.5).coerceIn(35.0, 140.0)
    }

    /** Dove dire "tra trecento metri": una ventina di secondi prima, arrotondata a una distanza che suona bene. */
    private fun nearDistance(c: Cue, speed: Double): Double {
        val m = speed * 21
        return (if (c.fast) FAST_NEAR else NEAR).minByOrNull { kotlin.math.abs(it - m) }!!
    }

    /** La manovra dopo arriva così presto che non ci sarebbe tempo di annunciarla da sola. */
    private fun follows(first: Cue, then: Cue, speed: Double): Boolean {
        if (first.turn == Turn.ARRIVE || then.turn == Turn.ARRIVE || then.turn == Turn.STRAIGHT) return false
        val gap = then.distanceM - first.distanceM - first.lengthM
        return gap < (speed * 9).coerceIn(80.0, 250.0)
    }

    companion object {
        const val RECALC = "Ricalcolo il percorso."
        const val NO_ROUTE = "Non trovo un'altra strada."
        const val NO_WAY = "Non trovo una strada per arrivarci."
        const val NO_ANSWER = "Non riesco a calcolare il percorso, continuo a provare."
        const val GPS_LOST = "Manca il segnale GPS."
        const val CLOSED = "Va bene, strada chiusa. Cerco un'altra strada."
        const val CLOSED_ANYWAY = "Non c'è un'altra strada, bisogna passare di lì."
        const val ARRIVED = "Sei arrivato a destinazione."
        /** Oltre l'ottava uscita di una rotonda non conta più nessuno. */
        const val MAX_EXIT = 8
        private val BY_NUMBER = listOf("l'autostrada", "la tangenziale", "la provinciale", "la statale", "la regionale", "la ex statale").map { " sul$it" }
        private const val RECALC_QUIET_MS = 20_000L
        private const val GPS_QUIET_MS = 120_000L
        /** Secondi per dire una frase di preparazione e lasciare un attimo di silenzio. */
        private const val PHRASE_S = 6.0
        private val NEAR = listOf(150.0, 200.0, 300.0, 400.0, 500.0)
        private val FAST_NEAR = listOf(500.0, 600.0, 700.0, 800.0)

        /** Le distanze che si dicono negli avvisi: poche e tonde, così ogni frase può essere registrata intera. */
        val SPOKEN_M = listOf(100, 150, 200, 250, 300, 350, 400, 500, 600, 700, 800, 900, 1_000, 1_500, 2_000)

        /** L'avviso in anticipo: "Tra trecento metri, gira a destra in via Verdi." */
        fun ahead(c: Cue, d: Double): Words {
            val far = SpokenText.distance(SPOKEN_M.minByOrNull { kotlin.math.abs(it - d) }!!.toDouble())
            if (c.turn == Turn.ARRIVE) return Words("Tra $far sei arrivato.")
            // "Al secondo semaforo" si riconosce guardando fuori, i metri no. Ma solo da vicino, e finché si contano.
            val where = if (c.lights in 1..3 && d < 450 && c.turn != Turn.ROUNDABOUT) {
                if (c.lights == 1) "Al semaforo" else "Al ${SpokenText.ordinal(c.lights)} semaforo"
            } else "Tra $far"
            val plain = "$where, ${action(c)}"
            return Words(plain + goal(c) + ".", "$plain.")
        }

        /** L'avviso sul posto: "Gira a destra in via Verdi", "Gira a destra, poi subito a sinistra." */
        fun immediate(c: Cue, then: Cue?): Words {
            if (c.turn == Turn.ARRIVE) return Words(ARRIVED)
            val plain = action(c).replaceFirstChar { it.uppercase() }
            // Con due manovre attaccate i nomi delle vie farebbero finire la frase dopo la prima svolta.
            return if (then == null) Words(plain + goal(c) + ".", "$plain.") else Words("$plain, poi subito ${chain(c, then)}.")
        }

        /** Dopo i 100 chilometri il numero esatto non aiuta: si arrotonda alla decina. */
        fun onward(d: Double): String = "Prosegui per ${SpokenText.distance(if (d < 100_000) d else Math.round(d / 10_000) * 10_000.0)}."

        private fun goal(c: Cue): String {
            val sign = SpokenText.toward(c.toward)
            // Uscite e bivi si riconoscono dal cartello; in una svolta normale conta la via.
            val bySign = c.fast || c.turn in listOf(Turn.EXIT_LEFT, Turn.EXIT_RIGHT, Turn.FORK_LEFT, Turn.FORK_RIGHT)
            if (bySign && sign.isNotEmpty()) return sign
            val road = SpokenText.into(c.street, c.ref)
            if (road.isEmpty()) return sign
            // All'ingresso di un'autostrada sbagliare direzione costa caro, e il numero di una provinciale da solo non dice dove va:
            // in questi casi aggiungo la direzione, anche se la frase si allunga.
            val more = if (BY_NUMBER.any { road.startsWith(it) }) SpokenText.toward(c.toward.substringBefore(';')) else ""
            // "Prendi la terza uscita in via Verdi" non si dice.
            return (if (c.turn == Turn.ROUNDABOUT) ", " + road.trimStart(',', ' ').removePrefix("in ") else road) + more
        }

        private fun action(c: Cue): String = when (c.turn) {
            Turn.STRAIGHT -> "prosegui dritto"
            Turn.SLIGHT_LEFT -> "tieni la sinistra"
            Turn.LEFT -> "gira a sinistra"
            Turn.SHARP_LEFT -> "gira tutto a sinistra"
            Turn.SLIGHT_RIGHT -> "tieni la destra"
            Turn.RIGHT -> "gira a destra"
            Turn.SHARP_RIGHT -> "gira tutto a destra"
            Turn.ROUNDABOUT -> if (c.exit in 1..MAX_EXIT) "alla rotonda prendi ${the(SpokenText.ordinal(c.exit, true))} uscita" else "entra nella rotonda"
            Turn.ARRIVE -> "sei arrivato"
            Turn.UTURN_LEFT, Turn.UTURN_RIGHT -> "inverti la marcia appena puoi"
            Turn.FORK_LEFT -> "al bivio tieni la sinistra"
            Turn.FORK_RIGHT -> "al bivio tieni la destra"
            Turn.EXIT_LEFT -> "esci a sinistra"
            Turn.EXIT_RIGHT -> "esci a destra"
        }

        /** "La terza", ma "l'ottava". */
        private fun the(n: String) = if (n[0] in "aeiou") "l'$n" else "la $n"

        /** La seconda manovra di "poi subito": se è dello stesso tipo della prima il verbo non si ripete. */
        private fun chain(c: Cue, then: Cue): String {
            val turns = listOf(Turn.LEFT, Turn.RIGHT)
            return if (c.turn in turns && then.turn in turns) action(then).removePrefix("gira ") else action(then)
        }
    }
}
