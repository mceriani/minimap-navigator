package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** Quello che il menu deve sapere per disegnarsi: se cambia mentre è aperto, si ridisegna. */
data class MenuState(
    /** C'è un viaggio, vero o simulato. */
    val traveling: Boolean = false,
    val simulating: Boolean = false,
    /** Una destinazione è scelta e aspetta il GPS. */
    val waiting: Boolean = false,
    val tolls: Boolean = true,
    /** La voce, a parole: "Accesa, Voce 1". */
    val voice: String = "",
    val look: MapLook = MapLook(),
    /** Il traffico, null se manca la chiave di Google. [trafficTrouble] = perché adesso non arriva. */
    val traffic: Boolean? = null,
    val trafficTrouble: String = "",
    val phoneMap: PhoneMapState = PhoneMapState(),
    val display: DisplayState = DisplayState(),
)

/** Quello che si può fare dal menu. */
interface MenuCommands {
    fun search()
    fun endTrip()
    /** Rinuncia alla destinazione che aspetta il GPS. Un viaggio già in corso va avanti. */
    fun dropWaiting()
    fun simulate()
    fun stopSimulation()
    fun setTolls(on: Boolean)
    fun setTraffic(on: Boolean)
    fun openVoice()
    fun showLicenses()
    /** Scarica la mappa sul telefono, o guarda se ce n'è una più nuova. */
    fun downloadMap()
    fun stopDownload()
    fun removeMap()
    /** L'aspetto scelto in "Aspetto della mappa". */
    fun setLook(look: MapLook)
    /** Cerca il display e lo abbina, chiedendo prima il permesso se manca. */
    fun connectDisplay()
    fun forgetDisplay()
    /** Gira quello che si vede sul display, di tanti quarti di giro in senso orario. */
    fun turnDisplay(quarters: Int)
    /** La luce del display, in passi di [DisplayLight]. Chiamata anche mentre il dito trascina. */
    fun lightDisplay(correction: Int)
}

/**
 * Il menu: una scheda in basso, sopra la mappa. In alto i comandi che servono adesso, sotto le impostazioni, divise in pagine.
 * Le scelte sull'aspetto stanno tutte in [LookPages], perché sono provvisorie.
 */
@SuppressLint("ViewConstructor")
class MenuPanel(context: Context, private val state: () -> MenuState, private val run: MenuCommands) : FrameLayout(context) {
    enum class Page(val title: String, val up: Page?) {
        MAIN("Menu", null),
        TRIP("Opzioni di viaggio", MAIN),
        LOOK("Aspetto della mappa", MAIN),
        MAP("Cosa si vede sulla mappa", LOOK),
        PHONE("Mappa sul telefono", TRIP),
        DISPLAY("Display", MAIN),
    }

    private val ui = MenuParts(context)
    private val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.px(54) }
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply {
        addView(rows)
        // La barra di scorrimento sta nel bordo della scheda, non sopra i tasti.
        scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        setPadding(0, 0, ui.px(8), 0)
    }
    private var page = Page.MAIN
    private var shown: MenuState? = null

    val isOpen get() = visibility == VISIBLE

    init {
        visibility = GONE
        // Un tocco fuori dalla scheda la chiude, e non arriva alla mappa sotto.
        setOnClickListener { close() }
        contentDescription = "Chiudi il menu"
        clipToPadding = false
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.card(SHEET, 24)
            isClickable = true
            clipToPadding = false
            setPadding(ui.px(14), ui.px(8), ui.px(14), ui.px(10))
        }
        sheet.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))
        // Se lo schermo è basso la scheda si ferma sotto la barra di stato e le righe scorrono.
        sheet.addView(scroll, LinearLayout.LayoutParams(MATCH, WRAP).apply { marginEnd = -ui.px(8) })
        addView(sheet, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        room(0, 0)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        room(i.top, i.bottom)
        return insets
    }

    /** Sotto la scheda restano visibili i crediti della mappa. */
    private fun room(top: Int, bottom: Int) = setPadding(ui.px(12), top + ui.px(8), ui.px(12), bottom + ui.px(30))

    fun open(first: Page = Page.MAIN) {
        visibility = VISIBLE
        show(first)
    }

    fun close() { visibility = GONE; dragging = false }

    /** Il tasto indietro: torna alla pagina di prima, o chiude il menu. */
    fun back() {
        val up = page.up
        if (up != null) return show(up)
        close()
        Log.i("MinimapNav", "menu chiuso con il tasto indietro")
    }

    /** Da chiamare spesso: ridisegna solo se qualcosa è cambiato, per esempio perché il viaggio è finito. */
    fun refresh() {
        // Rifare la pagina sotto il dito toglierebbe il cursore che si sta trascinando.
        if (isOpen && !dragging && shown != state()) fill()
    }

    private fun show(p: Page) {
        page = p
        // Mentre si sceglie l'aspetto la mappa sopra la scheda deve vedersi con i suoi colori.
        setBackgroundColor(if (p == Page.LOOK) Color.TRANSPARENT else DIM)
        head.removeAllViews()
        val up = p.up
        if (up != null) head.addView(ui.sign(MenuIcon.BACK, "Indietro") { show(up) }, LinearLayout.LayoutParams(ui.px(48), ui.px(48)))
        head.addView(ui.text(p.title, 20f, Color.WHITE, 700).apply {
            setPadding(ui.px(if (up != null) 4 else 8), ui.px(8), 0, ui.px(8))
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(ui.sign(MenuIcon.CLOSE, "Chiudi") { close() }, LinearLayout.LayoutParams(ui.px(48), ui.px(48)))
        fill()
        scroll.scrollTo(0, 0)
    }

    private fun fill() {
        val s = state()
        shown = s
        rows.removeAllViews()
        when (page) {
            Page.MAIN -> main(s)
            Page.TRIP -> trip(s)
            Page.LOOK -> LookPages.look(ui, rows, s.look, run::setLook) { show(Page.MAP) }
            Page.MAP -> LookPages.map(ui, rows, s.look, run::setLook)
            Page.PHONE -> phoneMap(s.phoneMap)
            Page.DISPLAY -> display(s.display)
        }
    }

    private fun main(s: MenuState) {
        val search = ui.tile(MenuIcon.SEARCH, if (s.traveling || s.waiting) "Cambia destinazione" else "Dove andiamo?", Color.WHITE) { close(); run.search() }
        if (s.waiting) rows.addView(ui.wide(MenuIcon.CLOSE, if (s.traveling) "Annulla il cambio" else "Annulla la destinazione", RED) { close(); run.dropWaiting() })
        when {
            s.simulating -> rows.addView(ui.wide(MenuIcon.STOP, "Ferma la simulazione", HudView.SIMULATED) { close(); run.stopSimulation() })
            s.traveling -> pair(search, ui.tile(MenuIcon.STOP, "Fine del viaggio", RED) { close(); run.endTrip() })
            else -> pair(search, ui.tile(MenuIcon.PLAY, "Simula un viaggio", HudView.SIMULATED) { close(); run.simulate() })
        }
        rows.addView(ui.row(MenuIcon.ROUTE, "Opzioni di viaggio", if (s.tolls) "Con le strade a pedaggio" else "Senza strade a pedaggio") { show(Page.TRIP) })
        rows.addView(ui.line())
        rows.addView(ui.row(MenuIcon.MAP, "Aspetto della mappa", s.look.words) { show(Page.LOOK) })
        rows.addView(ui.line())
        // La voce si apre sopra: tornando indietro si ritrova il menu.
        rows.addView(ui.row(MenuIcon.VOICE, "Voce", s.voice) { run.openVoice() })
        rows.addView(ui.line())
        rows.addView(ui.row(MenuIcon.DISPLAY, "Display", s.display.short) { show(Page.DISPLAY) })
        rows.addView(ui.line())
        rows.addView(ui.row(MenuIcon.INFO, "Versione e licenze", "Crediti della mappa e dei programmi") { run.showLicenses() })
    }

    /** Qui andranno anche autostrade, traghetti e "a piedi", quando il percorso saprà tenerne conto. */
    private fun trip(s: MenuState) {
        rows.addView(ui.switch("Strade a pedaggio", s.tolls, if (s.tolls) "Si possono usare" else "Da evitare") { run.setTolls(!s.tolls); refresh() })
        val on = s.traffic == true
        rows.addView(ui.switch("Traffico", on, when {
            s.traffic == null -> "Serve la tua chiave di Google: si mette in Voce"
            on && s.trafficTrouble.isNotEmpty() -> s.trafficTrouble
            on -> "L'ora di arrivo conta le code"
            else -> "L'ora di arrivo non conta le code"
        }) { if (s.traffic == null) run.openVoice() else run.setTraffic(!on); refresh() })
        rows.addView(ui.row(null, "Mappa sul telefono", s.phoneMap.short) { show(Page.PHONE) })
    }

    private fun phoneMap(m: PhoneMapState) {
        for (t in m.long) rows.addView(ui.text(t, 16f, Color.WHITE).apply { setPadding(ui.px(8), ui.px(4), ui.px(8), ui.px(10)) })
        if (m.trouble.isNotEmpty()) rows.addView(ui.text(m.trouble, 16f, RED).apply { setPadding(ui.px(8), ui.px(4), ui.px(8), ui.px(10)) })
        when {
            m.working || m.waiting -> rows.addView(ui.wide(MenuIcon.STOP, "Ferma", RED) { run.stopDownload(); refresh() })
            m.whole -> rows.addView(ui.wide(MenuIcon.MAP, "Controlla se è cambiata", Color.WHITE) { run.downloadMap(); refresh() })
            else -> rows.addView(ui.wide(MenuIcon.MAP, if (m.present) "Continua a scaricare" else "Scarica la mappa", Color.WHITE) { run.downloadMap(); refresh() })
        }
        if (m.present && !m.working && !m.waiting) rows.addView(ui.wide(MenuIcon.CLOSE, "Togli la mappa dal telefono", RED) { run.removeMap() })
    }

    private var dragging = false

    private fun display(d: DisplayState) {
        for (t in d.long) rows.addView(ui.text(t, 16f, Color.WHITE).apply { setPadding(ui.px(8), ui.px(4), ui.px(8), ui.px(10)) })
        if (d.canConnect) rows.addView(ui.wide(MenuIcon.DISPLAY, d.connect, Color.WHITE) { run.connectDisplay(); refresh() })
        d.turn?.let { t ->
            if (d.anySide) {
                rows.addView(ui.title("Gira l'immagine: dove vedi le prese USB?"))
                rows.addView(ui.choice(DisplayState.SOCKETS.map { it.first }, DisplayState.SOCKETS.indexOfFirst { it.second == t }) { run.turnDisplay(DisplayState.SOCKETS[it].second) })
            } else rows.addView(ui.switch("Gira l'immagine", t == 2, "Se la vedi sottosopra") { run.turnDisplay(if (t == 2) 0 else 2) })
        }
        if (d.paired) rows.addView(ui.slider("Luminosità", DisplayLight.STEPS, d.light, DisplayLight::words, { dragging = it; if (!it) refresh() }, run::lightDisplay))
        if (d.paired) rows.addView(ui.wide(MenuIcon.CLOSE, d.leave, RED) { run.forgetDisplay() })
    }

    private fun pair(a: View, b: View) {
        val r = LinearLayout(context)
        r.addView(a, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginEnd = ui.px(5) })
        r.addView(b, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = ui.px(5) })
        rows.addView(r, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = ui.px(8) })
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        val SHEET = Color.rgb(16, 19, 23)
        val DIM = Color.argb(140, 0, 0, 0)
        val RED = Color.rgb(255, 138, 128)
    }
}

enum class MenuIcon { SEARCH, STOP, PLAY, CLOSE, BACK, NEXT, CHECK, ROUTE, MAP, VOICE, INFO, DISPLAY }

/** I pezzi con cui è fatto il menu: righe, interruttori, tasti. */
class MenuParts(private val context: Context) {
    private val dp = context.resources.displayMetrics.density

    fun px(v: Int) = (v * dp).toInt()

    fun card(color: Int, radius: Int) = GradientDrawable().apply { cornerRadius = radius * dp; setColor(color) }

    fun text(t: String, size: Float, color: Int, weight: Int = 400) = TextView(context).apply {
        text = t
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight, false)
    }

    /** Lo sfondo che si illumina quando lo si tocca. */
    fun pressed(back: GradientDrawable?, radius: Int) = RippleDrawable(ColorStateList.valueOf(PRESSED), back, card(Color.WHITE, radius))

    /** Un tasto con solo un segno, 48 per 48. */
    fun sign(icon: MenuIcon, says: String, tap: () -> Unit): View = Icon(context, icon, Color.WHITE, 24).apply {
        contentDescription = says
        background = pressed(null, 24)
        setOnClickListener { tap() }
    }

    /** Un comando grande, con il segno sopra e il nome sotto. */
    fun tile(icon: MenuIcon, name: String, color: Int, tap: () -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = px(76)
        setPadding(px(4), px(10), px(4), px(10))
        background = pressed(card(TILE, 18), 18)
        addView(Icon(context, icon, color, 26), LinearLayout.LayoutParams(px(28), px(28)))
        addView(text(name, 16f, color, 700).apply { gravity = Gravity.CENTER; setPadding(0, px(4), 0, 0) })
        setOnClickListener { tap() }
    }

    /** Un comando grande su tutta la riga. */
    fun wide(icon: MenuIcon, name: String, color: Int, tap: () -> Unit): View = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        minimumHeight = px(56)
        background = pressed(card(TILE, 18), 18)
        addView(Icon(context, icon, color, 22), LinearLayout.LayoutParams(px(24), px(24)))
        addView(text(name, 16f, color, 700).apply { setPadding(px(10), 0, 0, 0) })
        setOnClickListener { tap() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(10) }
    }

    /** Una voce che apre un'altra pagina, con sotto com'è adesso. */
    fun row(icon: MenuIcon?, name: String, about: String, tap: () -> Unit): View = bar(66, icon, name, about, 18f, 700).apply {
        addView(Icon(context, MenuIcon.NEXT, SOFT, 18), LinearLayout.LayoutParams(px(20), px(20)))
        background = pressed(null, 14)
        setOnClickListener { tap() }
    }

    /** Una voce che si accende e si spegne. Con [about] è alta come le altre voci, senza è bassa, per gli elenchi lunghi. */
    fun switch(name: String, on: Boolean, about: String = "", tap: () -> Unit): View =
        (if (about.isEmpty()) bar(48, null, name, "", 16f, 400) else bar(66, null, name, about, 18f, 700)).apply {
            addView(Knob(context, on), LinearLayout.LayoutParams(px(48), px(26)))
            background = pressed(null, 14)
            stateDescription = if (on) "Acceso" else "Spento"
            setOnClickListener { tap() }
        }

    /** Un cursore da -[most] a [most], con lo zero in mezzo. [about] dice com'è adesso, [drag] quando il dito lo prende e lo lascia. */
    fun slider(name: String, most: Int, now: Int, about: (Int) -> String, drag: (Boolean) -> Unit, set: (Int) -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(8), px(8), px(6), px(14))
        addView(text(name, 18f, Color.WHITE, 700))
        val says = text(about(now), 14f, SOFT)
        addView(says)
        addView(SeekBar(context).apply {
            max = 2 * most
            progress = now + most
            contentDescription = name
            stateDescription = about(now)
            progressTintList = ColorStateList.valueOf(GREEN)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(Color.WHITE)
            minimumHeight = px(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, byHand: Boolean) {
                    says.text = about(value - most)
                    bar.stateDescription = about(value - most)
                    if (byHand) set(value - most)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = drag(true)
                override fun onStopTrackingTouch(bar: SeekBar) = drag(false)
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)))
    }

    private fun bar(high: Int, icon: MenuIcon?, name: String, about: String, size: Float, weight: Int) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(high)
        setPadding(px(8), px(4), px(6), px(4))
        if (icon != null) addView(Icon(context, icon, Color.rgb(223, 227, 232), 26), LinearLayout.LayoutParams(px(28), px(28)).apply { marginEnd = px(16) })
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        words.addView(text(name, size, Color.WHITE, weight))
        if (about.isNotEmpty()) words.addView(text(about, 14f, SOFT))
        addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(10) })
    }

    /** Il filo tra due voci del primo menu. */
    fun line(): View = View(context).apply {
        setBackgroundColor(Color.argb(35, 255, 255, 255))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, px(1))).apply { marginStart = px(52); marginEnd = px(6) }
    }

    fun title(t: String): View = text(t, 14f, SOFT).apply { setPadding(px(8), px(12), 0, px(6)); isAccessibilityHeading = true }

    /** Le scelte una accanto all'altra. */
    fun choice(names: List<String>, chosen: Int, tap: (Int) -> Unit): View = LinearLayout(context).apply {
        background = card(TILE, 16)
        setPadding(px(4), px(4), px(4), px(4))
        names.forEachIndexed { i, name ->
            addView(text(name, 16f, if (i == chosen) Color.BLACK else Color.WHITE, if (i == chosen) 700 else 400).apply {
                gravity = Gravity.CENTER
                isSelected = i == chosen
                background = pressed(if (i == chosen) card(Color.WHITE, 12) else null, 12)
                setOnClickListener { tap(i) }
            }, LinearLayout.LayoutParams(0, px(48), 1f))
        }
    }

    /** L'interruttore: verde e pallino a destra se acceso, grigio e pallino a sinistra se spento. */
    private class Knob(context: Context, private val on: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val r = height / 2f
            paint.color = if (on) GREEN else Color.argb(90, 255, 255, 255)
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(if (on) width - r else r, r, r * 0.77f, paint)
        }
    }

    /** Un segno disegnato al tratto, grande [size] dp in mezzo allo spazio che ha. */
    class Icon(context: Context, private val icon: MenuIcon, color: Int, private val size: Int) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val full = Paint(pen).apply { style = Paint.Style.FILL_AND_STROKE }

        /** I segni sono disegnati in un quadrato di 24 per 24. */
        override fun onDraw(canvas: Canvas) {
            val k = size * resources.displayMetrics.density / 24f
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(k, k)
            canvas.translate(-12f, -12f)
            when (icon) {
                MenuIcon.SEARCH -> { canvas.drawCircle(10.5f, 10.5f, 6.5f, pen); lines(canvas, 15.5f, 15.5f, 21f, 21f) }
                MenuIcon.STOP -> canvas.drawRoundRect(6f, 6f, 18f, 18f, 1f, 1f, full)
                MenuIcon.PLAY -> canvas.drawPath(shape(8f, 5f, 19f, 12f, 8f, 19f), full)
                MenuIcon.CLOSE -> { lines(canvas, 5f, 5f, 19f, 19f); lines(canvas, 19f, 5f, 5f, 19f) }
                MenuIcon.BACK -> lines(canvas, 15f, 4f, 7f, 12f, 15f, 20f)
                MenuIcon.NEXT -> lines(canvas, 9f, 5f, 16f, 12f, 9f, 19f)
                MenuIcon.CHECK -> lines(canvas, 5f, 12.5f, 10f, 17.5f, 19f, 7.5f)
                // Da un punto a un altro, con due curve in mezzo.
                MenuIcon.ROUTE -> {
                    canvas.drawCircle(5.5f, 18.5f, 2.5f, pen)
                    canvas.drawCircle(18.5f, 5.5f, 2.5f, pen)
                    lines(canvas, 8f, 18.5f, 16f, 18.5f, 16f, 12f, 8f, 12f, 8f, 5.5f, 16f, 5.5f)
                }
                MenuIcon.MAP -> {
                    canvas.drawPath(shape(3f, 6f, 9f, 3.5f, 15f, 6f, 21f, 3.5f, 21f, 18f, 15f, 20.5f, 9f, 18f, 3f, 20.5f), pen)
                    lines(canvas, 9f, 3.5f, 9f, 18f)
                    lines(canvas, 15f, 6f, 15f, 20.5f)
                }
                MenuIcon.VOICE -> {
                    canvas.drawPath(shape(3f, 9f, 7f, 9f, 12f, 5f, 12f, 19f, 7f, 15f, 3f, 15f), pen)
                    canvas.drawArc(11.5f, 8.5f, 18.5f, 15.5f, -50f, 100f, false, pen)
                    canvas.drawArc(8f, 5f, 22f, 19f, -50f, 100f, false, pen)
                }
                // Uno schermo tondo con la freccia in mezzo.
                MenuIcon.DISPLAY -> {
                    canvas.drawCircle(12f, 12f, 9f, pen)
                    canvas.drawPath(shape(12f, 7f, 15.5f, 15.5f, 12f, 13.5f, 8.5f, 15.5f), full)
                }
                MenuIcon.INFO -> {
                    canvas.drawCircle(12f, 12f, 9f, pen)
                    lines(canvas, 12f, 11f, 12f, 16.5f)
                    canvas.drawCircle(12f, 7.7f, 0.3f, full)
                }
            }
        }

        private fun path(p: FloatArray) = Path().apply {
            moveTo(p[0], p[1])
            for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
        }

        private fun lines(canvas: Canvas, vararg p: Float) = canvas.drawPath(path(p), pen)
        private fun shape(vararg p: Float) = path(p).apply { close() }
    }

    companion object {
        val TILE = Color.rgb(38, 41, 48)
        val SOFT = Color.rgb(190, 195, 202)
        private val GREEN = Color.parseColor("#5cbf4a")
        private val PRESSED = Color.argb(60, 255, 255, 255)
    }
}
