package it.minimapnav

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

object Geo {
    private const val EARTH_M_PER_DEG = 111_320.0
    /** Da qui in su MapLibre usa i riquadri di zoom 14, i più precisi che ci sono. */
    const val FINEST_ZOOM = 14.01
    /** Quanti riquadri di zoom 14 ci sono in un giro del mondo. */
    const val TILES = 16384

    /**
     * Livello di zoom di MapLibre per vedere [viewRadiusM] metri in [radiusDp] punti di schermo.
     * In MapLibre a zoom 0 il mondo intero è largo 512 punti.
     */
    fun zoomFor(viewRadiusM: Double, radiusDp: Double, lat: Double): Double {
        return ln(metersPerDp(0.0, lat) * radiusDp / viewRadiusM) / ln(2.0)
    }

    /** Quanti metri di strada ci sono in un punto di schermo a questo [zoom]. */
    fun metersPerDp(zoom: Double, lat: Double): Double =
        40_075_016.686 * cos(Math.toRadians(lat)) / 512.0 / 2.0.pow(zoom)

    /** Quanto lontano mostrare davanti all'auto: più veloce vado, più lontano vedo. */
    /** Velocità (km/h) -> metri visibili attorno all'auto: vicino in città, largo solo in autostrada. */
    private val ZOOM_TABLE = listOf(0.0 to 110.0, 30.0 to 130.0, 50.0 to 170.0, 70.0 to 250.0,
        90.0 to 380.0, 110.0 to 520.0, 130.0 to 650.0)

    fun viewRadiusFor(speedMs: Float): Double {
        val kmh = speedMs * 3.6
        if (kmh <= ZOOM_TABLE.first().first) return ZOOM_TABLE.first().second
        for (i in 1 until ZOOM_TABLE.size) {
            val (v0, r0) = ZOOM_TABLE[i - 1]
            val (v1, r1) = ZOOM_TABLE[i]
            if (kmh <= v1) return r0 + (r1 - r0) * (kmh - v0) / (v1 - v0)
        }
        return ZOOM_TABLE.last().second
    }

    /** Raggio a cui nella vista tonda si cominciano a distinguere le corsie: vicino a una manovra si arriva fin qui. */
    const val LANES_RADIUS = 230.0

    /**
     * Metri da mostrare nella vista tonda quando si avvicina una manovra a [turnM] metri. Lontano dalle manovre decide
     * la velocità ([base]). Quando la manovra può starci tutta, con un pezzo di strada dopo, la mappa mostra fin lì e poi
     * si stringe piano mentre ci si avvicina, fino a [LANES_RADIUS]: anche in autostrada, così a uscite e bivi si vedono
     * le corsie. A parità di velocità e distanza lo zoom è quindi sempre lo stesso.
     * [aheadShare] = parte del raggio libera davanti all'auto. Il limite non scende mai sotto i 400 m: fermi al semaforo
     * la svolta deve restare in vista, senza che la mappa si stringa e si riallarghi. In autostrada non supera i 600 m
     * (o [base], se è di più): oltre, le strade diventano fili. [thenM] = distanza della svolta dopo, se è vicina: se ci
     * stanno si vedono tutte e due; se ci sta solo la prima la mappa resta larga al limite finché entra anche la
     * seconda, così si allarga una volta sola e poi si stringe soltanto. Se nessuna ci sta resta [base].
     */
    fun radiusForTurn(base: Double, turnM: Double, aheadShare: Double, thenM: Double? = null): Double {
        val limit = max(base, min(max(base * 2.4, 400.0), 600.0))
        fun need(m: Double) = (m + 50) / aheadShare
        if (need(turnM) > limit) return base
        return need(thenM ?: turnM).coerceIn(min(base, LANES_RADIUS), limit)
    }

    /**
     * Vista tonda (cerchio di raggio 360): velocità, ora di arrivo e chilometri sono in linea, con le cifre a 604
     * dall'alto; velocità e chilometri a 150 dal centro. I centri sono fissi: il numero non si sposta da 99 a 100.
     */
    const val DIAL_NUMBER_X = 150f
    const val DIAL_NUMBER_Y = 604f

    /** Con le barre colorate ai lati velocità e chilometri stanno più vicini al centro e più in alto, e l'ora di arrivo in fondo. */
    const val BARS_NUMBER_X = 132f
    const val BARS_NUMBER_Y = 592.5f
    const val BARS_ARRIVAL_Y = 658f

    /** Riga del viaggio sotto i numeri: altezza, inizio, fine, e bordi della sua fascetta scura (bandierina compresa). */
    const val DIAL_TRIP_Y = 670f
    const val DIAL_TRIP_X0 = 236f
    const val DIAL_TRIP_X1 = 460f
    const val DIAL_TRIP_LEFT = 222f
    const val DIAL_TRIP_RIGHT = 500f

    /** L'auto nella vista tonda, dall'alto; la bandierina della meta, alta 75; e fin dove può salire: a 0,52 raggi dal centro. */
    const val DIAL_CAR_Y = 500f
    const val DIAL_FLAG = 75f
    const val DIAL_FLAG_LIMIT = 0.52f

    /**
     * Vista tonda: quanta parte del raggio resta libera dall'auto alle scritte in alto, per lo zoom vicino a una manovra.
     * Con la svolta dopo ([hasThen]) c'è una scritta in più. Quando si arriva ([arriving]) sopra la meta ci deve stare
     * anche la bandierina, che così entra in vista insieme alla fine della strada.
     */
    fun dialAheadShare(hasThen: Boolean, arriving: Boolean): Double =
        (DIAL_CAR_Y - (if (hasThen) 190 else 140) - (if (arriving) DIAL_FLAG else 0f)) / 360.0

    /** Vista tonda: quanto è largo il cerchio a [y] dall'alto. */
    fun dialWidthAt(y: Float): Float = 2 * sqrt((360.0 * 360 - (y - 360.0) * (y - 360)).coerceAtLeast(0.0)).toFloat()

    /** I riquadri di mappa più dettagliati (zoom 14) toccati da un quadrato di [meters] metri attorno al punto. */
    fun tilesAround(p: LL, meters: Double): Set<Pair<Int, Int>> {
        val (north, east) = move(p.lat, p.lon, PI / 4, meters * sqrt(2.0))
        val (south, west) = move(p.lat, p.lon, PI * 5 / 4, meters * sqrt(2.0))
        val n = TILES
        fun x(lon: Double) = ((lon + 180) / 360 * n).toInt()
        fun y(lat: Double) = ((1 - ln(tan(Math.toRadians(lat)) + 1 / cos(Math.toRadians(lat))) / PI) / 2 * n).toInt()
        val out = HashSet<Pair<Int, Int>>()
        for (tx in x(west)..x(east)) for (ty in y(north)..y(south)) out.add(tx to ty)
        return out
    }

    /** Sposta un punto di [meters] metri nella direzione [heading] (radianti, 0 = nord, senso orario). */
    fun move(lat: Double, lon: Double, heading: Double, meters: Double): Pair<Double, Double> {
        val dLat = cos(heading) * meters / EARTH_M_PER_DEG
        val dLon = sin(heading) * meters / (EARTH_M_PER_DEG * cos(Math.toRadians(lat)))
        return Pair(lat + dLat, lon + dLon)
    }

    /** Differenza tra due angoli riportata tra -PI e PI. */
    fun angleDiff(to: Double, from: Double): Double {
        var d = to - from
        while (d > PI) d -= 2 * PI
        while (d < -PI) d += 2 * PI
        return d
    }

    /** Direzione da A a B in radianti (0 = nord, senso orario). */
    fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dx = (lon2 - lon1) * cos(Math.toRadians(lat1))
        val dy = lat2 - lat1
        return kotlin.math.atan2(dx, dy)
    }

    /** Distanza approssimata in metri tra due punti vicini. */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dx = (lon2 - lon1) * EARTH_M_PER_DEG * cos(Math.toRadians(lat1))
        val dy = (lat2 - lat1) * EARTH_M_PER_DEG
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    fun distance(a: LL, b: LL): Double = distance(a.lat, a.lon, b.lat, b.lon)
}
