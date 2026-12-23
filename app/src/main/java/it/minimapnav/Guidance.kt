package it.minimapnav

import kotlin.math.abs

/** Tipo di manovra mostrata nel riquadro in alto (e più avanti detta dalla voce). */
enum class Turn {
    STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, ROUNDABOUT, ARRIVE,
    /** Il viaggio demo non le usa: le darà il calcolo del percorso vero. */
    UTURN_LEFT, UTURN_RIGHT, FORK_LEFT, FORK_RIGHT, EXIT_LEFT, EXIT_RIGHT
}

/**
 * Prossima indicazione: cosa fare, fra quanti metri, e dove (punto della svolta sulla linea). Per una rotonda anche quale
 * uscita, quanto è lungo il giro e in che direzione sono la sua uscita e le altre (0 = dritto, destra positiva).
 */
data class Maneuver(
    val turn: Turn, val distanceM: Double, val at: LL,
    val street: String = "", val exit: Int = 0, val lengthM: Double = 0.0, val degrees: Double = 0.0,
    val others: List<Double> = emptyList(),
    /** L'auto è già dentro la rotonda: [distanceM] arriva all'uscita, ma sullo schermo conta solo quale uscita è. */
    val inside: Boolean = false,
    /** Sigla della strada in cui si entra ("A4", "SP14") e prima direzione scritta sul cartello ("GENOVA"). Vuote se non si sanno. */
    val ref: String = "", val toward: String = "",
    /** A quanti semafori da qui è la manovra, 0 se non si sa. */
    val lights: Int = 0,
    /** Ci si arriva da un'autostrada o da una superstrada: va annunciata prima. */
    val fast: Boolean = false,
    /** Uguale per tutto il viaggio per la stessa manovra, diversa dopo un ricalcolo. 0 = non c'è (viaggio demo). */
    val key: Int = 0,
)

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
    private val MOTORWAY = Regex("(A|RA|T)\\s?\\d.*")

    /**
     * La strada in cui si entra, da scrivere sotto la distanza. In autostrada sui cartelli c'è la sigla e non "Autostrada dei Giovi"; le
     * tangenziali le chiamano tutti per nome. Se il nome manca resta la direzione del cartello: "A7 verso Genova", "Verso Pavia".
     */
    fun roadLabel(m: Maneuver): String {
        val name = m.street.takeIf { it != m.ref }.orEmpty()
        val sign = SpokenText.toward(m.toward)
        val road = when {
            MOTORWAY.matches(m.ref) && !name.startsWith("Tangenziale", true) -> m.ref
            // Lo svincolo ha a volte un nome tecnico ("A7 dir. Genova - Svincolo Ronco Scrivia"): meglio il cartello, se c'è.
            (name.isEmpty() || name.contains("svinc", true)) && (sign.isNotEmpty() || m.ref.isNotEmpty()) -> m.ref
            else -> return name
        }
        return (road + sign).trim().replaceFirstChar(Char::uppercase)
    }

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
     * Tutte le manovre del viaggio, con le distanze dall'inizio di [path] e la via in cui portano. Una rotonda è una
     * manovra sola: le curve per entrare, girare e uscire non contano come svolte. Non conta nemmeno la curva di una via che continua, se
     * non se ne incontra un'altra di [roads]: non c'è niente da scegliere.
     */
    fun plan(path: List<LL>, rings: List<RingPass>, names: List<NamedLine>, openEnd: Boolean = false, roads: List<Road> = emptyList()): List<Maneuver> {
        if (path.size < 2) return emptyList()
        val total = DemoRoute.length(path)
        val out = ArrayList<Maneuver>()
        for (r in rings) {
            // Finché la linea si allunga, una rotonda proprio in fondo può cambiare uscita.
            if (openEnd && r.toM > total - 2 * WINDOW_M) continue
            out.add(Maneuver(Turn.ROUNDABOUT, r.fromM, DemoRoute.at(path, r.fromM).first, exit = r.exit,
                lengthM = r.toM - r.fromM, degrees = r.degrees, others = r.others))
        }
        var skip = 0.0
        while (true) {
            val m = next(path, skip, openEnd) ?: break
            if (m.turn == Turn.ARRIVE) { out.add(m); break }
            skip = m.distanceM + WINDOW_M
            if (rings.none { m.distanceM > it.fromM - RING_NEAR_M && m.distanceM < it.toM + RING_NEAR_M } && !(sameStreet(path, m.distanceM, names) && onlyWay(path, m.distanceM, roads))) out.add(m)
        }
        out.sortBy { it.distanceM }
        return out.mapIndexed { i, m ->
            if (m.turn == Turn.ARRIVE) m
            else m.copy(street = streetAfter(path, m.distanceM + m.lengthM, out[i + 1].distanceM, names, m.turn == Turn.ROUNDABOUT))
        }
    }

    /** true se la via prima e dopo la curva a [d] metri ha lo stesso nome. */
    private fun sameStreet(path: List<LL>, d: Double, names: List<NamedLine>): Boolean {
        val (p, dir) = DemoRoute.at(path, (d - WINDOW_M).coerceAtLeast(0.0))
        return streetAlong(names, p, dir) == streetAfter(path, d, Double.MAX_VALUE, names, false)
    }

    /**
     * true se a [d] metri la strada curva soltanto: per tutta la curva nessuna strada se ne stacca. Dove le strade non si conoscono, perché
     * il riquadro di mappa non c'è, dice di no: meglio un'indicazione di troppo che una mancante.
     */
    private fun onlyWay(path: List<LL>, d: Double, roads: List<Road>): Boolean {
        val bend = (-BEND_STEPS..BEND_STEPS).map { DemoRoute.at(path, d + it * WINDOW_M / BEND_STEPS).first }
        val near = roads.filter { r -> r.points.zipWithNext().any { (a, b) -> bend.any { DemoRoute.project(it, a, b).second < ON_ROAD_M } } }
        if (!bend.all { p -> near.any { r -> r.points.zipWithNext().any { (a, b) -> DemoRoute.project(p, a, b).second < ON_ROAD_M } } }) return false
        val around = DemoRoute.cut(DemoRoute.remaining(path, (d - 60).coerceAtLeast(0.0)), 120.0)
        fun away(p: LL) = around.zipWithNext().minOf { (a, b) -> DemoRoute.project(p, a, b).second }
        return near.none { r ->
            // Dal punto più vicino alla curva si segue la strada nei due versi: se si allontana dal percorso, è un'altra via.
            listOf(r.points, r.points.asReversed()).any { l ->
                l.indices.any { i -> bend.any { Geo.distance(it, l[i]) < WINDOW_M } && away(l[i]) < ON_ROAD_M && i < l.size - 1 && away(DemoRoute.at(l.subList(i, l.size), BRANCH_M).first) > AWAY_M }
            }
        }
    }
    private const val BEND_STEPS = 3
    /** Entro quanti metri un punto sta su una strada; la linea del viaggio è arrotondata e negli angoli se ne stacca un po'. */
    private const val ON_ROAD_M = 6.0
    /** A quanti metri dall'incrocio, e quanto lontano dal percorso, una strada è un'altra. */
    private const val BRANCH_M = 25.0
    private const val AWAY_M = 8.0

    /** Vicino a una rotonda le curve della strada che ci porta sono parte della rotonda. */
    private const val RING_NEAR_M = 25.0

    /** Via in cui si entra a [d] metri: la prima con un nome tra lì e la manovra dopo, entro un centinaio di metri. */
    private fun streetAfter(path: List<LL>, d: Double, until: Double, names: List<NamedLine>, ring: Boolean): String {
        // Appena fuori da una rotonda la strada ha spesso ancora il nome della piazza: guardo prima più avanti.
        for (m in if (ring) listOf(70.0, 40.0, 20.0) else listOf(20.0, 40.0, 70.0, 100.0)) {
            val at = if (d + m < until) d + m else (d + until) / 2
            val (p, dir) = DemoRoute.at(path, at)
            val name = streetAlong(names, p, dir)
            if (name.isNotEmpty()) return name
        }
        return ""
    }

    /**
     * La manovra che serve adesso e quella dopo, con le distanze dall'auto che è a [done] metri. Dentro una rotonda
     * resta la sua indicazione, con i metri fino all'uscita.
     */
    fun upcoming(plan: List<Maneuver>, done: Double): Pair<Maneuver?, Maneuver?> {
        val i = plan.indexOfFirst { it.turn == Turn.ARRIVE || it.distanceM + it.lengthM > done + 6 }
        if (i < 0) return null to null
        val m = plan[i]
        val left = if (m.distanceM > done) m.distanceM - done else m.distanceM + m.lengthM - done
        // Dentro la rotonda i metri che restano sono già quelli fino all'uscita.
        val inside = m.distanceM <= done
        return m.copy(distanceM = left.coerceAtLeast(0.0), lengthM = if (inside) 0.0 else m.lengthM, inside = inside && m.turn == Turn.ROUNDABOUT) to plan.getOrNull(i + 1)?.let { it.copy(distanceM = it.distanceM - done) }
    }

    /** Metri dalla prima manovra alla seconda; da una rotonda si contano dall'uscita. */
    fun gap(first: Maneuver, then: Maneuver): Double = (then.distanceM - first.distanceM -
        (if (first.turn == Turn.ROUNDABOUT) first.lengthM else 0.0)).coerceAtLeast(0.0)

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

    /**
     * La scritta grande della manovra. Dritto senza svolte in vista: niente metri, perché la linea si sta ancora allungando e
     * cambierebbero. Dentro una rotonda l'uscita: i metri, già scesi a "Ora", risalirebbero.
     */
    fun headline(m: Maneuver): String = when {
        m.turn == Turn.STRAIGHT -> words(m.turn)
        m.inside -> exitLabel(m)
        // All'arrivo i metri contano fino in fondo: "Ora" vorrebbe dire che c'è qualcosa da fare.
        m.turn == Turn.ARRIVE -> if (arrived(m)) "Arrivato!" else distanceLabel(m.distanceM)
        else -> turnLabel(m.distanceM)
    }

    /** Arrivati: mancano così pochi metri che sarebbero "0 m". */
    fun arrived(m: Maneuver) = m.turn == Turn.ARRIVE && m.distanceM < 5

    fun exitLabel(m: Maneuver) = "${m.exit}ª uscita"

    /** Distanza dalla manovra: "Ora" quando ci siamo, altrimenti i metri. */
    fun turnLabel(m: Double): String = if (m < NOW_M) "Ora" else distanceLabel(m)

    /** Distanza arrotondata al valore più vicino: "80 m", "350 m", "1,2 km", "12,4 km", "1.204 km". */
    fun distanceLabel(m: Double): String = when {
        m < 95 -> "${Math.round(m / 10) * 10} m"
        m < 975 -> "${Math.round(m / 50) * 50} m"
        m < 99_950 -> String.format(java.util.Locale.ITALY, "%.1f km", m / 1000)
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

    /** Parole della manovra, per il riquadro. */
    fun words(t: Turn): String = when (t) {
        Turn.STRAIGHT -> "Prosegui"
        Turn.SLIGHT_LEFT -> "Tieni la sinistra"
        Turn.LEFT -> "Gira a sinistra"
        Turn.SHARP_LEFT -> "Svolta stretta a sinistra"
        Turn.SLIGHT_RIGHT -> "Tieni la destra"
        Turn.RIGHT -> "Gira a destra"
        Turn.SHARP_RIGHT -> "Svolta stretta a destra"
        Turn.ROUNDABOUT -> "Alla rotonda"
        Turn.ARRIVE -> "Arrivo"
        Turn.UTURN_LEFT, Turn.UTURN_RIGHT -> "Inverti la marcia"
        Turn.FORK_LEFT -> "Al bivio tieni la sinistra"
        Turn.FORK_RIGHT -> "Al bivio tieni la destra"
        Turn.EXIT_LEFT -> "Esci a sinistra"
        Turn.EXIT_RIGHT -> "Esci a destra"
    }
}
