package it.minimapnav

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.DisplayMetrics
import kotlin.math.ceil

/** I disegni in piedi sulla vista inclinata: il semaforo sul suo palo e i nomi delle vie, scritti come nelle prove approvate. */
object TiltIcons {
    private const val K = 3f

    private fun canvas(w: Float, h: Float): Pair<Bitmap, Canvas> {
        val b = Bitmap.createBitmap(ceil(w * K).toInt(), ceil(h * K).toInt(), Bitmap.Config.ARGB_8888)
        b.density = (DisplayMetrics.DENSITY_DEFAULT * K).toInt()
        return b to Canvas(b).apply { scale(K, K) }
    }

    /** Semaforo con il palo, alto [TiltSigns.LIGHT_DP]: il piede è in fondo, in mezzo. */
    fun light(): Bitmap {
        val h = TiltSigns.LIGHT_DP.toFloat()
        val w = h * .42f
        val case = h * .8f
        val (b, c) = canvas(w + 2, h)
        val x = (w + 2) / 2
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun box(inset: Float, r: Float, color: Int) {
            p.color = color
            c.drawRoundRect(RectF(x - w / 2 + inset, inset, x + w / 2 - inset, case - inset), r, r, p)
        }
        p.color = Color.argb(230, 10, 11, 14)
        c.drawRect(x - h * .035f, h * .75f, x + h * .035f, h, p)
        box(0f, w * .36f, Color.rgb(244, 245, 247))
        box(w * .1f, w * .28f, Color.rgb(21, 24, 28))
        for ((i, color) in listOf(Color.rgb(255, 77, 66), Color.rgb(255, 194, 51), Color.rgb(61, 220, 106)).withIndex()) {
            p.color = color
            c.drawCircle(x, case * (.22f + i * .28f), w * .225f, p)
        }
        return b
    }

    private fun letters(sizeDp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sizeDp
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        strokeJoin = Paint.Join.ROUND
    }

    /** Quanto è lungo un nome, in punti. */
    fun nameWidth(name: String, sizeDp: Float): Float = letters(sizeDp).measureText(name)

    fun name(name: String, sizeDp: Float, colors: TiltColors): Bitmap {
        val p = letters(sizeDp)
        val (b, c) = canvas(p.measureText(name), sizeDp * 2)
        val y = sizeDp * 1.36f
        p.style = Paint.Style.STROKE
        p.strokeWidth = sizeDp * .26f
        p.color = colors.textHalo
        c.drawText(name, 0f, y, p)
        p.style = Paint.Style.FILL
        p.color = colors.text
        c.drawText(name, 0f, y, p)
        return b
    }
}
