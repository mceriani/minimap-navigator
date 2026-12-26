package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject

/**
 * Costruisce lo stile della mappa per MapLibre: quali dati disegnare e con quali colori.
 * I dati sono le "tile vettoriali" gratuite di OpenFreeMap (schema OpenMapTiles, dati OpenStreetMap).
 * Le aggiunte (frecce, cartelli, icone, scritte) si scelgono nel pannello "Opzioni mappa".
 */
object MapStyle {
    const val SOURCE_URL = "https://tiles.openfreemap.org/planet"
    const val NAME_LAYER = "nomi-vie"

    const val SOURCE = "ofm"

    private val STREETS = listOf("minor")
    private val SERVICE = listOf("service")
    private val MAINS = listOf("primary", "secondary", "tertiary")
    private val HIGHWAYS = listOf("motorway", "trunk")

    /** Le strade su cui può passare il viaggio demo: niente passi carrai, parcheggi e strade private. */
    val DEMO_ROADS = HIGHWAYS + MAINS + "minor"

    const val TRACK = "track"

    /** La grandezza con cui si disegna una strada (vedi [RoadWidths]), o null se non si disegna. */
    fun sizeOf(cls: String): Int? = when (cls) {
        in STREETS -> RoadWidths.STREET
        in MAINS -> RoadWidths.MAIN
        in HIGHWAYS -> RoadWidths.FAST
        in SERVICE -> RoadWidths.SERVICE
        else -> null
    }

    /**
     * Le stradine che nei dati sono "di servizio" ma dove si passa e si abita: vicoli, vie senza nome tra le case, traverse. In paese sono
     * tante (circa 210 km su 144 km² a nord ovest di Milano), perciò si disegnano sempre. Le altre sono private, passi carrai e corsie
     * dei parcheggi: vedi [Option.MINOR_ROADS].
     */
    private fun localRoads() = ex("all", inClass(SERVICE), *listOf("service" to "driveway", "service" to "parking_aisle", "access" to "no")
        .map { (k, v) -> ex("!=", get(k), v) }.toTypedArray())

    /** Come [localRoads], per le proprietà lette dai riquadri. */
    val PARKING_LANES = listOf("driveway", "parking_aisle")
    fun isPrivate(tags: Map<String, Any>) = tags["service"] in PARKING_LANES || tags["access"] == "no"

    /** Le vie dove non può entrare chiunque: private, o chiuse alle auto. */
    fun isClosedStreet(cls: String, tags: Map<String, Any>) = cls == "minor" && tags["access"] == "no"
    private val QUIET get() = ex("any", ex("in", get("service"), ex("literal", JSONArray(PARKING_LANES))), ex("==", get("access"), "no"))

    const val ROUTE_SOURCE = "percorso"
    /** Tutta la linea del viaggio, anche già fatta: serve solo a tenere lontane scritte e icone (vedi KEEP_CLEAR). */
    const val CLEAR_SOURCE = "percorso-libero"
    const val LIGHT_SOURCE = "semafori"
    /** A parte, perché quelli sul percorso si aggiornano mentre si spengono vicino alle scritte. */
    const val ROUTE_LIGHT_SOURCE = "semafori-percorso"
    const val PARKING_SOURCE = "parcheggi"
    private const val PARKING_MIN_ZOOM = 14.7
    /** Dove l'app ha scritto numeri e indicazioni sopra la mappa, per non metterci sotto altre scritte (vedi [hudOffsets]). */
    const val HUD_SOURCE = "scritte-app"
    private const val KEEP_CLEAR = "tieni-libero"
    const val ARROW_SOURCE = "frecce"
    /** Più lontano di così le frecce dei sensi unici non si disegnano. */
    const val ARROW_MIN_ZOOM = 15.25
    /** Forme calcolate dall'app (vedi [RoadShapes]): strada percorsa e anelli, raccordi, spazi da riempire, isole delle rotonde. */
    const val RIDDEN_SOURCE = "strada"
    const val JOINT_SOURCE = "raccordi"
    const val RAIL_SOURCE = "sponde"
    const val SEAM_SOURCE = "fessure"
    const val BORDER_SOURCE = "orli"
    const val ISLAND_SOURCE = "isole"
    const val SHADOW_SOURCE = "ombre"
    /** I palazzi scostati dalle strade (vedi [Houses]). */
    const val HOUSE_SOURCE = "case"
    /** Quelli dei dati, da lontano e finché l'app non ha pronti i suoi. */
    val FAR_HOUSES = arrayOf("palazzi-corpo", "palazzi")
    /** Lo stesso per le stradine: da vicino le disegna l'app, che riconosce le corsie di parcheggio (vedi [Lanes]). */
    val FAR_LANES = arrayOf("servizio-bordo", "servizio")
    const val LANE_SOURCE = "stradine"
    const val TRACK_SOURCE = "sterrate"
    /** Lo stesso per le strade vere: da vicino l'app toglie il tratto che si percorre, che ha la sua strada (vedi [RoadShapes.Shapes.roads]). */
    const val ROAD_SOURCE = "strade"
    private const val NEAR = "-vicino"
    /** I livelli di queste strade nei dati, tra tutti quelli di uno stile. */
    fun farRoads(layers: Collection<String>): List<String> = layers.filter { it + NEAR in layers }
    /** Da più lontano le ombre sono lunghe un punto o due: non si vedono, e in centro a Milano sono migliaia. */
    const val HOUSES_MIN_ZOOM = 15.0
    /**
     * Da qui in su le strade le disegna l'app, a tutte le velocità: a 130 all'ora la vista tonda è a 14. Le strade dei dati stanno al loro posto,
     * mentre bordi, ponti e isole seguono quelle dell'app, che si possono scostare (vedi [RoadLines]): insieme il disegno si spezza.
     */
    const val ROADS_MIN_ZOOM = 13.5
    /** Le stradine invece si vedono solo da qui: da più lontano sono righe sottili che confondono. */
    const val LANES_MIN_ZOOM = 14.0
    /** Oltre l'ingrandimento più grande: un livello che arriva fin qui si vede sempre. */
    const val MAX_ZOOM = 24.0
    /** I passaggi corti sotto le case, che si disegnano come il resto della stradina. */
    const val PASSAGE_SOURCE = "passaggi"
    const val FUEL_SOURCE = "benzinai"
    /** Tutti i pezzi di strada di una stessa grandezza, per sapere se le strade ci sono e di che tipo è quella sotto l'auto. */
    val ROAD_LAYERS = arrayOf("veloce", "principale", "via")
    val NEAR_ROAD_LAYERS = ROAD_LAYERS.map { it + NEAR }.toTypedArray()
    /** Che cosa scrive l'app nelle strade che disegna lei: la classe la riconoscono gli stessi filtri dei dati. */
    fun roadClass(size: Int): String = when (size) { RoadWidths.FAST -> HIGHWAYS[0]; RoadWidths.MAIN -> MAINS[0]; else -> "minor" }
    private const val FONTS_URL = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

    /** Livelli di dettaglio della mappa, scelti dall'utente con il tasto "Dettaglio". */
    enum class Detail(val label: String) { MIN("Minimo"), MED("Completo") }

    /** Aggiunte alla mappa che si accendono e spengono dal pannello "Opzioni mappa". */
    enum class Option(val label: String, val defaultOn: Boolean) {
        FOCUS("Percorso in risalto", false),
        BUILDINGS("Palazzi", true),
        /** Spento, i palazzi hanno le tinte leggere delle immagini approvate; acceso, l'altezza si vede bene: ombre e colori più staccati. */
        HEIGHTS("Altezza dei palazzi", false),
        /** Prati, parchi, campi e boschi. Spento prendono il colore del terreno; l'acqua resta. */
        GREEN("Verde", true),
        /** Accessi privati, passi carrai e corsie dei parcheggi. Le stradine dove si abita ci sono sempre, vedi [localRoads]. */
        MINOR_ROADS("Strade private e accessi", true),
        /** Strade di campagna non asfaltate: tratteggiate, per non confonderle con le altre. */
        // Fino alla 0.5 si chiamava TRACKS e partiva spento: con un nome nuovo parte acceso anche su chi l'app ce l'ha già.
        DIRT_ROADS("Strade sterrate", true),
        ONEWAY("Frecce sensi unici", true),
        BRIDGES("Gallerie e ponti", true),
        LIGHTS("Semafori", true),
        SHIELDS("Numeri delle strade (A4, SS36)", false),
        FUEL("Distributori di benzina", true),
        PARKING("Parcheggi", true),
        NAMES("Nomi delle vie principali", true);

        companion object {
            val MENU: List<Option> = values().toList()
            val DEFAULT: Set<Option> = MENU.filter { it.defaultOn }.toSet()

            /** Le opzioni che esistevano nella 0.3, che non salvava ancora l'elenco di quelle conosciute. */
            private const val KNOWN_IN_03 = "ONEWAY,BRIDGES,SHIELDS,FUEL,PARKING,NAMES,TILT"

            fun names(options: Collection<Option>) = options.joinToString(",") { it.name }

            /**
             * Opzioni salvate sul telefono. [known] sono quelle che esistevano quando sono state salvate: le più nuove
             * partono dal loro valore normale, altrimenti dopo un aggiornamento sembrerebbero spente da chi usa l'app.
             */
            fun load(saved: String?, known: String?): Set<Option> {
                if (saved == null) return DEFAULT
                val on = saved.split(",")
                val old = (known ?: KNOWN_IN_03).split(",")
                return MENU.filter { if (it.name in old) it.name in on else it.defaultOn }.toSet()
            }

            /** Tocco su un interruttore. L'altezza senza palazzi non si vedrebbe: i due si accendono e spengono insieme. */
            fun toggle(options: Set<Option>, o: Option): Set<Option> = when {
                o == BUILDINGS && o in options -> options - BUILDINGS - HEIGHTS
                o == HEIGHTS && o !in options -> options + BUILDINGS + HEIGHTS
                o in options -> options - o
                else -> options + o
            }
        }
    }

    /** Nomi delle icone che l'app disegna e aggiunge allo stile (vedi Icons). */
    const val ICON_FUEL = "ico-benzina"
    const val ICON_PARKING = "ico-parcheggio"
    const val ICON_LIGHT = "ico-semaforo"
    const val ICON_EMPTY = "ico-vuota"
    const val ICON_SHIELD_GREEN = "ico-cartello-verde"
    const val ICON_SHIELD_BLUE = "ico-cartello-blu"

    fun build(s: RadarStyle, detail: Detail = Detail.MED, options: Set<Option> = Option.DEFAULT): String {
        val layers = JSONArray()
        fun put(id: String, type: String, source: String?, paint: JSONObject, layout: JSONObject? = null, filter: JSONArray? = null,
                minzoom: Double? = null, sourceLayer: String? = null) {
            val l = JSONObject().put("id", id).put("type", type).put("paint", paint)
            if (source != null) l.put("source", source)
            if (sourceLayer != null) l.put("source-layer", sourceLayer)
            if (layout != null) l.put("layout", layout)
            if (filter != null) l.put("filter", filter)
            if (minzoom != null) l.put("minzoom", minzoom)
            layers.put(l)
        }
        val buildings = Option.BUILDINGS in options && detail != Detail.MIN
        val green = Option.GREEN in options && detail != Detail.MIN
        // Con i palazzi il fondo è il terreno e a riempire l'isolato sono loro.
        val land = if (buildings) s.ground else s.land
        val band = if (buildings) s.ground else s.band
        put("sfondo", "background", null, obj("background-color" to hex(land)))

        val groups = listOf(Group("via", STREETS, RoadWidths.STREET, s.street), Group("principale", MAINS, RoadWidths.MAIN, s.main),
            Group("veloce", HIGHWAYS, RoadWidths.FAST, s.highway))
        // Cornice dell'isolato: una fascia lungo ogni strada. Con i palazzi sarebbe del colore del fondo.
        if (!buildings) for (g in groups) {
            put("fascia-${g.id}", "line", SOURCE, obj("line-color" to hex(band), "line-width" to width(g.size) { BAND_DP * Math.pow(2.0, (it - 16) * 0.8) * 2 }),
                ROUND, inClass(g.classes), sourceLayer = "transportation")
        }
        // Un verde solo e piatto. I prati nei dati sono spezzati dai vialetti: una linea dello stesso colore li unisce.
        if (green) {
            val grass = inClass(GRASS)
            put("verde-unito", "line", SOURCE, obj("line-color" to hex(s.park), "line-width" to byZoom(13 to 2.4, 14 to 5, 15 to 11, 16 to 22, 17 to 40, 18 to 72)),
                obj("line-join" to "round"), grass, sourceLayer = "landcover")
            put("verde", "fill", SOURCE, obj("fill-color" to hex(s.park)), filter = grass, sourceLayer = "landcover")
            put("parchi", "fill", SOURCE, obj("fill-color" to hex(s.park)), sourceLayer = "park")
        }
        // Le vasche che si riempiono solo quando piove sono quasi sempre un prato: disegnate come laghi ingannerebbero.
        put("acqua", "fill", SOURCE, obj("fill-color" to hex(s.water)), filter = ex("any", ex("!=", get("intermittent"), 1), ex("!=", get("class"), "pond")), sourceLayer = "water")
        put("fiumi", "line", SOURCE, obj("line-color" to hex(s.water), "line-width" to byZoom(12 to 1.5, 16 to 6, 18 to 14)), ROUND, sourceLayer = "waterway")
        if (buildings) {
            // Sopra prati e acqua, che se no li taglierebbero, e sotto tutte le strade.
            val heights = Option.HEIGHTS in options
            val color = heightColors(s, if (heights) HEIGHT_STEPS else SOFT_STEPS)
            val fade = byZoom(13.9 to 0, 14.1 to 1)
            val body = byZoom(*BODY.zooms.zip(BODY.dp).toTypedArray())
            if (heights) {
                // Le ombre le calcola l'app (vedi Building.shadow). Tinta piena: dove due si sovrappongono non si deve vedere.
                // Su un terreno già nero non si vedrebbero: lì sono i muri, del colore dei palazzi, e i tetti sono più chiari.
                val shade = hex(if (black(s)) s.building else blend(s.ground, 0, 0.42f))
                // La comparsa è breve: finché sono trasparenti i due livelli si sommano, e dentro ogni ombra resta un filo più scuro.
                val near = byZoom(HOUSES_MIN_ZOOM to 0, HOUSES_MIN_ZOOM + 0.1 to 1)
                // Le ombre finiscono a punta: con gli angoli vivi la punta spunterebbe dal lato illuminato della casa.
                put("ombre-corpo", "line", SHADOW_SOURCE, obj("line-color" to shade, "line-opacity" to near, "line-width" to body), obj("line-join" to "bevel"), minzoom = HOUSES_MIN_ZOOM)
                put("ombre", "fill", SHADOW_SOURCE, obj("fill-color" to shade, "fill-opacity" to near), minzoom = HOUSES_MIN_ZOOM)
            }
            put("palazzi-corpo", "line", SOURCE, obj("line-color" to color, "line-opacity" to fade, "line-width" to body),
                obj("line-join" to "miter"), minzoom = 14.0, sourceLayer = "building")
            put("palazzi", "fill", SOURCE, obj("fill-color" to color, "fill-opacity" to fade), minzoom = 14.0, sourceLayer = "building")
            put("case-corpo", "line", HOUSE_SOURCE, obj("line-color" to color, "line-width" to body), obj("line-join" to "miter"), minzoom = HOUSES_MIN_ZOOM)
            put("case", "fill", HOUSE_SOURCE, obj("fill-color" to color), minzoom = HOUSES_MIN_ZOOM)
        }

        /** Le strade dei dati e, da vicino, quelle dell'app: disegnate uguali e una sopra l'altra nello stesso ordine. */
        fun both(id: String, paint: JSONObject, layout: JSONObject, filter: JSONArray) {
            put(id, "line", SOURCE, paint, layout, filter, sourceLayer = "transportation")
            put(id + NEAR, "line", ROAD_SOURCE, paint, layout, filter, ROADS_MIN_ZOOM)
        }

        // Gallerie e sottopassi: sotto a tutte le strade all'aperto, che ci passano sopra intere, e sbiaditi nel terreno. Con tinte piene:
        // trasparenti, all'imbocco si vedrebbero i bordi e le estremità uno sull'altro.
        val bridges = Option.BRIDGES in options
        if (bridges) {
            val tunnels = ex("all", inClass(groups.flatMap { it.classes }), IN_TUNNEL)
            fun <T : Any> ofGroup(value: (Group) -> T) = ex("case", inClass(HIGHWAYS), value(groups[2]), inClass(MAINS), value(groups[1]), value(groups[0]))
            val caps = obj("line-cap" to "round", "line-join" to "round", "line-sort-key" to ofGroup { it.size })
            both("gallerie-bordo", obj("line-color" to hex(blend(s.ground, s.roadOutline, 0.4f)), "line-width" to widths(groups) { RoadWidths.edge(it) }), caps, tunnels)
            both("gallerie", obj("line-color" to ofGroup { hex(blend(s.ground, it.color, 0.35f)) }, "line-width" to widths(groups)), caps, tunnels)
        }
        // Stradine e accessi privati. Dove passano a lungo sotto una casa o una strada sono sbiaditi come le gallerie, ma senza bordo.
        val service = if (Option.MINOR_ROADS in options) inClass(SERVICE) else localRoads()
        val quiet = quiet(s)
        if (bridges) put("gallerie-servizio", "line", SOURCE, obj("line-color" to hex(blend(s.ground, s.service, 0.35f)), "line-width" to width(RoadWidths.SERVICE)),
            ROUND, ex("all", service, IN_TUNNEL), 14.0, "transportation")
        // Le sterrate stanno sotto a tutte le strade asfaltate: più sottili, tratteggiate e senza bordo. Da vicino quelle con un nome sono vie come le
        // altre, e le altre le prepara l'app (vedi [Tracks]).
        if (Option.DIRT_ROADS in options) {
            val dashes = obj("line-color" to hex(s.track), "line-width" to byZoom(RoadWidths.track), "line-dasharray" to ex(3, 2))
            put("sterrate", "line", SOURCE, dashes, filter = inClass(listOf(TRACK)), minzoom = 13.0, sourceLayer = "transportation")
            put("sterrate$NEAR", "line", TRACK_SOURCE, dashes, obj("line-join" to "round"), minzoom = ROADS_MIN_ZOOM)
        }
        val openService = ex("all", service, ex("!", IN_TUNNEL))
        /** Larghezza delle stradine, con le corsie di parcheggio e le vie private ([thin]) più sottili. */
        fun laneWidth(thin: JSONArray, z: Double, rim: Boolean): JSONArray {
            val edge = if (rim) RoadWidths.edge(z) * RoadWidths.SERVICE_EDGE else 0.0
            val full = RoadWidths.service.at(z)
            return ex("case", thin, full * RoadWidths.QUIET + edge * QUIET_EDGE, ex("==", get("ramp"), 1), full * RoadWidths.RAMP + edge, full + edge)
        }
        fun lanes(thin: JSONArray, rim: Boolean) = byZoom(*RoadWidths.service.zooms.map { z -> z to laneWidth(thin, z, rim) }.toTypedArray())
        val quietLane = ex("has", "spenta")
        val serviceRim = obj("line-color" to hex(s.roadOutline), "line-width" to width(RoadWidths.SERVICE) { RoadWidths.edge(it) * RoadWidths.SERVICE_EDGE })
        put("servizio-bordo", "line", SOURCE, obj("line-color" to hex(s.roadOutline), "line-width" to lanes(QUIET, true)), ROUND, openService, 14.0, "transportation")
        put("stradine-bordo", "line", LANE_SOURCE, obj("line-color" to hex(s.roadOutline), "line-width" to lanes(quietLane, true)), ROUND, minzoom = LANES_MIN_ZOOM)
        val narrowed = ex("==", get("tipo"), RoadWidths.SERVICE)
        put("raccordi-servizio-bordo", "line", JOINT_SOURCE, obj("line-color" to hex(s.roadOutline),
            "line-width" to byZoom(*RoadWidths.street.zooms.map { it to RoadWidths.edge(it) * RoadWidths.SERVICE_EDGE }.toTypedArray())), obj("line-join" to "round"), narrowed, LANES_MIN_ZOOM)
        put("passaggi-bordo", "line", PASSAGE_SOURCE, serviceRim, ROUND, minzoom = 14.0)

        // Prima tutti i bordi, poi le strade sopra: così gli incroci restano aperti. Negli stili che brillano dentro il bordo ci sono dei gradini
        // di tinta piena, dal buio al colore della strada: una sfumatura trasparente lascerebbe macchie nelle curve strette.
        /** Le estremità sono dritte: una punta tonda sporgerebbe oltre le strade più strette. Dove serve tonda la aggiunge [RoadShapes]. */
        fun roads(g: Group, suffix: String, paint: JSONObject, vararg only: JSONArray) = both(g.id + suffix, paint, obj("line-cap" to "butt", "line-join" to "round"),
            ex("all", inClass(g.classes), *(if (bridges) arrayOf(ex("!", IN_TUNNEL)) else emptyArray()), *only))
        fun bySize(color: (Group) -> Int) = ex("match", get("tipo"), RoadWidths.FAST, hex(color(groups[2])), RoadWidths.MAIN, hex(color(groups[1])), hex(color(groups[0])))
        /** Come [bySize] per la linea del percorso, dove "tipo" ha i decimali: tra una strada e l'altra la tinta passa piano. */
        fun bySizeEased(color: (Group) -> Int) = ex("interpolate", ex("linear"), get("tipo"), RoadWidths.STREET, hex(color(groups[0])),
            RoadWidths.MAIN, hex(color(groups[1])), RoadWidths.FAST, hex(color(groups[2])))
        // Dritta in fondo, come le altre: tonda, dove la strada cambia grandezza la punta entrerebbe in quella dopo.
        val ridden = obj("line-cap" to "butt", "line-join" to "round", "line-sort-key" to ex("case", ex("has", "sopra"), 10, get("tipo")))
        for (rim in if (s.glow > 0) GLOW else EDGE) {
            fun color(g: Group) = blend(s.roadOutline, g.color, rim.tint * s.glow / GLOW_FULL)
            for (g in groups) roads(g, rim.id, obj("line-color" to hex(color(g)), "line-width" to width(g.size) { RoadWidths.edge(it) * rim.wide }))
            put("strada${rim.id}", "line", RIDDEN_SOURCE, obj("line-color" to bySize(::color), "line-width" to riddenWidth { RoadWidths.edge(it) * rim.wide }), ridden)
            put("raccordi${rim.id}", "line", JOINT_SOURCE, obj("line-color" to bySize(::color),
                "line-width" to byZoom(*RoadWidths.street.zooms.map { it to RoadWidths.edge(it) * rim.wide }.toTypedArray())),
                obj("line-join" to "round"), ex("all", ex(">=", get("tipo"), RoadWidths.STREET), ex("!", ex("has", "senza-bordo"))))
        }
        // Le stradine sopra i bordi delle strade più grandi e sotto le strade: dove sboccano il bordo si apre, come tra tutte le altre.
        /** Tra due stradine: sotto di loro, che la coprono dove si sovrappongono. Dove invece una si stringe, sopra. */
        fun narrow(id: String, over: Boolean) = put(id, "fill", JOINT_SOURCE, obj("fill-color" to ex("case", ex("has", "spenta"), hex(quiet), hex(s.service))),
            filter = ex("all", narrowed, if (over) ex("has", "sopra") else ex("!", ex("has", "sopra"))), minzoom = LANES_MIN_ZOOM)
        narrow("spazi-servizio", false)
        val servicePaint = obj("line-color" to hex(s.service), "line-width" to width(RoadWidths.SERVICE))
        // Quelle spente sotto le altre: dove una comincia, la strada vera resta intera.
        fun laneFill(thin: JSONArray) = obj("line-color" to ex("case", thin, hex(quiet), hex(s.service)), "line-width" to lanes(thin, false))
        fun order(thin: JSONArray) = obj("line-cap" to "round", "line-join" to "round", "line-sort-key" to ex("case", thin, 0, 1))
        put("servizio", "line", SOURCE, laneFill(QUIET), order(QUIET), openService, 14.0, "transportation")
        put("stradine", "line", LANE_SOURCE, laneFill(quietLane), order(quietLane), minzoom = LANES_MIN_ZOOM)
        narrow("raccordi-servizio", true)
        put("passaggi", "line", PASSAGE_SOURCE, servicePaint, ROUND, minzoom = 14.0)
        /**
         * Il bordo delle strade di grandezza [size] ripassato sopra le più piccole: subito sotto le strade di cui è il bordo, che ne coprono la parte
         * di dentro (vedi RoadShapes.rims).
         */
        fun border(size: Int) {
            val rims = if (s.glow > 0) GLOW else EDGE
            val mine = ex("==", get("con"), size)
            /** Il valore di ogni giro del bordo, da quello scuro all'ultimo del bagliore. */
            fun <T : Any> ofRim(value: (Rim) -> T): Any = if (rims.size == 1) value(rims[0]) else ex("match", get("giro"), *rims.drop(1).flatMapIndexed { i, r -> listOf(i + 1, value(r)) }.toTypedArray(), value(rims[0]))
            put("orlo-$size", "fill", BORDER_SOURCE, obj("fill-color" to ofRim { r -> bySize { blend(s.roadOutline, it.color, r.tint * s.glow / GLOW_FULL) } }),
                obj("fill-sort-key" to get("giro")), ex("all", mine, ex("<", get("giro"), rims.size)), 14.0)
        }
        // Le rampe sotto a tutte le strade: dove entrano in un'altra quella resta intera, con il suo bordo, e non ha sopra un pezzo di un altro colore.
        val ramp = ex("==", get("ramp"), 1)
        val joined = ex("has", "ramp")
        // Subito sopra le sue strade e sotto quelle più grandi: non ci deve lasciare sopra un pezzetto del suo colore, nemmeno il filo del contorno,
        // che MapLibre disegna sopra a tutte le forme dello stesso livello.
        fun joints(g: Group, suffix: String, only: JSONArray) = put("raccordi-${g.id}$suffix", "fill", JOINT_SOURCE, obj("fill-color" to hex(g.color)),
            filter = ex("all", ex("==", get("tipo"), g.size), only))
        for (g in groups) {
            roads(g, "-rampa", obj("line-color" to hex(g.color), "line-width" to width(g.size)), ramp)
            joints(g, "-rampa", joined)
        }
        for (g in groups) {
            border(g.size)
            roads(g, "", obj("line-color" to hex(g.color), "line-width" to width(g.size)), ex("!", ramp))
            joints(g, "", ex("!", joined))
        }
        /** Il centro delle rotonde piccole, che le strade larghe coprirebbero; [low]: di quelle con un viadotto sopra, che stanno sotto i ponti. */
        fun islands(dim: Boolean = false, low: Boolean = false) {
            val id = if (dim) DIM_ISLANDS else if (low) "isole-sotto" else "isole"
            fun tint(c: Int) = hex(if (dim) blend(c, VEIL_COLOR, veil(s)) else c)
            val which = ex("has", "sotto").let { if (low) it else ex("!", it) }
            put(id, "fill", ISLAND_SOURCE, obj("fill-color" to if (green) ex("case", get("verde"), tint(s.park), tint(band)) else tint(band)).apply { if (dim) put("fill-opacity", 0) },
                filter = which, minzoom = 14.0)
            put("$id-bordo", "line", ISLAND_SOURCE, obj(
                "line-color" to tint(s.roadOutline),
                "line-width" to byZoom(*RoadWidths.street.zooms.map { it to RoadWidths.edge(it) * 0.35 }.toTypedArray())).apply { if (dim) put("line-opacity", 0) },
                obj("line-join" to "round"), which, minzoom = 14.0)
        }
        put("strada-sotto", "line", RIDDEN_SOURCE, obj("line-color" to bySize { it.color }, "line-width" to riddenWidth()), ridden, ex("has", "sotto"))
        islands(low = true)
        // Ponti: ridisegnati sopra le altre strade, prima tutti i bordi (vedi RoadShapes.rails).
        if (bridges) put("sponde", "line", RAIL_SOURCE, obj("line-color" to hex(s.roadOutline),
            "line-width" to byZoom(*RoadWidths.street.zooms.map { it to RoadWidths.edge(it) * RoadShapes.RAIL_WIDE }.toTypedArray())), obj("line-join" to "round"), ex("!", ex("has", "sopra")))
        if (bridges) put("sponde-fessura", "fill", SEAM_SOURCE, obj("fill-color" to hex(s.roadOutline)), filter = ex("!", ex("has", "sopra")))
        if (bridges) for (g in groups) {
            val f = ex("all", inClass(g.classes), ex("==", get("brunnel"), "bridge"))
            put("${g.id}-ponte", "line", SOURCE, obj("line-color" to hex(g.color), "line-width" to width(g.size)), ROUND, f, sourceLayer = "transportation")
        }
        // Da vicino solo i pezzi che attraversano un'altra strada (vedi RoadShapes.bridges), prima le rampe.
        if (bridges) for (last in booleanArrayOf(false, true)) for (g in groups)
            put(g.id + (if (last) "" else "-rampa") + "-ponte" + NEAR, "line", ROAD_SOURCE, obj("line-color" to hex(g.color), "line-width" to width(g.size)), obj("line-cap" to "butt", "line-join" to "round"),
                ex("all", inClass(g.classes), ex("==", get("brunnel"), "bridge"), if (last) ex("!", ramp) else ramp), ROADS_MIN_ZOOM)
        // La riga tra una strada e la sua rampa, quando sono sullo stesso ponte (vedi RoadShapes.twins).
        if (bridges) put("sponde-riga", "fill", SEAM_SOURCE, obj("fill-color" to hex(s.roadOutline)), filter = ex("has", "sopra"))
        // La strada che si percorre ha il colore suo ma la larghezza di una principale, e sta sopra le altre.
        border(RoadShapes.RIDDEN)
        // Dove il viaggio comincia e finisce la sua strada torna alla larghezza di prima: sopra le altre, come lei.
        put("imbocco", "fill", JOINT_SOURCE, obj("fill-color" to ex("case", ex("!=", get("tipo"), RoadWidths.SERVICE), bySize { it.color }, quietLane, hex(quiet), hex(s.service))),
            filter = ex("all", ex("==", get("con"), RoadShapes.RIDDEN), ex("has", "sopra")), minzoom = 14.0)
        put("strada", "line", RIDDEN_SOURCE, obj("line-color" to bySize { it.color }, "line-width" to riddenWidth()), ridden, ex("!", ex("has", "sotto")))
        if (bridges) put("sponde-viaggio", "line", RAIL_SOURCE, obj("line-color" to hex(s.roadOutline),
            "line-width" to byZoom(*RoadWidths.street.zooms.map { it to RoadWidths.edge(it) / 2 }.toTypedArray())), obj("line-join" to "round"), ex("has", "sopra"))
        // Il centro delle rotonde. Sopra il bagliore del percorso, che ne taglierebbe un pezzo. Con
        // "Percorso in risalto" sta sotto il velo come il resto della mappa, e sopra la strada percorsa torna già scurito.
        if (Option.FOCUS in options) islands()

        // Sensi unici: piccole frecce lungo la strada, nel verso in cui si può andare. Posizioni e forma le calcola l'app (vedi
        // OneWayArrows): una sola per isolato. Sono figure e non icone, perché le icone a volte MapLibre le conta ma non le disegna.
        if (Option.ONEWAY in options) {
            put("sensi-unici", "fill", ARROW_SOURCE, obj(
                // "visibile" lo mette l'app: vicino alle scritte la freccia si spegne poco a poco.
                "fill-opacity" to ex("*", 0.8, ex("coalesce", get("visibile"), 1)),
                "fill-color" to ex("match", get("class"), JSONArray(HIGHWAYS), hex(arrowColor(s, s.highway)), JSONArray(MAINS), hex(arrowColor(s, s.main)),
                    hex(arrowColor(s, s.street)))), minzoom = ARROW_MIN_ZOOM)
        }

        // I semafori fuori dal percorso: piccoli, e sotto il velo di "Percorso in risalto" come il resto della mappa.
        if (Option.LIGHTS in options) {
            put("semafori", "symbol", LIGHT_SOURCE, JSONObject(), obj("icon-image" to ICON_LIGHT, "icon-size" to 0.6, "icon-padding" to 3), minzoom = 14.5)
        }

        // "Percorso in risalto": un velo scuro su tutto quello che è già disegnato, subito sotto il percorso. Qui è trasparente:
        // lo scurisce l'app solo quando c'è un percorso da seguire (vedi MainActivity.pushFocus).
        // La strada sotto il percorso resta del suo colore, anche dietro l'auto: ridisegnata sopra il velo.
        if (Option.FOCUS in options) {
            put(VEIL_LAYER, "background", null, obj("background-color" to hex(VEIL_COLOR), "background-opacity" to 0))
            put("strada-risalto", "line", RIDDEN_SOURCE, obj("line-color" to bySize { it.color }, "line-width" to riddenWidth()), ridden, ex("!", ex("has", "k")))
        }

        // Il percorso sta dentro la strada. Attorno un bagliore che non ne esce: gradini di tinta piena, dal colore della strada al suo.
        val roundRoute = obj("line-cap" to "round", "line-join" to "round", "line-sort-key" to get("tipo"))
        for ((i, step) in ROUTE_GLOW.withIndex()) {
            val (wide, tint) = step
            put("percorso-alone-${i + 1}", "line", ROUTE_SOURCE, obj(
                "line-color" to bySizeEased { blend(it.color, s.route, tint) },
                "line-width" to byZoom(RoadWidths.route.times(wide))), roundRoute)
        }
        islands(dim = Option.FOCUS in options)
        put("percorso", "line", ROUTE_SOURCE, obj("line-color" to hex(s.route), "line-width" to byZoom(RoadWidths.route)), ROUND)

        // Linea invisibile con i nomi delle vie: serve solo per sapere su che via sono.
        put(NAME_LAYER, "line", SOURCE, obj("line-width" to 12, "line-opacity" to 0.01), sourceLayer = "transportation_name")

        // Numeri delle strade (A4, SS36...) in un cartello verde (autostrade) o blu (le altre).
        if (Option.SHIELDS in options) {
            put("cartelli", "symbol", SOURCE, obj("text-color" to "#ffffff"), obj(
                "symbol-placement" to "line", "symbol-spacing" to 500, "text-field" to get("ref"), "text-font" to FONT, "text-size" to 12,
                "text-rotation-alignment" to "viewport", "icon-rotation-alignment" to "viewport",
                "icon-image" to ex("match", get("class"), "motorway", ICON_SHIELD_GREEN, ICON_SHIELD_BLUE),
                "icon-text-fit" to "both", "icon-text-fit-padding" to ex(3, 6, 3, 6)),
                ex("all", ex("has", "ref"), inClass(listOf("motorway", "trunk", "primary", "secondary"))), 10.0, "transportation_name")
        }

        // Nomi delle vie principali. Sempre orizzontali: scritti lungo la strada, con la mappa che gira, si capovolgerebbero
        // di continuo proprio mentre ci si passa accanto. Il posto lo prende prima chi sta più in alto: benzinai, parcheggi, poi nomi.
        if (Option.NAMES in options) {
            put(STREET_NAMES, "symbol", SOURCE, obj("text-color" to hex(s.text), "text-halo-color" to hex(s.textHalo), "text-halo-width" to 1.8), obj(
                "symbol-placement" to "line", "symbol-spacing" to byZoom(14 to 90, 15 to 260), "text-field" to get("name"), "text-font" to FONT,
                "text-size" to 13, "text-max-angle" to 180, "text-padding" to 4, "text-rotation-alignment" to "viewport"),
                namesFilter(null), 13.0, "transportation_name")
        }
        // Quali parcheggi e distributori, e dove metterli perché non stiano sulla strada, lo decide l'app (vedi Parkings e RoadShapes).
        if (Option.PARKING in options) {
            // In velocità la mappa si allarga e i parcheggi non servono.
            put("poi-parking", "symbol", PARKING_SOURCE, JSONObject(), obj("icon-image" to ICON_PARKING, "icon-padding" to 1), minzoom = PARKING_MIN_ZOOM)
        }
        if (Option.FUEL in options) put("poi-fuel", "symbol", FUEL_SOURCE, JSONObject(), obj("icon-image" to ICON_FUEL, "icon-padding" to 1), minzoom = 13.0)

        // Il percorso resta sempre pulito: icone invisibili lungo la linea occupano il posto, e nomi, cartelli e simboli
        // che ci finirebbero sopra non vengono disegnati. Per ultime, perché il posto lo prende prima chi sta più in alto.
        put(KEEP_CLEAR, "symbol", CLEAR_SOURCE, JSONObject(), obj("symbol-placement" to "line", "symbol-spacing" to 14,
            "icon-image" to ICON_EMPTY, "icon-allow-overlap" to true, "icon-padding" to 0, "icon-rotation-alignment" to "viewport"))

        // I semafori sul percorso vengono prima di nomi e simboli, di fianco alla linea: servono per contarli.
        if (Option.LIGHTS in options) {
            put("semafori-percorso", "symbol", ROUTE_LIGHT_SOURCE, obj("icon-opacity" to get("visibile")), obj("icon-image" to ICON_LIGHT, "icon-padding" to 1), minzoom = 13.5)
        }
        // Nella vista tonda i numeri hanno lo sfondo trasparente: sotto deve restare solo la mappa, senza icone e nomi.
        put("tieni-libero-app", "symbol", HUD_SOURCE, JSONObject(), obj("icon-image" to ICON_EMPTY, "icon-allow-overlap" to true, "icon-padding" to 0,
            "icon-offset" to get("da-auto")))

        val sources = JSONObject().put(SOURCE, obj("type" to "vector", "url" to SOURCE_URL))
        for (id in listOf(ARROW_SOURCE, LIGHT_SOURCE, ROUTE_LIGHT_SOURCE, PARKING_SOURCE, FUEL_SOURCE, HUD_SOURCE, CLEAR_SOURCE, ROUTE_SOURCE,
            RIDDEN_SOURCE, JOINT_SOURCE, ISLAND_SOURCE, RAIL_SOURCE, SEAM_SOURCE, SHADOW_SOURCE, HOUSE_SOURCE, PASSAGE_SOURCE, BORDER_SOURCE, LANE_SOURCE, TRACK_SOURCE, ROAD_SOURCE)) {
            val o = obj("type" to "geojson", "data" to obj("type" to "FeatureCollection", "features" to JSONArray()))
            // Senza, MapLibre semplifica le curve piccole e le rotonde diventano ottagoni.
            when (id) {
                ROUTE_SOURCE, RIDDEN_SOURCE -> o.put("tolerance", 0.05)
                JOINT_SOURCE, ISLAND_SOURCE, SEAM_SOURCE -> o.put("tolerance", 0.03)
                // Senza, la mappa toglie da sola quasi tutti i punti delle curve, che tornano pezzi dritti.
                ROAD_SOURCE, RAIL_SOURCE, BORDER_SOURCE -> o.put("tolerance", 0.05)
            }
            sources.put(id, o)
        }
        val style = JSONObject().put("version", 8).put("name", "Minimap " + s.name).put("sources", sources).put("layers", layers)
        if (needsGlyphs(options)) style.put("glyphs", FONTS_URL)
        return style.toString()
    }

    /** Un gruppo di strade che si disegnano uguali. */
    private class Group(val id: String, val classes: List<String>, val size: Int, val color: Int)

    /** Un contorno delle strade: largo [wide] bordi, con [tint] del colore della strada. */
    private class Rim(val id: String, val wide: Double, val tint: Float = 0f)
    private val EDGE = listOf(Rim("-bordo", 1.0))
    /** Negli stili che brillano, dentro lo stesso bordo scuro, un bagliore stretto: gradini così sottili che non si vedono. */
    private val GLOW = EDGE + listOf(Rim("-alone", 0.52, 0.18f), Rim("-alone-2", 0.38, 0.34f), Rim("-alone-3", 0.24, 0.5f), Rim("-alone-4", 0.11, 0.68f))
    /** Quanti giri ha il bagliore, oltre al bordo scuro. */
    val RIMS = GLOW.size - 1
    /** Quanto è largo il giro [i] del bordo rispetto a tutto il bordo. */
    fun rimWide(i: Int) = GLOW[i].wide
    /** Il bagliore per cui sono pensate le tinte di [GLOW]: quello di Neon. */
    private const val GLOW_FULL = 0.55f
    /** Il bagliore del percorso, dal largo allo stretto: larghezza rispetto alla linea, e quanto colore del percorso. */
    private val ROUTE_GLOW = listOf(1.75 to 0.1f, 1.57 to 0.2f, 1.39 to 0.32f, 1.21 to 0.46f)
    /** Quanto occupa la linea del percorso per lato, bagliore compreso, in dp. */
    fun routeHalf(zoom: Double): Double = RoadWidths.route.at(zoom) * ROUTE_GLOW[0].first / 2

    /** Larghezza della cornice dell'isolato a zoom 16. Con i palazzi è più stretta, altrimenti taglierebbe le case. */
    /** Quanto è largo il contorno dello stesso colore che tiene insieme i palazzi. */
    private val BODY = RoadWidths.Table(listOf(14.0, 16.0, 18.0), listOf(0.5, 3.0, 9.0))
    fun bodyWidth(zoom: Double) = BODY.at(zoom)
    private const val BAND_DP = 19.5
    val GRASS = listOf("grass", "wood", "farmland")
    private val FONT get() = JSONArray(listOf("Noto Sans Regular"))
    private val ROUND get() = obj("line-cap" to "round", "line-join" to "round")
    private val IN_TUNNEL get() = ex("==", get("brunnel"), "tunnel")
    private val ONE_WAY get() = ex("any", ex("==", get("oneway"), 1), ex("==", get("oneway"), -1))

    const val STREET_NAMES = "scritte-vie"

    /** Quali nomi scrivere: quelli delle vie principali, tranne [here], la via dove si è, quando è già scritta altrove sullo schermo. */
    fun namesFilter(here: String?): JSONArray = inClass(HIGHWAYS + MAINS).let { if (here.isNullOrEmpty()) it else ex("all", it, ex("!=", get("name"), here)) }

    /** Quanto resta del colore delle stradine in quelle spente, e quanto del loro bordo. */
    private const val QUIET_TINT = 0.5f
    /** Quanto le stradine spente si devono staccare almeno dal terreno o dal loro bordo: negli stili più bui metà del colore non basta. */
    private const val QUIET_CONTRAST = 1.45
    private const val QUIET_EDGE = 0.7

    /** Larghezza di una strada a ogni zoom, come in [RoadWidths.drawn]: le rampe, e le carreggiate a senso unico delle strade grandi, sono più strette. [add] = in più, in dp. */
    private fun width(size: Int, add: (Double) -> Double = { 0.0 }): JSONArray =
        byZoom(*RoadWidths.of(size).zooms.map { z -> z to widthAt(size, z, add(z)) }.toTypedArray())

    /** Lo stesso per un livello solo che disegna tutti i [groups]. */
    private fun widths(groups: List<Group>, add: (Double) -> Double = { 0.0 }): JSONArray = byZoom(*RoadWidths.street.zooms.map { z ->
        z to ex("case", *groups.drop(1).flatMap { listOf(inClass(it.classes), widthAt(it.size, z, add(z))) }.toTypedArray(), widthAt(groups[0].size, z, add(z)))
    }.toTypedArray())

    private fun widthAt(size: Int, z: Double, more: Double): JSONArray {
        val ramp = ex("==", get("ramp"), 1)
        val half = RoadWidths.half(z)
        val factor = if (size == RoadWidths.MAIN || size == RoadWidths.FAST) ex("case", ex("has", "stretta"), half * RoadWidths.SLIM, ramp, half, ONE_WAY, half, 1) else ex("case", ramp, RoadWidths.RAMP, 1)
        return ex("+", ex("*", factor, RoadWidths.of(size).at(z)), more)
    }

    /** Larghezza della strada percorsa, e degli anelli delle rotonde piccole: quelli hanno "k", quante volte sono larghi come una via. */
    private fun riddenWidth(add: (Double) -> Double = { 0.0 }): JSONArray = RoadWidths.ridden.let { t ->
        byZoom(*t.zooms.zip(t.dp).map { (z, dp) -> z to ex("+", ex("case", ex("has", "k"), ex("*", get("k"), RoadWidths.street.at(z)), dp), add(z)) }.toTypedArray())
    }

    private fun ex(vararg parts: Any) = JSONArray(parts.toList())
    private fun get(key: String) = ex("get", key)
    private fun obj(vararg pairs: Pair<String, Any>) = JSONObject().apply { for ((k, v) in pairs) put(k, v) }
    private fun byZoom(vararg stops: Pair<Number, Any>) = ex("interpolate", ex("linear"), ex("zoom"), *stops.flatMap { listOf(it.first, it.second) }.toTypedArray())
    private fun byZoom(t: RoadWidths.Table) = byZoom(*t.zooms.zip(t.dp).toTypedArray())

    /** Lato dell'icona invisibile, in dp. */
    const val EMPTY_DP = 18

    /**
     * Copre un rettangolo dello schermo con icone invisibili: le loro posizioni rispetto all'auto, in dp. L'auto sullo schermo
     * sta ferma, quindi agganciate a lei restano ferme anche loro.
     */
    fun hudOffsets(left: Float, top: Float, right: Float, bottom: Float): List<Pair<Float, Float>> {
        fun centres(a: Float, b: Float): List<Float> {
            val n = Math.ceil(((b - a) / EMPTY_DP).toDouble()).toInt().coerceAtLeast(1)
            return List(n) { a + (b - a) * (it + 0.5f) / n }
        }
        return centres(top, bottom).flatMap { y -> centres(left, right).map { it to y } }
    }

    /**
     * Icone invisibili anche lungo il bordo della vista tonda, che ha il centro in ([cx], [cy]) rispetto all'auto e raggio [r]: un
     * nome che il cerchio taglierebbe a metà non si scrive.
     */
    fun borderOffsets(cx: Float, cy: Float, r: Float): List<Pair<Float, Float>> {
        val at = r + EMPTY_DP * 0.3f
        val n = Math.ceil(2 * Math.PI * at / (EMPTY_DP * 0.9)).toInt()
        return List(n) { k -> (2 * Math.PI * k / n).let { cx + at * Math.cos(it).toFloat() to cy + at * Math.sin(it).toFloat() } }
    }

    /** Lo stesso lungo i due lati dello schermo nella vista telefono: [left] e [right] sono i bordi rispetto all'auto, in dp. */
    fun sideOffsets(left: Float, right: Float, top: Float, bottom: Float): List<Pair<Float, Float>> =
        listOf(left - EMPTY_DP * 0.3f, right + EMPTY_DP * 0.3f).flatMap { x -> coarseOffsets(x - EMPTY_DP / 2f, top, x + EMPTY_DP / 2f, bottom) }

    /**
     * Come [hudOffsets], ma con le icone invisibili distanziate: sui riquadri grandi del telefono ne bastano meno della metà, perché
     * tra una e l'altra non passano né un simbolo né un nome. Quelle in fondo toccano i lati del rettangolo.
     */
    fun coarseOffsets(left: Float, top: Float, right: Float, bottom: Float): List<Pair<Float, Float>> {
        fun centres(a: Float, b: Float): List<Float> {
            val free = b - a - EMPTY_DP
            if (free <= 0) return listOf((a + b) / 2)
            val n = Math.ceil((free / COARSE_DP).toDouble()).toInt()
            return List(n + 1) { a + EMPTY_DP / 2f + free * it / n }
        }
        return centres(top, bottom).flatMap { y -> centres(left, right).map { it to y } }
    }

    private const val COARSE_DP = 34

    const val VEIL_LAYER = "velo"
    const val DIM_ISLANDS = "isole-risalto"
    const val VEIL_COLOR = 0xFF05070A.toInt()

    /** Quanto è scuro il velo di "Percorso in risalto": un po' di più negli stili chiari, dove si nota meno. */
    fun veil(s: RadarStyle): Float = 0.30f + 0.14f * light(s.land)

    /** Icone e scritte stanno sopra il percorso, quindi sopra il velo: si attenuano da sole. Le scritte meno, per leggerle. */
    const val FOCUS_ICONS = 0.55f
    const val FOCUS_TEXT = 0.75f

    /** Quanto è chiaro un colore, da 0 (nero) a 1 (bianco). */
    fun light(c: Int): Float = ((c shr 16 and 255) * 0.3f + (c shr 8 and 255) * 0.59f + (c and 255) * 0.11f) / 255f

    /** Chi prepara i dati scrive 5 metri quando di un palazzo non si sa l'altezza: non vuol dire che sia basso. */
    const val UNKNOWN_HEIGHT = 5
    private val BUILDING_HEIGHT = ex("coalesce", get("render_height"), UNKNOWN_HEIGHT)

    /** Colori dei palazzi per altezza in metri, come nelle immagini approvate: il più basso verso il terreno, il più alto verso le strade. */
    private val SOFT_STEPS = listOf<Pair<Int, (RadarStyle) -> Int>>(3 to { s -> blend(s.ground, s.building, 0.6f) }, 14 to { s -> s.building },
        32 to { s -> blend(s.building, s.street, 0.16f) })

    /**
     * Con "Altezza dei palazzi" acceso: più il palazzo è alto più si stacca dal terreno. Negli stili dove i palazzi sono più chiari del
     * terreno va verso il colore delle vie senza mai raggiungerlo, negli altri si scurisce.
     */
    private val HEIGHT_STEPS = listOf(3 to 0.0f, 10 to 0.0f, 20 to 0.18f, 40 to 0.36f, 100 to 0.55f).map { (m, f) ->
        m to { s: RadarStyle ->
            when {
                black(s) -> blend(s.building, s.street, BLACK_ROOF + (if (m == 3) -0.1f else f * 0.6f))
                m == 3 -> blend(s.building, s.ground, 0.4f)
                light(s.building) > light(s.ground) -> blend(s.building, s.street, f)
                else -> blend(s.building, 0, f * 0.47f)
            }
        }
    }

    /** I colori dei palazzi dal più basso al più alto. */
    fun buildingColors(s: RadarStyle, heights: Boolean): List<Int> = (if (heights) HEIGHT_STEPS else SOFT_STEPS).map { it.second(s) }

    /** true se il terreno è così scuro che un'ombra non si vedrebbe. */
    private fun black(s: RadarStyle) = light(s.ground) < 0.05f
    private const val BLACK_ROOF = 0.35f

    /** I palazzi di altezza sconosciuta restano del colore normale. */
    private fun heightColors(s: RadarStyle, steps: List<Pair<Int, (RadarStyle) -> Int>>): JSONArray =
        ex("case", ex("==", BUILDING_HEIGHT, UNKNOWN_HEIGHT), hex(if (steps === HEIGHT_STEPS) steps[1].second(s) else s.building),
            ex("interpolate", ex("linear"), BUILDING_HEIGHT, *steps.flatMap { (m, color) -> listOf(m, hex(color(s))) }.toTypedArray()))

    /** Le frecce contrastano con la strada: scure sulle strade chiare, chiare su quelle scure. Mai bianche: il bianco è dell'auto. */
    fun arrowColor(s: RadarStyle, road: Int): Int {
        s.arrows?.let { return it }
        val light = (road shr 16 and 255) * 0.3 + (road shr 8 and 255) * 0.59 + (road and 255) * 0.11
        return if (light > 100) 0xFF22262C.toInt() else 0xFFC8CED6.toInt()
    }

    /** Colore della freccia della svolta sul quadrato del colore del percorso: bianca, o scura se il percorso è giallo. */
    fun inkOn(c: Int): Int = if (luminance(c) > 0.4) 0xFF15181D.toInt() else 0xFFFFFFFF.toInt()

    private fun luminance(c: Int): Double {
        fun part(shift: Int) = ((c shr shift and 255) / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
    }

    fun needsGlyphs(options: Set<Option>) =
        options.any { it == Option.NAMES || it == Option.SHIELDS }

    /** Filtro: ["in", ["get", "class"], ["literal", [...]]] */
    private fun inClass(classes: List<String>) = ex("in", get("class"), ex("literal", JSONArray(classes)))

    /** Colore delle corsie di parcheggio e delle vie private: più spento delle altre stradine, ma sempre visibile. */
    fun quiet(s: RadarStyle): Int = (0..10).map { blend(s.ground, s.service, QUIET_TINT + it * (1 - QUIET_TINT) / 10) }
        .let { all -> all.firstOrNull { maxOf(contrast(it, s.ground), contrast(it, s.roadOutline)) >= QUIET_CONTRAST } ?: all.last() }

    /** Da 1, colori ugualmente chiari, a 21, bianco e nero. */
    fun contrast(a: Int, b: Int): Double {
        val (dark, light) = listOf(luminance(a), luminance(b)).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    /** Mescola due colori: f = 0 tutto [a], f = 1 tutto [b]. */
    fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(c: Int, sh: Int) = (c shr sh) and 0xff
        fun mix(sh: Int) = Math.round(ch(a, sh) + (ch(b, sh) - ch(a, sh)) * f).coerceIn(0, 255)
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    fun hex(c: Int) = String.format("#%06x", c and 0xffffff)
}
