package it.minimapnav

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.abs

/**
 * Le frasi con i nomi delle vie. Non si possono registrare tutte prima, quindi si creano in rete appena si sa il percorso e restano sul
 * telefono: la strada di tutti i giorni si paga una volta sola. Se manca la rete non succede niente, si dice la frase senza nome.
 *
 * [make] chiede al servizio il suono di una frase con una certa voce, e lancia IOException se non ci riesce. [voice] è la voce scelta adesso:
 * entra nel nome dei file, così ognuna ha i suoi. [rise] dice quanto un suono finisce come una domanda ([ToneCheck]): se troppo, si rifà.
 * [start] dice quanti secondi saltare all'inizio, prima che cominci a parlare, e [length] quanto dura un file letto dal telefono.
 */
class VoiceNames(
    private val dir: File,
    private val voice: () -> String,
    private val make: (String, String) -> ByteArray,
    private val clock: () -> Long,
    /** Caratteri già chiesti questo mese, e come ricordarne altri: oltre [MONTH_CHARS] ci si ferma, perché poi si paga. */
    private val spent: () -> Int,
    private val spend: (Int) -> Unit,
    private val rise: (File) -> Double = { 0.0 },
    private val start: (File) -> Double = { 0.0 },
    private val length: (File) -> Double = { 0.0 },
    private val failed: (Exception) -> Unit = {},
) {
    private val lock = Object()
    private var wanted: List<Words> = emptyList()
    private var retryAt = 0L
    private var failures = 0
    private var closed = false
    private val maker = Thread({ while (true) fetch(take() ?: break) }, "voce-nomi").apply { isDaemon = true; start() }

    /** Il file con il suono di [w] con il nome, se c'è già. */
    fun find(w: Words): File? = if (w.full == w.plain) null else file(w, voice()).takeIf { it.length() > 0 }

    /** Le frasi che serviranno, dalla più vicina. Sostituisce la lista di prima: dopo un ricalcolo quelle vecchie non servono. */
    fun prepare(words: List<Words>): Unit = synchronized(lock) {
        wanted = words.filter { it.full != it.plain }.distinct()
        lock.notifyAll()
    }

    /** È tornata la rete: riprova subito invece di aspettare. */
    fun retry(): Unit = synchronized(lock) {
        retryAt = 0
        failures = 0
        lock.notifyAll()
    }

    fun close(): Unit = synchronized(lock) {
        closed = true
        lock.notifyAll()
    }

    private fun file(w: Words, voice: String): File {
        val id = MessageDigest.getInstance("SHA-1").digest("$voice|${w.full}".toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$id.ogg")
    }

    private fun take(): Words? = synchronized(lock) {
        while (!closed) {
            val wait = retryAt - clock()
            val w = if (wait > 0) null else wanted.firstOrNull { find(it) == null && spent() + it.full.length <= MONTH_CHARS }
            if (w != null) return w
            if (wait > 0) lock.wait(wait) else lock.wait()
        }
        null
    }

    private fun fetch(w: Words) {
        try {
            val who = voice()
            if (!best(w.full, who).renameTo(file(w, who))) throw IOException("Non posso salvare la frase")
            synchronized(lock) { failures = 0 }
            tidy()
        } catch (e: Exception) {
            // Non solo la rete: qualunque guasto qui toglie un nome, non deve chiudere la navigazione.
            failed(e)
            synchronized(lock) {
                // Una chiave sbagliata non si aggiusta da sola: si riprova sempre più di rado, fino a un quarto d'ora.
                retryAt = clock() + minOf(RETRY_MS shl minOf(failures, 5), RETRY_MAX_MS)
                failures++
            }
        }
    }

    /** La stessa frase esce ogni volta con un tono un po' diverso: si riprova finché non chiude in basso, e si tiene la migliore. */
    private fun best(text: String, who: String): File {
        dir.mkdirs()
        // Con un altro nome: un file scritto a metà non deve sembrare pronto.
        val part = File(dir, "nuovo.parte")
        val best = File(dir, "migliore.parte")
        var least = Double.MAX_VALUE
        for (n in 1..TAKES) {
            if (n > 1 && spent() + text.length > MONTH_CHARS) break
            try {
                // Si contano prima di chiedere: se la risposta si perde per strada, il servizio li ha contati lo stesso.
                spend(text.length)
                // Il punto esclamativo aiuta a chiudere in basso le frasi che con il punto continuano a salire.
                val sound = make(who, if (n == TAKES) text.removeSuffix(".") + "!" else text)
                if (sound.isEmpty()) throw IOException("Risposta vuota")
                part.writeBytes(sound)
            } catch (e: Exception) {
                if (least < Double.MAX_VALUE) break else throw e
            }
            // Se il tono non si riesce a misurare va bene così: meglio il nome della via con un tono dubbio.
            val r = try { rise(part) } catch (e: Exception) { failed(e); 0.0 }
            if (r < least && part.renameTo(best)) least = r
            if (r <= RISE_OK) break
        }
        // Anche con il respiro la frase è buona: se qui qualcosa non va resta com'è.
        try { shorten(best) } catch (e: Exception) { failed(e) }
        return best
    }

    /** Toglie il respiro da [f], ma solo se poi questo telefono lo legge ancora per intero: meglio un respiro di un'indicazione che manca. */
    private fun shorten(f: File) {
        val skip = start(f)
        if (skip <= 0) return
        val short = File(dir, "corta.parte")
        short.writeBytes(OpusSkip.skip(f.readBytes(), skip))
        if (abs(length(short) - (length(f) - skip)) > 0.1) throw NotShortened()
        if (!short.renameTo(f)) throw NotShortened()
    }

    /** Con un nome suo, perché nel registro finisce solo quello. */
    class NotShortened : IOException()

    /** Oltre il limite si buttano le frasi più vecchie. */
    private fun tidy() {
        val all = dir.listFiles { f -> f.name.endsWith(".ogg") } ?: return
        var size = all.sumOf { it.length() }
        if (size <= MAX_BYTES) return
        for (f in all.sortedBy { it.lastModified() }) {
            size -= f.length()
            f.delete()
            if (size <= MAX_BYTES * 3 / 4) return
        }
    }

    companion object {
        /** Il servizio ne regala un milione al mese: metà resta per le frasi registrate altrove e per chi reinstalla l'app, che riparte da zero. */
        const val MONTH_CHARS = 500_000
        private const val TAKES = 3
        /** Semitoni: provato su 413 frasi, trova 112 domande su 113 e ne scambia per domande 12 su 300 che non lo sono. */
        private const val RISE_OK = 3.0
        private const val RETRY_MS = 30_000L
        private const val RETRY_MAX_MS = 900_000L
        private const val MAX_BYTES = 80_000_000L
    }
}
