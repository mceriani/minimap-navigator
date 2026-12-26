package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Come si vede la mappa: tutte le scelte insieme. */
data class MapLook(
    val style: Int = 0,
    val detail: MapStyle.Detail = MapStyle.Detail.MED,
    val options: Set<MapStyle.Option> = MapStyle.Option.DEFAULT,
    val round: Boolean = false,
    /** Le due regolazioni della sola vista rotonda. */
    val solidLabels: Boolean = false,
    val sideBars: Boolean = false,
    /** C'è un percorso sulla mappa: serve solo a dire se "Percorso in risalto" adesso si vede. */
    val hasRoute: Boolean = false,
) {
    val words get() = "Stile ${RadarStyle.ALL[style].name}, dettaglio ${detail.label.lowercase()}"
}

/**
 * Le pagine "Aspetto della mappa" e "Cosa si vede sulla mappa". Sono provvisorie: quando sarà deciso cosa si vede, se ne andranno quasi tutte.
 * Per questo stanno da sole qui, e il resto dell'app le conosce solo con [MapLook].
 */
object LookPages {
    fun look(ui: MenuParts, rows: LinearLayout, now: MapLook, set: (MapLook) -> Unit, openMap: () -> Unit) {
        rows.addView(ui.title("Vista"))
        rows.addView(ui.choice(listOf("Intera", "Rotonda"), if (now.round) 1 else 0) { set(now.copy(round = it == 1)) })
        if (now.round) {
            rows.addView(ui.switch("Sfondo nero dietro le scritte", now.solidLabels) { set(now.copy(solidLabels = !now.solidLabels)) })
            rows.addView(ui.switch("Barre colorate ai lati", now.sideBars) { set(now.copy(sideBars = !now.sideBars)) })
        }
        rows.addView(ui.title("Stile"))
        for (first in RadarStyle.ALL.indices step ACROSS) {
            val line = LinearLayout(rows.context)
            for (i in first until first + ACROSS) {
                val style = RadarStyle.ALL.getOrNull(i)
                val tile = if (style != null) styleTile(ui, line.context, style, i == now.style) { set(now.copy(style = i)) } else View(line.context)
                line.addView(tile, LinearLayout.LayoutParams(0, ui.px(62), 1f).apply { if (i > first) marginStart = ui.px(8) })
            }
            rows.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (first > 0) topMargin = ui.px(8) })
        }
        rows.addView(ui.title("Dettaglio"))
        rows.addView(ui.choice(MapStyle.Detail.values().map { it.label }, now.detail.ordinal) { set(now.copy(detail = MapStyle.Detail.values()[it])) })
        rows.addView(ui.row(null, "Cosa si vede sulla mappa", "${now.options.size} voci accese su ${MapStyle.Option.MENU.size}", openMap))
    }

    fun map(ui: MenuParts, rows: LinearLayout, now: MapLook, set: (MapLook) -> Unit) {
        // Una voce nuova che nessuno ha messo in un gruppo finisce in fondo, così non si perde.
        val rest = "Altro" to MapStyle.Option.MENU - GROUPS.flatMap { it.second }.toSet()
        for ((title, options) in GROUPS + rest) {
            if (options.isEmpty()) continue
            if (title.isNotEmpty()) rows.addView(ui.title(title))
            for (o in options) rows.addView(ui.switch(o.label + note(o, now), o in now.options) { set(now.copy(options = MapStyle.Option.toggle(now.options, o))) })
        }
    }

    /** Quando un interruttore acceso per ora non cambia niente sulla mappa lo dico qui, altrimenti sembrerebbe rotto. */
    fun note(o: MapStyle.Option, now: MapLook): String = when {
        o !in now.options -> ""
        o == MapStyle.Option.FOCUS -> if (now.hasRoute) "" else " (durante il viaggio)"
        now.detail == MapStyle.Detail.MIN && o in NOT_IN_MIN -> " (non in \"Minimo\")"
        else -> ""
    }

    /** Uno stile: un pezzetto di mappa con i suoi colori e il nome sotto. */
    private fun styleTile(ui: MenuParts, context: Context, style: RadarStyle, chosen: Boolean, tap: () -> Unit): View = FrameLayout(context).apply {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, ui.px(12).toFloat())
        }
        clipToOutline = true
        addView(Sample(context, style))
        addView(ui.text(style.name, 13f, Color.WHITE, 700).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(200, 12, 14, 18))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.px(23), Gravity.BOTTOM))
        isSelected = chosen
        if (chosen) {
            addView(View(context).apply { background = ui.card(Color.TRANSPARENT, 12).apply { setStroke(ui.px(3), Color.WHITE) } })
            addView(MenuParts.Icon(context, MenuIcon.CHECK, Color.BLACK, 13).apply { background = ui.card(Color.WHITE, 10) },
                FrameLayout.LayoutParams(ui.px(19), ui.px(19), Gravity.TOP or Gravity.END).apply { topMargin = ui.px(6); marginEnd = ui.px(6) })
        }
        foreground = ui.pressed(null, 12)
        setOnClickListener { tap() }
    }

    /** Quattro strade e un percorso, uguali per tutti gli stili: cambiano solo i colori. */
    @SuppressLint("ViewConstructor")
    private class Sample(context: Context, private val style: RadarStyle) : View(context) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            // Disegnato su 110 per 62, la misura sul Pixel, e allargato quanto serve.
            canvas.scale(width / 110f, height / 62f)
            canvas.drawColor(style.land)
            val streets = listOf(floatArrayOf(-5f, 8f, 115f, 1f), floatArrayOf(75f, -5f, 86f, 67f))
            val mains = listOf(floatArrayOf(-5f, 35f, 115f, 28f), floatArrayOf(31f, -5f, 42f, 67f))
            for (p in streets + mains) draw(canvas, style.roadOutline, if (p in mains) 14f else 11f, p)
            for (p in streets) draw(canvas, style.street, 8f, p)
            for (p in mains) draw(canvas, style.main, 11f, p)
            draw(canvas, style.route, 5f, floatArrayOf(42f, 67f, 37f, 32.5f, 115f, 28f))
        }

        private fun draw(canvas: Canvas, color: Int, wide: Float, p: FloatArray) {
            pen.color = color
            pen.strokeWidth = wide
            path.rewind()
            path.moveTo(p[0], p[1])
            for (i in 2 until p.size step 2) path.lineTo(p[i], p[i + 1])
            canvas.drawPath(path, pen)
        }
    }

    private const val ACROSS = 3
    private val NOT_IN_MIN = setOf(MapStyle.Option.BUILDINGS, MapStyle.Option.HEIGHTS, MapStyle.Option.GREEN)
    val GROUPS: List<Pair<String, List<MapStyle.Option>>> = listOf(
        "" to listOf(MapStyle.Option.FOCUS),
        "Strade" to listOf(MapStyle.Option.NAMES, MapStyle.Option.SHIELDS, MapStyle.Option.ONEWAY, MapStyle.Option.BRIDGES,
            MapStyle.Option.MINOR_ROADS, MapStyle.Option.DIRT_ROADS),
        "Palazzi e verde" to listOf(MapStyle.Option.BUILDINGS, MapStyle.Option.HEIGHTS, MapStyle.Option.GREEN),
        "Simboli" to listOf(MapStyle.Option.LIGHTS, MapStyle.Option.FUEL, MapStyle.Option.PARKING),
    )
}
