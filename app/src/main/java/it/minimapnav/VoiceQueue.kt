package it.minimapnav

/**
 * La fila delle frasi: una sola parla per volta, una urgente ferma quella in corso, una scaduta si butta. Non usa niente di Android,
 * così si prova sul computer.
 *
 * [find] trova il suono di una frase tra quelli già pronti sul telefono, senza mai aspettare la rete. [play] lo fa sentire e ritorna
 * quando è finito, oppure appena la sua seconda funzione diventa vera.
 */
class VoiceQueue<S : Any>(
    private val find: (Words) -> S?,
    private val play: (S, () -> Boolean) -> Unit,
    private val clock: () -> Long,
    private val failed: (Throwable) -> Unit = {},
) {
    private val lock = Object()
    private var next: Phrase? = null
    private var playing = false
    private var closed = false
    /** Cresce ogni volta che la frase in corso va fermata. */
    @Volatile private var stops = 0

    private val player = Thread({ while (true) speak(take() ?: break) }, "voce").apply { isDaemon = true; start() }

    fun say(p: Phrase): Unit = synchronized(lock) {
        // Una frase normale non prende il posto di una urgente che deve ancora partire.
        val waiting = next
        if (closed || waiting != null && waiting.urgent && !p.urgent && clock() <= waiting.untilMs) return
        next = p
        if (p.urgent && playing) stops++
        lock.notifyAll()
    }

    /** Come [say], ma solo se nessuno parla e niente aspetta. */
    fun sayIfFree(p: Phrase): Unit = synchronized(lock) {
        if (!playing && next == null) say(p)
    }

    /** Silenzio adesso: ferma la frase in corso e dimentica quella in attesa. */
    fun hush(): Unit = synchronized(lock) {
        next = null
        stops++
    }

    fun close() {
        synchronized(lock) {
            closed = true
            next = null
            stops++
            lock.notifyAll()
        }
        player.join(2_000)
    }

    /** La prossima frase ancora valida, insieme al segno da cui si capisce se è stata fermata; null quando si chiude. */
    private fun take(): Pair<Phrase, Int>? = synchronized(lock) {
        playing = false
        while (!closed) {
            val p = next
            next = null
            if (p != null && clock() <= p.untilMs) {
                playing = true
                return p to stops
            }
            if (p == null) lock.wait()
        }
        null
    }

    private fun speak(job: Pair<Phrase, Int>) {
        val (phrase, mark) = job
        try {
            find(phrase.words)?.let { sound -> play(sound) { stops != mark } }
        } catch (e: Exception) {
            // Una frase che non si sente non deve zittire tutte quelle dopo.
            failed(e)
        }
    }
}
