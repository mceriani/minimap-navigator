package it.minimapnav

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/**
 * Acqua, verde e parchi di un riquadro di zoom 14, com'è nei dati. Sul telefono li disegna MapLibre, che li legge per conto suo; al display vanno mandati.
 * [RoadTile] legge solo le strade, e tenere anche questi peserebbe a tutti.
 */
object GroundTile {
    fun read(data: ByteArray, x: Int, y: Int): DisplayMap.Companion.Ground {
        if (data.isEmpty()) return DisplayMap.Companion.Ground()
        val water = ArrayList<List<List<LL>>>()
        val rivers = ArrayList<List<LL>>()
        val greens = ArrayList<List<List<LL>>>()
        val parks = ArrayList<List<List<LL>>>()
        val tile = Wire(RoadTile.unzip(data))
        tile.fields { f, v ->
            if (f != LAYERS || v !is Wire) return@fields
            val layer = Layer(v, x, y)
            when (layer.name) {
                "water" -> layer.areas({ true }, water)
                "waterway" -> layer.lines(rivers)
                "landcover" -> layer.areas({ it["class"] in MapStyle.GRASS }, greens)
                "park" -> layer.areas({ true }, parks)
            }
        }
        return DisplayMap.Companion.Ground(water, rivers, greens, parks)
    }

    /** Un messaggio nel formato di Protocol Buffers. */
    private class Wire(private val b: ByteArray, private var at: Int = 0, private val end: Int = b.size) {
        val more get() = at < end
        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                val x = b[at++].toInt()
                v = v or ((x and 127).toLong() shl shift)
                if (x >= 0) return v
                shift += 7
            }
        }
        fun signed(): Int = varint().let { ((it ushr 1) xor -(it and 1)).toInt() }
        fun text() = String(b, at, end - at)
        /** Ogni campo: un numero, o un altro [Wire] se è un contenuto. I numeri con la virgola qui non servono e si saltano. */
        fun fields(use: (Int, Any) -> Unit) {
            while (more) {
                val key = varint().toInt()
                when (key and 7) {
                    0 -> use(key ushr 3, varint())
                    1 -> at += 8
                    2 -> {
                        val n = varint().toInt()
                        use(key ushr 3, Wire(b, at, at + n))
                        at += n
                    }
                    5 -> at += 4
                    else -> throw java.io.IOException("riquadro illeggibile")
                }
            }
        }
    }

    private class Layer(source: Wire, private val x: Int, private val y: Int) {
        var name = ""
        private var extent = 4096.0
        private val keys = ArrayList<String>()
        private val values = ArrayList<String>()
        private val features = ArrayList<Wire>()

        init {
            source.fields { f, v ->
                when {
                    f == 1 && v is Wire -> name = v.text()
                    f == 2 && v is Wire -> features.add(v)
                    f == 3 && v is Wire -> keys.add(v.text())
                    // Servono solo le parole.
                    f == 4 && v is Wire -> values.add("").also { v.fields { g, w -> if (g == 1 && w is Wire) values[values.size - 1] = w.text() } }
                    f == 5 && v is Long -> extent = v.toDouble()
                }
            }
        }

        private fun each(kind: Int, wanted: (Map<String, String>) -> Boolean, use: (List<List<LL>>) -> Unit) {
            for (feature in features) {
                val tags = HashMap<String, String>()
                var type = 0
                var shape: Wire? = null
                feature.fields { f, v ->
                    when {
                        f == 2 && v is Wire -> while (v.more) tags[keys[v.varint().toInt()]] = values[v.varint().toInt()]
                        f == 3 && v is Long -> type = v.toInt()
                        f == 4 && v is Wire -> shape = v
                    }
                }
                val s = shape
                if (type == kind && s != null && wanted(tags)) use(points(s))
            }
        }

        private fun points(s: Wire): List<List<LL>> {
            val out = ArrayList<ArrayList<LL>>()
            var px = 0
            var py = 0
            while (s.more) {
                val command = s.varint().toInt()
                if (command and 7 == CLOSE) continue
                repeat(command ushr 3) {
                    px += s.signed()
                    py += s.signed()
                    if (command and 7 == MOVE) out.add(ArrayList())
                    val north = PI * (1 - 2 * (y + py / extent) / TILES)
                    out.last().add(LL(Math.toDegrees(atan(sinh(north))), (x + px / extent) / TILES * 360 - 180))
                }
            }
            return out
        }

        fun lines(to: MutableList<List<LL>>) = each(LINE, { true }) { to.addAll(it) }

        /** Un elemento può avere più aree: ogni contorno che gira come il primo ne comincia una, gli altri sono buchi. */
        fun areas(wanted: (Map<String, String>) -> Boolean, to: MutableList<List<List<LL>>>) = each(AREA, wanted) { rings ->
            if (rings.any { it.size < 3 }) return@each
            var now = ArrayList<List<LL>>()
            for (r in rings) {
                if (clockwise(r) && now.isNotEmpty()) {
                    to.add(now)
                    now = ArrayList()
                }
                now.add(r)
            }
            if (now.isNotEmpty()) to.add(now)
        }

        private fun clockwise(r: List<LL>): Boolean {
            var a = 0.0
            for (i in r.indices) {
                val p = r[i]
                val q = r[(i + 1) % r.size]
                a += (p.lon - r[0].lon) * (q.lat - r[0].lat) - (q.lon - r[0].lon) * (p.lat - r[0].lat)
            }
            return a < 0
        }
    }

    private const val LAYERS = 3
    private const val LINE = 2
    private const val AREA = 3
    private const val MOVE = 1
    private const val CLOSE = 7
    private const val TILES = 16384
}
