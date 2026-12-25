package it.minimapnav

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * La mappa attorno all'auto divisa in pezzi, da mandare al display. Ogni pezzo ha per nome l'impronta del suo contenuto, quindi quelli che il display
 * ha già non si rimandano. [pieces] sono nell'ordine in cui servono.
 */
class DisplayScene(val zoom: Double, val route: Int, val style: Long, private val centre: LL, val radiusM: Double, val pieces: List<Piece>) {
    /** [awayM]: quanto dista dal centro il suo punto più vicino. */
    class Piece(val hash: Long, val content: ByteArray, val layer: DisplayMap.Layer, val awayM: Double, val needed: Boolean) {
        val message: ByteArray by lazy { DisplayMessages.piece(hash, content) }
        /** Quanto pesa da mandare, pacchetti compresi. */
        val packedSize get() = message.size + message.size / 200 + 10
    }

    private val byName = pieces.associateBy { it.hash }
    fun piece(hash: Long) = byName[hash]

    fun with(pieces: List<Piece>, radiusM: Double) = DisplayScene(zoom, route, style, centre, radiusM, pieces)

    fun message(number: Int) = DisplayMessages.scene(number, zoom, route, style, DisplayPoint.of(centre), radiusM, pieces.map { it.hash to it.needed })

    /** true se chi è in [p] sta per uscire da dove la mappa è completa. */
    fun leaving(p: LL) = Geo.distance(p, centre) > radiusM * 0.85
}

/** Un'icona o un nome sulla mappa. [first]: nome e icona con il numero più basso tengono il posto prima. */
class DisplaySign(val cls: Int, val at: LL, val first: Int, val symbol: Int = 0, val text: String = "")

/**
 * La linea del viaggio da [fromM] a [toM] metri. [offsetM]: quanto aggiungere ai metri della linea per avere quelli del viaggio. [cls] dice la classe di un
 * tratto dalla grandezza della strada sotto.
 */
class DisplayRoute(val line: TripLine, val fromM: Double, val toM: Double, val offsetM: Double, val cls: (Double) -> Int?)

/** Divide la mappa in pezzi. Tiene a mente quanto erano grandi, perché cambiarli vuol dire rimandare tutto. */
class DisplayCutter {
    /** Il lato di un pezzo in unità della mappa: 2^15 sono circa 107 metri, 2^16 il doppio. */
    private var bits = 15

    /**
     * [radiusM] è quello per cui [map] è completa attorno a [centre], [seenM] quello che si vede davvero: lì dentro le strade sono indispensabili.
     * [longest]: il pezzo più lungo che il display accetta. [style] si chiede alla fine, quando le classi ci sono tutte.
     */
    fun cut(map: DisplayMap, style: () -> Long, zoom: Double, route: Int, centre: LL, radiusM: Double, seenM: Double, line: DisplayRoute? = null, signs: List<DisplaySign> = emptyList(),
            longest: Int = LONGEST): DisplayScene {
        val fit = BITS.first { (_, most) -> radiusM <= most }.first
        // Si torna ai pezzi piccoli solo quando si è rimpicciolita per davvero.
        bits = if (fit > bits || BITS.first { (_, most) -> radiusM * 1.25 <= most }.first < bits) fit else bits
        val here = DisplayPoint.of(centre)
        val perMeter = DisplayPoint.unitsPerMeter(centre.lat)
        val side = 1L shl bits
        val margin = MARGIN_M * perMeter
        val far = radiusM * perMeter
        val cells = HashMap<Triple<DisplayMap.Layer, Long, Long>, ArrayList<Pair<DisplayShape, Int>>>()

        fun away(i: Long, j: Long): Double {
            val dx = max(max(i * side - here.x, here.x - (i + 1) * side), 0)
            val dy = max(max(j * side - here.y, here.y - (j + 1) * side), 0)
            return hypot(dx.toDouble(), dy.toDouble())
        }
        fun put(layer: DisplayMap.Layer, i: Long, j: Long, step: Int, s: DisplayShape) { cells.getOrPut(Triple(layer, i, j)) { ArrayList() }.add(s to step) }

        for (s in map.shapes) {
            val step = STEPS.getValue(s.layer)
            val rings = s.rings.map { r -> Ring(LongArray(r.size * 2).also { a -> r.forEachIndexed { i, p -> DisplayPoint.of(p).let { a[2 * i] = it.x; a[2 * i + 1] = it.y } } }) }
            if (s.layer in WHOLE) {
                // Una casa sta tutta in un pezzo solo: è piccola, e tagliarla costerebbe più che lasciarla intera.
                val i = rings[0].a[0] shr bits
                val j = rings[0].a[1] shr bits
                if (away(i, j) <= far) put(s.layer, i, j, step, DisplayShape.Area(s.cls, rings.map { it.points() }))
                continue
            }
            val x0 = floor((rings.minOf { it.west } - margin) / side).toLong()
            val x1 = floor((rings.maxOf { it.east } + margin) / side).toLong()
            val y0 = floor((rings.minOf { it.north } - margin) / side).toLong()
            val y1 = floor((rings.maxOf { it.south } + margin) / side).toLong()
            for (i in x0..x1) for (j in y0..y1) {
                if (away(i, j) > far) continue
                val box = Box(i * side - margin, j * side - margin, (i + 1) * side + margin, (j + 1) * side + margin)
                if (s.area) rings.mapNotNull { box.area(it) }.let { if (it.isNotEmpty()) put(s.layer, i, j, step, DisplayShape.Area(s.cls, it)) }
                else for (l in rings) box.lines(l) { put(s.layer, i, j, step, DisplayShape.Line(s.cls, it)) }
            }
        }
        for (s in signs) {
            val p = DisplayPoint.of(s.at)
            val i = p.x shr bits
            val j = p.y shr bits
            if (away(i, j) <= far) put(DisplayMap.Layer.SIGNS, i, j, 0,
                if (s.text.isEmpty()) DisplayShape.Icon(s.cls, p, s.symbol, s.first) else DisplayShape.Label(s.cls, p, s.first, s.text))
        }

        val pieces = ArrayList<DisplayScene.Piece>()
        line?.let { l -> stretches(l).mapNotNullTo(pieces) { shapes -> shapes.firstOrNull()?.let { (s, _) -> make(corner((s as DisplayShape.Measured).points[0]), shapes, DisplayMap.Layer.ROUTE, 0.0, true) } } }
        for ((k, shapes) in cells) {
            val (layer, i, j) = k
            val m = away(i, j) / perMeter
            fun add(l: List<Pair<DisplayShape, Int>>) {
                val p = make(DisplayPoint(i * side, j * side), l, layer, m, layer.needed && m <= seenM)
                if (p.content.size <= longest || l.size < 2) pieces.add(p) else { add(l.subList(0, l.size / 2)); add(l.subList(l.size / 2, l.size)) }
            }
            add(shapes)
        }
        // Una forma sola più lunga di quello che il display accetta non si può mandare: non ce ne sono, ma se ci fosse non deve bloccare le altre.
        val good = pieces.filter { it.content.size <= longest }.distinctBy { it.hash }.sortedWith(compareBy({ !it.needed }, { it.layer }, { it.awayM }))
        return DisplayScene(zoom, route, style(), centre, radiusM, good.take(MOST_PIECES))
    }

    private fun make(origin: DisplayPoint, shapes: List<Pair<DisplayShape, Int>>, layer: DisplayMap.Layer, awayM: Double, needed: Boolean): DisplayScene.Piece {
        val content = DisplayMessages.pieceContent(origin, shapes)
        return DisplayScene.Piece(DisplayBytes.fnv64(content), content, layer, awayM, needed)
    }

    /** Il viaggio a tratti di lunghezza fissa, contati dall'inizio: mentre l'auto va avanti restano gli stessi. */
    private fun stretches(r: DisplayRoute): List<List<Pair<DisplayShape, Int>>> {
        val first = floor((r.fromM + r.offsetM) / STRETCH_M).toInt()
        val last = floor((min(r.toM, r.line.length - 0.1) + r.offsetM) / STRETCH_M).toInt()
        return (first..last).map { k ->
            // Un metro in più, così tra un tratto e l'altro non resta una fessura.
            val from = max(0.0, k * STRETCH_M - r.offsetM)
            var m = from + r.offsetM
            r.line.glow(from, min(r.line.length, (k + 1) * STRETCH_M - r.offsetM + 1)).mapNotNull { p ->
                val along = ArrayList<Double>()
                for ((i, q) in p.points.withIndex()) { if (i > 0) m += Geo.distance(p.points[i - 1], q); along.add(m) }
                r.cls(p.size)?.let { DisplayShape.Measured(it, p.points.map(DisplayPoint::of), along) to ROAD_STEP }
            }
        }
    }

    /** Un punto tondo lì vicino: con l'origine fissa le differenze si arrotondano sempre nello stesso modo. */
    private fun corner(p: DisplayPoint) = DisplayPoint(p.x shr 12 shl 12, p.y shr 12 shl 12)

    private class Ring(val a: LongArray) {
        val size = a.size / 2
        var west = Double.MAX_VALUE
        var east = -Double.MAX_VALUE
        var north = Double.MAX_VALUE
        var south = -Double.MAX_VALUE
        init {
            for (i in 0 until size) {
                west = min(west, a[2 * i].toDouble())
                east = max(east, a[2 * i].toDouble())
                north = min(north, a[2 * i + 1].toDouble())
                south = max(south, a[2 * i + 1].toDouble())
            }
        }
        fun points() = List(size) { DisplayPoint(a[2 * it], a[2 * it + 1]) }
    }

    /** Un riquadro con cui tagliare. */
    private class Box(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
        private fun holds(r: Ring) = r.west >= x0 && r.east <= x1 && r.north >= y0 && r.south <= y1
        private fun misses(r: Ring) = r.east < x0 || r.west > x1 || r.south < y0 || r.north > y1

        /** I tratti di una linea che stanno nel riquadro. */
        fun lines(r: Ring, use: (List<DisplayPoint>) -> Unit) {
            if (misses(r) || r.size < 2) return
            if (holds(r)) return use(r.points())
            var now = ArrayList<DisplayPoint>()
            for (i in 0 until r.size - 1) {
                val ax = r.a[2 * i].toDouble()
                val ay = r.a[2 * i + 1].toDouble()
                val dx = r.a[2 * i + 2] - ax
                val dy = r.a[2 * i + 3] - ay
                var from = 0.0
                var to = 1.0
                fun side(p: Double, q: Double) {
                    if (p < 0) from = max(from, q / p) else if (p > 0) to = min(to, q / p) else if (q < 0) to = -1.0
                }
                side(-dx, ax - x0)
                side(dx, x1 - ax)
                side(-dy, ay - y0)
                side(dy, y1 - ay)
                if (from > to) continue
                if (now.isEmpty()) now.add(DisplayPoint((ax + dx * from).toLong(), (ay + dy * from).toLong()))
                now.add(DisplayPoint((ax + dx * to).toLong(), (ay + dy * to).toLong()))
                if (to < 1) {
                    use(now)
                    now = ArrayList()
                }
            }
            if (now.size > 1) use(now)
        }

        /** La parte di un contorno che sta nel riquadro, un lato alla volta. */
        fun area(r: Ring): List<DisplayPoint>? {
            if (misses(r)) return null
            if (holds(r)) return r.points()
            var p = r.points()
            for (edge in 0..3) {
                fun inside(q: DisplayPoint) = when (edge) { 0 -> q.x >= x0; 1 -> q.x <= x1; 2 -> q.y >= y0; else -> q.y <= y1 }
                fun cut(a: DisplayPoint, b: DisplayPoint): DisplayPoint = if (edge < 2) {
                    val x = if (edge == 0) x0 else x1
                    DisplayPoint(x.toLong(), (a.y + (b.y - a.y) * (x - a.x) / (b.x - a.x)).toLong())
                } else {
                    val y = if (edge == 2) y0 else y1
                    DisplayPoint((a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y)).toLong(), y.toLong())
                }
                val out = ArrayList<DisplayPoint>(p.size + 4)
                for ((i, b) in p.withIndex()) {
                    val a = p[if (i == 0) p.size - 1 else i - 1]
                    if (inside(b) != inside(a)) out.add(cut(a, b))
                    if (inside(b)) out.add(b)
                }
                if (out.size < 3) return null
                p = out
            }
            return p
        }
    }

    companion object {
        /** Quanto può essere lungo un pezzo aperto: la sua lunghezza si scrive in due byte e il display lo tiene in memoria intero. */
        const val LONGEST = 30_000
        /** L'elenco deve stare in un messaggio solo. */
        private const val MOST_PIECES = 850
        /** Ogni pezzo va un po' oltre il suo bordo: tagliando una strada storta, tra due pezzi non deve restare una fessura. */
        private const val MARGIN_M = 12.0
        private const val STRETCH_M = 400.0
        private const val ROAD_STEP = 4
        /** Lato dei pezzi secondo quanta mappa c'è attorno. */
        private val BITS = listOf(15 to 450.0, 16 to 1100.0, 17 to Double.MAX_VALUE)
        private val WHOLE = setOf(DisplayMap.Layer.BUILDINGS, DisplayMap.Layer.SHADOWS)
        /** Precisione, in unità di 2^step: 4 sono circa 10 centimetri. */
        private val STEPS = mapOf(DisplayMap.Layer.ROUTE to 4, DisplayMap.Layer.ROADS to 4, DisplayMap.Layer.LANES to 4, DisplayMap.Layer.SIGNS to 0, DisplayMap.Layer.GREEN to 6,
            DisplayMap.Layer.BUILDINGS to 5, DisplayMap.Layer.SHADOWS to 5)
    }
}
