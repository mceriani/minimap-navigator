package it.minimapnav

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Tutto quello che sta sopra la mappa: la cornice tonda (o il bordo), la freccia dell'auto,
 * il nord, il nome della via, la velocità e la riga verde del viaggio.
 * La mappa vera e propria la disegna MapLibre sotto questa vista.
 */
class HudView(context: Context) : View(context) {

    var style: RadarStyle = RadarStyle.ALL[0]
    /** true = vista tonda (simula lo schermo rotondo), false = rettangolare a tutto schermo. */
    var round = false
    var hasPosition = false
    /** Direzione di marcia in radianti, 0 = nord, senso orario. */
    var heading = 0.0
    /** Velocità in m/s. */
    var speed = 0f
    /** Avanzamento lungo il percorso da 0 a 1, null se non c'è un percorso. */
    var progress: Float? = null
    var streetName = ""
    var status = ""
    /** Dettaglio tecnico sotto lo stato (per esempio il motivo di un errore), in piccolo. */
    var statusDetail = ""
    /** Versione e commit, in piccolo, per sapere quale versione è installata. */
    var version = ""
    /** Spazio occupato da barra di stato (in alto) e tasti di Android (in basso), in pixel. */
    var insetTop = 0f
    var insetBottom = 0f
    private var banner = ""
    private var bannerUntil = 0L

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = bold
    }
    private val mask = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val arrow = Path()
    private val rect = RectF()

    fun showBanner(msg: String, millis: Long = 2000) {
        banner = msg
        bannerUntil = System.currentTimeMillis() + millis
        invalidate()
    }

    /** Raggio e centro del cerchio nella vista tonda. */
    private fun circle(w: Float, h: Float): Triple<Float, Float, Float> {
        val r = min(w, h) / 2f - 14 * dp
        val usableTop = insetTop
        val usableH = h - insetTop - insetBottom
        return Triple(w / 2f, usableTop + usableH * 0.46f, r)
    }

    /** Il bordo della vista tonda (centro e raggio), o null a tutto schermo. */
    fun border(w: Float, h: Float): Triple<Float, Float, Float>? = if (round) circle(w, h) else null

    /** Dove sta l'auto sullo schermo: la mappa viene centrata su questo punto. */
    fun carPoint(w: Float, h: Float): PointF =
        if (round) {
            val (cx, cy, r) = circle(w, h)
            PointF(cx, cy + r * (if (tilted) 0.5f else 140f / 360f))
        } else {
            // Nella vista inclinata l'auto sta più in basso: davanti si vede la strada che si allontana.
            PointF(w / 2f, insetTop + (h - insetTop - insetBottom) * (if (tilted) 0.72f else 0.66f))
        }

    /** true con la vista inclinata: cambia la posizione dell'auto, la foschia in alto e il segnaposto. */
    var tilted = false
    /** Bandierina d'arrivo sullo schermo: solo quando la fine del percorso si vede davvero. */
    var arrival: PointF? = null
    /** Vista inclinata: direzione sullo schermo (dall'auto) del nord, misurata con la prospettiva vera. */
    var northDir: PointF? = null
    /** Prossima indicazione (riquadro in alto) e via in cui si entra, null senza percorso. */
    var maneuver: Maneuver? = null
    var maneuverStreet = ""
    /** Seconda manovra, solo se arriva subito dopo la prima (riga "Poi"). */
    var maneuverThen: Maneuver? = null
    /** Metri e secondi che mancano all'arrivo, null senza percorso. */
    var remainingM: Double? = null
    var remainingS: Double? = null
    /** true mentre è aperto il menu (tasto con le tre righe). */
    var menuOpen = false
    private val menuRows = LinkedHashMap<Button, RectF>()
    /** Spazio libero per la mappa tra il riquadro in alto e la barra in basso (dall'ultimo disegno). */
    private val freeArea = RectF()

    /** Vista tonda: spazio libero davanti all'auto con le scritte di adesso, vedi [Geo.dialAheadShare]. */
    fun clearAheadShare(): Double = Geo.dialAheadShare(maneuverThen != null, maneuver?.turn == Turn.ARRIVE)

    /** Quanti pixel di mappa ci sono dall'auto al bordo superiore visibile, per scegliere lo zoom. */
    fun viewRadiusPx(w: Float, h: Float): Float = if (round) circle(w, h).third else min(w, h) * 0.75f

    /** Tasti disegnati sullo schermo: cosa fanno e dove sono (per capire cosa è stato toccato). */
    enum class Button { MENU, STYLE, DETAIL, VIEW, LABELS, BARS, OPTIONS, DEMO, LICENSES }
    private val buttons = LinkedHashMap<Button, RectF>()
    /** true mentre la simulazione di viaggio è in corso (cambia la scritta del tasto). */
    var demoRunning = false
    /** Nome del livello di dettaglio attuale, scritto sul tasto. */
    var detailLabel = MapStyle.Detail.MED.label

    /** Opzioni accese, per le spunte del pannello. */
    var options: Set<MapStyle.Option> = MapStyle.Option.DEFAULT
    /** true se sulla mappa c'è un percorso da seguire. */
    var hasRoute = false
    /** Quanto è scurita la mappa da "Percorso in risalto", 0 se per niente: la foschia della vista inclinata la segue. */
    var veil = 0f
    /** true mentre è aperto il pannello "Opzioni mappa". */
    var panelOpen = false
    private val optionRows = LinkedHashMap<MapStyle.Option, RectF>()
    private val panelRect = RectF()

    /** Nel pannello aperto: l'opzione toccata, oppure null (tocco su "Chiudi" o fuori dal pannello). */
    fun optionAt(x: Float, y: Float): MapStyle.Option? =
        optionRows.entries.firstOrNull { (_, r) -> x >= r.left && x <= r.right && y >= r.top && y <= r.bottom }?.key

    /** Nel menu aperto: la voce toccata, oppure null (tocco fuori, che chiude il menu). */
    fun menuAt(x: Float, y: Float): Button? =
        menuRows.entries.firstOrNull { (_, r) -> x >= r.left && x <= r.right && y >= r.top && y <= r.bottom }?.key

    /** Restituisce il tasto che si trova nel punto toccato, oppure null. */
    fun buttonAt(x: Float, y: Float): Button? {
        if (panelOpen || menuOpen) return null
        val pad = 8 * dp
        return buttons.entries.firstOrNull { (_, r) ->
            x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad
        }?.key
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        buttons.clear()
        if (round) drawRound(canvas, w, h) else drawRect(canvas, w, h)

        val car = carPoint(w, h)
        arrival?.let { drawFlag(canvas, it.x, it.y) }
        if (hasPosition) {
            if (tilted && !round) drawNorthMark(canvas, car)
            if (tilted) drawCarTilted(canvas, car.x, car.y) else drawCar(canvas, car.x, car.y)
        }

        if (status.isNotEmpty() && statusDetail.isNotEmpty()) {
            drawDetail(canvas, w, if (round) circle(w, h).second + 40 * dp else insetTop + 100 * dp)
        }
        if (System.currentTimeMillis() < bannerUntil) pill(canvas, w / 2f, h * 0.42f, banner, 18f)
        if (menuOpen) drawMenu(canvas, w, h)
        if (panelOpen) drawPanel(canvas, w, h)

        // Attribuzione richiesta dalle licenze dei dati e delle tile, e versione installata.
        text.textSize = 10 * dp
        text.typeface = Typeface.DEFAULT
        text.color = Color.argb(170, 255, 255, 255)
        val bottom = h - insetBottom
        canvas.drawText(ATTRIBUTION, w / 2f, bottom - 6 * dp, text)
        if (version.isNotEmpty()) canvas.drawText(version, w / 2f, bottom - 19 * dp, text)
        text.color = Color.WHITE
        text.typeface = bold
    }

    /** true se la bandierina piantata in (x, y) sta tutta nello spazio libero della mappa. */
    fun canShowFlag(x: Float, y: Float): Boolean {
        val top = y - 40 * dp
        val right = x + 28 * dp
        if (!round) return freeArea.contains(x, top) && freeArea.contains(right, y)
        val (cx, cy, r) = circle(width.toFloat(), height.toFloat())
        fun inside(px: Float, py: Float) = Math.hypot((px - cx).toDouble(), (py - cy).toDouble()) < r - 20 * dp
        // In cima al cerchio c'è l'indicazione, in fondo i tre numeri e la riga del viaggio.
        return top > cy - r * Geo.DIAL_FLAG_LIMIT && y < cy + r * 0.52f && inside(x, y) && inside(right, top)
    }

    private fun topText() = if (status.isNotEmpty()) status else streetName

    /** Fondo di numeri e scritte nella vista tonda: velo trasparente (la mappa si intravede) o nero pieno. */
    var solidLabels = false
    /** A quale semaforo si gira, contando da quello davanti; 0 = non si gira a un semaforo. */
    var lightsToTurn = 0
    /** Vista tonda: i riquadri trasparenti disegnati nell'ultimo fotogramma, in pixel dello schermo. */
    val labelAreas = ArrayList<RectF>()
    /** Vista tonda con le barre colorate sul bordo (velocità e viaggio), o con i tre numeri in linea. */
    var sideBars = false
    private val dialEdge = RectF(15f, 15f, 705f, 705f)
    private val medium = Typeface.create(Typeface.DEFAULT, 500, false)

    /** Colore dietro numeri e scritte. Sulle mappe chiare o con strade bianche il velo è più scuro, altrimenti il bianco non si legge. */
    private fun labelBack(): Int = when {
        solidLabels -> CARD
        Color.luminance(style.land) > 0.3f || Color.luminance(style.main) > 0.7f -> Color.argb(189, 9, 11, 15)
        else -> Color.argb(148, 9, 11, 15)
    }

    /**
     * Vista tonda: la mappa riempie tutto il cerchio, sopra ci sono solo piccole scritte. In alto la prossima
     * indicazione, in basso in linea velocità, ora di arrivo e strada che manca, e sotto la riga verde del viaggio.
     * Posizioni e misure sono su un cerchio di 720 punti, quanti ne ha il monitor.
     */
    private fun drawRound(canvas: Canvas, w: Float, h: Float) {
        labelAreas.clear()
        val (cx, cy, radius) = circle(w, h)
        mask.reset()
        mask.addRect(0f, 0f, w, h, Path.Direction.CW)
        mask.addCircle(cx, cy, radius, Path.Direction.CW)
        fill.color = BACKGROUND
        canvas.drawPath(mask, fill)

        canvas.save()
        canvas.translate(cx - radius, cy - radius)
        canvas.scale(radius / 360f, radius / 360f)
        if (sideBars) dialWithBars(canvas) else dialInLine(canvas)
        val m = maneuver
        if (status.isEmpty() && m != null) dialManeuver(canvas, m)
        canvas.restore()

        // Senza indicazione in alto ci va l'avviso, se c'è, oppure il nome della via.
        if (status.isNotEmpty() || m == null) {
            val t = topText()
            if (t.isNotEmpty()) pill(canvas, cx, cy - radius + 42 * dp, t, 18f, w - 180 * dp)
        }

        // Sotto il cerchio un solo tasto: il menu.
        val by = min(cy + radius + 48 * dp, h - insetBottom - 70 * dp)
        menuButton(canvas, RectF(w / 2f - 30 * dp, by - 30 * dp, w / 2f + 30 * dp, by + 30 * dp))
    }

    /** In basso in linea velocità, ora di arrivo e strada che manca, e sotto la riga verde del viaggio. */
    private fun dialInLine(canvas: Canvas) {
        if (hasPosition) dialNumber(canvas, 360 - Geo.DIAL_NUMBER_X, Geo.DIAL_NUMBER_Y, "${(speed * 3.6f).toInt()}", "km/h")
        val rm = remainingM
        val rs = remainingS
        if (rm != null && rs != null) {
            dialNumber(canvas, 360f, Geo.DIAL_NUMBER_Y, clockAfter(rs), minutesLeft(rs), medium, SOFT_WHITE)
            val (value, unit) = splitUnit(Guidance.distanceLabel(rm))
            dialNumber(canvas, 360 + Geo.DIAL_NUMBER_X, Geo.DIAL_NUMBER_Y, value, unit)
        }
        progress?.let { dialTrip(canvas, it) }
    }

    /**
     * Le barre colorate sul bordo, che si riempiono dal basso: verde la velocità su 130, blu la strada già fatta. I numeri
     * stanno accanto alla loro barra, con l'unità dello stesso colore, e l'ora di arrivo in fondo.
     */
    private fun dialWithBars(canvas: Canvas) {
        dialBar(canvas, true, (speed * 3.6f / 130f).coerceIn(0f, 1f), GREEN)
        progress?.let { dialBar(canvas, false, it, BLUE) }
        if (hasPosition) dialNumber(canvas, 360 - Geo.BARS_NUMBER_X, Geo.BARS_NUMBER_Y, "${(speed * 3.6f).toInt()}", "km/h", bold, GREEN_TEXT)
        val rm = remainingM ?: return
        val rs = remainingS ?: return
        val (value, unit) = splitUnit(Guidance.distanceLabel(rm))
        dialNumber(canvas, 360 + Geo.BARS_NUMBER_X, Geo.BARS_NUMBER_Y, value, unit, bold, BLUE_TEXT, flag = true)
        dialNumber(canvas, 360f, Geo.BARS_ARRIVAL_Y, clockAfter(rs), minutesLeft(rs), medium, SOFT)
    }

    /** Barra sul bordo, da 56,5 gradi sotto il centro a 5,5 sopra, a sinistra o a destra. */
    private fun dialBar(canvas: Canvas, left: Boolean, f: Float, color: Int) {
        val start = if (left) 123.5f else 56.5f
        val sweep = if (left) 62f else -62f
        // Bordo nero pieno di circa 9 per lato, fino al bordo del cerchio: stacca la barra dalla mappa, anche di giorno e nella parte vuota.
        stroke.color = CARD
        stroke.strokeWidth = 30f
        canvas.drawArc(dialEdge, start, sweep, false, stroke)
        stroke.color = Color.argb(51, 255, 255, 255)
        stroke.strokeWidth = 11f
        canvas.drawArc(dialEdge, start, sweep, false, stroke)
        stroke.color = color
        canvas.drawArc(dialEdge, start, sweep * f.coerceIn(0.012f, 1f), false, stroke)
    }

    /** Oltre l'ora i minuti si capiscono da soli: "5 h 40". */
    private fun minutesLeft(seconds: Double): String =
        Guidance.timeLabel(seconds).let { if (" h " in it) it.removeSuffix(" min") else it }

    /** Riga del viaggio: verde la strada già fatta, in fondo la bandierina. */
    private fun dialTrip(canvas: Canvas, f: Float) {
        val y = Geo.DIAL_TRIP_Y
        val x0 = Geo.DIAL_TRIP_X0
        val x1 = Geo.DIAL_TRIP_X1
        // Fascetta un po' più scura delle altre: la riga è sottile e deve staccare da qualsiasi strada.
        fill.color = if (solidLabels) CARD else Color.argb(204, 9, 11, 15)
        canvas.drawRoundRect(Geo.DIAL_TRIP_LEFT, y - 12, Geo.DIAL_TRIP_RIGHT, y + 12, 12f, 12f, fill)
        stroke.strokeWidth = 7f
        stroke.color = Color.argb(61, 255, 255, 255)
        canvas.drawLine(x0, y, x1, y, stroke)
        stroke.color = GREEN
        canvas.drawLine(x0, y, x0 + (x1 - x0) * f.coerceIn(0.01f, 1f), y, stroke)
        checkers(canvas, x1 + 13, y + 9, 18f)
    }

    private fun dialBox(canvas: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float) {
        fill.color = labelBack()
        canvas.drawRoundRect(x, y, x + w, y + h, r, r, fill)
        val (cx, cy, radius) = circle(width.toFloat(), height.toFloat())
        val k = radius / 360f
        labelAreas.add(RectF(cx - radius + x * k, cy - radius + y * k, cx - radius + (x + w) * k, cy - radius + (y + h) * k))
    }

    /** Scritta con un bordo scuro sottile, che resta leggibile anche se sotto passa una strada chiara. */
    private fun dialText(canvas: Canvas, s: String, x: Float, y: Float, size: Float, face: Typeface, color: Int = Color.WHITE) {
        text.textSize = size
        text.typeface = face
        text.style = Paint.Style.STROKE
        text.strokeJoin = Paint.Join.ROUND
        text.strokeWidth = size * 0.12f
        text.color = Color.argb(224, 9, 11, 15)
        canvas.drawText(s, x, y, text)
        text.style = Paint.Style.FILL
        text.color = color
        canvas.drawText(s, x, y, text)
        text.color = Color.WHITE
        text.typeface = bold
    }

    private fun widthOf(s: String, size: Float, face: Typeface): Float {
        text.textSize = size
        text.typeface = face
        return text.measureText(s).also { text.typeface = bold }
    }

    /** "12,4 km" -> "12,4" e "km", "2ª uscita" -> "2ª" e "uscita". "Ora" non ha unità. */
    private fun splitUnit(s: String): Pair<String, String> =
        if (' ' in s && s[0].isDigit()) s.substringBefore(' ') to s.substringAfter(' ') else s to ""

    /**
     * Un numero in basso, centrato in [x], con la seconda riga sotto (unità o minuti). Attorno alle cifre c'è lo stesso
     * spazio su tutti i lati: conta la loro altezza vera, 0,711 del carattere. Un numero lungo come "1.204" ha le cifre
     * un po' più piccole, centrate in altezza rispetto alle altre.
     */
    private fun dialNumber(canvas: Canvas, x: Float, y: Float, value: String, below: String, face: Typeface = bold, color: Int = SOFT_GREY, flag: Boolean = false) {
        val size = 42f
        val small = 24f
        val side = 11f
        val digits = if (value.length > 4 && ':' !in value) size * 0.84f else size
        val flagW = if (flag) small else 0f
        val w = max(widthOf(value, digits, bold), widthOf(below, small, face) + flagW)
        val top = y - size * 0.711f - side - 2
        dialBox(canvas, x - w / 2 - side, top, w + 2 * side, size * 0.711f + small * 1.16f + 2 * side + 4, 14f)
        dialText(canvas, value, x, y - (size - digits) * 0.355f, digits, bold)
        dialText(canvas, below, x + flagW / 2, y + small * 1.16f, small, face, color)
        if (flag) checkers(canvas, x + flagW / 2 - widthOf(below, small, face) / 2 - flagW, y + small * 1.16f, small * 0.8f)
    }

    /** Prossima indicazione: freccia e distanza, sotto la via in cui si entra, e la svolta dopo se è vicina. */
    private fun dialManeuver(canvas: Canvas, m: Maneuver) {
        val side = 58f
        val cy = 48f
        val (value, unit) = splitUnit(Guidance.headline(m))
        // Così in alto il cerchio è stretto: i metri ci stanno sempre, una parola lunga ("Prosegui") va scritta più piccola.
        var size = 48f
        while (size > 30f && side + size * 0.26f + widthOf(value, size, bold) + size * 0.3f > Geo.dialWidthAt(cy - side / 2 - 6) - 28) size -= 1f
        val valueW = widthOf(value, size, bold)
        val unitSize = size * 0.58f
        val unitW = if (unit.isEmpty()) 0f else size * 0.12f + widthOf(unit, unitSize, bold)
        val w = side + size * 0.26f + valueW + unitW
        var x = 360 - w / 2
        dialBox(canvas, x - 6, cy - side / 2 - 6, w + size * 0.3f + 6, side + 12, side * 0.34f)
        fill.color = style.route
        canvas.drawRoundRect(x, cy - side / 2, x + side, cy + side / 2, side * 0.24f, side * 0.24f, fill)
        maneuverIcon(canvas, m, x + side / 2, cy, side * 0.8f, MapStyle.inkOn(style.route))
        x += side + size * 0.26f
        text.textAlign = Paint.Align.LEFT
        dialText(canvas, value, x, cy + size * 0.36f, size, bold)
        if (unit.isNotEmpty()) dialText(canvas, unit, x + valueW + size * 0.12f, cy + size * 0.36f, unitSize, bold)
        text.textAlign = Paint.Align.CENTER

        val street = when {
            m.turn == Turn.ARRIVE -> "Arrivo a destinazione"
            m.turn == Turn.STRAIGHT -> streetName
            m.turn == Turn.ROUNDABOUT && !m.inside -> exitAndStreet(m)
            else -> maneuverStreet
        }
        // Una strada può non avere né nome né sigla: allora la riga non c'è, e la svolta dopo sale al suo posto.
        val thenUp = if (street.isEmpty()) 48f else 0f
        if (street.isNotEmpty()) {
            // Il cerchio in alto è stretto: un nome lungo si rimpicciolisce un po', e solo dopo si accorcia.
            val maxW = 446f
            var s = 30f
            while (s > 26f && widthOf(street, s, medium) > maxW) s -= 1f
            text.textSize = s
            text.typeface = medium
            val line = fit(street, maxW)
            val lw = widthOf(line, s, medium)
            dialBox(canvas, 360 - lw / 2 - 12, 80.5f, lw + 24, 43.5f, 21.75f)
            dialText(canvas, line, 360f, 112f, s, medium, SOFT_WHITE)
        }
        val then = maneuverThen
        dialLight(canvas, (if (then == null) 129f else 176f) - thenUp)
        if (then == null) return
        val gap = Guidance.distanceLabel(Guidance.gap(m, then))
        val poi = widthOf("Poi", 26f, medium)
        val tw = poi + 44 + widthOf(gap, 26f, medium)
        x = 360 - tw / 2
        dialBox(canvas, x - 14, 129f - thenUp, tw + 28, 42f, 21f)
        text.textAlign = Paint.Align.LEFT
        dialText(canvas, "Poi", x, 159f - thenUp, 26f, medium, SOFT)
        dialText(canvas, gap, x + poi + 44, 159f - thenUp, 26f, medium)
        text.textAlign = Paint.Align.CENTER
        maneuverIcon(canvas, then, x + poi + 22, 150f - thenUp, 34f)
    }

    /** "2° semaforo" su una fascetta, con il disegno del semaforo: si gira lì. [top] = bordo alto. */
    private fun dialLight(canvas: Canvas, top: Float) {
        if (lightsToTurn == 0) return
        val label = lightLabel()
        val lw = widthOf(label, 26f, medium)
        val w = 24f + lw
        val x = 360 - w / 2
        dialBox(canvas, x - 14, top, w + 28, 42f, 21f)
        lightIcon(canvas, x + 7, top + 21, 28f)
        text.textAlign = Paint.Align.LEFT
        dialText(canvas, label, x + 24, top + 30, 26f, medium, SOFT_WHITE)
        text.textAlign = Paint.Align.CENTER
    }

    private fun lightLabel() = "$lightsToTurn° semaforo"

    /** Semaforo alto [h] centrato in (cx, cy), come quello sulla mappa. */
    private fun lightIcon(canvas: Canvas, cx: Float, cy: Float, h: Float) {
        val w = h * 0.5f
        fill.color = SOFT_WHITE
        canvas.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, w * 0.33f, w * 0.33f, fill)
        for ((i, c) in LIGHTS.withIndex()) {
            fill.color = c
            canvas.drawCircle(cx, cy + (i - 1) * h * 0.29f, h * 0.12f, fill)
        }
    }

    /** Bandierina a scacchi piatta, alta [s], accanto ai chilometri che mancano. */
    private fun checkers(canvas: Canvas, x: Float, y: Float, s: Float) {
        fill.color = Color.WHITE
        canvas.drawRect(x, y - s, x + s * 0.1f, y, fill)
        val c = s * 0.17f
        for (i in 0 until 4) for (j in 0 until 3) {
            fill.color = if ((i + j) % 2 == 0) Color.WHITE else Color.rgb(48, 52, 58)
            val sx = x + s * 0.1f + i * c
            val sy = y - s + j * c
            canvas.drawRect(sx, sy, sx + c, sy + c, fill)
        }
    }

    /** Ora dell'orologio tra [seconds] secondi: "9:26". */
    private fun clockAfter(seconds: Double): String {
        val t = java.util.Calendar.getInstance().apply { add(java.util.Calendar.SECOND, seconds.toInt()) }
        return String.format(java.util.Locale.ITALY, "%d:%02d", t.get(java.util.Calendar.HOUR_OF_DAY), t.get(java.util.Calendar.MINUTE))
    }

    /**
     * Vista a tutto schermo, come un navigatore: in alto la prossima indicazione, in basso una barra con
     * velocità, ora di arrivo, minuti e km che mancano, e il tasto del menu. In mezzo solo mappa.
     */
    private fun drawRect(canvas: Canvas, w: Float, h: Float) {
        val bottom = h - insetBottom
        if (tilted) {
            // Foschia verso l'orizzonte: in lontananza la mappa sfuma, l'occhio resta sulla strada vicina.
            haze(canvas, 0f, insetTop + (h - insetTop) * 0.26f, w)
        } else {
            shade(canvas, 0f, insetTop + 96 * dp, w, true)
        }
        shade(canvas, bottom - 170 * dp, h, w, false)

        // In alto: riquadro della prossima indicazione (o un avviso, se c'è un problema).
        val cardTop = insetTop + 10 * dp
        var cardBottom = insetTop + 10 * dp
        val m = maneuver
        if (status.isEmpty() && m != null) {
            cardBottom = drawManeuverCard(canvas, w, cardTop, m)
        } else if (status.isNotEmpty()) {
            pill(canvas, w / 2f, insetTop + 40 * dp, status, 19f, w - 32 * dp)
            cardBottom = insetTop + 62 * dp
        }

        // In basso: la barra del viaggio, e sopra il nome della via in cui sono.
        val barBottom = bottom - 30 * dp
        val barTop = barBottom - 72 * dp
        drawTripBar(canvas, w, barTop, barBottom)
        if (streetName.isNotEmpty()) pill(canvas, w / 2f, barTop - 26 * dp, streetName, 16f, w - 48 * dp)
        freeArea.set(18 * dp, cardBottom + 18 * dp, w - 18 * dp, barTop - 58 * dp)
    }

    /**
     * Riquadro in alto: freccia della manovra, distanza grande e via in cui si entra. Sta a metà tra la
     * larghezza delle scritte e quella dello schermo, così ai lati resta la mappa. Ritorna il bordo basso.
     */
    private fun drawManeuverCard(canvas: Canvas, w: Float, top: Float, m: Maneuver): Float {
        val then = maneuverThen
        val pad = 10.5f * dp
        val side = 62 * dp
        val textLeft = pad + side + 14 * dp          // dal bordo sinistro del riquadro
        val textRight = 16 * dp
        val maxW = w - 24 * dp - textLeft - textRight
        val distance = Guidance.headline(m)
        val line = when {
            m.turn == Turn.ARRIVE -> "Arrivo a destinazione"
            m.turn == Turn.STRAIGHT -> if (streetName.isNotEmpty()) "su $streetName" else "dritto"
            m.turn == Turn.ROUNDABOUT && !m.inside -> exitAndStreet(m)
            maneuverStreet.isNotEmpty() -> maneuverStreet
            else -> Guidance.words(m.turn)
        }
        fun big() { text.textSize = 32 * dp; text.typeface = bold; text.color = Color.WHITE }
        var streetSize = 20f
        fun street() { text.textSize = streetSize * dp; text.typeface = Typeface.DEFAULT; text.color = Color.argb(215, 255, 255, 255) }
        big()
        // Spazio per la distanza più lunga: con una via corta il riquadro non cambia larghezza mentre i metri calano.
        var textW = max(text.measureText(distance), text.measureText("88,8 km"))
        street()
        // Un nome lungo prima scende a 18, la misura minima da leggere guidando, e solo dopo si abbrevia.
        while (streetSize > 18f && text.measureText(line) > maxW) { streetSize -= 0.5f; street() }
        val streetLine = fit(line, maxW)
        textW = max(textW, text.measureText(streetLine))

        // A metà tra la larghezza delle scritte e quella dello schermo.
        val cardW = (textLeft + textW + textRight + w - 24 * dp) / 2f
        val left = (w - cardW) / 2f
        val main = top + side + 2 * pad
        val r = RectF(left, top, left + cardW, main)
        fill.color = CARD
        canvas.drawRoundRect(r, 19 * dp, 19 * dp, fill)
        // Quadrato colorato con la freccia, nel colore del percorso: si lega alla linea sulla mappa.
        val sq = RectF(r.left + pad, r.top + pad, r.left + pad + side, main - pad)
        fill.color = style.route
        canvas.drawRoundRect(sq, 13.5f * dp, 13.5f * dp, fill)
        maneuverIcon(canvas, m, sq.centerX(), sq.centerY(), 49 * dp, MapStyle.inkOn(style.route))

        val x = r.left + textLeft
        text.textAlign = Paint.Align.LEFT
        big()
        canvas.drawText(distance, x, r.top + 38.5f * dp, text)
        street()
        canvas.drawText(streetLine, x, r.top + 67 * dp, text)
        text.color = Color.WHITE
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
        return drawPills(canvas, w / 2f, main + 7 * dp, main, then, if (then == null) 0.0 else Guidance.gap(m, then))
    }

    /**
     * Seconda svolta ravvicinata: "Poi", freccia e metri in un'etichetta staccata sotto il riquadro, che così resta
     * sempre alto uguale. Sotto il riquadro c'è posto per UNA sola riga di etichette. Ritorna il bordo basso.
     */
    private fun drawPills(canvas: Canvas, cx: Float, top: Float, none: Float, then: Maneuver?, gapM: Double): Float {
        // Se si gira a un semaforo la sua etichetta sta sulla stessa riga: insieme restano centrate.
        val label = lightLabel()
        text.textSize = 18 * dp
        text.typeface = medium
        val lightW = if (lightsToTurn == 0) 0f else 16 * dp + 17 * dp + text.measureText(label) + 16 * dp
        val between = if (then != null && lightW > 0) 6 * dp else 0f
        val thenW = if (then == null) 0f else drawThenPill(canvas, cx - (lightW + between) / 2, top, then, gapM)
        if (lightW > 0) {
            val left = cx + (thenW + between - lightW) / 2
            fill.color = CARD
            canvas.drawRoundRect(left, top, left + lightW, top + 34 * dp, 17 * dp, 17 * dp, fill)
            lightIcon(canvas, left + 21 * dp, top + 17 * dp, 20 * dp)
            text.textAlign = Paint.Align.LEFT
            text.textSize = 18 * dp
            text.typeface = medium
            text.color = Color.WHITE
            canvas.drawText(label, left + 33 * dp, top + 23.4f * dp, text)
            text.typeface = bold
            text.textAlign = Paint.Align.CENTER
        }
        return if (thenW + lightW > 0) top + 34 * dp else none
    }

    /** L'etichetta "Poi" centrata in [cx]. Ritorna la sua larghezza. */
    private fun drawThenPill(canvas: Canvas, cx: Float, top: Float, then: Maneuver, gapM: Double): Float {
        val gap = Guidance.distanceLabel(gapM)
        fun word() { text.textSize = 18 * dp; text.typeface = Typeface.DEFAULT; text.color = Color.argb(199, 255, 255, 255) }
        fun metres() { text.textSize = 18 * dp; text.typeface = medium; text.color = Color.WHITE }
        word()
        val wordW = text.measureText("Poi")
        metres()
        val gapW = text.measureText(gap)
        val pillW = 16 * dp + wordW + 8 * dp + 22 * dp + 8 * dp + gapW + 16 * dp
        val left = cx - pillW / 2
        val bottom = top + 34 * dp
        fill.color = CARD
        canvas.drawRoundRect(left, top, left + pillW, bottom, 17 * dp, 17 * dp, fill)
        val base = top + 23.4f * dp
        text.textAlign = Paint.Align.LEFT
        word()
        canvas.drawText("Poi", left + 16 * dp, base, text)
        metres()
        canvas.drawText(gap, left + pillW - 16 * dp - gapW, base, text)
        maneuverIcon(canvas, then, left + 16 * dp + wordW + 19 * dp, top + 17 * dp, 24 * dp)
        text.color = Color.WHITE
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
        return pillW
    }

    /** "2ª uscita · Via Roma", o solo l'uscita se la strada non ha un nome. */
    private fun exitAndStreet(m: Maneuver) = Guidance.exitLabel(m) + if (maneuverStreet.isEmpty()) "" else " · $maneuverStreet"

    /** La freccia della manovra, di colore [ink]: bianca sulle etichette scure, scura sui percorsi chiari. */
    private fun maneuverIcon(canvas: Canvas, m: Maneuver, cx: Float, cy: Float, size: Float, ink: Int = Color.WHITE) =
        if (m.turn == Turn.ROUNDABOUT) ringIcon(canvas, m, cx, cy, size * 1.25f, ink) else centredTurnIcon(canvas, m.turn, cx, cy, size, ink)

    /** Rotonda vista arrivando dal basso: l'anello con le altre uscite in chiaro, e la freccia che gira fino alla sua. */
    private fun ringIcon(canvas: Canvas, m: Maneuver, cx: Float, cy: Float, s: Float, ink: Int) {
        val r = s * 0.215f
        val y = cy + s * 0.05f
        fun px(a: Double, l: Float) = cx + (Math.sin(Math.toRadians(a)) * l).toFloat()
        fun py(a: Double, l: Float) = y - (Math.cos(Math.toRadians(a)) * l).toFloat()
        // Un'uscita quasi attaccata all'entrata coprirebbe il gambo: si disegna un po' più in là.
        val out = m.degrees.coerceIn(-140.0, 140.0)
        stroke.color = Color.argb(115, Color.red(ink), Color.green(ink), Color.blue(ink))
        stroke.strokeWidth = s * 0.07f
        stroke.strokeCap = Paint.Cap.BUTT
        canvas.drawCircle(cx, y, r, stroke)
        // Più di cinque trattini sarebbero una raggiera.
        for (a in m.others.filter { Math.abs(it) < 150 && Math.abs(it - out) > 35 }.take(5)) canvas.drawLine(px(a, r), py(a, r), px(a, s * 0.36f), py(a, s * 0.36f), stroke)
        stroke.color = ink
        stroke.strokeWidth = s * 0.115f
        stroke.strokeCap = Paint.Cap.ROUND
        arrow.reset()
        arrow.moveTo(cx, y + s * 0.36f)
        arrow.lineTo(cx, y + r)
        // In senso antiorario dal basso fino all'uscita.
        rect.set(cx - r, y - r, cx + r, y + r)
        arrow.arcTo(rect, 90f, (out - 180).toFloat())
        arrow.lineTo(px(out, s * 0.34f), py(out, s * 0.34f))
        canvas.drawPath(arrow, stroke)
        canvas.save()
        canvas.translate(px(out, s * 0.34f), py(out, s * 0.34f))
        canvas.rotate(out.toFloat())
        arrow.reset()
        arrow.moveTo(0f, -s * 0.17f)
        arrow.lineTo(s * 0.16f, s * 0.04f)
        arrow.lineTo(-s * 0.16f, s * 0.04f)
        arrow.close()
        fill.color = ink
        canvas.drawPath(arrow, fill)
        canvas.restore()
    }

    /** Come [turnIcon], ma centrata sul suo ingombro vero: senza, le svolte finiscono in basso e di lato nel quadrato. */
    private fun centredTurnIcon(canvas: Canvas, t: Turn, cx: Float, cy: Float, size: Float, ink: Int) {
        val (dx, dy) = Guidance.arrowOffset(t)
        turnIcon(canvas, t, cx - dx * size, cy - dy * size, size, ink)
    }

    /** Barra in basso: velocità a sinistra, arrivo al centro, menu a destra; linea verde = viaggio fatto. */
    private fun drawTripBar(canvas: Canvas, w: Float, top: Float, bottom: Float) {
        val r = RectF(12 * dp, top, w - 12 * dp, bottom)
        fill.color = CARD
        canvas.drawRoundRect(r, 24 * dp, 24 * dp, fill)
        val cy = r.centerY()

        // Velocità.
        val sx = r.left + 50 * dp
        text.textSize = 32 * dp
        canvas.drawText(if (hasPosition) "${(speed * 3.6f).toInt()}" else "–", sx, cy + 6 * dp, text)
        text.textSize = 14 * dp
        text.color = Color.argb(200, 255, 255, 255)
        canvas.drawText("km/h", sx, cy + 26 * dp, text)
        text.color = Color.WHITE

        // Divisori sottili.
        stroke.color = Color.argb(45, 255, 255, 255)
        stroke.strokeWidth = 1 * dp
        canvas.drawLine(r.left + 100 * dp, r.top + 14 * dp, r.left + 100 * dp, r.bottom - 14 * dp, stroke)
        canvas.drawLine(r.right - 76 * dp, r.top + 14 * dp, r.right - 76 * dp, r.bottom - 14 * dp, stroke)

        // Centro: ora di arrivo grande, sotto minuti e km che mancano. Senza percorso: la direzione.
        val mx = (r.left + 100 * dp + r.right - 76 * dp) / 2f
        val rm = remainingM
        val rs = remainingS
        if (rm != null && rs != null) {
            val clock = clockAfter(rs)
            text.textSize = 24 * dp
            canvas.drawText("Arrivo $clock", mx, cy + 2 * dp, text)
            text.textSize = 18 * dp
            text.typeface = Typeface.DEFAULT
            text.color = Color.argb(200, 255, 255, 255)
            canvas.drawText("${Guidance.timeLabel(rs)}  ·  ${Guidance.distanceLabel(rm)}", mx, cy + 26 * dp, text)
            text.color = Color.WHITE
            text.typeface = bold
            // Avanzamento del viaggio: linea verde che arriva alla bandierina, sugli stessi km scritti sotto.
            progress?.let {
                lineBarThin(canvas, r.left + 114 * dp, r.right - 106 * dp, r.top + 10 * dp, it, GREEN)
                drawFlag(canvas, r.right - 98 * dp, r.top + 16 * dp, 0.32f)
            }
        } else if (hasPosition) {
            text.textSize = 18 * dp
            canvas.drawText("Direzione " + cardinal(), mx, cy + 7 * dp, text)
        }

        menuButton(canvas, RectF(r.right - 64 * dp, cy - 26 * dp, r.right - 12 * dp, cy + 26 * dp))
    }

    /** Tasto tondo con tre righe: apre il menu con stile, vista, opzioni e simulazione. */
    private fun menuButton(canvas: Canvas, r: RectF) {
        buttons[Button.MENU] = r
        fill.color = Color.argb(255, 38, 41, 48)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2, fill)
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2.6f * dp
        for (k in -1..1) {
            val y = r.centerY() + k * 7 * dp
            canvas.drawLine(r.centerX() - 10 * dp, y, r.centerX() + 10 * dp, y, stroke)
        }
    }

    /** Menu: le voci si toccano in grande; stile e dettaglio restano aperti per provarli di fila. */
    private fun drawMenu(canvas: Canvas, w: Float, h: Float) {
        menuRows.clear()
        fill.color = Color.argb(140, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)
        val items = Button.values().filter { it != Button.MENU && !(it == Button.DETAIL && tilted) && !(it in listOf(Button.LABELS, Button.BARS) && !round) }
        val rowH = 58 * dp
        // Largo quanto la barra del viaggio, così la copre senza lasciarne spuntare i bordi.
        val pw = w - 24 * dp
        val ph = 20 * dp + items.size * rowH + 52 * dp
        val left = (w - pw) / 2f
        val top = h - insetBottom - 30 * dp - ph
        panelRect.set(left, top, left + pw, top + ph)
        fill.color = Color.rgb(16, 19, 23)
        canvas.drawRoundRect(panelRect, 24 * dp, 24 * dp, fill)
        var y = top + 10 * dp
        text.textAlign = Paint.Align.LEFT
        for (b in items) {
            val r = RectF(left, y, left + pw, y + rowH)
            menuRows[b] = r
            val label = when (b) {
                Button.STYLE -> "Stile mappa: " + style.name
                Button.DETAIL -> "Dettaglio: $detailLabel"
                Button.VIEW -> if (round) "Passa alla vista intera" else "Passa alla vista tonda"
                Button.BARS -> "Barre colorate ai lati: " + if (sideBars) "sì" else "no"
                Button.LABELS -> "Sfondo delle scritte: " + if (solidLabels) "nero" else "trasparente"
                Button.OPTIONS -> "Opzioni mappa ›"
                Button.DEMO -> if (demoRunning) "■  Ferma la simulazione" else "▶  Simula un viaggio"
                Button.LICENSES -> "Licenze"
                Button.MENU -> ""
            }
            text.textSize = 18 * dp
            text.color = when (b) {
                Button.DEMO -> Color.parseColor("#d9a6ff")
                Button.LICENSES -> Color.argb(170, 255, 255, 255)
                else -> Color.WHITE
            }
            canvas.drawText(fit(label, pw - 40 * dp), left + 22 * dp, y + rowH / 2 + 6 * dp, text)
            if (b != items.last()) {
                stroke.color = Color.argb(35, 255, 255, 255)
                stroke.strokeWidth = 1 * dp
                canvas.drawLine(left + 18 * dp, y + rowH, left + pw - 18 * dp, y + rowH, stroke)
            }
            y += rowH
        }
        text.color = Color.WHITE
        text.textAlign = Paint.Align.CENTER
        text.textSize = 14 * dp
        text.color = Color.argb(170, 255, 255, 255)
        canvas.drawText("Tocca fuori per chiudere", w / 2f, y + 32 * dp, text)
        text.color = Color.WHITE
    }

    /**
     * Freccia della manovra dentro un quadrato di lato [size] centrato in (cx, cy): gambo dal basso
     * e punta nella direzione della svolta. Per l'arrivo una bandierina a scacchi.
     */
    private fun turnIcon(canvas: Canvas, t: Turn, cx: Float, cy: Float, size: Float, ink: Int) {
        if (t == Turn.ARRIVE) {
            // Centrata sul suo ingombro (asta e bandiera) e senza ombra: qui non è appoggiata sulla strada.
            val u = size / 50f
            drawFlag(canvas, cx - 12.2f * u, cy + 18.7f * u, u / dp, shadow = false)
            return
        }
        val a = Math.toRadians(Guidance.arrowDegrees(t))
        // Il gambo si sposta dal lato opposto alla svolta, così la freccia resta centrata nel quadrato.
        val shift = (-Math.sin(a) * size * 0.14).toFloat()
        val bx = cx + shift
        val by = cy + size * 0.40f
        val kx = bx
        val ky = cy + size * 0.02f
        val len = size * (if (t == Turn.STRAIGHT) 0.24f else 0.30f)
        val ex = (kx + Math.sin(a) * len).toFloat()
        val ey = (ky - Math.cos(a) * len).toFloat()
        stroke.color = ink
        stroke.strokeWidth = size * 0.13f
        arrow.reset()
        arrow.moveTo(bx, by)
        arrow.lineTo(kx, ky)
        arrow.lineTo(ex, ey)
        canvas.drawPath(arrow, stroke)
        // Punta triangolare.
        val hl = size * 0.22f
        val hw = size * 0.20f
        val ux = Math.sin(a).toFloat()
        val uy = -Math.cos(a).toFloat()
        val tipX = ex + ux * hl * 0.75f
        val tipY = ey + uy * hl * 0.75f
        arrow.reset()
        arrow.moveTo(tipX, tipY)
        arrow.lineTo(ex - ux * hl * 0.25f - uy * hw, ey - uy * hl * 0.25f + ux * hw)
        arrow.lineTo(ex - ux * hl * 0.25f + uy * hw, ey - uy * hl * 0.25f - ux * hw)
        arrow.close()
        fill.color = ink
        canvas.drawPath(arrow, fill)
    }

    /** Bandierina a scacchi con l'asta piantata in (x, y). [k] = scala (1 = circa 40 dp di altezza). */
    private fun drawFlag(canvas: Canvas, x: Float, y: Float, k: Float = 1f, shadow: Boolean = true) {
        val u = dp * k
        // Ombra alla base, così sembra appoggiata sulla strada.
        if (shadow) {
            fill.color = Color.argb(90, 0, 0, 0)
            rect.set(x - 7 * u, y - 2.5f * u, x + 7 * u, y + 2.5f * u)
            canvas.drawOval(rect, fill)
        }
        stroke.color = Color.argb(255, 20, 20, 22)
        stroke.strokeWidth = 4.2f * u
        canvas.drawLine(x, y, x, y - 38 * u, stroke)
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2.2f * u
        canvas.drawLine(x, y, x, y - 38 * u, stroke)
        val fw = 24 * u
        val fh = 16 * u
        val fx = x + 1 * u
        val fy = y - 38 * u
        fill.color = Color.argb(255, 20, 20, 22)
        canvas.drawRect(fx - 1.5f * u, fy - 1.5f * u, fx + fw + 1.5f * u, fy + fh + 1.5f * u, fill)
        val cs = fw / 4
        for (i in 0 until 4) for (j in 0 until 3) {
            fill.color = if ((i + j) % 2 == 0) Color.WHITE else Color.argb(255, 20, 20, 22)
            canvas.drawRect(fx + i * cs, fy + j * (fh / 3), fx + (i + 1) * cs, fy + (j + 1) * (fh / 3), fill)
        }
    }

    /** Pannello con un interruttore per ogni aggiunta alla mappa. */
    private fun drawPanel(canvas: Canvas, w: Float, h: Float) {
        optionRows.clear()
        fill.color = Color.argb(140, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)
        val opts = MapStyle.Option.MENU
        val rowH = 52 * dp
        val pw = min(w - 32 * dp, 420 * dp)
        val ph = 64 * dp + opts.size * rowH + 60 * dp
        val left = (w - pw) / 2f
        val top = (insetTop + (h - insetTop - insetBottom - ph) / 2f).coerceAtLeast(insetTop + 8 * dp)
        panelRect.set(left, top, left + pw, top + ph)
        fill.color = Color.rgb(16, 19, 23)
        canvas.drawRoundRect(panelRect, 22 * dp, 22 * dp, fill)
        text.textSize = 20 * dp
        canvas.drawText("Opzioni mappa", w / 2f, top + 40 * dp, text)
        text.textAlign = Paint.Align.LEFT
        var y = top + 64 * dp
        for (o in opts) {
            val r = RectF(left, y, left + pw, y + rowH)
            optionRows[o] = r
            val on = o in options
            text.textSize = 16 * dp
            text.typeface = Typeface.DEFAULT
            // Quando un interruttore acceso per ora non cambia niente sulla mappa lo dico qui, altrimenti sembrerebbe rotto.
            val note = when {
                o !in options -> ""
                o == MapStyle.Option.FOCUS && !hasRoute -> " (durante il viaggio)"
                o == MapStyle.Option.BUILDINGS && detailLabel == MapStyle.Detail.MIN.label && MapStyle.Option.TILT !in options ->
                    " (spenti da \"Minimo\")"
                else -> ""
            }
            canvas.drawText(fit(o.label + note, pw - 110 * dp), left + 20 * dp, y + rowH / 2 + 6 * dp, text)
            // Interruttore: verde e pallino a destra se acceso, grigio e pallino a sinistra se spento.
            val sw = 48 * dp
            val sh = 26 * dp
            rect.set(left + pw - 20 * dp - sw, y + (rowH - sh) / 2, left + pw - 20 * dp, y + (rowH + sh) / 2)
            fill.color = if (on) GREEN else Color.argb(90, 255, 255, 255)
            canvas.drawRoundRect(rect, sh / 2, sh / 2, fill)
            fill.color = Color.WHITE
            val kx = if (on) rect.right - sh / 2 else rect.left + sh / 2
            canvas.drawCircle(kx, rect.centerY(), sh / 2 - 3 * dp, fill)
            y += rowH
        }
        text.textAlign = Paint.Align.CENTER
        text.typeface = bold
        text.textSize = 16 * dp
        text.color = Color.argb(200, 255, 255, 255)
        canvas.drawText("Tocca fuori per chiudere", w / 2f, y + 36 * dp, text)
        text.color = Color.WHITE
    }

    /** Accorcia un testo con "…" finché sta nella larghezza data. */
    private fun fit(s: String, maxW: Float): String {
        if (text.measureText(s) <= maxW) return s
        var t = s
        while (t.length > 1 && text.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }

    private fun haze(canvas: Canvas, top: Float, bottom: Float, w: Float) {
        val far = MapStyle.blend(style.land, MapStyle.VEIL_COLOR, veil)
        val c0 = Color.argb(255, Color.red(far), Color.green(far), Color.blue(far))
        val c1 = Color.argb(0, Color.red(far), Color.green(far), Color.blue(far))
        fill.shader = LinearGradient(0f, top, 0f, bottom, intArrayOf(c0, c0, c1), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, top, w, bottom, fill)
        fill.shader = null
        // Una velatura scura sotto il nome della via, perché resti leggibile sugli stili chiari.
        shade(canvas, 0f, insetTop + 70 * dp, w, true)
    }

    private fun shade(canvas: Canvas, top: Float, bottom: Float, w: Float, darkAtTop: Boolean) {
        val dark = Color.argb(200, 8, 10, 12)
        val clear = Color.argb(0, 8, 10, 12)
        fill.shader = LinearGradient(0f, top, 0f, bottom,
            if (darkAtTop) dark else clear, if (darkAtTop) clear else dark, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, top, w, bottom, fill)
        fill.shader = null
    }

    /** Direzione di marcia a parole brevi: N, NE, E, SE, S, SO, O, NO. */
    private fun cardinal(): String {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        var deg = Math.toDegrees(heading) % 360
        if (deg < 0) deg += 360
        return names[((deg + 22.5) / 45).toInt() % 8]
    }

    /** Vista inclinata: freccia bianca dentro un cerchio scuro con un filo bianco, come in GTA 6. */
    private fun drawCarTilted(canvas: Canvas, px: Float, py: Float) {
        fill.color = Color.argb(90, 0, 0, 0)
        canvas.drawCircle(px, py + 2 * dp, 21 * dp, fill)
        fill.color = Color.argb(240, 24, 24, 28)
        canvas.drawCircle(px, py, 19 * dp, fill)
        stroke.color = Color.argb(220, 255, 255, 255)
        stroke.strokeWidth = 1.6f * dp
        canvas.drawCircle(px, py, 19 * dp, stroke)
        canvas.save()
        canvas.scale(0.68f, 0.68f, px, py)
        drawCar(canvas, px, py + 1 * dp, outline = false)
        canvas.restore()
    }

    /**
     * Segni sul bordo della vista inclinata: pallino rosa della meta (sul bordo se è fuori schermo),
     * piccola N nera nella direzione del nord, e distanza che manca in alto a sinistra.
     */
    /** Vista inclinata: "N" in un cerchio nero sul bordo dello spazio libero, dalla parte del nord. */
    private fun drawNorthMark(canvas: Canvas, car: PointF) {
        if (freeArea.isEmpty) return
        val nAngle = northDir?.let { Math.atan2(it.x.toDouble(), -it.y.toDouble()) } ?: -heading
        val n = edgePoint(freeArea, car, nAngle)
        fill.color = Color.argb(235, 10, 10, 12)
        canvas.drawCircle(n.x, n.y, 12 * dp, fill)
        stroke.color = Color.argb(200, 255, 255, 255)
        stroke.strokeWidth = 1.4f * dp
        canvas.drawCircle(n.x, n.y, 12 * dp, stroke)
        text.textSize = 13 * dp
        canvas.drawText("N", n.x, n.y + 4.6f * dp, text)
    }

    /** Punto sul bordo di [box] lungo la direzione [angle] (radianti, 0 = su, senso orario) partendo da [from]. */
    private fun edgePoint(box: RectF, from: PointF, angle: Double): PointF {
        val dx = Math.sin(angle)
        val dy = -Math.cos(angle)
        var t = Double.MAX_VALUE
        if (dx > 1e-6) t = minOf(t, (box.right - from.x) / dx)
        if (dx < -1e-6) t = minOf(t, (box.left - from.x) / dx)
        if (dy > 1e-6) t = minOf(t, (box.bottom - from.y) / dy)
        if (dy < -1e-6) t = minOf(t, (box.top - from.y) / dy)
        if (t == Double.MAX_VALUE || t < 0) t = 0.0
        return PointF((from.x + dx * t).toFloat(), (from.y + dy * t).toFloat())
    }

    private fun drawCar(canvas: Canvas, px: Float, py: Float, outline: Boolean = true) {
        val u = dp * 1.3f
        arrow.reset()
        arrow.moveTo(px, py - 14 * u)
        arrow.lineTo(px + 10 * u, py + 11 * u)
        arrow.lineTo(px, py + 5 * u)
        arrow.lineTo(px - 10 * u, py + 11 * u)
        arrow.close()
        fill.color = Color.WHITE
        canvas.drawPath(arrow, fill)
        if (!outline) return
        stroke.color = Color.parseColor("#111111")
        stroke.strokeWidth = 2.5f * dp
        canvas.drawPath(arrow, stroke)
    }

    private fun pill(canvas: Canvas, px: Float, py: Float, msg: String, sizeDp: Float, maxW: Float = width - 32 * dp) {
        text.textSize = sizeDp * dp
        val shown = fit(msg, maxW - 36 * dp)
        val tw = text.measureText(shown)
        val ph = sizeDp * dp * 2.1f
        rect.set(px - tw / 2 - 18 * dp, py - ph / 2, px + tw / 2 + 18 * dp, py + ph / 2)
        fill.color = CARD
        canvas.drawRoundRect(rect, ph / 2, ph / 2, fill)
        canvas.drawText(shown, px, py + sizeDp * dp * 0.36f, text)
    }

    /** Righe piccole sotto lo stato, per esempio il motivo di un errore. */
    private fun drawDetail(canvas: Canvas, w: Float, top: Float) {
        text.textSize = 13 * dp
        text.typeface = Typeface.DEFAULT
        var yy = top
        for (line in statusDetail.split("; ").take(4)) {
            val shown = if (line.length > 48) line.take(47) + "…" else line
            val tw = text.measureText(shown)
            rect.set(w / 2f - tw / 2 - 10 * dp, yy - 16 * dp, w / 2f + tw / 2 + 10 * dp, yy + 6 * dp)
            fill.color = Color.argb(200, 8, 10, 12)
            canvas.drawRoundRect(rect, 8 * dp, 8 * dp, fill)
            canvas.drawText(shown, w / 2f, yy, text)
            yy += 26 * dp
        }
        text.typeface = bold
    }

    private fun lineBarThin(canvas: Canvas, x0: Float, x1: Float, y: Float, f: Float, color: Int) {
        stroke.strokeWidth = 4 * dp
        stroke.color = Color.argb(40, 255, 255, 255)
        canvas.drawLine(x0, y, x1, y, stroke)
        if (f > 0f) {
            stroke.color = color
            canvas.drawLine(x0, y, x0 + (x1 - x0) * f.coerceIn(0f, 1f), y, stroke)
        }
    }

    companion object {
        /** Fondo dei riquadri: opaco, così sotto non si intravedono altre scritte. */
        private val CARD = Color.rgb(12, 14, 18)
        val BACKGROUND = Color.parseColor("#0b0d10")
        const val ATTRIBUTION = "© OpenFreeMap  © OpenMapTiles  © OpenStreetMap contributors"
        private val SOFT = Color.parseColor("#dfe3e8")
        private val SOFT_WHITE = Color.parseColor("#eef0f3")
        private val SOFT_GREY = Color.parseColor("#cfd4da")
        private val GREEN = Color.parseColor("#5cbf4a")
        private val LIGHTS = listOf(Color.rgb(255, 77, 66), Color.rgb(224, 160, 0), Color.rgb(61, 220, 106))
        private val GREEN_TEXT = Color.parseColor("#7fdc6c")
        private val BLUE = Color.parseColor("#46a3e0")
        private val BLUE_TEXT = Color.parseColor("#6fc0f5")
    }
}
