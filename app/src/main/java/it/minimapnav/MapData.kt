package it.minimapnav

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Dove stanno i riquadri da disegnare. Il contenuto si dà e si prende sempre non compresso. */
interface TileShelf : Closeable {
    /** La versione di tutti i riquadri insieme, vuota se non è ancora stata scritta. */
    val version: String
    fun get(key: Long): ByteArray?
    /** true se di là dal confine il riquadro è vuoto, null se il riquadro non c'è. */
    fun border(key: Long): Boolean?
    /** Cambia più riquadri e, se non è null, la [version]: tutto o niente. Se [work] fallisce non resta niente di quello che ha fatto. */
    fun edit(version: String?, work: (Editor) -> Unit)

    interface Editor {
        fun put(key: Long, border: Boolean, data: ByteArray)
        fun remove(key: Long)
    }
}

/**
 * La mappa sul telefono: le strade per calcolare i percorsi, i riquadri da disegnare e i semafori.
 *
 * Quella in uso non si tocca mai mentre se ne prepara un'altra. Le strade nuove si scrivono in una cartella accanto, e solo quando è finita
 * [Live] passa a quella, in un colpo solo: pezzi di versioni diverse non funzionano insieme, perché ognuno conta sui numeri degli altri.
 *
 *   stato.json        quale mappa è in uso
 *   strade-VERSIONE/  i pezzi di Valhalla e semafori.bin
 *   riquadri-N.db     i riquadri
 *   arrivo/           una mappa intera scaricata a zone, finché non è completa. Intanto serve se manca la rete
 *   scaricati/        i file appena scaricati
 */
class MapData(val dir: File, private val free: () -> Long = { dir.usableSpace }, private val shelf: (File) -> TileShelf) : Closeable {
    /** Una mappa che si può usare. [zones] sono le zone che ci sono già, null se c'è tutta l'Italia. */
    inner class Live internal constructor(val version: String, val data: String, val roads: File, val tiles: TileShelf, val zones: Set<Pair<Int, Int>>?, private val missing: Set<Pair<Int, Int>>) {
        val whole get() = zones == null

        /** true se vicino a [p] passa il confine: di là la mappa è vuota. Null se in quel posto qui non c'è niente. */
        fun border(p: LL): Boolean? {
            val near = Geo.tile(p).let { (x, y) -> (-1..1).flatMap { dx -> (-1..1).map { dy -> tiles.border(PieceId.tile(14, x + dx, y + dy).key) } } }
            // I posti senza niente da disegnare, come il mare, non hanno riquadri: per questo si guarda anche lì attorno.
            return if (near.all { it == null }) null else near.any { it == true }
        }

        /** Si può partire da [p] o arrivarci: ci sono anche le strade piccole lì attorno. Le grandi ci sono sempre. */
        fun covers(p: LL): Boolean = border(p) != null &&
            listOf(-AROUND to -AROUND, -AROUND to AROUND, AROUND to -AROUND, AROUND to AROUND).none { (a, b) -> MapZone.cell(LL(p.lat + a, p.lon + b)) in missing }
    }

    private val lock = ReentrantReadWriteLock()
    private val state = File(dir, "stato.json")
    val downloads = File(dir, "scaricati")
    private val arriving = File(dir, "arrivo")
    private var live: Live? = null
    private var partial: Live? = null
    /** In un pezzo della mappa in uso c'è qualcosa di diverso da quello che dovrebbe: le differenze non bastano, va scaricata di nuovo. */
    @Volatile var broken = false
        private set

    init {
        dir.mkdirs()
        // Se l'ultima volta il telefono si è spento sul più bello, si riparte dalla mappa scritta in stato.json: tutto il resto è avanzato.
        lock.write {
            finishArrival()
            openLive()
            openPartial()
        }
        tidy()
    }

    /** Usa la mappa migliore che c'è: quella completa, o quella in arrivo. Finché [use] non finisce, i suoi file non spariscono. */
    fun <T> withMap(use: (Live?) -> T): T = lock.read { use(live ?: partial) }

    val version: String? get() = lock.read { live?.version }

    private fun openLive() {
        val o = read(state) ?: return
        val roads = File(dir, o.optString("strade"))
        val tiles = File(dir, o.optString("riquadri"))
        if (!roads.isDirectory || !tiles.exists()) return
        broken = o.optBoolean("guasta")
        live = Live(o.getString("versione"), o.optString("dati"), roads, shelf(tiles), null, emptySet())
    }

    // --- Una mappa intera, zona per zona ---

    /** La versione della mappa in arrivo, null se non ce n'è una. */
    fun arrivingVersion(): String? = read(File(arriving, "stato.json"))?.optString("versione")

    /** I file delle zone già aperte. */
    fun arrivedZones(): Set<String> = names(read(File(arriving, "stato.json")))

    private fun names(o: JSONObject?): Set<String> = o?.optJSONArray("zone")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty().toSet()

    /** Comincia una mappa intera, buttando via una in arrivo di un'altra versione. */
    fun startArrival(base: MapBase) {
        if (arrivingVersion() == base.version) return
        lock.write {
            partial?.tiles?.close()
            partial = null
        }
        arriving.deleteRecursively()
        File(arriving, "strade").mkdirs()
        val cells = base.zones.mapNotNull { z -> z.cell?.let { JSONArray().put(it.first).put(it.second).put(z.name) } }
        write(File(arriving, "stato.json"), JSONObject().put("versione", base.version).put("zone", JSONArray()).put("celle", JSONArray(cells)))
        lock.write { openPartial() }
    }

    /** Apre la zona [name], scaricata in [pack]. Rifarla da capo non fa danni. */
    fun addZone(name: String, pack: MapPack, stop: () -> Unit) {
        val roads = File(arriving, "strade")
        val entries = pack.entries()
        for (e in entries) if (e.id.kind != PieceKind.TILE) {
            stop()
            val f = place(roads, e.id)
            store(f) { out -> e.write(null, out) }
        }
        val tiles = lock.read { partial ?: throw IOException("nessuna mappa in arrivo") }.tiles
        tiles.edit(null) { edit ->
            for (e in entries) if (e.id.kind == PieceKind.TILE) {
                stop()
                edit.put(e.id.key, e.border, bytes { e.write(null, it) })
            }
        }
        val o = read(File(arriving, "stato.json")) ?: throw IOException("nessuna mappa in arrivo")
        o.put("zone", JSONArray((names(o) + name).toList()))
        write(File(arriving, "stato.json"), o)
        lock.write { openPartial() }
    }

    /** Tutte le zone ci sono: la mappa in arrivo diventa quella in uso. [data]: di quando sono i dati. */
    fun endArrival(data: String) {
        val o = read(File(arriving, "stato.json")) ?: return
        val version = o.getString("versione")
        lock.write {
            partial?.tiles?.edit(version) {}
            var n = 1
            while (File(dir, "riquadri-$n.db").exists() || File(dir, "strade-$version-$n").exists()) n++
            // I nomi si scelgono una volta sola: se il telefono si spegne qui in mezzo, all'avvio si finisce il lavoro.
            write(File(arriving, "stato.json"), o.put("pronta", JSONObject().put("strade", "strade-$version-$n").put("riquadri", "riquadri-$n.db").put("versione", version).put("dati", data)))
            live?.tiles?.close()
            live = null
            finishArrival()
            openLive()
        }
        tidy()
    }

    private fun finishArrival() {
        val ready = read(File(arriving, "stato.json"))?.optJSONObject("pronta") ?: return
        partial?.tiles?.close()
        partial = null
        // Il database chiuso è un file solo: i suoi file di passaggio, se ci sono ancora, vanno con lui.
        for ((from, to) in listOf("strade" to ready.getString("strade"), "riquadri.db" to ready.getString("riquadri"),
            "riquadri.db-wal" to ready.getString("riquadri") + "-wal", "riquadri.db-shm" to ready.getString("riquadri") + "-shm")) {
            val f = File(arriving, from)
            if (f.exists() && !f.renameTo(File(dir, to))) throw IOException("non riesco a spostare $from")
        }
        write(state, ready)
        arriving.deleteRecursively()
        broken = false
    }

    private fun openPartial() {
        val o = read(File(arriving, "stato.json")) ?: return
        val done = names(o)
        val cells = o.optJSONArray("celle")?.let { a -> List(a.length()) { a.getJSONArray(it) } }.orEmpty().associate { (it.getInt(0) to it.getInt(1)) to it.getString(2) }
        val here = cells.filterValues { it in done }.keys
        val tiles = partial?.tiles ?: shelf(File(arriving, "riquadri.db"))
        // Senza le strade grandi, che stanno nella zona comune, non si calcola niente: è come se mancasse tutto.
        val common = done.any { it !in cells.values }
        partial = Live(o.getString("versione"), "", File(arriving, "strade"), tiles, here, if (common) cells.keys - here else ALL)
    }

    // --- Le differenze ---

    /** Porta la mappa in uso a [version], applicando i file [packs] uno dopo l'altro. Se si ferma a metà, la mappa di prima è ancora intera. */
    fun advance(days: List<Pair<MapDay, MapPack>>, version: String, data: String, stop: () -> Unit) {
        val from = lock.read { live } ?: throw IOException("nessuna mappa in uso")
        try {
            val chains = LinkedHashMap<PieceId, ArrayList<MapPack.Entry>>()
            // I riquadri possono essere già più avanti delle strade, se l'ultima volta ci si è fermati tra gli uni e le altre.
            for ((day, pack) in days) for (e in pack.entries())
                if (e.id.kind != PieceKind.TILE || day.to > from.tiles.version) chains.getOrPut(e.id) { ArrayList() }.add(e)
            val roads = File(dir, "strade-$version$UNFINISHED")
            val needed = size(from.roads) + chains.filterKeys { it.kind == PieceKind.TILE }.values.sumOf { it.last().size.toLong() } / 2
            room(needed - size(roads))
            tiles(from.tiles, version, chains, stop)
            roads(from.roads, roads, chains, stop)
            val done = File(dir, "strade-$version")
            // Se c'è già, è avanzata da una volta in cui il telefono si è spento prima di cominciare a usarla.
            done.deleteRecursively()
            if (!roads.renameTo(done)) throw IOException("non riesco a spostare le strade")
            lock.write {
                val o = read(state) ?: throw IOException("manca stato.json")
                write(state, o.put("strade", done.name).put("versione", version).put("dati", data))
                live = Live(version, data, done, from.tiles, null, emptySet())
            }
        } catch (e: BadMapFile) {
            // I file scaricati erano giusti, lo dice la loro impronta: allora è rovinata la mappa che c'era.
            markBroken()
            throw e
        }
        tidy()
    }

    private fun tiles(tiles: TileShelf, version: String, chains: Map<PieceId, List<MapPack.Entry>>, stop: () -> Unit) {
        if (tiles.version >= version) return
        tiles.edit(version) { edit ->
            for ((id, chain) in chains) if (id.kind == PieceKind.TILE) {
                stop()
                if (chain.last().how == MapPack.How.GONE) { edit.remove(id.key); continue }
                // Tutto in memoria: un riquadro è al massimo di qualche centinaio di KB.
                val first = chain.indexOfLast { it.how == MapPack.How.WHOLE }
                var now = if (first >= 0) null else tiles.get(id.key) ?: throw BadMapFile("manca il riquadro $id")
                for (e in chain.drop(maxOf(first, 0))) now = now.let { old -> bytes { e.write(old?.let(OldPiece::InMemory), it) } }
                edit.put(id.key, chain.last().border, now!!)
            }
        }
    }

    private fun roads(from: File, to: File, chains: Map<PieceId, List<MapPack.Entry>>, stop: () -> Unit) {
        val changed = chains.filterKeys { it.kind != PieceKind.TILE }.mapKeys { (id, _) -> place(to, id) }
        val old = from.walkTopDown().filter { it.isFile && !it.name.endsWith(UNFINISHED) }.map { it.relativeTo(from).path }.toList()
        for (f in changed.keys + old.map { File(to, it) }) {
            stop()
            val source = File(from, f.relativeTo(to).path)
            val chain = changed[f]
            if (chain == null) {
                if (f.length() != source.length() || !f.exists()) store(f) { out -> source.inputStream().use { it.copyTo(out, 1 shl 16) } }
                continue
            }
            val last = chain.last()
            // Se ci si era fermati a metà, quelli già fatti non si rifanno.
            if (last.how == MapPack.How.GONE || f.exists() && MapPack.mark(f) == last.after) continue
            val steps = chain.drop(maxOf(chain.indexOfLast { it.how == MapPack.How.WHOLE }, 0))
            if (steps[0].how != MapPack.How.WHOLE && !source.exists()) throw BadMapFile("manca il pezzo ${steps[0].id}")
            // Dopo tanti giorni fermi i passaggi sono molti: quelli in mezzo restano in memoria, o i pezzi più grandi in due file che si alternano.
            // Scriverli tutti vorrebbe dire riscrivere giga di strade per ogni giorno saltato.
            val memory = steps.all { it.size < IN_MEMORY }
            var held: ByteArray? = null
            var at = source
            steps.forEachIndexed { i, e ->
                val write = { out: OutputStream ->
                    when {
                        e.how == MapPack.How.WHOLE -> e.write(null, out)
                        held != null -> e.write(OldPiece.InMemory(held!!), out)
                        else -> RandomAccessFile(at, "r").use { e.write(OldPiece.InFile(it), out) }
                    }
                }
                when {
                    i == steps.lastIndex -> store(f, write)
                    memory -> held = bytes(write)
                    else -> File(dir, "passaggio-${i % 2}$UNFINISHED").also { t -> t.outputStream().buffered().use(write); at = t }
                }
            }
        }
    }

    private fun markBroken() = lock.write {
        broken = true
        // Un aggiornamento a metà può contenere copie dei pezzi rovinati.
        dir.listFiles { f -> f.name.endsWith(UNFINISHED) }.orEmpty().forEach { it.deleteRecursively() }
        read(state)?.let { write(state, it.put("guasta", true)) }
    }

    /** Si ferma se non ci sono [bytes] liberi, più un margine: il telefono pieno dà problemi anche alle altre app. */
    fun room(bytes: Long) {
        val lacking = maxOf(bytes, 0) + SPARE - free()
        if (lacking > 0) throw NoRoom(lacking)
    }

    fun fits(bytes: Long) = try { room(bytes); true } catch (e: NoRoom) { false }

    /** Butta via quello che non serve alla mappa in uso né a quella in arrivo. */
    private fun tidy() {
        val o = read(state)
        val keep = setOf("stato.json", "arrivo", "scaricati") + listOfNotNull(o?.optString("strade"), o?.optString("riquadri")).flatMap { listOf(it, "$it-wal", "$it-shm", "$it-journal") }
        // Un aggiornamento lasciato a metà si riprende: lo butta il prossimo, se è per un'altra versione.
        val unfinished = dir.listFiles { f -> f.name.startsWith("strade-") && f.name.endsWith(UNFINISHED) }.orEmpty()
        dir.listFiles().orEmpty().filter { it.name !in keep && (it !in unfinished || o == null) }.forEach { it.deleteRecursively() }
    }

    /** Lascia solo l'aggiornamento a metà che porta a [version]. */
    fun dropUnfinished(version: String) =
        dir.listFiles { f -> f.name.endsWith(UNFINISHED) && f.name != "strade-$version$UNFINISHED" }.orEmpty().forEach { it.deleteRecursively() }

    /** Quanto occupa tutto. */
    fun size() = size(dir)

    /** Butta via tutto. Aspetta che finisca chi la sta usando; un aggiornamento in corso si ferma da solo, perché non trova più i file. */
    fun clear() {
        close()
        dir.deleteRecursively()
        dir.mkdirs()
        broken = false
    }

    override fun close() = lock.write {
        live?.tiles?.close()
        partial?.tiles?.close()
        live = null
        partial = null
    }

    /** Scrive un file tutto o niente: a metà ha un altro nome. */
    private fun store(f: File, write: (OutputStream) -> Unit) {
        f.parentFile?.mkdirs()
        val part = File(f.path + UNFINISHED)
        FileOutputStream(part).use { s ->
            val out = s.buffered(1 shl 16)
            write(out)
            out.flush()
            s.fd.sync()
        }
        if (!part.renameTo(f)) throw IOException("non riesco a scrivere ${f.name}")
    }

    private fun write(f: File, o: JSONObject) = store(f) { it.write(o.toString().toByteArray()) }

    private fun read(f: File): JSONObject? = try { if (f.exists()) JSONObject(f.readText()) else null } catch (e: JSONException) { null }

    private fun size(d: File) = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun bytes(write: (OutputStream) -> Unit) = ByteArrayOutputStream(1 shl 16).also(write).toByteArray()

    /** Il telefono è pieno: mancano [bytes]. */
    class NoRoom(val bytes: Long) : IOException("mancano ${bytes / 1_000_000} MB liberi")

    companion object {
        const val LIGHTS = "semafori.bin"
        private const val UNFINISHED = ".parte"
        private const val SPARE = 500_000_000L
        /** Fin qui un pezzo di strade può stare in memoria mentre lo si cambia: Android ne dà a ogni app circa 200 MB. */
        private const val IN_MEMORY = 12_000_000
        /** Circa due chilometri: dentro questa distanza da una zona che manca, la strada giusta potrebbe essere di là. */
        private const val AROUND = 0.02
        private val ALL = object : AbstractSet<Pair<Int, Int>>() {
            override val size get() = Int.MAX_VALUE
            override fun contains(element: Pair<Int, Int>) = true
            override fun iterator(): Iterator<Pair<Int, Int>> = throw UnsupportedOperationException()
        }

        /** Dove Valhalla cerca un pezzo: livello, poi il numero a tre cifre per volta. */
        fun place(roads: File, id: PieceId): File {
            if (id.kind == PieceKind.LIGHTS) return File(roads, LIGHTS)
            val level = (id.key and 7).toInt()
            val number = (id.key shr 3).toString().padStart(if (level == 2) 9 else 6, '0')
            return File(roads, "$level/" + number.chunked(3).joinToString("/") + ".gph")
        }
    }
}
