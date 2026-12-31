package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Il riquadro che propone una strada più veloce, con "Cambia" e "No". Compare e sparisce da solo: chi non risponde resta sulla sua strada. Parole e
 * colori della proposta stanno solo qui, anche per il display rotondo ([DisplayHud]).
 */
@SuppressLint("ViewConstructor")
class FasterBox(context: Context, private val take: () -> Unit, private val refuse: () -> Unit) : FrameLayout(context) {
    private val ui = MenuParts(context)
    private val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = ui.card(BACK, 20)
        isClickable = true
        setPadding(ui.px(14), ui.px(12), ui.px(14), ui.px(4))
        addView(words)
    }
    private var shown: FasterRoute? = null

    init {
        visibility = GONE
        val keys = LinearLayout(context)
        fun key(v: View, start: Int, end: Int) = keys.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = ui.px(start); marginEnd = ui.px(end); topMargin = ui.px(10); bottomMargin = ui.px(8)
        })
        key(ui.wide(MenuIcon.CLOSE, NO, Color.WHITE) { refuse() }, 0, 5)
        key(ui.wide(MenuIcon.CHECK, YES, GREEN) { take() }, 5, 0)
        card.addView(keys)
        addView(card, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { setMargins(ui.px(12), 0, ui.px(12), 0) })
    }

    /** Da chiamare spesso: null toglie il riquadro. Sta sotto [top]: più in basso ci sono l'auto, l'ora di arrivo e "strada chiusa". */
    fun show(f: FasterRoute?, top: Float) {
        card.translationY = top + ui.px(8)
        if (f === shown) return
        shown = f
        visibility = if (f == null) GONE else VISIBLE
        if (f == null) return
        words.removeAllViews()
        words.addView(ui.text(title(f), 20f, Color.WHITE, 700))
        about(f).takeIf { it.isNotEmpty() }?.let { words.addView(ui.text(it, 16f, Color.WHITE)) }
        // I minuti sono suoi: la scritta è obbligatoria, da 12 a 16, mai in grassetto e mai tradotta.
        words.addView(ui.text(Queues.GOOGLE, 14f, Color.WHITE))
    }

    /** Il centro del tasto [name] sullo schermo, "x y". */
    fun middle(name: String): String {
        fun find(v: View): View? = if (v is android.widget.TextView && v.text == name) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val v = find(card) ?: return ""
        return IntArray(2).also(v::getLocationOnScreen).let { (x, y) -> "${x + v.width / 2} ${y + v.height / 2}" }
    }

    companion object {
        const val BACK = 0xf0101317.toInt()
        const val GREEN = 0xff8cdc78.toInt()
        const val NO = "No"
        const val YES = "Cambia"
        const val PASSED = "Bivio già passato: non si cambia"

        fun title(f: FasterRoute): String = "Strada più veloce: ${(f.gainS / 60).toInt()} minuti in meno"

        /** [by] = il nome della strada, più corto se non ci sta: il pedaggio si deve leggere sempre. */
        fun about(f: FasterRoute, by: String = f.by): String = listOf(
            if (by.isEmpty()) "" else "Passa da $by",
            when (f.toll) { 1 -> "con pedaggio"; -1 -> "senza pedaggio"; else -> "" },
        ).filter { it.isNotEmpty() }.joinToString(", ").replaceFirstChar { it.uppercase() }
    }
}
