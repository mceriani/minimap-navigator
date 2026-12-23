package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min

/**
 * Quello che lo stile da solo non sa disegnare attorno all'auto: rotonde, raccordi e puntini (vedi [RoadShapes]), la strada percorsa, e i
 * distributori e parcheggi spostati di fianco alle strade larghe. Si calcola fuori dal thread che disegna, e basta finché [covers] dice sì.
 */
class RoadPicture private constructor(private val from: View, val shapes: RoadShapes.Shapes, val ridden: List<RoadShapes.Ridden>,
                                      val shadows: Shadows, private val fuelPlaces: Places, private val parkingPlaces: Places) {
    val fuels: List<LL> = fuelPlaces.at.values.toList()
    val parkings: List<LL> = parkingPlaces.at.values.toList()

    /**
     * Le ombre dei palazzi attorno a [middle], fino a [reachM] metri. In centro sono migliaia: finché bastano resta lo stesso oggetto, così
     * chi disegna sa che non le deve rimandare alla mappa.
     */
    class Shadows(private val middle: LL, private val reachM: Double, private val tiles: Set<RoadTile>, val shapes: List<List<LL>>) {
        fun covers(view: View, now: Set<RoadTile>) = now == tiles && Geo.distance(view.middle.lat, view.middle.lon, middle.lat, middle.lon) + view.reachM < reachM
    }

    /** Dove si disegna ogni icona, spostata di fianco alla strada, e per quale ingrandimento ([Parkings.step]). */
    private class Places(val step: Double, val at: Map<LL, LL>)

    /** Da dove si guarda. [radiusM]: metri dall'auto al bordo più vicino, come [Geo.viewRadiusFor]. */
    data class View(val car: LL, val heading: Double, val zoom: Double, val radiusM: Double, val round: Boolean) {
        /** Il centro di quello che si vede: l'auto sta in basso. */
        val middle: LL = Geo.move(car.lat, car.lon, heading, radiusM * (if (round) 0.39 else 0.52)).let { (la, lo) -> LL(la, lo) }
        private val halfM = radiusM * (if (round) 1.0 else 1.6)
        /** Un margine per la strada che si fa prima del prossimo calcolo. */
        val reachM = halfM + radiusM * MARGIN + 20
        val crumbsM = min(CRUMBS_MAX_M, reachM)

        /** true se [p] si vede, o si potrebbe vedere prima del prossimo calcolo. */
        fun sees(p: LL) = Geo.distance(p.lat, p.lon, middle.lat, middle.lon) < reachM * 1.1
    }

    /** true se per [now] va ancora bene: più o meno lo stesso posto e lo stesso ingrandimento. */
    fun covers(now: View): Boolean = now.round == from.round && abs(now.zoom - from.zoom) < ZOOM_STEP &&
        Geo.distance(now.middle.lat, now.middle.lon, from.middle.lat, from.middle.lon) < from.radiusM * MARGIN

    companion object {
        private const val MARGIN = 0.3
        private const val ZOOM_STEP = 0.1
        /** Da più lontano i puntini sono più piccoli di un punto dello schermo. */
        private const val CRUMBS_MAX_M = 450.0
        /** Quanto è lunga l'ombra di un palazzo, in metri. Una corta ce l'hanno anche le case basse, se no in paese non si noterebbe niente. */
        private const val SHADOW_MIN_M = 4.5
        private const val SHADOW_SLOPE = 0.3
        private const val SHADOW_MAX_M = 20.0
        /** Quanto terreno in più coprono, in parti del raggio della vista: di più vuol dire rifarle meno spesso, ma più grandi. */
        private const val SHADOW_SPARE = 0.6
        private const val LINE_STEP_M = 10.0
        /** Quanta strada davanti si guarda: più in là la linea non è nemmeno colorata. */
        private const val AHEAD_MAX_M = 4000.0
        private val NO_SHADOWS = Shadows(LL(0.0, 0.0), 0.0, emptySet(), emptyList())

        /**
         * [line] è la linea del viaggio, con l'auto a [done] metri su [endM]; [lights] i semafori disegnati, e se sono quelli grandi.
         * [minor]: si disegnano anche strade private e accessi; [heights]: anche le ombre dei palazzi. [before] è il disegno di prima: le
         * icone che lì andavano bene restano dove sono.
         */
        fun of(view: View, tiles: Collection<RoadTile>, line: TripLine?, done: Double, endM: Double, minor: Boolean,
               parkings: List<Parking>, fuels: List<LL>, lights: List<Pair<LL, Boolean>>, heights: Boolean = false, before: RoadPicture? = null): RoadPicture {
            val roads = tiles.flatMap { it.drawn }
            // La strada percorsa ha la stessa larghezza anche dietro l'auto, finché si vede.
            val start = line?.let { behind(it, done, view) } ?: 0.0
            val stop = line?.let { ahead(it, done, endM, view) } ?: 0.0
            val ridden = line?.road(start, stop).orEmpty().map { RoadShapes.Ridden(it.points, it.size.toInt()) }
            val shapes = RoadShapes(view.car.lat).build(roads, tiles.flatMap { it.greens }, view.middle, view.zoom, view.reachM, view.crumbsM,
                line?.between(start, stop).orEmpty(), ridden) { minor || !it.private }
            fun seen(l: List<LL>) = l.filter { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < view.reachM * 1.5 }
            // Il posto di un'icona vale per tutto il mezzo livello di zoom: calcolato su quello esatto, si sposterebbe di continuo.
            fun aside(l: List<LL>, was: Places?): Places {
                val step = Parkings.step(view.zoom, was?.step ?: 0.0)
                val icons = seen(l)
                return Places(step, icons.zip(RoadShapes(view.car.lat).offTheRoad(icons, roads, ridden, lights, Parkings.range(step), view.car.lat, was?.at.orEmpty())).toMap())
            }
            return RoadPicture(view, shapes, ridden, if (heights && view.zoom > MapStyle.SHADOW_MIN_ZOOM - ZOOM_STEP) shadows(tiles.toSet(), view, before?.shadows) else NO_SHADOWS, aside(fuels, before?.fuelPlaces),
                aside(parkings.map { it.at }, before?.parkingPlaces))
        }

        /**
         * Da che metro della linea si segna la strada percorsa: da dove è entrata l'ultima volta nella vista. Girando attorno a un isolato
         * la strada di prima può rientrare da un'altra parte, e lì ne resterebbe un pezzo staccato. Se invece l'isolato si vede tutto, tutto il
         * giro resta segnato.
         */
        private fun behind(line: TripLine, done: Double, view: View): Double {
            var m = done
            while (m > 0 && view.sees(line.at(m))) m -= LINE_STEP_M
            return m
        }

        /** Fin dove si segna davanti: l'ultimo punto che si vede, anche se in mezzo la strada esce dalla vista. Sotto la linea deve esserci sempre. */
        private fun ahead(line: TripLine, done: Double, endM: Double, view: View): Double {
            val end = min(endM, done + AHEAD_MAX_M)
            var m = end
            while (m > done && !view.sees(line.at(m))) m -= LINE_STEP_M
            return min(end, m + LINE_STEP_M)
        }

        /** Le ombre cadono sempre a sud est, come se il sole fosse fermo: girano con la mappa e con i palazzi. */
        private fun shadows(tiles: Set<RoadTile>, view: View, before: Shadows?): Shadows {
            if (before?.covers(view, tiles) == true) return before
            val reachM = view.reachM + view.radiusM * SHADOW_SPARE
            val kx = cos(Math.toRadians(view.car.lat))
            return Shadows(view.middle, reachM, tiles, tiles.flatMap { it.buildings }.flatMap { b ->
                val m = min(SHADOW_MAX_M, SHADOW_MIN_M + b.heightM * SHADOW_SLOPE) / 111_320
                b.shadow(m * 0.6 / kx, -m * 0.8, kx) { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < reachM + 80 }
            })
        }
    }
}
