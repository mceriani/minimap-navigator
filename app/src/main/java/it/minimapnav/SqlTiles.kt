package it.minimapnav

import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** I riquadri in un database: sono centinaia di migliaia, e file così piccoli e numerosi occuperebbero il doppio. Dentro sono compressi. */
class SqlTiles(file: File) : TileShelf {
    // Con il registro a parte (WAL) la mappa si continua a leggere mentre l'aggiornamento scrive.
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).apply {
        execSQL("CREATE TABLE IF NOT EXISTS tiles (id INTEGER PRIMARY KEY, border INTEGER NOT NULL, data BLOB NOT NULL)")
    }

    // Le versioni sono date, "20261224": stanno nel numero che SQLite tiene apposta, e cambiano insieme ai riquadri.
    override val version: String get() = db.version.let { if (it == 0) "" else it.toString() }

    override fun get(key: Long): ByteArray? = db.rawQuery("SELECT data FROM tiles WHERE id = $key", null).use { c ->
        if (c.moveToFirst()) InflaterInputStream(c.getBlob(0).inputStream()).use { it.readBytes() } else null
    }

    override fun border(key: Long): Boolean? = db.rawQuery("SELECT border FROM tiles WHERE id = $key", null).use { c -> if (c.moveToFirst()) c.getInt(0) != 0 else null }

    override fun edit(version: String?, work: (TileShelf.Editor) -> Unit) {
        db.beginTransactionNonExclusive()
        try {
            db.compileStatement("INSERT OR REPLACE INTO tiles VALUES (?, ?, ?)").use { put ->
                db.compileStatement("DELETE FROM tiles WHERE id = ?").use { remove ->
                    work(object : TileShelf.Editor {
                        override fun put(key: Long, border: Boolean, data: ByteArray) {
                            put.bindLong(1, key)
                            put.bindLong(2, if (border) 1 else 0)
                            put.bindBlob(3, deflate(data))
                            put.executeInsert()
                        }
                        override fun remove(key: Long) {
                            remove.bindLong(1, key)
                            remove.executeUpdateDelete()
                        }
                    })
                }
            }
            if (version != null) db.version = version.toInt()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // Senza questo il registro resterebbe grande quanto tutto quello che è cambiato.
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    }

    override fun close() = db.close()

    companion object {
        fun deflate(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val deflater = Deflater(6)
            DeflaterOutputStream(out, deflater).use { it.write(data) }
            deflater.end()
            return out.toByteArray()
        }
    }
}
