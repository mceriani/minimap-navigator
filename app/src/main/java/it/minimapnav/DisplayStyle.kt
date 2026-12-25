package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject

/**
 * Lo stile della mappa per il display rotondo. Il display non sa che cosa sia una strada: sa riempire e tracciare forme di una certa **classe**, in un
 * certo ordine. Qui lo stile che usa il telefono ([MapStyle.build]) diventa quell'elenco, senza riscriverne le regole: una modifica allo stile
 * arriva da sola anche sul display.
 *
 * Una classe sono tutte le forme che si disegnano allo stesso modo. Le classi si aggiungono e non cambiano mai numero, così i pezzi di mappa già
 * mandati restano validi.
 *
 * [focus]: c'è un percorso e "Percorso in risalto" è acceso.
 */
class DisplayStyle(style: String, private val s: RadarStyle, private val focus: Boolean = false) {
    enum class Kind { FILL, LINE, VEIL, ICON, TEXT }
    /** Come si fa un angolo tra due tratti di una linea. */
    enum class Join { ROUND, MITER, BEVEL }

    /**
     * Un passaggio: tutte le forme della classe [cls], disegnate così. [widths] è la larghezza in dp a ogni zoom intero di [ZOOMS]; per icone e scritte
     * la grandezza sta in [size]. [caps]: estremità tonde.
     */
    data class Pass(val cls: Int, val kind: Kind, val color: Int, val opacity: Double, val widths: List<Double> = emptyList(), val caps: Boolean = false,
                    val join: Join = Join.MITER, val minZoom: Double = 0.0, val icon: String = "", val size: Double = 0.0, val halo: Int = 0, val haloWidth: Double = 0.0,
                    /** Solo la parte di percorso ancora da fare. */
                    val ahead: Boolean = false,
                    /** Si spegne sotto le scritte dell'app: una freccia tagliata a metà da un riquadro non si capisce. */
                    val yields: Boolean = false)

    private class Layer(val id: String, val type: String, val source: String, val filter: JSONArray?, val paint: JSONObject, val layout: JSONObject, val minZoom: Double)

    /** Come si disegna una forma in un livello, e il suo posto tra le altre dello stesso livello. */
    private data class Drawn(val layer: Int, val order: Double, val pass: Pass)

    private val layers: List<Layer>
    val background: Int

    init {
        val all = JSONObject(style).getJSONArray("layers").let { l -> List(l.length()) { l.getJSONObject(it) } }
        // Da vicino il telefono disegna strade e palazzi calcolati dall'app, da lontano quelli dei dati. Al display si mandano sempre i primi.
        val unused = MapStyle.farRoads(all.map { it.getString("id") }) + MapStyle.FAR_LANES + MapStyle.FAR_HOUSES + MapStyle.NAME_LAYER
        background = color(all.first { it.getString("id") == "sfondo" }.getJSONObject("paint").get("background-color"))
        layers = all.filter { it.getString("id") !in unused && it.getString("id") != "sfondo" }.map { l ->
            Layer(l.getString("id"), l.getString("type"), l.optString("source") + l.optString("source-layer").let { if (it.isEmpty()) "" else "/$it" },
                l.optJSONArray("filter"), l.getJSONObject("paint"), l.optJSONObject("layout") ?: JSONObject(),
                // Il limite dei livelli vicini serve solo a scambiarli con quelli lontani, che qui non ci sono.
                l.optDouble("minzoom", 0.0).let { if (it == MapStyle.HOUSES_MIN_ZOOM) 0.0 else it })
        }
    }

    private val classes = LinkedHashMap<List<Drawn>, Int>()
    private val known = HashMap<Triple<String, Map<String, Any>, Part>, Int?>()

    /** Quali passaggi vuole una forma: tutti, solo quelli che riempiono o solo quelli che tracciano il contorno. */
    enum class Part { ALL, INSIDE, EDGE }

    /** La classe di una forma della sorgente [source] con le proprietà [tags], o null se questo stile non la disegna. */
    fun classOf(source: String, tags: Map<String, Any> = emptyMap(), part: Part = Part.ALL): Int? = known.getOrPut(Triple(source, tags, part)) {
        val drawn = layers.indices.mapNotNull { i -> draw(i, layers[i], source, tags) }.filter { part == Part.ALL || (it.pass.kind == Kind.LINE) == (part == Part.EDGE) }
        if (drawn.isEmpty()) null else classes.getOrPut(drawn) { classes.size }
    }

    val classCount: Int get() = classes.size

    /** La bandierina d'arrivo: sul telefono la disegna l'app sopra la mappa, sul display è un'icona come le altre. */
    fun flagClass(): Int = classes.getOrPut(listOf(Drawn(layers.size, 0.0, Pass(0, Kind.ICON, 0, 1.0, size = 1.0, icon = "bandierina")))) { classes.size }

    /** Tutti i passaggi, dal fondo in su. */
    fun passes(): List<Pass> = (0..layers.size).flatMap { i ->
        val l = layers.getOrNull(i)
        if (l?.id == MapStyle.VEIL_LAYER) {
            if (focus) listOf(Pass(0, Kind.VEIL, MapStyle.VEIL_COLOR, MapStyle.veil(s).toDouble())) else emptyList()
        } else classes.entries.flatMap { (drawn, cls) -> drawn.filter { it.layer == i }.map { it.order to it.pass.copy(cls = cls) } }.sortedBy { it.first }.map { it.second }
    }

    private fun draw(index: Int, l: Layer, source: String, tags: Map<String, Any>): Drawn? {
        if (l.source != source || l.filter != null && StyleRule.value(l.filter, tags, 0.0) != true) return null
        fun at(o: JSONObject, key: String, z: Double, default: Double) = if (o.has(key)) (StyleRule.value(o.get(key), tags, z) as Number).toDouble() else default
        fun tint(key: String) = color(StyleRule.value(l.paint.get(key), tags, MAX))
        val dim = l.id.startsWith(MapStyle.DIM_ISLANDS)
        if (dim && !focus) return null
        val pass = when (l.type) {
            "fill" -> Pass(0, Kind.FILL, tint("fill-color"), if (dim) 1.0 else at(l.paint, "fill-opacity", MAX, 1.0), minZoom = l.minZoom,
                yields = l.source == MapStyle.ARROW_SOURCE)
            "line" -> Pass(0, Kind.LINE, tint("line-color"), if (dim) 1.0 else at(l.paint, "line-opacity", MAX, 1.0), ZOOMS.map { at(l.paint, "line-width", it, 1.0) },
                l.layout.optString("line-cap") == "round", Join.valueOf(l.layout.optString("line-join", "miter").uppercase()), l.minZoom, ahead = l.source == MapStyle.ROUTE_SOURCE)
            "symbol" -> if (l.layout.has("text-field")) Pass(0, Kind.TEXT, tint("text-color"), if (focus) MapStyle.FOCUS_TEXT.toDouble() else 1.0, minZoom = l.minZoom,
                size = at(l.layout, "text-size", MAX, 16.0), halo = if (l.paint.has("text-halo-color")) tint("text-halo-color") else 0, haloWidth = at(l.paint, "text-halo-width", MAX, 0.0))
            else {
                val icon = l.layout.getString("icon-image")
                if (icon == MapStyle.ICON_EMPTY) return null
                Pass(0, Kind.ICON, 0, if (focus && icon != MapStyle.ICON_LIGHT) MapStyle.FOCUS_ICONS.toDouble() else 1.0, minZoom = l.minZoom, icon = icon, size = at(l.layout, "icon-size", MAX, 1.0))
            }
            else -> return null
        }
        if (pass.opacity <= 0) return null
        val order = at(l.layout, "line-sort-key", MAX, at(l.layout, "fill-sort-key", MAX, 0.0))
        return Drawn(index, order, pass)
    }

    companion object {
        val ZOOMS = listOf(12.0, 13.0, 14.0, 15.0, 16.0, 17.0, 18.0)
        private const val MAX = 18.0
        private fun color(v: Any?): Int = (0xFF000000L or (v as String).removePrefix("#").toLong(16)).toInt()
    }
}

/** Calcola le espressioni dello stile di MapLibre: solo quelle che usa [MapStyle]. Una che non conosce è un errore, non un colore sbagliato. */
object StyleRule {
    /** Il valore di [e] per una forma con le proprietà [tags], allo zoom [zoom]: numero, testo, vero o falso, o null se manca. */
    fun value(e: Any?, tags: Map<String, Any>, zoom: Double): Any? {
        if (e !is JSONArray) return if (e == JSONObject.NULL) null else e
        fun v(i: Int) = value(e.get(i), tags, zoom)
        fun n(i: Int) = (v(i) as Number).toDouble()
        val rest = 1 until e.length()
        return when (val op = e.getString(0)) {
            "literal" -> e.get(1)
            "get" -> tags[e.getString(1)]
            "has" -> e.getString(1) in tags
            "zoom" -> zoom
            "==" -> same(v(1), v(2))
            "!=" -> !same(v(1), v(2))
            "<" -> n(1) < n(2)
            ">=" -> n(1) >= n(2)
            "!" -> v(1) != true
            "all" -> rest.all { v(it) == true }
            "any" -> rest.any { v(it) == true }
            "in" -> { val what = v(1); val where = v(2) as JSONArray; (0 until where.length()).any { same(where.get(it), what) } }
            "coalesce" -> rest.firstNotNullOfOrNull { v(it) }
            "+" -> rest.sumOf { n(it) }
            "*" -> rest.fold(1.0) { a, i -> a * n(i) }
            "case" -> { val yes = (1 until e.length() - 1 step 2).firstOrNull { v(it) == true }; if (yes != null) v(yes + 1) else v(e.length() - 1) }
            "match" -> {
                val what = v(1)
                val hit = (2 until e.length() - 1 step 2).firstOrNull { i -> e.get(i).let { l -> if (l is JSONArray) (0 until l.length()).any { same(l.get(it), what) } else same(l, what) } }
                if (hit != null) v(hit + 1) else v(e.length() - 1)
            }
            "interpolate" -> {
                require(e.getJSONArray(1).getString(0) == "linear")
                val x = n(2)
                val stops = (3 until e.length() step 2).toList()
                val after = stops.firstOrNull { (e.get(it) as Number).toDouble() >= x } ?: return v(e.length() - 1)
                if (after == stops[0]) return v(after + 1)
                val from = (e.get(after - 2) as Number).toDouble()
                mix(v(after - 1), v(after + 1), (x - from) / ((e.get(after) as Number).toDouble() - from))
            }
            else -> throw IllegalArgumentException("espressione dello stile sconosciuta: $op")
        }
    }

    private fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    private fun mix(a: Any?, b: Any?, f: Double): Any = if (a is Number && b is Number) a.toDouble() + (b.toDouble() - a.toDouble()) * f
        else MapStyle.hex(MapStyle.blend((a as String).drop(1).toInt(16), (b as String).drop(1).toInt(16), f.toFloat()))
}
