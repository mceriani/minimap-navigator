package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow

/**
 * Quello che lo stile da solo non sa disegnare attorno all'auto: rotonde, raccordi e spazi stretti (vedi [RoadShapes]), la strada percorsa, e i
 * distributori e parcheggi spostati di fianco alle strade larghe. Si calcola fuori dal thread che disegna, e basta finché [covers] dice sì.
 */
class RoadPicture private constructor(private val from: View,
                                      /** La linea del viaggio, e da che metro è segnata come strada percorsa. */
                                      private val line: TripLine?,
                                      /** La stessa linea come si disegna, spostata insieme alla sua strada (vedi [RoadLines]). */
                                      val shown: TripLine?, private val lines: RoadLines, private val start: Double,
                                      val shapes: RoadShapes.Shapes, val ridden: List<RoadShapes.Ridden>,
                                      private val lanes: Lanes,
                                      /** Le stradine da disegnare qui attorno, che lo stile da solo non sa dividere (vedi [Lanes]). */
                                      val nearLanes: List<DrawnRoad>,
                                      /** Dove una stradina si stringe in una corsia spenta. */
                                      val narrowed: List<RoadShapes.Shape>,
                                      /** Le strade sterrate da tratteggiare. */
                                      val tracks: List<List<LL>>,
                                      val houses: Houses, private val fuelPlaces: Places, private val parkingPlaces: Places) {
    val fuels: List<LL> = fuelPlaces.at.values.toList()
    val parkings: List<LL> = parkingPlaces.at.values.toList()

    /** La linea [l] com'è disegnata qui. Se non è quella di questo disegno va calcolata, fuori dal thread che disegna. */
    fun onto(l: TripLine): TripLine = shown?.takeIf { l === line } ?: lines.onto(l)

    /** Un punto di una strada dei dati, che lì va verso [bearing]: dov'è in questo disegno. */
    fun onto(p: LL, bearing: Double): LL = lines.onto(p, bearing)

    /** Dove si disegna ogni icona, spostata di fianco alla strada, e per quale ingrandimento ([Parkings.step]). */
    private class Places(val step: Double, val at: Map<LL, LL>)

    /**
     * Da dove si guarda. [radiusM]: metri dall'auto al bordo più vicino, come [Geo.viewRadiusFor]. [toZoom]: l'ingrandimento a cui la mappa sta
     * andando. Prima del prossimo calcolo può già esserci arrivata, quindi si prepara anche quello che si vedrà lì.
     */
    data class View(val car: LL, val heading: Double, val zoom: Double, val radiusM: Double, val round: Boolean, val toZoom: Double = zoom) {
        /** Il centro di quello che si vede: l'auto sta in basso. */
        val middle: LL = Geo.move(car.lat, car.lon, heading, radiusM * (if (round) 0.39 else 0.52)).let { (la, lo) -> LL(la, lo) }
        /** L'ingrandimento per cui si disegna: quello a metà del tempo in cui questo disegno resterà sullo schermo. */
        val drawnAt = zoom + (toZoom - zoom) * HALFWAY
        private val halfM = radiusM * (if (round) 1.0 else 1.6)
        /** Quanto si allarga la vista mentre ci va: anche il centro si sposta in avanti, della stessa parte. */
        private val wider = 2.0.pow((zoom - toZoom).coerceIn(0.0, MAX_WIDER))
        /** Un margine per la strada che si fa prima del prossimo calcolo. */
        val reachM = (halfM + radiusM * MARGIN) * wider + 20
        /** true se da qui, o da dove si sta andando, le strade le disegna l'app. */
        val roads = maxOf(zoom, toZoom) >= MapStyle.ROADS_MIN_ZOOM - NEAR_MARGIN
        /** Lo stesso per i palazzi. */
        val near = maxOf(zoom, toZoom) >= MapStyle.HOUSES_MIN_ZOOM - NEAR_MARGIN
        val gapsM = min(GAPS_MAX_M, reachM)

        private fun away(p: LL) = Geo.distance(p.lat, p.lon, middle.lat, middle.lon)
        /** true se [p] si vede, o si potrebbe vedere prima del prossimo calcolo. */
        fun sees(p: LL) = away(p) < reachM * 1.1
        /** true se tutto quello che si vede da qui sta in quello che si è preparato per [before], comprese le strade un po' più in là. */
        fun inside(before: View) = round == before.round && away(before.middle) + halfM <= before.reachM * RoadShapes.FAR_REACH && (zoom < MapStyle.ROADS_MIN_ZOOM || before.roads) &&
            (zoom < MapStyle.HOUSES_MIN_ZOOM || before.near)
        /** I riquadri che si vedono. */
        fun tiles() = Geo.tilesAround(middle, halfM)
    }

    /** true se per [now] va ancora bene: più o meno lo stesso posto e lo stesso ingrandimento. */
    fun covers(now: View): Boolean = now.round == from.round && abs(now.zoom - from.drawnAt) < ZOOM_STEP &&
        Geo.distance(now.middle.lat, now.middle.lon, from.middle.lat, from.middle.lon) < from.radiusM * MARGIN

    /**
     * true se basta questo disegno, fatto con i riquadri [tiles], per tutto quello che si vede in [now]. Se no devono tornare anche le strade dello
     * stile: un riquadro può non essere arrivato, o l'ultimo calcolo può essere saltato, e una strada in meno è peggio di una disegnata due volte.
     */
    fun fills(now: View, tiles: Set<TileId>): Boolean = now.inside(from) && now.tiles().all { it in tiles }

    companion object {
        private const val MARGIN = 0.3
        private const val ZOOM_STEP = 0.1
        /** Palazzi e stradine si preparano un po' prima di arrivare all'ingrandimento da cui si vedono. */
        private const val NEAR_MARGIN = 0.3
        /** Quanti livelli di zoom si preparano al massimo in una volta, mentre la mappa si allarga. */
        private const val MAX_WIDER = 0.7
        /** Un disegno arriva dopo circa mezzo secondo e resta un altro secondo scarso: intanto la mappa fa questa parte della strada verso il nuovo zoom. */
        private const val HALFWAY = 0.6
        /** Da più lontano gli spazi da riempire sono più piccoli di un punto dello schermo. */
        private const val GAPS_MAX_M = 450.0
        private const val LINE_STEP_M = 10.0
        /** Metà della stradina dritta più lunga: i suoi punti possono essere tutti fuori dalla vista. */
        private const val LANE_MAX_M = 150.0
        /** Quanta strada davanti si guarda: più in là la linea non è nemmeno colorata. */
        private const val AHEAD_MAX_M = 4000.0

        /**
         * [line] è la linea del viaggio, con l'auto a [done] metri su [endM]; [lights] i semafori disegnati, e se sono quelli grandi.
         * [minor]: si disegnano anche strade private e accessi; [buildings]: anche i palazzi. [before] è il disegno di prima: le
         * icone che lì andavano bene restano dove sono.
         */
        fun of(view: View, tiles: Collection<RoadTile>, line: TripLine?, done: Double, endM: Double, minor: Boolean,
               parkings: List<Parking>, fuels: List<LL>, lights: List<Pair<LL, Boolean>>, buildings: Boolean = false, before: RoadPicture? = null): RoadPicture {
            val lanes = Lanes.of(tiles.toSet(), before?.lanes) { p -> before?.from?.sees(p) == true }
            // La strada percorsa ha la stessa larghezza anche dietro l'auto, finché si vede.
            val start = line?.let { behind(it, done, view, before) } ?: 0.0
            val stop = line?.let { ahead(it, done, endM, view) } ?: 0.0
            val lines = if (!view.roads) RoadLines.still(lanes.roads)
                else RoadLines.of(lanes.roads, view.middle, view.reachM * RoadShapes.FAR_REACH, view.drawnAt, line?.sharp(start, stop).orEmpty(), lanes.tracks)
            val roads = lines.roads
            val shown = line?.let(lines::onto)
            val ridden = shown?.road(start, stop).orEmpty().map { RoadShapes.Ridden(it.points, it.size.toInt()) }
            val shapes = RoadShapes(view.car.lat).build(roads, tiles.flatMap { it.greens }, view.middle, view.drawnAt, view.reachM, view.gapsM,
                shown?.between(start, stop).orEmpty(), ridden, shown?.sharp(start, stop).orEmpty(), before?.shapes?.slits, lines.between, lines.islands) { minor || !it.private }
            fun seen(l: List<LL>) = l.filter { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < view.reachM * 1.5 }
            // Il posto di un'icona vale per tutto il mezzo livello di zoom: calcolato su quello esatto, si sposterebbe di continuo.
            fun aside(l: List<LL>, was: Places?): Places {
                val step = Parkings.step(view.zoom, was?.step ?: 0.0)
                val icons = seen(l)
                return Places(step, icons.zip(RoadShapes(view.car.lat).offTheRoad(icons, roads, ridden, lights, Parkings.range(step), view.car.lat, was?.at.orEmpty())).toMap())
            }
            val near = if (!view.roads) emptyList() else roads.filter { r ->
                r.size == RoadWidths.SERVICE && !r.tunnel && (minor || !r.private) && r.points.any { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < view.reachM * 1.5 + LANE_MAX_M }
            }
            val (nearLanes, narrowed) = RoadShapes(view.car.lat).lanes(near, roads, view.drawnAt)
            val tracks = if (!view.roads) emptyList() else Tracks.dashes(lines.tracks.filter { t -> t.points.any { Geo.distance(it.lat, it.lon, view.middle.lat, view.middle.lon) < view.reachM * 1.5 + LANE_MAX_M } }, roads, view.drawnAt)
            return RoadPicture(view, line, shown, lines, start, shapes, ridden, lanes, nearLanes, narrowed, tracks,
                if (buildings && view.near) Houses.of(view, tiles.toSet(), roads, shown, minor, before?.houses) else Houses.NONE,
                aside(fuels, before?.fuelPlaces), aside(parkings.map { it.at }, before?.parkingPlaces))
        }

        /**
         * Da che metro della linea si segna la strada percorsa: da dove è entrata l'ultima volta nella vista. Girando attorno a un isolato
         * la strada di prima può rientrare da un'altra parte, e lì ne resterebbe un pezzo staccato. Se invece l'isolato si vede tutto, tutto il
         * giro resta segnato. Quello che c'era già nel disegno di prima, [before], resta segnato o non segnato: cambierebbe larghezza di colpo.
         */
        private fun behind(line: TripLine, done: Double, view: View, before: RoadPicture?): Double {
            val was = before?.takeIf { it.line === line && it.start <= done }
            var m = was?.start ?: done
            while (was != null && m < done && !view.sees(line.at(m))) m += LINE_STEP_M
            while (m > 0 && view.sees(line.at(m)) && was?.from?.sees(line.at(m)) != true) m -= LINE_STEP_M
            return m
        }

        /** Fin dove si segna davanti: l'ultimo punto che si vede, anche se in mezzo la strada esce dalla vista. Sotto la linea deve esserci sempre. */
        private fun ahead(line: TripLine, done: Double, endM: Double, view: View): Double {
            val end = min(endM, done + AHEAD_MAX_M)
            var m = end
            while (m > done && !view.sees(line.at(m))) m -= LINE_STEP_M
            return min(end, m + LINE_STEP_M)
        }
    }
}
