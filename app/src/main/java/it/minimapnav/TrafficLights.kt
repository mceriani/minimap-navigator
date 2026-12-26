package it.minimapnav

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Un semaforo da disegnare: dove, e se è sul percorso (più grande, di fianco alla linea) o no. [on]: il suo punto sulla strada, che
 * non cambia con lo zoom. [way]: la direzione con cui ci si passa, che distingue due passaggi dallo stesso incrocio.
 */
class LightIcon(val at: LL, val onRoute: Boolean, val on: LL = at, val way: Double = 0.0)

/**
 * I semafori d'Italia, da OpenStreetMap. La mappa di OpenFreeMap non li ha, quindi stanno in un file dentro l'app, scritto
 * da scripts/semafori.py (lì c'è anche il formato). Si leggono solo i quadretti che servono.
 */
class TrafficLights(private val data: ByteArray) {
    private class Cell(val offset: Int, val count: Int)
    private val cells = HashMap<Pair<Int, Int>, Cell>()
    private val read = HashMap<Pair<Int, Int>, List<LL>>()

    init {
        val b = ByteBuffer.wrap(data)
        require(data.size > 8 && String(data, 0, 4, Charsets.US_ASCII) == "SEM1") { "file dei semafori non valido" }
        b.position(4)
        val n = b.int
        val index = List(n) { Triple(b.short.toInt(), b.short.toInt(), b.int) }
        // Non c'è scritto dove comincia ogni quadretto: si contano i punti, due numeri ciascuno.
        var at = b.position()
        for ((row, col, count) in index) {
            cells[row to col] = Cell(at, count)
            var numbers = count * 2
            while (numbers > 0) if (data[at++] >= 0) numbers--
        }
    }

    val size get() = cells.values.sumOf { it.count }

    /** I semafori entro [meters] metri da [p]. */
    @Synchronized
    fun near(p: LL, meters: Double): List<LL> {
        val (north, east) = Geo.move(p.lat, p.lon, PI / 4, meters * 1.5)
        val (south, west) = Geo.move(p.lat, p.lon, PI * 5 / 4, meters * 1.5)
        val out = ArrayList<LL>()
        for (row in floor(south * 10).toInt()..floor(north * 10).toInt()) for (col in floor(west * 10).toInt()..floor(east * 10).toInt())
            read.getOrPut(row to col) { points(row, col) }.filterTo(out) { Geo.distance(p.lat, p.lon, it.lat, it.lon) <= meters }
        return out
    }

    private fun points(row: Int, col: Int): List<LL> {
        val cell = cells[row to col] ?: return emptyList()
        var i = cell.offset
        fun number(): Int {
            var n = 0L
            var shift = 0
            do {
                val b = data[i++].toInt()
                n = n or ((b and 127).toLong() shl shift)
                shift += 7
            } while (b < 0)
            return ((n shr 1) xor -(n and 1)).toInt()
        }
        var x = col * 10_000
        var y = row * 10_000
        return List(cell.count) {
            x += number()
            y += number()
            LL(y / 1e5, x / 1e5)
        }
    }

    companion object {
        /** I punti dei semafori stanno sulla linea della strada a cui servono: più lontano di così sono di un'altra. */
        private const val ON_ROAD_M = 4.0
        /** Un incrocio ha molti punti, uno per ogni strada che arriva: per chi guida è un semaforo solo. */
        private const val SAME_M = 45.0
        /** Quanto prima della svolta può stare il suo semaforo, e quanto dopo. */
        private const val BEFORE_TURN_M = 45.0
        const val AFTER_TURN_M = 12.0

        /** Dove si incontrano i semafori lungo [path], in metri dall'inizio: uno per incrocio. */
        fun along(path: List<LL>, lights: List<LL>): List<Double> {
            if (path.size < 2 || lights.isEmpty()) return emptyList()
            // Per non confrontare ogni semaforo con ogni tratto: quadretti di circa 100 m.
            fun cell(p: LL) = floor(p.lat * 1000).toInt() to floor(p.lon * 1000).toInt()
            val byCell = lights.groupBy(::cell)
            val found = ArrayList<Double>()
            var m = 0.0
            for ((a, b) in path.zipWithNext()) {
                val seg = Geo.distance(a.lat, a.lon, b.lat, b.lon)
                val (y0, x0) = cell(a)
                val (y1, x1) = cell(b)
                for (y in minOf(y0, y1) - 1..maxOf(y0, y1) + 1) for (x in minOf(x0, x1) - 1..maxOf(x0, x1) + 1)
                    for (p in byCell[y to x].orEmpty()) {
                        val (t, d) = DemoRoute.project(p, a, b)
                        if (d <= ON_ROAD_M) found.add(m + seg * t)
                    }
                m += seg
            }
            val out = ArrayList<Double>()
            for (d in found.sorted()) if (out.isEmpty() || d - out.last() > SAME_M) out.add(d)
            return out
        }

        /** Come [along] per un percorso lungo: [near] dà i semafori entro una distanza da un punto. */
        fun onLongRoute(path: List<LL>, near: (LL, Double) -> List<LL>): List<Double> {
            val found = HashSet<LL>()
            for ((p, _) in DemoRoute.steps(path, LOOK_EVERY_M)) found.addAll(near(p, LOOK_EVERY_M))
            path.lastOrNull()?.let { found.addAll(near(it, LOOK_EVERY_M)) }
            return along(path, found.toList())
        }

        private const val LOOK_EVERY_M = 1000.0

        /**
         * "Gira al secondo semaforo": quale semaforo è quello della manovra a [turnM] metri, contando da quello davanti
         * all'auto che è a [done]. 0 se la manovra non è a un semaforo.
         */
        fun countTo(onRoute: List<Double>, done: Double, turnM: Double): Int {
            val before = onRoute.filter { it > done && it <= turnM + AFTER_TURN_M }
            return if (before.isEmpty() || before.last() < turnM - BEFORE_TURN_M) 0 else before.size
        }

        /** Metà della larghezza e dell'altezza dell'icona grande, in dp. */
        private const val HALF_W = 8.0
        private const val HALF_H = 17.5

        /** Il riquadro di un semaforo sul percorso rispetto all'auto, in dp: sinistra, alto, destra, basso. */
        fun box(l: LightIcon, car: LL, heading: Double, metersPerDp: Double): FloatArray =
            LabelFade.onScreen(l.at, car, heading, metersPerDp).let { (x, y) ->
                floatArrayOf((x - HALF_W).toFloat(), (y - HALF_H).toFloat(), (x + HALF_W).toFloat(), (y + HALF_H).toFloat())
            }

        /**
         * Quanto si vede un semaforo sul percorso, da 0 a 1: vicino a una scritta, o al bordo della mappa rotonda, si spegne prima di
         * toccarlo. [areas]: i riquadri delle scritte; [border]: centro e raggio del cerchio. Tutto rispetto all'auto, in dp.
         */
        fun visibility(l: LightIcon, car: LL, heading: Double, metersPerDp: Double, areas: List<FloatArray>, border: FloatArray?): Double {
            val (x, y) = LabelFade.onScreen(l.at, car, heading, metersPerDp)
            val label = areas.minOfOrNull { r ->
                hypot(maxOf(r[0] - x - HALF_W, x - HALF_W - r[2], 0.0), maxOf(r[1] - y - HALF_H, y - HALF_H - r[3], 0.0))
            } ?: Double.MAX_VALUE
            val edge = border?.let { (cx, cy, r) -> r - hypot(abs(x - cx) + HALF_W, abs(y - cy) + HALF_H) } ?: Double.MAX_VALUE
            return LabelFade.near(minOf(label, edge))
        }

        /**
         * Le icone: quelle dei semafori sul percorso stanno a destra della linea, alla distanza [asideM], così non la
         * coprono; degli altri una sola per incrocio. [drawn] dice dov'è disegnata la linea a tanti metri, se non è dove dicono i dati.
         */
        fun icons(all: List<LL>, path: List<LL>, onRoute: List<Double>, asideM: Double, drawn: ((Double) -> LL)? = null): List<LightIcon> {
            val out = ArrayList<LightIcon>()
            val taken = ArrayList<LL>()
            for (d in onRoute) {
                val (p, dir) = DemoRoute.at(path, d)
                taken.add(p)
                val on = drawn?.invoke(d) ?: p
                out.add(LightIcon(Geo.move(on.lat, on.lon, dir + PI / 2, asideM).let { LL(it.first, it.second) }, true, p, dir))
            }
            for (p in all) if (taken.none { Geo.distance(it.lat, it.lon, p.lat, p.lon) < SAME_M }) {
                taken.add(p)
                out.add(LightIcon(p, false))
            }
            return out
        }
    }
}
