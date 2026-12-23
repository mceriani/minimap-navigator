package it.minimapnav

import kotlin.math.abs

/** Un punto geografico semplice (latitudine, longitudine), comodo anche per le prove sul computer. */
data class LL(val lat: Double, val lon: Double)

/**
 * Un pezzo di strada: i suoi punti e il senso di marcia, come nei dati della mappa
 * (0 = doppio senso, 1 = si va solo nell'ordine dei punti, -1 = solo al contrario).
 */
class Road(val points: List<LL>, val oneway: Int = 0, val cls: String = "") {
    val forward get() = oneway >= 0
    val backward get() = oneway <= 0
}

/**
 * Costruisce un percorso finto per la simulazione di viaggio, unendo i pezzi di strada visibili
 * sulla mappa: parte dal punto più vicino all'auto e a ogni incrocio sceglie la strada che va
 * più dritta, senza mai tornare indietro e senza mai andare contromano.
 */
object DemoRoute {
    /** Quanto può distare una strada dalla fine del percorso per proseguire lì: solo l'imprecisione dei dati, non un salto. */
    private const val JOIN_M = 1.5
    private const val MAX_TURN = Math.PI * 0.55
    private const val MAX_GENERAL_TURN = Math.PI * 0.6
    private const val STUB_M = 6.0
    private const val MAX_STUB_TURN = Math.PI * 0.8
    /** Quante strade provare al massimo prima di accontentarsi del percorso più lungo trovato. */
    private const val MAX_TRIES = 600
    /** Metri di strada che devono esserci ancora oltre la fine del percorso, per non fermarsi in un vicolo cieco. */
    private const val LOOKAHEAD_M = 600.0

    fun build(roads: List<Road>, start: LL, heading: Double, maxLengthM: Double = 1500.0): List<LL> {
        val usable = splitAtCrossings(roads)

        // 1. Punto di partenza: il vertice più vicino all'auto da cui si può andare avanti senza andare contromano.
        var bestLine = -1
        var bestIdx = 0
        var bestD = Double.MAX_VALUE
        for ((li, l) in usable.withIndex()) for ((i, p) in l.points.withIndex()) {
            if (continuation(l, i, true).size < 2 && continuation(l, i, false).size < 2) continue
            val d = Geo.distance(start.lat, start.lon, p.lat, p.lon)
            if (d < bestD) { bestD = d; bestLine = li; bestIdx = i }
        }
        if (bestLine < 0) return emptyList()
        val first = usable[bestLine]
        val forward = continuation(first, bestIdx, true)
        val backward = continuation(first, bestIdx, false)
        val path = ArrayList<LL>()
        path.addAll(pickStraightest(listOf(forward, backward), heading) ?: forward.ifEmpty { backward })
        if (path.size < 2) return path
        val used = HashSet<Int>().apply { add(bestLine) }

        // 2. A ogni fine pezzo, cerco la continuazione più dritta tra le strade che passano lì.
        grow(path, usable, used, maxLengthM)
        return path
    }

    /**
     * Allunga un percorso già fatto con le strade date, partendo dalla sua fine e senza mai
     * tornare indietro (stesse regole delle svolte di [build]). Restituisce solo i punti nuovi.
     */
    fun extend(roads: List<Road>, path: List<LL>, addM: Double): List<LL> {
        if (path.size < 2) return emptyList()
        val p = ArrayList(path)
        grow(p, splitAtCrossings(roads), HashSet(), length(path) + addM)
        return p.subList(path.size, p.size).toList()
    }

    /**
     * Allunga il percorso prendendo a ogni incrocio la strada più dritta. Se finisce prima di [maxLengthM]
     * (vicolo cieco, o si potrebbe proseguire solo contromano) torna sui suoi passi e prova la strada
     * successiva. Cerca un po' oltre la lunghezza chiesta e poi toglie l'avanzo: così il percorso non finisce
     * mai in un punto da cui non si può proseguire, se c'è un'alternativa.
     */
    private fun grow(path: ArrayList<LL>, roads: List<Road>, used: HashSet<Int>, maxLengthM: Double) {
        val startLength = length(path)
        val goal = maxLengthM + LOOKAHEAD_M
        /** I percorsi finiti senza arrivare in fondo, dal più dritto al più girato, con i metri aggiunti. */
        val ends = ArrayList<Pair<List<List<LL>>, Double>>()
        var found: List<List<LL>>? = null
        var tries = 0

        /** Prova le strade dalla fine di [current] ([added] = pezzi già aggiunti). true quando può smettere. */
        fun explore(current: List<LL>, added: List<List<LL>>, currentM: Double): Boolean {
            if (currentM >= goal) { found = added; return true }
            for ((index, piece) in choices(current, roads, used)) {
                if (tries++ >= MAX_TRIES) { ends.add(added to currentM - startLength); return true }
                used.add(index)
                // Il punto di aggancio resta nel percorso, altrimenti la linea taglierebbe in diagonale fuori dalla strada.
                val next = if (Geo.distance(current.last().lat, current.last().lon, piece[0].lat, piece[0].lon) < 0.05) piece.drop(1) else piece
                if (explore(current + next, added + listOf(next), currentM + length(piece))) return true
                used.remove(index)
            }
            ends.add(added to currentM - startLength)
            return false
        }
        explore(path, emptyList(), startLength)
        // Se nessuno arriva in fondo (vicoli ciechi o fine dei dati) prendo il più dritto tra quelli abbastanza lunghi.
        val longest = ends.maxOfOrNull { it.second } ?: 0.0
        val best = found ?: ends.firstOrNull { it.second >= longest * 0.6 }?.first ?: return
        for (piece in best) {
            if (length(path) >= maxLengthM) break
            path.addAll(piece)
        }
    }

    /** Le strade che si possono prendere alla fine del percorso, dalla più dritta alla più girata. */
    private fun choices(path: List<LL>, roads: List<Road>, used: Set<Int>): List<Pair<Int, List<LL>>> {
        val end = path.last()
        val dir = endBearing(path)
        // Direzione "generale" degli ultimi 200 m: due svolte di fila dalla stessa parte farebbero
        // il giro dell'isolato e sembrerebbe di tornare indietro. Le escludo.
        // Con un percorso ancora corto uso il suo inizio, purché sia ad almeno 50 m.
        val back = pointBefore(path, 200.0)
            ?: path.first().takeIf { Geo.distance(it.lat, it.lon, end.lat, end.lon) >= 50.0 }
        val general = if (back != null) Geo.bearing(back.lat, back.lon, end.lat, end.lon) else null
        val options = ArrayList<Pair<Int, List<LL>>>()
        for ((index, road) in roads.withIndex()) {
            if (index in used) continue
            val l = road.points
            // Mi aggancio a qualsiasi punto della linea vicino alla fine, anche a metà di un tratto:
            // ai bordi delle tile i pezzi della stessa strada si sovrappongono senza avere vertici in comune.
            for (i in 1 until l.size) {
                val (t, d) = project(end, l[i - 1], l[i])
                if (d > JOIN_M) continue
                val q = LL(l[i - 1].lat + (l[i].lat - l[i - 1].lat) * t, l[i - 1].lon + (l[i].lon - l[i - 1].lon) * t)
                if (road.forward) options.add(index to (listOf(q) + l.subList(i, l.size)))
                if (road.backward) options.add(index to (listOf(q) + l.subList(0, i).reversed()))
            }
        }
        // Entrando in una rotonda il pezzo fino al prossimo punto può essere di pochi metri e puntare quasi all'indietro.
        // A senso unico non è un'inversione.
        fun stub(o: Pair<Int, List<LL>>) = roads[o.first].oneway != 0 && length(o.second) < STUB_M
        return options
            .filter { length(it.second) > 1.0 }
            .map { it to abs(Geo.angleDiff(startBearing(it.second), dir)) }
            .filter { it.second < if (stub(it.first)) MAX_STUB_TURN else MAX_TURN }
            .filter { o -> general == null || stub(o.first) || abs(Geo.angleDiff(startBearing(o.first.second), general)) < MAX_GENERAL_TURN }
            .sortedBy { it.second }
            .map { it.first }
    }

    /**
     * Divide le strade agli incroci: nei dati una via è spesso una linea sola che ne attraversa molte altre,
     * e senza questo si potrebbe svoltare soltanto dove la linea finisce.
     */
    fun splitAtCrossings(roads: List<Road>): List<Road> {
        val uses = HashMap<LL, Int>()
        for (r in roads) for (p in r.points.toSet()) uses[p] = (uses[p] ?: 0) + 1
        val out = ArrayList<Road>()
        for (r in roads) {
            var from = 0
            for (i in 1 until r.points.size) {
                if (i < r.points.size - 1 && (uses[r.points[i]] ?: 0) < 2) continue
                out.add(Road(r.points.subList(from, i + 1).toList(), r.oneway, r.cls))
                from = i
            }
        }
        return out
    }

    /** Il punto [d] metri prima della fine del percorso, o null se il percorso è più corto. */
    private fun pointBefore(path: List<LL>, d: Double): LL? {
        var left = d
        for (i in path.size - 1 downTo 1) {
            val seg = Geo.distance(path[i - 1].lat, path[i - 1].lon, path[i].lat, path[i].lon)
            if (left <= seg) return at(listOf(path[i], path[i - 1]), left).first
            left -= seg
        }
        return null
    }

    /** Velocità credibile in km/h per il tipo di strada (campo "class" della mappa, che non ha i limiti veri). */
    fun speedLimitKmh(roadClass: String): Double = when (roadClass) {
        "motorway" -> 120.0
        "trunk" -> 80.0
        else -> 50.0
    }

    /** Proiezione di [p] sul tratto a-b: posizione lungo il tratto (0..1) e distanza in metri. */
    fun project(p: LL, a: LL, b: LL): Pair<Double, Double> {
        val kx = Math.cos(Math.toRadians(p.lat)) * 111_320.0
        val ky = 110_540.0
        val bx = (b.lon - a.lon) * kx
        val by = (b.lat - a.lat) * ky
        val px = (p.lon - a.lon) * kx
        val py = (p.lat - a.lat) * ky
        val len2 = bx * bx + by * by
        val t = if (len2 > 0) ((px * bx + py * by) / len2).coerceIn(0.0, 1.0) else 0.0
        val dx = px - bx * t
        val dy = py - by * t
        return t to Math.sqrt(dx * dx + dy * dy)
    }

    /** I punti di una strada a partire dall'indice dato, in avanti o all'indietro. Vuoto se sarebbe contromano. */
    private fun continuation(r: Road, i: Int, forward: Boolean): List<LL> = when {
        forward && r.forward -> r.points.subList(i, r.points.size).toList()
        !forward && r.backward -> r.points.subList(0, i + 1).reversed()
        else -> emptyList()
    }

    /** Direzione degli ultimi metri del percorso (verso la fine). */
    fun endBearing(l: List<LL>): Double = startBearing(l.asReversed()) + Math.PI

    /** Il percorso fino a [d] metri dall'inizio (tutto, se è più corto). */
    fun cut(path: List<LL>, d: Double): List<LL> {
        if (path.size < 2) return path
        val out = arrayListOf(path[0])
        var left = d
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
            if (left <= seg) {
                if (left > 0) out.add(at(listOf(a, b), left).first)
                return out
            }
            out.add(b)
            left -= seg
        }
        return out
    }

    /** Il pezzo di percorso ancora da fare dopo [d] metri: quello già fatto non va più colorato. */
    fun remaining(path: List<LL>, d: Double): List<LL> {
        var left = d
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
            if (left < seg) return listOf(at(path, d).first) + path.subList(i, path.size)
            left -= seg
        }
        return emptyList()
    }

    /** Direzione dei primi metri di una linea. */
    fun startBearing(l: List<LL>): Double {
        // Direzione dei primi metri (almeno 10 m, se ci sono), per non farsi ingannare da punti vicinissimi.
        val a = l[0]
        var b = l[1]
        for (p in l.drop(1)) { b = p; if (Geo.distance(a.lat, a.lon, p.lat, p.lon) > 10) break }
        return Geo.bearing(a.lat, a.lon, b.lat, b.lon)
    }

    private fun pickStraightest(options: List<List<LL>>, heading: Double): List<LL>? =
        options.filter { it.size >= 2 }.minByOrNull { abs(Geo.angleDiff(startBearing(it), heading)) }

    fun length(l: List<LL>): Double {
        var s = 0.0
        for (i in 1 until l.size) s += Geo.distance(l[i - 1].lat, l[i - 1].lon, l[i].lat, l[i].lon)
        return s
    }

    /** Un angolo più stretto di così, con accanto un tratto lungo al massimo [HOOK_M], è un gancio; fino a [SPIKE_M] se torna proprio indietro. */
    private const val SPIKE_TURN = Math.PI * 0.55
    private const val BACK_TURN = Math.PI * 0.85
    private const val HOOK_M = 2.5
    private const val SPIKE_M = 8.0

    /**
     * Toglie i punti in cui il percorso va oltre un incrocio e torna subito indietro: la fine di una via e la via che incrocia non
     * coincidono al centimetro, e la linea disegnata spessa ci faceva una gobba. [keep] = punti da non toccare (le rotonde).
     */
    fun trimSpikes(path: List<LL>, keep: (LL) -> Boolean): List<LL> {
        val out = ArrayList(path)
        var i = 1
        while (i < out.size - 1) {
            val (a, p, b) = out.subList(i - 1, i + 2).toList()
            val turn = abs(Geo.angleDiff(Geo.bearing(p.lat, p.lon, b.lat, b.lon), Geo.bearing(a.lat, a.lon, p.lat, p.lon)))
            val before = Geo.distance(a.lat, a.lon, p.lat, p.lon)
            val after = Geo.distance(p.lat, p.lon, b.lat, b.lon)
            val hook = minOf(before, after)
            if (turn < SPIKE_TURN || hook > (if (turn > BACK_TURN) SPIKE_M else HOOK_M) ||
                // Entrando o uscendo da una rotonda il punto si può togliere solo se resta sull'anello quello prima o quello dopo.
                keep(p) && (hook > HOOK_M || !keep(a) && !keep(b))) { i++; continue }
            // Il tratto corto sta tra p e un vicino: al posto dei due resta il punto in cui le due vie si incrociano davvero.
            val first = if (after <= before) i else i - 1
            val corner = if (first < 1 || first + 2 > out.size - 1 || keep(out[first]) || keep(out[first + 1])) null
                else crossing(out[first - 1], out[first], out[first + 1], out[first + 2])
            if (corner != null) {
                out[first] = corner
                out.removeAt(first + 1)
            } else out.removeAt(i)
            i = (i - 1).coerceAtLeast(1)
        }
        return out
    }

    /** Dove si incrociano la retta per [a] e [b] e quella per [c] e [d], se è a meno di [HOOK_M] sia da [b] sia da [c]. */
    private fun crossing(a: LL, b: LL, c: LL, d: LL): LL? {
        val k = Math.cos(Math.toRadians(b.lat))
        fun x(p: LL) = (p.lon - b.lon) * k
        fun y(p: LL) = p.lat - b.lat
        val ux = -x(a); val uy = -y(a)
        val vx = x(d) - x(c); val vy = y(d) - y(c)
        val cross = ux * vy - uy * vx
        if (cross == 0.0) return null
        val t = (x(c) * vy - y(c) * vx) / cross
        val p = LL(b.lat + uy * t, b.lon + ux * t / k)
        return p.takeIf { listOf(b, c).all { q -> Geo.distance(q.lat, q.lon, p.lat, p.lon) < HOOK_M } }
    }

    /** Un gradino è lungo al massimo così, e la strada prima e dopo va nella stessa direzione. */
    private const val STEP_MAX_M = 8.0
    private const val STEP_SAME_WAY = 0.35
    private const val STEP_BEND = 0.5
    /** Su quanti metri prima e dopo si addolcisce, provando dal più lungo, e quanto può allontanarsi dalla strada. */
    private val STEP_EASE_M = listOf(20.0, 14.0, 9.0)
    private const val STEP_AWAY_M = 2.6

    /**
     * Toglie i gradini: dove due vie si incontrano sfalsate di pochi metri il percorso farebbe destra e subito sinistra. Chi
     * guida va dritto, e la linea ci passa con una curva appena accennata. [keep] = punti da non toccare (le rotonde).
     */
    fun easeSteps(path: List<LL>, keep: (LL) -> Boolean): List<LL> {
        var out = path
        var i = 1
        while (i < out.size - 2) {
            val a = out[i - 1]; val p = out[i]
            val dir = Geo.bearing(a.lat, a.lon, p.lat, p.lon)
            var j = i
            var m = 0.0
            var eased: Pair<List<LL>, Int>? = null
            while (j + 2 < out.size && eased == null) {
                m += Geo.distance(out[j].lat, out[j].lon, out[j + 1].lat, out[j + 1].lon)
                if (m > STEP_MAX_M) break
                j++
                eased = ease(out, i, j, dir, keep)
            }
            if (eased == null) i++ else { out = eased.first; i = eased.second }
        }
        return out
    }

    /** Il percorso con il gradino tra i punti [i] e [j] addolcito e il punto da cui proseguire, o null se non è un gradino. */
    private fun ease(path: List<LL>, i: Int, j: Int, dir: Double, keep: (LL) -> Boolean): Pair<List<LL>, Int>? {
        val dirAfter = Geo.bearing(path[j].lat, path[j].lon, path[j + 1].lat, path[j + 1].lon)
        val dirStep = Geo.bearing(path[i].lat, path[i].lon, path[j].lat, path[j].lon)
        if (abs(Geo.angleDiff(dirAfter, dir)) > STEP_SAME_WAY || abs(Geo.angleDiff(dirStep, dir)) < STEP_BEND) return null
        val from = length(path.subList(0, i + 1))
        val to = from + length(path.subList(i, j + 1))
        val total = length(path)
        for (l in STEP_EASE_M) {
            if (from - l < 0 || to + l > total) continue
            val (p0, d0) = at(path, from - l)
            val (p1, d1) = at(path, to + l)
            val old = cut(remaining(path, from - l), to - from + 2 * l)
            if (old.any(keep)) return null
            val span = Geo.distance(p0.lat, p0.lon, p1.lat, p1.lon)
            val k = Math.cos(Math.toRadians(p0.lat))
            // Curva di Hermite: parte e arriva nella direzione della strada.
            val curve = (0..12).map { n ->
                val t = n / 12.0
                val h1 = t * t * t - 2 * t * t + t
                val h3 = t * t * t - t * t
                val h2 = -2 * t * t * t + 3 * t * t
                val north = (h1 * Math.cos(d0) + h3 * Math.cos(d1)) * span / 111_320.0
                val east = (h1 * Math.sin(d0) + h3 * Math.sin(d1)) * span / 111_320.0 / k
                LL(p0.lat + (p1.lat - p0.lat) * h2 + north, p0.lon + (p1.lon - p0.lon) * h2 + east)
            }
            if (curve.any { c -> old.zipWithNext().minOf { (a, b) -> project(c, a, b).second } > STEP_AWAY_M }) continue
            val before = cut(path, from - l).dropLast(1)
            return before + curve + remaining(path, to + l).drop(1) to before.size + curve.size - 1
        }
        return null
    }

    /**
     * Direzione in cui girare la mappa a [d] metri: da poco dietro l'auto a poco davanti. Così la mappa comincia a girare
     * appena prima della curva, e non dà uno strattone dove due vie si incontrano sfalsate di pochi metri.
     */
    fun mapBearing(path: List<LL>, d: Double): Double {
        val a = at(path, (d - 6).coerceAtLeast(0.0)).first
        val b = at(path, d + 20).first
        return if (Geo.distance(a.lat, a.lon, b.lat, b.lon) > 5) Geo.bearing(a.lat, a.lon, b.lat, b.lon) else at(path, d).second
    }

    /** La mappa non segue una piega che finisce entro questi metri e si allontana al massimo di questi gradi. */
    private const val SWAY_M = 64.0
    private const val SWAY_DEG = 22.0
    /** Quanto può restare girata dopo la piega: prima si cercano quelle che tornano giuste, poi le altre. */
    private val SWAY_BACK_DEG = listOf(1.0, 4.0)

    /**
     * [mapBearing] ogni [step] metri per tutto il percorso, in radianti senza salti, ma ferma dove la strada piega appena e torna
     * subito com'era (un incrocio sfalsato): la mappa altrimenti dondolerebbe di qua e di là mentre si va dritti.
     */
    fun mapBearings(path: List<LL>, step: Double): DoubleArray {
        val out = DoubleArray((length(path) / step).toInt() + 1)
        for (i in out.indices) {
            val b = mapBearing(path, i * step)
            out[i] = if (i == 0) b else out[i - 1] + Geo.angleDiff(b, out[i - 1])
        }
        val far = (SWAY_M / step).toInt()
        val away = Math.toRadians(SWAY_DEG)
        val road = out.copyOf()
        for (back in SWAY_BACK_DEG.map(Math::toRadians)) {
            var i = 0
            while (i < out.size - 2) {
                val j = (minOf(i + far, out.size - 1) downTo i + 2).firstOrNull { j ->
                    abs(out[j] - out[i]) < back && (i..j).all { abs(road[it] - out[i]) < away }
                }
                if (j == null) { i++; continue }
                for (k in i + 1 until j) out[k] = out[i] + (out[j] - out[i]) * (k - i) / (j - i)
                i = j
            }
        }
        return out
    }

    /** La curva si misura su questi metri, e si guarda da un po' prima a un po' dopo l'auto. */
    private const val BEND_M = 20.0
    private const val BEND_AROUND_M = 10.0

    /**
     * Quanto è stretta la curva più stretta attorno a ogni punto, ogni [step] metri: 0 dritto, 1 un angolo retto o di più. Non basta guardare
     * il punto dove sta l'auto: nelle rotonde si piega a destra, poi a sinistra, poi a destra, e tra una piega e l'altra sembrerebbe dritto.
     */
    fun bends(path: List<LL>, step: Double): DoubleArray {
        val dir = DoubleArray((length(path) / step).toInt() + 1) { at(path, it * step).second }
        val span = (BEND_M / step).toInt()
        val around = (BEND_AROUND_M / step).toInt()
        fun bend(i: Int): Double {
            val a = i.coerceIn(0, dir.size - 1)
            return (abs(Geo.angleDiff(dir[(i + span).coerceIn(a, dir.size - 1)], dir[a])) / (Math.PI / 2)).coerceAtMost(1.0)
        }
        return DoubleArray(dir.size) { i -> (i - around..i + around).maxOf(::bend) }
    }

    /** I punti di [path] ogni [step] metri dall'inizio, ognuno con la direzione. Come [at], ma in un giro solo. */
    fun steps(path: List<LL>, step: Double): List<Pair<LL, Double>> {
        val out = ArrayList<Pair<LL, Double>>()
        var next = 0.0
        for ((a, b) in path.zipWithNext()) {
            val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
            val dir = Geo.bearing(a.lat, a.lon, b.lat, b.lon)
            while (next <= seg && seg > 0) {
                val t = next / seg
                out.add(LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t) to dir)
                next += step
            }
            next -= seg
        }
        return out
    }

    /** Punto e direzione a [d] metri dall'inizio del percorso. */
    fun at(path: List<LL>, d: Double): Pair<LL, Double> {
        var left = d
        for (i in 1 until path.size) {
            val a = path[i - 1]
            val b = path[i]
            val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
            if (left <= seg || i == path.size - 1) {
                val t = if (seg > 0) (left / seg).coerceIn(0.0, 1.0) else 0.0
                return LL(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t) to Geo.bearing(a.lat, a.lon, b.lat, b.lon)
            }
            left -= seg
        }
        return path.last() to 0.0
    }
}
