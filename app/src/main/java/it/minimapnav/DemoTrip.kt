package it.minimapnav

/**
 * Il viaggio della simulazione: la linea da seguire, con le rotonde arrotondate, e tutte le sue manovre. Si prepara una
 * volta, fuori dal thread che disegna, e di nuovo ogni volta che il viaggio si allunga.
 */
class DemoTrip private constructor(
    private val raw: List<LL>,
    private val rings: List<Ring>,
    private val names: List<NamedLine>,
    /** Metri dopo i quali il viaggio finisce, anche se la linea è più lunga. */
    override val tripM: Double,
    private val lightsNear: (LL, Double) -> List<LL>,
    before: DemoTrip?,
    /** Le strade come si disegnano, per sapere quanto è grande quella sotto la linea. */
    drawn: List<DrawnRoad>,
    /** Le strade da cui si può passare, per non annunciare una curva dove non c'è altra via. */
    private val roads: List<Road>,
) : ShownTrip {
    private val shaped = onRing().let { ring -> Roundabouts.shape(DemoRoute.easeSteps(DemoRoute.trimSpikes(raw, ring), ring), rings) }
    override val path: List<LL> = shaped.path
    val length = DemoRoute.length(path)
    /** La stessa linea, tonda, come si disegna. */
    override val line: TripLine = TripLine(path, drawn, before?.line)
    private val bearings = DemoRoute.mapBearings(path, BEARING_STEP_M)
    private val bends = DemoRoute.bends(path, BEND_STEP_M)

    private fun onRing() = { p: LL -> rings.any { Roundabouts.onRing(p, it) } }

    /** I semafori lungo la linea, in metri dall'inizio. */
    override val lights: List<Double> = TrafficLights.along(path, path.filterIndexed { i, _ -> i % 10 == 0 }.plus(path.takeLast(1))
        .fold(ArrayList<LL>()) { l, p -> if (l.none { Geo.distance(it.lat, it.lon, p.lat, p.lon) < 500 }) l.add(p); l }
        .flatMap { lightsNear(it, 1200.0) }.distinct()).filter { it <= tripM + TrafficLights.AFTER_TURN_M }

    /** Direzione in cui girare la mappa a [done] metri. */
    fun mapBearing(done: Double): Double {
        val x = (done / BEARING_STEP_M).coerceIn(0.0, bearings.size - 1.0)
        val i = x.toInt().coerceAtMost(bearings.size - 2).coerceAtLeast(0)
        return bearings[i] + (bearings.getOrElse(i + 1) { bearings[i] } - bearings[i]) * (x - i)
    }

    private val ahead = ShownAhead(path, length)

    /** Fin dove colorare la linea quando l'auto è a [done] metri, vedi [ShownAhead.to]. */
    override fun shownTo(done: Double, aheadM: Double): Double = ahead.to(done, aheadM)

    /** Velocità (m/s) per la curva più stretta qui intorno: il [limit] sul dritto, 18 km/h a un angolo retto. */
    fun curveSpeed(done: Double, limit: Double): Double =
        limit - (limit - CORNER_MS) * bends[(done / BEND_STEP_M).toInt().coerceIn(0, bends.size - 1)]

    /** Quelli ancora da incontrare: il semaforo appena passato vale finché non è alle spalle dell'auto. */
    fun lightsAhead(done: Double): List<Double> = lights.filter { it > done - LIGHT_PASSED_M }

    /** Le manovre, con le distanze dall'inizio. Finché la linea è più corta del viaggio la sua fine non è l'arrivo. */
    override val plan: List<Maneuver> = Guidance.plan(DemoRoute.cut(path, tripM), shaped.rings.filter { it.toM < tripM }, names, length < tripM, roads)
        // I riquadri di mappa alle spalle possono essere stati scaricati: i nomi già trovati restano.
        .map { m -> if (m.street.isEmpty()) m.copy(street = before?.plan?.firstOrNull { it.at == m.at }?.street.orEmpty()) else m }

    /** Allungato di [addM] metri con le strade caricate adesso. */
    fun extended(map: Directed, names: List<NamedLine>, addM: Double, drawn: List<DrawnRoad> = emptyList()): DemoTrip {
        val found = map.rings
        // Le rotonde già passate restano, altrimenti la linea fatta fin lì cambierebbe lunghezza.
        val known = rings.filter { old -> found.none { Roundabouts.onRing(old.points[0], it) } }
        return DemoTrip(raw + DemoRoute.extend(map.roads, raw, addM), known + found, names, tripM, lightsNear, this, drawn, map.roads)
    }

    /** Le strade sono finite: il viaggio arriva dove arriva la linea. */
    fun endingHere() = DemoTrip(raw, rings, names, length, lightsNear, this, emptyList(), roads)

    companion object {
        /** Quanto dopo averlo passato si vede ancora un semaforo. */
        const val LIGHT_PASSED_M = 15.0
        private const val BEARING_STEP_M = 2.0
        private const val BEND_STEP_M = 5.0
        /** Velocità in un angolo retto, in metri al secondo. */
        private const val CORNER_MS = 5.0

        /** [lightsNear] dà i semafori entro una distanza da un punto. */
        fun of(raw: List<LL>, map: Directed, names: List<NamedLine>, tripM: Double, lightsNear: (LL, Double) -> List<LL> = { _, _ -> emptyList() },
               drawn: List<DrawnRoad> = emptyList()) = DemoTrip(raw, map.rings, names, tripM, lightsNear, null, drawn, map.roads)
    }
}
