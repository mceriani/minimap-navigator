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

    private val STREETS = listOf("minor", "service")
    private val MAINS = listOf("primary", "secondary", "tertiary")
    private val HIGHWAYS = listOf("motorway", "trunk")

    const val ROUTE_SOURCE = "percorso"
    const val ARROW_SOURCE = "frecce"
    /** Più lontano di così le frecce dei sensi unici non si disegnano. */
    const val ARROW_MIN_ZOOM = 15.0
    private const val FONTS_URL = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

    /** Livelli di dettaglio della mappa, scelti dall'utente con il tasto "Dettaglio". */
    enum class Detail(val label: String) { MIN("Minimo"), MED("Medio"), MAX("Massimo") }

    /** Aggiunte alla mappa che si accendono e spengono dal pannello "Opzioni mappa". */
    enum class Option(val label: String, val defaultOn: Boolean) {
        FOCUS("Percorso in risalto", false),
        BUILDINGS("Palazzi", true),
        HEIGHTS("Altezza dei palazzi (dall'alto)", false),
        ONEWAY("Frecce sensi unici (dall'alto)", true),
        BRIDGES("Gallerie e ponti", true),
        SHIELDS("Numeri delle strade (A4, SS36)", false),
        FUEL("Distributori di benzina", false),
        PARKING("Parcheggi", false),
        NAMES("Nomi delle vie", false),
        TILT("Vista inclinata 3D", false);

        companion object {
            val DEFAULT: Set<Option> = values().filter { it.defaultOn }.toSet()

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
                return values().filter { if (it.name in old) it.name in on else it.defaultOn }.toSet()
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
    const val ICON_SHIELD_GREEN = "ico-cartello-verde"
    const val ICON_SHIELD_BLUE = "ico-cartello-blu"

    /** Le strade su cui può passare il viaggio demo: niente passi carrai, parcheggi e strade private. */
    val DEMO_ROADS = HIGHWAYS + MAINS + "minor"

    fun build(s: RadarStyle, detailAsked: Detail = Detail.MED, options: Set<Option> = Option.DEFAULT): String {
        // Vista inclinata, sul modello della minimappa di GTA 6: mappa molto semplice, isolati a tinta piena
        // senza le sagome degli edifici, strade larghe senza bordi, percorso spesso con bordo chiaro.
        val tilted = Option.TILT in options
        // La vista inclinata ha un solo livello di dettaglio: i blocchi in rilievo sono sempre presenti.
        val detail = if (tilted) Detail.MED else detailAsked
        val layers = JSONArray()
        layers.put(JSONObject().put("id", "sfondo").put("type", "background")
            .put("paint", JSONObject().put("background-color", hex(s.land))))

        layers.put(fill("acqua", "water", s.water, null))
        if (detail != Detail.MIN) {
            layers.put(fill("verde", "landcover", s.park, inClass(listOf("grass", "wood", "farmland"))))
            layers.put(fill("parchi", "park", s.park, null))
            if (!tilted && Option.BUILDINGS in options) {
                if (Option.HEIGHTS in options) layers.put(shadows(s))
                val b = fill("edifici", "building", s.building, null).put("minzoom", 14)
                if (Option.HEIGHTS in options) b.getJSONObject("paint").put("fill-color", heightColors(s))
                layers.put(b)
            }
        }

        val streets = if (detail == Detail.MAX) STREETS else listOf("minor")
        val groups = listOf(
            Triple("vie", streets, s.street) to floatArrayOf(1.5f, 7f),
            Triple("principali", MAINS, s.main) to floatArrayOf(2.5f, 10f),
            Triple("autostrade", HIGHWAYS, s.highway) to floatArrayOf(3.5f, 13f),
        )
        // Prima tutti i bordi scuri, poi le strade sopra: così gli incroci restano puliti.
        // Nella vista inclinata niente bordi: strade e isolati si toccano morbidi, come in GTA 6.
        val bridges = Option.BRIDGES in options
        if (!tilted) for ((g, w) in groups) {
            layers.put(line(g.first + "-bordo", g.second, s.roadOutline, w[0] + 2f, w[1] + 4f, 0f, tunnelFade = bridges))
        }
        if (s.glow > 0f) {
            for ((g, w) in groups) {
                val l = line(g.first + "-alone", g.second, s.colorFor(g.first), w[0] * 2f, w[1] * 2.2f, s.glow, 0.45f)
                if (tilted) l.getJSONObject("paint").put("line-width", metersWide(TILT_ROAD_M.getValue(g.first) * 1.8, w[0] * 2f, narrowOneWay = true))
                layers.put(l)
            }
        }
        for ((g, w) in groups) {
            val l = line(g.first, g.second, g.third, w[0], w[1], 0f, tunnelFade = bridges)
            // Vista inclinata: strade larghe "vere", in metri, che si allargano avvicinandosi come in GTA 6
            // (in pixel fissi resterebbero fili sottili anche davanti all'auto).
            if (tilted) l.getJSONObject("paint").put("line-width", metersWide(TILT_ROAD_M.getValue(g.first), w[0], narrowOneWay = true))
            layers.put(l)
        }
        // Ponti: ridisegnati sopra le altre strade con un bordo scuro più largo, così si vede che passano sopra.
        if (bridges) {
            for ((g, w) in groups) {
                val edge = line(g.first + "-ponte-bordo", g.second, s.roadOutline, w[0] + 4f, w[1] + 8f, 0f, brunnel = "bridge")
                val deck = line(g.first + "-ponte", g.second, g.third, w[0], w[1], 0f, brunnel = "bridge")
                if (tilted) {
                    val m = TILT_ROAD_M.getValue(g.first)
                    edge.getJSONObject("paint").put("line-width", metersWide(m + 5.0, w[0] + 4f, narrowOneWay = true))
                    deck.getJSONObject("paint").put("line-width", metersWide(m, w[0], narrowOneWay = true))
                }
                layers.put(edge)
                layers.put(deck)
            }
        }
        // Sensi unici: piccole frecce lungo la strada, nel verso in cui si può andare.
        // Nella vista inclinata niente frecce: in prospettiva quelle lontane si ammassano, e la minimappa
        // di riferimento non le ha. Restano nella vista dall'alto.
        if (Option.ONEWAY in options && !tilted) {
            // Posizioni e forma le calcola l'app (vedi OneWayArrows): una sola freccia per isolato. Sono figure
            // disegnate sulla strada e non icone, perché le icone a volte MapLibre le conta ma non le disegna.
            layers.put(JSONObject().put("id", "sensi-unici").put("type", "fill").put("source", ARROW_SOURCE)
                .put("minzoom", ARROW_MIN_ZOOM)
                .put("paint", JSONObject().put("fill-opacity", 0.8)
                    .put("fill-color", JSONArray(listOf("match", JSONArray(listOf("get", "class")),
                        JSONArray(HIGHWAYS), hex(arrowColor(s.highway)), JSONArray(MAINS), hex(arrowColor(s.main)),
                        hex(arrowColor(s.street)))))))
        }

        // Vista inclinata: edifici come blocchi in rilievo tutti alla stessa altezza, come nella minimappa
        // di GTA 6 (tetto chiaro, lati più scuri). Sopra le strade, così coprono quelle che passano dietro;
        // il percorso resta disegnato sopra a tutto.
        if (tilted && Option.BUILDINGS in options) {
            // Da zoom 13: la parte lontana usa riquadri meno dettagliati, e da 14 in su lascerebbe una
            // fascia senza edifici verso l'orizzonte.
            layers.put(JSONObject().put("id", "edifici-3d").put("type", "fill-extrusion").put("source", SOURCE)
                .put("source-layer", "building").put("minzoom", 13)
                .put("paint", JSONObject()
                    .put("fill-extrusion-color", hex(s.blockTop))
                    .put("fill-extrusion-height", BLOCK_HEIGHT_M)
                    .put("fill-extrusion-base", 0)
                    .put("fill-extrusion-vertical-gradient", true)
                    .put("fill-extrusion-opacity", 1.0)))
        }

        // "Percorso in risalto": un velo scuro su tutto quello che è già disegnato, subito sotto il percorso. Qui è trasparente:
        // lo scurisce l'app solo quando c'è un percorso da seguire (vedi MainActivity.pushFocus).
        if (Option.FOCUS in options) {
            layers.put(JSONObject().put("id", VEIL_LAYER).put("type", "background")
                .put("paint", JSONObject().put("background-color", hex(VEIL_COLOR)).put("background-opacity", 0)))
        }

        if (tilted) {
            // Percorso della vista inclinata: spesso, con un bordo più chiaro, e che sfuma vicino all'auto
            // (la sfumatura la regola l'app in base a quanto è lungo il pezzo che resta, vedi routeFade).
            val w = metersWide(TILT_ROUTE_M, 4f)
            val wEdge = metersWide(TILT_ROUTE_M + 3.0, 6f)
            layers.put(JSONObject().put("id", "percorso-bordo").put("type", "line").put("source", ROUTE_SOURCE)
                .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                .put("paint", JSONObject().put("line-width", wEdge)
                    .put("line-gradient", routeFade(blend(s.route, 0xFFFFFFFF.toInt(), 0.55f), 0.06))))
            layers.put(JSONObject().put("id", "percorso").put("type", "line").put("source", ROUTE_SOURCE)
                .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
                .put("paint", JSONObject().put("line-width", w).put("line-gradient", routeFade(s.route, 0.06))))
        } else {
        // Percorso da seguire: bordo scuro, alone e linea colorata sopra le strade.
        val routeW = JSONArray(listOf("interpolate", JSONArray(listOf("linear")), JSONArray(listOf("zoom")), 12, 4, 17, 11))
        layers.put(JSONObject().put("id", "percorso-bordo").put("type", "line").put("source", ROUTE_SOURCE)
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", JSONObject().put("line-color", hex(s.roadOutline))
                .put("line-width", JSONArray(listOf("interpolate", JSONArray(listOf("linear")), JSONArray(listOf("zoom")), 12, 7, 17, 16)))))
        layers.put(JSONObject().put("id", "percorso-alone").put("type", "line").put("source", ROUTE_SOURCE)
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", JSONObject().put("line-color", hex(s.route)).put("line-width", routeW)
                .put("line-blur", 8).put("line-opacity", 0.6)))
        layers.put(JSONObject().put("id", "percorso").put("type", "line").put("source", ROUTE_SOURCE)
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", JSONObject().put("line-color", hex(s.route)).put("line-width", routeW)))
        }

        // Linea invisibile con i nomi delle vie: serve solo per sapere su che via sono.
        layers.put(JSONObject()
            .put("id", NAME_LAYER).put("type", "line").put("source", SOURCE)
            .put("source-layer", "transportation_name")
            .put("paint", JSONObject().put("line-width", 12).put("line-opacity", 0.01)))

        // Distributori e parcheggi: icone disegnate dall'app.
        for ((opt, pair) in listOf(Option.FUEL to ("fuel" to ICON_FUEL), Option.PARKING to ("parking" to ICON_PARKING))) {
            if (opt !in options) continue
            layers.put(JSONObject().put("id", "poi-" + pair.first).put("type", "symbol").put("source", SOURCE)
                .put("source-layer", "poi").put("minzoom", 13)
                .put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "class")), pair.first)))
                .put("layout", JSONObject().put("icon-image", pair.second)
                    .put("icon-allow-overlap", true)))
        }

        // Numeri delle strade (A4, SS36...) in un cartello verde (autostrade) o blu (le altre).
        if (Option.SHIELDS in options) {
            layers.put(JSONObject().put("id", "cartelli").put("type", "symbol").put("source", SOURCE)
                .put("source-layer", "transportation_name").put("minzoom", 10)
                .put("filter", JSONArray(listOf("all", JSONArray(listOf("has", "ref")),
                    inClass(listOf("motorway", "trunk", "primary", "secondary")))))
                .put("layout", JSONObject()
                    .put("symbol-placement", "line").put("symbol-spacing", 500)
                    .put("text-field", JSONArray(listOf("get", "ref")))
                    .put("text-font", JSONArray(listOf("Noto Sans Regular")))
                    .put("text-size", 12)
                    .put("text-rotation-alignment", "viewport")
                    .put("icon-rotation-alignment", "viewport")
                    .put("icon-image", JSONArray(listOf("match", JSONArray(listOf("get", "class")),
                        "motorway", ICON_SHIELD_GREEN, ICON_SHIELD_BLUE)))
                    .put("icon-text-fit", "both")
                    .put("icon-text-fit-padding", JSONArray(listOf(3, 6, 3, 6))))
                .put("paint", JSONObject().put("text-color", "#ffffff")))
        }

        // Nomi delle vie scritti lungo le strade.
        if (Option.NAMES in options) {
            layers.put(JSONObject()
                .put("id", "scritte-vie").put("type", "symbol").put("source", SOURCE)
                .put("source-layer", "transportation_name").put("minzoom", 14)
                .put("layout", JSONObject()
                    .put("symbol-placement", "line")
                    .put("text-field", JSONArray(listOf("get", "name")))
                    .put("text-font", JSONArray(listOf("Noto Sans Regular")))
                    .put("text-size", 12))
                .put("paint", JSONObject()
                    .put("text-color", "#e6e9ec")
                    .put("text-halo-color", hex(s.roadOutline))
                    .put("text-halo-width", 1.5)))
        }

        val style = JSONObject()
            .put("version", 8)
            .put("name", "Minimap " + s.name)
            // Luce morbida dall'alto per i blocchi in rilievo (lati un po' più scuri del tetto).
            .put("light", JSONObject().put("anchor", "viewport").put("color", "#ffffff")
                .put("intensity", 0.35).put("position", JSONArray(listOf(1.3, 0, 40))))
            .put("sources", JSONObject()
                .put(SOURCE, JSONObject().put("type", "vector").put("url", SOURCE_URL))
                .put(ARROW_SOURCE, JSONObject().put("type", "geojson")
                    .put("data", JSONObject().put("type", "FeatureCollection").put("features", JSONArray())))
                .put(ROUTE_SOURCE, JSONObject().put("type", "geojson").put("lineMetrics", true)
                    .put("data", JSONObject().put("type", "FeatureCollection").put("features", JSONArray()))))
            .put("layers", layers)
        if (needsGlyphs(options)) style.put("glyphs", FONTS_URL)
        return style.toString()
    }

    const val VEIL_LAYER = "velo"
    const val VEIL_COLOR = 0xFF05070A.toInt()

    /** Quanto è scuro il velo di "Percorso in risalto": un po' di più negli stili chiari, dove si nota meno. */
    fun veil(s: RadarStyle): Float = 0.30f + 0.14f * light(s.land)

    /** Icone e scritte stanno sopra il percorso, quindi sopra il velo: si attenuano da sole. Le scritte meno, per leggerle. */
    const val FOCUS_ICONS = 0.55f
    const val FOCUS_TEXT = 0.75f

    /** Quanto è chiaro un colore, da 0 (nero) a 1 (bianco). */
    fun light(c: Int): Float = ((c shr 16 and 255) * 0.3f + (c shr 8 and 255) * 0.59f + (c and 255) * 0.11f) / 255f

    /**
     * Colore di un palazzo alto [h] metri: più è alto, più si stacca dal terreno. Negli stili scuri si schiarisce verso il
     * colore delle vie senza mai raggiungerlo, in quelli chiari si scurisce.
     */
    fun buildingColor(s: RadarStyle, h: Int): Int {
        val lighter = light(s.building) > light(s.land)
        return when (h) {
            LOW -> blend(s.building, s.land, 0.4f)
            MID -> s.building
            TALL -> if (lighter) blend(s.building, s.street, 0.15f) else blend(s.building, 0, 0.07f)
            HIGH -> if (lighter) blend(s.building, s.street, 0.35f) else blend(s.building, 0, 0.15f)
            else -> if (lighter) blend(s.building, s.street, 0.55f) else blend(s.building, 0, 0.26f)
        }
    }

    private const val LOW = 3
    private const val MID = 12
    private const val TALL = 25
    private const val HIGH = 50
    private const val TOWER = 100
    /** Le altezze in metri a cui cambia il colore, le stesse della pagina di prova. */
    val HEIGHT_STEPS = listOf(LOW, MID, TALL, HIGH, TOWER)

    /** Chi prepara i dati scrive 5 metri quando di un palazzo non si sa l'altezza: non vuol dire che sia basso. */
    const val UNKNOWN_HEIGHT = 5

    /** I palazzi di altezza sconosciuta restano del colore normale. */
    private fun heightColors(s: RadarStyle): JSONArray {
        val h = JSONArray(listOf("get", "render_height"))
        val byHeight = JSONArray(listOf("interpolate", JSONArray(listOf("linear")), h))
        for (m in HEIGHT_STEPS) byHeight.put(m).put(hex(buildingColor(s, m)))
        val unknown = JSONArray(listOf("any", JSONArray(listOf("!", JSONArray(listOf("has", "render_height")))),
            JSONArray(listOf("==", h, UNKNOWN_HEIGHT))))
        return JSONArray(listOf("case", unknown, hex(s.building), byHeight))
    }

    /** Ombra dei palazzi da 9 metri in su: la stessa sagoma, più scura del terreno e spostata di 5 metri. */
    private fun shadows(s: RadarStyle): JSONObject {
        val o = fill("ombre", "building", blend(s.land, 0, 0.35f), JSONArray(listOf(">=", JSONArray(listOf("get", "render_height")), 9)))
            .put("minzoom", 14)
        val shift = JSONArray(listOf("interpolate", JSONArray(listOf("exponential", 2)), JSONArray(listOf("zoom"))))
        for (z in listOf(14, 16, 18, 20)) {
            val dp = 5.0 / (40_075_016.686 * Math.cos(Math.toRadians(45.0)) / 512.0) * Math.pow(2.0, z.toDouble())
            shift.put(z).put(JSONArray(listOf("literal", JSONArray(listOf(dp * 0.7, dp)))))
        }
        o.getJSONObject("paint").put("fill-opacity", 0.55).put("fill-antialias", false)
            .put("fill-translate", shift).put("fill-translate-anchor", "viewport")
        return o
    }

    /** Le frecce contrastano con la strada: scure sulle strade chiare, chiare su quelle scure. Mai bianche: il bianco è dell'auto. */
    fun arrowColor(road: Int): Int {
        val light = (road shr 16 and 255) * 0.3 + (road shr 8 and 255) * 0.59 + (road and 255) * 0.11
        return if (light > 100) 0xFF22262C.toInt() else 0xFFC8CED6.toInt()
    }

    fun needsGlyphs(options: Set<Option>) =
        options.any { it == Option.NAMES || it == Option.SHIELDS }

    private fun RadarStyle.colorFor(group: String) = when (group) {
        "vie" -> street
        "principali" -> main
        else -> highway
    }

    private fun fill(id: String, sourceLayer: String, color: Int, filter: JSONArray?): JSONObject {
        val o = JSONObject().put("id", id).put("type", "fill").put("source", SOURCE)
            .put("source-layer", sourceLayer)
            .put("paint", JSONObject().put("fill-color", hex(color)).put("fill-antialias", true))
        if (filter != null) o.put("filter", filter)
        return o
    }

    /** Larghezze (metri sul terreno) nella vista inclinata: più larghe del vero, come nei giochi. */
    val TILT_ROAD_M = mapOf("vie" to 16.0, "principali" to 22.0, "autostrade" to 28.0)
    const val TILT_ROUTE_M = 7.0

    /**
     * Larghezza di linea che vale [meters] metri sul terreno a ogni zoom (a 45° di latitudine, l'Italia),
     * mai sotto [minDp] quando si guarda da lontano. Tra uno zoom e l'altro raddoppia, come la mappa.
     */
    fun metersWide(meters: Double, minDp: Float, narrowOneWay: Boolean = false): JSONArray {
        val mPerDpZ16 = 40_075_016.686 * Math.cos(Math.toRadians(45.0)) / 512.0 / 65536.0
        fun at(z: Int) = maxOf(minDp.toDouble(), meters / mPerDpZ16 * Math.pow(2.0, (z - 16).toDouble()))
        // Rampe e carreggiate a senso unico (le due metà di un viale) più strette: larghe come una strada
        // intera si accavallerebbero in una macchia unica.
        fun v(z: Int): Any = if (!narrowOneWay) at(z) else JSONArray(listOf("*", JSONArray(listOf("case",
            JSONArray(listOf("==", JSONArray(listOf("get", "ramp")), 1)), RAMP_FACTOR,
            JSONArray(listOf("any", JSONArray(listOf("==", JSONArray(listOf("get", "oneway")), 1)),
                JSONArray(listOf("==", JSONArray(listOf("get", "oneway")), -1)))), ONEWAY_FACTOR,
            1.0)), at(z)))
        return JSONArray(listOf("interpolate", JSONArray(listOf("exponential", 2)), JSONArray(listOf("zoom")),
            12, v(12), 14, v(14), 16, v(16), 18, v(18), 20, v(20)))
    }

    /** Altezza dei blocchi nella vista inclinata: bassi, perché non coprano la strada dietro. */
    const val BLOCK_HEIGHT_M = 10

    const val RAMP_FACTOR = 0.5
    const val ONEWAY_FACTOR = 0.6

    private fun line(
        id: String, classes: List<String>, color: Int, wLow: Float, wHigh: Float, blur: Float, opacity: Float = 1f,
        tunnelFade: Boolean = false, brunnel: String? = null,
    ): JSONObject {
        // Con "Gallerie e ponti" le strade in galleria sono più trasparenti.
        val op: Any = if (tunnelFade) JSONArray(listOf("case",
            JSONArray(listOf("==", JSONArray(listOf("get", "brunnel")), "tunnel")), (opacity * 0.4).toDouble(), opacity.toDouble()))
        else opacity.toDouble()
        val paint = JSONObject()
            .put("line-color", hex(color))
            .put("line-width", JSONArray(listOf("interpolate", JSONArray(listOf("exponential", 1.5)), JSONArray(listOf("zoom")), 12, wLow, 17, wHigh)))
            .put("line-opacity", op)
        if (blur > 0f) paint.put("line-blur", blur.toDouble())
        return JSONObject().put("id", id).put("type", "line").put("source", SOURCE)
            .put("source-layer", "transportation")
            .put("filter", if (brunnel == null) inClass(classes) else JSONArray(listOf("all", inClass(classes),
                JSONArray(listOf("==", JSONArray(listOf("get", "brunnel")), brunnel)))))
            .put("layout", JSONObject().put("line-cap", "round").put("line-join", "round"))
            .put("paint", paint)
    }

    /** Filtro: ["in", ["get", "class"], ["literal", [...]]] */
    private fun inClass(classes: List<String>) =
        JSONArray(listOf("in", JSONArray(listOf("get", "class")), JSONArray(listOf("literal", JSONArray(classes)))))

    /**
     * Colore del percorso che parte trasparente all'auto (inizio della linea) e diventa pieno
     * dopo la frazione [fade] della lunghezza.
     */
    fun routeFade(color: Int, fade: Double): JSONArray {
        val r = (color shr 16) and 0xff
        val g = (color shr 8) and 0xff
        val b = color and 0xff
        return JSONArray(listOf("interpolate", JSONArray(listOf("linear")), JSONArray(listOf("line-progress")),
            0, "rgba($r,$g,$b,0)", fade.coerceIn(0.001, 0.9), "rgba($r,$g,$b,1)"))
    }

    /** Mescola due colori: f = 0 tutto [a], f = 1 tutto [b]. */
    fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(c: Int, sh: Int) = (c shr sh) and 0xff
        fun mix(sh: Int) = (ch(a, sh) + (ch(b, sh) - ch(a, sh)) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    fun hex(c: Int) = String.format("#%06x", c and 0xffffff)
}
