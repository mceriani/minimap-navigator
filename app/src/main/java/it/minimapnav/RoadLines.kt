package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Le linee delle strade, prima di dar loro una larghezza. Nei dati sono punti uniti da segmenti dritti, al centro di ogni carreggiata. Qui:
 *  - le curve tornano curve, passando per gli stessi punti;
 *  - un anello è a senso unico anche se i dati non lo dicono: ha la larghezza di una carreggiata, non di una strada intera;
 *  - due carreggiate divise restano divise: se larghe come le disegniamo si toccherebbero, si scostano tutte e due di quel poco che serve. La
 *    larghezza non cambia. Vale per tutto il tratto, ponti compresi: qui non si guarda che tipo di strada è, solo dove sono le due linee.
 *  - un'isola vera, con le strade tutte attorno, resta visibile: se le strade larghe la coprirebbero, le fanno posto come sopra.
 * Il viaggio segue la strada su cui sta (vedi [onto]).
 */
class RoadLines private constructor(val roads: List<DrawnRoad>, /** La mezzeria tra due carreggiate divise: lì in mezzo resta sempre terreno. */ val between: List<List<LL>>,
                                    /** Righe fitte dentro alle isole piccole: anche lì resta terreno, dove non c'è una strada. */ val islands: List<List<LL>>,
                                    private val kx: Double, private val moved: Map<Long, List<Step>>,
                                    /** Gli sterrati da tratteggiare: anche loro fanno posto alle strade che hanno accanto. */ val tracks: List<DrawnRoad> = emptyList()) {
    private class P(val x: Double, val y: Double)
    /** Un pezzetto di strada, da [a] a [b] nei dati, e di quanto si sono spostati i suoi due capi. */
    private class Step(val a: P, val b: P, val da: P, val db: P)

    /** La linea del viaggio, spostata come la strada che ha sotto. */
    fun onto(line: TripLine): TripLine = if (moved.isEmpty()) line else line.moved(::shift)

    /** Un punto di una strada dei dati che lì va verso [bearing] (radianti, 0 = nord), o al contrario: dov'è la strada disegnata. */
    fun onto(p: LL, bearing: Double): LL = shift(p, Geo.move(p.lat, p.lon, bearing, 1.0).let { LL(it.first, it.second) })?.let { LL(p.lat + it.lat, p.lon + it.lon) } ?: p

    /** Di quanto si è spostata, in gradi, la strada che passa da [p] verso [q]. Niente se lì non c'è una strada che si è spostata. */
    private fun shift(p: LL, q: LL): LL? {
        val x = p.lon * kx; val y = p.lat * KY
        val dx = q.lon * kx - x; val dy = q.lat * KY - y
        val l = sqrt(dx * dx + dy * dy)
        var best = UNDER_M
        var out: LL? = null
        for (s in moved[key(floor(x / CELL_M).toInt(), floor(y / CELL_M).toInt())].orEmpty()) {
            val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
            val m = sqrt(ex * ex + ey * ey)
            if (m < 0.01 || l > 0.01 && abs(ex * dx + ey * dy) / m / l < 0.8) continue
            val t = (((x - s.a.x) * ex + (y - s.a.y) * ey) / m / m).coerceIn(0.0, 1.0)
            val d = sqrt((x - s.a.x - ex * t).let { it * it } + (y - s.a.y - ey * t).let { it * it })
            if (d < best) { best = d; out = LL((s.da.y + (s.db.y - s.da.y) * t) / KY, (s.da.x + (s.db.x - s.da.x) * t) / kx) }
        }
        return out
    }

    /** Un punto delle linee. Quello dove si incontrano più strade è uno solo, così restano attaccate. */
    private class Node(var x: Double, var y: Double) {
        /** Dov'era nei dati. */
        val dataX = x; val dataY = y
        var dx = 0.0; var dy = 0.0
        val near = ArrayList<Node>(2)
        var held = false
        /** Il suo posto negli elenchi di chi fa i conti. */
        var id = 0
        /** Di quanto si può scostare al massimo. */
        var most = MOST_M
        /** Il punto della rotonda dove questa strada si attacca, e la rotonda: può scorrere lungo di lei, non staccarsi. */
        var site = this
        var rail: MutableList<P>? = null
        /** Se la rotonda si è spostata tutta insieme, dov'è finito il punto dove lui si attaccava, e fin dove può scorrere da lì. */
        var tied: P? = null
        var slide = 0.0
        var sx = 0.0; var sy = 0.0
    }

    /** Una strada a passi corti. [half]: metà della larghezza disegnata. */
    private class Path(val road: DrawnRoad, val nodes: List<Node>, private val plain: Double, val level: Int) {
        /** Dove ci passa il viaggio, che si disegna più largo. */
        val ridden = BooleanArray(nodes.size)
        /** Di una rotonda: dove scorre chi si attacca. */
        var rail: MutableList<P>? = null
        fun half(i: Int, trip: Double) = if (ridden[i]) max(plain, trip) else plain
        fun along(i: Int): P { val a = nodes[max(0, i - 1)]; val b = nodes[min(nodes.size - 1, i + 1)]; val l = sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y)).coerceAtLeast(1e-9); return P((b.x - a.x) / l, (b.y - a.y) / l) }
    }

    companion object {
        private const val KY = 111_320.0
        private const val CELL_M = 32.0
        private const val STEP_M = 4.0
        /** Tra due ponti, quante volte lo spazio che si lascia tra due carreggiate ci sta ancora in soli bordi. */
        private const val SQUEEZE = 2.0
        /** Quanto spazio si lascia vedere tra due carreggiate, in punti dello schermo. */
        const val GAP_DP = 3.0
        /** Due sensi di marcia con le linee più lontane di così sono due carreggiate, a ogni ingrandimento: più vicine, può essere una riga dipinta. */
        private const val TWO_M = 5.8
        /** Autostrade e superstrade non hanno i due sensi divisi da una riga dipinta: se nei dati le linee sono due, in mezzo c'è sempre una barriera. */
        private const val FAST_TWO_M = 3.5
        /** In mezzo a due tratti divisi bastano queste, se il pezzo non è più lungo di così. */
        private const val DOUBT_M = 4.8
        private const val DOUBT_LONG_M = 200.0
        /** Di quanto si può scostare sempre una strada. Di più solo se serve a dividere due carreggiate vere, e per chi le corre di fianco. */
        private const val MOST_M = 5.5
        /** Coseno dell'angolo entro cui due strade corrono affiancate: 10 gradi. */
        private const val PARALLEL = 0.985
        /** Un ramo che si stacca: fino a una ventina di gradi. */
        private const val BRANCH = 0.94
        /** Coseno oltre cui una linea piega ed è una curva; sotto è un angolo vero. */
        private const val CURVE = 0.64
        /** Quanto può stare lontano il viaggio dalla strada dei dati. */
        private const val UNDER_M = 5.0
        /** Fino a quanto spazio in più si segna che due carreggiate sono divise: oltre, il terreno in mezzo resta da solo. */
        private const val WIDE_M = 8.0
        /** Quanto prima dell'altra può cominciare il ponte di una carreggiata. */
        private const val RISE_M = 40.0
        /** Un ponte più lungo di così è un viadotto: la strada che gli corre accanto più in basso non è la sua. */
        private const val SHORT_M = 150.0
        /** Da che distanza in poi, rispetto a quella che serve, due strade a piani diversi sono una di fianco all'altra. */
        private const val BESIDE = 0.7
        /** Di quanto un punto dei dati può stare lontano dalla curva vera, e quanti giri servono per togliere gli spigoli. */
        private const val ROUND_M = 1.2
        /** Di quanto una curva può gonfiarsi rispetto al lato dritto dei dati, da ognuno dei due capi. */
        private const val SWELL_M = 0.8
        private const val ROUND_PASSES = 40
        private const val CIRCLE_M = 2.5
        private const val THIN_M = 0.04
        private const val ROUND = 0.9
        private const val RING_MAX_M = 700.0
        /** Il raggio che deve restare visibile di un'isola, in punti dello schermo. */
        private const val ISLAND_DP = 3.5
        /** Lo stesso per le isole tra le stradine, che non si allargano. */
        private const val SEEN_DP = 0.5
        /** Il giro più lungo attorno a un'isola: quelle più grandi si vedono da sole. */
        private const val ISLAND_ROUND_M = 240.0
        /** Quanto deve essere grande davvero un'isola, come raggio: sotto è solo il modo in cui i dati uniscono due linee. */
        private const val ISLAND_REAL_M = 1.5
        /** Fin dove si vedono le punte di un'isola, rispetto al suo raggio. */
        private const val ISLAND_SEEN = 2.5
        private const val ROW_M = 0.4
        private const val ROUNDS = 14
        private const val PASSES = 24
        /** Quanto piano torna al suo posto chi si stacca: una quarantina di metri. */
        private const val BACK = 0.996
        private const val OVER = 1.7
        private const val SWEEPS = 8
        private const val PUSHED_M = 0.05
        /** Quanta parte dello spazio può mancare perché due carreggiate si vedano ancora divise; quanti passi durano un'interruzione o un pezzo che non contano. */
        private const val CLOSED = 0.6
        private const val SHORT_CLOSED = 12
        /** In quanti passi, al massimo, uno spartitraffico si chiude a punta. */
        private const val POINT = 20
        private const val SHORT_OPEN = 12
        /** Fuori da una piega le due carreggiate non sono una davanti all'altra per qualche metro. */
        private const val WEDGE_M = 3.0
        /** Fino a quanto dalla linea di una strada il capo di un'altra le è attaccato. */
        private const val WELD_M = 1.0
        /** Entro quanto dal centro di una strada il capo di una stradina è attaccato a lei: arrotondando una curva la strada se ne allontana un poco. */
        private const val TOUCH_M = 2.5
        /** In quanti metri una galleria torna al suo posto, se la strada all'imbocco si è scostata. */
        private const val TUNNEL_BACK_M = 80.0
        private const val TUNNEL_STEP_M = 8.0
        /** Tra due ponti così vicini la strada resta in alto. */
        private const val DECK_M = 40.0
        /** Metà di una carreggiata vera. */
        private const val LANE_HALF_M = 3.75
        private const val SAME_M = 0.25
        private const val EXACT_M = 0.02
        private const val LINK_M = 90.0
        private const val TRIES = 4
        /** Quanto vicino alla mezzeria, e quanto nello stesso verso, un vialetto è dentro allo spartitraffico. */
        private const val AMID_M = 4.0
        private const val AMID_ALONG = 0.9
        /** Quanto lontano dalla mezzeria può stare un vialetto che passa sotto una carreggiata, e quanto manca al bordo quando sta per spuntare. */
        private const val BESIDE_M = 8.0
        private const val PEEK_M = 0.5
        private const val HOPS = 3
        /** Le stradine accanto alle strade (vedi [uncover]): di quanto si scostano al massimo, e di quanto per ogni metro da dove sono ferme. */
        private const val LANE_MOST_M = 16.0
        private const val LANE_LEAN = 0.35
        /** Si scosta quella di cui, per almeno questi metri, si vedrebbe meno di così. */
        private const val LANE_SEEN = 0.6
        private const val LANE_HIDDEN_M = 12.0
        private const val LANE_JOINS_M = 2.0
        private const val LANE_PASSES = 6
        /** Per quanti passi una mezzeria può tirare dritto. */
        private const val SKIPPED = 8
        /** Entro quanti passi oltre il capo di uno spartitraffico si guarda se c'è un incrocio. */
        private const val AHEAD = 10
        /** Una rampa che in [TURN_M] metri piega più di 40 gradi svolta. */
        private const val TURN = 0.77
        private const val TURN_M = 15.0
        private const val TURN_LEAN_M = 10.0
        /** Quanto spazio deve restare almeno accanto a lei, in metri. Da lontano il solito è già di più, e altro ancora la porterebbe dove non passa. */
        private const val SLIM_ROOM_M = 5.0
        /** Di quanto si scosta al massimo: ai capi niente, poi sempre di più per questi metri, così resta una curva sola. */
        private const val SLIM_MOST_M = 20.0
        private const val MERGE_LONG_M = 120.0
        private const val CLIMB_LONG_M = 24.0
        /** E chi le sta accanto, che le fa posto. */
        private const val ROAD_MOST_M = 9.0
        /** Quanto un viadotto può sporgere sulla strada a terra che gli corre accanto, in metri. */
        private const val COVER_M = 4.0
        /** Quanta strada, su tutta la sua larghezza, deve spuntare da sotto a un viadotto perché si faccia in modo di vederla. */
        private const val PEEPS = 0.2
        /** Di quanto si può spostare una rotonda perché il viadotto accanto non la copra più di quanto fa davvero. */
        private const val ROUNDABOUT_M = 14.0
        /** Da che parte del suo diametro in su lo spostamento di una rotonda è tanto. */
        private const val FAR = 0.25
        /** Quanto può scorrere lungo di lei una strada che ci arriva, come parte del suo diametro. */
        private const val SLIDE = 0.2
        /** L'isola di una rotonda non si disegna mai più piccola di questa parte del suo raggio. */
        private const val ISLE = 0.52
        /** Fino a questo diametro l'isola si fa vedere tutta, e con lei questi metri di strada dall'altra parte. */
        private const val ISLE_WHOLE_M = 12.0
        private const val ISLE_ROAD_M = 3.0
        /** Quanta isola deve restare in vista, e quanto ne copre ancora il bordo del viadotto. */
        private const val ISLE_M = 8.0
        private const val EDGE_M = 1.5
        /** Coseno sotto cui una strada incrocia l'altra, e non le corre accanto. */
        private const val CROSSED = 0.7
        /** Quanto spazio deve mancare perché una carreggiata si scosti anche per l'altra. */
        private const val MISSING_M = 0.3
        /** Di quanto può cambiare per ogni metro di strada il limite dello spostamento, e fin dove si guarda, in passi. */
        private const val EASE = 0.08
        private const val EASE_STEPS = 12
        private const val SAME_WAY = 0.8
        /** In quanti metri, al massimo, una strada divisa attraversa un incrocio, e quanto deve tirare dritto. */
        private const val CROSS_M = 50.0
        private const val STRAIGHT = 0.94
        private const val SQUEEZED_M = 1.5
        /** Quanti metri di strada servono per ogni metro di cui una carreggiata si scosta. */
        private const val BELLY = 35.0
        /** Fino a quanta parte della distanza che serve una linea accanto è ancora la stessa strada. */
        private const val INSIDE = 0.4
        /** Per quanti metri una via deve correre accanto a una strada più grande per non essere solo un ramo che se ne stacca. */
        private const val SLIM_LONG_M = 50.0
        /** Coseno dell'angolo oltre cui due strade si incrociano, e non corrono insieme: 40 gradi. */
        private const val CROSSING = 0.766

        private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        private fun level(r: DrawnRoad) = if (r.tunnel) 0 else if (r.layer == 0 && r.bridge) 1 else r.layer
        /** Un passaggio corto si disegna come il resto della strada (vedi [RoadShapes]): se restasse indietro, la strada farebbe una gobba. */
        private fun passage(r: DrawnRoad) = !r.ramp && r.points.zipWithNext { a, b -> Geo.distance(a.lat, a.lon, b.lat, b.lon) }.sum() < RoadShapes.PASSAGE_MAX_M
        private fun smooth(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

        /** Le strade come sono nei dati. */
        fun still(all: List<DrawnRoad>) = RoadLines(all, emptyList(), emptyList(), KY, emptyMap())

        /** [around] e [reachM]: dove guardare; più in là le strade restano come nei dati. */
        fun of(all: List<DrawnRoad>, around: LL, reachM: Double, zoom: Double, trip: List<LL> = emptyList(), tracks: List<DrawnRoad> = emptyList()): RoadLines {
            val kx = KY * cos(Math.toRadians(Math.round(around.lat * 2) / 2.0))
            val mpd = Geo.metersPerDp(zoom, around.lat)
            val cx = around.lon * kx; val cy = around.lat * KY
            fun near(r: DrawnRoad): Boolean {
                val p = r.points
                return p.maxOf { it.lon * kx } > cx - reachM && p.minOf { it.lon * kx } < cx + reachM && p.maxOf { it.lat * KY } > cy - reachM && p.minOf { it.lat * KY } < cy + reachM
            }
            val (roads, far) = decked(all) { max(0.0, RoadWidths.drawn(it, zoom) * mpd / 2 - LANE_HALF_M) + RoadWidths.edge(zoom) / 2 * mpd }.partition { it.size >= RoadWidths.STREET && (!it.tunnel || passage(it)) && near(it) }
            val rings = roads.map { it.half || ring(it, kx) }
            val shaped = roads.mapIndexed { i, r -> if (rings[i] == r.half) r else r.oneWay() }
            val alleys = far.filter { !it.tunnel && near(it) }
            val round = curved(shaped, kx)
            val straight = touching(alleys.map { r -> r.points.map { P(it.lon * kx, it.lat * KY) } }, alleys, round, shaped)
            val curves = welded(round, shaped, straight, alleys)
            // Anche tra loro: se una comincia a metà dell'altra, senza un punto in comune lo spazio che chiudono non si riconosce.
            val joined = welded(straight, alleys, emptyList(), emptyList())

            // Le stradine si attaccano alle altre: se la strada si scosta, il loro capo la segue.
            val nodes = HashMap<Long, ArrayList<Node>>()
            val floors = HashMap<Node, Int>()
            fun node(x: Double, y: Double, level: Int): Node {
                val i = Math.round(x * 4).toInt(); val j = Math.round(y * 4).toInt()
                // Due punti quasi uguali sono lo stesso punto, anche in due caselle vicine. Non se una strada passa sopra l'altra: lì solo se è proprio quello.
                for (a in i - 1..i + 1) for (b in j - 1..j + 1) nodes[key(a, b)]?.forEach { if (max(abs(it.x - x), abs(it.y - y)) < if (floors[it] == level) SAME_M else EXACT_M) return it }
                return Node(x, y).also { nodes.getOrPut(key(i, j)) { ArrayList(1) }.add(it); floors[it] = level }
            }
            val rounds = HashMap<Node, MutableList<P>>()
            fun path(r: DrawnRoad, pts: List<P>): Path {
                val closed = closed(pts)
                val out = ArrayList<Node>()
                for ((i, p) in pts.withIndex()) {
                    if (i > 0) {
                        val a = pts[i - 1]
                        val n = ceil(sqrt((p.x - a.x) * (p.x - a.x) + (p.y - a.y) * (p.y - a.y)) / STEP_M).toInt()
                        for (k in 1 until n) out.add(Node(a.x + (p.x - a.x) * k / n, a.y + (p.y - a.y) * k / n))
                    }
                    val end = i == 0 || i == pts.size - 1
                    val n = node(p.x, p.y, level(r))
                    val along = if (end && !closed) rounds[n] else null
                    if (along != null) out.add(Node(p.x, p.y).also { it.site = n; it.rail = along }) else if (out.lastOrNull() !== n) out.add(n)
                }
                out.zipWithNext { a, b -> a.near.add(b); b.near.add(a) }
                return Path(r, out, RoadWidths.drawn(r, zoom) * mpd / 2, level(r))
            }
            for ((i, l) in curves.withIndex()) if (closed(l)) l.toMutableList().let { rail -> for (p in l) rounds[node(p.x, p.y, level(shaped[i]))] = rail }
            val paths = shaped.mapIndexed { i, r -> path(r, curves[i]) }
            val lanes = alleys.withIndex().associate { (i, r) -> r to path(r, joined[i]) }
            round(paths, rounds)
            val under = HashMap<Long, ArrayList<P>>()
            for (p in DemoRoute.steps(trip, STEP_M)) P(p.first.lon * kx, p.first.lat * KY).let { under.getOrPut(key(floor(it.x / CELL_M).toInt(), floor(it.y / CELL_M).toInt())) { ArrayList() }.add(it) }
            fun onTrip(n: Node): Boolean {
                for (x in floor((n.x - UNDER_M) / CELL_M).toInt()..floor((n.x + UNDER_M) / CELL_M).toInt()) for (y in floor((n.y - UNDER_M) / CELL_M).toInt()..floor((n.y + UNDER_M) / CELL_M).toInt())
                    if (under[key(x, y)].orEmpty().any { (it.x - n.x) * (it.x - n.x) + (it.y - n.y) * (it.y - n.y) < STEP_M * STEP_M / 2 + 0.5 }) return true
                return false
            }
            if (under.isNotEmpty()) for (p in paths) {
                for (i in p.nodes.indices) p.ridden[i] = onTrip(p.nodes[i])
                // Una strada che il viaggio attraversa soltanto non è la sua.
                for (i in p.nodes.indices) if (p.ridden[i] && listOf(i - 1, i + 1).none { p.ridden.getOrElse(it) { false } }) p.ridden[i] = false
            }
            val (between, islands) = divide(paths, RoadWidths.ridden.at(zoom) * mpd / 2, nodes.values.flatten() + paths.flatMap { it.nodes } + lanes.values.flatMap { it.nodes }, GAP_DP * mpd, ISLAND_DP * mpd, lanes.values, SEEN_DP * mpd)

            // Gli sterrati si aggiungono adesso, con le strade già al loro posto: di quelle seguono solo i capi.
            val beaten = tracks.filter { !it.tunnel && near(it) }.let { l -> l.zip(welded(l.map { r -> r.points.map { P(it.lon * kx, it.lat * KY) } }, l, emptyList(), emptyList())) { r, pts -> r to path(r, pts) } }.toMap()
            uncover(lanes.values.filter { it.road.size == RoadWidths.SERVICE } + beaten.values, paths, RoadWidths.ridden.at(zoom) * mpd / 2, RoadWidths.edge(zoom) / 2 * mpd, DemoRoute.steps(trip, STEP_M).map { Node(it.first.lon * kx, it.first.lat * KY) }, ::onTrip)

            val moved = HashMap<Long, ArrayList<Step>>()
            fun points(p: Path, from: List<LL>): List<LL> = if (p.nodes.all { abs(it.x + it.dx - it.dataX) + abs(it.y + it.dy - it.dataY) < 0.02 } && from.size == p.nodes.size) from else
                thin(p.nodes).map { LL((it.y + it.dy) / KY, (it.x + it.dx) / kx) }
            fun moves(s: Step) {
                val a = s.a; val b = s.b
                for (x in floor((min(a.x, b.x) - UNDER_M) / CELL_M).toInt()..floor((max(a.x, b.x) + UNDER_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - UNDER_M) / CELL_M).toInt()..floor((max(a.y, b.y) + UNDER_M) / CELL_M).toInt()) moved.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
            for (p in paths) p.nodes.zipWithNext { a, b ->
                moves(Step(P(a.dataX, a.dataY), P(b.dataX, b.dataY), P(a.x + a.dx - a.dataX, a.y + a.dy - a.dataY), P(b.x + b.dx - b.dataX, b.y + b.dy - b.dataY)))
            }
            val clear = clear(lanes.values, paths, between)
            // Una galleria comincia dove finisce la sua strada: se quella si è scostata il suo capo la segue, e poi torna piano al suo posto.
            val mouths = HashMap<Long, ArrayList<Node>>()
            for (p in paths) for (n in listOf(p.nodes.first(), p.nodes.last())) mouths.getOrPut(key(Math.round(n.dataX).toInt(), Math.round(n.dataY).toInt())) { ArrayList(2) }.add(n)
            fun tunnel(r: DrawnRoad): DrawnRoad {
                val pts = r.points.map { P(it.lon * kx, it.lat * KY) }
                fun shift(p: P): P? {
                    val i = Math.round(p.x).toInt(); val j = Math.round(p.y).toInt()
                    var best: Node? = null; var d = WELD_M
                    for (a in i - 1..i + 1) for (b in j - 1..j + 1) for (n in mouths[key(a, b)].orEmpty()) dist(P(n.dataX, n.dataY), p).let { if (it < d) { d = it; best = n } }
                    return best?.let { P(it.x + it.dx - it.dataX, it.y + it.dy - it.dataY) }?.takeIf { abs(it.x) + abs(it.y) > 0.02 }
                }
                val from = shift(pts.first()); val to = shift(pts.last())
                if (from == null && to == null) return r
                val long = pts.zipWithNext(::dist).sum()
                val back = min(long, TUNNEL_BACK_M)
                val out = ArrayList<LL>()
                var last: Pair<P, P>? = null
                var at = 0.0
                for ((i, p) in pts.withIndex()) {
                    val a = if (i == 0) p else pts[i - 1]
                    val l = dist(a, p)
                    val n = if (i == 0) 1 else ceil(l / TUNNEL_STEP_M).toInt().coerceAtLeast(1)
                    for (k in 1..n) {
                        val t = k.toDouble() / n; val m = at + l * t
                        val u = smooth(1 - m / back); val v = smooth(1 - (long - m) / back)
                        val q = P(a.x + (p.x - a.x) * t, a.y + (p.y - a.y) * t)
                        val d = P((from?.x ?: 0.0) * u + (to?.x ?: 0.0) * v, (from?.y ?: 0.0) * u + (to?.y ?: 0.0) * v)
                        out.add(LL((q.y + d.y) / KY, (q.x + d.x) / kx))
                        // Anche il viaggio ci passa dentro.
                        last?.let { (o, e) -> moves(Step(o, q, e, d)) }
                        last = q to d
                    }
                    at += l
                }
                return r.along(out)
            }
            // Un pezzetto più corto della distanza a cui due punti sono lo stesso resta con un punto solo: non è una linea, e non c'è niente da disegnare.
            return RoadLines((paths.map { it.road.along(points(it, emptyList())) } + far.flatMap { r ->
                val p = lanes[r] ?: return@flatMap listOf(if (r.tunnel && r.size >= RoadWidths.STREET && near(r)) tunnel(r) else r)
                clear[p]?.map { l -> r.along(thin(l).map { LL((it.y + it.dy) / KY, (it.x + it.dx) / kx) }) } ?: listOf(r.along(points(p, r.points)))
            }).filter { it.points.size > 1 },
                between.map { l -> l.map { LL(it.y / KY, it.x / kx) } }, islands.map { l -> l.map { LL(it.y / KY, it.x / kx) } }, kx, moved,
                tracks.map { r -> beaten[r]?.let { p -> r.along(points(p, r.points)) } ?: r })
        }

        /** Meno punti possibile, senza che la linea si sposti di più di [THIN_M]; quelli dove si attacca un'altra strada restano. */
        private fun thin(n: List<Node>): List<Node> {
            val keep = BooleanArray(n.size) { it == 0 || it == n.size - 1 || n[it].near.size > 2 }
            fun split(from: Int, to: Int) {
                if (to - from < 2) return
                val a = n[from]; val b = n[to]
                val ax = a.x + a.dx; val ay = a.y + a.dy
                val ex = b.x + b.dx - ax; val ey = b.y + b.dy - ay
                val l = sqrt(ex * ex + ey * ey)
                var most = THIN_M; var at = -1
                for (i in from + 1 until to) {
                    val x = n[i].x + n[i].dx - ax; val y = n[i].y + n[i].dy - ay
                    val d = if (l < 0.01) sqrt(x * x + y * y) else abs(ex * y - ey * x) / l
                    if (d > most) { most = d; at = i }
                }
                if (at > 0) { keep[at] = true; split(from, at); split(at, to) }
            }
            var last = 0
            for (i in 1 until n.size) if (keep[i]) { split(last, i); last = i }
            return n.filterIndexed { i, _ -> keep[i] }
        }

        /**
         * Tra due ponti della stessa strada, a pochi metri uno dall'altro, la strada non scende: è tutta in alto. Nei dati quel pezzetto è a terra
         * perché sotto non passa niente, ma alle larghezze disegnate la strada di sotto ci arriva, e sembrerebbe un incrocio. Per lo stesso motivo un
         * ponte va avanti un poco oltre i suoi capi: [more] è di quanto la strada disegnata è più larga di quella vera.
         */
        private fun decked(all: List<DrawnRoad>, more: (DrawnRoad) -> Double): List<DrawnRoad> {
            fun at(p: LL) = (Math.round(p.lat * 1e6) shl 32) xor (Math.round(p.lon * 1e6) and 0xffffffffL)
            val ends = HashMap<Long, ArrayList<DrawnRoad>>()
            for (r in all) if (r.size >= RoadWidths.STREET) for (p in listOf(r.points.first(), r.points.last())) ends.getOrPut(at(p)) { ArrayList(2) }.add(r)
            fun next(r: DrawnRoad, p: LL) = ends[at(p)].orEmpty().filter { it !== r }.singleOrNull()?.takeIf { it.size == r.size && it.ramp == r.ramp && it.half == r.half }
            return all.flatMap { r ->
                if (r.bridge || r.tunnel || r.size < RoadWidths.STREET) return@flatMap listOf(r)
                val a = next(r, r.points.first())?.takeIf { it.bridge }
                val b = next(r, r.points.last())?.takeIf { it.bridge }
                if (a == null && b == null) return@flatMap listOf(r)
                val long = r.points.zipWithNext { p, q -> Geo.distance(p.lat, p.lon, q.lat, q.lon) }.sum()
                if (a != null && b != null && a !== b && level(a) == level(b) && long < DECK_M) return@flatMap listOf(r.raised(a.layer))
                val m = more(r)
                if (long < m * 3) return@flatMap listOf(r)
                /** I primi [m] metri e il resto; null se prima c'è un incrocio. */
                fun cut(l: List<LL>): Pair<List<LL>, List<LL>>? {
                    var left = m
                    for (i in 1 until l.size) {
                        val d = Geo.distance(l[i - 1].lat, l[i - 1].lon, l[i].lat, l[i].lon)
                        if (d > left) {
                            val t = left / d
                            val p = LL(l[i - 1].lat + (l[i].lat - l[i - 1].lat) * t, l[i - 1].lon + (l[i].lon - l[i - 1].lon) * t)
                            return l.subList(0, i) + p to listOf(p) + l.subList(i, l.size)
                        }
                        if (ends[at(l[i])] != null) return null
                        left -= d
                    }
                    return null
                }
                val out = ArrayList<DrawnRoad>()
                var rest = r.points
                if (a != null) cut(rest)?.let { (high, low) -> out.add(r.along(high).raised(a.layer)); rest = low }
                if (b != null) cut(rest.asReversed())?.let { (high, low) -> out.add(r.along(high.reversed()).raised(b.layer)); rest = low.reversed() }
                out + r.along(rest)
            }
        }

        /** Una linea chiusa e tonda: una rotonda, che i dati non segnano a senso unico perché lo è sempre. */
        private fun ring(r: DrawnRoad, kx: Double): Boolean {
            val p = r.points
            if (p.size < 6 || Geo.distance(p.first().lat, p.first().lon, p.last().lat, p.last().lon) > 1) return false
            val long = p.zipWithNext { a, b -> Geo.distance(a.lat, a.lon, b.lat, b.lon) }.sum()
            val area = abs(p.zipWithNext { a, b -> (a.lon * b.lat - b.lon * a.lat) - p[0].lon * (b.lat - a.lat) + p[0].lat * (b.lon - a.lon) }.sum()) / 2 * kx * KY
            return long < RING_MAX_M && 4 * PI * area / (long * long) > ROUND
        }

        /** Ogni strada con le curve tonde. Anche dove una continua nell'altra: nei dati un ponte, o un anello, è diviso in più pezzi. */
        private fun curved(roads: List<DrawnRoad>, kx: Double): List<List<P>> {
            // Due punti quasi uguali diventano uno. In fondo resta l'ultimo: è lì che la strada dopo comincia, e se no si staccherebbero.
            val lines = roads.map { r -> r.points.map { P(it.lon * kx, it.lat * KY) }.let { l ->
                val far = l.indexOfLast { dist(it, l.last()) > 0.3 }
                l.filterIndexed { i, p -> i == 0 || (if (far < 0) dist(p, l[i - 1]) > 0.3 else i == l.size - 1 || i <= far && dist(p, l[i - 1]) > 0.3) }
            } }
            fun at(p: P) = key(Math.round(p.x * 4).toInt(), Math.round(p.y * 4).toInt())
            val ends = HashMap<Long, ArrayList<P>>()
            // I punti accanto a ogni incrocio: chi arriva da una strada cerca chi prosegue dritto.
            for (l in lines) if (l.size > 1) for ((i, p) in l.withIndex()) {
                val k = ends.getOrPut(at(p)) { ArrayList() }
                if (i > 0) k.add(l[i - 1])
                if (i < l.size - 1) k.add(l[i + 1])
            }
            return lines.map { l ->
                if (l.size < 2) return@map l
                fun on(p: P, from: P): P? = ends[at(p)].orEmpty().filter { it !== from && dist(it, from) > 0.3 && dist(it, p) > 0.3 }.maxByOrNull { cosine(from, p, it) }?.takeIf { cosine(from, p, it) > CURVE }
                /** Il punto di controllo accanto a [p], dalla parte di [side]: la direzione è quella media tra chi c'è prima e chi c'è dopo. */
                fun handle(before: P?, p: P, after: P?, towards: Boolean): P {
                    if (before == null || after == null || cosine(before, p, after) < CURVE) return p
                    val a = dist(before, p); val b = dist(p, after)
                    var x = (p.x - before.x) / a * b + (after.x - p.x) / b * a
                    var y = (p.y - before.y) / a * b + (after.y - p.y) / b * a
                    val m = sqrt(x * x + y * y).coerceAtLeast(1e-9)
                    val h = min(if (towards) b else a, 2 * min(a, b)) * 0.36 * (if (towards) 1 else -1)
                    x *= h / m; y *= h / m
                    return P(p.x + x, p.y + y)
                }
                val out = arrayListOf(l[0])
                for (i in 1 until l.size) {
                    val a = l[i - 1]; val b = l[i]
                    var c = handle(l.getOrNull(i - 2) ?: on(a, b), a, b, true)
                    var d = handle(a, b, l.getOrNull(i + 1) ?: on(b, a), false)
                    // Una curva vera si stacca poco dal suo lato dritto: su un lato lungo la linea resta dov'è nei dati.
                    fun off(p: P) = abs((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)) / dist(a, b)
                    fun closer(p: P, to: P): P = (SWELL_M / (off(p) * 0.45).coerceAtLeast(1e-9)).let { k -> if (k >= 1) p else P(to.x + (p.x - to.x) * k, to.y + (p.y - to.y) * k) }
                    c = closer(c, a); d = closer(d, b)
                    val n = max(1, ceil(dist(a, b) / STEP_M).toInt())
                    if (c !== a || d !== b) for (k in 1 until n) {
                        val t = k.toDouble() / n; val s = 1 - t
                        out.add(P(s * s * s * a.x + 3 * s * s * t * c.x + 3 * s * t * t * d.x + t * t * t * b.x, s * s * s * a.y + 3 * s * s * t * c.y + 3 * s * t * t * d.y + t * t * t * b.y))
                    }
                    out.add(b)
                }
                out
            }
        }
        /**
         * Nei dati una via può attaccarsi in mezzo a un tratto dritto, dove l'altra strada non ha un punto: se la strada si scostasse, lei resterebbe
         * indietro. Qui l'altra strada riceve il punto che manca.
         */
        private fun welded(curves: List<List<P>>, roads: List<DrawnRoad>, alleys: List<List<P>>, lanes: List<DrawnRoad>): List<List<P>> {
            class Side(val road: Int, val i: Int)
            val cells = HashMap<Long, ArrayList<Side>>()
            for ((r, l) in curves.withIndex()) for (i in 1 until l.size) {
                val a = l[i - 1]; val b = l[i]
                for (x in floor((min(a.x, b.x) - WELD_M) / CELL_M).toInt()..floor((max(a.x, b.x) + WELD_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - WELD_M) / CELL_M).toInt()..floor((max(a.y, b.y) + WELD_M) / CELL_M).toInt()) cells.getOrPut(key(x, y)) { ArrayList() }.add(Side(r, i))
            }
            val more = HashMap<Int, ArrayList<Triple<Int, Double, P>>>()
            fun weld(l: List<P>, self: Int, level: Int) {
                if (l.size < 2 || closed(l)) return
                for (p in listOf(l.first(), l.last())) {
                    var best = WELD_M
                    var to: Side? = null
                    var at = 0.0
                    for (s in cells[key(floor(p.x / CELL_M).toInt(), floor(p.y / CELL_M).toInt())].orEmpty()) {
                        if (s.road == self || level(roads[s.road]) != level) continue
                        val a = curves[s.road][s.i - 1]; val b = curves[s.road][s.i]
                        val ex = b.x - a.x; val ey = b.y - a.y
                        val m = ex * ex + ey * ey
                        if (m < 1e-6) continue
                        val t = ((p.x - a.x) * ex + (p.y - a.y) * ey) / m
                        // Se c'è già un punto lì vicino, si attaccano da soli. Ma se anche l'altra comincia lì, sono in due a doversi attaccare a una terza.
                        if (t * sqrt(m) < WELD_M / 4 || (1 - t) * sqrt(m) < WELD_M / 4) {
                            val inner = dist(p, a) < WELD_M / 4 && s.i > 1 || dist(p, b) < WELD_M / 4 && s.i < curves[s.road].size - 1
                            if (inner) { to = null; break }
                            continue
                        }
                        val d = dist(p, P(a.x + ex * t, a.y + ey * t))
                        if (d < best) { best = d; to = s; at = t }
                    }
                    to?.let { more.getOrPut(it.road) { ArrayList() }.add(Triple(it.i, at, p)) }
                }
            }
            for ((r, l) in curves.withIndex()) weld(l, r, level(roads[r]))
            for ((r, l) in alleys.withIndex()) weld(l, -1, level(lanes[r]))
            return curves.mapIndexed { r, l ->
                val new = more[r]?.groupBy { it.first } ?: return@mapIndexed l
                l.flatMapIndexed { i, p -> new[i].orEmpty().sortedBy { it.second }.map { it.third } + p }
            }
        }

        /**
         * I capi delle stradine, portati sulla linea della strada a cui si attaccano. Nei dati possono restarne a un metro o due: quando la strada si scosta
         * non la seguirebbero, e la loro punta spunterebbe dall'altra parte. Se in quel punto c'è un'altra stradina il capo resta con lei.
         */
        private fun touching(alleys: List<List<P>>, lanes: List<DrawnRoad>, curves: List<List<P>>, roads: List<DrawnRoad>): List<List<P>> {
            class Side(val road: Int, val a: P, val b: P)
            val cells = HashMap<Long, ArrayList<Side>>()
            for ((r, l) in curves.withIndex()) l.zipWithNext { a, b ->
                for (x in floor((min(a.x, b.x) - TOUCH_M) / CELL_M).toInt()..floor((max(a.x, b.x) + TOUCH_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - TOUCH_M) / CELL_M).toInt()..floor((max(a.y, b.y) + TOUCH_M) / CELL_M).toInt()) cells.getOrPut(key(x, y)) { ArrayList() }.add(Side(r, a, b))
            }
            val met = HashMap<Pair<Long, Long>, Int>()
            fun spot(p: P) = Math.round(p.x * 4) to Math.round(p.y * 4)
            for (l in alleys) for (p in l.map(::spot).distinct()) met.merge(p, 1, Int::plus)
            return alleys.mapIndexed { i, l ->
                if (l.size < 2 || closed(l)) return@mapIndexed l
                fun end(p: P): P {
                    if (met.getValue(spot(p)) > 1) return p
                    var best = TOUCH_M; var to = p
                    for (s in cells[key(floor(p.x / CELL_M).toInt(), floor(p.y / CELL_M).toInt())].orEmpty()) {
                        if (level(roads[s.road]) != level(lanes[i])) continue
                        val ex = s.b.x - s.a.x; val ey = s.b.y - s.a.y
                        val t = (((p.x - s.a.x) * ex + (p.y - s.a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                        val q = P(s.a.x + ex * t, s.a.y + ey * t).let { q -> if (dist(q, s.a) < WELD_M / 4) s.a else if (dist(q, s.b) < WELD_M / 4) s.b else q }
                        val d = dist(p, q)
                        if (d < best) { best = d; to = q }
                    }
                    return to
                }
                listOf(end(l.first())) + l.subList(1, l.size - 1) + end(l.last())
            }
        }

        private fun closed(l: List<P>) = l.size > 3 && dist(l.first(), l.last()) < 0.3
        private fun dist(a: P, b: P) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))
        private fun cosine(a: P, p: P, b: P) = ((p.x - a.x) * (b.x - p.x) + (p.y - a.y) * (b.y - p.y)) / (dist(a, p) * dist(p, b)).coerceAtLeast(1e-9)

        /** Scosta le carreggiate che corrono affiancate, finché tra una e l'altra non c'è [gap]. Restituisce le mezzerie tra quelle divise. */
        private fun divide(paths: List<Path>, trip: Double, all: Collection<Node>, gap: Double, island: Double, alleys: Collection<Path>, seen: Double): Pair<List<List<P>>, List<List<P>>> {
            class Seg(val path: Path, val order: Int, val i: Int, val a: Node, val b: Node) {
                val half = path.half(i, trip)
                val x = a.x; val y = a.y
                val ex = b.x - x; val ey = b.y - y
                val long = sqrt(ex * ex + ey * ey)
            }
            class Pair2(val n: Node, val path: Path, val seg: Seg, val t: Double, val need: Double, var much: Double, val facing: Boolean, val i: Int, val side: Int, val doubt: Boolean = false,
                        /** Si scosta solo lei. */ val alone: Boolean = false) {
                /** Di fianco, verso l'altra strada. */
                val nx: Double; val ny: Double
                init { val u = path.along(i); val k = if (side == 0) 1 else -1; nx = -u.y * k; ny = u.x * k }
                fun upTo(most: Double) = if (most >= need) this else Pair2(n, path, seg, t, most, much, facing, i, side, doubt, alone)
            }
            val cells = HashMap<Long, ArrayList<Seg>>()
            val reach = paths.maxOfOrNull { p -> p.nodes.indices.maxOf { p.half(it, trip) } }?.let { it * 2 + gap + WIDE_M } ?: return Pair(emptyList(), emptyList())
            // Il pezzetto di strada che passa da una carreggiata a quella opposta non è una terza carreggiata: le attraversa e basta.
            val on = HashMap<Node, ArrayList<Pair<Path, Int>>>()
            for (p in paths) for ((i, n) in p.nodes.withIndex()) if (n.near.size > 2) on.getOrPut(n) { ArrayList(3) }.add(p to i)
            fun link(p: Path): Boolean {
                val a = p.nodes.first(); val b = p.nodes.last()
                if (a === b || p.nodes.zipWithNext { u, v -> dist(P(u.x, u.y), P(v.x, v.y)) }.sum() > LINK_M) return false
                return on[a].orEmpty().any { (x, i) -> x !== p && x.road.half && on[b].orEmpty().any { (y, k) -> y !== p && y !== x && y.road.half &&
                    x.along(i).let { u -> y.along(k).let { v -> u.x * v.x + u.y * v.y } < -BESIDE && abs(u.x * (b.y - a.y) - u.y * (b.x - a.x)).let { it > 2 && it < x.half(i, trip) + y.half(k, trip) + gap + WIDE_M } } } }
            }
            val links = paths.filterTo(HashSet(), ::link)
            val single = paths.filter { it.road.half || it.road.ramp }
            val ranked = single + paths.filter { !it.road.half && !it.road.ramp }
            for ((o, p) in ranked.withIndex()) for (i in 0 until p.nodes.size - 1) {
                val a = p.nodes[i]; val b = p.nodes[i + 1]
                val s = Seg(p, o, i, a, b)
                for (x in floor((min(a.x, b.x) - reach) / CELL_M).toInt()..floor((max(a.x, b.x) + reach) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - reach) / CELL_M).toInt()..floor((max(a.y, b.y) + reach) / CELL_M).toInt()) cells.getOrPut(key(x, y)) { ArrayList() }.add(s)
            }
            // Una carreggiata può salire sul ponte qualche metro prima dell'altra: restano affiancate anche lì.
            val levels = HashMap<Node, HashSet<Int>>()
            for (p in single) for (e in listOf(p.nodes.first(), p.nodes.last())) levels.getOrPut(e) { HashSet() }.add(p.level)
            fun continues(p: Path, n: Node, o: Path) = listOf(p.nodes.first(), p.nodes.last(), o.nodes.first(), o.nodes.last()).any { e ->
                abs(e.x - n.x) < RISE_M && abs(e.y - n.y) < RISE_M && levels[e].orEmpty().let { p.level in it && o.level in it }
            }
            /** A che altezze scende ai suoi capi un ponte corto, anche se nei dati è in più pezzi: lì la strada accanto la segue per tutta la sua lunghezza. */
            val landings = HashMap<Path, Set<Int>>()
            val decks = single.filter { it.level > 0 }
            val joined = HashMap<Node, ArrayList<Path>>()
            for (p in decks) for (e in setOf(p.nodes.first(), p.nodes.last())) joined.getOrPut(e) { ArrayList(2) }.add(p)
            for (first in decks) {
                if (first in landings) continue
                val whole = linkedSetOf(first)
                val left = arrayListOf(first)
                while (left.isNotEmpty()) left.removeAt(left.size - 1).let { p -> for (e in listOf(p.nodes.first(), p.nodes.last())) for (o in joined[e].orEmpty()) if (o.road.ramp == p.road.ramp && o.road.size == p.road.size && whole.add(o)) left.add(o) }
                val short = whole.sumOf { p -> p.nodes.zipWithNext { u, v -> dist(P(u.x, u.y), P(v.x, v.y)) }.sum() } < SHORT_M
                val lands = if (short) whole.flatMapTo(HashSet()) { p -> levels[p.nodes.first()].orEmpty() + levels[p.nodes.last()].orEmpty() } else emptySet()
                for (p in whole) landings[p] = lands
            }
            fun lands(p: Path, o: Path) = o.level in landings[p].orEmpty()
            // Nei dati l'altezza dice solo chi passa sopra a chi: due ponti affiancati possono averne due diverse. Se non stanno proprio uno sull'altro sono alla pari.
            fun alongside(p: Path, n: Node, o: Path, d: Double) = o.level == p.level || d > two(p, o) && (p.level > 0 && o.level > 0 || lands(p, o) || lands(o, p)) || continues(p, n, o)
            val pairs = ArrayList<Pair2>()
            val apart = ArrayList<Pair2>()
            /** Le vie quasi nascoste sotto una strada più grande che corre accanto nello stesso verso: quanto le manca per farsi vedere. */
            val slim = LinkedHashMap<Node, ArrayList<Pair2>>()
            val leans = leans(paths)
            val rungs = ArrayList<Pair2>()
            val between = ArrayList<List<Pair2>>()
            // Una funzione a parte: una troppo lunga non viene compilata, e girerebbe molte volte più piano.
            fun search() {
                for ((order, p) in ranked.withIndex()) {
                    val divided = order < single.size
                    var run = ArrayList<Pair2>()
                    var skipped = 0
                    fun close() { if (run.size > 1) between.add(run); run = ArrayList() }
                    for ((i, n) in p.nodes.withIndex()) {
                        val u = p.along(i)
                        // Da ogni parte conta solo la prima strada che si incontra.
                        val best = arrayOfNulls<Pair2>(2)
                        val next = arrayOfNulls<Pair2>(2)
                        val close = doubleArrayOf(1e9, 1e9)
                        val far = doubleArrayOf(1e9, 1e9)
                        val slanted = doubleArrayOf(1e9, 1e9)
                        val hid = arrayOfNulls<Pair<Pair2, Double>>(2)
                        val widest = p.half(i, trip) + gap + WIDE_M
                        for (s in cells[key(floor(n.x / CELL_M).toInt(), floor(n.y / CELL_M).toInt())].orEmpty()) {
                            val ex = s.ex; val ey = s.ey
                            val l = s.long
                            // Quasi tutte sono troppo lontane: si scartano prima di fare il resto del conto.
                            val rx = n.x - s.x; val ry = n.y - s.y
                            val room = widest + s.half + l + WEDGE_M
                            if (rx * rx + ry * ry > room * room || l < 0.01 || s.path === p) continue
                            val c = (ex * u.x + ey * u.y) / l
                            if (abs(c) < BRANCH) continue
                            // Un poco oltre i capi: dove la linea piega, tra un pezzetto e il seguente c'è uno spicchio che non è davanti a nessuno dei due.
                            val t = ((rx * ex + ry * ey) / l / l).let { if (it * l < -WEDGE_M || it * l > l + WEDGE_M) null else it } ?: continue
                            val qx = s.a.x + ex * t - n.x; val qy = s.a.y + ey * t - n.y
                            val d = sqrt(qx * qx + qy * qy)
                            val sum = p.half(i, trip) + s.half + gap
                            if (d < 0.5 || d > sum + WIDE_M) continue
                            // Una strada che passa sopra l'altra non le fa posto. Se invece le corre di fianco, sì: anche se una delle due è già sul ponte.
                            // Una rampa stretta si scosta lei, finché accanto si vede il terreno che c'è davvero: anche quando è già sul ponte e l'altra è a terra.
                            val off = c >= PARALLEL && p.road.slim && !s.path.road.ramp
                            val level = off || alongside(p, n, s.path, d)
                            // Una che corre accanto a un ponte e nella realtà spunta da sotto è di fianco anche se è vicina: si sposta lei, non il ponte.
                            val seen = if (level || p.level > s.path.level || abs(c) < PARALLEL) 0.0 else ((d + real(p) - real(s.path)) / real(p) / 2).coerceIn(0.0, 0.5)
                            if (!level && d < sum * BESIDE && seen < PEEPS) continue
                            val side = if (u.x * qy - u.y * qx > 0) 0 else 1
                            val both = divided && s.order < single.size && abs(c) >= PARALLEL
                            if (both && c < 0) rungs.add(Pair2(n, p, s, t, sum, 1.0, true, i, side))
                            if (p in links || s.path in links) continue
                            // Chi fa posto a una strada non ne copre un'altra: con chi ha dall'altra parte tiene almeno lo spazio che c'era.
                            // Tra un viadotto e la strada a terra che gli corre accanto ne basta meno: le può passare un poco sopra, il suo bordo le divide lo stesso.
                            // Se ne deve però vedere quanta se ne vede davvero, fino a metà.
                            val need = if (level) min(d, sum) else max(min(d, sum) - COVER_M, if (seen >= PEEPS) s.half + p.half(i, trip) * (seen * 2 - 1) else 0.0)
                            if (d < close[side]) { close[side] = d; next[side] = Pair2(n, p, s, t, need, 1.0, false, i, side) }
                            if (both && c > 0 && level && d > TWO_M && d < sum && s.path.road.size > p.road.size && !p.road.ramp && !s.path.road.ramp)
                                hid[side] = Pair2(n, p, s, t, min(sum, d + MOST_M), 1.0, false, i, side) to d
                            if (!both && divided && s.order < single.size && c < 0) slanted[side] = min(slanted[side], d)
                            if (!both) continue
                            // A piani diversi non sono le due carreggiate di una strada: basta lo spazio che c'era.
                            if (!level) continue
                            // Due sensi opposti sono sempre due carreggiate. Nello stesso verso può essere un ramo che si stacca: finché è quasi tutto dentro
                            // l'altra strada sono ancora una cosa sola.
                            val two = two(p, s.path)
                            val much = if (c < 0) (if (d > two || sum - d < 2 * MOST_M - 0.2) 1.0 else 0.0) else if (off) 1.0 else smooth((d / sum - 0.75) / 0.15)
                            // Una corsia per svoltare, disegnata sopra la carreggiata, non è un'altra strada: si guarda oltre. Oltre la carreggiata opposta
                            // no: se è troppo vicina per aprirsi, quella dopo ha lei in mezzo.
                            if (much == 0.0 && c > 0 && d < sum * INSIDE) continue
                            if (d < far[side]) { far[side] = d; best[side] = if (much > 0 || c < 0 && d > DOUBT_M) Pair2(n, p, s, t, if (off) min(sum - gap + max(gap, SLIM_ROOM_M), d + leans.getValue(n)) else sum, much, c < 0, i, side, much == 0.0, off) else null }
                        }
                        // Si fa di lato solo fin dove dall'altra parte non c'è nessuno: se no chiuderebbe lo spazio che c'è di là.
                        for (k in 0..1) hid[k]?.let { (q, d) ->
                            val room = next[1 - k]?.let { close[1 - k] - p.half(i, trip) - it.seg.half - gap } ?: MOST_M
                            if (room > 0) slim.getOrPut(n) { ArrayList(1) }.add(Pair2(n, p, q.seg, q.t, min(q.need, d + room), 1.0, false, i, k))
                        }
                        // Una rampa stretta si scosta solo nello spazio libero: la strada che ha dall'altra parte non la spinge più in là.
                        for (k in 0..1) best[k]?.takeIf { it.alone }?.let { q -> next[1 - k]?.let { best[k] = q.upTo(far[k] + max(0.0, close[1 - k] - p.half(i, trip) - it.seg.half - gap)) } }
                        for (k in 0..1) { best[k]?.let { pairs.add(it) }; next[k]?.let { apart.add(it) } }
                        // La mezzeria si segna da tutte e due le carreggiate: nei dati sono fatte a pezzi, e i pezzi di una non finiscono dove finiscono quelli dell'altra.
                        val f = best.firstOrNull { it != null && it.facing && (it.much > 0.5 || it.doubt) }
                        // Dove la carreggiata opposta piega per qualche metro davanti c'è già quella dopo: lì in mezzo passa lei, e la mezzeria tira dritto.
                        if (f != null && slanted[f.side] < far[f.side] - CIRCLE_M && skipped++ < SKIPPED) continue
                        skipped = 0
                        if (f != null) run.add(f) else close()
                    }
                    close()
                }
            }
            search()
            // Una via che si stacca da una strada più grande per un poco le resta sotto: è giusto così. Ma se le corre accanto a lungo è una strada anche lei, e
            // della sua larghezza deve vedersene abbastanza: si fa di lato lei, la più grande resta dov'è.
            val met = HashSet<Node>()
            var aside = false
            for (first in slim.keys) {
                if (!met.add(first)) continue
                val run = arrayListOf(first)
                var k = 0
                while (k < run.size) for (m in run[k++].near) if (m in slim && met.add(m)) run.add(m)
                if (run.size * STEP_M >= SLIM_LONG_M) { aside = true; for (n in run) apart.addAll(slim.getValue(n)) }
            }
            // Nei dati le due linee si avvicinano e si allontanano di qualche decimetro: se sono divise prima e dopo, lo sono anche in mezzo.
            val sure = pairs.filter { it.facing && !it.doubt }.mapTo(HashSet()) { it.n }
            val doubts = pairs.filter { it.doubt }.groupBy { it.n }
            val asked = HashSet<Node>()
            for (first in doubts.keys) {
                if (first in sure || !asked.add(first)) continue
                val run = arrayListOf(first)
                val ends = HashSet<Node>()
                var k = 0
                while (k < run.size) for (m in run[k++].near) if (m in sure) ends.add(m) else if (m in doubts && asked.add(m)) run.add(m)
                if (ends.size > 1 && run.size * STEP_M < DOUBT_LONG_M) for (n in run) for (q in doubts.getValue(n)) q.much = 1.0
            }
            val islands = islands(paths, trip, island).toMutableList()
            // Una rotonda resta tonda e dov'è: le altre si spostano attorno a lei.
            val still = paths.filter { it.nodes.first() === it.nodes.last() }.flatMapTo(HashSet()) { it.nodes }
            val moving = all.toSet() - still
            val sliding = moving.filter { it.rail != null }
            val free = (paths.flatMap { it.nodes } + all).filter { it.near.isNotEmpty() }.distinct().filter { it !in still && it.rail == null }.let { it + it.asReversed() }
            val all2 = pairs + apart
            for (q in pairs) if (q.facing && q.much > 0) q.n.most = max(q.n.most, (q.need - (if (q.doubt) DOUBT_M else two(q.path, q.seg.path))) / 2)
            for (q in pairs) if (q.alone) { val base = min(q.seg.a.most, q.seg.b.most).coerceAtMost(ROAD_MOST_M); q.n.most = max(q.n.most, base + leans.getValue(q.n).coerceAtMost(SLIM_MOST_M) / SLIM_MOST_M * (SLIM_MOST_M - base)) }
            repeat(2) { for (q in all2) q.n.most = max(q.n.most, min(q.seg.a.most, q.seg.b.most).let { if (q.seg.path.road.slim && !q.path.road.slim) min(it, max(q.n.most, ROAD_MOST_M)) else it }) }
            fun other(q: Pair2): P { val s = q.seg; return P(s.a.x + (s.b.x - s.a.x) * q.t + s.a.dx + (s.b.dx - s.a.dx) * q.t, s.a.y + (s.b.y - s.a.y) * q.t + s.a.dy + (s.b.dy - s.a.dy) * q.t) }
            // Il conto si ripete migliaia di volte per punto: sta in elenchi di numeri, perché passando ogni volta dai punti ci vorrebbe il triplo del tempo.
            val order = (moving.filter { it.near.isNotEmpty() } + moving.filter { it.near.isEmpty() } + still).also { for ((i, n) in it.withIndex()) n.id = i }
            val linked = moving.count { it.near.isNotEmpty() }
            val count = moving.size
            val px = DoubleArray(order.size) { order[it].x }; val py = DoubleArray(order.size) { order[it].y }
            val dx = DoubleArray(order.size); val dy = DoubleArray(order.size)
            val sx = DoubleArray(linked); val sy = DoubleArray(linked); val fade = DoubleArray(linked)
            val pushed = BooleanArray(order.size)
            /** I vicini di ogni punto, uno dopo l'altro: quelli del punto i vanno da first[i] a first[i + 1]. */
            class Near(val first: IntArray, val to: IntArray) { val share = DoubleArray(first.size - 1) { 1.0 / (first[it + 1] - first[it]) } }
            fun near(of: List<List<Node>>): Near {
                val first = IntArray(of.size + 1)
                for ((i, l) in of.withIndex()) first[i + 1] = first[i] + l.size
                val to = IntArray(first[of.size])
                for ((i, l) in of.withIndex()) for ((k, m) in l.withIndex()) to[first[i] + k] = m.id
                return Near(first, to)
            }
            val every = near(order.map { it.near })
            val back = DoubleArray(order.size) { BACK / order[it].near.size }
            /**
             * Dove una strada divisa passa un incrocio la carreggiata di fronte manca per qualche passo, e tornando al suo posto per poi scostarsi di
             * nuovo farebbe una S. Se è scostata prima e dopo, lo è anche in mezzo.
             */
            fun through() {
                fun straight(a: Node, n: Node, b: Node) = cosine(P(a.x, a.y), P(n.x, n.y), P(b.x, b.y))
                /** Chi passa da una carreggiata all'altra le trova scostate una di qua e una di là: qui conta solo chi continua la stessa strada. */
                fun goesOn(n: Node, to: Node) = n.near.any { it.held && straight(it, n, to) > STRAIGHT }
                val more = ArrayList<Node>()
                for (n in moving) if (n.held) for (first in n.near) {
                    if (first.held || first.rail != null || !goesOn(n, first)) continue
                    var a = n; var b = first
                    val run = arrayListOf(b)
                    while (dist(P(n.x, n.y), P(b.x, b.y)) < CROSS_M) {
                        val m = b.near.filter { it !== a && it.rail == null && straight(a, b, it) > STRAIGHT }.maxByOrNull { straight(a, b, it) } ?: break
                        if (m.held) { if (goesOn(m, b)) more.addAll(run); break }
                        // Su una rotonda piccola la strada torna su se stessa senza allontanarsi mai: senza fermarsi qui il giro non finirebbe.
                        if (run.any { it === m }) break
                        run.add(m); a = b; b = m
                    }
                }
                for (n in more) n.held = true
            }
            /** Il punto n dove si incrociano due strade divise, una da a a b e l'altra da c a d, con la loro direzione di lato. */
            class Square(val n: Int, val a: Int, val b: Int, val c: Int, val d: Int, val ax: Double, val ay: Double, val bx: Double, val by: Double) { val turn = ax * by - ay * bx }
            /** Una non deve frenare l'altra: ognuna segue i suoi due vicini, e solo di lato. */
            fun square(n: Node): Square? {
                val l = n.near.filter { it.held }
                if (!n.held || l.size != 4 || l.any { it.id >= order.size }) return null
                fun side(a: Node, b: Node) = dist(P(a.x, a.y), P(b.x, b.y)).coerceAtLeast(1e-9).let { P((a.y - b.y) / it, (b.x - a.x) / it) }
                fun straight(a: Node, b: Node) = cosine(P(a.x, a.y), P(n.x, n.y), P(b.x, b.y)) > STRAIGHT
                for (k in 1..3) {
                    val (c, d) = (1..3).filter { it != k }.map { l[it] }
                    if (!straight(l[0], l[k]) || !straight(c, d)) continue
                    val u = side(l[0], l[k]); val v = side(c, d)
                    return Square(n.id, l[0].id, l[k].id, c.id, d.id, u.x, u.y, v.x, v.y).takeIf { abs(it.turn) > CROSSED }
                }
                return null
            }
            /** [on]: va avanti da dove era arrivato. */
            fun solve(on: Boolean = false) {
                for (n in moving) { if (!on) { n.dx = 0.0; n.dy = 0.0 }; n.held = false }
                for (q in pairs) if (q.much > 0.5) q.n.held = true
                for (l in islands) { l.more.fill(0.0); for ((n, need) in l.around) if (dist(P(n.x, n.y), l.center) < need) n.held = true }
                through()
                for ((i, n) in order.withIndex()) { dx[i] = n.dx; dy[i] = n.dy }
                // A un incrocio chi fa posto segue la sua strada: una via laterale, che resta dov'è, non lo tira indietro.
                val follows = near(order.subList(0, linked).map { n -> if (n.held && n.near.count { it.held } > 1) n.near.filter { it.held } else n.near })
                val squares = order.subList(0, linked).mapNotNull(::square)
                val asks = all2.filter { it.much > 0 }
                val at = IntArray(asks.size) { asks[it].n.id }; val from = IntArray(asks.size) { asks[it].seg.a.id }; val to = IntArray(asks.size) { asks[it].seg.b.id }
                val ax = DoubleArray(asks.size) { val q = asks[it]; q.seg.a.x + (q.seg.b.x - q.seg.a.x) * q.t }
                val ay = DoubleArray(asks.size) { val q = asks[it]; q.seg.a.y + (q.seg.b.y - q.seg.a.y) * q.t }
                val easy = free.filter { !it.held }.let { l -> IntArray(l.size) { l[it].id } }
                repeat(ROUNDS) {
                    pushed.fill(false)
                    for ((k, q) in asks.withIndex()) {
                        val n = at[k]; val a = from[k]; val b = to[k]
                        val ox = ax[k] + dx[a] + (dx[b] - dx[a]) * q.t - px[n] - dx[n]
                        val oy = ay[k] + dy[a] + (dy[b] - dy[a]) * q.t - py[n] - dy[n]
                        // Si scosta solo di fianco: spinta anche un poco in avanti o indietro, la strada scivolerebbe lungo se stessa, sempre di più a ogni giro.
                        val d = (ox * q.nx + oy * q.ny).coerceAtLeast(0.1)
                        val miss = (q.need - d) * q.much
                        if (miss <= 0) continue
                        // Ognuna delle due fa metà della strada.
                        if (miss > PUSHED_M) pushed[n] = true
                        if (n < count) { val part = if (q.alone) miss else miss / 2; dx[n] -= q.nx * part; dy[n] -= q.ny * part }
                    }
                    // Chi si attacca tira indietro: quello che manca ancora si chiede in più al giro dopo.
                    for (l in islands) for ((k, side) in l.around.withIndex()) {
                        val n = side.first.id; val need = side.second
                        if (l.fixed[k]) continue
                        val ox = px[n] + dx[n] - l.center.x; val oy = py[n] + dy[n] - l.center.y
                        val d = sqrt(ox * ox + oy * oy).coerceAtLeast(0.1)
                        if (d < need) l.more[k] += need - d
                        val push = if (d < need || l.more[k] > 0 && d < need + 0.3) l.more[k].coerceAtMost(side.first.most * 3) else 0.0
                        dx[n] += ox / d * push / 2; dy[n] += oy / d * push / 2
                    }
                    // Lo spostamento passa piano da un punto all'altro: nessuna gobba, e chi si attacca segue.
                    for (i in 0 until linked) fade[i] = if (order[i].held || pushed[i]) 1.0 else BACK
                    repeat(PASSES) {
                        for (i in 0 until linked) {
                            val end = follows.first[i + 1]
                            var x = 0.0; var y = 0.0
                            for (m in follows.first[i] until end) { val o = follows.to[m]; x += dx[o]; y += dy[o] }
                            val k = follows.share[i]
                            sx[i] = (dx[i] + x * k) / 2 * fade[i]; sy[i] = (dy[i] + y * k) / 2 * fade[i]
                        }
                        for (q in squares) {
                            // Quanto si scosta di lato l'una e quanto l'altra: insieme danno il posto giusto per tutte e due.
                            val one = q.ax * (dx[q.a] + dx[q.b]) / 2 + q.ay * (dy[q.a] + dy[q.b]) / 2
                            val two = q.bx * (dx[q.c] + dx[q.d]) / 2 + q.by * (dy[q.c] + dy[q.d]) / 2
                            sx[q.n] = (dx[q.n] + (one * q.by - two * q.ay) / q.turn) / 2; sy[q.n] = (dy[q.n] + (two * q.ax - one * q.bx) / q.turn) / 2
                        }
                        sx.copyInto(dx); sy.copyInto(dy)
                        for (n in sliding) { n.dx = dx[n.id]; n.dy = dy[n.id]; onRail(n); dx[n.id] = n.dx; dy[n.id] = n.dy }
                    }
                    // Chi si stacca da una strada che si è scostata torna al suo posto piano, lungo tutta la sua curva: in pochi metri farebbe una piega a S.
                    repeat(SWEEPS) {
                        for (n in easy) {
                            if (pushed[n]) continue
                            val end = every.first[n + 1]
                            var x = 0.0; var y = 0.0
                            for (m in every.first[n] until end) { val o = every.to[m]; x += dx[o]; y += dy[o] }
                            val k = back[n]
                            dx[n] += (x * k - dx[n]) * OVER; dy[n] += (y * k - dy[n]) * OVER
                        }
                    }
                    for (i in 0 until count) { val m = sqrt(dx[i] * dx[i] + dy[i] * dy[i]); val most = order[i].most; if (m > most) { dx[i] *= most / m; dy[i] *= most / m } }
                }
                for ((i, n) in order.withIndex()) { n.dx = dx[i]; n.dy = dy[i] }
            }
            // Un'isola che per aprirsi schiaccia una strada contro quella accanto non ha posto: conta di più la strada.
            fun squeezing(): Boolean {
                val tight = all2.filterTo(ArrayList()) { q -> (!q.facing || q.much > 0.5) && q.need - dist(P(q.n.x + q.n.dx, q.n.y + q.n.dy), other(q)) > SQUEEZED_M }.mapTo(HashSet()) { it.n }
                return tight.isNotEmpty() && islands.removeAll { l -> l.around.any { (n, need) -> need > 0 && n in tight } }
            }
            // Dove le due carreggiate sono così vicine che nemmeno scostandosi ci starebbero, restano com'erano: scostate a metà sarebbero una strada più
            // larga senza niente in mezzo. E uno spartitraffico lungo pochi passi non è vero.
            /** Quanto spazio manca ancora. */
            fun gapof(q: Pair2) = q.need - dist(P(q.n.x + q.n.dx, q.n.y + q.n.dy), other(q))
            fun together(start: Boolean): Boolean {
                var some = false
                for (l in pairs.groupBy { it.path to it.side }.values) {
                    val open = BooleanArray(l.size) { k ->
                        val q = l[k]; val s = q.seg
                        val ox = s.a.x + (s.b.x - s.a.x) * q.t + s.a.dx + (s.b.dx - s.a.dx) * q.t - q.n.x - q.n.dx
                        val oy = s.a.y + (s.b.y - s.a.y) * q.t + s.a.dy + (s.b.dy - s.a.dy) * q.t - q.n.y - q.n.dy
                        q.much > 0 && q.need - sqrt(ox * ox + oy * oy) < gap * CLOSED
                    }
                    fun runs(value: Boolean, short: Int) {
                        var k = 0
                        while (k < l.size) {
                            var e = k
                            while (e + 1 < l.size && open[e + 1] == open[k] && l[e + 1].i <= l[e].i + 2) e++
                            val edge = k == 0 || e == l.size - 1 || l[k].i > l[k - 1].i + 2 || l[e + 1].i > l[e].i + 2
                            if (open[k] == value && e - k + 1 < short && !edge) for (m in k..e) open[m] = !value
                            k = e + 1
                        }
                    }
                    if (!start && l[0].facing) {
                        // Dove uno spartitraffico finisce si stringe a punta: è giusto così. Chiudendo ogni volta la punta se ne farebbe un'altra più in là, fino a
                        // mangiarlo tutto.
                        var k = 0
                        while (k < l.size) {
                            var e = k
                            while (e + 1 < l.size && open[e + 1] == open[k] && l[e + 1].i <= l[e].i + 2) e++
                            if (!open[k] && e - k + 1 < POINT) for (m in k..e) open[m] = l[m].much > 0
                            k = e + 1
                        }
                    } else if (!start) {
                        // Accanto a un tratto appena chiuso lo spartitraffico si stringe a punta: è giusto così, non va chiuso anche lui un pezzo per volta.
                        var k = 0
                        while (k < l.size) {
                            var e = k
                            while (e + 1 < l.size && l[e + 1].much > 0 == l[k].much > 0 && l[e + 1].i <= l[e].i + 2) e++
                            if (l[k].much > 0) { val most = (k..e).count { open[it] } * 2 > e - k; for (m in k..e) open[m] = most }
                            k = e + 1
                        }
                    }
                    runs(false, SHORT_CLOSED)
                    if (!l[0].facing) runs(true, SHORT_OPEN)
                    for ((k, q) in l.withIndex()) if (!open[k] && q.much > 0 && !q.alone) { q.much = 0.0; some = true }
                }
                // Le due carreggiate si dividono insieme o non si dividono: se se ne scosta una sola la strada si allarga e in mezzo non si vede niente.
                fun agree() {
                    val facing = pairs.filter { it.facing && !it.doubt }.groupBy { it.n }
                    fun shut(q: Pair2) = listOf(q.seg.a, q.seg.b).mapNotNull { m -> facing[m]?.filter { it.seg.path === q.path } }.flatten().let { l -> l.isNotEmpty() && l.all { it.much == 0.0 } }
                    val alone = facing.values.flatten().filter { it.much > 0 && shut(it) }
                    for (q in alone) { q.much = 0.0; some = true }
                }
                agree()
                // Quanto è lungo uno spartitraffico si conta da una strada alla seguente: nei dati la stessa carreggiata è fatta di molti pezzi, e quelli
                // delle due carreggiate non finiscono negli stessi punti. Perciò si contano insieme.
                val open = pairs.filter { it.facing && it.much > 0.5 }.groupBy { it.n }
                fun cos(q: Pair2, u: P) = q.path.along(q.i).let { it.x * u.x + it.y * u.y }
                fun way(n: Node) = open.getValue(n)[0].let { it.path.along(it.i) }
                /** Nello stesso punto passano due strade divise, che si incrociano o si uniscono: ognuna ha il suo spartitraffico, e si contano separati. */
                val twice = open.filterTo(HashMap()) { (n, l) -> l.any { abs(cos(it, way(n))) < SAME_WAY } }.keys
                /** Chi passa da una carreggiata a quella opposta e basta non è un incrocio. Se però la strada continua anche dall'altra parte, lo è. */
                fun meets(n: Node, u: P): Boolean {
                    val roads = on[n].orEmpty().filter { (p, i) -> abs(p.along(i).let { it.x * u.x + it.y * u.y }) < CROSSED }
                    fun left(m: Node?) = m?.let { u.x * (it.y - n.y) - u.y * (it.x - n.x) > 0 }
                    return roads.any { it.first !in links } || roads.flatMap { (p, i) -> listOfNotNull(left(p.nodes.getOrNull(i - 1)), left(p.nodes.getOrNull(i + 1))) }.toSet().size > 1
                }
                val parts = ArrayList<ArrayList<Node>>()
                val part = HashMap<Node, Int>()
                /** Il verso della strada con cui è stato contato. */
                val heading = HashMap<Node, P>()
                fun own(n: Node) = open.getValue(n).filter { abs(cos(it, heading.getValue(n))) > SAME_WAY }
                for (first in open.keys.sortedBy { it in twice }) {
                    if (first in part) continue
                    val l = arrayListOf(first)
                    part[first] = parts.size
                    heading[first] = way(first)
                    fun add(m: Node, u: P) {
                        val q = open[m]?.maxByOrNull { abs(cos(it, u)) } ?: return
                        if (m !in part && abs(cos(q, u)) > SAME_WAY) { part[m] = parts.size; heading[m] = q.path.along(q.i); l.add(m) }
                    }
                    var k = 0
                    while (k < l.size) {
                        val n = l[k++]; val u = heading.getValue(n)
                        for (q in own(n)) { add(q.seg.a, u); add(q.seg.b, u) }
                        for (m in n.near) add(m, u)
                    }
                    parts.add(l)
                }
                // A un incrocio per qualche passo la carreggiata di fronte può mancare: lo spartitraffico riprende subito dopo. Se però una delle due
                // carreggiate passa senza incrociare niente, da quella parte non c'è un incrocio che nasconde l'interruzione: sono due spartitraffico.
                val joined = HashMap<Pair<Int, Int>, BooleanArray>()
                for ((n, from) in part) {
                    val u = heading.getValue(n)
                    var step = n.near.filter { it !in open || it in twice && part[it] != from }.map { it to (meets(n, u) || meets(it, u)) }
                    if (step.isEmpty()) continue
                    val seen = HashSet<Node>(n.near + n)
                    for (hop in 1..HOPS) {
                        val next = step.flatMap { (m, crossed) -> m.near.filter { seen.add(it) }.map { it to (crossed || meets(it, u)) } }
                        for ((m, crossed) in next) part[m]?.let { to -> if (to != from && open.getValue(m).any { abs(cos(it, u)) > SAME_WAY }) {
                            val both = joined.getOrPut(min(from, to) to max(from, to)) { BooleanArray(3) }
                            if (!crossed) both[2] = true else both[if (heading.getValue(parts[min(from, to)][0]).let { it.x * u.x + it.y * u.y } > 0) 0 else 1] = true
                        } }
                        step = next.filter { (m, _) -> m !in open || m in twice }
                        if (step.isEmpty()) break
                    }
                }
                val whole = IntArray(parts.size) { it }
                fun root(i: Int): Int { var k = i; while (whole[k] != k) k = whole[k]; return k }
                for ((l, both) in joined) if (both[0] && both[1] && !both[2]) { val a = root(l.first); val b = root(l.second); whole[max(a, b)] = min(a, b) }
                val chains = LinkedHashMap<Int, ArrayList<Node>>()
                for ((i, l) in parts.withIndex()) chains.getOrPut(root(i)) { ArrayList() }.addAll(l)
                for (chain in chains.values) {
                    val u = heading.getValue(chain[0])
                    val (one, two) = chain.partition { n -> heading.getValue(n).let { it.x * u.x + it.y * u.y > 0 } }
                    // Per aprirsi e richiudersi senza fare una pancia serve strada: tanta di più quanto più ci si deve scostare.
                    val shift = chain.sumOf { n -> own(n).maxOf { q -> val e = q.seg; q.need - sqrt((e.a.x + (e.b.x - e.a.x) * q.t - n.x).let { it * it } + (e.a.y + (e.b.y - e.a.y) * q.t - n.y).let { it * it }) } } / chain.size / 2
                    // Dove una delle due è a pezzi vale la lunghezza dell'altra.
                    val long = max(one.size, two.size)
                    // A un incrocio la strada può cambiare larghezza di colpo: la pancia si vede solo dalla parte dove continua senza incrociare niente.
                    fun along(n: Node) = n.x * u.x + n.y * u.y
                    fun crossed(end: Node, sense: Int): Boolean {
                        var n = end
                        for (hop in 0..AHEAD) {
                            if (meets(n, u)) return true
                            n = n.near.filter { (along(it) - along(n)) * sense > SAME_WAY * dist(P(it.x, it.y), P(n.x, n.y)) }.maxByOrNull { (along(it) - along(n)) * sense } ?: return false
                        }
                        return false
                    }
                    val sides = listOf(one, two).filter { it.isNotEmpty() }
                    // Una via che sbocca da un lato solo non la nasconde: dall'altro lato si vede lo stesso.
                    val loose = (if (sides.all { l -> crossed(l.minByOrNull(::along)!!, -1) }) 0 else 1) + (if (sides.all { l -> crossed(l.maxByOrNull(::along)!!, 1) }) 0 else 1)
                    if (long < SHORT_OPEN || long * STEP_M < shift * BELLY * loose / 2) for (n in chain) for (q in own(n)) { q.much = 0.0; some = true }
                }
                return some
            }
            if (pairs.isNotEmpty() || islands.isNotEmpty() || aside) {
                solve()
                if (squeezing()) solve()
                // Se una delle due è ferma contro la strada che ha dall'altra parte, quello che manca lo fa l'altra, finché sotto al suo disegno c'è ancora la
                // sua linea vera.
                fun moved(n: Node) = sqrt(n.dx * n.dx + n.dy * n.dy)
                val alone = pairs.filter { q ->
                    q.facing && q.much > 0 && q.n.most < q.path.half(q.i, trip) && gapof(q) > MISSING_M && moved(q.n) > q.n.most - 0.2 && min(q.seg.a.most - moved(q.seg.a), q.seg.b.most - moved(q.seg.b)) > 0.5
                }
                /** Il limite cambia piano lungo la strada: dove facesse uno scalino lo farebbe anche il bordo. */
                fun ease() = repeat(EASE_STEPS) { for (n in moving) for (m in n.near) n.most = max(n.most, m.most - EASE * dist(P(n.x, n.y), P(m.x, m.y))) }
                // Una fila di strade che si spingono l'una con l'altra ci mette più giri a fermarsi.
                fun settle() { solve(); if (alone.isNotEmpty()) solve(true) }
                if (alone.isNotEmpty()) {
                    for (q in alone) q.n.most = min(q.path.half(q.i, trip), q.n.most + gapof(q))
                    repeat(2) { for (q in apart) q.n.most = max(q.n.most, min(q.seg.a.most, q.seg.b.most)) }
                    ease()
                    solve(true)
                    if (squeezing()) settle()
                }
                for (k in 0 until TRIES) if (together(k == 0)) { settle(); if (squeezing()) settle() } else break
                val led = follow(paths, trip)
                if (led.isNotEmpty()) {
                    // Il viadotto l'ha già spostata: lei non deve spingere lui.
                    for (q in apart) if (q.seg.path in led && q.path.level > q.seg.path.level) q.much = 0.0
                    for (n in sliding) for ((ring, by) in led) if (ring.rail === n.rail) tie(n, ring, by)
                    ease()
                    settle()
                }
            }
            // Dove si incrociano due strade a carreggiate divise, il quadrato tra le quattro carreggiate è tutto asfalto: lì niente spartitraffico e niente isola.
            // Se invece una passa sopra l'altra non è un incrocio.
            class Rung(val a: P, val b: P, val way: P, val level: Int)
            val across = HashMap<Long, ArrayList<Rung>>()
            for (q in rungs) {
                val a = P(q.n.x + q.n.dx, q.n.y + q.n.dy); val b = other(q)
                val rung = Rung(a, b, q.path.along(q.i), q.path.level)
                for (x in floor((min(a.x, b.x) - STEP_M) / CELL_M).toInt()..floor((max(a.x, b.x) + STEP_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - STEP_M) / CELL_M).toInt()..floor((max(a.y, b.y) + STEP_M) / CELL_M).toInt()) across.getOrPut(key(x, y)) { ArrayList() }.add(rung)
            }
            /** Le direzioni delle strade divise che hanno [p] in mezzo alle loro carreggiate. */
            fun inside(p: P): List<Rung> = across[key(floor(p.x / CELL_M).toInt(), floor(p.y / CELL_M).toInt())].orEmpty().filter { (it.a to it.b).let { (a, b) ->
                val ex = b.x - a.x; val ey = b.y - a.y
                val t = ((p.x - a.x) * ex + (p.y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)
                t in 0.0..1.0 && abs(ex * (p.y - a.y) - ey * (p.x - a.x)) / sqrt(ex * ex + ey * ey).coerceAtLeast(1e-9) < STEP_M * 0.6
            } }
            fun crossing(p: P): Boolean = inside(p).let { l -> l.any { a -> l.any { b -> a.level == b.level && abs(a.way.x * b.way.x + a.way.y * b.way.y) < CROSSING } } }
            /** Tra due strade che passano sopra così vicine che in mezzo ci stanno solo i loro bordi: lo spartitraffico di sotto lì sarebbe un puntino. */
            fun squeezed(p: P, level: Int): Boolean {
                val over = cells[key(floor(p.x / CELL_M).toInt(), floor(p.y / CELL_M).toInt())].orEmpty().filter { it.path.level > level }
                if (over.size < 2) return false
                val sides = over.mapNotNull { s ->
                    val ax = s.a.x + s.a.dx; val ay = s.a.y + s.a.dy
                    val ex = s.b.x + s.b.dx - ax; val ey = s.b.y + s.b.dy - ay
                    val t = ((p.x - ax) * ex + (p.y - ay) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)
                    if (t < 0 || t > 1) return@mapNotNull null
                    val qx = ax + ex * t - p.x; val qy = ay + ey * t - p.y
                    val d = sqrt(qx * qx + qy * qy)
                    if (d < s.half) return true
                    Triple(qx / d, qy / d, d - s.half)
                }
                return sides.any { a -> sides.any { b -> a.first * b.first + a.second * b.second < -PARALLEL && a.third + b.third < gap * SQUEEZE } }
            }
            val lines = between.flatMap { l ->
                val out = ArrayList<ArrayList<P>>()
                var on = false
                for (q in l) {
                    val x = q.n.x + q.n.dx; val y = q.n.y + q.n.dy
                    val o = other(q)
                    // A metà del terreno che si vede, non delle due linee: una delle due può essere più larga.
                    val d = sqrt((o.x - x) * (o.x - x) + (o.y - y) * (o.y - y)).coerceAtLeast(0.1)
                    val k = ((q.path.half(q.i, trip) - q.seg.half) / d + 1) / 2
                    val p = P(x + (o.x - x) * k, y + (o.y - y) * k)
                    val open = q.much > 0.5 && !crossing(p) && !squeezed(p, q.path.level)
                    if (open && !on) out.add(ArrayList())
                    if (open) out.last().add(p)
                    on = open
                }
                out
            }.filter { it.size > 1 }
            // Le isole tra le stradine: nessuno si sposta per loro, ma se lo spazio c'è resta terreno anche lì.
            val small = islands(paths + alleys, trip, seen, alleys.toSet())
            return Pair(lines, (islands.filter { !crossing(it.center) } + small).flatMap { it.rows(it.room * ISLAND_SEEN) })
        }

        /** Quanto è lontano [p] dal tratto tra [a] e [b]. */
        private fun away(p: P, a: P, b: P): Double {
            val ex = b.x - a.x; val ey = b.y - a.y
            val t = (((p.x - a.x) * ex + (p.y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
            return dist(p, P(a.x + ex * t, a.y + ey * t))
        }

        /**
         * Una stradina che corre accanto a una strada più grande, o a quella del viaggio, alle larghezze disegnate ci finisce sotto: ne resterebbe una
         * scheggia, o niente, e il bivio da cui parte non si vedrebbe. Si scosta lei, di quanto serve perché si veda tutta oltre al bordo della strada.
         * Dove si attacca alle altre resta ferma, e da lì si allarga piano: [LANE_LEAN] metri ogni metro. Se dall'altra parte non c'è posto, si ferma prima.
         */
        private fun uncover(lanes: List<Path>, paths: List<Path>, trip: Double, edge: Double, line: List<Node>, onTrip: (Node) -> Boolean) {
            if (lanes.isEmpty()) return
            class Bit(val of: Path?, val a: Node, val b: Node, val half: Double, val level: Int)
            fun cells(bits: List<Bit>) = HashMap<Long, ArrayList<Bit>>().also { for (b in bits) it.getOrPut(key(floor(b.b.x / CELL_M).toInt(), floor(b.b.y / CELL_M).toInt())) { ArrayList() }.add(b) }
            fun bits(of: List<Path>) = of.flatMap { o -> (1 until o.nodes.size).map { Bit(o, o.nodes[it - 1], o.nodes[it], o.half(it, trip), o.level) } }
            val roads = cells(bits(paths)); val others = cells(bits(lanes))
            fun <T> near(cells: Map<Long, List<T>>, n: Node) = (-1..1).flatMap { ix -> (-1..1).flatMap { iy -> cells[key(floor(n.x / CELL_M).toInt() + ix, floor(n.y / CELL_M).toInt() + iy)].orEmpty() } }
            // Il viaggio può andare anche su una stradina, o su uno sterrato: lì è largo come sempre, e conta come una strada.
            val alone = line.zipWithNext { a, b -> Bit(null, a, b, trip, 0) }.filter { t -> near(roads, t.b).none { away(P(t.b.x, t.b.y), P(it.a.x, it.a.y), P(it.b.x, it.b.y)) < STEP_M } }
            for ((k, l) in cells(alone)) roads.getOrPut(k) { ArrayList() }.addAll(l)
            fun now(n: Node) = P(n.x + n.dx, n.y + n.dy)
            /** Quanto dista di fianco da [n], che va verso [u], ciò che corre come lui: a sinistra più di zero, a destra meno. [data]: nei dati. */
            fun beside(n: Node, u: P, bit: Bit, data: Boolean): Double? {
                val a = bit.a; val b = bit.b
                if (a === n || b === n) return null
                val p = if (data) P(n.x, n.y) else now(n); val q = if (data) P(a.x, a.y) else now(a); val w = if (data) P(b.x, b.y) else now(b)
                val l = dist(q, w).coerceAtLeast(1e-9); val ex = (w.x - q.x) / l; val ey = (w.y - q.y) / l
                if (abs(ex * u.x + ey * u.y) < BRANCH) return null
                val t = (p.x - q.x) * ex + (p.y - q.y) * ey
                if (t < -1 || t > l + 1) return null
                return (q.y + ey * t - p.y) * u.x - (q.x + ex * t - p.x) * u.y
            }
            val still = paths.flatMapTo(HashSet()) { it.nodes }
            for (l in lanes) l.nodes.filterTo(still) { it !in still && onTrip(it) }
            /** Di quanto va scostato ogni punto, e verso dove. */
            val push = HashMap<Node, P>()
            for (l in lanes) {
                val by = DoubleArray(l.nodes.size)
                val hidden = BooleanArray(l.nodes.size)
                for ((i, n) in l.nodes.withIndex()) {
                    if (n in still) continue
                    val u = l.along(i); val own = l.half(i, 0.0)
                    // Quanto deve andare a sinistra e a destra, e quanto può.
                    var left = 0.0; var right = 0.0; var roomLeft = LANE_MOST_M; var roomRight = LANE_MOST_M
                    for (bit in near(roads, n)) {
                        if (bit.level != l.level) continue
                        val at = beside(n, u, bit, false) ?: continue
                        val half = bit.half
                        val need = half + own + edge
                        // Se nei dati le due linee quasi si toccano è lì che si uniscono.
                        if (abs(at) < need && (beside(n, u, bit, true) ?: at).let { abs(it) < LANE_JOINS_M || it * at < 0 }) continue
                        if (at < 0) { left = max(left, need + at); roomRight = min(roomRight, -at - need) } else { right = max(right, need - at); roomLeft = min(roomLeft, at - need) }
                        if (abs(at) + own - half < own * 2 * LANE_SEEN) hidden[i] = true
                    }
                    for (bit in near(others, n)) {
                        if (bit.of === l || bit.level != l.level || bit.a in still && bit.b in still) continue
                        val at = beside(n, u, bit, false) ?: continue
                        val need = bit.half + own + edge * RoadWidths.SERVICE_EDGE
                        if (at < 0) roomRight = min(roomRight, -at - need) else roomLeft = min(roomLeft, at - need)
                    }
                    by[i] = if (left > 0 && right > 0) 0.0 else if (left > 0) min(left, max(0.0, roomLeft)) else -min(right, max(0.0, roomRight))
                }
                // Dove se ne vede quasi tutta resta com'è: conta il tratto intero, se no farebbe una gobba dove si vede un po' meno.
                var i = 0
                while (i < by.size) {
                    if (by[i] == 0.0) { i++; continue }
                    val from = i
                    while (i < by.size && by[i] * by[from] > 0) i++
                    if ((from until i).count { hidden[it] } * STEP_M >= LANE_HIDDEN_M) for (k in from until i) l.along(k).let { u -> push[l.nodes[k]] = P(-u.y * by[k], u.x * by[k]) }
                }
            }
            if (push.isEmpty()) return
            // Quanto si può scostare un punto dipende da quanta strada c'è fino a dove è ferma; e chi gli sta vicino lo accompagna.
            fun length(a: Node, b: Node) = dist(P(a.x, a.y), P(b.x, b.y))
            fun size(p: P) = sqrt(p.x * p.x + p.y * p.y)
            val free = LinkedHashSet(lanes.flatMap { it.nodes }.filter { it !in still })
            val most = HashMap<Node, Double>()
            val turn = java.util.PriorityQueue<Pair<Node, Double>>(compareBy { it.second })
            fun reach(n: Node, m: Double) { if (m < (most[n] ?: (LANE_MOST_M / LANE_LEAN))) { most[n] = m; turn.add(n to m) } }
            for (n in free) if (n.near.any { it in still }) reach(n, n.near.filter { it in still }.minOf { length(it, n) })
            while (turn.isNotEmpty()) { val (n, m) = turn.poll(); if (most[n] == m) for (o in n.near) if (o in free) reach(o, m + length(n, o)) }
            val wave = java.util.PriorityQueue<Pair<Node, P>>(compareByDescending { size(it.second) })
            val out = HashMap<Node, P>()
            fun ask(n: Node, p: P) {
                val top = min(size(p), (most[n] ?: (LANE_MOST_M / LANE_LEAN)) * LANE_LEAN)
                if (top < 0.05 || top <= size(out[n] ?: P(0.0, 0.0)) + 0.01) return
                val q = (top / size(p)).let { P(p.x * it, p.y * it) }
                out[n] = q; wave.add(n to q)
            }
            for ((n, p) in push) ask(n, p)
            while (wave.isNotEmpty()) {
                val (n, p) = wave.poll()
                if (out[n] !== p) continue
                for (o in n.near) if (o in free) (size(p) - length(n, o) * LANE_LEAN).let { left -> if (left > 0) ask(o, P(p.x * left / size(p), p.y * left / size(p))) }
            }
            repeat(LANE_PASSES) {
                val next = out.keys.associateWith { n -> val a = n.near.map { out[it] ?: P(0.0, 0.0) }; val p = out.getValue(n); P((p.x + a.sumOf { it.x } / a.size) / 2, (p.y + a.sumOf { it.y } / a.size) / 2) }
                out.putAll(next)
            }
            for ((n, p) in out) { n.dx += p.x; n.dy += p.y }
        }

        /**
         * Un vialetto che corre nello spartitraffico, dove tra le due carreggiate non c'è posto per lui, lo tapperebbe: quel pezzo non si disegna. Per
         * ogni vialetto così, i pezzi che restano.
         */
        private fun clear(lanes: Collection<Path>, paths: List<Path>, between: List<List<P>>): Map<Path, List<List<Node>>> {
            val middles = HashMap<Long, ArrayList<Pair<P, P>>>()
            for (l in between) l.zipWithNext { a, b ->
                for (x in floor((min(a.x, b.x) - BESIDE_M) / CELL_M).toInt()..floor((max(a.x, b.x) + BESIDE_M) / CELL_M).toInt())
                    for (y in floor((min(a.y, b.y) - BESIDE_M) / CELL_M).toInt()..floor((max(a.y, b.y) + BESIDE_M) / CELL_M).toInt()) middles.getOrPut(key(x, y)) { ArrayList() }.add(a to b)
            }
            fun at(n: Node) = P(n.x + n.dx, n.y + n.dy)
            // I pezzi di strada, per zona: guardarli tutti per ogni punto di ogni vialetto era un decimo di tutto il disegno.
            class Bit(val o: Path, val k: Int)
            val bits = HashMap<Long, ArrayList<Bit>>()
            for (o in paths) for (k in 1 until o.nodes.size) bits.getOrPut(key(floor(o.nodes[k].x / CELL_M).toInt(), floor(o.nodes[k].y / CELL_M).toInt())) { ArrayList() }.add(Bit(o, k))
            val out = LinkedHashMap<Path, List<List<Node>>>()
            for (p in lanes) {
                val amid = BooleanArray(p.nodes.size) { i ->
                    val n = at(p.nodes[i])
                    val near = middles[key(floor(n.x / CELL_M).toInt(), floor(n.y / CELL_M).toInt())] ?: return@BooleanArray false
                    val u = p.along(i)
                    val middle = near.filter { (a, b) -> abs((b.x - a.x) * u.x + (b.y - a.y) * u.y) > AMID_ALONG * dist(a, b) }.minOfOrNull { (a, b) -> away(n, a, b) } ?: return@BooleanArray false
                    val cx = floor(n.x / CELL_M).toInt(); val cy = floor(n.y / CELL_M).toInt()
                    middle < BESIDE_M && (-1..1).any { ix -> (-1..1).any { iy -> bits[key(cx + ix, cy + iy)].orEmpty().any { bit ->
                        val o = bit.o; val k = bit.k
                        if (abs(o.nodes[k].x - n.x) > CELL_M || abs(o.nodes[k].y - n.y) > CELL_M) return@any false
                        val aside = away(n, at(o.nodes[k - 1]), at(o.nodes[k]))
                        val half = o.half(k, 0.0); val own = p.half(i, 0.0)
                        // Anche se passa sotto una delle due carreggiate, quando le spunta di fianco dalla parte dello spartitraffico.
                        aside < half + own && (middle < AMID_M || (middle < half && aside < half && aside + own > half - PEEK_M))
                    } } }
                }
                if (amid.none { it }) continue
                val left = ArrayList<ArrayList<Node>>()
                for ((i, n) in p.nodes.withIndex()) if (!amid[i]) { if (i == 0 || amid[i - 1]) left.add(ArrayList()); left.last().add(n) }
                out[p] = left.filter { it.size > 1 }
            }
            return out
        }

        /**
         * Nei dati una curva ha pochi punti, messi a meno di un metro o due dalla strada vera: ogni punto va un poco verso i suoi vicini, senza
         * allontanarsi più di così, finché non restano spigoli. A un incrocio contano le due strade che proseguono dritte.
         */
        private fun round(paths: List<Path>, rounds: Map<Node, MutableList<P>>) {
            class Bend(val n: Node, val a: Node, val b: Node, val x: Double, val y: Double)
            val beside = LinkedHashMap<Node, ArrayList<Node>>()
            for (p in paths) p.nodes.zipWithNext { a, b -> beside.getOrPut(a) { ArrayList(2) }.add(b); beside.getOrPut(b) { ArrayList(2) }.add(a) }
            val bends = ArrayList<Bend>()
            for ((n, l) in beside) {
                var best = CURVE
                var a: Node? = null; var b: Node? = null
                for (i in l.indices) for (j in 0 until i) cosine(P(l[i].x, l[i].y), P(n.x, n.y), P(l[j].x, l[j].y)).let { if (it > best) { best = it; a = l[i]; b = l[j] } }
                if (a != null && b != null) bends.add(Bend(n, a!!, b!!, n.x, n.y))
            }
            repeat(ROUND_PASSES) {
                for (w in bends) { w.n.sx = (w.n.x * 2 + w.a.x + w.b.x) / 4; w.n.sy = (w.n.y * 2 + w.a.y + w.b.y) / 4 }
                for (w in bends) {
                    val x = w.n.sx - w.x; val y = w.n.sy - w.y
                    val k = min(1.0, ROUND_M / sqrt(x * x + y * y).coerceAtLeast(1e-9))
                    w.n.x = w.x + x * k; w.n.y = w.y + y * k
                }
            }
            // Una rotonda quasi rotonda è rotonda.
            for (p in paths) if (p.nodes.first() === p.nodes.last() && p.nodes.size > 6) {
                val l = p.nodes.drop(1)
                val x = l.sumOf { it.x } / l.size; val y = l.sumOf { it.y } / l.size
                val r = l.sumOf { sqrt((it.x - x) * (it.x - x) + (it.y - y) * (it.y - y)) } / l.size
                if (l.all { n -> abs(sqrt((n.x - x) * (n.x - x) + (n.y - y) * (n.y - y)) - r) < CIRCLE_M }) for (n in l) {
                    val d = sqrt((n.x - x) * (n.x - x) + (n.y - y) * (n.y - y))
                    n.x = x + (n.x - x) * r / d; n.y = y + (n.y - y) * r / d
                }
            }
            // Chi si attacca a una rotonda la segue.
            for (p in paths) if (p.nodes.first() === p.nodes.last()) rounds[p.nodes.first()]?.let { rail -> rail.clear(); p.nodes.mapTo(rail) { P(it.x, it.y) }; p.rail = rail }
            for (p in paths) for (n in listOf(p.nodes.first(), p.nodes.last())) if (n.site !== n) { n.x = n.site.x; n.y = n.site.y }
        }

        /**
         * Una rotonda sotto o accanto a un viadotto si sposta intera insieme a lui: aprendosi, il viadotto la coprirebbe tutta, e le strade finirebbero
         * contro il suo bordo. Ne resta scoperto quanto se ne vede davvero. Restituisce quelle spostate, e di quanto.
         */
        private fun follow(paths: List<Path>, trip: Double): Map<Path, Double> {
            val led = LinkedHashMap<Path, Double>()
            for (p in paths) {
                if (p.nodes.first() !== p.nodes.last()) continue
                val l = p.nodes.drop(1)
                val c = P(l.sumOf { it.x } / l.size, l.sumOf { it.y } / l.size)
                val r = l.sumOf { dist(P(it.x, it.y), c) } / l.size
                val half = p.half(0, trip)
                class Over(val path: Path, val i: Int, val d: Double)
                val over = paths.mapNotNull { o ->
                    if (o.level <= p.level) return@mapNotNull null
                    val i = o.nodes.indices.minByOrNull { k -> dist(P(o.nodes[k].x, o.nodes[k].y), c) }!!
                    Over(o, i, dist(P(o.nodes[i].x, o.nodes[i].y), c)).takeIf { it.d < r + half + o.half(i, trip) }
                }
                val u = (over.minByOrNull { it.d } ?: continue).let { it.path.along(it.i) }
                // Il viadotto va da [low] a [high], di fianco al centro della rotonda: com'è davvero, e come lo si disegna.
                var low = 1e9; var high = -1e9; var trueLow = 1e9; var trueHigh = -1e9
                for (o in over) {
                    if (abs(o.path.along(o.i).let { it.x * u.x + it.y * u.y }) < BESIDE) continue
                    val n = o.path.nodes[o.i]
                    val at = (n.y - c.y) * u.x - (n.x - c.x) * u.y; val now = at + n.dy * u.x - n.dx * u.y
                    val drawn = o.path.half(o.i, trip); val real = real(o.path)
                    low = min(low, now - drawn); high = max(high, now + drawn); trueLow = min(trueLow, at - real); trueHigh = max(trueHigh, at + real)
                }
                // Da che parte sporge. Se è tutta sotto resta dov'è.
                val right = r - trueHigh; val left = r + trueLow
                if (max(right, left) <= 0) continue
                // Di solito basta poco. Di più solo se dell'isola si vedrebbe appena una scheggia: una rotonda grande si riconosce lo stesso, e resta al suo posto.
                // Se l'isola è piccola non basta che si veda lei: senza un po' di strada anche dall'altra parte sembrerebbe un morso nel viadotto, non una rotonda.
                val isle = max(r - half, r * ISLE)
                val seen = if (isle * 2 < ISLE_WHOLE_M) isle * 2 + ISLE_ROAD_M else ISLE_M
                val most = (seen + EDGE_M - isle + (if (right >= left) high else -low)).coerceAtMost(ROUNDABOUT_M).coerceAtLeast(half)
                val by = (if (right >= left) max(0.0, high - trueHigh) else min(0.0, low - trueLow)).coerceIn(-most, most)
                if (abs(by) < 0.1) continue
                for (n in l) { n.dx = -u.y * by; n.dy = u.x * by }
                p.rail?.let { rail -> for (i in rail.indices) rail[i] = P(rail[i].x - u.y * by, rail[i].y + u.x * by) }
                led[p] = abs(by)
            }
            return led
        }

        /**
         * Chi arriva a una rotonda che si è spostata di [by] metri si sposta insieme a lei, se no resterebbe staccato. Se lei si è spostata di parecchio,
         * cercando solo il punto più vicino a dov'era prima finirebbe dalla parte opposta, attraverso l'isola.
         */
        private fun tie(n: Node, ring: Path, by: Double) {
            n.most = max(n.most, by)
            val m = ring.nodes[0]
            val wide = ring.nodes.maxOf { dist(P(it.x, it.y), P(m.x, m.y)) }
            if (by < wide * FAR) return
            n.tied = P(n.x + n.dx + m.dx, n.y + n.dy + m.dy)
            n.slide = wide * SLIDE
            n.most = max(n.most, by + sqrt(n.dx * n.dx + n.dy * n.dy))
        }

        /** Di quanto si può scostare ogni punto delle rampe strette: niente ai capi della rampa intera, che nei dati può essere fatta di più pezzi. */
        private fun leans(paths: List<Path>): Map<Node, Double> {
            val near = HashMap<Node, ArrayList<Node>>()
            for (p in paths) if (p.road.slim) p.nodes.zipWithNext { a, b -> near.getOrPut(a) { ArrayList(2) }.add(b); near.getOrPut(b) { ArrayList(2) }.add(a) }
            val out = HashMap<Node, Double>()
            val left = LinkedHashSet(near.keys)
            while (left.isNotEmpty()) {
                val all = arrayListOf(left.first().also { left.remove(it) })
                var i = 0
                while (i < all.size) for (m in near.getValue(all[i++])) if (left.remove(m)) all.add(m)
                fun leaning(from: List<Node>, long: Double): Map<Node, Double> {
                    val far = HashMap<Node, Double>()
                    val next = ArrayDeque(from)
                    for (n in next) far[n] = 0.0
                    // I passi sono tutti lunghi uguali: chi si raggiunge prima è anche il più vicino.
                    while (next.isNotEmpty()) { val n = next.removeFirst(); for (m in near.getValue(n)) if (m !in far) { far[m] = far.getValue(n) + dist(P(n.x, n.y), P(m.x, m.y)); next.add(m) } }
                    // In mezzo alla rampa di più, senza spigoli.
                    val part = min(long, far.values.maxOrNull() ?: 0.0)
                    return far.mapValues { if (part > 0) part / long * SLIM_MOST_M * smooth(it.value / part) else 0.0 }
                }
                val (inside, ends) = all.partition { near.getValue(it).size == 2 }
                // Dove si unisce a una strada che va avanti come lei ci arriva piano; dove sale di traverso su un'altra può girare subito.
                val (merges, climbs) = ends.partition { n -> joins(n, near) }
                val slow = leaning(merges, MERGE_LONG_M)
                val quick = leaning(climbs, CLIMB_LONG_M)
                // Dove la rampa svolta ci si ferma prima: spingendo la curva di lato farebbe un ricciolo.
                val turned = leaning(inside.filter { turns(it, near) }, CLIMB_LONG_M)
                for (n in all) out[n] = minOf(slow[n] ?: SLIM_MOST_M, quick[n] ?: SLIM_MOST_M, turned[n]?.let { it + TURN_LEAN_M } ?: 1e9)
            }
            return out
        }

        /** Se in fondo, in [n], la rampa va avanti in un'altra strada senza svoltare. La sua direzione si guarda da [TURN_M] prima: l'ultimo pezzetto può piegare. */
        private fun joins(n: Node, near: Map<Node, List<Node>>): Boolean {
            val from = near.getValue(n)
            if (from.size != 1) return true
            var last = n; var at = from[0]
            while (dist(P(at.x, at.y), P(n.x, n.y)) < TURN_M && at !== n && near.getValue(at).size == 2) { val next = near.getValue(at).first { it !== last }; last = at; at = next }
            return n.near.any { it !== from[0] && cosine(P(at.x, at.y), P(n.x, n.y), P(it.x, it.y)) > TURN }
        }

        /** Se in [n], che non è un capo, la rampa cambia direzione: la curva si guarda [TURN_M] prima e dopo, se no una larga non si vedrebbe. */
        private fun turns(n: Node, near: Map<Node, List<Node>>): Boolean {
            val (a, b) = near.getValue(n).map { m ->
                var last = n; var at = m
                while (dist(P(at.x, at.y), P(n.x, n.y)) < TURN_M && at !== n && near.getValue(at).size == 2) { val next = near.getValue(at).first { it !== last }; last = at; at = next }
                at
            }
            val ax = n.x - a.x; val ay = n.y - a.y; val bx = b.x - n.x; val by = b.y - n.y
            return ax * bx + ay * by < TURN * dist(P(0.0, 0.0), P(ax, ay)) * dist(P(0.0, 0.0), P(bx, by))
        }

        /** Da quanto devono essere lontane le linee di due sensi di marcia perché siano di sicuro due carreggiate. */
        private fun two(p: Path, o: Path) = if (listOf(p, o).all { it.road.size == RoadWidths.FAST && !it.road.ramp }) FAST_TWO_M else TWO_M

        /** Metà della larghezza che una strada ha più o meno davvero. */
        private fun real(p: Path) = Ramps.real(p.road)

        /** Riporta il capo di una strada sulla sua rotonda. Anche se lui non si è mosso: può essersi spostata lei. */
        private fun onRail(n: Node) {
            val l = n.rail ?: return
            val x = n.x + n.dx; val y = n.y + n.dy
            var best = 1e9; var bx = x; var by = y
            for (i in 1 until l.size) {
                val a = l[i - 1]; val b = l[i]
                val ex = b.x - a.x; val ey = b.y - a.y
                val t = (((x - a.x) * ex + (y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                val qx = a.x + ex * t; val qy = a.y + ey * t
                if (n.tied?.let { dist(it, P(qx, qy)) > n.slide } == true) continue
                val d = (x - qx) * (x - qx) + (y - qy) * (y - qy)
                if (d < best) { best = d; bx = qx; by = qy }
            }
            n.dx = bx - n.x; n.dy = by - n.y
        }

        /** Un'isola che le strade coprirebbero: il centro, e quanto deve starne lontano ogni punto delle strade attorno. */
        private class Island(val center: P, val room: Double, val around: List<Pair<Node, Double>>, val fixed: BooleanArray) {
            val more = DoubleArray(around.size)

            /** Righe da un lato all'altro, entro [reachM] dal centro: nelle punte più lontane le strade si toccano davvero. */
            fun rows(reachM: Double): List<List<P>> {
                val p = around.map { (n, _) -> P(n.x + n.dx, n.y + n.dy) }
                val out = ArrayList<List<P>>()
                var y = center.y - reachM
                while (y < center.y + reachM) {
                    val w = sqrt(reachM * reachM - (y - center.y) * (y - center.y))
                    val cuts = p.indices.mapNotNull { i -> val a = p[i]; val b = p[(i + 1) % p.size]; if (a.y > y != b.y > y) (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x else null }.sorted()
                    for (k in 0 until cuts.size - 1 step 2) { val a = max(cuts[k], center.x - w); val b = min(cuts[k + 1], center.x + w); if (b > a) out.add(listOf(P(a, y), P(b, y))) }
                    y += ROW_M
                }
                return out
            }
        }

        /** Le isole piccole: si va attorno a ogni spazio chiuso dalle strade girando sempre dalla stessa parte. */
        private fun islands(paths: List<Path>, trip: Double, least: Double, alleys: Set<Path> = emptySet()): List<Island> {
            class Way(val from: Node, val end: Node, val to: Node, val half: Double, val real: Double, val angle: Double, val fixed: Boolean, val alley: Boolean)
            val ways = LinkedHashMap<Node, ArrayList<Way>>()
            for (p in paths) {
                val real = real(p)
                // Una rotonda resta tonda: si spostano le altre.
                val fixed = p.nodes.first() === p.nodes.last()
                for (i in 0 until p.nodes.size - 1) {
                    val a = p.nodes[i]; val b = p.nodes[i + 1]
                    if (a === b) continue
                    val h = p.half(i, trip)
                    ways.getOrPut(a.site) { ArrayList(2) }.add(Way(a, b, b.site, h, real, atan2(b.y - a.y, b.x - a.x), fixed, p in alleys))
                    ways.getOrPut(b.site) { ArrayList(2) }.add(Way(b, a, a.site, h, real, atan2(a.y - b.y, a.x - b.x), fixed, p in alleys))
                }
            }
            for (l in ways.values) if (l.size > 2) l.sortBy { it.angle }
            val done = HashSet<Way>()
            val out = ArrayList<Island>()
            for ((start, l) in ways) if (l.size > 2) for (first in l) {
                if (first in done) continue
                val nodes = arrayListOf(start); val sides = arrayListOf(first)
                var at = start; var way = first; var long = 0.0
                while (true) {
                    long += sqrt((way.to.x - at.x) * (way.to.x - at.x) + (way.to.y - at.y) * (way.to.y - at.y))
                    if (long > ISLAND_ROUND_M) break
                    val next = ways[way.to]!!
                    val k = next.indexOfFirst { it.to === at }
                    val turn = next[(k + next.size - 1) % next.size]
                    at = way.to; way = turn
                    if (way === first) break
                    nodes.add(at); sides.add(way)
                }
                if (long > ISLAND_ROUND_M) continue
                done.addAll(sides)
                if (alleys.isNotEmpty() && sides.none { it.alley }) continue
                var area = 0.0
                for (i in nodes.indices) { val a = nodes[i]; val b = nodes[(i + 1) % nodes.size]; area += (a.x - start.x) * (b.y - start.y) - (b.x - start.x) * (a.y - start.y) }
                if (area < 20) continue
                /** Quanto terreno resta attorno a un punto, con le strade larghe [wide]; fuori dall'isola niente. */
                var room = least
                fun free(x: Double, y: Double, fixed: Boolean, wide: DoubleArray): Double {
                    var least = 1e9
                    var inside = false
                    for (i in nodes.indices) {
                        val a = nodes[i]; val b = nodes[(i + 1) % nodes.size]
                        if (a.y > y != b.y > y && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
                        val ex = b.x - a.x; val ey = b.y - a.y
                        val t = (((x - a.x) * ex + (y - a.y) * ey) / (ex * ex + ey * ey).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
                        val d = sqrt((x - a.x - ex * t).let { it * it } + (y - a.y - ey * t).let { it * it }) - wide[i]
                        // Accanto a chi non si sposta lo spazio deve esserci già.
                        least = min(least, if (fixed && sides[i].fixed && d < room) (d - room) * 10 else d)
                    }
                    return if (inside) least else -1e9
                }
                fun best(fixed: Boolean, wide: DoubleArray): Pair<P, Double> {
                    var c = P(0.0, 0.0); var v = -1e9
                    val x0 = nodes.minOf { it.x }; val x1 = nodes.maxOf { it.x }; val y0 = nodes.minOf { it.y }; val y1 = nodes.maxOf { it.y }
                    var step = max(1.0, max(x1 - x0, y1 - y0) / 16)
                    var x = x0
                    while (x <= x1) { var y = y0; while (y <= y1) { val f = free(x, y, fixed, wide); if (f > v) { v = f; c = P(x, y) }; y += step }; x += step }
                    while (step > 0.2) {
                        step /= 2
                        for (i in -2..2) for (j in -2..2) free(c.x + i * step, c.y + j * step, fixed, wide).let { f -> if (f > v) { v = f; c = P(c.x + i * step, c.y + j * step) } }
                    }
                    return c to v
                }
                val drawn = DoubleArray(sides.size) { sides[it].half }
                val real = best(false, DoubleArray(sides.size) { sides[it].real }).second
                if (real < ISLAND_REAL_M) continue
                val around = ArrayList<Pair<Node, Double>>(); val fixed = ArrayList<Boolean>()
                if (alleys.isNotEmpty()) {
                    // Qui si guarda solo se se ne vede un pezzo, con le strade larghe come sono disegnate.
                    val (middle, free) = best(false, drawn)
                    if (free < least) continue
                    for ((i, s) in sides.withIndex()) { around.add(s.from to 0.0); if (s.end !== sides[(i + 1) % sides.size].from) around.add(s.end to 0.0) }
                    out.add(Island(middle, free, around, BooleanArray(around.size)))
                    continue
                }
                // Si apre quanto basta per vederla, ma mai più grande di com'è: da lontano le strade attorno farebbero una curva che non c'è.
                room = min(least, real)
                // Se da vicino c'è già posto nessuno si sposta, ma va segnata lo stesso: se no il suo spazio, piccolo, si riempirebbe.
                val (middle, free) = best(false, drawn)
                val seen = free >= room
                val c = if (seen) middle else best(true, drawn).first
                fun need(s: Way) = if (seen) 0.0 else s.half + room
                for ((i, s) in sides.withIndex()) {
                    around.add(s.from to need(s)); fixed.add(s.fixed)
                    if (s.end !== sides[(i + 1) % sides.size].from) { around.add(s.end to need(s)); fixed.add(s.fixed) }
                }
                out.add(Island(c, room, around, fixed.toBooleanArray()))
            }
            return out
        }
    }
}
