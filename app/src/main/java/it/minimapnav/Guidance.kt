package it.minimapnav

import kotlin.math.abs

/** Tipo di manovra mostrata nel riquadro in alto (e più avanti detta dalla voce). */
enum class Turn { STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, ARRIVE }

/** Prossima indicazione: cosa fare, fra quanti metri, e dove (punto della svolta sulla linea). */
data class Maneuver(val turn: Turn, val distanceM: Double, val at: LL)

/** Una strada con il suo nome, come arriva dai dati della mappa. */
class NamedLine(val name: String, val points: List<LL>)

/**
 * Indicazioni ricavate dalla forma del percorso. Serve per il viaggio demo, che non ha istruzioni:
 * quando arriverà il calcolo del percorso vero, le manovre le darà il motore (con rotonde e uscite).
 */
object Guidance {
    /** Quanto guardare prima e dopo un punto per misurare la curva: le curve morbide di una strada non contano. */
    private const val WINDOW_M = 18.0
    /** Sotto questo cambio di direzione non è una svolta. */
    private val MIN_TURN = Math.toRadians(35.0)
    /** Svolta leggera fino a qui, poi normale, poi stretta. */
    private val SLIGHT = Math.toRadians(55.0)
    private val SHARP = Math.toRadians(130.0)
    private val MAX_STREET_ANGLE = Math.toRadians(30.0)
    /** Sotto questa distanza la manovra è adesso: i metri non servono più. */
    private const val NOW_M = 20.0

    /**
     * Prima manovra lungo [route] (che parte dall'auto). Se non ci sono svolte, l'arrivo in fondo.
     * Le svolte nei primi metri vengono saltate: sono quelle che l'auto sta già facendo.
     * Con [openEnd] la linea si sta ancora allungando: vicino alla sua fine provvisoria la curva non si può
     * misurare bene (mancano i metri dopo), quindi lì non annuncio svolte che poi cambierebbero.
     */
    fun next(route: List<LL>, skipM: Double = 6.0, openEnd: Boolean = false): Maneuver? {
        if (route.size < 2) return null
        val total = DemoRoute.length(route)
        val lastTurnM = if (openEnd) total - 2 * WINDOW_M else total - 3
        // Distanza lungo il percorso di ogni punto.
        val along = DoubleArray(route.size)
        for (i in 1 until route.size) {
            along[i] = along[i - 1] + Geo.distance(route[i - 1].lat, route[i - 1].lon, route[i].lat, route[i].lon)
        }
        var i = 1
        while (i < route.size - 1) {
            val d = along[i]
            if (d >= skipM && d < lastTurnM) {
                val change = bendAt(route, d, total)
                if (abs(change) >= MIN_TURN) {
                    // Dentro la stessa curva prendo il punto dove gira di più, per non anticipare la svolta.
                    var best = i
                    var bestChange = change
                    var j = i + 1
                    while (j < route.size - 1 && along[j] - d < WINDOW_M) {
                        val c = bendAt(route, along[j], total)
                        if (abs(c) > abs(bestChange)) { best = j; bestChange = c }
                        j++
                    }
                    return Maneuver(classify(bestChange), along[best], route[best])
                }
            }
            i++
        }
        return Maneuver(Turn.ARRIVE, total, route.last())
    }

    /**
     * La manovra subito dopo [first], con la distanza sempre misurata dall'auto. Parte da una finestra più
     * avanti, altrimenti la stessa curva verrebbe contata due volte.
     */
    fun after(route: List<LL>, first: Maneuver, openEnd: Boolean = false): Maneuver? =
        if (first.turn == Turn.ARRIVE) null else next(route, first.distanceM + WINDOW_M, openEnd)

    /**
     * Nome della strada che passa per [p] andando verso [heading] (radianti). Conta la geometria: la strada
     * deve essere vicina e parallela, così a un incrocio non si prende il nome della via che attraversa.
     */
    fun streetAlong(lines: List<NamedLine>, p: LL, heading: Double, maxM: Double = 20.0): String {
        var best = ""
        var bestD = maxM
        for (l in lines) for (i in 1 until l.points.size) {
            val a = l.points[i - 1]
            val b = l.points[i]
            val (_, d) = DemoRoute.project(p, a, b)
            if (d >= bestD) continue
            val diff = abs(Geo.angleDiff(Geo.bearing(a.lat, a.lon, b.lat, b.lon), heading))
            if (minOf(diff, Math.PI - diff) > MAX_STREET_ANGLE) continue
            bestD = d
            best = l.name
        }
        return best
    }

    /** Cambio di direzione (radianti, positivo = a destra) attorno al punto a [d] metri. */
    private fun bendAt(route: List<LL>, d: Double, total: Double): Double {
        val (a, _) = DemoRoute.at(route, (d - WINDOW_M).coerceAtLeast(0.0))
        val (b, _) = DemoRoute.at(route, d)
        val (c, _) = DemoRoute.at(route, (d + WINDOW_M).coerceAtMost(total))
        if (Geo.distance(a.lat, a.lon, b.lat, b.lon) < 2 || Geo.distance(b.lat, b.lon, c.lat, c.lon) < 2) return 0.0
        val hin = Geo.bearing(a.lat, a.lon, b.lat, b.lon)
        val hout = Geo.bearing(b.lat, b.lon, c.lat, c.lon)
        return Geo.angleDiff(hout, hin)
    }

    private fun classify(change: Double): Turn {
        val a = abs(change)
        val right = change > 0
        return when {
            a < SLIGHT -> if (right) Turn.SLIGHT_RIGHT else Turn.SLIGHT_LEFT
            a < SHARP -> if (right) Turn.RIGHT else Turn.LEFT
            else -> if (right) Turn.SHARP_RIGHT else Turn.SHARP_LEFT
        }
    }

    /** Distanza dalla manovra: "Ora" quando ci siamo, altrimenti i metri. */
    fun turnLabel(m: Double): String = if (m < NOW_M) "Ora" else distanceLabel(m)

    /** Distanza arrotondata al valore più vicino: "80 m", "350 m", "1,2 km", "12 km", "1.204 km". */
    fun distanceLabel(m: Double): String = when {
        m < 95 -> "${Math.round(m / 10) * 10} m"
        m < 975 -> "${Math.round(m / 50) * 50} m"
        m < 9_950 -> String.format(java.util.Locale.ITALY, "%.1f km", m / 1000)
        else -> String.format(java.util.Locale.ITALY, "%,d km", Math.round(m / 1000))
    }

    /** Tempo che manca, arrotondato per eccesso al minuto: "8 min", "1 h 05 min", "3 h". */
    fun timeLabel(seconds: Double): String {
        val min = Math.ceil(seconds / 60).toInt()
        return when {
            min < 60 -> "$min min"
            min % 60 == 0 -> "${min / 60} h"
            else -> String.format(java.util.Locale.ITALY, "%d h %02d min", min / 60, min % 60)
        }
    }

    /** Di quanto gira la freccia disegnata per ogni manovra (gradi, destra positiva). */
    fun arrowDegrees(t: Turn): Double = when (t) {
        Turn.STRAIGHT, Turn.ARRIVE -> 0.0
        Turn.SLIGHT_LEFT -> -45.0
        Turn.SLIGHT_RIGHT -> 45.0
        Turn.LEFT -> -90.0
        Turn.RIGHT -> 90.0
        Turn.SHARP_LEFT -> -135.0
        Turn.SHARP_RIGHT -> 135.0
    }

    /**
     * Quanto è spostato dal suo centro l'ingombro della freccia di HudView.turnIcon (x, y in parti della sua misura).
     * Ha le stesse proporzioni di quel disegno: gambo largo 0,13 con le punte tonde e triangolo in cima.
     */
    fun arrowOffset(t: Turn): Pair<Float, Float> {
        if (t == Turn.ARRIVE) return 0f to 0f
        val a = Math.toRadians(arrowDegrees(t))
        val sin = Math.sin(a)
        val cos = Math.cos(a)
        val x = -sin * 0.14
        val len = if (t == Turn.STRAIGHT) 0.24 else 0.30
        val ex = x + sin * len
        val ey = 0.02 - cos * len
        val half = 0.065
        val xs = mutableListOf(x - half, x + half, ex - half, ex + half, ex + sin * 0.165)
        val ys = mutableListOf(0.40 + half, 0.02 - half, ey - half, ey + half, ey - cos * 0.165)
        for (side in listOf(-0.20, 0.20)) {
            xs += ex - sin * 0.055 + cos * side
            ys += ey + cos * 0.055 + sin * side
        }
        return ((xs.min() + xs.max()) / 2).toFloat() to ((ys.min() + ys.max()) / 2).toFloat()
    }

    /** Parole della manovra, per il riquadro. */
    fun words(t: Turn): String = when (t) {
        Turn.STRAIGHT -> "Prosegui"
        Turn.SLIGHT_LEFT -> "Tieni la sinistra"
        Turn.LEFT -> "Gira a sinistra"
        Turn.SHARP_LEFT -> "Svolta stretta a sinistra"
        Turn.SLIGHT_RIGHT -> "Tieni la destra"
        Turn.RIGHT -> "Gira a destra"
        Turn.SHARP_RIGHT -> "Svolta stretta a destra"
        Turn.ARRIVE -> "Arrivo"
    }
}
