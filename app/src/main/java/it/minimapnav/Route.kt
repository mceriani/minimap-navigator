package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/** Una corsia prima di un incrocio, da sinistra a destra. */
class TurnLane(
    /** Le direzioni della freccia dipinta a terra, con i nomi di OSRM: "straight", "slight right". */
    val arrows: List<String>,
    /** Da qui si può andare dove va il percorso, e quale delle sue frecce lo dice (vuoto se nessuna). */
    val good: Boolean, val arrow: String,
)

/** Un incrocio attraversato dal percorso, e com'è la strada da lì al prossimo. */
class Crossing(
    /** Metri dall'inizio del percorso e punto corrispondente della linea. */
    val m: Double, val index: Int,
    /** In quante strade si può entrare da qui, compresa quella del percorso. */
    val ways: Int,
    val motorway: Boolean, val tunnel: Boolean, val toll: Boolean,
    /** Secondi per arrivare al prossimo incrocio. */
    val seconds: Double,
    /** Sigla o nome della strada. */
    val road: String = "",
    /** C'è un casello con la sbarra. */
    val gate: Boolean = false,
    /** Le corsie con cui ci si arriva. Vuoto se la mappa non le ha, ed è così quasi sempre. */
    val lanes: List<TurnLane> = emptyList(),
)

/**
 * Un percorso calcolato: la linea, gli incroci e le manovre. Le distanze sono metri lungo la linea, dall'inizio.
 * [number] distingue un percorso da quello ricalcolato dopo.
 */
class Route(val number: Int, val points: List<LL>, val crossings: List<Crossing>, val plan: List<Maneuver>) {
    /** Metri dall'inizio di ogni punto. */
    val along: DoubleArray = along(points)
    val length = along.last()
    val seconds = crossings.sumOf { it.seconds }
    val hasTolls = crossings.any { it.toll }
    private val gates = crossings.filter { it.gate }.map { it.m }

    /** Le gallerie, in metri. Quelle separate da pochi metri all'aperto valgono come una: lì il GPS non fa in tempo a tornare. */
    val tunnels: List<ClosedFloatingPointRange<Double>> = run {
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        for ((i, c) in crossings.withIndex()) {
            if (!c.tunnel) continue
            val end = crossings.getOrNull(i + 1)?.m ?: length
            val last = out.lastOrNull()
            if (last != null && c.m - last.endInclusive < TUNNEL_GAP_M) out[out.size - 1] = last.start..end else out.add(c.m..end)
        }
        out
    }

    /** Le corsie prima di una manovra di [plan]. Vuoto se non si sanno. */
    fun lanes(m: Maneuver): List<TurnLane> = if (m.turn == Turn.ARRIVE) emptyList() else crossings.firstOrNull { it.lanes.isNotEmpty() && abs(it.m - m.distanceM) < 1 }?.lanes.orEmpty()

    /** Vicino a un casello: la linea passa da una corsia sola, ma chi ne prende un'altra è sulla strada giusta. */
    fun atGate(m: Double) = gates.any { m > it - GATE_BEFORE_M && m < it + GATE_AFTER_M }

    /** Secondi che mancano all'arrivo da [m] metri. */
    fun timeLeft(m: Double): Double {
        val i = crossingAt(m)
        val c = crossings.getOrNull(i) ?: return 0.0
        val end = crossings.getOrNull(i + 1)?.m ?: length
        val part = if (end > c.m) ((end - m) / (end - c.m)).coerceIn(0.0, 1.0) else 0.0
        return c.seconds * part + crossings.subList(i + 1, crossings.size).sumOf { it.seconds }
    }

    /** L'ultimo incrocio prima di [m] metri. */
    fun crossingAt(m: Double): Int {
        var a = 0
        var b = crossings.size - 1
        while (a < b) {
            val mid = (a + b + 1) / 2
            if (crossings[mid].m <= m) a = mid else b = mid - 1
        }
        return a
    }

    /** Autostrada o strada che si percorre veloce, come le superstrade, dopo l'incrocio [i]. */
    fun fastAfter(i: Int): Boolean {
        val c = crossings.getOrNull(i) ?: return false
        if (c.motorway) return true
        // Un pezzo di pochi metri ha dentro il tempo dell'incrocio: guardo la velocità su almeno 200 m.
        var j = i
        var s = 0.0
        while (j < crossings.size && (crossings.getOrNull(j)?.m ?: length) - c.m < FAST_OVER_M) s += crossings[j++].seconds
        val end = crossings.getOrNull(j)?.m ?: length
        return s > 0 && (end - c.m) / s > FAST_MS
    }

    /**
     * Si arriva veloci all'incrocio [i]: conta la strada prima, non quella in cui si entra, perché dopo l'uscita da una superstrada c'è una rampa
     * lenta.
     */
    fun fastBefore(i: Int): Boolean {
        if (i < 1) return false
        if (crossings[i - 1].motorway) return true
        var j = i
        var s = 0.0
        while (j > 0 && crossings[i].m - crossings[j].m < FAST_OVER_M) s += crossings[--j].seconds
        return s > 0 && (crossings[i].m - crossings[j].m) / s > FAST_MS
    }

    /**
     * La manovra [turn] all'incrocio [i] va annunciata presto, come in autostrada. "Gira a destra" detto così lontano, con un altro bivio in
     * mezzo, manderebbe nella via sbagliata: lì si aspetta di averlo passato.
     */
    private fun early(turn: Turn, i: Int): Boolean {
        if (!fastBefore(i)) return false
        val m = crossings[i].m
        return turn !in SQUARE || crossings.subList(0, i).none { it.ways > 1 && m - it.m in SAME_PLACE_M..EARLY_M }
    }

    /** Il punto a [m] metri e la direzione della linea lì, in radianti. */
    fun at(m: Double): Pair<LL, Double> {
        val i = segmentAt(m)
        val a = points[i]
        val b = points[i + 1]
        val seg = along[i + 1] - along[i]
        val t = if (seg > 0) ((m - along[i]) / seg).coerceIn(0.0, 1.0) else 0.0
        return LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t) to Geo.bearing(a.lat, a.lon, b.lat, b.lon)
    }

    /** Il tratto della linea che contiene [m] metri. */
    fun segmentAt(m: Double): Int {
        var a = 0
        var b = points.size - 2
        while (a < b) {
            val mid = (a + b + 1) / 2
            if (along[mid] <= m) a = mid else b = mid - 1
        }
        return a
    }

    companion object {
        private val EUROPE = Regex("E\\s?\\d+")
        private val RAMPS = setOf(Turn.EXIT_LEFT, Turn.EXIT_RIGHT, Turn.FORK_LEFT, Turn.FORK_RIGHT)
        private val SQUARE = setOf(Turn.LEFT, Turn.RIGHT, Turn.SHARP_LEFT, Turn.SHARP_RIGHT, Turn.UTURN_LEFT)
        /** Dove si dice "gira adesso" arrivando veloci. Un incrocio più vicino del primo valore è un pezzo di quello della svolta. */
        private const val EARLY_M = 300.0
        private const val SAME_PLACE_M = 15.0
        private const val TUNNEL_GAP_M = 200.0
        private const val FAST_OVER_M = 200.0
        /** Fin dove si allargano e si richiudono le corsie di un casello. */
        private const val GATE_BEFORE_M = 300.0
        private const val GATE_AFTER_M = 300.0
        /**
         * Da quanti metri al secondo una strada è veloce. Il motore non dà i limiti ma le medie di chi ci guida: in Italia una superstrada ne ha
         * da 62 a 100 all'ora, una provinciale fuori dai paesi attorno a 47.
         */
        private const val FAST_MS = 60 / 3.6
        /** Quanto prima e dopo una rotonda si guarda la direzione delle strade: attaccato all'anello curvano. */
        private const val RING_LOOK_M = 25.0

        private fun along(p: List<LL>) = DoubleArray(p.size).also { a ->
            for (i in 1 until p.size) a[i] = a[i - 1] + Geo.distance(p[i - 1].lat, p[i - 1].lon, p[i].lat, p[i].lon)
        }

        /** Legge la risposta di Valhalla in formato OSRM. Null se non c'è un percorso. */
        fun parse(json: String, number: Int): Route? {
            val r = JSONObject(json).optJSONArray("routes")?.optJSONObject(0) ?: return null
            // I punti doppi non servono e danno tratti senza direzione, ma gli incroci li contano: tengo la corrispondenza.
            val raw = Polyline.decode(r.getString("geometry"))
            val place = IntArray(raw.size)
            val points = ArrayList<LL>()
            for ((i, p) in raw.withIndex()) {
                if (points.lastOrNull() != p) points.add(p)
                place[i] = points.size - 1
            }
            if (points.size < 2) return null
            val along = along(points)
            val steps = r.getJSONArray("legs").objects().flatMap { it.getJSONArray("steps").objects() }
            val crossings = ArrayList<Crossing>()
            for (s in steps) for (c in s.getJSONArray("intersections").objects()) {
                val i = place[c.getInt("geometry_index").coerceIn(0, raw.size - 1)]
                val classes = c.optJSONArray("classes")?.strings().orEmpty()
                crossings.add(Crossing(along[i], i, c.getJSONArray("entry").let { e -> (0 until e.length()).count { k -> e.getBoolean(k) } },
                    "motorway" in classes, "tunnel" in classes, "toll" in classes, c.optDouble("duration", 0.0), ref(s.optString("ref")).ifEmpty { s.optString("name") },
                    // I portali senza sbarra non hanno corsie diverse.
                    c.optJSONObject("toll_collection")?.optString("type") == "toll_booth", lanes(c)))
            }
            // L'ultimo incrocio di ogni indicazione arriva senza la sua durata: è quella che manca al totale dell'indicazione.
            var k = 0
            for (s in steps) {
                val list = s.getJSONArray("intersections").objects()
                val missing = list.indices.filter { !list[it].has("duration") }
                val known = list.sumOf { it.optDouble("duration", 0.0) }
                for (i in missing) crossings[k + i] = crossings[k + i].timed(max(0.0, s.getDouble("duration") - known) / missing.size)
                k += list.size
            }
            val route = Route(number, points, crossings, emptyList())
            return Route(number, points, crossings, plan(route, steps, number))
        }

        private fun Crossing.timed(s: Double) = Crossing(m, index, ways, motorway, tunnel, toll, s, road, gate, lanes)

        private fun lanes(c: JSONObject): List<TurnLane> {
            val l = c.optJSONArray("lanes")?.objects()?.map { TurnLane(it.optJSONArray("indications")?.strings().orEmpty(), it.optBoolean("valid"), it.optString("valid_indication")) }.orEmpty()
            // Se non dicono da che parte stare non servono.
            return if (l.any { it.good }) l else emptyList()
        }

        private fun plan(route: Route, steps: List<JSONObject>, number: Int): List<Maneuver> {
            val out = ArrayList<Maneuver>()
            var first = 0
            for ((n, s) in steps.withIndex()) {
                val list = s.getJSONArray("intersections").objects()
                val c = route.crossings[first]
                val end = route.crossings.getOrNull(first + list.size)?.m ?: route.length
                val man = s.getJSONObject("maneuver")
                val type = man.getString("type")
                val turn = turn(type, man.optString("modifier"))
                if (turn != null) {
                    val ring = turn == Turn.ROUNDABOUT
                    // Da una rotonda si esce con l'indicazione dopo: è quella che sa in che strada si va.
                    val into = if (ring) steps.getOrNull(n + 1)?.takeIf { it.getJSONObject("maneuver").getString("type").startsWith("exit") } ?: s else s
                    val signs = into.optString("destinations")
                    // La strada in cui si entra. Il cartello parla anche di quelle più avanti: "SP30, A7: ABBIATEGRASSO" sta sulla SP30.
                    // Su una rampa invece la sigla del cartello è proprio dove si va, e la rampa di suo spesso non ne ha.
                    val own = ref(into.optString("ref"))
                    val ramp = turn in RAMPS || type == "on ramp"
                    val ref = if (own.isEmpty() || EUROPE.matches(own)) (if (ramp) signRef(signs) else "").ifEmpty { own } else own
                    val street = into.optString("name").ifEmpty { ref }
                    val entry = route.at(max(0.0, c.m - RING_LOOK_M / 2)).second
                    out.add(Maneuver(
                        turn, if (turn == Turn.ARRIVE) route.length else c.m, route.points[c.index],
                        street = street,
                        exit = if (ring) exitNumber(list) else 0,
                        lengthM = if (ring) end - c.m else 0.0,
                        degrees = if (ring) side(route.at(end + RING_LOOK_M / 2).second, entry) else 0.0,
                        others = if (ring) others(list, entry) else emptyList(),
                        ref = ref, toward = toward(signs, ref, street), fast = route.early(turn, first), key = number * 1000 + out.size + 1))
                }
                first += list.size
            }
            return out
        }

        /**
         * Che uscita si prende: una più degli incroci dell'anello, dopo l'entrata, dove si poteva uscire. Il motore ha un numero suo, ma in
         * certe installazioni risponde sempre 2: contate qui, le uscite sono le stesse che si vedono disegnate.
         */
        private fun exitNumber(list: List<JSONObject>) = 1 + list.drop(1).count { c ->
            c.getJSONArray("entry").let { e -> (0 until e.length()).count { e.getBoolean(it) } } > 1
        }

        /** Le altre uscite della rotonda. La strada appena lasciata e quella che si prende non contano. */
        private fun others(list: List<JSONObject>, entry: Double): List<Double> = list.drop(1).flatMap { c ->
            val e = c.getJSONArray("entry")
            val b = c.getJSONArray("bearings")
            (0 until b.length()).filter { e.getBoolean(it) && it != c.optInt("out", -1) }.map { side(Math.toRadians(b.getDouble(it)), entry) }
        }

        /** Direzione rispetto a come si entra, in gradi: 0 dritto, destra positiva. In rotonda oltre 150 a destra si è già girato a sinistra. */
        private fun side(bearing: Double, entry: Double) = Math.toDegrees(Geo.angleDiff(bearing, entry)).let { if (it > 150) it - 360 else it }

        /** La manovra da mostrare, o null quando non c'è niente da fare: la strada cambia solo nome, o le corsie si uniscono. */
        private fun turn(type: String, modifier: String): Turn? = when (type) {
            "arrive" -> Turn.ARRIVE
            "roundabout", "rotary" -> Turn.ROUNDABOUT
            "off ramp" -> if ("left" in modifier) Turn.EXIT_LEFT else Turn.EXIT_RIGHT
            "fork" -> if ("left" in modifier) Turn.FORK_LEFT else if ("right" in modifier) Turn.FORK_RIGHT else null
            "turn", "end of road", "on ramp" -> byModifier(modifier)
            // La strada resta la stessa: la si annuncia solo se gira davvero.
            "continue" -> byModifier(modifier).takeIf { it != Turn.SLIGHT_LEFT && it != Turn.SLIGHT_RIGHT }
            else -> null
        }

        private fun byModifier(modifier: String): Turn? = when (modifier) {
            "uturn" -> Turn.UTURN_LEFT
            "sharp left" -> Turn.SHARP_LEFT
            "left" -> Turn.LEFT
            "slight left" -> Turn.SLIGHT_LEFT
            "slight right" -> Turn.SLIGHT_RIGHT
            "right" -> Turn.RIGHT
            "sharp right" -> Turn.SHARP_RIGHT
            else -> null
        }

        /** Tra le sigle di una strada ("E 62; A7") quella scritta sui cartelli italiani: prima l'autostrada, per ultima l'europea. */
        fun ref(all: String): String = all.split(";", ",").map { it.trim() }.filter { it.isNotEmpty() }
            .minByOrNull { if (Regex("(A|RA|T)\\s?\\d.*").matches(it)) 0 else if (EUROPE.matches(it)) 2 else 1 }.orEmpty()

        /** Da "SS617, A1 A21: CREMONA" la prima sigla, cioè la strada che si raggiunge subito. */
        fun signRef(destinations: String): String = if (":" !in destinations) "" else destinations.substringBefore(":").split(",", ";")
            .mapNotNull { Regex("(?i)^(?:RA|SS|SR|SP|NSA|A|T)(?:ex)?(?:SS)?\\s?\\d+\\p{L}*").find(it.trim())?.value }.firstOrNull().orEmpty()

        /** Da "A7, A50: GENOVA, Aeroporti" la prima direzione, saltando quelle già dette: "A51 verso A51" non serve. */
        fun toward(destinations: String, vararg said: String): String = destinations.substringAfter(":").split(",", ";").map { it.trim() }
            .firstOrNull { d -> said.none { it.isNotEmpty() && it.filterNot(Char::isWhitespace).equals(d.filterNot(Char::isWhitespace), true) } }.orEmpty()

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    }
}

/** Linee scritte come testo, sei decimali: è il formato di Valhalla. Google ne usa cinque. */
object Polyline {
    fun decode(s: String, digits: Double = 1e6): List<LL> {
        val out = ArrayList<LL>()
        var i = 0
        var lat = 0L
        var lon = 0L
        fun next(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                val b = s[i++].code - 63
                r = r or ((b and 31).toLong() shl shift)
                shift += 5
                if (b < 32) return if (r and 1L != 0L) (r shr 1).inv() else r shr 1
            }
        }
        while (i < s.length) {
            lat += next()
            lon += next()
            out.add(LL(lat / digits, lon / digits))
        }
        return out
    }

    fun encode(p: List<LL>): String = buildString {
        var lat = 0L
        var lon = 0L
        fun put(d: Long) {
            var v = if (d < 0) (d shl 1).inv() else d shl 1
            while (v >= 32) {
                append(((v and 31L or 32L) + 63).toInt().toChar())
                v = v shr 5
            }
            append((v + 63).toInt().toChar())
        }
        for (q in p) {
            val a = Math.round(q.lat * 1e6)
            val b = Math.round(q.lon * 1e6)
            put(a - lat)
            put(b - lon)
            lat = a
            lon = b
        }
    }
}
