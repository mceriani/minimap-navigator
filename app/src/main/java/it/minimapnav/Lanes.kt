package it.minimapnav

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Le strade dei riquadri attorno all'auto, con le corsie di parcheggio riconosciute. Nei dati spesso non c'è scritto che lo sono: sembrano
 * stradine come le altre, e accanto alla strada vera confondono. Una lo è nel tratto in cui corre dritta di fianco a una strada, a pochi metri,
 * senza un nome suo, e da quella strada ci si entra. Il resto della stradina resta com'è: può essere una vera strada di paese.
 */
class Lanes private constructor(private val tiles: Set<RoadTile>, val roads: List<DrawnRoad>,
                                /** Le stradine per cui si è dovuto scegliere, ognuna con la sua scelta. */
                                private val chosen: List<DrawnRoad> = emptyList(),
                                /** Le strade di campagna da tratteggiare: le altre sono già tra [roads]. */
                                val tracks: List<DrawnRoad> = emptyList()) {
    private class P(val x: Double, val y: Double)
    private class Seg(val a: P, val b: P, val of: Any?) {
        val length = hypot(b.x - a.x, b.y - a.y)
        val ux = (b.x - a.x) / length; val uy = (b.y - a.y) / length
        /** Quanto avanti lungo il segmento sta [p], e quanto di lato. */
        fun ahead(p: P) = (p.x - a.x) * ux + (p.y - a.y) * uy
        fun aside(p: P) = abs((p.x - a.x) * uy - (p.y - a.y) * ux)
        fun distance(p: P): Double { val t = ahead(p).coerceIn(0.0, length); return hypot(p.x - a.x - ux * t, p.y - a.y - uy * t) }
    }

    /** I segmenti per zona: in ogni quadretto quelli che passano entro [BESIDE_M] metri. */
    private class Near {
        private val cells = HashMap<Long, ArrayList<Seg>>()
        private fun cell(v: Double) = floor(v / CELL_M).toInt()
        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        fun add(points: List<P>, of: Any? = null) {
            for ((a, b) in points.zipWithNext()) {
                if (hypot(b.x - a.x, b.y - a.y) < 0.05) continue
                val s = Seg(a, b, of)
                for (x in cell(min(a.x, b.x) - BESIDE_M)..cell(max(a.x, b.x) + BESIDE_M)) for (y in cell(min(a.y, b.y) - BESIDE_M)..cell(max(a.y, b.y) + BESIDE_M))
                    cells.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
        }
        fun at(p: P): List<Seg> = cells[key(cell(p.x), cell(p.y))].orEmpty()
    }

    /** Una stradina a passi di [STEP_M] metri, e per ogni passo se è corsia di parcheggio. [shape]: i suoi punti nei dati. */
    private class Lane(val road: DrawnRoad, shape: List<P>) {
        private val bend = ArrayList<Boolean>()
        val points: List<P> = ArrayList<P>().also { out ->
            out.add(shape.first())
            bend.add(true)
            for ((a, b) in shape.zipWithNext()) {
                val length = hypot(b.x - a.x, b.y - a.y)
                val n = max(1, Math.round(length / STEP_M).toInt())
                if (length > 0.05) for (k in 1..n) { out.add(P(a.x + (b.x - a.x) * k / n, a.y + (b.y - a.y) * k / n)); bend.add(k == n) }
            }
        }
        /** Il tratto [from]..[to] con i soli punti dove piega. */
        fun part(from: Int, to: Int) = (from..to).filter { it == from || it == to || bend[it] }.map { points[it] }
        val quiet = BooleanArray(points.size)
        fun quietAt(p: P): Boolean = quiet[points.indices.minBy { hypot(points[it].x - p.x, points[it].y - p.y) }]

        /** I tratti dove vale [yes], colmando i vuoti più corti di [gap] passi. */
        fun runs(gap: Int, yes: (Int) -> Boolean): List<IntRange> {
            val out = ArrayList<IntRange>()
            for (i in points.indices) if (yes(i)) {
                val last = out.lastOrNull()
                if (last != null && i - last.last <= gap + 1) out[out.size - 1] = last.first..i else out.add(i..i)
            }
            return out
        }
    }

    companion object {
        private const val KY = 111_320.0
        private const val STEP_M = 3.0
        private const val CELL_M = 40.0
        /** Fin dove una corsia sta "di fianco": strada, marciapiede o aiuola, e i posti auto. */
        private const val BESIDE_M = 16.0
        private const val CLOSE_M = 5.0
        /** Coseno dell'angolo tra due strade parallele: 12 gradi. */
        private const val PARALLEL = 0.978
        private const val SHORTEST_M = 24.0
        private const val GAP_M = 12.0
        /** Quanto si allunga una corsia riconosciuta, per arrivare all'incrocio dopo. */
        private const val STRETCH_M = 45.0
        /** Lunghezza massima dei passaggi tra la strada e la corsia. */
        private const val LINK_M = 32.0
        private const val TOUCH_M = 2.0
        private const val STUMP_M = 7.0
        /** Quanta parte di un viale deve stare nel parco, e ogni quanti metri si guarda. */
        private const val WALK_INSIDE = 0.9
        private const val WALK_STEP_M = 10.0
        /** Quanto può distare un punto dalla stessa stradina letta la volta prima. */
        private const val SAME_M = 0.5

        /**
         * [seen]: se un punto si vedeva già nel disegno di [before]. Lì vale la scelta di prima: con i riquadri che arrivano strada facendo si
         * sceglierebbe magari meglio, ma una stradina che cambia larghezza e colore sotto gli occhi è peggio.
         */
        fun of(tiles: Set<RoadTile>, before: Lanes?, seen: (LL) -> Boolean = { false }): Lanes {
            if (before != null && before.tiles == tiles) return before
            val paved = WholeRoads.of(tiles)
            val country = WholeRoads.of(tiles) { it.tracks }
            val origin = (paved.firstOrNull() ?: country.firstOrNull())?.points?.first() ?: return Lanes(tiles, paved)
            val kx = KY * cos(Math.toRadians(origin.lat))
            fun xy(p: LL) = P((p.lon - origin.lon) * kx, (p.lat - origin.lat) * KY)
            val names = Near()
            for (t in tiles) for (n in t.names) names.add(n.points.map(::xy))
            fun named(p: P) = names.at(p).any { it.distance(p) < TOUCH_M }
            fun halves(r: DrawnRoad) = r.points.map(::xy).zipWithNext { a, b -> P((a.x + b.x) / 2, (a.y + b.y) / 2) }
            val parks = tiles.flatMap { t -> t.greens.filter { it.park } }
            val dashed = Near()
            for (r in before?.tracks.orEmpty()) if (r.points.any(seen)) dashed.add(r.points.map(::xy))
            /**
             * Un viale sterrato dentro a un parco di città: ha un nome, ma è per chi va a piedi, e largo come una via sembrerebbe una strada in più. Deve starci
             * quasi tutto: una strada di campagna che attraversa un parco porta da un'altra parte.
             */
            fun walk(r: DrawnRoad): Boolean {
                if (r.size != RoadWidths.TRACK || parks.isEmpty()) return false
                val points = r.points.zipWithNext().flatMap { (a, b) ->
                    val n = max(1, (xy(a).let { p -> xy(b).let { q -> hypot(q.x - p.x, q.y - p.y) } } / WALK_STEP_M).toInt())
                    (0 until n).map { k -> LL(a.lat + (b.lat - a.lat) * (k + 0.5) / n, a.lon + (b.lon - a.lon) * (k + 0.5) / n) }
                }
                // Con un riquadro in più il viale può allungarsi: quello che si vedeva resta com'era.
                val shown = points.filter(seen)
                if (before != null && shown.isNotEmpty()) return shown.count { p -> xy(p).let { q -> dashed.at(q).any { it.distance(q) < SAME_M } } } * 2 > shown.size
                return points.count { p -> parks.any { p in it } } >= points.size * WALK_INSIDE
            }
            // Una strada di campagna con il suo nome è una via come le altre: chi guida la conta, e le indicazioni la chiamano per nome.
            val (known, others) = country.partition { r -> halves(r).let { l -> l.count(::named) * 2 >= l.size } && !walk(r) }
            val (narrow, tracks) = others.partition { it.size == RoadWidths.SERVICE }
            val whole = paved + known.map { it.street() } + narrow
            fun back(p: P) = LL(origin.lat + p.y / KY, origin.lon + p.x / kx)
            val old = Near()
            for (r in before?.chosen.orEmpty()) if (r.points.any(seen)) old.add(r.points.map(::xy), r.quiet)
            /** La scelta di prima dove passa [p]: null se non si vedeva. */
            fun was(p: P) = if (before != null && seen(back(p))) old.at(p).minByOrNull { it.distance(p) }?.takeIf { it.distance(p) < SAME_M }?.let { it.of as Boolean } else null
            // Chiusa non vuol dire stretta: con il suo nome una via resta larga come le altre della sua classe. Senza nome è un accesso privato,
            // sottile come le corsie dei parcheggi.
            val all = withoutStumps(whole, ::xy, ::back).map { r ->
                if (!r.closed) return@map r
                val halves = halves(r)
                val votes = halves.mapNotNull(::was)
                val quiet = if (votes.isEmpty()) r.quiet && halves.none(::named) else votes.count { it } * 2 > votes.size
                r.along(r.points, quiet, if (quiet) RoadWidths.SERVICE else r.size)
            }
            val streets = Near()
            for (r in all) if (r.size >= RoadWidths.STREET && !r.tunnel && !r.bridge) streets.add(r.points.map(::xy))
            fun unknown(r: DrawnRoad) = r.size == RoadWidths.SERVICE && !r.quiet && !r.closed && !r.tunnel && !r.bridge
            val lanes = all.filter(::unknown).map { Lane(it, it.points.map(::xy)) }

            // Dove una stradina tocca o attraversa una strada (il punto in comune può mancare: chi fa i riquadri toglie quelli in linea retta).
            val doors = Near()
            for (l in lanes) for (p in l.points) if (streets.at(p).any { it.distance(p) < TOUCH_M }) doors.add(listOf(p, P(p.x + 0.1, p.y)))
            val every = Near()
            for (l in lanes) every.add(l.points, l)
            val found = Near()
            for (l in lanes) {
                if (l.points.size < 2) continue
                val middle = l.points[l.points.size / 2]
                if (named(middle)) continue
                for (run in l.runs((GAP_M / STEP_M).toInt()) { i -> beside(l.points, i, streets) }) {
                    if ((run.last - run.first) * STEP_M < SHORTEST_M) continue
                    if (run.none { i -> doors.at(l.points[i]).any { it.distance(l.points[i]) < BESIDE_M } }) continue
                    // Cambia aspetto solo a un incrocio o in fondo, mai a metà di un tratto senza niente attorno.
                    val stops = l.points.indices.filter { i -> i == 0 || i == l.points.size - 1 || crossing(l, l.points[i], streets, every) }
                    val from = stops.lastOrNull { it <= run.first && (run.first - it) * STEP_M <= STRETCH_M } ?: stops.first { it >= run.first }
                    val to = stops.firstOrNull { it >= run.last && (it - run.last) * STEP_M <= STRETCH_M } ?: stops.last { it <= run.last }
                    if ((to - from) * STEP_M < SHORTEST_M || goesOn(l, from, to, streets, every)) continue
                    for (i in from..to) l.quiet[i] = true
                    found.add(l.points.subList(from, to + 1))
                }
            }
            for (r in all) if (r.quiet && r.size == RoadWidths.SERVICE) found.add(r.points.map(::xy))
            // I passaggi corti tra la strada e la corsia sono fatti come lei, se non portano anche da un'altra parte.
            repeat(2) {
                for (l in lanes) for (run in l.runs(0) { !l.quiet[it] }) {
                    if ((run.last - run.first) * STEP_M > LINK_M) continue
                    val piece = l.points.subList(run.first, run.last + 1)
                    if (piece.any { p -> every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M && !(it.of as Lane).quietAt(p) } }) continue
                    if (piece.none { p -> found.at(p).any { it.distance(p) < TOUCH_M } }) continue
                    for (i in run) l.quiet[i] = true
                    found.add(piece)
                }
            }
            if (before != null) for (l in lanes) keep(l, ::was) { p -> crossing(l, p, streets, every) }
            val chosen = lanes.flatMap { l -> split(l, ::back) }
            return Lanes(tiles, Ramps.slim(all.filterNot(::unknown) + chosen), chosen + all.filter { it.closed }, tracks)
        }

        /** Da un incrocio all'altro, la scelta di prima ([was], null dove non si vedeva) al posto di quella di adesso. */
        private fun keep(l: Lane, was: (P) -> Boolean?, crossing: (P) -> Boolean) {
            val old = l.points.map(was)
            if (l.points.indices.all { old[it] == null || old[it] == l.quiet[it] }) return
            val stops = l.points.indices.filter { i -> i == 0 || i == l.points.size - 1 || crossing(l.points[i]) }
            val pieces = stops.zipWithNext { a, b ->
                // Gli estremi sono di tutti e due i tratti che si incontrano lì.
                val inside = if (b - a > 1) a + 1 until b else a..b
                val votes = inside.mapNotNull { old[it] }
                (a..b) to if (votes.isEmpty()) inside.all { l.quiet[it] } else votes.count { it } * 2 > votes.size
            }
            l.quiet.fill(false)
            for ((run, quiet) in pieces) if (quiet) l.quiet.fill(true, run.first, run.last + 1)
        }

        /** Le stradine senza i monconi di pochi metri che a volte, nei dati, avanzano oltre l'ultimo incrocio: disegnati sembrano gobbe. */
        private fun withoutStumps(roads: List<DrawnRoad>, xy: (LL) -> P, back: (P) -> LL): List<DrawnRoad> {
            val every = Near()
            val lines = roads.map { r -> r.points.map(xy).also { if (!r.tunnel) every.add(it, r) } }
            return roads.zip(lines) { r, line ->
                if (r.size != RoadWidths.SERVICE || r.tunnel || r.bridge) return@zip r
                fun met(p: P) = every.at(p).filter { it.of !== r }.minOfOrNull { it.distance(p) } ?: Double.MAX_VALUE
                fun clean(l: List<P>): List<P> {
                    if (met(l[0]) < TOUCH_M) return l
                    var best = TOUCH_M
                    var cut: List<P>? = null
                    var gone = 0.0
                    for (i in 1 until l.size) {
                        val a = l[i - 1]; val b = l[i]
                        val length = hypot(b.x - a.x, b.y - a.y)
                        var m = 0.0
                        while (m < length && gone + m <= STUMP_M) {
                            val p = P(a.x + (b.x - a.x) * m / length, a.y + (b.y - a.y) * m / length)
                            val d = met(p)
                            if (d < best) { best = d; cut = listOf(p) + l.subList(i, l.size) }
                            m += 0.25
                        }
                        gone += length
                        if (gone > STUMP_M) break
                    }
                    return if (gone > STUMP_M && cut != null) cut else l
                }
                val left = clean(clean(line).reversed()).reversed()
                if (left.size == line.size && left.first() === line.first() && left.last() === line.last()) r else r.along(left.map(back))
            }
        }

        /**
         * Se il tratto [from]..[to] fa parte di una stradina che porta altrove: accompagna la strada per un po' e poi se ne va. Una corsia di
         * parcheggio invece finisce lì accanto, oppure torna sulla strada da tutte e due le parti.
         */
        private fun goesOn(l: Lane, from: Int, to: Int, streets: Near, every: Near): Boolean {
            var on = false
            for (i in listOf(from, to)) {
                val p = l.points[i]
                if (streets.at(p).any { it.distance(p) < TOUCH_M }) continue
                val inside = i != 0 && i != l.points.size - 1
                if (inside || every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M }) on = true else return false
            }
            return on
        }

        /** Se in [p] la stradina [l] incontra una strada o un'altra stradina. */
        private fun crossing(l: Lane, p: P, streets: Near, every: Near) =
            streets.at(p).any { it.distance(p) < TOUCH_M } || every.at(p).any { it.of !== l && it.distance(p) < TOUCH_M }

        private fun beside(points: List<P>, i: Int, streets: Near): Boolean {
            val a = points[max(0, i - 1)]; val b = points[min(points.size - 1, i + 1)]
            val l = hypot(b.x - a.x, b.y - a.y)
            if (l < 0.1) return false
            val p = points[i]
            return streets.at(p).any { s -> s.ahead(p) in -STEP_M..s.length + STEP_M && s.aside(p) in CLOSE_M..BESIDE_M && abs((b.x - a.x) * s.ux + (b.y - a.y) * s.uy) / l > PARALLEL }
        }

        /** La stradina divisa dove comincia e dove finisce la corsia di parcheggio. */
        private fun split(l: Lane, back: (P) -> LL): List<DrawnRoad> {
            val out = ArrayList<DrawnRoad>()
            var from = 0
            for (i in 1..l.points.size) if (i == l.points.size || l.quiet[i] != l.quiet[from]) {
                val to = min(i, l.points.size - 1)
                if (to > from) out.add(l.road.along(l.part(from, to).map(back), l.quiet[from]))
                from = i
            }
            return out
        }
    }
}
