package it.minimapnav

import java.util.zip.Deflater

/** Scrive un messaggio per il display: numeri con il byte più basso davanti, come vuole firmware/PROTOCOLLO.md. */
class DisplayBytes(size: Int = 256) {
    private var buffer = ByteArray(size)
    var size = 0
        private set

    fun u8(v: Int) = number(v.toLong(), 1)
    fun u16(v: Int) = number(v.toLong(), 2)
    /** Con il segno, e senza uscire da quello che ci sta: una misura troppo grande si ferma al limite, non ricomincia da capo. */
    fun i16(v: Int) = u16(v.coerceIn(-32768, 32767))
    fun u32(v: Long) = number(v, 4)
    fun u32(v: Int) = number(v.toLong(), 4)
    fun u64(v: Long) = number(v, 8)
    /** Un colore senza opacità: rosso, verde, blu. */
    fun rgb(c: Int) = u8(c shr 16).u8(c shr 8).u8(c)
    /** Un colore di Android, con la sua opacità. */
    fun color(c: Int) = rgb(c).u8(c ushr 24)

    fun varint(v: Int): DisplayBytes {
        var x = v
        while (x and 0x7F.inv() != 0) {
            u8(x and 0x7F or 0x80)
            x = x ushr 7
        }
        return u8(x)
    }

    fun svarint(v: Int) = varint(v shl 1 xor (v shr 31))

    /** Al massimo 255 byte, senza tagliare a metà una lettera accentata. */
    fun text(s: String): DisplayBytes {
        val b = s.toByteArray()
        var n = minOf(b.size, 255)
        while (n < b.size && b[n].toInt() and 0xC0 == 0x80) n--
        return u8(n).bytes(b, 0, n)
    }

    fun bytes(b: ByteArray, from: Int = 0, count: Int = b.size): DisplayBytes {
        room(count)
        b.copyInto(buffer, size, from, from + count)
        size += count
        return this
    }

    /** Un pezzo con la sua lunghezza davanti: chi non lo conosce lo salta. */
    fun part(p: DisplayBytes) = varint(p.size).bytes(p.buffer, 0, p.size)

    fun done(): ByteArray = buffer.copyOf(size)

    private fun number(v: Long, n: Int): DisplayBytes {
        room(n)
        for (i in 0 until n) buffer[size++] = (v shr (8 * i)).toByte()
        return this
    }

    private fun room(n: Int) {
        if (size + n > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, size + n))
    }

    companion object {
        /** CRC-16/CCITT-FALSE: in fondo a ogni messaggio, e per dire che cosa dovrebbe avere il display. */
        fun crc16(b: ByteArray, start: Int = 0xFFFF): Int {
            var crc = start
            for (x in b) {
                crc = crc xor (x.toInt() and 0xFF shl 8)
                repeat(8) { crc = if (crc and 0x8000 != 0) crc shl 1 xor 0x1021 else crc shl 1 }
                crc = crc and 0xFFFF
            }
            return crc
        }

        /** FNV-1a a 64 bit: il nome dei pezzi di mappa e degli stili. */
        fun fnv64(b: ByteArray): Long {
            var h = -0x340d631b7bdddcdbL
            for (x in b) h = (h xor (x.toLong() and 0xFF)) * 0x100000001b3L
            return h
        }

        /** Compresso senza intestazione, o null se non conviene. */
        fun deflate(b: ByteArray): ByteArray? {
            val d = Deflater(Deflater.BEST_COMPRESSION, true)
            try {
                d.setInput(b)
                d.finish()
                val out = ByteArray(b.size)
                val n = d.deflate(out)
                return if (d.finished() && n < b.size) out.copyOf(n) else null
            } finally {
                d.end()
            }
        }
    }
}

/** Legge un messaggio del display. Oltre la fine dà zeri e si segna che è rotto, senza mai uscire dai dati. */
class DisplayReader(private val b: ByteArray, private var at: Int = 0) {
    var bad = false
        private set
    val left get() = b.size - at

    fun u8() = number(1).toInt()
    fun u16() = number(2).toInt()
    fun u32() = number(4)
    fun text(): String {
        val n = u8()
        if (n > left) {
            bad = true
            at = b.size
            return ""
        }
        return String(b, at, n).also { at += n }
    }

    private fun number(n: Int): Long {
        if (n > left) {
            bad = true
            at = b.size
            return 0
        }
        var v = 0L
        for (i in 0 until n) v = v or (b[at++].toLong() and 0xFF shl (8 * i))
        return v
    }
}
