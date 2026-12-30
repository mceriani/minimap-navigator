package it.minimapnav

import kotlin.math.max
import kotlin.math.min

/**
 * Prepara le scene del display: chiede a [RoadPicture] il disegno attorno all'auto, come fa la mappa del telefono, e lo traduce in pezzi. Va usato da un
 * thread solo, che non sia quello che disegna: una scena prende tempo.
 */
class DisplayFeed {
    /** Lo stile della mappa con i suoi simboli, pronto da mandare. */
    class Look(val style: RadarStyle, detail: MapStyle.Detail, val options: Set<MapStyle.Option>) {
        val focus = MapStyle.Option.FOCUS in options
        internal val display = DisplayStyle(MapStyle.build(style, detail, options), style, focus)
        /** Il messaggio con lo stile: cresce quando compaiono forme mai viste, quindi va chiesto dopo la scena. */
        fun message(): Pair<Long, ByteArray> = DisplayMessages.style(display.background, display.passes(), 360.0 to Geo.DIAL_CAR_Y.toDouble(), DisplayIcons.CAR)
    }

    /** Il viaggio: [doneM] sono i metri fatti su [LiveTrip.line], [offsetM] quanto aggiungere perché restino gli stessi quando la linea si rifà più avanti. */
    class Trip(val live: LiveTrip, val doneM: Double, val offsetM: Double, val number: Int)

    /** Quello che c'è attorno: riquadri della mappa, semafori vicini e, se l'app li ha già, i dati del terreno. */
    class Around(val tiles: Collection<RoadTile>, val lights: List<LL> = emptyList(), val ground: DisplayMap.Companion.Ground = DisplayMap.Companion.Ground())

    private val cutter = DisplayCutter()
    private var before: RoadPicture? = null
    private var parkingStep = 0.0
    private var parkings: List<Parking> = emptyList()

    /** [longest]: il pezzo più lungo che il display accetta. */
    fun scene(look: Look, view: RoadPicture.View, around: Around, trip: Trip?, longest: Int = DisplayCutter.LONGEST): DisplayScene {
        val options = look.options
        val zoom = view.zoom
        val mpd = Geo.metersPerDp(zoom, view.car.lat)
        val line = trip?.live?.line
        val done = trip?.doneM ?: 0.0
        val end = trip?.live?.tripM ?: 0.0
        parkingStep = Parkings.step(zoom, parkingStep)
        parkings = Parkings.pick(around.tiles.flatMap { it.parkings }, parkingStep, parkings.mapTo(HashSet()) { it.at })
        val lights = if (MapStyle.Option.LIGHTS in options) TrafficLights.icons(around.lights, trip?.live?.path.orEmpty(), trip?.live?.lights.orEmpty().filter { it > done }, LIGHT_ASIDE_DP * mpd) else emptyList()
        val fuels = if (MapStyle.Option.FUEL in options) around.tiles.flatMap { it.fuels }.distinct() else emptyList()
        val picture = RoadPicture.of(view, around.tiles, line, done, end, MapStyle.Option.MINOR_ROADS in options, if (MapStyle.Option.PARKING in options) parkings else emptyList(), fuels,
            lights.map { it.at to it.onRoute }, MapStyle.Option.BUILDINGS in options, before)
        before = picture

        val arrows = if (MapStyle.Option.ONEWAY in options && zoom >= MapStyle.ARROW_MIN_ZOOM - 0.3)
            OneWayArrows.place(around.tiles.flatMap { it.roads }).mapNotNull { a -> OneWayArrows.outline(a, Geo.metersPerDp(view.drawnAt, view.car.lat))?.let { a.cls to it } } else emptyList()
        val style = look.display
        val near = view.drawnAt >= MapStyle.HOUSES_MIN_ZOOM
        val map = DisplayMap.of(style, picture, DisplayMap.Companion.Extras(around.ground, if (near) emptyList() else around.tiles.flatMap { it.buildings },
            if (near) emptyList() else around.tiles.flatMap { it.drawn }.filter { it.size == RoadWidths.SERVICE && !it.tunnel }, arrows), MapStyle.Option.HEIGHTS in options, near)

        val signs = ArrayList<DisplaySign>()
        fun icon(source: String, symbol: Int, first: Int, at: List<LL>) { style.classOf(source)?.let { cls -> at.mapTo(signs) { DisplaySign(cls, it, first, symbol) } } }
        icon(MapStyle.ROUTE_LIGHT_SOURCE, DisplayIcons.LIGHT, 1, lights.filter { it.onRoute }.map { it.at })
        icon(MapStyle.FUEL_SOURCE, DisplayIcons.FUEL, 32, picture.fuels)
        icon(MapStyle.PARKING_SOURCE, DisplayIcons.PARKING, 48, picture.parkings)
        icon(MapStyle.LIGHT_SOURCE, DisplayIcons.LIGHT, 200, lights.filter { !it.onRoute }.map { it.at })
        if (MapStyle.Option.NAMES in options) names(around.tiles, view, mpd) { style.classOf("${MapStyle.SOURCE}/transportation_name", mapOf("class" to MapStyle.roadClass(RoadWidths.MAIN), "name" to "x")) }
            .forEach(signs::add)
        trip?.live?.end?.let { at -> signs.add(DisplaySign(style.flagClass(), at, 0, DisplayIcons.FLAG)) }

        val route = if (trip == null || line == null) null else DisplayRoute(line, max(0.0, done - ROUTE_BEHIND_M), min(end, done + ROUTE_AHEAD_M), trip.offsetM) { size ->
            // La tinta attorno alla linea passa piano da una strada all'altra: a ottavi il salto non si vede.
            style.classOf(MapStyle.ROUTE_SOURCE, mapOf("tipo" to Math.round(size * 8) / 8.0))
        }
        // Lo stile si legge dopo aver trovato tutte le classi: prima gliene mancherebbero.
        return cutter.cut(map, { look.message().first }, view.drawnAt, trip?.number ?: 0, view.middle, view.reachM, view.radiusM * 1.05, route, signs, longest)
    }

    /**
     * I nomi delle strade grandi, in punti fermi della strada: uno ogni tanto, sempre gli stessi mentre ci si muove. Quali ci stanno lo decide il display, che
     * sa come è girata la mappa.
     */
    private fun names(tiles: Collection<RoadTile>, view: RoadPicture.View, mpd: Double, cls: () -> Int?): List<DisplaySign> {
        val main = tiles.flatMap { it.drawn }.filter { it.size >= RoadWidths.MAIN && !it.ramp }
        val out = ArrayList<DisplaySign>()
        val c = cls() ?: return out
        val step = 2.0.let { b -> Math.pow(b, Math.ceil(Math.log(NAME_EVERY_DP * mpd) / Math.log(b))) }
        val near = main.filter { r -> r.points.any(view::sees) }.map { it.points }
        val taken = HashMap<String, ArrayList<LL>>()
        for (n in tiles.flatMap { it.names }.distinctBy { it.name to it.points.first() }) {
            if (n.points.none(view::sees)) continue
            for ((p, _) in DemoRoute.steps(n.points, step / 2).let { l -> if (l.size > 2) l.filterIndexed { i, _ -> i % 2 == 1 } else listOf(l[l.size / 2]) }) {
                if (!view.sees(p) || near.none { onLine(p, it) }) continue
                val same = taken.getOrPut(n.name) { ArrayList() }
                if (same.any { Geo.distance(it, p) < step * 0.8 }) continue
                same.add(p)
                out.add(DisplaySign(c, p, 100, text = n.name))
            }
        }
        return out
    }

    private fun onLine(p: LL, l: List<LL>) = l.zipWithNext().any { (a, b) -> DemoRoute.project(p, a, b).second < 3 }

    private companion object {
        /** Quanto stanno di lato alla linea i semafori del percorso, come sul telefono. */
        const val LIGHT_ASIDE_DP = 19.0
        const val ROUTE_BEHIND_M = 600.0
        const val ROUTE_AHEAD_M = 4000.0
        const val NAME_EVERY_DP = 150.0
    }
}
