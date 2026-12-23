package it.minimapnav

import java.security.MessageDigest

/**
 * Tutte le frasi senza nomi che la voce può dire. Sono registrate prima e stanno nell'app, così le indicazioni si sentono anche dove non
 * c'è rete. L'elenco si ricava dalle stesse funzioni che parlano durante il viaggio: una frase cambiata lì cambia anche qui, e una prova
 * controlla che non ne manchi nessuna.
 */
object VoicePhrases {
    /** Per sentire com'è la voce, dalle impostazioni. */
    const val SAMPLE = "Questa è la mia voce."

    /** Il nome del file con la registrazione di [phrase]. Dipende solo dalle parole: cambiandole serve una registrazione nuova. */
    fun file(phrase: String): String =
        MessageDigest.getInstance("SHA-1").digest(phrase.toByteArray()).take(8).joinToString("") { "%02x".format(it) } + ".ogg"

    fun all(): List<String> {
        val out = LinkedHashSet<String>()
        val turns = Turn.entries.filter { it != Turn.STRAIGHT }
            .flatMap { t -> if (t == Turn.ROUNDABOUT) (0..VoiceGuide.MAX_EXIT).map { Cue("", t, 0.0, exit = it) } else listOf(Cue("", t, 0.0)) }
        for (c in turns) {
            for (m in VoiceGuide.SPOKEN_M) out += VoiceGuide.ahead(c, m.toDouble()).plain
            for (l in 1..3) out += VoiceGuide.ahead(c.copy(lights = l), 300.0).plain
            out += VoiceGuide.immediate(c, null).plain
            for (n in turns) if (c.turn != Turn.ARRIVE && n.turn != Turn.ARRIVE) out += VoiceGuide.immediate(c, n).plain
        }
        // Mezzi chilometri fino a dieci, poi interi fino a cento, poi decine: l'Italia intera sta dentro i 1.400.
        for (h in 4..19) out += VoiceGuide.onward(h * 500.0)
        for (km in 10..99) out += VoiceGuide.onward(km * 1_000.0)
        for (km in 100..1_400 step 10) out += VoiceGuide.onward(km * 1_000.0)
        out += listOf(VoiceGuide.RECALC, VoiceGuide.CLOSED, VoiceGuide.CLOSED_ANYWAY, VoiceGuide.NO_ANSWER, VoiceGuide.NO_ROUTE, VoiceGuide.NO_WAY,
            VoiceGuide.GPS_LOST, VoiceGuide.ARRIVED, SAMPLE)
        return out.toList()
    }
}
