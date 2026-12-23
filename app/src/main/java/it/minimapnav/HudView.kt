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
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
    /** Velocità in m/s. */
    var speed = 0f
    /** Avanzamento lungo il percorso da 0 a 1, null se non c'è un percorso. */
    var progress: Float? = null
    var streetName = ""
    var status = ""
    /** Dettaglio tecnico sotto lo stato (per esempio il motivo di un errore), in piccolo. */
    var statusDetail = ""
    /** Un avviso piccolo sotto l'indicazione, che resta com'è: per esempio che manca internet. */
    var note = ""
    /** Una destinazione aspetta il GPS per partire: si può annullare. */
    var waiting = false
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
        bannerUntil = SystemClock.elapsedRealtime() + millis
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
            PointF(cx, cy + r * 140f / 360f)
        } else {
            PointF(w / 2f, insetTop + (h - insetTop - insetBottom) * 0.66f)
        }

    /** Bandierina d'arrivo sullo schermo: solo quando la fine del percorso si vede davvero. */
    var arrival: PointF? = null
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
    enum class Button { MENU, SEARCH, CLOSED, END, REOPEN, TOLLS, STYLE, DETAIL, VIEW, LABELS, BARS, OPTIONS, VOICE, DEMO, LICENSES, PAUSE, FASTER }
    /** true durante un viaggio vero: c'è il tasto "strada chiusa", e nel menu come finirlo. */
    var traveling = false
    /** Quante strade chiuse si possono annullare. */
    var closedRoads = 0
    /** Appena segnalata una strada chiusa, il tasto per ripensarci sta lì accanto. */
    var offerUndo = false
    /** Vista tonda: il tasto "strada chiusa" comparso da solo dopo un'uscita dal percorso, vedi [ClosedOffer.side]. */
    var closedSide = 0
    /** Dove era il tasto: "Annulla" compare lì, dove c'è già il dito. */
    private var undoSide = -1
    private var sideButton: Pair<Button, RectF>? = null
    /** I percorsi possono passare da strade a pedaggio. */
    var tolls = true
    private val buttons = LinkedHashMap<Button, RectF>()
    /** true durante la simulazione senza destinazione, anche mentre si prepara. */
    var demoRunning = false
    /** true durante una simulazione qualsiasi: lo si deve sempre vedere, perché non si creda un viaggio vero. */
    var simulating = false
    /** La simulazione è partita e si può mettere in pausa. */
    var canPause = false
    var paused = false
    /** Quante volte più in fretta del vero va la simulazione: 1, 2 o 4. 0 se non si può cambiare. */
    var times = 0
    /** La voce è accesa ma tace, perché la simulazione va veloce. */
    var silenced = false
    /** Nome del livello di dettaglio attuale, scritto sul tasto. */
    var detailLabel = MapStyle.Detail.MED.label

    /** Opzioni accese, per le spunte del pannello. */
    var options: Set<MapStyle.Option> = MapStyle.Option.DEFAULT
    /** true se sulla mappa c'è un percorso da seguire. */
    var hasRoute = false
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
        sideButton?.let { (b, r) -> if (x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad) return b }
        return buttons.entries.firstOrNull { (_, r) ->
            x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad
        }?.key
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        buttons.clear()
        sideButton = null
        if (round) drawRound(canvas, w, h) else drawRect(canvas, w, h)

        val car = carPoint(w, h)
        arrival?.let { drawFlag(canvas, it.x, it.y) }
        if (hasPosition) {
            drawCar(canvas, car.x, car.y)
        }

        if (status.isNotEmpty() && statusDetail.isNotEmpty()) {
            val (_, cy, r) = circle(w, h)
            // Con il tasto per annullare, le due scritte stanno vicine in cima al cerchio.
            drawDetail(canvas, w, if (!round) insetTop + 100 * dp else if (waiting) cy - r + 84 * dp else cy + 40 * dp)
        }
        if (SystemClock.elapsedRealtime() < bannerUntil) pill(canvas, w / 2f, h * 0.42f, banner, 18f)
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
    /** I riquadri disegnati sopra la mappa nell'ultimo fotogramma, in pixel dello schermo. */
    private val labelAreas = ArrayList<RectF>()

    /**
     * Dove la mappa non deve mettere nomi e icone, perché finirebbero sotto le scritte o tagliati dal bordo: posizioni rispetto
     * all'auto, in dp, per le icone invisibili di [MapStyle.HUD_SOURCE].
     */
    fun keepClear(w: Float, h: Float): List<Pair<Float, Float>> {
        val car = carPoint(w, h)
        fun x(v: Float) = (v - car.x) / dp
        fun y(v: Float) = (v - car.y) / dp
        val (cx, cy, r) = border(w, h) ?: return MapStyle.sideOffsets(x(0f), x(w), y(0f), y(h)) +
            labelAreas.flatMap { MapStyle.coarseOffsets(x(it.left), y(it.top), x(it.right), y(it.bottom)) }
        return MapStyle.borderOffsets(x(cx), y(cy), r / dp) +
            labelAreas.flatMap { MapStyle.hudOffsets(x(it.left), y(it.top), x(it.right), y(it.bottom)) }
    }

    /** Il bordo della vista tonda rispetto all'auto, in dp: centro e raggio. null a tutto schermo. */
    fun borderFromCar(w: Float, h: Float): FloatArray? {
        val car = carPoint(w, h)
        return border(w, h)?.let { (cx, cy, r) -> floatArrayOf((cx - car.x) / dp, (cy - car.y) / dp, r / dp) }
    }

    /** Quanto dista dall'auto l'angolo più lontano dello schermo, in dp. */
    fun reachDp(w: Float, h: Float): Double {
        val car = carPoint(w, h)
        return hypot(max(car.x, w - car.x).toDouble(), max(car.y, h - car.y).toDouble()) / dp
    }

    /** I riquadri delle scritte rispetto all'auto, in dp: sinistra, alto, destra, basso. */
    fun areasFromCar(w: Float, h: Float): List<FloatArray> {
        val car = carPoint(w, h)
        return labelAreas.map { floatArrayOf((it.left - car.x) / dp, (it.top - car.y) / dp, (it.right - car.x) / dp, (it.bottom - car.y) / dp) }
    }

    /** Vista tonda con le barre colorate sul bordo (velocità e viaggio), o con i tre numeri in linea. */
    var sideBars = false
    private val dialEdge = RectF(15f, 15f, 705f, 705f)
    private val dialRim = RectF(2f, 2f, 718f, 718f)
    private val medium = Typeface.create(Typeface.DEFAULT, 500, false)

    /** Colore dietro numeri e scritte. Sulle mappe chiare o con strade bianche il velo è più scuro, altrimenti il bianco non si legge. */
    private fun labelBack(): Int = when {
        solidLabels -> CARD
        style.darkLabels -> Color.argb(189, 9, 11, 15)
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
        val under = if (status.isEmpty() && m != null) dialManeuver(canvas, m) else 80f
        if (note.isNotEmpty()) dialNote(canvas, under + 8f)
        if (closedSide != 0) dialClosed(canvas) else if (offerUndo) dialUndo(canvas)
        canvas.restore()

        // Senza indicazione in alto ci va l'avviso, se c'è, oppure il nome della via.
        if (status.isNotEmpty() || m == null) {
            val t = topText()
            if (t.isNotEmpty()) pill(canvas, cx, cy - radius + 42 * dp, t, 18f, w - 180 * dp)
        }

        // Sotto le scritte, quante che siano.
        if (waiting) max(cy - radius + 102 * dp, cy - radius + (under + 62f) * radius / 360f).let { undoButton(canvas, RectF(cx - 56 * dp, it, cx + 56 * dp, it + 48 * dp), Button.END) }

        // Sotto il cerchio due tasti: dove andare, o la strada chiusa durante il viaggio, e il menu.
        val by = min(cy + radius + 48 * dp, h - insetBottom - 70 * dp)
        val row = ArrayList<Button>()
        if (canPause) row.add(Button.PAUSE)
        if (canPause && times > 0) row.add(Button.FASTER)
        if (traveling) row.add(Button.CLOSED) else if (!simulating) row.add(Button.SEARCH)
        row.add(Button.MENU)
        for ((i, b) in row.withIndex()) {
            val x = w / 2f + (i - (row.size - 1) / 2f) * 84 * dp
            val r = RectF(x - 30 * dp, by - 30 * dp, x + 30 * dp, by + 30 * dp)
            when (b) {
                Button.PAUSE -> pauseButton(canvas, r, BUTTON)
                Button.FASTER -> fasterButton(canvas, r, BUTTON)
                Button.CLOSED -> closedButton(canvas, r, BUTTON)
                Button.SEARCH -> {
                    buttons[Button.SEARCH] = r
                    fill.color = BUTTON
                    canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2, fill)
                    lens(canvas, r.centerX(), r.centerY(), 20 * dp)
                }
                else -> menuButton(canvas, r)
            }
        }
        // Fuori dal cerchio: sul monitor vero questa scritta non c'è.
        if (simulating) simulatedPill(canvas, w / 2f, cy - radius - 26 * dp)
    }

    /** In basso in linea velocità, ora di arrivo e strada che manca, e sotto la riga verde del viaggio. */
    private fun dialInLine(canvas: Canvas) {
        if (hasPosition) dialNumber(canvas, 360 - Geo.DIAL_NUMBER_X, Geo.DIAL_NUMBER_Y, "${(speed * 3.6f).roundToInt()}", "km/h")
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
        if (hasPosition) dialNumber(canvas, 360 - Geo.BARS_NUMBER_X, Geo.BARS_NUMBER_Y, "${(speed * 3.6f).roundToInt()}", "km/h", bold, GREEN_TEXT, small = BARS_UNIT, drop = BARS_DROP)
        val rm = remainingM ?: return
        val rs = remainingS ?: return
        val (value, unit) = splitUnit(Guidance.distanceLabel(rm))
        dialNumber(canvas, 360 + Geo.BARS_NUMBER_X, Geo.BARS_NUMBER_Y, value, unit, bold, BLUE_TEXT, flag = true, small = BARS_UNIT, drop = BARS_DROP)
        dialNumber(canvas, 360f, Geo.BARS_ARRIVAL_Y, clockAfter(rs), minutesLeft(rs), medium, SOFT, small = BARS_MINUTES, drop = BARS_DROP)
    }

    /** Barra sul bordo, da 56,5 gradi sotto il centro a 5,5 sopra, a sinistra o a destra. */
    private fun dialBar(canvas: Canvas, left: Boolean, f: Float, color: Int) {
        val start = if (left) 123.5f else 56.5f
        val sweep = if (left) 62f else -62f
        // Bordo nero pieno di circa 9 per lato, fino al bordo del cerchio: stacca la barra dalla mappa, anche di giorno e nella parte vuota.
        stroke.color = CARD
        stroke.strokeWidth = 30f
        canvas.drawArc(dialEdge, start, sweep, false, stroke)
        // Il nero esce di poco dal cerchio: finendo proprio sul bordo lascerebbe un filo di mappa tra la barra e il nero di fuori.
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = 8f
        canvas.drawArc(dialRim, start, sweep, false, stroke)
        stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = Color.argb(51, 255, 255, 255)
        stroke.strokeWidth = 11f
        canvas.drawArc(dialEdge, start, sweep, false, stroke)
        stroke.color = color
        canvas.drawArc(dialEdge, start, sweep * f.coerceIn(0.012f, 1f), false, stroke)
        // Anche sotto la barra niente nomi, icone e frecce tagliati a metà: tanti quadretti in fila lungo l'arco.
        for (i in 0..BAR_AREAS) {
            val angle = Math.toRadians((start + sweep * i / BAR_AREAS).toDouble())
            val x = 360 + 345 * cos(angle).toFloat()
            val y = 360 + 345 * sin(angle).toFloat()
            dialArea(x - 15, y - 15, x + 15, y + 15)
        }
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
        dialArea(Geo.DIAL_TRIP_LEFT, y - 12, Geo.DIAL_TRIP_RIGHT, y + 12)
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
        dialArea(x, y, x + w, y + h)
    }

    /** Segna che in questo riquadro del cerchio (720 punti) c'è una scritta: la mappa ci lascia libero. */
    private fun dialArea(left: Float, top: Float, right: Float, bottom: Float) {
        val (cx, cy, radius) = circle(width.toFloat(), height.toFloat())
        val k = radius / 360f
        labelAreas.add(RectF(cx - radius + left * k, cy - radius + top * k, cx - radius + right * k, cy - radius + bottom * k))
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

    /** "12,4 km" -> "12,4" e "km". "Ora" e "2ª uscita" non hanno unità: si scrivono tutte della stessa grandezza. */
    private fun splitUnit(s: String): Pair<String, String> =
        if (s.endsWith(" m") || s.endsWith(" km")) s.substringBefore(' ') to s.substringAfter(' ') else s to ""

    /**
     * Un numero in basso, centrato in [x], con la seconda riga sotto (unità o minuti). Attorno alle cifre c'è lo stesso
     * spazio su tutti i lati: conta la loro altezza vera, 0,711 del carattere. Un numero lungo come "1.204" ha le cifre
     * un po' più piccole, centrate in altezza rispetto alle altre. [small] è la grandezza della seconda riga, [drop] quanto sta sotto.
     */
    private fun dialNumber(canvas: Canvas, x: Float, y: Float, value: String, below: String, face: Typeface = bold, color: Int = SOFT_GREY, flag: Boolean = false,
                           small: Float = 24f, drop: Float = 28f) {
        val size = 42f
        val side = 11f
        val digits = if (value.length > 4 && ':' !in value) size * 0.84f else size
        val flagW = if (flag) small else 0f
        val w = max(widthOf(value, digits, bold), widthOf(below, small, face) + flagW)
        val top = y - size * 0.711f - side - 2
        dialBox(canvas, x - w / 2 - side, top, w + 2 * side, size * 0.711f + drop + 2 * side + 4, 14f)
        dialText(canvas, value, x, y - (size - digits) * 0.355f, digits, bold)
        dialText(canvas, below, x + flagW / 2, y + drop, small, face, color)
        if (flag) checkers(canvas, x + flagW / 2 - widthOf(below, small, face) / 2 - flagW, y + drop, small * 0.8f)
    }

    /** Prossima indicazione: freccia e distanza, sotto la via in cui si entra, e la svolta dopo se è vicina. Ritorna il bordo basso. */
    private fun dialManeuver(canvas: Canvas, m: Maneuver): Float {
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
        maneuverIcon(canvas, m, x + side / 2, cy, side * 0.74f, MapStyle.inkOn(style.route))
        x += side + size * 0.26f
        text.textAlign = Paint.Align.LEFT
        dialText(canvas, value, x, cy + size * 0.36f, size, bold)
        if (unit.isNotEmpty()) dialText(canvas, unit, x + valueW + size * 0.12f, cy + size * 0.36f, unitSize, bold)
        text.textAlign = Paint.Align.CENTER

        val street = when {
            m.turn == Turn.ARRIVE -> if (Guidance.arrived(m)) "" else "Arrivo a destinazione"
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
            dialBox(canvas, 360 - lw / 2 - 12, 86f, lw + 24, 39.5f, 19.75f)
            dialText(canvas, line, 360f, 115.5f, s, medium, SOFT_WHITE)
        }
        val then = maneuverThen
        dialLight(canvas, (if (then == null) 129f else 176f) - thenUp)
        if (then == null) return 129f - thenUp + if (lightsToTurn == 0) 0f else 42f
        val gap = Guidance.distanceLabel(Guidance.gap(m, then))
        val poi = widthOf("Poi", 26f, medium)
        val tw = poi + 44 + widthOf(gap, 26f, medium)
        x = 360 - tw / 2
        dialBox(canvas, x - 14, 129f - thenUp, tw + 28, 42f, 21f)
        text.textAlign = Paint.Align.LEFT
        dialText(canvas, "Poi", x, 159f - thenUp, 26f, medium, SOFT)
        dialText(canvas, gap, x + poi + 44, 159f - thenUp, 26f, medium)
        text.textAlign = Paint.Align.CENTER
        maneuverIcon(canvas, then, x + poi + 22, 150f - thenUp, 30f)
        return (if (lightsToTurn == 0) 171f else 218f) - thenUp
    }

    /** L'avviso piccolo [note], con il bordo alto a [top]. */
    private fun dialNote(canvas: Canvas, top: Float) {
        val lw = widthOf(note, 26f, medium)
        dialBox(canvas, 360 - lw / 2 - 14, top, lw + 28, 42f, 21f)
        text.textAlign = Paint.Align.CENTER
        dialText(canvas, note, 360f, top + 30, 26f, medium, SOFT_WHITE)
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

    /** Semaforo alto [h] centrato in (cx, cy), uguale a quello sulla mappa: cassa scura, bordo chiaro e le tre luci. */
    private fun lightIcon(canvas: Canvas, cx: Float, cy: Float, h: Float) {
        val u = h / 26f
        fill.color = SOFT_WHITE
        canvas.drawRoundRect(cx - 6 * u, cy - 13 * u, cx + 6 * u, cy + 13 * u, 4 * u, 4 * u, fill)
        fill.color = LIGHT_CASE
        canvas.drawRoundRect(cx - 4.8f * u, cy - 11.8f * u, cx + 4.8f * u, cy + 11.8f * u, 3 * u, 3 * u, fill)
        for ((i, c) in LIGHTS.withIndex()) {
            fill.color = c
            canvas.drawCircle(cx, cy + (i - 1) * 7 * u, 2.8f * u, fill)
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
        labelAreas.clear()
        shade(canvas, 0f, insetTop + 96 * dp, w, true)
        shade(canvas, bottom - 170 * dp, h, w, false)
        // Il pannello delle opzioni è quasi alto come lo schermo: riquadro e barra spunterebbero a metà.
        if (panelOpen) return

        // In alto: riquadro della prossima indicazione (o un avviso, se c'è un problema).
        val cardTop = insetTop + 10 * dp
        labelAreas.add(RectF(0f, 0f, w, cardTop))
        var cardBottom = insetTop + 10 * dp
        val m = maneuver
        if (status.isEmpty() && m != null) {
            cardBottom = drawManeuverCard(canvas, w, cardTop, m)
        } else if (status.isNotEmpty()) {
            pill(canvas, w / 2f, insetTop + 40 * dp, status, 19f, w - 32 * dp)
            cardBottom = insetTop + 62 * dp
        }

        if (note.isNotEmpty()) {
            pill(canvas, w / 2f, cardBottom + 22 * dp, note, 15f)
            cardBottom = rect.bottom
            labelAreas.add(RectF(rect))
        }
        if (waiting) {
            val top = if (status.isNotEmpty() && statusDetail.isNotEmpty()) insetTop + 118 * dp else cardBottom + 8 * dp
            undoButton(canvas, RectF(w / 2f - 56 * dp, top, w / 2f + 56 * dp, top + 48 * dp), Button.END)
            cardBottom = top + 48 * dp
        }

        // In basso: la barra del viaggio, e sopra il nome della via in cui sono.
        val barBottom = bottom - 30 * dp
        val barTop = barBottom - 72 * dp
        drawTripBar(canvas, w, barTop, barBottom)
        labelAreas.add(RectF(0f, barTop, w, h))
        if (streetName.isNotEmpty()) {
            pill(canvas, w / 2f, barTop - 26 * dp, streetName, 16f, w - 48 * dp)
            labelAreas.add(RectF(rect.left, rect.top, rect.right, rect.bottom))
        }
        if (traveling) {
            val cy = barTop - 82 * dp
            closedButton(canvas, RectF(w - 76 * dp, cy - 32 * dp, w - 12 * dp, cy + 32 * dp))
            labelAreas.add(RectF(w - 80 * dp, cy - 36 * dp, w, cy + 36 * dp))
            if (offerUndo) undoButton(canvas, RectF(w - 196 * dp, cy - 24 * dp, w - 84 * dp, cy + 24 * dp))
        }
        if (simulating) {
            val cy = barTop - 82 * dp
            if (canPause) {
                pauseButton(canvas, RectF(12 * dp, cy - 32 * dp, 76 * dp, cy + 32 * dp))
                if (times > 0) fasterButton(canvas, RectF(84 * dp, cy - 32 * dp, 148 * dp, cy + 32 * dp))
                labelAreas.add(RectF(0f, cy - 36 * dp, if (times > 0) 152 * dp else 80 * dp, cy + 36 * dp))
            }
            // Sopra il tasto, attaccata al bordo: di fianco coprirebbe la strada davanti a chi guarda.
            simulatedPill(canvas, null, cy - 54 * dp)
        }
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
            m.turn == Turn.ARRIVE -> if (Guidance.arrived(m)) "" else "Arrivo a destinazione"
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
        labelAreas.add(r)
        // Quadrato colorato con la freccia, nel colore del percorso: si lega alla linea sulla mappa.
        val sq = RectF(r.left + pad, r.top + pad, r.left + pad + side, main - pad)
        fill.color = style.route
        canvas.drawRoundRect(sq, 13.5f * dp, 13.5f * dp, fill)
        maneuverIcon(canvas, m, sq.centerX(), sq.centerY(), side * 0.74f, MapStyle.inkOn(style.route))

        val x = r.left + textLeft
        text.textAlign = Paint.Align.LEFT
        big()
        canvas.drawText(distance, x, r.top + (if (streetLine.isEmpty()) 52.5f else 38.5f) * dp, text)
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
            labelAreas.add(RectF(left, top, left + lightW, top + 34 * dp))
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
        labelAreas.add(RectF(left, top, left + pillW, bottom))
        val base = top + 23.4f * dp
        text.textAlign = Paint.Align.LEFT
        word()
        canvas.drawText("Poi", left + 16 * dp, base, text)
        metres()
        canvas.drawText(gap, left + pillW - 16 * dp - gapW, base, text)
        maneuverIcon(canvas, then, left + 16 * dp + wordW + 19 * dp, top + 17 * dp, 22 * dp)
        text.color = Color.WHITE
        text.typeface = bold
        text.textAlign = Paint.Align.CENTER
        return pillW
    }

    /** "2ª uscita · Via Roma", o solo l'uscita se la strada non ha un nome. */
    private fun exitAndStreet(m: Maneuver) = Guidance.exitLabel(m) + if (maneuverStreet.isEmpty()) "" else " · $maneuverStreet"

    /**
     * La freccia della manovra in un quadrato di lato [size] centrato in (cx, cy), di colore [ink]: bianca sulle etichette scure,
     * scura sui percorsi chiari.
     */
    private fun maneuverIcon(canvas: Canvas, m: Maneuver, cx: Float, cy: Float, size: Float, ink: Int = Color.WHITE) {
        if (m.turn == Turn.ARRIVE) {
            // Centrata sul suo ingombro (asta e bandiera) e senza ombra: qui non è appoggiata sulla strada.
            val u = size / FLAG_SIDE
            drawFlag(canvas, cx - 12.2f * u, cy + 18.7f * u, u / dp, shadow = false)
            return
        }
        val (faint, bold) = Arrows.of(m).partition { it.faint }
        fun trace(p: Arrows.Part) = p.points.forEachIndexed { i, (x, y) ->
            val px = cx + (x * size).toFloat()
            val py = cy + (y * size).toFloat()
            if (i == 0) arrow.moveTo(px, py) else arrow.lineTo(px, py)
        }
        if (faint.isNotEmpty()) {
            // In un tracciato solo: dove due linee chiare si incrociano il colore non si somma.
            arrow.reset()
            faint.forEach(::trace)
            stroke.color = Color.argb(115, Color.red(ink), Color.green(ink), Color.blue(ink))
            stroke.strokeWidth = (faint[0].width * size).toFloat()
            canvas.drawPath(arrow, stroke)
        }
        for (p in bold) {
            arrow.reset()
            trace(p)
            if (p.width > 0) {
                stroke.color = ink
                stroke.strokeWidth = (p.width * size).toFloat()
                canvas.drawPath(arrow, stroke)
            } else {
                arrow.close()
                fill.color = ink
                canvas.drawPath(arrow, fill)
            }
        }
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
        canvas.drawText(if (hasPosition) "${(speed * 3.6f).roundToInt()}" else "–", sx, cy + 6 * dp, text)
        text.textSize = 14 * dp
        text.color = Color.argb(200, 255, 255, 255)
        canvas.drawText("km/h", sx, cy + 26 * dp, text)
        text.color = Color.WHITE

        // Divisori sottili.
        stroke.color = Color.argb(45, 255, 255, 255)
        stroke.strokeWidth = 1 * dp
        canvas.drawLine(r.left + 100 * dp, r.top + 14 * dp, r.left + 100 * dp, r.bottom - 14 * dp, stroke)
        canvas.drawLine(r.right - 76 * dp, r.top + 14 * dp, r.right - 76 * dp, r.bottom - 14 * dp, stroke)

        // Centro: ora di arrivo grande, sotto minuti e km che mancano. Senza percorso: dove andare.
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
        } else if (!traveling && !simulating) {
            buttons[Button.SEARCH] = RectF(r.left + 108 * dp, r.top + 4 * dp, r.right - 84 * dp, r.bottom - 4 * dp)
            text.textSize = 19 * dp
            val label = "Dove andiamo?"
            val tw = text.measureText(label)
            canvas.drawText(label, mx + 14 * dp, cy + 7 * dp, text)
            lens(canvas, mx - tw / 2 - 5 * dp, cy, 18 * dp)
        }

        menuButton(canvas, RectF(r.right - 64 * dp, cy - 26 * dp, r.right - 12 * dp, cy + 26 * dp))
    }

    /** Una lente alta circa [s], centrata in (cx, cy). */
    private fun lens(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        stroke.color = Color.WHITE
        stroke.strokeWidth = s * 0.13f
        canvas.drawCircle(cx - s * 0.1f, cy - s * 0.1f, s * 0.34f, stroke)
        canvas.drawLine(cx + s * 0.16f, cy + s * 0.16f, cx + s * 0.44f, cy + s * 0.44f, stroke)
    }

    /** "Strada chiusa": il cartello di divieto di accesso, che si capisce senza leggere. */
    private fun closedButton(canvas: Canvas, r: RectF, back: Int = CARD) {
        buttons[Button.CLOSED] = r
        val cx = r.centerX()
        val cy = r.centerY()
        val k = r.width() / 2
        fill.color = back
        canvas.drawCircle(cx, cy, k, fill)
        fill.color = CLOSED_RED
        canvas.drawCircle(cx, cy, k * 0.76f, fill)
        fill.color = Color.WHITE
        canvas.drawRoundRect(cx - k * 0.5f, cy - k * 0.14f, cx + k * 0.5f, cy + k * 0.14f, k * 0.04f, k * 0.04f, fill)
    }

    /**
     * Vista tonda: "strada chiusa" accanto all'auto, dalla parte dove non si gira. Sta sotto la strada che si vede davanti e sopra i numeri, ed
     * è largo quanto un dito anche sul monitor da 4 pollici (quasi 2 cm).
     */
    private fun dialClosed(canvas: Canvas) {
        undoSide = closedSide
        val x = 360 + closedSide * SIDE_X
        val under = buttons[Button.CLOSED]
        closedButton(canvas, RectF(x - SIDE_R, SIDE_Y - SIDE_R, x + SIDE_R, SIDE_Y + SIDE_R))
        // Il disegno è lo stesso del tasto di sempre, che sul telefono sta anche sotto il cerchio: qui le misure sono quelle del cerchio.
        if (under == null) buttons.remove(Button.CLOSED) else buttons[Button.CLOSED] = under
        val half = widthOf(CLOSED_ASK, 24f, bold) / 2 + 10
        dialBox(canvas, x - half, SIDE_Y + SIDE_R + 4, 2 * half, 32f, 14f)
        dialText(canvas, CLOSED_ASK, x, SIDE_Y + SIDE_R + 28, 24f, bold)
        val wide = max(half, SIDE_R)
        sideTap(Button.CLOSED, x - wide, SIDE_Y - SIDE_R, x + wide, SIDE_Y + SIDE_R + 36)
    }

    private fun dialUndo(canvas: Canvas) {
        val x = 360 + undoSide * SIDE_X
        fill.color = CARD
        canvas.drawRoundRect(x - 80, SIDE_Y - 56, x + 80, SIDE_Y + 56, 56f, 56f, fill)
        dialText(canvas, "Annulla", x, SIDE_Y + 11, 32f, bold)
        sideTap(Button.REOPEN, x - 80, SIDE_Y - 56, x + 80, SIDE_Y + 56)
    }

    /** Un tasto dentro il cerchio (720 punti): dove si tocca, e dove la mappa non deve mettere nomi. */
    private fun sideTap(b: Button, left: Float, top: Float, right: Float, bottom: Float) {
        dialArea(left, top, right, bottom)
        sideButton = b to labelAreas.last()
    }

    /** Pausa e riprendi, durante una simulazione. */
    private fun pauseButton(canvas: Canvas, r: RectF, back: Int = CARD) {
        buttons[Button.PAUSE] = r
        val cx = r.centerX()
        val cy = r.centerY()
        val k = r.width() / 2
        fill.color = back
        canvas.drawCircle(cx, cy, k, fill)
        fill.color = Color.WHITE
        if (paused) {
            arrow.reset()
            arrow.moveTo(cx - k * 0.24f, cy - k * 0.42f)
            arrow.lineTo(cx + k * 0.46f, cy)
            arrow.lineTo(cx - k * 0.24f, cy + k * 0.42f)
            arrow.close()
            canvas.drawPath(arrow, fill)
        } else for (s in floatArrayOf(-0.24f, 0.24f)) {
            canvas.drawRoundRect(cx + (s - 0.1f) * k, cy - k * 0.38f, cx + (s + 0.1f) * k, cy + k * 0.38f, k * 0.05f, k * 0.05f, fill)
        }
    }

    /** Quanto va in fretta la simulazione: a ogni tocco 1x, 2x, 4x. Colorato quando non è il passo vero. */
    private fun fasterButton(canvas: Canvas, r: RectF, back: Int = CARD) {
        buttons[Button.FASTER] = r
        fill.color = back
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2, fill)
        text.textSize = 22 * dp
        text.color = if (times > 1) SIMULATED else Color.WHITE
        canvas.drawText("${times}x", r.centerX(), r.centerY() + 8 * dp, text)
        text.color = Color.WHITE
    }

    /** "Simulazione", centrata in [px] o, se è null, dal bordo sinistro. */
    private fun simulatedPill(canvas: Canvas, px: Float?, py: Float) {
        val label = if (paused) "Simulazione in pausa" else if (silenced) "Simulazione veloce, senza voce" else "Simulazione"
        text.textSize = 14 * dp
        val half = text.measureText(label) / 2 + 12 * dp
        val x = px ?: (12 * dp + half)
        fill.color = CARD
        canvas.drawRoundRect(x - half, py - 14 * dp, x + half, py + 14 * dp, 14 * dp, 14 * dp, fill)
        labelAreas.add(RectF(x - half, py - 14 * dp, x + half, py + 14 * dp))
        text.color = SIMULATED
        canvas.drawText(label, x, py + 5 * dp, text)
        text.color = Color.WHITE
    }

    private fun undoButton(canvas: Canvas, r: RectF, button: Button = Button.REOPEN) {
        buttons[button] = r
        fill.color = CARD
        canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, fill)
        labelAreas.add(r)
        text.textSize = 18 * dp
        canvas.drawText("Annulla", r.centerX(), r.centerY() + 6.5f * dp, text)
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
        val items = Button.values().filter {
            when (it) {
                Button.MENU, Button.CLOSED, Button.PAUSE, Button.FASTER -> false
                Button.LABELS, Button.BARS -> round
                Button.END -> traveling && !simulating || waiting
                Button.REOPEN -> traveling && closedRoads > 0
                Button.SEARCH -> !simulating
                Button.DEMO -> !traveling || simulating
                else -> true
            }
        }
        // Sugli schermi più bassi le righe si stringono, così ci stanno sempre tutte.
        val rowH = min(58 * dp, (h - insetTop - insetBottom - 110 * dp) / items.size)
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
                Button.VIEW -> if (round) "Passa alla vista intera" else "Passa alla mappa rotonda"
                Button.BARS -> "Barre colorate ai lati: " + if (sideBars) "sì" else "no"
                Button.LABELS -> "Sfondo delle scritte: " + if (solidLabels) "nero" else "trasparente"
                Button.OPTIONS -> "Opzioni mappa ›"
                Button.VOICE -> "Voce ›"
                Button.DEMO -> if (simulating) "■  Ferma la simulazione" else "▶  Simula un viaggio"
                Button.LICENSES -> "Licenze"
                Button.SEARCH -> if (traveling) "Cambia destinazione" else "Dove andiamo?"
                Button.END -> if (traveling) "■  Fine del viaggio" else "Annulla la destinazione"
                Button.REOPEN -> "Annulla l'ultima strada chiusa"
                Button.TOLLS -> "Strade a pedaggio: " + if (tolls) "sì" else "no"
                Button.MENU, Button.CLOSED, Button.PAUSE, Button.FASTER -> ""
            }
            text.textSize = 18 * dp
            text.color = when (b) {
                Button.DEMO -> SIMULATED
                Button.END -> Color.parseColor("#ff8a80")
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
        // Sugli schermi più bassi le righe si stringono, così ci stanno sempre tutte.
        // In fondo allo schermo resta il posto per i crediti della mappa.
        val free = h - insetTop - insetBottom - CREDITS * dp
        val rowH = min(52 * dp, (free - (16 + 64 + 60) * dp) / opts.size)
        val pw = min(w - 32 * dp, 420 * dp)
        val ph = 64 * dp + opts.size * rowH + 60 * dp
        val left = (w - pw) / 2f
        val top = (insetTop + (free - ph) / 2f).coerceAtLeast(insetTop + 8 * dp)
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
                detailLabel != MapStyle.Detail.MIN.label -> ""
                o == MapStyle.Option.BUILDINGS -> " (non in \"Minimo\")"
                o == MapStyle.Option.HEIGHTS -> " (non in \"Minimo\")"
                o == MapStyle.Option.GREEN -> " (non in \"Minimo\")"
                else -> ""
            }
            // La nota deve leggersi intera anche sugli schermi stretti: se serve la riga si scrive un po' più piccola.
            val room = pw - 110 * dp
            val wide = text.measureText(o.label + note)
            if (wide > room) text.textSize = maxOf(12.5f * dp, text.textSize * room / wide * 0.99f)
            canvas.drawText(fit(o.label + note, room), left + 20 * dp, y + rowH / 2 + 6 * dp, text)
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

    /** Accorcia un testo finché sta nella larghezza data: prima titoli e nomi propri delle vie, e solo se non basta con "…". */
    private fun fit(s: String, maxW: Float): String {
        val shorter = StreetNames.shorter(s)
        shorter.firstOrNull { text.measureText(it) <= maxW }?.let { return it }
        var t = shorter.last()
        while (t.length > 1 && text.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }

    private fun shade(canvas: Canvas, top: Float, bottom: Float, w: Float, darkAtTop: Boolean) {
        val dark = Color.argb(200, 8, 10, 12)
        val clear = Color.argb(0, 8, 10, 12)
        fill.shader = LinearGradient(0f, top, 0f, bottom,
            if (darkAtTop) dark else clear, if (darkAtTop) clear else dark, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, top, w, bottom, fill)
        fill.shader = null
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
        /** Con le barre, dalla prova scelta: unità più piccole e minuti più grandi. */
        private const val BARS_UNIT = 22f
        private const val BARS_MINUTES = 27f
        private const val BARS_DROP = 29.4f
        /** In quanti tratti si divide una barra per dire alla mappa dov'è. */
        private const val BAR_AREAS = 10
        /** Lato del quadrato che contiene la bandierina di [drawFlag] a grandezza 1. */
        private const val FLAG_SIDE = 41.6f
        /** Fondo dei riquadri: opaco, così sotto non si intravedono altre scritte. */
        private val CARD = Color.rgb(12, 14, 18)
        private val BUTTON = Color.rgb(38, 41, 48)
        /** Tasti dentro il cerchio, accanto all'auto: distanza dal centro, altezza e raggio su 720 punti. */
        private const val SIDE_X = 185f
        private const val SIDE_Y = 434f
        private const val SIDE_R = 66f
        private const val CLOSED_ASK = "Strada chiusa?"
        /** Tutto quello che riguarda le simulazioni ha questo colore. */
        val SIMULATED = Color.parseColor("#d9a6ff")
        private val CLOSED_RED = Color.rgb(214, 40, 40)
        val BACKGROUND = Color.parseColor("#0b0d10")
        /** Altezza, dal basso, delle due righe con versione e crediti e di un po' d'aria. */
        private const val CREDITS = 38f
        const val ATTRIBUTION = "© OpenFreeMap  © OpenMapTiles  © OpenStreetMap contributors"
        private val SOFT = Color.parseColor("#dfe3e8")
        private val SOFT_WHITE = Color.parseColor("#eef0f3")
        private val SOFT_GREY = Color.parseColor("#cfd4da")
        private val GREEN = Color.parseColor("#5cbf4a")
        private val LIGHTS = listOf(Color.rgb(255, 77, 66), Color.rgb(255, 194, 51), Color.rgb(61, 220, 106))
        private val LIGHT_CASE = Color.rgb(21, 24, 28)
        private val GREEN_TEXT = Color.parseColor("#7fdc6c")
        private val BLUE = Color.parseColor("#46a3e0")
        private val BLUE_TEXT = Color.parseColor("#6fc0f5")
    }
}
