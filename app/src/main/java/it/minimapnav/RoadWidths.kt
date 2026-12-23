package it.minimapnav

/**
 * Quanto sono larghe le strade sulla mappa, in dp, a ogni zoom. Le proporzioni sono quelle del primo prototipo: via 12, principale 18,
 * superstrada 24, bordo 3 per lato. Le usano sia lo stile della mappa sia le forme calcolate dall'app ([RoadShapes]), che devono combaciare.
 */
object RoadWidths {
    /** Le grandezze di strada. Le stradine di servizio stanno sotto a tutte. */
    const val SERVICE = -1
    const val STREET = 0
    const val MAIN = 1
    const val FAST = 2

    /** Una misura che cambia con lo zoom, in linea retta tra un gradino e l'altro. */
    class Table(val zooms: List<Double>, val dp: List<Double>) {
        fun at(zoom: Double): Double {
            val i = zooms.indexOfFirst { it >= zoom }
            if (i < 0) return dp.last()
            if (i == 0) return dp[0]
            return dp[i - 1] + (dp[i] - dp[i - 1]) * (zoom - zooms[i - 1]) / (zooms[i] - zooms[i - 1])
        }

        fun times(k: Double) = Table(zooms, dp.map { round2(it * k) })
    }

    private val ZOOMS = listOf(12.0, 13.5, 14.0, 14.4, 15.0, 15.2, 15.5, 16.0, 16.25, 16.6, 17.0, 18.0)
    val street = Table(ZOOMS, listOf(1.5, 1.9, 2.25, 2.95, 6.1, 7.9, 10.4, 14.63, 17.1, 19.57, 22.14, 29.87))
    val service = Table(listOf(12.0, 14.0, 14.4, 15.0, 16.0, 17.0, 18.0), listOf(0.4, 1.2, 1.6, 3.4, 8.0, 12.0, 16.5))
    val main = street.times(1.5)
    val fast = street.times(2.0)

    /**
     * La strada che si percorre: larga come una principale anche se è una via, così ai lati del percorso resta sempre visibile, e da
     * lontano mai sotto una misura che si vede bene.
     */
    val ridden = Table(ZOOMS, main.dp.zip(listOf(6.6, 8.2, 9.3, 10.3, 11.8, 12.4, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)) { a, b -> maxOf(a, b) })

    /** La linea colorata sta dentro la strada: ne occupa metà. */
    val route = ridden.times(0.52)

    fun of(size: Int) = when (size) { SERVICE -> service; STREET -> street; MAIN -> main; else -> fast }

    /** Il bordo, contando tutti e due i lati: un quarto della via per lato. */
    fun edge(zoom: Double): Double = street.at(zoom) / 2

    /** Le stradine hanno un bordo più sottile. */
    const val SERVICE_EDGE = 0.45

    const val RAMP = 0.78

    /** Carreggiata a senso unico di una strada grande: più stretta, le due metà insieme fanno la strada intera. */
    fun half(zoom: Double): Double = when {
        zoom <= 14.4 -> 0.6
        zoom >= 15.4 -> 0.76
        else -> 0.6 + (zoom - 14.4) * 0.16
    }

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
}
