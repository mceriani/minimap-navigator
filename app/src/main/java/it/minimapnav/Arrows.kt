package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Le frecce delle indicazioni, tutte della stessa famiglia: stesso gambo, stessa punta, curve morbide. Le misure di partenza
 * sono quelle della freccia del primo prototipo (gambo 4, punta 16 x 9, alta 29), qui riportate in parti della misura
 * chiesta. Ogni disegno sta in un quadrato di lato 1 con il centro in (0, 0): il centro è quello dell'ingombro vero.
 */
object Arrows {
    /** Una linea ([width] > 0, estremi tondi) o una figura piena ([width] = 0). [faint]: strade che non si prendono, in chiaro. */
    class Part(val points: List<Pair<Double, Double>>, val width: Double, val faint: Boolean = false)

    private const val SIDE = 29.0
    private const val STEM = 4.0
    private const val FAINT = 3.0
    private const val HEAD_L = 9.0
    private const val HEAD_W = 16.0
    /** Nella rotonda ci stanno anche l'anello e il gambo: la punta è un po' più piccola. */
    private const val RING_R = 6.0
    private const val RING_HEAD = 0.86
    /** Gradi di anello che prende il raccordo con una strada. */
    private const val RING_BEND = 24.0
    /** Un'uscita quasi attaccata all'entrata coprirebbe il gambo: si disegna un po' più in là. */
    private const val RING_MAX_DEG = 125.0

    fun of(m: Maneuver): List<Part> = of(m.turn, m.degrees, m.others)

    /** [degrees] e [others] servono solo alla rotonda: direzione dell'uscita presa e delle altre (0 = dritto, destra positiva). */
    fun of(t: Turn, degrees: Double = 0.0, others: List<Double> = emptyList()): List<Part> = centred(when (t) {
        Turn.STRAIGHT -> arrow(Pen(0.0, 13.0).ahead(18.0))
        Turn.SLIGHT_RIGHT -> arrow(Pen(0.0, 13.0).ahead(10.5).turn(45.0, 12.0).ahead(1.5))
        Turn.RIGHT -> arrow(Pen(0.0, 13.0).ahead(11.5).turn(90.0, 7.5).ahead(1.0))
        Turn.SHARP_RIGHT -> arrow(Pen(0.0, 13.0).ahead(19.2).turn(135.0, 5.5).ahead(2.5))
        Turn.UTURN_RIGHT -> arrow(Pen(0.0, 13.0).ahead(19.0).turn(180.0, 6.0).ahead(6.0))
        // Bivio: due rami uguali, quello che si prende con la punta.
        Turn.FORK_RIGHT -> arrow(Pen(0.0, 13.0).ahead(8.0).turn(40.0, 13.0).ahead(3.5), Pen(0.0, 13.0).ahead(8.0).turn(-40.0, 13.0).ahead(9.5))
        // Uscita: la strada va avanti dritta e ci si stacca di lato.
        Turn.EXIT_RIGHT -> arrow(Pen(0.0, 13.0).ahead(5.5).turn(45.0, 12.0).ahead(8.5), Pen(0.0, 13.0).ahead(25.5))
        Turn.ROUNDABOUT -> ring(degrees.coerceIn(-RING_MAX_DEG, RING_MAX_DEG), others)
        Turn.ARRIVE -> emptyList()
        Turn.SLIGHT_LEFT -> mirrored(Turn.SLIGHT_RIGHT)
        Turn.LEFT -> mirrored(Turn.RIGHT)
        Turn.SHARP_LEFT -> mirrored(Turn.SHARP_RIGHT)
        Turn.UTURN_LEFT -> mirrored(Turn.UTURN_RIGHT)
        Turn.FORK_LEFT -> mirrored(Turn.FORK_RIGHT)
        Turn.EXIT_LEFT -> mirrored(Turn.EXIT_RIGHT)
    })

    /** Disegna una linea partendo da un punto, rivolta in alto: avanti, o in curva di tanti gradi (destra positiva). */
    private class Pen(x: Double, y: Double, var deg: Double = 0.0) {
        val points = arrayListOf(x to y)
        fun ahead(d: Double) = apply { points.add(points.last().let { it.first + d * sin(rad(deg)) to it.second - d * cos(rad(deg)) }) }
        fun turn(by: Double, r: Double) = apply {
            val n = max(1, (abs(by) / STEP_DEG).toInt())
            val side = if (by > 0) 90.0 else -90.0
            val (x, y) = points.last().let { it.first + r * sin(rad(deg + side)) to it.second - r * cos(rad(deg + side)) }
            val from = deg - side
            for (i in 1..n) points.add(x + r * sin(rad(from + by * i / n)) to y - r * cos(rad(from + by * i / n)))
            deg += by
        }
        /** Raccordo morbido da [a] a [c], tirato verso lo spigolo [b]. */
        fun bend(a: Pair<Double, Double>, b: Pair<Double, Double>, c: Pair<Double, Double>) {
            fun mix(k: Double, p: Double, q: Double, r: Double) = (1 - k) * (1 - k) * p + 2 * k * (1 - k) * q + k * k * r
            for (i in 0..8) points.add(mix(i / 8.0, a.first, b.first, c.first) to mix(i / 8.0, a.second, b.second, c.second))
        }
    }

    private const val STEP_DEG = 4.0
    private fun rad(d: Double) = d * PI / 180

    private fun arrow(p: Pen, other: Pen? = null, scale: Double = 1.0): List<Part> {
        val (x, y) = p.points.last()
        val ux = sin(rad(p.deg))
        val uy = -cos(rad(p.deg))
        val half = HEAD_W * scale / 2
        val head = listOf(x + ux * HEAD_L * scale to y + uy * HEAD_L * scale, x - uy * half to y + ux * half, x + uy * half to y - ux * half)
        return listOfNotNull(other?.let { Part(it.points, FAINT, true) }, Part(p.points, STEM), Part(head, 0.0))
    }

    /** Rotonda vista arrivando dal basso: si gira in senso antiorario fino all'uscita [out]; anello e altre uscite in chiaro. */
    private fun ring(out: Double, others: List<Double>): List<Part> {
        val r = RING_R
        fun at(a: Double, l: Double) = sin(rad(a)) * l to -cos(rad(a)) * l
        val faint = arrayListOf(Part((0..90).map { at(it * 4.0, r) }, FAINT, true))
        // Più di cinque trattini sarebbero una raggiera.
        for (a in others.filter { abs(it) < 150 && abs(it - out) > 40 }.take(5)) faint.add(Part(listOf(at(a, r), at(a, r + 5.0)), FAINT, true))
        val path = Pen(0.0, r + 4.75, out)
        // Si entra e si esce in curva: tra la strada e l'anello niente spigoli.
        val arm = if (abs(out) > 110) 4.0 else 2.5
        val from = 180 - RING_BEND
        val to = out + RING_BEND
        path.bend(at(180.0, r + 2.0), at(180.0, r), at(from, r))
        val n = max(1, ((from - to) / STEP_DEG).toInt())
        for (i in 1..n) path.points.add(at(from + (to - from) * i / n, r))
        path.bend(at(to, r), at(out, r), at(out, r + 2.0))
        path.ahead(arm - 2.0)
        return faint + arrow(path, scale = RING_HEAD)
    }

    private fun mirrored(t: Turn) = of(t).map { p -> Part(p.points.map { -it.first * SIDE to it.second * SIDE }, p.width * SIDE, p.faint) }

    /** Mette il centro dell'ingombro in (0, 0) e porta tutto in un quadrato di lato 1. */
    private fun centred(parts: List<Part>): List<Part> {
        if (parts.isEmpty()) return parts
        val b = bounds(parts)
        val x = (b[0] + b[2]) / 2
        val y = (b[1] + b[3]) / 2
        return parts.map { p -> Part(p.points.map { (it.first - x) / SIDE to (it.second - y) / SIDE }, p.width / SIDE, p.faint) }
    }

    /** Ingombro: sinistra, alto, destra, basso, con lo spessore delle linee. */
    fun bounds(parts: List<Part>): DoubleArray {
        val b = doubleArrayOf(9e9, 9e9, -9e9, -9e9)
        for (p in parts) for ((x, y) in p.points) {
            b[0] = min(b[0], x - p.width / 2); b[1] = min(b[1], y - p.width / 2)
            b[2] = max(b[2], x + p.width / 2); b[3] = max(b[3], y + p.width / 2)
        }
        return b
    }
}
