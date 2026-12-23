package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException
import java.util.concurrent.Executors

/**
 * La schermata "Dove andiamo?": si scrive, i posti compaiono sotto, si tocca quello giusto e si parte. Finché non si scrive niente ci
 * sono le ultime destinazioni. Aperta per una simulazione, dal posto scelto parte quella, e c'è anche un giro senza destinazione.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class SearchPanel(context: Context, private val search: PlaceSearch, private val pick: (Place) -> Unit,
                  private val simulate: (Place) -> Unit, private val wander: () -> Unit) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val box = SearchBox(::ask, ::show)
    private val field = EditText(context)
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private var recents = emptyList<Place>()
    private var near: LL? = null
    /** Quello che si sceglie fa partire una simulazione. */
    private var simulated = false

    val isOpen get() = visibility == VISIBLE
    val isSimulating get() = isOpen && simulated

    init {
        orientation = VERTICAL
        visibility = GONE
        setBackgroundColor(HudView.BACKGROUND)
        // Quello che si tocca qui non deve arrivare alla mappa sotto.
        isClickable = true
        setPadding(px(16), 0, px(16), 0)

        val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(text("‹", 34f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            contentDescription = "Torna alla mappa"
            background = RippleDrawable(ColorStateList.valueOf(PRESSED), null, null)
            setOnClickListener { close() }
        }, LayoutParams(px(44), px(56)))
        field.apply {
            hint = "Dove andiamo?"
            setHintTextColor(FAINT)
            setTextColor(Color.WHITE)
            textSize = 20f
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = GradientDrawable().apply { cornerRadius = 28 * dp; setColor(CARD) }
            setPadding(px(20), 0, px(20), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable) = typed(s.toString())
            })
            // Il tasto di ricerca chiude solo la tastiera: i posti compaiono già mentre si scrive.
            setOnEditorActionListener { _, _, _ -> keyboard(false); true }
        }
        top.addView(field, LayoutParams(0, px(56), 1f))
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(10); bottomMargin = px(10) })
        addView(ScrollView(context).apply { addView(list) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(text("Posti e percorsi arrivano da internet: Photon e FOSSGIS, dati © OpenStreetMap. Ricevono quello che cerchi, da dove parti e dove vai.", 12f, FAINT).apply {
            setPadding(px(6), px(8), px(6), px(8))
        })
    }

    /** Lo spazio di barra di stato, tasti di Android e tastiera. */
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        setPadding(px(16), i.top, px(16), i.bottom)
        return insets
    }

    fun open(near: LL?, recents: List<Place>, simulated: Boolean) {
        this.near = near
        this.recents = recents
        this.simulated = simulated
        field.hint = if (simulated) "Simula: verso dove?" else "Dove andiamo?"
        visibility = VISIBLE
        field.setText("")
        show(emptyList(), false)
        field.requestFocus()
        keyboard(true)
        beat.run()
    }

    fun close() {
        visibility = GONE
        keyboard(false)
        main.removeCallbacks(beat)
        // Una risposta ancora in viaggio non deve comparire la prossima volta.
        box.typed("", now())
    }

    /** L'app si chiude. */
    fun shutdown() {
        main.removeCallbacks(beat)
        work.shutdownNow()
    }

    private val beat = object : Runnable {
        override fun run() {
            box.tick(now())
            if (isOpen) main.postDelayed(this, 100)
        }
    }

    private fun now() = Journey.now()

    private fun typed(t: String) {
        box.typed(t, now())
        if (t.trim().length >= Photon.MIN_LETTERS) message("Cerco…")
    }

    private fun ask(id: Int, text: String) {
        val from = near
        work.execute {
            val found = try { search.find(text, from) } catch (e: IOException) { null }
            main.post { box.answer(id, found) }
        }
    }

    private fun show(found: List<Place>, failed: Boolean) {
        val written = field.text.trim().length
        when {
            failed -> message("La ricerca non risponde. Controlla la connessione e scrivi di nuovo.")
            found.isNotEmpty() -> places(found)
            written >= Photon.MIN_LETTERS -> message("Nessun posto trovato. Prova con la via e il paese.")
            written > 0 -> message("")
            simulated -> places(recents)
            recents.isEmpty() -> message("Una via con il numero e il paese, un negozio, una stazione…")
            else -> places(recents)
        }
    }

    private fun message(t: String) {
        list.removeAllViews()
        list.addView(text(t, 16f, FAINT).apply { setPadding(px(8), px(14), px(8), px(14)) })
    }

    private fun places(l: List<Place>) {
        list.removeAllViews()
        if (simulated && field.text.isBlank()) list.addView(row { wander() }.apply {
            addView(text("Un giro qui attorno", 18f, SIMULATED).apply { typeface = Typeface.create(Typeface.DEFAULT, 500, false) })
            addView(text("5 km a caso, senza destinazione", 14f, SOFT))
        })
        for (p in l) {
            val row = row { if (simulated) simulate(p) else pick(p) }
            val far = near?.let { "  ·  " + Guidance.distanceLabel(Geo.distance(it, p.at)) }.orEmpty()
            row.addView(text(p.name, 18f, Color.WHITE).apply { typeface = Typeface.create(Typeface.DEFAULT, 500, false); oneLine() })
            row.addView(text((p.where + far).removePrefix("  ·  "), 14f, SOFT).apply { oneLine() })
            if (p.warning.isNotEmpty()) row.addView(text(p.warning.replaceFirstChar { it.uppercase() }, 14f, WARNING))
            list.addView(row)
        }
    }

    /** Una riga da toccare: chiude la schermata e fa [action]. */
    private fun row(action: () -> Unit) = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(66)
        setPadding(px(8), px(8), px(8), px(8))
        background = RippleDrawable(ColorStateList.valueOf(PRESSED), null, GradientDrawable().apply { cornerRadius = 12 * dp; setColor(Color.WHITE) })
        setOnClickListener { close(); action() }
    }

    private fun TextView.oneLine() { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }

    private fun text(t: String, size: Float, color: Int) = TextView(context).apply { text = t; textSize = size; setTextColor(color) }

    private fun px(v: Int) = (v * dp).toInt()

    private fun keyboard(on: Boolean) {
        val m = context.getSystemService(InputMethodManager::class.java)
        if (on) field.post { m.showSoftInput(field, 0) } else m.hideSoftInputFromWindow(windowToken, 0)
    }

    private companion object {
        val CARD = Color.rgb(30, 34, 41)
        val PRESSED = Color.argb(60, 255, 255, 255)
        val FAINT = Color.rgb(150, 156, 165)
        val SOFT = Color.rgb(190, 195, 202)
        val SIMULATED = HudView.SIMULATED
        val WARNING = Color.rgb(255, 194, 51)
    }
}
