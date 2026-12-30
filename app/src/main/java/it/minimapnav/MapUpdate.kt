package it.minimapnav

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Da dove si scarica la mappa. */
fun interface MapSource {
    /** Il file [name] dal byte [from] in poi. Se chi risponde sa darlo solo da capo, il numero nella risposta è 0. */
    @Throws(IOException::class)
    fun open(name: String, from: Long): Pair<Long, InputStream>
}

/** La cartella [address] su internet. */
class WebMapSource(private val address: String) : MapSource {
    override fun open(name: String, from: Long): Pair<Long, InputStream> {
        val c = URL("$address/$name").openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "minimap-navigator")
        // I file sono già compressi, e a metà si riprende contando i byte veri.
        c.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        val code = try { c.responseCode } catch (e: IOException) { c.disconnect(); throw e }
        if (code != 200 && code != 206) {
            c.disconnect()
            throw IOException("mappa: $code per $name")
        }
        return (if (code == 206) from else 0L) to object : java.io.FilterInputStream(c.inputStream) {
            override fun close() { super.close(); c.disconnect() }
        }
    }
}

/**
 * Tiene aggiornata la mappa sul telefono. La prima volta scarica tutta l'Italia, a zone, cominciando da dove si è; poi ogni notte solo quello
 * che è cambiato. Si può fermare in qualunque momento, anche spegnendo il telefono: la volta dopo riprende da lì.
 *
 * [near] dice dove si è, se si sa. [told] riceve a che punto si è, spesso.
 */
class MapUpdate(private val data: MapData, private val source: MapSource, private val near: () -> LL? = { null },
                private val stopped: () -> Boolean = { false }, private val told: (Progress) -> Unit = {}) {
    /** [done] e [total] sono byte da scaricare. [applying]: è tutto scaricato, si stanno cambiando i file. */
    class Progress(val done: Long, val total: Long, val applying: Boolean, /** La mappa intera, non solo le differenze. */ val whole: Boolean)

    /** Ci si è fermati perché lo ha chiesto qualcuno, non per un guasto. */
    class Stopped : IOException("fermato")

    /** Fa tutto quello che c'è da fare. Dà true se la mappa è cambiata. */
    @Throws(IOException::class)
    fun run(): Boolean {
        val index = MapIndex.parse(source.open(MapIndex.NAME, 0).second.use { s -> String(s.readBytes()) })
        val now = data.version
        if (now != null && !data.broken) {
            val days = index.path(now)
            if (days != null && days.isEmpty()) return false
            // Dopo un mese fermi conviene la mappa intera: ogni giorno saltato è un passaggio in più su quasi tutti i pezzi. E le differenze
            // potrebbero pesare di più, o non esserci più.
            val base = index.bases.lastOrNull()
            // Però la mappa intera si scarica accanto a quella vecchia: se non ci sta, meglio tanti passaggi che restare fermi.
            if (days != null && (base == null || days.size <= MAX_DAYS && days.sumOf { it.size } < base.size || !data.fits(needed(base)))) {
                advance(index, days)
                return true
            }
        }
        whole(index)
        return true
    }

    private fun whole(index: MapIndex) {
        // Una mappa cominciata si finisce, se i suoi file ci sono ancora: ricominciare con quella nuova butterebbe via quanto scaricato.
        val base = index.bases.firstOrNull { it.version == data.arrivingVersion() } ?: index.bases.lastOrNull() ?: throw BadMapFile("nessuna mappa intera pubblicata")
        val left = { val done = data.arrivedZones(); base.zones.filter { it.name !in done } }
        // Meglio dirlo prima di cominciare che fermarsi a metà.
        needed(base).let { if (it > 0) data.room(it) }
        data.startArrival(base)
        while (true) {
            val zones = left()
            // Ogni volta si guarda di nuovo dove si è: scaricare tutto può durare più di un viaggio.
            val here = near()
            val zone = zones.minByOrNull { z -> if (z.cell == null) -1.0 else if (here == null) 0.0 else Geo.distance(here, MapZone.centre(z.cell)) } ?: break
            val before = base.size - zones.sumOf { it.size }
            val file = download(zone) { told(Progress(before + it, base.size, false, true)) }
            data.addZone(zone.name, MapPack(file), ::check)
            file.delete()
        }
        val days = index.path(base.version).orEmpty()
        // La versione è il giorno dei dati: con le differenze ancora da mettere, l'ora esatta non la sa nessuno.
        data.endArrival(if (days.isEmpty()) index.data else base.version.let { "${it.take(4)}-${it.substring(4, 6)}-${it.drop(6)}T00:00:00Z" })
        if (days.isNotEmpty()) advance(index, days)
    }

    /** Lo spazio che serve ancora per la mappa intera [base]. Solo la zona in corso occupa due volte, scaricata e aperta. */
    private fun needed(base: MapBase): Long {
        val done = if (data.arrivingVersion() == base.version) data.arrivedZones() else emptySet()
        val left = base.zones.filter { it.name !in done }
        return if (left.isEmpty()) 0 else left.sumOf { it.room } + left.maxOf { it.size }
    }

    private fun advance(index: MapIndex, days: List<MapDay>) {
        val total = days.sumOf { it.size }
        var before = 0L
        val packs = days.map { d ->
            val f = download(d) { told(Progress(before + it, total, false, false)) }
            before += d.size
            d to MapPack(f)
        }
        told(Progress(total, total, true, false))
        data.dropUnfinished(index.version)
        data.advance(packs, index.version, index.data, ::check)
        packs.forEach { it.second.file.delete() }
        // Avanzati da un aggiornamento per una versione che poi non si è più usata.
        data.downloads.listFiles().orEmpty().forEach { it.delete() }
    }

    private fun check() { if (stopped()) throw Stopped() }

    /** Scarica [file], riprendendo da dove si era. Quello che torna è controllato: è tutto e giusto. */
    private fun download(file: MapFile, told: (Long) -> Unit): File {
        data.downloads.mkdirs()
        val done = File(data.downloads, file.name)
        if (done.exists()) return done
        val part = File(done.path + ".parte")
        if (part.length() > file.size) part.delete()
        if (part.length() < file.size) {
            check()
            data.room(file.size - part.length())
            val (from, stream) = source.open(file.name, part.length())
            stream.use { s ->
                FileOutputStream(part, from > 0).use { out ->
                    var n = if (from > 0) from else 0L
                    val b = ByteArray(1 shl 16)
                    while (n < file.size) {
                        check()
                        val k = s.read(b, 0, minOf(b.size.toLong(), file.size - n).toInt())
                        if (k < 0) throw IOException("${file.name}: collegamento caduto")
                        out.write(b, 0, k)
                        n += k
                        told(n)
                    }
                    out.fd.sync()
                }
            }
        }
        val sum = MapPack.sha256(part).joinToString("") { "%02x".format(it) }
        if (sum != file.sha256) {
            part.delete()
            // Non è un guasto della mappa sul telefono: si riscarica.
            throw IOException("${file.name}: scaricato male")
        }
        if (!part.renameTo(done)) throw IOException("non riesco a scrivere ${file.name}")
        return done
    }

    private companion object {
        const val MAX_DAYS = 30
    }
}
