package it.minimapnav

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh
import org.locationtech.jts.geom.Coordinate

// Lettura delle mappe vettoriali (Mapbox Vector Tile 2), quel poco che serve a RoadTile e a LandTile.

/** Un livello del riquadro: si legge il nome, e gli elementi solo se servono. */
internal class TileLayer(private val source: TileReader, private val x: Int, private val y: Int) {
    var name = ""
    private var extent = 4096
    private val keys = ArrayList<String>()
    private val values = ArrayList<Any>()
    private val features = ArrayList<TileReader>()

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

    private fun value(r: TileReader): Any {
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
    fun each(type: Int, use: (tags: Map<String, Any>, lines: () -> List<List<LL>>) -> Unit) = features(type) { tags, g -> use(tags) { lines(g, ::point) } }

    /** Come [each], ma con i punti nella griglia del riquadro: da 0 a [GRID] partendo dall'angolo in alto a sinistra. */
    fun eachOnGrid(type: Int, use: (tags: Map<String, Any>, lines: () -> List<List<Coordinate>>) -> Unit) = features(type) { tags, g ->
        val k = GRID / extent.toDouble()
        use(tags) { lines(g) { px, py -> Coordinate(px * k, py * k) } }
    }

    private fun features(type: Int, use: (tags: Map<String, Any>, geometry: TileReader) -> Unit) {
        for (f in features) {
            val tags = HashMap<String, Any>()
            var kind = 0
            var geometry: TileReader? = null
            while (f.next()) when (f.field) {
                2 -> f.message().let { t -> while (t.more()) { val k = keys[t.varint().toInt()]; tags[k] = values[t.varint().toInt()] } }
                3 -> kind = f.varint().toInt()
                4 -> geometry = f.message()
                else -> f.skip()
            }
            val g = geometry ?: continue
            if (kind == type) use(tags, g)
        }
    }

    private fun <P> lines(g: TileReader, point: (Int, Int) -> P): List<List<P>> {
        val out = ArrayList<List<P>>()
        var line = ArrayList<P>()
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

    companion object {
        const val POINT = 1
        const val LINE = 2
        const val AREA = 3
        const val GRID = 4096
    }
}

/** Lettore del formato Protocol Buffers, quel poco che serve qui. */
internal class TileReader(private val b: ByteArray, private var at: Int, private val end: Int) {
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

    fun message(): TileReader {
        val n = varint().toInt()
        require(n >= 0 && at + n <= end) { "riquadro interrotto" }
        at += n
        return TileReader(b, at - n, at)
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
