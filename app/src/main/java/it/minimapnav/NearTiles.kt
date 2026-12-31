package it.minimapnav

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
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
 * Restano anche in [dir], così un secondo viaggio nello stesso posto non li riscarica. [fetch] scarica un indirizzo (codice, contenuto): con il
 * codice [HALF] il riquadro è a metà, perché manca il pezzo oltre il confine. Si usa intanto che si richiede, e su disco non ci va mai.
 */
class NearTiles(private val dir: File, private val sourceUrl: String, private val fetch: (String) -> Pair<Int, ByteArray> = ::download) {
    private val loaded: MutableMap<TileId, RoadTile> = ConcurrentHashMap()
    private val asked: MutableSet<TileId> = ConcurrentHashMap.newKeySet()
    private val halves: MutableSet<TileId> = ConcurrentHashMap.newKeySet()
    /** Quando riprovare i riquadri non arrivati, in millisecondi. */
    private val retryAt: MutableMap<TileId, Long> = ConcurrentHashMap()
    /** I riquadri su disco si leggono a parte: con la rete bloccata non devono aspettare quelli da scaricare. */
    private val disk = workers(1)
    private val network = workers(3)
    /** Che cosa serve a ciascuno di quelli che li usano: il telefono e il display guardano lo stesso posto, ma non per forza gli stessi riquadri. */
    private val wants: MutableMap<String, Set<TileId>> = ConcurrentHashMap()
    private val known = File(dir, "indirizzo.txt")
    @Volatile private var address: String? = null
    private var noAddressUntil = Long.MIN_VALUE
    /** Quante volte di fila il server ha risposto con un errore, e fino a quando lasciarlo in pace. */
    private var refusals = 0
    @Volatile private var pausedUntil = Long.MIN_VALUE

    init { begin() }

    private fun begin() {
        disk.execute {
            // Vale subito l'indirizzo dell'ultima volta. Se intanto i dati sono cambiati, quello nuovo serve dal prossimo avvio: così
            // riquadri vicini sono sempre della stessa data e le strade si agganciano.
            address = try { if (known.exists()) known.readText() else null } catch (e: IOException) { null }
            if (address != null) network.execute { askAddress()?.let { if (it != address) save(known, it.toByteArray()) } }
        }
    }

    private fun wanted(t: TileId) = wants.values.any { t in it }

    /**
     * Chiede per [who] i riquadri [tiles], i più urgenti per primi, e lascia andare quelli che non servono più a nessuno. Chi non ne ha più bisogno manda un elenco
     * vuoto. Si può chiamare da ogni thread.
     */
    @Synchronized
    fun want(tiles: Collection<TileId>, who: String = PHONE) {
        if (tiles.isEmpty()) {
            if (wants.remove(who) == null || wants.isNotEmpty()) return
            // Non li usa più nessuno: come alla chiusura dell'app. Chi tornerà troverà i dati nuovi, se nel frattempo sono cambiati.
            loaded.clear()
            halves.clear()
            retryAt.clear()
            return begin()
        }
        wants[who] = tiles.toSet()
        if (loaded.size > KEEP) {
            loaded.keys.retainAll(::wanted)
            halves.retainAll(::wanted)
        }
        val now = now()
        for (t in tiles) {
            if (t in loaded && t !in halves || (retryAt[t] ?: Long.MIN_VALUE) > now || !asked.add(t)) continue
            disk.execute {
                val tile = address?.let { fromDisk(t, file(t, it)) }
                if (tile != null) arrived(t, tile) else network.execute {
                    // Nel frattempo l'auto può essere andata altrove.
                    if (!wanted(t)) asked.remove(t)
                    else arrived(t, try { fromNetwork(t) } catch (e: Exception) { if (t in loaded) null else fromOldData(t) })
                }
            }
        }
    }

    @Synchronized
    private fun arrived(t: TileId, tile: RoadTile?) {
        if (wants.isEmpty()) {
            asked.remove(t)
            return
        }
        if (tile != null) loaded[t] = tile
        if (tile == null || t in halves) retryAt[t] = now() + RETRY_MS else retryAt.remove(t)
        asked.remove(t)
    }

    /** I riquadri già arrivati tra [tiles]. */
    fun get(tiles: Collection<TileId>): Map<TileId, RoadTile> = tiles.mapNotNull { t -> loaded[t]?.let { t to it } }.toMap()

    /** Il contenuto di un riquadro già arrivato, com'è su disco: acqua e verde [RoadTile] non li tiene. Legge il disco: mai dal thread che disegna. */
    fun raw(t: TileId): ByteArray? = (address?.let { listOf(folder(it)) }.orEmpty() + others(address)).firstNotNullOfOrNull { f ->
        try { File(f, name(t)).takeIf { it.exists() }?.readBytes() } catch (e: IOException) { null }
    }

    /** true se di [tiles] ne è arrivato almeno uno e gli altri sono arrivati o non si riesce ad averli. */
    fun ready(tiles: Collection<TileId>): Boolean = tiles.any { it in loaded } && tiles.all { it in loaded || it in retryAt }

    fun close() {
        disk.shutdownNow()
        network.shutdownNow()
    }

    /** L'indirizzo contiene la data dei dati: a dati nuovi la cartella cambia. */
    private fun folder(address: String) = File(dir, address.hashCode().toUInt().toString(16))

    private fun name(t: TileId) = "${t.first}-${t.second}.pbf"

    private fun file(t: TileId, address: String) = File(folder(address), name(t))

    private fun fromDisk(t: TileId, file: File): RoadTile? {
        if (!file.exists()) return null
        return try { read(file.readBytes(), t) } catch (e: Exception) { file.delete(); null }
    }

    /** null se c'è ancora solo la metà che si aveva già: chi la usa non deve rifare i conti. */
    private fun fromNetwork(t: TileId): RoadTile? {
        if (now() < pausedUntil) throw IOException("il server ha chiesto una pausa")
        val a = address ?: firstAddress()
        val (code, body) = fetch(a.replace("{z}", "14").replace("{x}", "${t.first}").replace("{y}", "${t.second}"))
        // I dati di questa data non ci sono più: alla prossima richiesta si chiede l'indirizzo nuovo.
        if (code == 404) address = null
        answered(code)
        if (code == HALF) return if (t in halves && t in loaded) null else read(body, t).also { halves.add(t) }
        if (code != 200 && code != 204) throw IOException("HTTP $code")
        return read(body, t).also {
            halves.remove(t)
            save(file(t, a), body)
            others(a).forEach { it.deleteRecursively() }
        }
    }

    /** A ogni errore del server l'attesa raddoppia, fino a un minuto: OpenFreeMap è gratuito e non va martellato. */
    @Synchronized
    private fun answered(code: Int) {
        if (code != 429 && code < 500) { refusals = 0; return }
        if (now() < pausedUntil) return
        pausedUntil = now() + minOf(RETRY_MS shl refusals, MAX_PAUSE_MS)
        if (refusals < 10) refusals++
    }

    /** Dati nuovi ma niente rete: meglio il riquadro di prima che nessuno. Quelli vecchi si buttano quando arriva il primo nuovo. */
    private fun fromOldData(t: TileId): RoadTile? =
        address?.let { others(it) }.orEmpty().firstNotNullOfOrNull { fromDisk(t, File(it, name(t))) }

    /** Le cartelle dei riquadri di altre date. */
    private fun others(address: String?): List<File> = dir.listFiles { f -> f.isDirectory && (address == null || f != folder(address)) }.orEmpty().toList()

    private fun read(body: ByteArray, t: TileId) = if (body.isEmpty()) RoadTile.EMPTY else RoadTile.read(body, t.first, t.second)

    /** Senza un indirizzo salvato bisogna aspettarlo. Se non arriva, per un po' non lo richiedono anche tutti gli altri riquadri in coda. */
    @Synchronized
    private fun firstAddress(): String {
        address?.let { return it }
        if (now() < maxOf(noAddressUntil, pausedUntil)) throw IOException("indirizzo dei riquadri non disponibile")
        val a = askAddress()
        if (a == null) {
            noAddressUntil = now() + RETRY_MS
            throw IOException("indirizzo dei riquadri non disponibile")
        }
        save(known, a.toByteArray())
        address = a
        return a
    }

    /** Dove stanno i riquadri: lo dice OpenFreeMap, e cambia a ogni aggiornamento dei dati. */
    private fun askAddress(): String? = try {
        val (code, body) = fetch(sourceUrl)
        answered(code)
        if (code == 200) JSONObject(String(RoadTile.unzip(body))).getJSONArray("tiles").getString(0) else null
    } catch (e: Exception) { null }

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
        /** "Contenuto parziale". */
        const val HALF = 206
        /** Chi usa i riquadri. */
        const val PHONE = "telefono"
        const val DISPLAY = "display"
        private const val RETRY_MS = 5_000L
        private const val MAX_PAUSE_MS = 60_000L
        /** Quanti riquadri tenere in memoria prima di lasciare andare quelli lontani, e quanti file (circa 200 KB l'uno in città). */
        private const val KEEP = 40
        private const val MAX_FILES = 400

        /** Dopo la chiusura i lavori nuovi si scartano: uno già partito può ancora chiederne un altro, e un rifiuto chiuderebbe l'app. */
        private fun workers(n: Int) =
            ThreadPoolExecutor(n, n, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadPoolExecutor.DiscardPolicy())

        fun download(url: String): Pair<Int, ByteArray> = download(url, 15_000, 30_000)

        /** Scarica [url], aspettando il collegamento al massimo [connectMs] e ogni pezzo al massimo [readMs]. */
        fun download(url: String, connectMs: Int, readMs: Int): Pair<Int, ByteArray> {
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("User-Agent", "MinimapNavigator (Android)")
            // Compresso pesa un terzo, e resta compresso anche su disco: lo apre chi lo legge.
            c.setRequestProperty("Accept-Encoding", "gzip")
            c.connectTimeout = connectMs
            c.readTimeout = readMs
            try {
                val code = c.responseCode
                return code to if (code == 200) c.inputStream.use { it.readBytes() } else ByteArray(0)
            } finally {
                c.disconnect()
            }
        }
    }
}
