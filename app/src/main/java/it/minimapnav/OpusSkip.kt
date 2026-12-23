package it.minimapnav

import java.io.IOException

/**
 * Accorcia l'inizio di un file Ogg Opus senza rifarlo: nella prima pagina c'è scritto quanti campioni il lettore deve saltare (il "pre-skip" di
 * RFC 7845), e basta aumentarli. Se un lettore non ne tenesse conto si sentirebbe la frase intera, niente di peggio.
 */
object OpusSkip {
    private const val HEAD = 28
    /** Opus conta sempre così, qualunque sia la frequenza del suono di partenza. */
    private const val RATE = 48_000

    fun skip(ogg: ByteArray, seconds: Double): ByteArray {
        // Una pagina sola, con dentro un pezzo solo lungo 19 byte: così comincia ogni file Opus con uno o due canali.
        if (ogg.size < HEAD + 19 || text(ogg, 0, 4) != "OggS" || ogg[26].toInt() != 1 || ogg[27].toInt() != 19 || text(ogg, HEAD, 8) != "OpusHead") {
            throw IOException("Non è un file Opus")
        }
        val out = ogg.copyOf()
        val at = HEAD + 10
        val skip = minOf(65_535, number(out, at) + (seconds * RATE).toInt())
        out[at] = skip.toByte()
        out[at + 1] = (skip shr 8).toByte()
        for (i in 22..25) out[i] = 0
        val sum = sum(out, HEAD + 19)
        for (i in 0..3) out[22 + i] = (sum shr (8 * i)).toByte()
        return out
    }

    private fun text(b: ByteArray, from: Int, n: Int) = String(b, from, n, Charsets.ISO_8859_1)

    private fun number(b: ByteArray, i: Int) = (b[i].toInt() and 255) or (b[i + 1].toInt() and 255 shl 8)

    /** La somma di controllo delle pagine Ogg. Non è quella di java.util.zip.CRC32: i bit vanno al contrario. */
    private fun sum(b: ByteArray, n: Int): Int {
        var c = 0
        for (i in 0 until n) {
            c = c xor (b[i].toInt() shl 24)
            repeat(8) { c = if (c < 0) (c shl 1) xor 0x04c11db7 else c shl 1 }
        }
        return c
    }
}
