package it.minimapnav

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Un riquadro di zoom 14: colonna e riga. */
typealias TileId = Pair<Int, Int>

/**
 * I riquadri di zoom 14 attorno all'auto e alla fine del viaggio, letti dall'app per conto suo.
 *
 * Chiederli a MapLibre non basta: ha solo quelli sullo schermo, e in più le copie di zoom più bassi scaricate in anticipo. Ogni strada
 * c'era più volte, spostata di qualche metro: il percorso faceva gobbe nelle svolte e le uscite delle rotonde si contavano due volte.
 *
 * Restano anche in [dir], così un secondo viaggio nello stesso posto non li riscarica. [fetch] scarica un indirizzo (codice, contenuto).
 */
class NearTiles(private val dir: File, private val sourceUrl: String, private val fetch: (String) -> Pair<Int, ByteArray> = ::download) {
    private val loaded: MutableMap<TileId, RoadTile> = ConcurrentHashMap()
    private val asked: MutableSet<TileId> = ConcurrentHashMap.newKeySet()
    /** Quando riprovare i riquadri non arrivati, in millisecondi. */
    private val retryAt: MutableMap<TileId, Long> = ConcurrentHashMap()
    private val pool = Executors.newFixedThreadPool(3)
    @Volatile private var wanted: Set<TileId> = emptySet()
    @Volatile private var template: String? = null

    /** Chiede i riquadri [tiles], i più urgenti per primi, e lascia andare quelli lontani da tutti questi. */
    fun want(tiles: Collection<TileId>) {
        wanted = tiles.toSet()
        if (loaded.size > KEEP) loaded.keys.retainAll { it in wanted }
        val now = now()
        for (t in tiles) {
            if (t in loaded || (retryAt[t] ?: Long.MIN_VALUE) > now || !asked.add(t)) continue
            pool.execute {
                // Nel frattempo l'auto può essere andata altrove.
                if (t in wanted) {
                    val tile = try { read(t) } catch (e: Exception) { null }
                    if (tile != null) { loaded[t] = tile; retryAt.remove(t) } else retryAt[t] = now() + RETRY_MS
                }
                asked.remove(t)
            }
        }
    }

    /** I riquadri già arrivati tra [tiles]. */
    fun get(tiles: Collection<TileId>): Map<TileId, RoadTile> = tiles.mapNotNull { t -> loaded[t]?.let { t to it } }.toMap()

    /** true se di [tiles] ne è arrivato almeno uno e gli altri sono arrivati o non si riesce ad averli. */
    fun ready(tiles: Collection<TileId>): Boolean = tiles.any { it in loaded } && tiles.all { it in loaded || it in retryAt }

    fun close() {
        pool.shutdownNow()
    }

    private fun read(t: TileId): RoadTile {
        val address = address()
        val url = address.replace("{z}", "14").replace("{x}", "${t.first}").replace("{y}", "${t.second}")
        // L'indirizzo contiene la data dei dati: a dati nuovi la cartella cambia, e i riquadri vecchi si buttano.
        val file = File(File(dir, address.hashCode().toUInt().toString(16)), "${t.first}-${t.second}.pbf")
        if (file.exists()) try { return RoadTile.read(file.readBytes(), t.first, t.second) } catch (e: Exception) { file.delete() }
        val (code, body) = fetch(url)
        if (code == 404) template = null
        if (code != 200 && code != 204) throw IOException("HTTP $code")
        val tile = if (body.isEmpty()) RoadTile.EMPTY else RoadTile.read(body, t.first, t.second)
        save(file, body)
        return tile
    }

    /** Dove stanno i riquadri: lo dice OpenFreeMap, e cambia a ogni aggiornamento dei dati. Senza rete vale l'ultimo saputo. */
    @Synchronized
    private fun address(): String {
        template?.let { return it }
        val known = File(dir, "indirizzo.txt")
        val fresh = try {
            val (code, body) = fetch(sourceUrl)
            if (code == 200) JSONObject(String(RoadTile.unzip(body))).getJSONArray("tiles").getString(0) else null
        } catch (e: Exception) { null }
        if (fresh == null) {
            // Non lo fisso: alla prossima richiesta riprovo a chiederlo.
            if (known.exists()) return known.readText()
            throw IOException("indirizzo dei riquadri non disponibile")
        }
        if (!known.exists() || known.readText() != fresh) {
            dir.deleteRecursively()
            save(known, fresh.toByteArray())
        }
        template = fresh
        return fresh
    }

    /** Scrive prima in un file a parte, così uno interrotto a metà non resta mai con il nome buono. */
    private fun save(file: File, body: ByteArray) {
        try {
            val folder = file.parentFile ?: return
            folder.mkdirs()
            val part = File(folder, "${file.name}.${Thread.currentThread().id}")
            part.writeBytes(body)
            if (!part.renameTo(file)) part.delete()
            val all = folder.listFiles { f -> f.name.endsWith(".pbf") } ?: return
            if (all.size > MAX_FILES) all.sortedBy { it.lastModified() }.take(all.size - MAX_FILES * 3 / 4).forEach { it.delete() }
        } catch (e: IOException) {
            // Memoria piena: si va avanti senza tenerli.
        }
    }

    private fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    companion object {
        private const val RETRY_MS = 5_000L
        /** Quanti riquadri tenere in memoria prima di lasciare andare quelli lontani, e quanti file (circa 200 KB l'uno in città). */
        private const val KEEP = 40
        private const val MAX_FILES = 400

        private fun download(url: String): Pair<Int, ByteArray> {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", "MinimapNavigator (Android)")
            // Compresso pesa un terzo, e resta compresso anche su disco: lo apre chi lo legge.
            c.setRequestProperty("Accept-Encoding", "gzip")
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            try {
                val code = c.responseCode
                return code to if (code == 200) c.inputStream.use { it.readBytes() } else ByteArray(0)
            } finally {
                c.disconnect()
            }
        }
    }
}
