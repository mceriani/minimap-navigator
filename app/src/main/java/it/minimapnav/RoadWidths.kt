package it.minimapnav

import kotlin.math.floor
import kotlin.math.min

/**
 * Quanto sono larghe le strade sulla mappa, in dp, a ogni zoom. Le proporzioni sono quelle del primo prototipo: via 12, principale 18,
 * superstrada 24, bordo 3 per lato. Le usano sia lo stile della mappa sia le forme calcolate dall'app ([RoadShapes]), che devono combaciare.
 */
object RoadWidths {
    /** Le grandezze di strada. Le stradine di servizio stanno sotto a tutte. */
    /** Le strade sterrate senza nome, tra i campi: tratteggiate (vedi [Tracks]), non hanno una larghezza come le altre. */
    const val TRACK = -2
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

    // Da vicino, cioè sotto i 45 all'ora, non si allargano quasi più: si avvicinano alla larghezza vera, e tra due strade affiancate resta il terreno.
    // Solo zoom interi: una larghezza che dipende anche dalla strada (rampa, senso unico, strada percorsa) il motore della mappa la calcola solo
    // lì, e in mezzo va in linea retta. Con altri gradini lo stile e le forme calcolate qui non combacerebbero.
    private val ZOOMS = listOf(12.0, 13.0, 14.0, 15.0, 16.0, 17.0, 18.0)
    val street = Table(ZOOMS, listOf(1.5, 1.75, 2.25, 6.1, 14.63, 19.8, 24.0))
    val service = Table(ZOOMS, listOf(0.4, 0.8, 1.2, 3.4, 8.0, 10.5, 13.0))
    val track = Table(ZOOMS, listOf(0.8, 1.2, 1.6, 2.4, 4.0, 5.2, 6.5))
    val main = street.times(1.5)
    val fast = street.times(2.0)

    /**
     * La strada che si percorre: più larga di una via, così ai lati del percorso resta sempre visibile. Da lontano è come una principale, e mai
     * sotto una misura che si vede bene. Da vicino quasi non cresce più, se no coprirebbe quello che le corre di fianco.
     */
    val ridden = Table(ZOOMS, listOf(6.6, 7.7, 9.3, 11.8, 21.95, 24.0, 29.0))

    /** La linea colorata sta dentro la strada: ne occupa metà. */
    val route = ridden.times(0.52)

    fun of(size: Int) = when (size) { TRACK -> track; SERVICE -> service; STREET -> street; MAIN -> main; else -> fast }

    /**
     * Il bordo, contando tutti e due i lati: un quarto della via per lato, come nelle immagini approvate, che sono tra i 37 e i 47 all'ora. Da più
     * vicino, da fermi o in coda, la strada si allarga ma il bordo resta fine.
     */
    fun edge(zoom: Double): Double = min(street.at(zoom) / 2, EDGE_MAX_DP)
    private const val EDGE_MAX_DP = 7.3

    /** Le stradine hanno un bordo più sottile. */
    const val SERVICE_EDGE = 0.45

    /** Corsie di parcheggio e vie private. */
    const val QUIET = 0.6
    const val RAMP = 0.78
    /** Le rampe che, larghe come le altre, non si distinguerebbero mai dalla loro strada (vedi [Ramps]). */
    const val SLIM = 0.65

    /** Carreggiata a senso unico di una strada grande: più stretta, le due metà insieme fanno la strada intera. */
    fun half(zoom: Double): Double = 0.6 + (zoom - 14).coerceIn(0.0, 2.0) * 0.08

    /** Quanto è larga la strada [r] disegnata, in dp e senza bordo: rampe e carreggiate separate sono più strette. */
    fun drawn(r: DrawnRoad, zoom: Double): Double {
        fun at(z: Double) = of(r.size).at(z) * when {
            r.quiet -> QUIET
            r.ramp && r.size <= STREET -> RAMP
            r.size > STREET && (r.ramp || r.half) -> half(z) * (if (r.slim) SLIM else 1.0)
            else -> 1.0
        }
        val low = floor(zoom)
        return at(low) + (at(low + 1) - at(low)) * (zoom - low)
    }

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
}
