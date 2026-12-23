package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import org.locationtech.jts.algorithm.MinimumDiameter
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.prep.PreparedGeometryFactory
import org.locationtech.jts.geom.util.AffineTransformation
import org.locationtech.jts.index.strtree.STRtree
import org.locationtech.jts.operation.polygonize.Polygonizer
import org.locationtech.jts.simplify.DouglasPeuckerSimplifier

/** Un quadrato della vista inclinata: colonna e riga di zoom 15, cioè un quarto di riquadro. In Italia circa 860 metri di lato. */
data class CellId(val x: Int, val y: Int) {
    /** I riquadri di zoom 14 che servono per disegnarlo: il suo e i tre dalla sua parte. Coprono almeno un altro quadrato tutto attorno. */
    val tiles: List<TileId> get() {
        val tx = x / 2
        val ty = y / 2
        val dx = if (x % 2 == 0) -1 else 1
        val dy = if (y % 2 == 0) -1 else 1
        return listOf(tx to ty, tx + dx to ty, tx to ty + dy, tx + dx to ty + dy)
    }

    companion object { /** Il lato, in punti della griglia. */ const val SIDE = TileLayer.GRID / 2.0 }
}

/** Un piano in metri: l'origine è nel punto [cx], [cy] della griglia di [LandTile], la y va verso nord. */
class FlatPlane private constructor(private val cx: Double, private val cy: Double) {
    private val scale = 40_075_016.686 * cos(atan(sinh(PI * (1 - 2 * cy / WORLD)))) / WORLD
    internal val fromGrid = AffineTransformation(scale, 0.0, -cx * scale, 0.0, -scale, cy * scale)

    /** Quanti metri sono [n] punti della griglia. */
    fun meters(n: Double) = n * scale

    /** Metà del lato di un quadrato ([CellId]). */
    val halfM get() = meters(CellId.SIDE / 2)

    /** Quanti metri è lontano [p] dal quadrato centrato qui, 0 se è dentro. */
    fun outside(p: LL): Double = fromLL(p).let { hypot(max(0.0, abs(it.x) - halfM), max(0.0, abs(it.y) - halfM)) }

    fun toLL(p: Coordinate): LL = toLL(p.x, p.y)
    fun toLL(x: Double, y: Double): LL {
        val east = (x / scale + cx) / WORLD
        val south = (cy - y / scale) / WORLD
        return LL(Math.toDegrees(atan(sinh(PI * (1 - 2 * south)))), east * 360 - 180)
    }
    fun fromLL(p: LL): Coordinate = grid(p).let { Coordinate((it.x - cx) * scale, (cy - it.y) * scale) }

    /** Da questo piano all'[other]. */
    fun to(other: FlatPlane): AffineTransformation {
        val k = other.scale / scale
        return AffineTransformation(k, 0.0, (cx - other.cx) * other.scale, 0.0, k, (other.cy - cy) * other.scale)
    }

    companion object {
        private const val WORLD = Geo.TILES.toDouble() * TileLayer.GRID
        private fun grid(p: LL) = Coordinate((p.lon + 180) / 360 * WORLD, (1 - asinh(tan(Math.toRadians(p.lat))) / PI) / 2 * WORLD)

        fun of(cell: CellId) = FlatPlane((cell.x + .5) * CellId.SIDE, (cell.y + .5) * CellId.SIDE)
        fun around(p: LL) = grid(p).let { FlatPlane(it.x, it.y) }
        fun cellAt(p: LL) = grid(p).let { CellId(floor(it.x / CellId.SIDE).toInt(), floor(it.y / CellId.SIDE).toInt()) }
    }
}

/** Un palazzo già semplificato, con la sua altezza vera. [key] lo riconosce anche se il quadrato si rifà. */
class Tower(val shape: Polygon, val heightM: Double, val key: Pair<Int, Int>)

/** Un ponte: la strada sopra, il piano e il piano con i bordi. Se passa sopra o sotto il percorso lo decide il viaggio. */
class Bridge(val road: List<Coordinate>, val deck: Geometry, val rim: Geometry, val key: Pair<Int, Int>)

/** Una strada del quadrato, larga come si disegna: serve per mettere la linea nella corsia giusta. */
class BlockRoad(val points: List<Coordinate>, val widthM: Double, val cls: String, val link: Boolean, val oneWay: Boolean, val ring: Boolean, val lanes: Int)

/** Il nome di una strada grande che passa dal quadrato. */
class BlockName(val name: String, val points: List<Coordinate>)

/** Il disegno di un quadrato, in metri nel piano [plane]. Lo sfondo è la strada: qui c'è tutto quello che strada non è. */
class Blocks(val cell: CellId, val plane: FlatPlane, val roads: List<BlockRoad>, val blocks: List<Polygon>, val edges: List<LineString>, val greens: List<Polygon>,
             val waters: List<Polygon>, val lanes: List<Polygon>, val towers: List<Tower>, val bridges: List<Bridge>, val names: List<BlockName>)

/**
 * Disegna un pezzo di mappa per la vista inclinata, come nella prova I8 approvata: strade larghe, isolati dagli angoli tondi, volumi semplici.
 *
 * Ogni quadrato si calcola da solo, con un margine attorno. Perché due quadrati vicini combacino, nessuna regola può dipendere da cose più
 * lontane del margine: gli isolati più grandi del margine hanno regole che guardano solo lì attorno.
 */
class BlockMaker private constructor(private val cell: CellId, tiles: List<LandTile>) {
    private val plane = FlatPlane.of(cell)
    private val half = plane.halfM
    private val square = Envelope(-half, half, -half, half)
    private val wide = Envelope(square).apply { expandBy(MARGIN_M) }
    private val area: Geometry = FlatShapes.factory.toGeometry(wide)
    /** Il quadrato e poco più: gli isolati che non arrivano qui non si disegnano. */
    private val near = Envelope(square).apply { expandBy(40.0) }

    /** Una strada nel piano. [ring]: è un pezzo di rotonda. */
    private class Way(val points: List<Coordinate>, val cls: String, val link: Boolean, val oneWay: Boolean, val bridge: Boolean, lanes: Int?, val ring: Boolean) {
        val fast = cls == "motorway" || cls == "trunk"
        /** Le strade grandi, che cambiano larghezza piano piano. */
        val big = !link && !ring && (fast || cls == "primary" || cls == "secondary")
        val from get() = points.first()
        val to get() = points.last()
        val lengthM = FlatShapes.length(points)
        // Strade più larghe del vero, come nel gioco: la linea del percorso deve lasciar vedere la strada da tutti e due i lati.
        val laneCount: Int = lanes?.coerceAtLeast(1) ?: LANES.getValue(cls).let { if (link) 1 else it }.let { if (oneWay) it else max(2, it) }
        val widthM: Double = laneCount.let { n ->
            when {
                ring -> (n * 4.2 + 5).coerceIn(12.0, 15.0)
                link -> max(14.5, n * 4.0 + 7)
                fast -> max(15.0, n * 3.9 + 4)
                else -> max(when (cls) { "primary", "secondary" -> 16.5; "tertiary" -> 15.5; else -> 14.5 }, n * 3.4 + 7)
            }
        }
        /** Dove va, dal primo all'ultimo punto. */
        val dir = Coordinate(to.x - from.x, to.y - from.y).let { val l = hypot(it.x, it.y) + 1e-9; Coordinate(it.x / l, it.y / l) }
        val soft: List<Coordinate> by lazy { if (points.size > 2) FlatShapes.smooth(points, 2.5) else points }
        /** Come [soft] ma senza i punti che non servono: allargarla costa molto meno. */
        val line: LineString by lazy { DouglasPeuckerSimplifier.simplify(FlatShapes.line(soft), .02) as LineString }
    }

    private val ways: List<Way>
    /** Gli anelli delle rotonde. */
    private val rings: List<Polygon>
    /** Quante strade passano da ogni punto. */
    private val degree = HashMap<Coordinate, Int>()
    private val lanes: List<List<Coordinate>>
    private val buildings: List<LandBuilding>
    private val greens: Geometry
    private val waters: Geometry
    private val survey: Survey
    private val names: List<BlockName>

    init {
        fun flat(l: List<Coordinate>) = l.map { plane.fromGrid.transform(it, Coordinate()) }
        fun close(l: List<Coordinate>) = Envelope().also { e -> l.forEach(e::expandToInclude) }.apply { expandBy(12.0) }.intersects(wide)
        fun flat(g: Geometry): Geometry = plane.fromGrid.transform(g)
        val raw = tiles.flatMap { t -> t.roads.map { it to flat(it.points) } }
        val joined = join(raw.filter { close(it.second) })
        rings = findRings(joined)
        ways = joined.flatMap { (r, l) -> splitAtRings(r, l) }
        for (w in ways) for (p in w.points) degree.merge(p, 1, Int::plus)
        lanes = tiles.flatMap { it.lanes }.map(::flat).filter(::close)
        val around = Envelope(wide)
        buildings = tiles.flatMap { it.buildings }.map { LandBuilding(flat(it.shape), it.heightM) }.filter { it.shape.envelopeInternal.intersects(around) }
        names = tiles.flatMap { it.names }.map { BlockName(it.name, flat(it.points)) }.filter { n -> Envelope().also { e -> n.points.forEach(e::expandToInclude) }.intersects(square) }
        val green = tiles.flatMap { it.greens }.map(::flat)
        greens = FlatShapes.grow(FlatShapes.grow(FlatShapes.grow(FlatShapes.union(green.filter { it.envelopeInternal.intersects(wide) }
            .map { FlatShapes.common(it, area) }), 4.0), -7.0), 3.0)
        waters = FlatShapes.union(tiles.flatMap { it.waters }.map(::flat).filter { it.envelopeInternal.intersects(wide) }.map { FlatShapes.common(it, area) })
        survey = Survey(half * 3, raw.map { (r, l) -> Way(l, r.cls, r.link, r.oneWay, r.bridge, r.lanes, false) }.map { it.points to it.widthM / 2 }, green)
    }

    /** Nei riquadri i pezzi di strada finiscono spesso a pochi centimetri dal seguito, o sul fianco di un'altra strada senza un punto in comune. */
    private fun join(raw: List<Pair<LandRoad, List<Coordinate>>>): List<Pair<LandRoad, List<Coordinate>>> {
        val seen = HashMap<Pair<Int, Int>, Coordinate>()
        fun one(p: Coordinate): Coordinate {
            val kx = Math.round(p.x / .6).toInt()
            val ky = Math.round(p.y / .6).toInt()
            for (i in -1..1) for (j in -1..1) seen[kx + i to ky + j]?.let { if (it.distance(p) < JOIN_M) return it }
            seen[kx to ky] = p
            return p
        }
        val out = raw.map { (r, l) -> r to l.map(::one).let { q -> q.filterIndexed { i, p -> i == 0 || p != q[i - 1] } } }.filter { it.second.size > 1 }.toMutableList()
        val index = STRtree()
        val lines = out.map { FlatShapes.Track(it.second) }
        for ((n, w) in out.withIndex()) for (i in 1 until w.second.size) index.insert(Envelope(w.second[i - 1], w.second[i]), n)
        val hooks = HashMap<Int, ArrayList<Coordinate>>()
        for (p in out.flatMap { listOf(it.second.first(), it.second.last()) }.toSet()) {
            val e = Envelope(p).apply { expandBy(.8) }
            for (n in index.query(e).map { it as Int }.toSet()) if (p !in out[n].second && lines[n].nearest(p).distance < JOIN_M) hooks.getOrPut(n, ::ArrayList).add(p)
        }
        for ((n, extra) in hooks) {
            val l = out[n].second
            val inner = (l.subList(1, l.size - 1) + extra).distinct().filter { it != l.first() && it != l.last() }.sortedBy { lines[n].nearest(it).along }
            out[n] = out[n].first to listOf(l.first()) + inner + l.last()
        }
        return out
    }

    /** Le rotonde nei riquadri non sono segnate: sono gli anelli piccoli e tondi (stessa idea di [Roundabouts]). */
    private fun findRings(roads: List<Pair<LandRoad, List<Coordinate>>>): List<Polygon> {
        val lines = roads.filter { it.first.cls != "motorway" }.map { FlatShapes.line(it.second) }
        if (lines.isEmpty()) return emptyList()
        val p = Polygonizer()
        p.add(FlatShapes.network(lines))
        return p.polygons.map { it as Polygon }.filter { q ->
            val r = sqrt(q.area / PI)
            r > 5 && r < 75 && 4 * PI * q.area / (q.length * q.length) >= .86
        }
    }

    private fun splitAtRings(r: LandRoad, l: List<Coordinate>): List<Way> {
        fun way(p: List<Coordinate>, ring: Boolean) = Way(p, r.cls, r.link, r.oneWay || ring, r.bridge, r.lanes, ring)
        val e = Envelope().also { l.forEach(it::expandToInclude) }
        val close = rings.filter { it.envelopeInternal.intersects(e) }.map { FlatShapes.Track(it.exteriorRing.coordinates.toList()) }
        if (close.isEmpty()) return listOf(way(l, false))
        val on = l.zipWithNext { a, b ->
            close.any { it.nearest(a).distance < JOIN_M && it.nearest(b).distance < JOIN_M && it.nearest(Coordinate((a.x + b.x) / 2, (a.y + b.y) / 2)).distance < 1.2 }
        }
        val out = ArrayList<Way>()
        var from = 0
        for (i in 1..on.size) if (i == on.size || on[i] != on[from]) { out.add(way(l.subList(from, i + 1), on[from])); from = i }
        return out
    }

    // --- Strade ---

    /** La larghezza di ogni strada: un pezzetto corto prende quella dei vicini, sennò farebbe un dente. */
    private val widths: DoubleArray = DoubleArray(ways.size) { ways[it].widthM }.also { w ->
        val ends = HashMap<Coordinate, ArrayList<Int>>()
        for ((i, r) in ways.withIndex()) if (!r.link) for (p in setOf(r.from, r.to)) ends.getOrPut(p, ::ArrayList).add(i)
        val changed = HashSet<Int>()
        for (turn in 0..1) for ((i, r) in ways.withIndex()) if (r.big && r.lengthM < 90 && (turn == 0 || i in changed)) {
            val v = (ends[r.from].orEmpty() + ends[r.to].orEmpty()).toSet().filter { it != i && ways[it].cls == r.cls && ways[it].lengthM > 0 }
            if (v.isNotEmpty()) { w[i] = v.map { w[it] }.average(); changed.add(i) }
        }
    }
    private val endWidths = HashMap<Coordinate, ArrayList<Double>>().also { m ->
        for ((i, r) in ways.withIndex()) if (r.big) for (p in listOf(r.from, r.to)) m.getOrPut(p, ::ArrayList).add(widths[i])
    }

    /** Dove due carreggiate si uniscono arrivano larghe quanto la più larga: niente strozzatura sull'incrocio. */
    private fun endWidth(i: Int, p: Coordinate): Double {
        val e = endWidths[p] ?: return widths[i]
        return if (e.size > 2 && ways[i].fast) e.max() else if (e.size == 2) e.average() else widths[i]
    }

    /** Strada di larghezza variabile: dove le corsie aumentano o calano si allarga piano, senza gradini. */
    private fun ribbon(i: Int): Geometry {
        val w = widths[i]
        val a = endWidth(i, ways[i].from)
        val b = endWidth(i, ways[i].to)
        val l = FlatShapes.even(ways[i].soft, 2.0)
        val length = FlatShapes.length(l)
        val ramp = min(60.0, length / 2)
        fun ease(u: Double) = u.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
        val left = ArrayList<Coordinate>(l.size * 2)
        val right = ArrayList<Coordinate>(l.size)
        for ((k, p) in l.withIndex()) {
            val m = length * k / (l.size - 1)
            val r = (w + (a - w) * (1 - ease(m / ramp)) + (b - w) * (1 - ease((length - m) / ramp))) / 2
            val p0 = l[max(0, k - 1)]
            val p1 = l[min(l.size - 1, k + 1)]
            val d = hypot(p1.x - p0.x, p1.y - p0.y) + 1e-9
            val nx = -(p1.y - p0.y) / d * r
            val ny = (p1.x - p0.x) / d * r
            left.add(Coordinate(p.x + nx, p.y + ny))
            right.add(Coordinate(p.x - nx, p.y - ny))
        }
        val shell = left + right.reversed() + left[0].copy()
        val body = FlatShapes.factory.createPolygon(shell.toTypedArray()).let { if (it.isValid) it else org.locationtech.jts.geom.util.GeometryFixer.fix(it) }
        fun cap(p: Coordinate, r: Double) = FlatShapes.grow(FlatShapes.factory.createPoint(p), r)
        return FlatShapes.union(listOf(body, cap(l.first(), a / 2), cap(l.last(), b / 2)))
    }

    private fun roadSurface(): Geometry {
        val plain = HashMap<Double, ArrayList<LineString>>()
        val shapes = ArrayList<Geometry>()
        for ((i, r) in ways.withIndex()) {
            val changes = r.big && r.from != r.to && (endWidth(i, r.from) != widths[i] || endWidth(i, r.to) != widths[i])
            if (changes && r.lengthM >= 6) shapes.add(ribbon(i))
            else plain.getOrPut(if (r.big && r.from != r.to) widths[i] else r.widthM, ::ArrayList).add(r.line)
        }
        for ((w, l) in plain) shapes.add(FlatShapes.grow(FlatShapes.factory.createMultiLineString(l.toTypedArray()), w / 2))
        return FlatShapes.lighter(FlatShapes.union(shapes), .02)
    }

    /** Le strade vicine a [shape] larghe 2 [m]. */
    private fun roadsGrown(m: Double, shape: Geometry, near: List<Envelope> = FlatShapes.polygons(shape).map { it.envelopeInternal }) =
        FlatShapes.grow(FlatShapes.factory.createMultiLineString(ways.map { it.line }
            .filter { l -> val e = Envelope(l.envelopeInternal).apply { expandBy(m) }; near.any(e::intersects) }.toTypedArray()), m)

    /**
     * Spartitraffico: tra i due sensi di autostrade e superstrade resta sempre una striscia del colore degli isolati. Corre a metà tra i due
     * assi, così non fa scalini quando cambia il numero di corsie.
     */
    private fun medians(bare: Geometry): Geometry {
        class Side(val i: Int, val track: FlatShapes.Track, val line: LineString)
        val sides = ways.indices.filter { ways[it].fast && !ways[it].link && ways[it].oneWay }.map { i ->
            FlatShapes.even(ways[i].soft, 2.0).let { Side(i, FlatShapes.Track(it), FlatShapes.line(it)) }
        }
        fun dot(a: Side, b: Side) = ways[a.i].dir.let { p -> ways[b.i].dir.let { q -> p.x * q.x + p.y * q.y } }
        val middle = ArrayList<Geometry>()
        for (s in sides) {
            fun reach(o: Side) = (ways[s.i].widthM + ways[o.i].widthM) / 2 + 15
            val opposite = sides.filter { it !== s && dot(s, it) < -.6 && s.line.isWithinDistance(it.line, reach(it)) }
            if (opposite.isEmpty()) continue
            val same = sides.filter { it !== s && dot(s, it) > .6 && s.line.isWithinDistance(it.line, 30.0) }
            val points = ArrayList<Coordinate>()
            for (p in s.track.points) {
                if (!wide.contains(p)) continue
                val (o, n) = opposite.map { it to it.track.nearest(p) }.minBy { it.second.distance }
                val k = Coordinate(n.x, n.y)
                // Solo tra le due carreggiate che si guardano: se in mezzo ce n'è un'altra dello stesso senso, conta quella.
                if (n.distance > 7 && n.distance < reach(o) && n.along > 0 && n.along < o.track.length && same.all { it.track.nearest(k).distance > n.distance - .3 })
                    points.add(Coordinate((p.x + k.x) / 2, (p.y + k.y) / 2))
            }
            middle.addAll(chains(points, 4.0))
        }
        if (middle.isEmpty()) return FlatShapes.NOTHING
        val line = FlatShapes.factory.createGeometryCollection(middle.toTypedArray())
        val strip = FlatShapes.plus(FlatShapes.grow(FlatShapes.grow(line, 5.0), -3.6), FlatShapes.minus(FlatShapes.grow(line, 9.5), bare))
        val clear = FlatShapes.minus(FlatShapes.close(strip, 2.5), roadsGrown(3.4, strip))
        return FlatShapes.grow(FlatShapes.grow(clear, -.6), .6)
    }

    /** Punti in fila, uniti in linee dove distano meno di [gap]; uno rimasto solo resta un punto. */
    private fun chains(points: List<Coordinate>, gap: Double): List<Geometry> {
        val out = ArrayList<Geometry>()
        var from = 0
        for (i in 1..points.size) if (i == points.size || points[i].distance(points[i - 1]) > gap) {
            val l = points.subList(from, i)
            out.add(if (l.size > 1) FlatShapes.line(l) else FlatShapes.factory.createPoint(l[0]))
            from = i
        }
        return out
    }

    /** L'aiuola in mezzo ai viali a due carreggiate: con le strade allargate sparirebbe, la si ridisegna a [INNER_M] metri da ogni asse. */
    private fun gardens(): Geometry {
        class Drawn(val w: Way) {
            val track = FlatShapes.Track(FlatShapes.even(w.soft, 2.0))
            val line get() = w.line
        }
        class Row(val centers: List<Coordinate>, val radii: List<Double>, val crossing: Geometry)
        val all = ways.filter { it.from.distance(it.to) > 4 }.map(::Drawn)
        val index = STRtree()
        for ((i, d) in all.withIndex()) index.insert(d.line.envelopeInternal, i)
        fun near(d: Drawn, m: Double) = index.query(Envelope(d.line.envelopeInternal).apply { expandBy(m) }).map { it as Int }.sorted()
        fun dot(a: Way, b: Way) = a.dir.x * b.dir.x + a.dir.y * b.dir.y
        val rows = ArrayList<Row>()
        for ((i, d) in all.withIndex()) {
            val w = d.w
            if (!w.oneWay || w.fast || w.link || w.ring) continue
            val opposite = near(d, 46.0).filter { all[it].w.let { o -> o.oneWay && o.cls == w.cls && !o.link && !o.ring && dot(w, o) < -.9 } }
            if (opposite.isEmpty()) continue
            val centers = ArrayList<Coordinate>()
            val radii = ArrayList<Double>()
            for (p in d.track.points) {
                if (!wide.contains(p)) continue
                val (j, n) = opposite.map { it to all[it].track.nearest(p) }.minBy { it.second.distance }
                // Ogni coppia di carreggiate una volta sola.
                if (j > i && n.distance > INNER_M * 2 + 2 && n.distance < 44 && abs((n.x - p.x) * w.dir.x + (n.y - p.y) * w.dir.y) < .35 * n.distance) {
                    centers.add(Coordinate((p.x + n.x) / 2, (p.y + n.y) / 2))
                    radii.add(n.distance / 2 - INNER_M - (w.widthM / 2 - INNER_M) * ((n.distance - 20) / 14).coerceIn(0.0, 1.0))
                }
            }
            if (centers.size > 4) rows.add(Row(centers, radii, FlatShapes.union(near(d, 40.0).map { all[it] }.filter { (abs(dot(w, it.w)) < .85 || it.w.ring) && it.line.isWithinDistance(w.line, 40.0) }
                .map { FlatShapes.growFlat(it.line, it.w.widthM / 2) })))
        }
        if (rows.isEmpty()) return FlatShapes.NOTHING
        // La larghezza cresce piano: niente testa a fungo dove le carreggiate si aprono verso una rotonda.
        val centers = rows.flatMap { it.centers }
        val radii = rows.flatMap { it.radii }
        val points = STRtree()
        for ((i, c) in centers.withIndex()) points.insert(Envelope(c), i)
        val shapes = rows.map { row ->
            val circles = row.centers.map { c ->
                val r = points.query(Envelope(c).apply { expandBy(30.0) }).minOf { radii[it as Int] + .05 * centers[it].distance(c) }
                r to if (r > 0) FlatShapes.grow(FlatShapes.factory.createPoint(c), r, 6) else FlatShapes.NOTHING
            }
            val links = row.centers.indices.drop(1).filter { i ->
                circles[i].first > 0 && circles[i - 1].first > 0 && row.centers[i].distance(row.centers[i - 1]) - circles[i].first - circles[i - 1].first < 4
            }.map { i -> FlatShapes.factory.createGeometryCollection(arrayOf(circles[i - 1].second, circles[i].second)).convexHull() }
            FlatShapes.minus(FlatShapes.union(links), row.crossing)
        }
        val g = FlatShapes.close(FlatShapes.union(shapes), 3.0)
        return FlatShapes.minus(g, roadsGrown(INNER_M - .3, g))
    }

    // --- Isolati ---

    private fun extent(q: Geometry) = q.envelopeInternal.let { max(it.width, it.height) }
    /** Un isolato così grande può uscire dal margine: per lui solo regole che guardano lì attorno. */
    private fun large(q: Geometry) = extent(q) >= MARGIN_M
    private fun centerOf(q: Polygon) = q.interiorPoint.coordinate

    /** Angoli tondi quanto la forma permette. */
    private fun rounded(q: Polygon): List<Polygon> {
        if (!large(q) && q.area < 110) return emptyList()
        if (!large(q) && !FlatShapes.surelyWider(q, 10.0)) {
            val r = FlatShapes.innerRadius(q)
            if (r < 1.3) return emptyList()
            if (r < 10) return FlatShapes.polygons(FlatShapes.open(q, r * .8)).filter { it.area > 95 }
        }
        val main = FlatShapes.open(q, 8.0)
        // Le strisce lasciate fuori: attaccate all'isolato restano se sono larghe, da sole (tra due strade vicine) quasi sempre.
        val attached = FlatShapes.polygons(FlatShapes.minus(FlatShapes.open(q, 3.0), main)).filter { it.area > 600 && (FlatShapes.surelyWider(it, 5.5) || FlatShapes.innerRadius(it) > 5.5) }
        val alone = if (!large(q)) emptyList() else FlatShapes.polygons(FlatShapes.minus(FlatShapes.open(q, 1.1), main)).filter { it.area > 110 && !it.isWithinDistance(main, .5) }
            .flatMap { s -> FlatShapes.innerRadius(s).let { r -> if (r < 1.3) emptyList() else FlatShapes.polygons(FlatShapes.open(s, min(8.0, r * .8))) } }
        val all = if (attached.isEmpty()) main else FlatShapes.union(attached.map { FlatShapes.grow(it, .05) } + main)
        return (FlatShapes.polygons(all) + alone).filter { it.area > 95 }
    }

    /** L'isola di una rotonda: quasi tutte sono un cerchio o un ovale, e se combacia si usa quello, netto come nel gioco. */
    private fun island(ring: Polygon): Polygon? {
        val edge = FlatShapes.Track(ring.exteriorRing.coordinates.toList())
        val w = ways.filter { it.ring && edge.nearest(it.points[it.points.size / 2]).distance < .5 }.maxOfOrNull { it.widthM } ?: 9.0
        val q = FlatShapes.grow(ring, -w / 2 - .9) as? Polygon ?: return null
        if (q.area <= 25) return null
        val box = MinimumDiameter.getMinimumRectangle(q).coordinates
        if (box.size < 5) return q
        val ux = (box[1].x - box[0].x) / 2
        val uy = (box[1].y - box[0].y) / 2
        val vx = (box[3].x - box[0].x) / 2
        val vy = (box[3].y - box[0].y) / 2
        val cx = (box[0].x + box[2].x) / 2
        val cy = (box[0].y + box[2].y) / 2
        val k = sqrt(q.area / (PI * hypot(ux, uy) * hypot(vx, vy)))
        val oval = FlatShapes.factory.createPolygon(Array(161) { i -> (2 * PI * (i % 160) / 160).let { t -> Coordinate(cx + k * (cos(t) * ux + sin(t) * vx), cy + k * (cos(t) * uy + sin(t) * vy)) } })
        val same = FlatShapes.common(oval, q).area
        return if (same / (oval.area + q.area - same) > .86) oval else FlatShapes.polish(q)
    }

    /** Dove un ponte scavalca una strada gli angoli restano come sono: arrotondarli farebbe una rampa finta. */
    private fun underBridges(blocks: List<Polygon>, bare: Geometry): List<Polygon> {
        val index = STRtree()
        for (w in ways) index.insert(Envelope().also { e -> w.points.forEach(e::expandToInclude) }, w)
        val places = ArrayList<Geometry>()
        for ((i, b) in ways.withIndex()) if (b.bridge) {
            val line = FlatShapes.line(b.points)
            for (o in index.query(line.envelopeInternal)) {
                o as Way
                if (o === b || b.points.any { it in o.points }) continue
                val other = FlatShapes.line(o.points)
                // Rampe quasi parallele: lì il raccordo morbido va bene.
                if (!other.crosses(line) || abs(b.dir.x * o.dir.x + b.dir.y * o.dir.y) > .8) continue
                val deck = FlatShapes.growFlat(FlatShapes.line(b.soft), widths[i] / 2)
                places.add(FlatShapes.grow(FlatShapes.common(deck, FlatShapes.grow(other, o.widthM / 2)), 16.0))
            }
        }
        if (places.isEmpty()) return blocks
        val here = FlatShapes.union(places)
        val e = here.envelopeInternal
        val crossings = degree.filter { it.value > 2 && e.contains(it.key) }.map { FlatShapes.grow(FlatShapes.factory.createPoint(it.key), 28.0) }
        val sharp = FlatShapes.polygons(FlatShapes.common(FlatShapes.minus(area, bare), FlatShapes.minus(here, FlatShapes.union(crossings))))
        return blocks.flatMap { q ->
            val v = sharp.filter { it.envelopeInternal.intersects(q.envelopeInternal) && FlatShapes.common(it, q).area > 2 }
            if (v.isEmpty()) listOf(q) else FlatShapes.polygons(FlatShapes.grow(FlatShapes.grow(FlatShapes.union(v + q), -.6), .6))
                .filter { k -> FlatShapes.common(k, q).area > .5 * min(k.area, q.area) }
        }
    }

    // --- Verde ---

    /**
     * Uno sguardo dall'alto a maglie larghe, fino a un quadrato di distanza: dice quanto è verde un isolato intero anche se esce dal margine.
     * Un isolato in gran parte verde diventa verde tutto, con i bordi netti, come nel gioco.
     */
    private class Survey(private val half: Double, roads: List<Pair<List<Coordinate>, Double>>, greens: List<Geometry>) {
        private val n = (half * 2 / STEP_M).toInt()
        /** 0 da vedere, -1 strada, oppure il numero dell'isolato. */
        private val block = IntArray(n * n)
        private val share = ArrayList<Double>()
        private val green = BooleanArray(n * n)

        init {
            for ((l, r) in roads) for (i in 1 until l.size) strip(l[i - 1], l[i], r)
            for (g in greens) for (q in LandTile.polygonsOf(g)) fill(q) { green[it] = true }
            val queue = IntArray(n * n)
            share.add(0.0)
            for (start in block.indices) if (block[start] == 0) {
                val id = share.size
                var head = 0
                var tail = 0
                var greenN = 0
                var x0 = n; var x1 = 0; var y0 = n; var y1 = 0
                queue[tail++] = start
                block[start] = id
                while (head < tail) {
                    val k = queue[head++]
                    val x = k % n
                    val y = k / n
                    if (green[k]) greenN++
                    x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                    if (x > 0 && block[k - 1] == 0) { block[k - 1] = id; queue[tail++] = k - 1 }
                    if (x < n - 1 && block[k + 1] == 0) { block[k + 1] = id; queue[tail++] = k + 1 }
                    if (y > 0 && block[k - n] == 0) { block[k - n] = id; queue[tail++] = k - n }
                    if (y < n - 1 && block[k + n] == 0) { block[k + n] = id; queue[tail++] = k + n }
                }
                // Più grande di un quadrato: da un altro quadrato non lo si vedrebbe intero, e il conto verrebbe diverso.
                share.add(if (max(x1 - x0, y1 - y0) * STEP_M < half * 2 / 3) greenN / tail.toDouble() else 0.0)
            }
        }

        private fun at(v: Double) = floor((v + half) / STEP_M).toInt()

        private fun strip(a: Coordinate, b: Coordinate, r: Double) {
            val x0 = max(0, at(min(a.x, b.x) - r)); val x1 = min(n - 1, at(max(a.x, b.x) + r))
            val y0 = max(0, at(min(a.y, b.y) - r)); val y1 = min(n - 1, at(max(a.y, b.y) + r))
            val dx = b.x - a.x
            val dy = b.y - a.y
            val l2 = dx * dx + dy * dy
            for (y in y0..y1) for (x in x0..x1) {
                val px = (x + .5) * STEP_M - half - a.x
                val py = (y + .5) * STEP_M - half - a.y
                val t = if (l2 == 0.0) 0.0 else ((px * dx + py * dy) / l2).coerceIn(0.0, 1.0)
                if ((px - dx * t) * (px - dx * t) + (py - dy * t) * (py - dy * t) < r * r) block[y * n + x] = -1
            }
        }

        private inline fun fill(q: Polygon, set: (Int) -> Unit) {
            val rings = listOf(q.exteriorRing) + (0 until q.numInteriorRing).map { q.getInteriorRingN(it) }
            val e = q.envelopeInternal
            for (y in max(0, at(e.minY))..min(n - 1, at(e.maxY))) {
                val py = (y + .5) * STEP_M - half
                val cuts = ArrayList<Double>()
                for (r in rings) { val s = r.coordinateSequence; for (i in 1 until s.size()) {
                    val ay = s.getY(i - 1); val by = s.getY(i)
                    if ((ay > py) != (by > py)) cuts.add(s.getX(i - 1) + (s.getX(i) - s.getX(i - 1)) * (py - ay) / (by - ay))
                } }
                cuts.sort()
                for (i in 0 until cuts.size - 1 step 2) for (x in max(0, at(cuts[i] + STEP_M / 2))..min(n - 1, at(cuts[i + 1] - STEP_M / 2))) set(y * n + x)
            }
        }

        /** Quanto è verde l'isolato in cui sta [p], da 0 a 1; 0 anche se è troppo grande per dirlo. */
        fun greenShare(p: Coordinate): Double {
            val x = at(p.x)
            val y = at(p.y)
            return if (x < 0 || y < 0 || x >= n || y >= n) 0.0 else block[y * n + x].let { if (it > 0) share[it] else 0.0 }
        }

        /**
         * Dove, guardando attorno per [AROUND] passi, la terra è in gran parte verde. Serve per gli isolati più grandi di un quadrato, come i campi
         * fuori città: lì il conto sull'isolato intero non si può fare, e senza questo il verde sarebbe a chiazze. [m]: fin dove guardare.
         */
        fun mostlyGreen(m: Double): Geometry {
            // Somme dall'angolo: quanto verde e quanta terra ci sono in qualsiasi rettangolo, senza ricontare.
            val w = n + 1
            val land = IntArray(w * w)
            val lush = IntArray(w * w)
            for (y in 0 until n) for (x in 0 until n) {
                val k = y * n + x
                val i = (y + 1) * w + x + 1
                val here = if (block[k] > 0) 1 else 0
                land[i] = here + land[i - 1] + land[i - w] - land[i - w - 1]
                lush[i] = (if (green[k]) here else 0) + lush[i - 1] + lush[i - w] - lush[i - w - 1]
            }
            fun level(x: Int, y: Int): Double {
                val x0 = (x - AROUND).coerceIn(0, n); val x1 = (x + AROUND).coerceIn(0, n)
                val y0 = (y - AROUND).coerceIn(0, n); val y1 = (y + AROUND).coerceIn(0, n)
                fun sum(a: IntArray) = a[y1 * w + x1] - a[y0 * w + x1] - a[y1 * w + x0] + a[y0 * w + x0]
                val l = sum(land)
                return if (l == 0) -.4 else sum(lush) / l.toDouble() - .4
            }
            val from = at(-m) / GRID * GRID
            val steps = (at(m) - from) / GRID + 1
            val v = Array(steps + 1) { j -> DoubleArray(steps + 1) { i -> level(from + i * GRID, from + j * GRID) } }
            val parts = ArrayList<Geometry>()
            fun place(i: Double, j: Double) = Coordinate((from + i * GRID) * STEP_M - half, (from + j * GRID) * STEP_M - half)
            for (j in 0 until steps) {
                var i = 0
                while (i < steps) {
                    val c = listOf(i to j, i + 1 to j, i + 1 to j + 1, i to j + 1)
                    val inside = c.count { (a, b) -> v[b][a] > 0 }
                    if (inside == 4) {
                        // Quadretti pieni in fila: un rettangolo solo.
                        var to = i + 1
                        while (to < steps && v[j][to + 1] > 0 && v[j + 1][to + 1] > 0) to++
                        parts.add(FlatShapes.factory.toGeometry(Envelope(place(i.toDouble(), j.toDouble()), place(to.toDouble(), j + 1.0))))
                        i = to
                        continue
                    }
                    if (inside > 0) {
                        val ring = ArrayList<Coordinate>()
                        for (k in 0..3) {
                            val (ax, ay) = c[k]
                            val (bx, by) = c[(k + 1) % 4]
                            val a = v[ay][ax]
                            val b = v[by][bx]
                            if (a > 0) ring.add(place(ax.toDouble(), ay.toDouble()))
                            if (a > 0 != b > 0) (a / (a - b)).let { t -> ring.add(place(ax + (bx - ax) * t, ay + (by - ay) * t)) }
                        }
                        if (ring.size > 2) FlatShapes.factory.createPolygon((ring + ring[0].copy()).toTypedArray()).let { if (it.isValid && it.area > 0) parts.add(it) }
                    }
                    i++
                }
            }
            return if (parts.isEmpty()) FlatShapes.NOTHING else FlatShapes.grow(FlatShapes.union(parts.map { FlatShapes.growSharp(it, .05) }), 0.0)
        }

        private companion object {
            const val STEP_M = 3.0
            /** Un punto ogni tanti passi, e quanti passi attorno. */
            const val GRID = 8
            const val AROUND = 60
        }
    }

    private fun greensIn(blocks: List<Polygon>): List<Polygon> {
        val out = ArrayList<Polygon>()
        val fields = FlatShapes.polygons(greens)
        val index = STRtree()
        for (f in fields) index.insert(f.envelopeInternal, f)
        val lush by lazy { FlatShapes.common(survey.mostlyGreen(wide.maxX), area) }
        for (q in blocks) {
            val v = index.query(q.envelopeInternal).map { it as Polygon }
            if (v.isEmpty()) continue
            val g = FlatShapes.common(FlatShapes.union(v), q)
            if (g.isEmpty || g.area < 1) continue
            val big = large(q)
            if ((if (big) survey.greenShare(centerOf(q)) else g.area / q.area) > .4) { out.add(q); continue }
            // Il prato vicino alla strada arriva fino al bordo, senza strisce avanzate; dentro ha un contorno largo e morbido.
            val r = if (big) 14.0 else min(14.0, FlatShapes.innerRadius(q) * .35)
            var s = DouglasPeuckerSimplifier.simplify(g, r * .3)
            s = FlatShapes.plus(s, FlatShapes.common(FlatShapes.minus(FlatShapes.grow(q, 30.0), q), FlatShapes.grow(s, 36.0)))
            s = FlatShapes.common(FlatShapes.grow(FlatShapes.grow(FlatShapes.grow(s, r), -2 * r), r), q)
            if (big) s = FlatShapes.plus(s, FlatShapes.common(lush, q))
            val parts = FlatShapes.polygons(FlatShapes.grow(FlatShapes.grow(s, -3.0), 3.0)).filter { it.area > 350 }
                .flatMap { FlatShapes.polygons(FlatShapes.common(FlatShapes.polish(it), q)) }
            if (!big && parts.sumOf { it.area } > .55 * q.area) out.add(q) else out.addAll(parts)
        }
        return out
    }

    // --- Palazzi ---

    /** Volumi semplici, staccati da ogni strada. Un palazzo senza altezza prende quella di mezzo dei vicini. */
    private fun towers(blocks: List<Polygon>, islands: List<Polygon>, lanesShape: Geometry): List<Tower> {
        class B(val shape: Geometry, val c: Coordinate, var h: Double)
        val all = buildings.filter { it.shape.area > 60 }.map { B(it.shape, it.shape.centroid.coordinate, it.heightM ?: Double.NaN) }
        val known = all.filter { !it.h.isNaN() }
        val near = STRtree()
        for (b in known) near.insert(Envelope(b.c), b)
        if (known.isNotEmpty()) near.build()
        val guessed = all.filter { it.h.isNaN() }.map { b ->
            val v = if (known.isEmpty()) emptyList() else near.query(Envelope(b.c).apply { expandBy(90.0) }).map { it as B }.filter { it.c.distance(b.c) < 90 }.map { it.h }.sorted()
            if (v.isEmpty()) 12.0 else (v[(v.size - 1) / 2] + v[v.size / 2]) / 2
        }
        all.filter { it.h.isNaN() }.forEachIndexed { i, b -> b.h = guessed[i] }
        val here = Envelope(square).apply { for (b in blocks) if (b.envelopeInternal.intersects(square)) expandToInclude(b.envelopeInternal) }.apply { expandBy(60.0) }
        val tall = all.filter { it.h >= SHOWN_FROM_M && it.shape.envelopeInternal.intersects(here) }
        if (tall.isEmpty()) return emptyList()
        val index = STRtree()
        for (b in all) index.insert(b.shape.envelopeInternal, b)
        val inside = blocks.filter { it !in islands }.map { it to it.envelopeInternal }
        val out = ArrayList<Tower>()
        for (k in HEIGHTS.indices.reversed().drop(1)) {
            val group = tall.filter { it.h >= HEIGHTS[k] && it.h < HEIGHTS[k + 1] }
            if (group.isEmpty()) continue
            var u = FlatShapes.growSharp(FlatShapes.growSharp(FlatShapes.union(group.map { it.shape }), 6.0), -6.0)
            if (out.isNotEmpty()) u = FlatShapes.minus(u, FlatShapes.grow(FlatShapes.union(out.map { it.shape }), .6))
            val around = u.envelopeInternal
            val free = FlatShapes.minus(FlatShapes.grow(FlatShapes.union(blocks.filter { it.envelopeInternal.intersects(around) && it !in islands }
                .map { DouglasPeuckerSimplifier.simplify(it, .1) }), -3.2), FlatShapes.grow(lanesShape, 2.4))
            u = FlatShapes.growSharp(FlatShapes.growSharp(FlatShapes.common(u, free), -4.5), 4.5)
            for (raw in FlatShapes.polygons(u)) {
                val holes = (0 until raw.numInteriorRing).map { raw.getInteriorRingN(it) }.filter { FlatShapes.factory.createPolygon(it).area > 1500 }
                val q = DouglasPeuckerSimplifier.simplify(FlatShapes.factory.createPolygon(raw.exteriorRing, holes.toTypedArray()), 2.5) as? Polygon ?: continue
                if (q.area < 220) continue
                val cut = inside.filter { it.second.intersects(q.envelopeInternal) }.map { FlatShapes.common(q, FlatShapes.grow(it.first, -1.5)) }.maxByOrNull { it.area } as? Polygon ?: continue
                if (cut.area < 220) continue
                var sum = 0.0
                var weight = 0.0
                for (b in index.query(cut.envelopeInternal)) { b as B; val a = FlatShapes.common(b.shape, cut).area; sum += a * b.h; weight += a }
                // Arrotondata: la media di palazzi da 24 m può fare 23,999, e sparirebbero.
                out.add(Tower(cut, Math.round((if (weight > 0) sum / weight else 12.0) * 10) / 10.0, keyOf(cut.centroid.coordinate)))
            }
        }
        // Ogni palazzo sta in un quadrato solo, intero: tagliato al confine farebbe vedere un muro.
        return out.filter { it.heightM >= SHOWN_FROM_M && mine(it.shape.centroid.coordinate) }
    }

    private fun mine(p: Coordinate) = p.x >= square.minX && p.x < square.maxX && p.y >= square.minY && p.y < square.maxY

    /**
     * Le viette da disegnare. Quelle cortissime no, ma solo se finiscono nel nulla: un pezzetto tra due strade serve, o la viuzza si interrompe
     * a metà.
     */
    private fun lanesWorthDrawing(): List<List<Coordinate>> {
        val index = STRtree()
        val all = lanes + ways.map { it.points }
        val lines = all.map(FlatShapes::line)
        // Una strada si vede larga: basta che la vietta finisca lì sopra, anche se non arriva fino all'asse.
        fun reach(i: Int) = if (i < lanes.size) LANE_M else ways[i - lanes.size].widthM / 2
        for ((i, l) in lines.withIndex()) index.insert(Envelope(l.envelopeInternal).apply { expandBy(reach(i)) }, i)
        fun goesOn(i: Int, p: Coordinate) = FlatShapes.factory.createPoint(p).let { q ->
            index.query(Envelope(p)).any { it != i && lines[it as Int].isWithinDistance(q, reach(it)) }
        }
        return lanes.filterIndexed { i, l -> FlatShapes.length(l) > SHORT_LANE_M || goesOn(i, l.first()) && goesOn(i, l.last()) }
    }

    private fun make(): Blocks {
        val bare = roadSurface()
        var road = FlatShapes.lighter(FlatShapes.grow(FlatShapes.grow(FlatShapes.grow(bare, 3.0), -5.9), 2.9), .02)
        val median = medians(bare)
        road = FlatShapes.minus(road, median)
        val garden = gardens()
        if (!garden.isEmpty) {
            road = FlatShapes.minus(road, garden)
            // Avanzi più larghi in fondo all'aiuola, verso l'incrocio: diventano strada, così la punta resta pulita.
            val rests = FlatShapes.polygons(FlatShapes.minus(area, road)).filter { k -> k.envelopeInternal.intersects(garden.envelopeInternal) && FlatShapes.common(k, garden).area > .6 * k.area }
            road = FlatShapes.plus(road, FlatShapes.minus(FlatShapes.union(rests), FlatShapes.grow(garden, .05)))
            // Dove l'aiuola continua in un isolato già rimasto, il passaggio è morbido.
            val seam = FlatShapes.common(FlatShapes.minus(area, road), FlatShapes.grow(garden, 12.0))
            road = FlatShapes.minus(road, FlatShapes.minus(FlatShapes.close(seam, 5.0), roadsGrown(INNER_M - .3, seam)))
        }
        val ground = FlatShapes.minus(area, road)
        val islands = ArrayList<Polygon>()
        val rough = ArrayList<Polygon>()
        for (q in FlatShapes.polygons(ground)) {
            // Gli isolati tutti nel margine sono serviti a trovare le strade: disegnarli tocca ai quadrati vicini.
            if (!q.envelopeInternal.intersects(near)) continue
            val ring = if (large(q)) null else centerOf(q).let { p -> rings.firstOrNull { r -> r.envelopeInternal.contains(p) && r.contains(FlatShapes.factory.createPoint(p)) } }
            val isle = ring?.let(::island)
            if (isle != null && q.area > .55 * isle.area) { if (isle !in islands) islands.add(isle) } else rough.addAll(rounded(q))
        }
        var blocks = underBridges(rough.map(FlatShapes::straighten), bare)
        blocks = (blocks + FlatShapes.polygons(median).filter { it.area > 60 && it.envelopeInternal.intersects(near) }.map(FlatShapes::straighten)).map { FlatShapes.polish(it) }
        blocks = (blocks.flatMap { FlatShapes.polygons(DouglasPeuckerSimplifier.simplify(it, .06)) } + islands)
        val whole = FlatShapes.union(blocks)

        val lanesShape = FlatShapes.lighter(FlatShapes.close(FlatShapes.grow(FlatShapes.factory.createMultiLineString(lanesWorthDrawing()
            .map { FlatShapes.line(if (it.size > 2) FlatShapes.smooth(it, 2.5) else it) }.toTypedArray()), LANE_M), 1.5), .05)
        val onRoad = PreparedGeometryFactory.prepare(FlatShapes.grow(road, 1.5))
        // Niente viette staccate da ogni strada, come gli anellini nei cortili. Di quelle che escono dal margine non si può sapere.
        val lanesIn = FlatShapes.polygons(FlatShapes.common(lanesShape, whole)).filter { onRoad.intersects(it) || !wide.contains(it.envelopeInternal) }
        val water = if (waters.isEmpty) emptyList() else FlatShapes.polygons(FlatShapes.common(FlatShapes.minus(ground, median), FlatShapes.union(
            FlatShapes.polygons(FlatShapes.grow(FlatShapes.grow(FlatShapes.grow(waters, 5.0), -8.0), 4.0)).map { FlatShapes.polish(FlatShapes.straighten(it)) })))

        // Mezzo metro in più oltre il confine: tra due quadrati non deve mai passare un filo di strada.
        val frame = FlatShapes.factory.toGeometry(Envelope(square).apply { expandBy(.5) })
        fun cut(l: List<Polygon>, detail: Double) = l.filter { it.envelopeInternal.intersects(frame.envelopeInternal) }
            .flatMap { if (frame.envelopeInternal.contains(it.envelopeInternal)) listOf(it) else FlatShapes.polygons(FlatShapes.common(it, frame)) }
            .map { q -> (DouglasPeuckerSimplifier.simplify(q, detail) as? Polygon)?.takeIf { !it.isEmpty } ?: q }
        val exact = FlatShapes.factory.toGeometry(square)
        val edges = blocks.filter { it.envelopeInternal.intersects(square) }.flatMap { FlatShapes.inside(it.boundary, exact) }
        val roads = ways.withIndex().filter { (_, w) -> w.line.envelopeInternal.intersects(square) }
            .map { (i, w) -> BlockRoad(w.points, widths[i], w.cls, w.link, w.oneWay, w.ring, w.laneCount) }
        return Blocks(cell, plane, roads, cut(blocks, .03), edges, cut(greensIn(blocks), .05), cut(water, .1), cut(lanesIn, .15), towers(blocks, islands, lanesShape), bridges(median, blocks), names)
    }

    /** Un numero per ogni metro di mondo: basta a distinguere palazzi e ponti. */
    private fun keyOf(p: Coordinate) = plane.toLL(p).let { Math.round(it.lat * 1e5).toInt() to Math.round(it.lon * 1e5).toInt() }

    private fun bridges(median: Geometry, blocks: List<Polygon>): List<Bridge> = ways.indices.filter { ways[it].bridge && mine(ways[it].soft.let { l -> l[l.size / 2] }) }.map { i ->
        val w = ways[i]
        val l = FlatShapes.line(w.soft)
        var deck = FlatShapes.growFlat(l, widths[i] / 2)
        var rim = FlatShapes.growFlat(l, widths[i] / 2 + 1.3)
        // Lo spartitraffico che corre lungo il ponte, non quello della strada scavalcata: lì niente bordi.
        val along = FlatShapes.polygons(FlatShapes.common(median, rim)).filter { q ->
            val m = q.exteriorRing.coordinates.map { it.x * w.dir.x + it.y * w.dir.y }
            m.max() - m.min() > .6 * w.from.distance(w.to)
        }
        if (along.isNotEmpty()) {
            deck = FlatShapes.minus(deck, FlatShapes.growSharp(FlatShapes.union(along), 1.4))
            rim = FlatShapes.minus(rim, FlatShapes.growSharp(FlatShapes.union(along), 1.5))
        }
        Bridge(w.points, deck, rimToShow(i, rim, blocks), keyOf(w.soft[w.soft.size / 2]))
    }

    /**
     * Vicino ai capi del ponte [i] l'asfalto attorno è alla sua altezza, e lì il bordo resta solo dove dà su un isolato o su una strada che passa
     * sotto: un ponticello dentro un incrocio largo lascerebbe due righe in mezzo alla strada.
     */
    private fun rimToShow(i: Int, rim: Geometry, blocks: List<Polygon>): Geometry {
        val w = ways[i]
        val line = FlatShapes.line(w.points)
        // Un ponte corto è tutto vicino ai capi: se no in mezzo resterebbe un pezzetto di bordo da solo.
        val ends = if (w.lengthM < 3 * LEVEL_M) rim else FlatShapes.common(FlatShapes.union(listOf(w.from, w.to).map { FlatShapes.grow(FlatShapes.factory.createPoint(it), LEVEL_M) }), rim)
        val e = Envelope(ends.envelopeInternal).apply { expandBy(2.0) }
        val beside = blocks.filter { it.envelopeInternal.intersects(e) }.map { FlatShapes.grow(FlatShapes.common(it, FlatShapes.factory.toGeometry(e)), 1.6) }
        val under = ways.filter { o -> o.line.envelopeInternal.intersects(line.envelopeInternal) && o.points.none { it in w.points } && FlatShapes.line(o.points).intersects(line) }
            .map { FlatShapes.grow(it.line, it.widthM / 2 + 4) }
        return FlatShapes.minus(rim, FlatShapes.minus(ends, FlatShapes.union(beside + under)))
    }

    companion object {
        /** Quanto guardare oltre il quadrato. */
        private const val MARGIN_M = 250.0
        private const val JOIN_M = .7
        private const val INNER_M = 6.5
        /** Fin dove, attorno ai capi di un ponte, le strade sono di sicuro alla sua altezza. */
        private const val LEVEL_M = 20.0
        private const val LANE_M = 2.7
        private const val SHORT_LANE_M = 35.0
        /** Come in GTA 6 si vedono solo i palazzi alti. */
        const val SHOWN_FROM_M = 24.0
        private val HEIGHTS = listOf(24.0, 38.0, 65.0, 400.0)
        private val LANES = mapOf("motorway" to 3, "trunk" to 2, "primary" to 2, "secondary" to 2, "tertiary" to 2, "minor" to 1)

        /** Disegna [cell] dai suoi riquadri ([CellId.tiles]); quelli che mancano si danno per vuoti. */
        fun make(cell: CellId, tiles: List<LandTile>): Blocks = BlockMaker(cell, tiles).make()
    }
}
