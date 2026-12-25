package it.minimapnav

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * I disegni piccoli del display, uguali a quelli dell'app ([Icons] e [HudView]) ma fatti di forme: il display li ingrandisce e li gira senza sgranare.
 * Le frecce delle svolte si aggiungono man mano che servono.
 */
class DisplayIcons {
    private val arrows = LinkedHashMap<String, Int>()
    private var next = FIRST_ARROW

    /** Quelli sempre uguali, con il loro numero. */
    val fixed: Map<Int, DisplaySymbol> = mapOf(CAR to car(), FUEL to fuel(), PARKING to parking(), LIGHT to light(), FLAG to flag(true), FLAG_SIGN to flag(false), CHECKERS to checkers())

    /**
     * Il numero del disegno di [m], e il disegno se il display non ce l'ha ancora. Un numero vuol dire sempre lo stesso disegno: se si riusasse, un messaggio
     * perso lascerebbe sullo schermo la freccia di un'altra svolta.
     */
    fun arrow(m: Maneuver): Pair<Int, DisplaySymbol?> {
        val parts = Arrows.of(m)
        val key = parts.joinToString("|") { p -> "${p.width},${p.faint}" + p.points.joinToString("") { "%.2f,%.2f;".format(java.util.Locale.ROOT, it.first, it.second) } }
        arrows[key]?.let { return it to null }
        val n = next
        next = if (n == LAST_ARROW) FIRST_ARROW else n + 1
        while (arrows.size >= ARROWS) arrows.remove(arrows.keys.first())
        arrows[key] = n
        // Le strade che non si prendono sono più chiare. Tutte insieme in una parte sola non si può: dove si incrociano il colore si somma appena.
        return n to DisplaySymbol(1.0, parts.sortedBy { !it.faint }.map { p ->
            val color = if (p.faint) FAINT else WHITE
            if (p.width > 0) DisplaySymbol.Line(p.points, p.width, color, tinted = true) else DisplaySymbol.Area(listOf(clockwise(p.points)), color, tinted = true)
        })
    }

    companion object {
        const val CAR = 1
        const val FUEL = 2
        const val PARKING = 3
        const val LIGHT = 4
        const val FLAG = 5
        const val FLAG_SIGN = 6
        const val CHECKERS = 7
        private const val FIRST_ARROW = 32
        private const val LAST_ARROW = 60_000
        /** Quante se ne tengono a mente. */
        private const val ARROWS = 64
        fun isArrow(number: Int) = number >= FIRST_ARROW

        private const val WHITE = -1
        private const val FAINT = 0x73FFFFFF
        private const val INK = 0xFF141416.toInt()
        private fun rgb(r: Int, g: Int, b: Int) = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b

        /** Sullo schermo: orario è pieno. */
        private fun clockwise(p: List<Pair<Double, Double>>): List<Pair<Double, Double>> =
            if (p.indices.sumOf { i -> p[(i + 1) % p.size].let { q -> p[i].first * q.second - q.first * p[i].second } } > 0) p else p.reversed()

        /** Chi disegna in un riquadro di [side] dp con lo zero in ([cx], [cy]). */
        private class Pen(val side: Double, val cx: Double, val cy: Double) {
            fun at(x: Double, y: Double) = (x - cx) / side to (y - cy) / side
            fun rect(x0: Double, y0: Double, x1: Double, y1: Double, r: Double, c: Int) =
                DisplaySymbol.Area(listOf(DisplaySymbol.roundRect((x0 - cx) / side, (y0 - cy) / side, (x1 - cx) / side, (y1 - cy) / side, r / side)), c)
            /** Il contorno di un rettangolo tondo, spesso [w]. */
            fun frame(x0: Double, y0: Double, x1: Double, y1: Double, r: Double, w: Double, c: Int): DisplaySymbol.Area {
                fun ring(d: Double) = DisplaySymbol.roundRect((x0 - d - cx) / side, (y0 - d - cy) / side, (x1 + d - cx) / side, (y1 + d - cy) / side, (r + d) / side)
                return DisplaySymbol.Area(listOf(ring(w / 2), ring(-w / 2).reversed()), c)
            }
            fun line(w: Double, c: Int, vararg p: Pair<Double, Double>, caps: Boolean = false) = DisplaySymbol.Line(p.map { at(it.first, it.second) }, w / side, c, caps)
            fun circle(x: Double, y: Double, r: Double, c: Int) = DisplaySymbol.Area(listOf(DisplaySymbol.circle((x - cx) / side, (y - cy) / side, r / side)), c)
        }

        /** [HudView.drawCar]: una freccia bianca con il bordo scuro. */
        private fun car(): DisplaySymbol {
            val u = 1.3
            val p = Pen(48.0, 0.0, 0.0)
            val shape = listOf(p.at(0.0, -14 * u), p.at(10 * u, 11 * u), p.at(0.0, 5 * u), p.at(-10 * u, 11 * u))
            return DisplaySymbol(48.0, listOf(DisplaySymbol.Area(listOf(shape), WHITE), DisplaySymbol.Line(shape + shape.take(2), 2.5 / 48, rgb(17, 17, 17))))
        }

        private fun badge(bg: Int, draw: Pen.() -> List<DisplaySymbol.Part>): DisplaySymbol = Pen(24.0, 12.0, 12.0).run {
            DisplaySymbol(24.0, listOf(rect(1.5, 1.5, 22.5, 22.5, 5.0, bg), frame(1.5, 1.5, 22.5, 22.5, 5.0, 1.6, WHITE)) + draw())
        }

        private val FUEL_BACK = rgb(240, 130, 30)
        private fun fuel() = badge(FUEL_BACK) {
            listOf(rect(6.5, 5.5, 13.5, 18.5, 1.2, WHITE), rect(6.0, 17.5, 14.5, 19.5, 0.0, WHITE), rect(8.0, 7.5, 12.0, 10.5, 0.0, FUEL_BACK),
                line(1.4, WHITE, 13.5 to 9.0, 16.5 to 11.0, 16.5 to 16.0, 18.0 to 16.0))
        }

        private fun parking() = badge(rgb(40, 100, 210)) { listOf(DisplaySymbol.Letter("P", 0.0, 0.004, 16.0 / 24, DisplayFont.Face.BOLD, WHITE)) }

        /** Alto 35 dp, come [Icons.light]. */
        private fun light(): DisplaySymbol = Pen(26.0, 6.0, 13.0).run {
            DisplaySymbol(35.0, listOf(rect(0.0, 0.0, 12.0, 26.0, 4.0, rgb(244, 245, 247)), rect(1.2, 1.2, 10.8, 24.8, 3.0, rgb(21, 24, 28)),
                circle(6.0, 6.0, 2.8, rgb(255, 77, 66)), circle(6.0, 13.0, 2.8, rgb(255, 194, 51)), circle(6.0, 20.0, 2.8, rgb(61, 220, 106))))
        }

        /** [HudView.drawFlag]: la bandierina d'arrivo, con lo zero alla base dell'asta. [shadow]: appoggiata sulla strada. */
        private fun flag(shadow: Boolean): DisplaySymbol = Pen(80.0, 0.0, 0.0).run {
            val out = ArrayList<DisplaySymbol.Part>()
            if (shadow) out.add(DisplaySymbol.Area(listOf((0 until 16).map { i -> (i * PI / 8).let { at(7 * cos(it), 2.5 * sin(it)) } }), 0x5A000000))
            out.add(line(4.2, INK, 0.0 to 0.0, 0.0 to -38.0, caps = true))
            out.add(line(2.2, WHITE, 0.0 to 0.0, 0.0 to -38.0, caps = true))
            out.add(rect(-0.5, -39.5, 26.5, -20.5, 0.0, INK))
            for (i in 0 until 4) for (j in 0 until 3) if ((i + j) % 2 == 0) out.add(rect(1 + i * 6.0, -38 + j * 16.0 / 3, 7 + i * 6.0, -38 + (j + 1) * 16.0 / 3, 0.0, WHITE))
            DisplaySymbol(80.0, out)
        }

        /** [HudView.checkers]: una bandierina piatta alta quanto il lato, con lo zero in basso a sinistra. */
        private fun checkers(): DisplaySymbol = Pen(1.0, 0.0, 0.0).run {
            val c = 0.17
            DisplaySymbol(1.0, listOf(rect(0.0, -1.0, 0.1, 0.0, 0.0, WHITE)) + (0 until 4).flatMap { i -> (0 until 3).map { j ->
                rect(0.1 + i * c, -1 + j * c, 0.1 + (i + 1) * c, -1 + (j + 1) * c, 0.0, if ((i + j) % 2 == 0) WHITE else rgb(48, 52, 58))
            } })
        }
    }
}
