package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject

/** I colori della vista inclinata: di notte quelli della minimappa di GTA 6, di giorno le stesse tinte un po' più staccate per il sole. */
class TiltColors(val name: String, val road: Int, val bridgeEdge: Int, val block: Int, val green: Int, val water: Int, val lane: Int, val towerLow: Int, val towerHigh: Int,
                 val towerOpacity: Double, val route: Int, val routeEdge: Int, val haze: Int, val hazeTop: Double, val edge: Int?, val text: Int, val textHalo: Int, val darkLabels: Boolean) {
    /** Gli stessi colori come li vogliono le scritte sopra la mappa. */
    val radar = RadarStyle(name, land = block, band = block, building = towerLow, ground = block, roadOutline = bridgeEdge, street = road, service = lane, main = road,
        highway = road, track = lane, park = green, water = water, route = route, text = text, textHalo = textHalo, darkLabels = darkLabels)

    companion object {
        private fun c(hex: String): Int = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()
        val NIGHT = TiltColors("GTA 6 notte", c("#3b3d4b"), c("#32333f"), c("#111022"), c("#14282e"), c("#17305a"), c("#282a38"), c("#313552"), c("#414770"), .88,
            c("#fd72a7"), c("#ffa3cc"), c("#362e5c"), .55, null, 0xE6E9E9F2.toInt(), 0xE60E0F1E.toInt(), false)
        val DAY = TiltColors("GTA 6 giorno", c("#bab0ac"), c("#a0978f"), c("#88837d"), c("#4f6b57"), c("#7391a8"), c("#a39b96"), c("#9c9da6"), c("#a4aab9"), .86,
            c("#fd72a7"), c("#ffa3cc"), c("#96969c"), .3, c("#746f6a"), 0xFF2C2B2E.toInt(), 0xE6FAF8F5.toInt(), true)
    }
}

/**
 * Lo stile della vista inclinata per MapLibre. Lo sfondo è la strada, sopra ci sono gli isolati: tutte le forme le calcola l'app
 * ([BlockMaker], [TiltTrip]), qui ci sono solo i colori e l'ordine. Il percorso sta sotto i palazzi: chi gli è davanti lo copre.
 */
object TiltStyle {
    /** Le forme ferme, tutte insieme: "k" dice cosa sono. */
    const val GROUND = "terreno"
    const val TOWERS = "palazzi"
    /** Il percorso: i primi metri che compaiono piano, il resto, e la fine che svanisce. */
    const val ROUTE_NEAR = "vicino"
    const val ROUTE_FAR = "lontano"
    const val ROUTE_END = "fine"
    const val HAZE = "foschia"
    const val SIGNS = "segni"
    const val LIGHT_ICON = "semaforo"
    /** Il livello del verde. */
    const val GREENS = "verde"
    val SOURCES = listOf(GROUND, TOWERS, ROUTE_NEAR, ROUTE_FAR, ROUTE_END, HAZE, SIGNS)
    private val MEASURED = setOf(ROUTE_NEAR, ROUTE_END)

    const val BLOCK = 0
    const val GREEN = 1
    const val WATER = 2
    const val LANE = 3
    const val BRIDGE = 4
    const val BRIDGE_OVER = 5
    const val EDGE = 6

    private const val ROUTE_M = 4.2
    private const val RIM_M = .9
    /** Quanta parte del percorso compare piano davanti all'auto, quanto è lungo quel pezzo, e quanto è lunga la fine che svanisce. */
    const val FADE_IN_M = 26.0
    const val NEAR_LINE_M = 46.0
    const val END_FROM_M = 700.0
    const val END_TO_M = 900.0
    /** Metà della larghezza del percorso, bordi compresi. */
    const val ROUTE_HALF_M = (ROUTE_M + RIM_M) / 2

    /** Altezza vera di un palazzo e altezza disegnata: bassi, per orientarsi senza coprire le strade. */
    private val HEIGHTS = listOf(24.0 to 9.0, 32.0 to 11.0, 40.0 to 13.0, 65.0 to 17.0, 100.0 to 21.6, 150.0 to 29.7)
    fun drawnHeight(h: Double): Double {
        if (h <= HEIGHTS[0].first) return HEIGHTS[0].second
        for (i in 1 until HEIGHTS.size) if (h <= HEIGHTS[i].first) {
            val (h0, d0) = HEIGHTS[i - 1]
            val (h1, d1) = HEIGHTS[i]
            return d0 + (d1 - d0) * (h - h0) / (h1 - h0)
        }
        return HEIGHTS.last().second
    }

    fun build(c: TiltColors, lat: Double, green: Boolean = true, names: Boolean = true): String {
        val layers = JSONArray()
        fun add(id: String, type: String, source: String?, paint: JSONObject, layout: JSONObject? = null, filter: JSONArray? = null) {
            layers.put(obj("id" to id, "type" to type, "paint" to paint).apply {
                source?.let { put("source", it) }
                layout?.let { put("layout", it) }
                filter?.let { put("filter", it) }
            })
        }
        fun kind(k: Int) = ex("==", get("k"), k)
        fun fill(id: String, k: Int, color: Int) = add(id, "fill", GROUND, obj("fill-color" to hex(color)), filter = kind(k))
        // Larghezze in metri veri: raddoppiano a ogni livello di zoom.
        val m0 = Geo.metersPerDp(0.0, lat)
        fun meters(w: Double) = ex("interpolate", ex("exponential", 2), ex("zoom"), 12, w * 4096 / m0, 21, w * 2097152 / m0)
        fun bridge(id: String, k: Int, opacity: Double) = add(id, "fill", GROUND,
            obj("fill-color" to ex("match", get("o"), 1, hex(c.bridgeEdge), hex(c.road)), "fill-opacity" to opacity), obj("fill-sort-key" to get("o")), kind(k))
        val line = { obj("line-cap" to "butt", "line-join" to "round") }
        fun route(id: String, source: String, wide: Double, color: Int) = add(id, "line", source, obj("line-width" to meters(wide)).apply {
            when (source) {
                ROUTE_NEAR -> put("line-gradient", ex("interpolate", ex("linear"), ex("line-progress"),
                    *listOf(0.0 to 0.0, .25 to .12, .72 to .9, .86 to 1.0).flatMap { (t, a) -> listOf<Any>(t * FADE_IN_M / NEAR_LINE_M, rgba(color, a)) }.toTypedArray(), 1, rgba(color, 1.0)))
                ROUTE_END -> put("line-gradient", ex("interpolate", ex("linear"), ex("line-progress"), 0, rgba(color, 1.0), 1, rgba(color, 0.0)))
                else -> put("line-color", hex(color))
            }
        }, line())

        add("sfondo", "background", null, obj("background-color" to hex(c.road)))
        fill("isolati", BLOCK, c.block)
        if (c.edge != null) add("orlo", "line", GROUND, obj("line-color" to hex(c.edge), "line-opacity" to .45, "line-width" to meters(.45)), filter = kind(EDGE))
        // Spento resta nello stile, nascosto: così si accende e si spegne senza ricaricare la mappa.
        add(GREENS, "fill", GROUND, obj("fill-color" to hex(c.green)), obj("visibility" to (if (green) "visible" else "none")), kind(GREEN))
        fill("acqua", WATER, c.water)
        fill("viette", LANE, c.lane)
        bridge("ponti-sotto", BRIDGE, 1.0)
        for (s in listOf(ROUTE_FAR, ROUTE_NEAR, ROUTE_END)) route("bordo-$s", s, ROUTE_M + RIM_M, c.routeEdge)
        for (s in listOf(ROUTE_END, ROUTE_FAR, ROUTE_NEAR)) route("percorso-$s", s, ROUTE_M, c.route)
        bridge("ponti-sopra", BRIDGE_OVER, .86)
        add("palazzi", "fill-extrusion", TOWERS, obj(
            "fill-extrusion-height" to get("a"), "fill-extrusion-opacity" to c.towerOpacity, "fill-extrusion-vertical-gradient" to true,
            "fill-extrusion-color" to ex("interpolate", ex("linear"), get("h"), 24, hex(c.towerLow), 100, hex(c.towerHigh))))
        // La foschia in fondo è una serie di strisce appoggiate a terra, con il percorso ritagliato fuori: resta rosa pieno, come nel gioco.
        add("foschia", "fill", HAZE, obj("fill-color" to hex(c.haze), "fill-opacity" to get("v"), "fill-antialias" to false))
        val icons = obj("icon-image" to get("i"), "icon-size" to get("s"), "icon-anchor" to get("p"), "icon-allow-overlap" to true, "icon-ignore-placement" to true,
            "icon-pitch-alignment" to "viewport", "icon-rotation-alignment" to "viewport")
        add("semafori", "symbol", SIGNS, obj("icon-opacity" to get("v")), icons, ex("==", get("i"), LIGHT_ICON))
        if (names) add("vie", "symbol", SIGNS, obj("icon-opacity" to get("v")), JSONObject(icons.toString()), ex("!=", get("i"), LIGHT_ICON))

        val sources = JSONObject()
        for (s in SOURCES) sources.put(s, obj("type" to "geojson", "data" to obj("type" to "FeatureCollection", "features" to JSONArray()),
            "tolerance" to (if (s in MEASURED || s == HAZE) 0.0 else .08), "buffer" to 64).apply { if (s in MEASURED) put("lineMetrics", true) })
        return obj("version" to 8, "sources" to sources, "layers" to layers,
            "light" to obj("anchor" to "viewport", "position" to ex(1.3, 210, 35), "intensity" to .16, "color" to "#ffffff")).toString()
    }

    /** Quanto è fitta la foschia alla riga [y] dello schermo, con l'auto a [carY]: niente dall'altezza [hazeEnd] in giù. */
    fun hazeAt(c: TiltColors, y: Double, carY: Double): Double {
        val t = (y / hazeEnd(carY)).coerceIn(0.0, 1.0)
        return if (t < .35) c.hazeTop * (1 - .55 * t / .35) else c.hazeTop * .45 * (1 - (t - .35) / .65)
    }
    fun hazeEnd(carY: Double) = carY * .62

    private fun ex(vararg parts: Any) = JSONArray(parts.toList())
    private fun get(key: String) = ex("get", key)
    private fun obj(vararg pairs: Pair<String, Any>) = JSONObject().apply { for ((k, v) in pairs) put(k, v) }
    private fun hex(c: Int) = MapStyle.hex(c)
    private fun rgba(c: Int, a: Double) = "rgba(${c shr 16 and 255},${c shr 8 and 255},${c and 255},$a)"
}
