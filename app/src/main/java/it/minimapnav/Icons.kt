package it.minimapnav

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics

/**
 * Piccole icone disegnate dall'app (niente immagini prese altrove), da aggiungere allo stile della mappa.
 * Le misure sono in punti di schermo (dp): disegno 3 volte più grande e lo dico a MapLibre con la densità,
 * così le icone sono nitide e della misura giusta su ogni telefono.
 */
object Icons {
    private const val K = 3f

    private fun canvas(wDp: Int, hDp: Int): Pair<Bitmap, Canvas> {
        val b = Bitmap.createBitmap((wDp * K).toInt(), (hDp * K).toInt(), Bitmap.Config.ARGB_8888)
        b.density = (DisplayMetrics.DENSITY_DEFAULT * K).toInt()
        val c = Canvas(b)
        c.scale(K, K)
        return b to c
    }

    private fun paint(c: Int, stroke: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c
        if (stroke > 0f) { style = Paint.Style.STROKE; strokeWidth = stroke; strokeJoin = Paint.Join.ROUND }
    }

    private fun badge(bg: Int, draw: (Canvas, Paint) -> Unit): Bitmap {
        val (b, c) = canvas(24, 24)
        val r = RectF(1.5f, 1.5f, 22.5f, 22.5f)
        c.drawRoundRect(r, 5f, 5f, paint(bg))
        c.drawRoundRect(r, 5f, 5f, paint(Color.WHITE, 1.6f))
        draw(c, paint(Color.WHITE))
        return b
    }

    /** Distributore (24 dp): pompa stilizzata su fondo arancione. */
    fun fuel(): Bitmap = badge(FUEL_BG) { c, p ->
        c.drawRoundRect(RectF(6.5f, 5.5f, 13.5f, 18.5f), 1.2f, 1.2f, p)
        c.drawRect(6f, 17.5f, 14.5f, 19.5f, p)
        c.drawRect(8f, 7.5f, 12f, 10.5f, paint(FUEL_BG))
        val hose = paint(Color.WHITE, 1.4f)
        c.drawLine(13.5f, 9f, 16.5f, 11f, hose)
        c.drawLine(16.5f, 11f, 16.5f, 16f, hose)
        c.drawLine(16.5f, 16f, 18f, 16f, hose)
    }

    /** Parcheggio (24 dp): "P" su fondo blu. */
    fun parking(): Bitmap = badge(Color.rgb(40, 100, 210)) { c, p ->
        p.textSize = 16f
        p.typeface = Typeface.DEFAULT_BOLD
        p.textAlign = Paint.Align.CENTER
        c.drawText("P", 12f, 17.8f, p)
    }

    /** Fondo del cartello con il numero della strada: MapLibre lo allarga attorno al testo. */
    fun shield(bg: Int): Bitmap {
        val (b, c) = canvas(20, 14)
        val r = RectF(1f, 1f, 19f, 13f)
        c.drawRoundRect(r, 3f, 3f, paint(bg))
        c.drawRoundRect(r, 3f, 3f, paint(Color.WHITE, 1.2f))
        return b
    }

    private val FUEL_BG = Color.rgb(240, 130, 30)
    val SHIELD_GREEN = Color.rgb(20, 130, 70)
    val SHIELD_BLUE = Color.rgb(30, 80, 170)
}
