package it.minimapnav

/**
 * Collega il viaggio alla voce: ascolta il [Navigator] e passa a [say] le frasi da dire, a [prepare] quelle con i nomi che conviene
 * creare finché c'è rete, dalla più vicina. Va chiamato dallo stesso thread del [Navigator].
 */
class VoiceTrip(private val say: (Phrase) -> Unit, private val prepare: (List<Words>) -> Unit = {}) : NavigationListener {
    private val guide = VoiceGuide()
    private var off = false
    /** Strada segnalata chiusa e percorso nuovo non ancora arrivato: le indicazioni vecchie porterebbero proprio lì. */
    private var closing = false
    /** Quel percorso non arriva perché manca la rete: finché manca si torna a guidare su quello di prima, meglio che tacere per chilometri. */
    private var asBefore = false
    private var arrived = false
    /** Cose già dette, che non vanno ripetute a ogni tentativo finché non arriva un percorso. */
    private val told = HashSet<VoiceEvent>()
    /** Avvenimenti da dire al prossimo [tick]: chi li manda non sa che ore sono. */
    private val waiting = ArrayList<VoiceEvent>()
    private var preparedKey = 0
    private var prepareAt = 0L

    /** Il viaggio è finito o è stato annullato. */
    fun stop() {
        guide.reset()
        off = false
        closing = false
        asBefore = false
        arrived = false
        told.clear()
        waiting.clear()
        preparedKey = 0
        prepare(emptyList())
    }

    override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) {
        if (why == Ask.START) stop()
        // La risposta può arrivare prima ancora di aver visto l'auto fuori strada.
        if (why == Ask.OFF_ROUTE && !off) waiting.add(0, VoiceEvent.OFF_ROUTE)
        // Dopo un ricalcolo la strada resta quella chiusa, ma è già stato detto quando è stato premuto il tasto.
        if (closedAnyway && closing) waiting.add(VoiceEvent.CLOSED_ANYWAY)
        closing = false
        asBefore = false
        off = false
        told.clear()
    }

    override fun routeFailed(why: Why, ask: Ask) {
        if (why == Why.NO_ROUTE) closing = false else asBefore = true
        once(if (why == Why.NO_ANSWER) VoiceEvent.NO_ANSWER else if (ask == Ask.START) VoiceEvent.NO_WAY else VoiceEvent.NO_ROUTE)
    }

    override fun closedNoted(closed: ClosedRoad) {
        closing = true
        asBefore = false
        told.clear()
        waiting.add(VoiceEvent.ROAD_CLOSED)
    }

    /** In galleria il viaggio va avanti a stima e le indicazioni continuano: non c'è niente da dire. */
    override fun gpsLost(inTunnel: Boolean) {
        if (!inTunnel) waiting.add(VoiceEvent.GPS_LOST)
    }

    override fun arrived() {
        arrived = true
        waiting.add(VoiceEvent.ARRIVED)
    }

    private fun once(e: VoiceEvent) {
        if (told.add(e)) waiting.add(e)
    }

    /** Va chiamato subito dopo [Navigator.tick], con quello che ha risposto: anche null, perché il primo percorso può non arrivare. */
    fun tick(trip: Trip?, timeMs: Long) {
        if (trip != null && trip.offRoute && !off && !arrived && VoiceEvent.ROAD_CLOSED !in waiting) waiting.add(0, VoiceEvent.OFF_ROUTE)
        off = trip != null && trip.offRoute
        waiting.forEach { e -> guide.event(e, timeMs)?.let(say) }
        waiting.clear()
        if (trip == null || off || closing && !asBefore || arrived) return
        val now = trip.now?.cue()
        val then = trip.then?.cue()
        guide.update(now, then, trip.speed, timeMs)?.let(say)
        val key = trip.now?.key ?: 0
        if (key != preparedKey || timeMs >= prepareAt) {
            preparedKey = key
            prepareAt = timeMs + PREPARE_MS
            // Per quelle lontane basta l'avviso sul posto: l'altro dipende dalla velocità che si avrà.
            val later = trip.route.plan.filter { it.distanceM > trip.done && it.turn != Turn.ARRIVE }.take(AHEAD)
            prepare((guide.soon(now, then) + later.map { VoiceGuide.immediate(it.cue(), null) }).distinct())
        }
    }

    companion object {
        private const val PREPARE_MS = 2_000L
        /** Quante manovre preparare in anticipo: bastano per attraversare una zona senza rete. */
        private const val AHEAD = 30

        /** Il viaggio demo non dà una chiave alle manovre, ma il punto della svolta resta fermo. */
        fun Maneuver.cue() = Cue(
            if (key != 0) "$key" else "${at.lat} ${at.lon}", turn, distanceM, street, ref, toward, exit, lights, fast, lengthM, inside)
    }
}
