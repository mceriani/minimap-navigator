package it.minimapnav

import kotlin.math.abs
import kotlin.math.min

/**
 * Quello che lo stile da solo non sa disegnare attorno all'auto: rotonde, raccordi e puntini (vedi [RoadShapes]), la strada percorsa, e i
 * distributori e parcheggi spostati di fianco alle strade larghe. Si calcola fuori dal thread che disegna, e basta finché [covers] dice sì.
 */
class RoadPicture private constructor(private val from: View, val shapes: RoadShapes.Shapes, val ridden: List<RoadShapes.Ridden>,
                                      val fuels: List<LL>, val parkings: List<LL>) {
    /** Da dove si guarda. [radiusM]: metri dall'auto al bordo più vicino, come [Geo.viewRadiusFor]. */
    data class View(val car: LL, val heading: Double, val zoom: Double, val radiusM: Double, val round: Boolean) {
        /** Il centro di quello che si vede: l'auto sta in basso. */
        val middle: LL = Geo.move(car.lat, car.lon, heading, radiusM * (if (round) 0.39 else 0.52)).let { (la, lo) -> LL(la, lo) }
        private val halfM = radiusM * (if (round) 1.0 else 1.6)
        /** Un margine per la strada che si fa prima del prossimo calcolo. */
        val reachM = halfM + radiusM * MARGIN + 20
        val crumbsM = min(CRUMBS_MAX_M, reachM)
    }

    /** true se per [now] va ancora bene: più o meno lo stesso posto e lo stesso ingrandimento. */
    fun covers(now: View): Boolean = now.round == from.round && abs(now.zoom - from.zoom) < ZOOM_STEP &&
        Geo.distance(now.middle.lat, now.middle.lon, from.middle.lat, from.middle.lon) < from.radiusM * MARGIN

    companion object {
        private const val MARGIN = 0.3
        private const val ZOOM_STEP = 0.1
        /** Da più lontano i puntini sono più piccoli di un punto dello schermo. */
        private const val CRUMBS_MAX_M = 450.0

        /**
         * [line] è la linea del viaggio, con l'auto a [done] metri su [endM]; [lights] i semafori disegnati, e se sono quelli grandi.
         * [minor]: si disegnano anche strade private e accessi.
         */
        fun of(view: View, tiles: Collection<RoadTile>, line: TripLine?, done: Double, endM: Double, minor: Boolean,
               parkings: List<Parking>, fuels: List<LL>, lights: List<Pair<LL, Boolean>>): RoadPicture {
            val roads = tiles.flatMap { it.drawn }
            // La strada percorsa ha la stessa larghezza anche dietro l'auto, fin dove si vede.
            val near = view.reachM * 1.5 + 60
            val ridden = line?.road(done - near, min(endM, done + near)).orEmpty().map { RoadShapes.Ridden(it.points, it.size.toInt()) }
            val shapes = RoadShapes(view.car.lat).build(roads, tiles.flatMap { it.greens }, view.middle, view.zoom, view.reachM, view.crumbsM,
                line?.between(done - near, min(endM, done + near)).orEmpty(), ridden) { minor || !it.private }
            fun seen(l: List<LL>) = l.filter { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < view.reachM * 1.5 }
            fun aside(l: List<LL>) = RoadShapes(view.car.lat).offTheRoad(l, roads, ridden, lights, view.zoom, view.car.lat)
            return RoadPicture(view, shapes, ridden, aside(seen(fuels)), aside(seen(parkings.map { it.at })))
        }
    }
}
