package it.minimapnav

import java.util.Locale

/**
 * Quanto va liscio il disegno mentre si preparano i quadrati, e quanto quando non se ne prepara nessuno: i conti sono divisi per quanti se ne
 * fanno insieme. Serve solo per il registro.
 */
class TiltPace {
    /** Un tipo di fotogrammi, divisi per quanti quadrati si facevano. */
    private class Tally {
        val frames = IntArray(MOST + 1)
        val slow = IntArray(MOST + 1)
        val worstMs = DoubleArray(MOST + 1)

        fun add(ms: Double, busy: Int) {
            val b = busy.coerceIn(0, MOST)
            frames[b]++
            if (ms > SLOW_MS) slow[b]++
            worstMs[b] = maxOf(worstMs[b], ms)
        }

        fun told(b: Int) = String.format(Locale.US, "%d (%d lenti, il peggiore %.0f ms)", frames[b], slow[b], worstMs[b])
    }

    private var app = Tally()
    private var map = Tally()
    private var since = 0L

    /** Un fotogramma dell'app arrivato [ms] millisecondi dopo quello prima, con [busy] quadrati in lavorazione. Ogni tanto ritorna la riga per il registro. */
    @Synchronized
    fun frame(timeMs: Long, ms: Double, busy: Int): String? {
        if (since == 0L) since = timeMs
        // Una pausa così lunga non è uno scatto: l'app era chiusa.
        if (ms < AWAY_MS) app.add(ms, busy)
        if (timeMs - since < EVERY_MS) return null
        since = timeMs
        val text = (0..MOST).filter { app.frames[it] + map.frames[it] > 0 }.joinToString("; ") { "con $it quadrati insieme app ${app.told(it)}, mappa ${map.told(it)}" }
        app = Tally()
        map = Tally()
        return if (text.isEmpty()) null else "fluidità: $text"
    }

    /** La mappa ha disegnato un fotogramma, e ci ha messo [ms] millisecondi. */
    @Synchronized
    fun drawn(ms: Double, busy: Int) = map.add(ms, busy)

    private companion object {
        const val MOST = TiltCells.WORKERS
        /** Come nella vista dall'alto: oltre si vede uno scatto. */
        const val SLOW_MS = 25.0
        const val AWAY_MS = 3000.0
        const val EVERY_MS = 10_000L
    }
}
