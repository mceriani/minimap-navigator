package it.minimapnav

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/** Una strada come si disegna. [size] è la grandezza (vedi [RoadWidths]); [half]: ha un senso solo, cioè può essere metà di una strada. */
class DrawnRoad(val points: List<LL>, val size: Int, val half: Boolean, val ramp: Boolean, val tunnel: Boolean, val private: Boolean,
                val bridge: Boolean = false,
                /** Corsia di parcheggio o via privata: si vede, ma più sottile e spenta delle strade dove si passa. */
                val quiet: Boolean = false,
                /** A che piano sta: i ponti sopra lo zero, e uno sopra l'altro. */
                val layer: Int = 0,
                /** Una via dove non può entrare chiunque: privata, o chiusa alle auto. */
                val closed: Boolean = false,
                /** Una rampa che si disegna più stretta, se no sarebbe tutt'uno con la strada accanto (vedi [Ramps]). */
                val slim: Boolean = false) {
    fun along(points: List<LL>, quiet: Boolean = this.quiet, size: Int = this.size) = DrawnRoad(points, size, half, ramp, tunnel, private, bridge, quiet, layer, closed, slim)
    /** La stessa strada, a senso unico. */
    fun oneWay() = DrawnRoad(points, size, true, ramp, tunnel, private, bridge, quiet, layer, closed, slim)
    /** La stessa strada, fuori dalla galleria. */
    fun open() = DrawnRoad(points, size, half, ramp, false, private, bridge, quiet, layer, closed, slim)
    /** Lo stesso pezzo, sul ponte. */
    fun raised(layer: Int) = DrawnRoad(points, size, half, ramp, tunnel, private, true, quiet, layer, closed, slim)
    /** La stessa rampa, più stretta. */
    fun slim() = DrawnRoad(points, size, half, ramp, tunnel, private, bridge, quiet, layer, closed, true)
    /** La stessa strada, larga e aperta come una via. */
    fun street() = DrawnRoad(points, RoadWidths.STREET, half, ramp, tunnel, private = false, bridge = bridge, quiet = false, layer = layer)
    /** Uguale per due pezzi che possono essere la stessa strada. */
    val kind: List<Any> get() = listOf(size, half, ramp, tunnel, private, bridge, quiet, layer, closed, slim)
}

/** Un prato o un bosco: i suoi contorni, buchi compresi. [park]: un parco di città, non una riserva o un parco naturale, che comprendono strade vere. */
class Green(private val rings: List<List<LL>>, val park: Boolean = false) {
    private val south = rings.minOf { r -> r.minOf { it.lat } }
    private val north = rings.maxOf { r -> r.maxOf { it.lat } }

    operator fun contains(p: LL): Boolean {
        if (p.lat < south || p.lat > north) return false
        var odd = false
        for (r in rings) for (i in r.indices) {
            val a = r[i]
            val b = r[(i + 1) % r.size]
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) odd = !odd
        }
        return odd
    }
}

/** Un palazzo: il suo contorno, poi quelli dei cortili, e quanto è alto. [whole]: c'è tutto, non lo taglia il margine del suo riquadro. */
class Building(val rings: List<List<LL>>, val heightM: Double, val whole: Boolean = true) {
    /**
     * L'ombra, dei soli contorni [near]: la striscia tra ogni muro in ombra e lo stesso muro spostato di [east] e [north] gradi. Così
     * segue tutto il profilo e agli angoli resta attaccata, mentre la sagoma intera spostata sembrerebbe una tettoia sospesa.
     */
    fun shadow(east: Double, north: Double, kx: Double, near: (LL) -> Boolean = { true }): List<List<LL>> {
        val out = ArrayList<List<LL>>()
        for (ring in rings) {
            val r = if (ring.size > 1 && ring.first() == ring.last()) ring.dropLast(1) else ring
            if (r.size < 3 || !near(r[0])) continue
            // Nel formato delle mappe i contorni girano in senso orario e i cortili al contrario: il fuori è sempre a sinistra.
            val dark = r.indices.map { i ->
                val a = r[i]
                val b = r[(i + 1) % r.size]
                (b.lon - a.lon) * kx * north - (b.lat - a.lat) * east * kx > 0
            }
            val first = dark.indices.firstOrNull { dark[it] && !dark[(it + r.size - 1) % r.size] } ?: continue
            var i = 0
            while (i < r.size) {
                if (!dark[(first + i) % r.size]) { i++; continue }
                val wall = arrayListOf(r[(first + i) % r.size])
                while (i < r.size && dark[(first + i) % r.size]) wall.add(r[(first + ++i) % r.size])
                out.add(wall + wall.asReversed().map { LL(it.lat + north, it.lon + east) })
            }
        }
        return out
    }
}

/**
 * Quello che l'app legge per conto suo in un riquadro di zoom 14. Per percorso, indicazioni e frecce: strade, nomi delle vie e parcheggi.
 * Per disegnare: tutte le strade con la loro grandezza ([drawn]), quelle di campagna ([tracks]), i distributori e i prati.
 */
class RoadTile(val roads: List<Road>, val names: List<NamedLine>, val parkings: List<Parking>, val drawn: List<DrawnRoad> = emptyList(),
               val fuels: List<LL> = emptyList(), val greens: List<Green> = emptyList(),
               /** Il riquadro senza il margine, che ripete quello che c'è nei riquadri accanto. */
               val square: Square? = null,
               /** Le strade tra i campi e nei boschi: larghe come una stradina se sono asfaltate, se no [RoadWidths.TRACK]. Come si disegnano lo decide [Lanes]. */
               val tracks: List<DrawnRoad> = emptyList(), readBuildings: () -> List<Building> = { emptyList() }) {
    class Square(x: Int, y: Int) {
        val west = x * 360.0 / Geo.TILES - 180
        val east = (x + 1) * 360.0 / Geo.TILES - 180
        val north = edge(y)
        val south = edge(y + 1)
        operator fun contains(p: LL) = p.lon > west && p.lon < east && p.lat > south && p.lat < north
        private fun edge(y: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / Geo.TILES))))
    }

    /** Sono tanti e servono solo con "Palazzi": si leggono la prima volta che qualcuno li chiede. */
    val buildings: List<Building> by lazy(readBuildings)

    companion object {
        val EMPTY = RoadTile(emptyList(), emptyList(), emptyList())
        private const val POINT = 1
        private const val LINE = 2
        private const val AREA = 3

        /** Legge il riquadro [x], [y] dal formato delle mappe vettoriali (Mapbox Vector Tile 2), anche compresso. */
        fun read(data: ByteArray, x: Int, y: Int): RoadTile {
            val bytes = unzip(data)
            val roads = ArrayList<Road>()
            val names = ArrayList<NamedLine>()
            val parkings = ArrayList<Parking>()
            val drawn = ArrayList<DrawnRoad>()
            val fuels = ArrayList<LL>()
            val greens = ArrayList<Green>()
            val tracks = ArrayList<DrawnRoad>()
            val tile = Reader(bytes, 0, bytes.size)
            while (tile.next()) {
                if (tile.field != 3) { tile.skip(); continue }
                val layer = Layer(tile.message(), x, y)
                when (layer.name) {
                    "transportation" -> layer.each(LINE) { tags, lines ->
                        val cls = tags["class"] as? String ?: return@each
                        if (cls == MapStyle.TRACK) {
                            val size = if (tags["surface"] == "paved") RoadWidths.SERVICE else RoadWidths.TRACK
                            for (l in lines()) if (l.size >= 2) tracks.add(DrawnRoad(l, size, half = false, ramp = false, tunnel = tags["brunnel"] == "tunnel", private = MapStyle.isPrivate(tags),
                                bridge = tags["brunnel"] == "bridge", quiet = MapStyle.isPrivate(tags), layer = (tags["layer"] as? Number)?.toInt() ?: 0))
                            return@each
                        }
                        // Una via chiusa c'è sempre: chi ci abita la cerca. Quanto è larga lo decide [Lanes], che sa se ha un nome.
                        val closed = MapStyle.isClosedStreet(cls, tags)
                        val size = MapStyle.sizeOf(cls) ?: return@each
                        val oneway = (tags["oneway"] as? Number)?.toInt() ?: 0
                        val ramp = (tags["ramp"] as? Number)?.toInt() == 1
                        for (l in lines()) if (l.size >= 2) {
                            if (cls in MapStyle.DEMO_ROADS) roads.add(Road(l, oneway, cls))
                            drawn.add(DrawnRoad(l, size, oneway != 0, ramp, tags["brunnel"] == "tunnel", !closed && MapStyle.isPrivate(tags), tags["brunnel"] == "bridge",
                                quiet = closed || size == RoadWidths.SERVICE && MapStyle.isPrivate(tags), layer = (tags["layer"] as? Number)?.toInt() ?: 0, closed = closed || tags["access"] == "no" && size == RoadWidths.SERVICE && tags["service"] !in MapStyle.PARKING_LANES))
                        }
                    }
                    "transportation_name" -> layer.each(LINE) { tags, lines ->
                        val name = streetName(tags) ?: return@each
                        for (l in lines()) names.add(NamedLine(name, l))
                    }
                    "poi" -> layer.each(POINT) { tags, points ->
                        when (tags["class"]) {
                            "parking" -> {
                                val rank = (tags["rank"] as? Number)?.toInt() ?: 999
                                for (p in points()) parkings.add(Parking(p[0], rank))
                            }
                            // Tra i distributori ci sono anche le colonnine elettriche, che sono di più dei benzinai.
                            "fuel" -> if (tags["subclass"] != "charging_station") for (p in points()) fuels.add(p[0])
                        }
                    }
                    "landcover" -> layer.each(AREA) { tags, rings ->
                        if (tags["class"] in MapStyle.GRASS) greens.add(Green(rings(), park = tags["subclass"] == "park"))
                    }
                }
            }
            return RoadTile(roads, names, parkings, drawn, fuels, greens, Square(x, y), tracks) { buildings(data, x, y) }
        }

        private fun buildings(data: ByteArray, x: Int, y: Int): List<Building> {
            val bytes = unzip(data)
            val out = ArrayList<Building>()
            val square = Square(x, y)
            val west = square.west
            val east = square.east
            val north = square.north
            val south = square.south
            val tile = Reader(bytes, 0, bytes.size)
            while (tile.next()) {
                if (tile.field != 3) { tile.skip(); continue }
                val layer = Layer(tile.message(), x, y)
                if (layer.name == "building") layer.each(AREA) { tags, rings ->
                    val height = (tags["render_height"] as? Number)?.toDouble() ?: MapStyle.UNKNOWN_HEIGHT.toDouble()
                    // Le case alte uguali sono un elemento solo: ogni contorno in senso orario ne comincia una, quelli al contrario sono i suoi cortili.
                    val house = ArrayList<List<LL>>()
                    fun close() {
                        if (house.isNotEmpty()) out.add(Building(house.toList(), height))
                        house.clear()
                    }
                    for (r in rings()) if (r.size > 2) {
                        if (r.indices.sumOf { i -> r[(i + 1) % r.size].let { b -> (r[i].lon - west) * (b.lat - south) - (b.lon - west) * (r[i].lat - south) } } < 0) close()
                        house.add(r)
                    }
                    close()
                }
            }
            // Ogni riquadro va un po' oltre il suo bordo, sempre della stessa misura, e lì le case sono tagliate: sono quelle che arrivano più in là di tutte.
            val points = out.flatMap { it.rings[0] }
            if (points.isEmpty()) return out
            val w = points.minOf { it.lon }.let { if (it < west) it else -999.0 }
            val e = points.maxOf { it.lon }.let { if (it > east) it else 999.0 }
            val s = points.minOf { it.lat }.let { if (it < south) it else -999.0 }
            val n = points.maxOf { it.lat }.let { if (it > north) it else 999.0 }
            return out.map { b -> if (b.rings[0].all { it.lon > w && it.lon < e && it.lat > s && it.lat < n }) b else Building(b.rings, b.heightM, whole = false) }
        }

        /** [data] senza la compressione gzip, se ce l'ha. */
        fun unzip(data: ByteArray): ByteArray =
            if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
            else data

        /** Nome di una via o, se non ne ha uno, la sua sigla ("SS33"). */
        private fun streetName(tags: Map<String, Any>): String? =
            listOf("name", "ref").firstNotNullOfOrNull { k -> (tags[k] as? String)?.takeIf { it.isNotBlank() } }
    }

    /** Un livello del riquadro: si legge il nome, e gli elementi solo se servono. */
    private class Layer(private val source: Reader, private val x: Int, private val y: Int) {
        var name = ""
        private var extent = 4096
        private val keys = ArrayList<String>()
        private val values = ArrayList<Any>()
        private val features = ArrayList<Reader>()

        init {
            while (source.next()) when (source.field) {
                1 -> name = source.text()
                2 -> features.add(source.message())
                3 -> keys.add(source.text())
                4 -> values.add(value(source.message()))
                5 -> extent = source.varint().toInt()
                else -> source.skip()
            }
        }

        private fun value(r: Reader): Any {
            var v: Any = ""
            while (r.next()) when (r.field) {
                1 -> v = r.text()
                4, 5, 7 -> v = r.varint()
                6 -> v = r.zigzag()
                else -> r.skip()
            }
            return v
        }

        /** Per ogni elemento di tipo [type]: le sue proprietà e, solo se richieste, le sue linee (o i punti, uno per linea). */
        fun each(type: Int, use: (tags: Map<String, Any>, lines: () -> List<List<LL>>) -> Unit) {
            for (f in features) {
                val tags = HashMap<String, Any>()
                var kind = 0
                var geometry: Reader? = null
                while (f.next()) when (f.field) {
                    2 -> f.message().let { t -> while (t.more()) { val k = keys[t.varint().toInt()]; tags[k] = values[t.varint().toInt()] } }
                    3 -> kind = f.varint().toInt()
                    4 -> geometry = f.message()
                    else -> f.skip()
                }
                val g = geometry ?: continue
                if (kind == type) use(tags) { lines(g) }
            }
        }

        private fun lines(g: Reader): List<List<LL>> {
            val out = ArrayList<List<LL>>()
            var line = ArrayList<LL>()
            var px = 0
            var py = 0
            while (g.more()) {
                val command = g.varint().toInt()
                if (command and 7 == 7) continue
                repeat(command shr 3) {
                    px += g.zigzag().toInt()
                    py += g.zigzag().toInt()
                    if (command and 7 == 1) { line = ArrayList(); out.add(line) }
                    line.add(point(px, py))
                }
            }
            return out
        }

        /** Lo stesso punto in due riquadri vicini dà esattamente lo stesso risultato, così le strade si agganciano. */
        private fun point(px: Int, py: Int): LL {
            val east = (x + px / extent.toDouble()) / Geo.TILES
            val south = (y + py / extent.toDouble()) / Geo.TILES
            return LL(Math.toDegrees(atan(sinh(PI * (1 - 2 * south)))), east * 360 - 180)
        }
    }

    /** Lettore del formato Protocol Buffers, quel poco che serve qui. */
    private class Reader(private val b: ByteArray, private var at: Int, private val end: Int) {
        var field = 0
        private var wire = 0

        fun more() = at < end

        fun next(): Boolean {
            if (!more()) return false
            val key = varint().toInt()
            field = key ushr 3
            wire = key and 7
            return true
        }

        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val c = b[at++].toInt()
                v = v or ((c and 0x7f).toLong() shl shift)
                if (c >= 0) return v
                shift += 7
            }
        }

        fun zigzag(): Long = varint().let { (it ushr 1) xor -(it and 1) }

        fun message(): Reader {
            val n = varint().toInt()
            require(n >= 0 && at + n <= end) { "riquadro interrotto" }
            at += n
            return Reader(b, at - n, at)
        }

        fun text(): String = message().let { String(b, it.at, it.end - it.at, Charsets.UTF_8) }

        fun skip() {
            when (wire) {
                0 -> varint()
                1 -> at += 8
                2 -> message()
                5 -> at += 4
                else -> error("riquadro non valido")
            }
        }
    }
}
