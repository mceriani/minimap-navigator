package it.minimapnav

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Quello che sta sopra la mappa del display: gli stessi numeri e le stesse indicazioni della vista tonda dell'app ([HudView]), con le stesse misure su un
 * cerchio di 720 punti, scritti come elementi da mandare. Ogni gruppo si manda solo quando cambia.
 */
class DisplayHud(private val icons: DisplayIcons = DisplayIcons()) {
    /** Tutto quello che serve sapere. I metri [doneM] e [turnM] sono quelli della linea mandata al display. */
    class State(
        val style: RadarStyle, val solidLabels: Boolean = false, val sideBars: Boolean = false,
        /** Metri al secondo, null senza una posizione buona. */
        val speed: Double? = null,
        val remainingM: Double? = null, val remainingS: Double? = null, val progress: Double? = null,
        /** L'ora di arrivo già scritta, per esempio "9:26". */
        val arrival: String = "",
        val maneuver: Maneuver? = null, val into: String = "", val then: Maneuver? = null, val street: String = "", val lightsToTurn: Int = 0,
        /** Il metro della linea dove si svolta: oltre quello l'indicazione è superata. */
        val turnM: Double = 0.0, val route: Int = 0,
        /** Un problema al posto dell'indicazione, per esempio "GPS perso", e un avviso piccolo sotto. */
        val status: String = "", val note: String = "",
        /** Da che parte sta "Strada chiusa" (-1 a sinistra, 1 a destra, 0 non c'è) e dove sta "Annulla", con i loro gettoni. */
        val closedSide: Int = 0, val closedToken: Long = 0, val undoSide: Int = 0, val undoToken: Long = 0,
        /** Che cosa conta l'ora di arrivo delle code, e la strada più veloce da proporre, con il suo gettone. */
        val queues: Queues = Queues.OFF, val faster: FasterRoute? = null, val fasterToken: Long = 0)

    private class Out(val s: State) {
        val list = ArrayList<DisplayElement>()
        val back = if (s.solidLabels) CARD else if (s.style.darkLabels) 0xBD090B0F.toInt() else 0x94090B0F.toInt()

        fun free(x0: Double, y0: Double, x1: Double, y1: Double) = list.add(DisplayElement.Free(x0, y0, x1 - x0, y1 - y0))
        fun box(x: Double, y: Double, w: Double, h: Double, r: Double, c: Int = back) {
            list.add(DisplayElement.Box(x, y, w, h, r, c))
            free(x, y, x + w, y + h)
        }
        fun text(t: String, x: Double, y: Double, size: Double, face: DisplayFont.Face, color: Int = WHITE, align: Int = 1, max: Double = 0.0) {
            list.add(DisplayElement.Text(x, y, t, size, face, color, align, max, size * 0.12, INK))
        }
    }

    /** I simboli che servono ai gruppi, con i nuovi già dentro: vanno mandati prima. Le frecce più vecchie si tolgono. */
    val symbols = LinkedHashMap<Int, DisplaySymbol>().apply { putAll(icons.fixed) }

    fun groups(s: State): List<DisplayGroup> = listOf(
        // L'indicazione vale fino alla svolta: passata quella il display la toglie da solo, anche se il telefono tace.
        DisplayGroup(TURN, Out(s).apply { if (s.status.isEmpty()) turn() }.list, guidance = true, untilM = if (s.maneuver == null || s.maneuver.turn == Turn.ARRIVE) 0.0 else s.turnM + PAST_M,
            route = s.route),
        DisplayGroup(SPEED, Out(s).apply { speed() }.list, guidance = true),
        DisplayGroup(TRIP, Out(s).apply { trip() }.list, guidance = true, route = s.route),
        DisplayGroup(LINE, Out(s).apply { line() }.list, guidance = true, route = s.route),
        // Gli avvisi restano anche quando la posizione non è buona: spesso dicono proprio quello.
        DisplayGroup(NOTES, Out(s).apply { notes() }.list),
        DisplayGroup(BUTTONS, Out(s).apply { buttons() }.list, guidance = true),
        DisplayGroup(FASTER, Out(s).apply { faster() }.list, guidance = true, route = s.route))

    private fun Out.speed() {
        val kmh = "${((s.speed ?: return) * 3.6).roundToInt()}"
        if (s.sideBars) {
            bar(true, (s.speed * 3.6 / 130).coerceIn(0.0, 1.0), GREEN)
            number(360 - Geo.BARS_NUMBER_X.toDouble(), Geo.BARS_NUMBER_Y.toDouble(), kmh, "km/h", BOLD, GREEN_TEXT, small = 22.0, drop = 29.4)
        } else number(360 - Geo.DIAL_NUMBER_X.toDouble(), Geo.DIAL_NUMBER_Y.toDouble(), kmh, "km/h")
    }

    private fun Out.trip() {
        val rm = s.remainingM ?: return
        val rs = s.remainingS ?: return
        val (value, unit) = split(Guidance.distanceLabel(rm))
        // Oltre l'ora i minuti si capiscono da soli: "5 h 40".
        val minutes = Guidance.timeLabel(rs).let { if (" h " in it) it.removeSuffix(" min") else it }
        val clock = if (s.queues.late) Queues.RED else WHITE
        // Il rosso su una strada bianca non si legge: allora lo sfondo è quasi pieno.
        val card = if (s.queues.red && !s.solidLabels) 0xE6090B0F.toInt() else back
        if (s.sideBars) {
            number(360 + Geo.BARS_NUMBER_X.toDouble(), Geo.BARS_NUMBER_Y.toDouble(), value, unit, BOLD, BLUE_TEXT, flag = true, small = 22.0, drop = 29.4)
            number(360.0, Geo.BARS_ARRIVAL_Y.toDouble(), s.arrival, minutes, MEDIUM, SOFT, small = 27.0, drop = 29.4, ink = clock, back = card)
            queues(Geo.BARS_ARRIVAL_Y.toDouble(), card)
        } else {
            number(360.0, Geo.DIAL_NUMBER_Y.toDouble(), s.arrival, minutes, MEDIUM, SOFT_WHITE, ink = clock, back = card)
            queues(Geo.DIAL_NUMBER_Y.toDouble(), card)
            number(360 + Geo.DIAL_NUMBER_X.toDouble(), Geo.DIAL_NUMBER_Y.toDouble(), value, unit)
        }
    }

    /**
     * Sopra l'ora di arrivo alta [y]: la scritta di Google e che cosa l'ora non conta, attaccate al suo riquadro. Come [HudView.dialArrival]. La scritta deve
     * essere tra 12 e 16 sp, mai in grassetto: su 720 punti in 4 pollici sono da 13,5 a 18.
     */
    private fun Out.queues(y: Double, card: Int) {
        val q = s.queues
        if (q == Queues.OFF) return
        if (s.sideBars && q.label.isNotEmpty() && q.note.isNotEmpty()) {
            // Tra i due numeri di lato una riga sola non ci sta: due, e più piccole.
            queueRow(q.label, "", "", y, card)
            return queueRow("", "", q.brief, y - 32, card, GOOGLE_SIZE, 8.0)
        }
        queueRow(q.label, q.between, q.note, y, card, if (s.sideBars) GOOGLE_SIZE else 22.0)
    }

    private fun Out.queueRow(label: String, between: String, note: String, y: Double, card: Int, size: Double = 22.0, side: Double = 11.0) {
        val a = DisplayFont.width(label, GOOGLE_SIZE, REGULAR)
        val b = DisplayFont.width(between, size, REGULAR)
        val w = a + b + DisplayFont.width(note, size, MEDIUM)
        val x = 360 - w / 2
        box(x - side, y - 73, w + 2 * side, 30.0, 12.0, card)
        val base = y - 52
        if (label.isNotEmpty()) text(label, x, base, GOOGLE_SIZE, REGULAR, align = 0)
        if (between.isNotEmpty()) text(between, x + a, base, size, REGULAR, align = 0)
        if (note.isNotEmpty()) text(note, x + a + b, base, size, MEDIUM, if (s.queues.alert) Queues.RED else WHITE, 0)
    }

    /** La proposta di una strada più veloce, tra l'indicazione e l'auto. Parole e colori sono quelli di [FasterBox]. */
    private fun Out.faster() {
        val f = s.faster ?: return
        // Sotto l'indicazione e l'avviso; più in alto di 200 il cerchio è troppo stretto.
        val top = max(200.0, Out(s).turn() + (if (s.note.isEmpty()) 8 else 58))
        val left = 60.0
        val w = 600.0
        val room = w - 48
        val about = StreetNames.shorter(f.by).let { names ->
            fun fits(by: String) = DisplayFont.width(FasterBox.about(f, by), 26.0, MEDIUM) <= room
            names.firstOrNull(::fits) ?: names.last().let { n -> (n.length downTo 1).map { n.take(it).trimEnd() + "…" }.firstOrNull(::fits) ?: "" }
        }.let { FasterBox.about(f, it) }
        val up = if (about.isEmpty()) 32.0 else 0.0
        box(left, top, w, 198 - up, 26.0, FasterBox.BACK)
        val title = FasterBox.title(f)
        var size = 32.0
        while (size > 26 && DisplayFont.width(title, size, BOLD) > room) size -= 1
        text(title, 360.0, top + 40, size, BOLD, max = room)
        if (about.isNotEmpty()) text(about, 360.0, top + 72, 26.0, MEDIUM)
        text(Queues.GOOGLE, 360.0, top + 97 - up, GOOGLE_SIZE, REGULAR)
        fun key(x: Double, label: String, color: Int, action: Int, mark: List<List<Pair<Double, Double>>>) {
            val y = top + 110 - up
            val kw = 280.0
            val kh = 76.0
            list.add(DisplayElement.Box(x, y, kw, kh, 20.0, KEY))
            val lw = DisplayFont.width(label, 32.0, BOLD)
            val start = x + (kw - lw - 42) / 2
            for (m in mark) list.add(DisplayElement.Line(m.map { (mx, my) -> start + 12 + mx to y + kh / 2 + my }, 4.0, color))
            list.add(DisplayElement.Text(start + 42, y + kh / 2 + 11, label, 32.0, BOLD, color, 0))
            tap(action, s.fasterToken, x, y, x + kw, y + kh)
        }
        key(left + 12, FasterBox.NO, WHITE, REFUSE_FASTER, listOf(listOf(-10.0 to -10.0, 10.0 to 10.0), listOf(10.0 to -10.0, -10.0 to 10.0)))
        key(left + w - 292, FasterBox.YES, FasterBox.GREEN, TAKE_FASTER, listOf(listOf(-12.0 to 1.0, -4.0 to 9.0, 12.0 to -8.0)))
    }

    /** La strada già fatta: la riga verde in fondo, o la barra blu sul bordo. */
    private fun Out.line() {
        val f = s.progress ?: return
        if (s.sideBars) return bar(false, f, BLUE)
        val y = Geo.DIAL_TRIP_Y.toDouble()
        val x0 = Geo.DIAL_TRIP_X0.toDouble()
        val x1 = Geo.DIAL_TRIP_X1.toDouble()
        box(Geo.DIAL_TRIP_LEFT.toDouble(), y - 12, (Geo.DIAL_TRIP_RIGHT - Geo.DIAL_TRIP_LEFT).toDouble(), 24.0, 12.0, if (s.solidLabels) CARD else 0xCC090B0F.toInt())
        list.add(DisplayElement.Line(listOf(x0 to y, x1 to y), 7.0, 0x3DFFFFFF))
        // A mezzi punti: la riga si rimanda solo quando si vede che è cambiata.
        list.add(DisplayElement.Line(listOf(x0 to y, x0 + Math.round((x1 - x0) * f.coerceIn(0.01, 1.0) * 2) / 2.0 to y), 7.0, GREEN))
        list.add(DisplayElement.Icon(DisplayIcons.CHECKERS, x1 + 13, y + 9, 18.0))
    }

    private fun Out.bar(left: Boolean, f: Double, color: Int) {
        val start = if (left) 123.5 else 56.5
        val sweep = if (left) 62.0 else -62.0
        fun arc(r: Double, sweep: Double, w: Double, c: Int, caps: Boolean = true) = list.add(DisplayElement.Arc(360.0, 360.0, r, start, sweep, w, c, caps))
        arc(345.0, sweep, 30.0, CARD)
        arc(358.0, sweep, 8.0, CARD, false)
        arc(345.0, sweep, 11.0, 0x33FFFFFF)
        arc(345.0, Math.round(sweep * f.coerceIn(0.012, 1.0) * 8) / 8.0, 11.0, color)
        for (i in 0..10) {
            val a = Math.toRadians(start + sweep * i / 10)
            val x = 360 + 345 * cos(a)
            val y = 360 + 345 * sin(a)
            free(x - 15, y - 15, x + 15, y + 15)
        }
    }

    private fun Out.number(x: Double, y: Double, value: String, below: String, face: DisplayFont.Face = BOLD, color: Int = SOFT_GREY, flag: Boolean = false, small: Double = 24.0, drop: Double = 28.0,
                           ink: Int = WHITE, back: Int = this.back) {
        val size = 42.0
        val side = 11.0
        val digits = if (value.length > 4 && ':' !in value) size * 0.84 else size
        val flagW = if (flag) small else 0.0
        val belowW = DisplayFont.width(below, small, face)
        val w = max(DisplayFont.width(value, digits, BOLD), belowW + flagW)
        box(x - w / 2 - side, y - size * 0.711 - side - 2, w + 2 * side, size * 0.711 + drop + 2 * side + 4, 14.0, back)
        text(value, x, y - (size - digits) * 0.355, digits, BOLD, ink)
        text(below, x + flagW / 2, y + drop, small, face, color)
        if (flag) list.add(DisplayElement.Icon(DisplayIcons.CHECKERS, x + flagW / 2 - belowW / 2 - flagW, y + drop, small * 0.8))
    }

    /** Freccia e distanza, sotto la via in cui si entra, il semaforo a cui si gira e la svolta dopo se è vicina. Come [HudView.dialManeuver]. */
    private fun Out.turn(): Double {
        val m = s.maneuver ?: return if (s.street.isEmpty()) 80.0 else { pill(s.street); 116.0 }
        val side = 58.0
        val cy = 48.0
        val (value, unit) = split(Guidance.headline(m))
        var size = 48.0
        while (size > 30 && side + size * 0.26 + DisplayFont.width(value, size, BOLD) + size * 0.3 > Geo.dialWidthAt((cy - side / 2 - 6).toFloat()) - 28) size -= 1
        val valueW = DisplayFont.width(value, size, BOLD)
        val unitSize = size * 0.58
        val unitW = if (unit.isEmpty()) 0.0 else size * 0.12 + DisplayFont.width(unit, unitSize, BOLD)
        val w = side + size * 0.26 + valueW + unitW
        var x = 360 - w / 2
        box(x - 6, cy - side / 2 - 6, w + size * 0.3 + 6, side + 12, side * 0.34)
        list.add(DisplayElement.Box(x, cy - side / 2, side, side, side * 0.24, s.style.route))
        arrow(m, x + side / 2, cy, side * 0.74, MapStyle.inkOn(s.style.route))
        x += side + size * 0.26
        text(value, x, cy + size * 0.36, size, BOLD, align = 0)
        if (unit.isNotEmpty()) text(unit, x + valueW + size * 0.12, cy + size * 0.36, unitSize, BOLD, align = 0)

        val street = when {
            m.turn == Turn.ARRIVE -> if (Guidance.arrived(m)) "" else "Arrivo a destinazione"
            m.turn == Turn.STRAIGHT -> s.street
            m.turn == Turn.ROUNDABOUT && !m.inside -> Guidance.exitLabel(m) + if (s.into.isEmpty()) "" else " · ${s.into}"
            else -> s.into
        }
        val up = if (street.isEmpty()) 48.0 else 0.0
        if (street.isNotEmpty()) {
            var z = 30.0
            while (z > 26 && DisplayFont.width(street, z, MEDIUM) > STREET_W) z -= 1
            val line = fit(street, z, MEDIUM, STREET_W)
            val lw = DisplayFont.width(line, z, MEDIUM)
            box(360 - lw / 2 - 12, 86.0, lw + 24, 39.5, 19.75)
            text(line, 360.0, 115.5, z, MEDIUM, SOFT_WHITE)
        }
        val then = s.then
        val top = 129 - up
        if (then != null) {
            val gap = Guidance.distanceLabel(Guidance.gap(m, then))
            val poi = DisplayFont.width("Poi", 26.0, MEDIUM)
            val tw = poi + 44 + DisplayFont.width(gap, 26.0, MEDIUM)
            x = 360 - tw / 2
            box(x - 14, top, tw + 28, 42.0, 21.0)
            text("Poi", x, top + 30, 26.0, MEDIUM, SOFT, 0)
            text(gap, x + poi + 44, top + 30, 26.0, MEDIUM, align = 0)
            arrow(then, x + poi + 22, top + 21, 30.0, WHITE)
        }
        val under = if (then == null) top else top + 47
        if (s.lightsToTurn == 0) return if (then == null) top else top + 42
        val label = "${s.lightsToTurn}° semaforo"
        val lw = DisplayFont.width(label, 26.0, MEDIUM)
        x = 360 - (24 + lw) / 2
        box(x - 14, under, 24 + lw + 28, 42.0, 21.0)
        list.add(DisplayElement.Icon(DisplayIcons.LIGHT, x + 7, under + 21, 28.0))
        text(label, x + 24, under + 30, 26.0, MEDIUM, SOFT_WHITE, 0)
        return under + 42
    }

    private fun Out.arrow(m: Maneuver, x: Double, y: Double, size: Double, ink: Int) {
        if (m.turn == Turn.ARRIVE) {
            val u = size / 41.6
            list.add(DisplayElement.Icon(DisplayIcons.FLAG_SIGN, x - 12.2 * u, y + 18.7 * u, 80 * u))
            return
        }
        val (n, drawn) = icons.arrow(m)
        if (drawn != null) {
            symbols[n] = drawn
            if (symbols.size > MOST_SYMBOLS) symbols.remove(symbols.keys.first(DisplayIcons::isArrow))
        }
        list.add(DisplayElement.Icon(n, x, y, size, ink))
    }

    /** Dove il telefono scrive lo stato, o il nome della via quando non c'è un percorso. */
    private fun Out.pill(t: String) {
        val size = 34.0
        val line = fit(t, size, BOLD, 380.0)
        val w = DisplayFont.width(line, size, BOLD)
        box(360 - w / 2 - 34, 79 - size * 1.05, w + 68, size * 2.1, size * 1.05, CARD)
        list.add(DisplayElement.Text(360.0, 79 + size * 0.36, line, size, BOLD, WHITE))
    }

    private fun Out.notes() {
        if (s.status.isNotEmpty()) pill(s.status)
        if (s.note.isEmpty()) return
        // Sotto l'indicazione, quante che siano le sue righe.
        val top = (if (s.status.isNotEmpty()) 116.0 else Out(s).turn()) + 8
        val line = fit(s.note, 26.0, MEDIUM, 460.0)
        val lw = DisplayFont.width(line, 26.0, MEDIUM)
        box(360 - lw / 2 - 14, top, lw + 28, 42.0, 21.0)
        text(line, 360.0, top + 30, 26.0, MEDIUM, SOFT_WHITE)
    }

    private fun Out.buttons() {
        if (s.closedSide != 0) {
            val x = 360 + s.closedSide * SIDE_X
            fun disc(r: Double, c: Int) = list.add(DisplayElement.Box(x - r, SIDE_Y - r, 2 * r, 2 * r, r, c))
            disc(SIDE_R, CARD)
            disc(SIDE_R * 0.76, CLOSED_RED)
            list.add(DisplayElement.Box(x - SIDE_R * 0.5, SIDE_Y - SIDE_R * 0.14, SIDE_R, SIDE_R * 0.28, SIDE_R * 0.04, WHITE))
            val half = DisplayFont.width(CLOSED_ASK, 24.0, BOLD) / 2 + 10
            box(x - half, SIDE_Y + SIDE_R + 4, 2 * half, 32.0, 14.0)
            text(CLOSED_ASK, x, SIDE_Y + SIDE_R + 28, 24.0, BOLD)
            tap(CLOSE_ROAD, s.closedToken, x - max(half, SIDE_R), SIDE_Y - SIDE_R, x + max(half, SIDE_R), SIDE_Y + SIDE_R + 36)
        } else if (s.undoSide != 0) {
            val x = 360 + s.undoSide * SIDE_X
            list.add(DisplayElement.Box(x - 80, SIDE_Y - 56, 160.0, 112.0, 56.0, CARD))
            text("Annulla", x, SIDE_Y + 11, 32.0, BOLD)
            tap(UNDO, s.undoToken, x - 80, SIDE_Y - 56, x + 80, SIDE_Y + 56)
        }
    }

    private fun Out.tap(action: Int, token: Long, x0: Double, y0: Double, x1: Double, y1: Double) {
        free(x0, y0, x1, y1)
        list.add(DisplayElement.Touch(x0, y0, x1 - x0, y1 - y0, action, token))
    }

    private fun fit(s: String, size: Double, face: DisplayFont.Face, room: Double): String {
        val shorter = StreetNames.shorter(s)
        shorter.firstOrNull { DisplayFont.width(it, size, face) <= room }?.let { return it }
        var t = shorter.last()
        while (t.length > 1 && DisplayFont.width("$t…", size, face) > room) t = t.dropLast(1)
        return "$t…"
    }

    private fun split(s: String): Pair<String, String> = if (s.endsWith(" m") || s.endsWith(" km")) s.substringBefore(' ') to s.substringAfter(' ') else s to ""

    companion object {
        const val TURN = 1
        const val SPEED = 2
        const val TRIP = 3
        const val LINE = 4
        const val NOTES = 5
        const val BUTTONS = 6
        const val FASTER = 7
        private const val MOST_SYMBOLS = 80
        // Le azioni dei tasti.
        const val CLOSE_ROAD = 1
        const val UNDO = 2
        const val REFUSE_FASTER = 3
        const val TAKE_FASTER = 4
        private const val GOOGLE_SIZE = 18.0

        /** Una svolta appena fatta: l'app di solito cambia indicazione prima. */
        private const val PAST_M = 15.0
        private const val STREET_W = 446.0
        private const val SIDE_X = 185.0
        private const val SIDE_Y = 434.0
        private const val SIDE_R = 66.0
        private const val CLOSED_ASK = "Strada chiusa?"
        private val REGULAR = DisplayFont.Face.REGULAR
        private val MEDIUM = DisplayFont.Face.MEDIUM
        private val BOLD = DisplayFont.Face.BOLD
        private const val WHITE = -1
        private const val INK = 0xE0090B0F.toInt()
        private const val CARD = 0xFF0C0E12.toInt()
        private const val KEY = 0xFF262930.toInt()
        private const val CLOSED_RED = 0xFFD62828.toInt()
        private const val SOFT = 0xFFDFE3E8.toInt()
        private const val SOFT_WHITE = 0xFFEEF0F3.toInt()
        private const val SOFT_GREY = 0xFFCFD4DA.toInt()
        private const val GREEN = 0xFF5CBF4A.toInt()
        private const val GREEN_TEXT = 0xFF7FDC6C.toInt()
        private const val BLUE = 0xFF46A3E0.toInt()
        private const val BLUE_TEXT = 0xFF6FC0F5.toInt()
    }
}
