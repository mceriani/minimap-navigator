package it.minimapnav

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope

/**
 * Da dove si guarda la vista inclinata: l'auto in [car], la mappa girata di [heading], [metersPerDp] metri per punto dove sta l'auto. Lo
 * schermo è largo [width] e alto [height] punti, con l'auto in [carX], [carY]. Sono gli stessi conti che fa MapLibre con 60 gradi di
 * inclinazione: servono per sapere dove finisce sullo schermo un punto della mappa senza chiederlo a lei.
 */
class TiltView(val car: LL, val heading: Double, val metersPerDp: Double, val width: Double, val height: Double, val carX: Double, val carY: Double) {
    private val lens = LENS * height
    /** Quanti metri dista la telecamera dall'auto. */
    val distanceM = lens * metersPerDp

    /** Un punto dello schermo. [scale]: quanto è grande lì quello che dove sta l'auto è grande 1. [aheadM]: metri davanti all'auto. */
    class Spot(val x: Double, val y: Double, val scale: Double, val aheadM: Double)

    /** Dove si vede [p], o null se è dietro la telecamera. */
    fun spot(p: LL): Spot? {
        val east = (p.lon - car.lon) * M_PER_DEG * cos(Math.toRadians(car.lat))
        val north = (p.lat - car.lat) * M_PER_DEG
        return spot(east * cos(heading) - north * sin(heading), east * sin(heading) + north * cos(heading))
    }

    /** Lo stesso per un punto [right] metri a destra e [ahead] metri davanti all'auto. */
    fun spot(right: Double, ahead: Double): Spot? {
        val far = distanceM + ahead * SIN
        return if (far < distanceM * .25) null else Spot(carX + lens * right / far, carY - lens * ahead * COS / far, distanceM / far, ahead)
    }

    /** Quanti metri davanti all'auto è la riga dello schermo [y]. */
    fun aheadAt(y: Double): Double {
        val up = carY - y
        val d = lens * COS - up * SIN
        return if (d <= 0) FAR_M else min(FAR_M, up * distanceM / d)
    }

    /** Quanti metri è largo un punto dello schermo a [ahead] metri. */
    fun metersPerDpAt(ahead: Double) = (distanceM + ahead * SIN) / lens

    /** Il punto della mappa [right] metri a destra e [ahead] metri davanti all'auto. */
    fun ground(right: Double, ahead: Double) = LL(car.lat + (ahead * cos(heading) - right * sin(heading)) / M_PER_DEG,
        car.lon + (right * cos(heading) + ahead * sin(heading)) / (M_PER_DEG * cos(Math.toRadians(car.lat))))

    /**
     * I quadrati di mappa che si vedono da qui, dal più vicino. Il margine serve per i palazzi: stanno in un quadrato solo, ma possono sporgere
     * nella vista da quello accanto.
     */
    fun cells(): List<CellId> {
        val plane = FlatPlane.around(car)
        val near = aheadAt(height) - MARGIN_M
        val far = aheadAt(0.0) + MARGIN_M
        fun corner(x: Double, ahead: Double) = plane.fromLL(ground(x * metersPerDpAt(ahead) + if (x < 0) -MARGIN_M else MARGIN_M, ahead))
        val corners = listOf(corner(-carX, near), corner(width - carX, near), corner(width - carX, far), corner(-carX, far))
        val seen = FlatShapes.factory.createPolygon((corners + corners[0]).toTypedArray())
        val ids = corners.map { FlatPlane.cellAt(plane.toLL(it)) }
        val out = ArrayList<Pair<Double, CellId>>()
        for (x in ids.minOf { it.x }..ids.maxOf { it.x }) for (y in ids.minOf { it.y }..ids.maxOf { it.y }) {
            val c = CellId(x, y)
            val mine = FlatPlane.of(c)
            val h = mine.halfM
            val square = mine.to(plane).transform(FlatShapes.factory.toGeometry(Envelope(-h, h, -h, h)))
            if (square.intersects(seen)) out.add(square.distance(FlatShapes.factory.createPoint(Coordinate(0.0, 0.0))) to c)
        }
        return out.sortedBy { it.first }.map { it.second }
    }

    // --- Segni sul bordo ---

    /** Un segno (il nord, la meta) sul bordo della vista: dove si ferma, e quanti punti dista dall'auto. */
    class Mark(val x: Double, val y: Double, val far: Double)

    /** Dove la linea dall'auto verso [x], [y] esce dalla parte libera della vista rotonda. */
    fun onCircle(x: Double, y: Double): Mark {
        val cx = width / 2
        val cy = height / 2
        val r = min(width, height) / 2 * (343 / 360.0)
        val (dx, dy) = toward(x, y)
        val ox = carX - cx
        val oy = carY - cy
        val b = ox * dx + oy * dy
        val k = -b + sqrt(max(0.0, b * b - (ox * ox + oy * oy - r * r)))
        return Mark(carX + dx * k, carY + dy * k, k)
    }

    /** Lo stesso sul telefono, dove la parte libera va da [left], [top] a [right], [bottom]. [side]: da che parte metterlo se è alle spalle. */
    fun onScreen(x: Double, y: Double, left: Double, top: Double, right: Double, bottom: Double, side: Int): Mark {
        val (dx, dy) = toward(x, y)
        val kx = if (dx > 0) (right - carX) / dx else if (dx < 0) (left - carX) / dx else 1e9
        val ky = if (dy > 0) (bottom - carY) / dy else if (dy < 0) (top - carY) / dy else 1e9
        // Alle spalle si ferma nell'angolo in basso: mai in mezzo alla strada sotto l'auto.
        if (dy > 0 && ky < kx) return Mark(if (side < 0) left else right, bottom, ky)
        return min(kx, ky).let { Mark(carX + dx * it, carY + dy * it, it) }
    }

    /** Verso dove sta [x], [y] visto dall'auto. */
    fun toward(x: Double, y: Double): Pair<Double, Double> = hypot(x - carX, y - carY).let { l -> if (l < 1e-9) 0.0 to -1.0 else (x - carX) / l to (y - carY) / l }

    /** Un tondino da disegnare sopra la mappa: dove, quanto è grande e quanto si vede. */
    class Dot(val x: Double, val y: Double, val radius: Double, val seen: Double)

    /**
     * Sul telefono, dove possono stare i segni: sinistra, alto, destra, basso. null con la mappa rotonda. [leftBottom] e [rightBottom]: fin dove
     * si scende sui due lati, se sotto ci sono dei tasti.
     */
    class Free(val left: Double, val top: Double, val right: Double, val bottom: Double, val leftBottom: Double = bottom, val rightBottom: Double = bottom)

    private fun onEdge(x: Double, y: Double, free: Free?, side: Int): Mark {
        if (free == null) return onCircle(x, y)
        val m = onScreen(x, y, free.left, free.top, free.right, free.bottom, side)
        return Mark(m.x, min(m.y, if (m.x < carX) free.leftBottom else free.rightBottom), m.far)
    }

    /** La "N" [north] spostata sopra la meta [goal], se sul bordo del telefono finirebbero una sull'altra. */
    fun apart(north: Dot, goal: Dot?): Dot {
        val gap = north.radius + (goal ?: return north).radius + 4
        return if (hypot(north.x - goal.x, north.y - goal.y) >= gap) north else Dot(north.x, goal.y - gap, north.radius, north.seen)
    }

    /** Con la mappa rotonda i segni svaniscono piano dove finirebbero sotto le scritte, in cima e in fondo. */
    private fun clearOf(m: Mark, free: Free?): Double {
        if (free != null) return 1.0
        val g = Math.toDegrees(atan2(m.y - height / 2, m.x - width / 2))
        return (min(abs(g + 90) - 38, abs(g - 90) - 42) / 6).coerceIn(0.0, 1.0)
    }

    /** La "N" sul bordo, verso il nord. [unit]: quanto è grande un punto del monitor su questo schermo. */
    fun northDot(unit: Double, free: Free?, side: Int): Dot {
        val m = LL(car.lat + 60 / M_PER_DEG, car.lon).let { n -> spot(n)?.let { onEdge(it.x, it.y, free, side) } ?: onEdge(carX - sin(heading) * 99, carY - cos(heading) * 99, free, side) }
        return Dot(m.x, m.y, if (free == null) 17 * unit else 12.0, clearOf(m, free))
    }

    /** La meta: in fondo alla linea appena si vede, altrimenti sul bordo nella sua direzione. */
    fun goalDot(goal: LL, unit: Double, free: Free?, side: Int): Dot {
        val far = Geo.distance(car.lat, car.lon, goal.lat, goal.lon)
        val there = if (far < 900) spot(goal) else null
        val dir = Geo.bearing(car.lat, car.lon, goal.lat, goal.lon) - heading
        val toward = there ?: spot(60 * sin(dir), 60 * cos(dir)) ?: Spot(carX + sin(dir) * 99, carY + 99, 1.0, 0.0)
        val edge = onEdge(toward.x, toward.y, free, side)
        val r = if (free == null) 15 * unit else 11.0
        val inside = there != null && (hypot(there.x - carX, there.y - carY) < edge.far || free != null && there.y < free.top + 5 && there.x > -20 && there.x < width + 20)
        if (!inside) return Dot(edge.x, edge.y, r, clearOf(edge, free))
        return Dot(there!!.x, there.y, (17 * there.scale * (if (free == null) unit else .8)).coerceIn(r * .62, r * 1.25), 1.0)
    }

    companion object {
        const val PITCH = 60.0
        private val SIN = sin(PITCH * PI / 180)
        private val COS = cos(PITCH * PI / 180)
        /** La telecamera di MapLibre dista dall'auto una volta e mezza l'altezza dello schermo. */
        private const val LENS = 1.5
        private const val M_PER_DEG = 111_320.0
        private const val MARGIN_M = 60.0
        private const val FAR_M = 6000.0

        /** Metri per punto fino a 50 all'ora: con la mappa rotonda, larga 720 punti sul monitor, e sul telefono. */
        private const val ROUND_720 = .17
        private const val PHONE = .205

        /** Quanti metri per punto alla velocità [kmh]: fino a 50 da vicino, poi sempre più largo. [diameter]: della mappa rotonda, null a tutto schermo. */
        fun scaleFor(kmh: Double, diameter: Double?): Double =
            (if (diameter == null) PHONE else ROUND_720 * 720 / diameter) * growth(kmh)
        fun growth(kmh: Double) = 1 + max(0.0, kmh - 50) / 55
    }
}
