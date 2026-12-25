package it.minimapnav

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Un file della mappa non è come deve essere: scaricato male, o fatto per una mappa diversa da quella che c'è. */
class BadMapFile(message: String) : IOException(message)

/** Il contenuto di un pezzo prima del cambio, da leggere un po' qui e un po' lì: un file, o byte in memoria. */
interface OldPiece {
    val length: Long
    /** Copia in [b] i [n] byte da [at] in poi. */
    fun read(at: Long, b: ByteArray, n: Int)

    class InMemory(private val data: ByteArray) : OldPiece {
        override val length get() = data.size.toLong()
        override fun read(at: Long, b: ByteArray, n: Int) { data.copyInto(b, 0, at.toInt(), at.toInt() + n) }
    }

    class InFile(private val f: RandomAccessFile) : OldPiece {
        override val length get() = f.length()
        override fun read(at: Long, b: ByteArray, n: Int) { f.seek(at); f.readFully(b, 0, n) }
    }
}

/** Che cosa è un pezzo di mappa. I numeri sono quelli scritti nei file. */
enum class PieceKind(val code: Int) { ROADS(1), TILE(2), LIGHTS(3) }

/** Un pezzo della mappa: strade per il calcolo ([key]: livello + numero * 8), riquadro da disegnare ([key]: vedi [tile]) o semafori. */
data class PieceId(val kind: PieceKind, val key: Long) {
    companion object {
        val LIGHTS = PieceId(PieceKind.LIGHTS, 0)
        fun tile(z: Int, x: Int, y: Int) = PieceId(PieceKind.TILE, z.toLong() shl 58 or (x.toLong() shl 29) or y.toLong())
    }
}

/**
 * Un file scaricato: pezzi interi, o differenze da un giorno all'altro. Lo scrive scripts/mappa/pacchi.py, dove c'è anche il formato.
 *
 * I pezzi grandi sono di decine di megabyte: si leggono e si scrivono a poco a poco, mai tutti in memoria.
 */
class MapPack(val file: File) {
    enum class How { WHOLE, PATCH, GONE }

    /** Dove sta un pezzo nel file e cosa farne. [before] e [after] sono le impronte del contenuto, zero se non c'è. */
    inner class Entry(val id: PieceId, val how: How, val border: Boolean, val before: Long, val after: Long, val size: Int, private val at: Long, private val length: Int) {
        /** Scrive in [out] il contenuto nuovo, partendo da [old] se è una differenza. Alla fine l'impronta deve essere quella giusta. */
        fun write(old: OldPiece?, out: OutputStream) {
            val sum = Sum(out)
            RandomAccessFile(file, "r").use { f ->
                when (how) {
                    How.GONE -> throw BadMapFile("pezzo da togliere, non da scrivere")
                    How.WHOLE -> inflated(f, at, length).use { it.copyTo(sum, CHUNK) }
                    How.PATCH -> patch(f, old ?: throw BadMapFile("manca il pezzo vecchio"), sum)
                }
            }
            if (sum.count != size.toLong() || sum.mark() != after) throw BadMapFile("${file.name}: il pezzo $id è venuto diverso")
        }

        private fun patch(f: RandomAccessFile, old: OldPiece, out: OutputStream) {
            var at = at
            val end = at + length
            val parts = List(3) {
                f.seek(at)
                val n = Integer.reverseBytes(f.readInt())
                if (n < 0 || at + 4 + n > end) throw BadMapFile("${file.name}: differenza rovinata")
                (at + 4 to n).also { at += 4 + n }
            }
            // Le tre parti si leggono insieme, quindi ognuna ha il suo file aperto.
            open(parts[0]).use { control -> open(parts[1]).use { diff -> open(parts[2]).use { extra ->
                val triple = ByteArray(12)
                val a = ByteArray(CHUNK)
                val b = ByteArray(CHUNK)
                var from = 0L
                val size = old.length
                while (control.readSome(triple)) {
                    val n = ByteBuffer.wrap(triple).order(ByteOrder.LITTLE_ENDIAN)
                    val add = n.int
                    val copy = n.int
                    val seek = n.int
                    if (add < 0 || copy < 0 || from < 0 || from + add > size) throw BadMapFile("${file.name}: differenza fuori dal pezzo vecchio")
                    var left = add
                    while (left > 0) {
                        val k = minOf(left, CHUNK)
                        old.read(from + add - left, a, k)
                        diff.fill(b, k)
                        for (i in 0 until k) a[i] = (a[i] + b[i]).toByte()
                        out.write(a, 0, k)
                        left -= k
                    }
                    left = copy
                    while (left > 0) {
                        val k = minOf(left, CHUNK)
                        extra.fill(b, k)
                        out.write(b, 0, k)
                        left -= k
                    }
                    from += add.toLong() + seek
                }
            } } }
        }

        private fun open(part: Pair<Long, Int>): InputStream = RandomAccessFile(file, "r").let { f ->
            object : java.io.FilterInputStream(inflated(f, part.first, part.second)) {
                override fun close() { super.close(); f.close() }
            }
        }
    }

    /** L'elenco dei pezzi, senza leggerne il contenuto. */
    fun entries(): List<Entry> {
        val out = ArrayList<Entry>()
        RandomAccessFile(file, "r").use { f ->
            val length = f.length()
            val head = ByteArray(HEAD)
            try {
                f.readFully(head, 0, 4)
                if (String(head, 0, 4, Charsets.US_ASCII) != "MMN1") throw BadMapFile("${file.name}: non è un file della mappa")
                while (true) {
                    f.readFully(head)
                    val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                    val kind = b.get().toInt()
                    val how = b.get().toInt()
                    val border = b.get().toInt() != 0
                    b.get()
                    if (kind == 0) return out
                    val key = b.long
                    // Le impronte sono byte, non numeri: si leggono nell'ordine in cui sono scritte.
                    b.order(ByteOrder.BIG_ENDIAN)
                    val before = b.long
                    val after = b.long
                    b.order(ByteOrder.LITTLE_ENDIAN)
                    val size = b.int
                    val n = b.int
                    val at = f.filePointer
                    val k = PieceKind.values().firstOrNull { it.code == kind }
                    if (k == null || how !in How.values().indices || size < 0 || n < 0 || at + n > length) throw BadMapFile("${file.name}: elenco rovinato")
                    out.add(Entry(PieceId(k, key), How.values()[how], border, before, after, size, at, n))
                    f.seek(at + n)
                }
            } catch (e: EOFException) {
                throw BadMapFile("${file.name}: finisce prima del dovuto")
            }
        }
    }

    /** Passa avanti quello che riceve e intanto ne fa l'impronta. */
    private class Sum(private val out: OutputStream) : OutputStream() {
        private val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
            private set
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            digest.update(b, off, len)
            count += len
            out.write(b, off, len)
        }
        fun mark() = ByteBuffer.wrap(digest.digest()).long
    }

    companion object {
        private const val HEAD = 36
        private const val CHUNK = 1 shl 16

        /** L'impronta di un file: l'inizio del suo SHA-256. Zero se non c'è. */
        fun mark(file: File): Long = if (!file.exists()) 0 else ByteBuffer.wrap(sha256(file)).long

        fun mark(data: ByteArray?): Long = if (data == null) 0 else ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(data)).long

        fun sha256(file: File): ByteArray {
            val d = MessageDigest.getInstance("SHA-256")
            val b = ByteArray(CHUNK)
            file.inputStream().use { s ->
                while (true) {
                    val n = s.read(b)
                    if (n < 0) break
                    d.update(b, 0, n)
                }
            }
            return d.digest()
        }

        private fun inflated(f: RandomAccessFile, at: Long, length: Int): InputStream {
            f.seek(at)
            var left = length
            val raw = object : InputStream() {
                override fun read(): Int = if (left <= 0) -1 else f.read().also { left-- }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (left <= 0) return -1
                    val n = f.read(b, off, minOf(len, left))
                    if (n > 0) left -= n
                    return n
                }
            }
            val inflater = Inflater()
            return object : InflaterInputStream(raw, inflater, 1 shl 14) {
                // La memoria dell'Inflater è fuori da quella di Java: con migliaia di pezzi non si può aspettare che la liberi da solo.
                override fun close() { super.close(); inflater.end() }
            }
        }

        private fun InputStream.fill(b: ByteArray, n: Int) {
            var done = 0
            while (done < n) {
                val k = read(b, done, n - done)
                if (k < 0) throw BadMapFile("differenza troppo corta")
                done += k
            }
        }

        /** Riempie [b], o dà false se era già finito. */
        private fun InputStream.readSome(b: ByteArray): Boolean {
            val first = read(b, 0, b.size)
            if (first < 0) return false
            var done = first
            while (done < b.size) {
                val k = read(b, done, b.size - done)
                if (k < 0) throw BadMapFile("differenza troppo corta")
                done += k
            }
            return true
        }
    }
}
