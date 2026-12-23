package it.minimapnav

import kotlin.math.log2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Sente due difetti delle frasi create da Google: finire come una domanda ([rise]) e prendere fiato prima di parlare ([start]).
 *
 * La stessa frase esce ogni volta con un tono diverso, e circa una volta su venti sale in fondo: "Gira a destra?" fa venire il dubbio proprio
 * quando non deve.
 */
object ToneCheck {
    /**
     * Quanto sale il tono in fondo, in semitoni: 0 se la frase chiude in basso, come un'affermazione. [x] è il suono tra -1 e 1, [rate] i
     * campioni al secondo.
     */
    fun rise(x: FloatArray, rate: Int): Double {
        val tones = tones(x, rate)
        if (tones.size < 20) return 0.0
        val mid = tones.map { it.second }.sorted()[tones.size / 2]
        val end = tones.last().first
        val last = tones.takeLast(8).map { it.second }.sorted()[4]
        val low = tones.filter { it.first > end - 0.45 }.map { it.second }.sorted().let { it[it.size / 20] }
        // Salire un po' da molto in basso è normale: conta solo se si finisce anche sopra il tono medio della frase, o quasi.
        return if (last < mid - 3) 0.0 else max(0.0, last - low)
    }

    /**
     * I secondi da saltare all'inizio: il silenzio e il respiro, che in auto fanno arrivare tardi l'indicazione. La voce comincia dove si sente
     * una nota per un po', o prima, dove il suono è troppo forte per essere un respiro: la botta di una T o di una P.
     */
    fun start(x: FloatArray, rate: Int): Double {
        val step = rate / 200
        val power = FloatArray(x.size / step) { i -> var s = 0f; for (k in 0 until step) s += x[i * step + k] * x[i * step + k]; sqrt(s / step) }
        val loud = power.maxOrNull() ?: return 0.0
        // Ogni nota è misurata su un pezzo di 0,04 secondi: il suo momento è a metà.
        val notes = tones(x, rate).map { it.first + 0.02 }.filter { power[(it * 200).toInt()] > loud * 0.05 }
        val sung = notes.indices.firstOrNull { it + 3 < notes.size && notes[it + 3] - notes[it] < 0.035 }?.let { notes[it] } ?: return 0.0
        val from = minOf(sung, power.indexOfFirst { it > loud * 0.12 } / 200.0)
        // Nessuna frase comincia così tardi: vuol dire che la prima parola non si è sentita, e tagliarla sarebbe peggio del respiro.
        return if (from < LEAD + 0.06 || from > LATEST) 0.0 else from - LEAD
    }

    /** Tempo e altezza della voce, in semitoni, dove c'è una voce. */
    private fun tones(x: FloatArray, rate: Int): List<Pair<Double, Double>> {
        // A 8.000 campioni al secondo il tono si misura altrettanto bene e i conti sono molti meno.
        val step = max(1, rate / 8_000)
        val y = FloatArray(x.size / step) { i -> var s = 0f; for (k in 0 until step) s += x[i * step + k]; s / step }
        val r = rate.toDouble() / step
        val size = (r * 0.04).toInt()
        val from = (r / MAX_HZ).toInt()
        val to = (r / MIN_HZ).toInt()
        val hop = (r / 100).toInt()
        val loud = y.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
        val out = ArrayList<Pair<Double, Double>>()
        val match = DoubleArray(to + 2)
        var i = 0
        while (i + size + to + 1 < y.size) {
            var here = 0.0
            for (k in 0 until size) here += y[i + k] * y[i + k]
            if (sqrt(here / size) > loud * 0.02) {
                for (lag in from - 1..to + 1) {
                    var both = 0.0
                    var there = 0.0
                    for (k in 0 until size) {
                        both += y[i + k] * y[i + k + lag]
                        there += y[i + k + lag] * y[i + k + lag]
                    }
                    match[lag] = both / sqrt(here * there + 1e-12)
                }
                val best = (from..to).maxOf { match[it] }
                // Anche il doppio del periodo somiglia: vale il primo che somiglia quasi quanto il migliore.
                val lag = (from..to).firstOrNull { match[it] >= best - 0.08 && match[it] >= match[it - 1] && match[it] >= match[it + 1] }
                if (best > 0.6 && lag != null) out.add(i / r to 12 * log2(r / lag))
            }
            i += hop
        }
        return out
    }

    /** Quanto si lascia prima della voce, perché le consonanti sorde non si perdano. */
    private const val LEAD = 0.075
    private const val LATEST = 1.2
    private const val MIN_HZ = 90.0
    private const val MAX_HZ = 500.0
}
