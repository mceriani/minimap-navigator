package it.minimapnav

/**
 * Un errore nel lavoro per il display non deve chiudere l'app: chi guida resterebbe senza indicazioni per colpa di uno schermo in più. Lo si scrive nel registro, si
 * scollega il display e si riprova dopo un po', ogni volta aspettando di più. Finite le attese di [WAITS_MS], in viaggio si riprova ancora ogni [INSIST_MS], perché chi guida non può
 * pensarci; senza un viaggio ci si ferma, e si riparte quando ne comincia uno o quando si rientra nell'app.
 *
 * Non sa niente di Android, e si usa da un thread solo: quello del display.
 */
class DisplayGuard(private val log: (String, Throwable) -> Unit, private val clock: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val traveling: () -> Boolean,
                   private val disconnect: () -> Unit, private val connect: () -> Unit) {
    /** Dopo un errore, finché non è ora di riprovare. */
    var held = false
        private set
    /** Finite le attese di [WAITS_MS]: il guasto non passa da solo in fretta. */
    var tooMany = false
        private set
    private var errors = 0
    private var failedAt = 0L
    /** Cambia a ogni errore e a ogni ripartenza: la prova già in programma non vale più. */
    private var turn = 0

    /** Fa [what], e se va male mette il display da parte. Anche dentro un altro [run]. */
    fun run(what: () -> Unit) {
        try { what() } catch (e: Throwable) { failed(e) }
    }

    fun failed(e: Throwable) {
        val now = clock()
        if (held) {
            log("un altro errore del display, già scollegato", e)
            return
        }
        if (errors > 0 && now - failedAt >= GOOD_MS) errors = 0
        errors++
        failedAt = now
        held = true
        tooMany = errors > WAITS_MS.size
        val wait = WAITS_MS.getOrNull(errors - 1) ?: if (traveling()) INSIST_MS else null
        log(if (wait == null) "errore del display, non si riprova più" else "errore del display, si riprova tra ${wait / 1000} secondi", e)
        // Anche scollegare può andare male, se il guasto è lì.
        try { disconnect() } catch (d: Throwable) { log("il display non si è scollegato bene", d) }
        val mine = ++turn
        if (wait != null) later(wait) { if (mine == turn) go() }
    }

    /** Lo chiede chi usa l'app: si ricomincia da capo, se ci si era fermati. */
    fun again() {
        if (!held) return
        errors = 0
        go()
    }

    private fun go() {
        turn++
        held = false
        tooMany = false
        run(connect)
    }

    companion object {
        val WAITS_MS = listOf(5_000L, 20_000L, 60_000L, 300_000L)
        const val INSIST_MS = 300_000L
        /** Dopo tutto questo tempo senza errori quelli di prima non contano più. */
        const val GOOD_MS = 900_000L
    }
}
