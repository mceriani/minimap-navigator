package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * La schermata "Voce": accesa o spenta, quale delle due, e la chiave di Google per i nomi delle vie. Sta sopra la mappa e non ferma il
 * viaggio: quello che si cambia vale dalla frase dopo.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class VoicePanel(context: Context, private val voice: Voice, private val key: GoogleKey, private val traveling: () -> Boolean) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private val field = EditText(context)
    /** Com'è andata la prova della chiave. */
    private var note = ""
    private var trying = false

    val isOpen get() = visibility == VISIBLE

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
        top.addView(text("Voce", 24f, Color.WHITE).apply { typeface = Typeface.create(Typeface.DEFAULT, 600, false); setPadding(px(8), 0, 0, 0) })
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(10); bottomMargin = px(10) })
        addView(ScrollView(context).apply { addView(rows) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        field.apply {
            hint = "Incolla qui la chiave"
            setHintTextColor(FAINT)
            setTextColor(Color.WHITE)
            textSize = 17f
            isSingleLine = true
            // Come una password: niente suggerimenti, e la tastiera non la impara.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
            background = card(CARD)
            setPadding(px(18), 0, px(18), 0)
            setOnEditorActionListener { _, _, _ -> save(); true }
        }
    }

    /** Lo spazio di barra di stato, tasti di Android e tastiera. */
    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        setPadding(px(16), i.top, px(16), i.bottom)
        return insets
    }

    fun open() {
        key.retry()
        key.get()
        note = if (key.unreadable) "Il telefono non riesce più a leggere la chiave salvata: incollala di nuovo." else ""
        field.setText("")
        visibility = VISIBLE
        show()
    }

    fun close() {
        visibility = GONE
        // Una chiave scritta e non salvata non resta in giro.
        field.setText("")
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    /** L'app si chiude. */
    fun shutdown() {
        main.removeCallbacksAndMessages(null)
        work.shutdownNow()
    }

    private fun show() {
        rows.removeAllViews()
        row("Indicazioni a voce", if (voice.on) "Accese" else "Spente", voice.on) { voice.on = !voice.on; show() }
        title("Quale voce")
        for (s in Speaker.entries) row(s.label, if (s == voice.speaker) "In uso. Tocca per sentirla" else "Tocca per usarla e sentirla", s == voice.speaker) {
            voice.speaker = s
            voice.sample(traveling())
            show()
        }
        title("Nomi delle vie")
        val has = key.get() != null
        rows.addView(text(
            if (has) "Attivi: la voce dice anche il nome della via, quando c'è rete. La chiave di Google è salvata, cifrata, solo su questo telefono."
            else "Senza chiave la voce dice \"Gira a destra\". Con la tua chiave di Google dice anche \"in via Verdi\". Resta cifrata, solo su questo telefono.",
            15f, SOFT).apply { setPadding(px(8), 0, px(8), px(12)) })
        if (has) {
            button(if (trying) "Provo…" else "Prova la chiave") { test(key.get().orEmpty(), false) }
            button("Togli la chiave") { key.set(null); note = "Chiave tolta."; show() }
        } else {
            rows.addView(field, LayoutParams(LayoutParams.MATCH_PARENT, px(56)))
            button(if (trying) "Provo…" else "Prova e salva") { save() }
        }
        if (note.isNotEmpty()) rows.addView(text(note, 16f, if (note.endsWith(GOOD)) Color.WHITE else WARNING).apply { setPadding(px(8), px(14), px(8), 0) })
        rows.addView(text("Le frasi con i nomi le crea Google: riceve i nomi delle vie e delle uscite del tuo percorso. Ogni mese un milione di caratteri è gratis: l'app si ferma a metà.", 13f, FAINT)
            .apply { setPadding(px(8), px(18), px(8), px(18)) })
    }

    private fun save() {
        val k = field.text.toString().filterNot { it.isWhitespace() }
        when {
            k.isEmpty() -> { note = "Prima incolla la chiave."; show() }
            // Le chiavi di Google hanno solo lettere, cifre e trattini.
            !k.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' } -> { note = "Questa chiave ha un simbolo che non va. Copiala di nuovo."; show() }
            else -> test(k, true)
        }
    }

    private fun test(k: String, keep: Boolean) {
        if (trying) return
        trying = true
        note = ""
        show()
        work.execute {
            val wrong = voice.problem(k)
            main.post {
                trying = false
                note = wrong ?: "La chiave $GOOD"
                if (wrong == null && keep) {
                    if (key.set(k)) {
                        field.setText("")
                        voice.online()
                    } else note = "La chiave è giusta, ma il telefono non riesce a cifrarla. Non l'ho salvata."
                }
                show()
            }
        }
    }

    private fun title(t: String) = rows.addView(text(t, 14f, FAINT).apply { setPadding(px(8), px(20), px(8), px(8)) })

    /** Una riga da toccare, con il segno di spunta se [chosen]. */
    private fun row(name: String, about: String, chosen: Boolean, tap: () -> Unit) {
        val r = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(66)
            setPadding(px(18), px(8), px(18), px(8))
            background = RippleDrawable(ColorStateList.valueOf(PRESSED), card(CARD), card(Color.WHITE))
            setOnClickListener { tap() }
        }
        val words = LinearLayout(context).apply { orientation = VERTICAL }
        words.addView(text(name, 18f, Color.WHITE).apply { typeface = Typeface.create(Typeface.DEFAULT, 500, false) })
        words.addView(text(about, 14f, SOFT))
        r.addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        r.addView(text(if (chosen) "✓" else "", 24f, GREEN))
        rows.addView(r, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(8) })
    }

    private fun button(t: String, tap: () -> Unit) {
        rows.addView(text(t, 17f, Color.WHITE).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            background = RippleDrawable(ColorStateList.valueOf(PRESSED), card(BUTTON), card(Color.WHITE))
            setOnClickListener { tap() }
        }, LayoutParams(LayoutParams.MATCH_PARENT, px(54)).apply { topMargin = px(8) })
    }

    private fun card(color: Int) = GradientDrawable().apply { cornerRadius = 16 * dp; setColor(color) }

    private fun text(t: String, size: Float, color: Int) = TextView(context).apply { text = t; textSize = size; setTextColor(color) }

    private fun px(v: Int) = (v * dp).toInt()

    private companion object {
        const val GOOD = "funziona."
        val CARD = Color.rgb(30, 34, 41)
        val BUTTON = Color.rgb(48, 54, 64)
        val PRESSED = Color.argb(60, 255, 255, 255)
        val FAINT = Color.rgb(150, 156, 165)
        val SOFT = Color.rgb(190, 195, 202)
        val GREEN = Color.rgb(94, 214, 130)
        val WARNING = Color.rgb(255, 194, 51)
    }
}
