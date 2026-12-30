package it.minimapnav

import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Risponde al posto di OpenFreeMap con la mappa sul telefono, per chi disegna e per [NearTiles]: gli indirizzi restano quelli, così senza
 * una mappa scaricata tutto funziona come prima.
 *
 * Vicino al confine il riquadro sul telefono è vuoto dall'altra parte: lì la rete ha la precedenza, ma solo se è svelta. Dopo [waitMs]
 * si disegna quello del telefono, e per un minuto la rete non si aspetta più: in montagna un collegamento muto non deve fermare la mappa.
 * Quello che arriva in ritardo si tiene, e chi richiede il riquadro lo trova intero. Dopo [ERRORS] errori di fila, per un minuto non la si chiama nemmeno.
 *
 * [net] scarica un indirizzo (codice, contenuto), [letters] dà i caratteri che stanno nell'app, [known] tiene l'ultimo indirizzo vero dei riquadri.
 */
class MapTiles(private val data: () -> MapData?, private val net: (String) -> Pair<Int, ByteArray>, private val letters: (String) -> ByteArray?, private val known: File,
               private val waitMs: Long = 1_500, private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** [seconds]: per quanto tempo si può tenere senza richiederla. [half]: manca il pezzo oltre il confine. */
    class Answer(val code: Int, val body: ByteArray, val type: String, val seconds: Int, val half: Boolean = false)

    /** Fino a quando non si aspetta la rete, perché è lenta. */
    @Volatile private var quietUntil = Long.MIN_VALUE
    /** Quanti errori di fila ha dato per i riquadri di confine, e fino a quando non la si chiama. */
    private val errors = AtomicInteger()
    @Volatile private var brokenUntil = Long.MIN_VALUE
    /** Fino a quando non si richiede l'indirizzo dei riquadri. */
    @Volatile private var noAddressUntil = Long.MIN_VALUE
    /** Quante volte è tornata la rete. */
    @Volatile private var returns = 0
    /** I riquadri di confine in arrivo, e quelli arrivati quando nessuno li aspettava più. */
    private val coming = ConcurrentHashMap<String, Future<Answer?>>()
    private val late = object : LinkedHashMap<String, Answer>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Answer>) = size > LATE
    }
    private val asking = Executors.newCachedThreadPool { r -> Thread(r, "riquadri-confine").apply { isDaemon = true } }

    /** La rete è tornata: si riprova subito. */
    fun online() {
        returns++
        errors.set(0)
        quietUntil = Long.MIN_VALUE
        brokenUntil = Long.MIN_VALUE
        noAddressUntil = Long.MIN_VALUE
    }

    private class Local(val body: ByteArray?, val border: Boolean, val inside: Boolean)

    /** La risposta per [url], o null se deve rispondere la rete come al solito. */
    @Throws(IOException::class)
    fun answer(url: String): Answer? {
        FONT.matchEntire(url)?.let { return font(url, it.groupValues[1]) }
        if (url == MapStyle.SOURCE_URL) return source()
        val m = TILE.matchEntire(url) ?: return null
        val (z, x, y) = m.groupValues.drop(2).map { it.toInt() }
        // L'indirizzo vero può essere rimasto nella mappa già aperta quando è arrivata quella del telefono: anche quelli si servono da qui.
        val mine = m.groupValues[1].startsWith(MINE)
        val local = data()?.withMap { live -> live?.let { look(it, z, x, y) } }
        if (local?.body != null && !local.border) return tile(local.body)
        if (local != null && local.inside) return Answer(204, ByteArray(0), PBF, DAY)
        if (local == null && !mine) return null
        if (local?.body == null) return fromNet(url, mine, z, x, y)
        val key = "$z/$x/$y"
        synchronized(late) { late[key] }?.let { return it }
        // Meglio mezzo riquadro che niente. Se quello intero sta arrivando si richiede tra poco, altrimenti tra un minuto.
        fun half() = Answer(200, local.body, PBF, if (coming.containsKey(key)) SOON_S else QUIET_S, half = true)
        if (clock() < brokenUntil) return half()
        val whole = coming[key] ?: if (coming.size >= COMING) return half() else coming.computeIfAbsent(key) { asking.submit(Callable { whole(key, url, mine, z, x, y) }) }
        if (clock() < quietUntil) return half()
        return try {
            whole.get(waitMs, TimeUnit.MILLISECONDS)?.also { synchronized(late) { late.remove(key) } } ?: half()
        } catch (e: TimeoutException) {
            quietUntil = clock() + QUIET_S * 1000
            half()
        }
    }

    /** Il riquadro intero dalla rete, o null se non va. Un errore di prima che la rete tornasse non conta più. */
    private fun whole(key: String, url: String, mine: Boolean, z: Int, x: Int, y: Int): Answer? {
        val asked = returns
        try {
            val a = try { fromNet(url, mine, z, x, y) } catch (e: Exception) { null }
            val good = a?.takeIf { it.code == 200 || it.code == 204 }
            if (good != null) {
                errors.set(0)
                synchronized(late) { late[key] = good }
            } else if (asked == returns && errors.incrementAndGet() >= ERRORS) brokenUntil = clock() + QUIET_S * 1000
            return good
        } finally {
            coming.remove(key)
        }
    }

    private fun fromNet(url: String, mine: Boolean, z: Int, x: Int, y: Int): Answer {
        val (code, body) = net(if (mine) address().replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y") else url)
        if (code == 200) return Answer(code, RoadTile.unzip(body), PBF, DAY)
        // I dati di quella data non ci sono più: la prossima volta si chiede l'indirizzo nuovo.
        if (code == 404 && mine) known.delete()
        return Answer(code, ByteArray(0), PBF, if (code == 204) DAY else 0)
    }

    /** Per [NearTiles]: codice e contenuto. */
    fun fetch(url: String): Pair<Int, ByteArray> = answer(url)?.let { (if (it.half) NearTiles.HALF else it.code) to it.body } ?: net(url)

    private fun look(live: MapData.Live, z: Int, x: Int, y: Int): Local {
        val key = PieceId.tile(z, x, y).key
        val body = live.tiles.get(key)
        // Un riquadro che manca è vuoto davvero, per esempio in mare, se uno più grande lo contiene e sta tutto dentro la mappa.
        val inside = body == null && live.whole && (1..z).firstNotNullOfOrNull { up -> live.tiles.border(PieceId.tile(z - up, x shr up, y shr up).key) } == false
        return Local(body, live.tiles.border(key) == true, inside)
    }

    private fun tile(body: ByteArray) = Answer(200, body, PBF, DAY)

    /** Dove stanno i riquadri. La versione è nell'indirizzo: a mappa nuova chi disegna li richiede tutti. */
    private fun source(): Answer? {
        val version = data()?.withMap { it?.version } ?: return null
        val o = JSONObject().put("tilejson", "3.0.0").put("minzoom", 0).put("maxzoom", 14).put("attribution", ATTRIBUTION)
            .put("tiles", JSONArray().put("$TILES$MINE$version/{z}/{x}/{y}.pbf"))
        return Answer(200, o.toString().toByteArray(), "application/json", 0)
    }

    /** L'indirizzo vero dei riquadri di OpenFreeMap. Si chiede una volta al giorno. Se non risponde vale l'ultimo, e per un minuto non si richiede: chi aspetta è in fila. */
    @Synchronized
    private fun address(): String {
        val old = try { if (known.exists()) known.readText() else null } catch (e: IOException) { null }
        if (old != null && System.currentTimeMillis() - known.lastModified() < DAY * 1000L) return old
        if (clock() < noAddressUntil) return old ?: throw IOException("indirizzo dei riquadri non disponibile")
        try {
            val (code, body) = net(MapStyle.SOURCE_URL)
            if (code == 200) {
                val a = JSONObject(String(RoadTile.unzip(body))).getJSONArray("tiles").getString(0)
                known.parentFile?.mkdirs()
                known.writeText(a)
                return a
            }
        } catch (e: IOException) {
            noAddressUntil = clock() + QUIET_S * 1000
            if (old == null) throw e
        } catch (e: JSONException) { }
        noAddressUntil = clock() + QUIET_S * 1000
        return old ?: throw IOException("indirizzo dei riquadri non disponibile")
    }

    private fun font(url: String, range: String): Answer? {
        letters(range)?.let { return Answer(200, it, PBF, DAY) }
        if (data()?.withMap { it != null } != true) return null
        // Senza i caratteri il motore non disegna tutto il riquadro, strade comprese: di una scritta rara in cinese si può fare a meno.
        val (code, body) = try { net(url) } catch (e: IOException) { 0 to ByteArray(0) }
        return if (code == 200) Answer(200, RoadTile.unzip(body), PBF, DAY) else Answer(200, ByteArray(0), PBF, 60)
    }

    companion object {
        private const val PBF = "application/x-protobuf"
        private const val DAY = 86_400
        private const val QUIET_S = 60
        private const val SOON_S = 5
        private const val ERRORS = 3
        /** Quanti riquadri in ritardo tenere (circa 200 KB l'uno in città), e quanti chiederne insieme. */
        private const val LATE = 24
        private const val COMING = 16
        private const val TILES = "https://tiles.openfreemap.org/planet/"
        private const val MINE = "telefono-"
        private const val ATTRIBUTION = "<a href=\"https://www.openmaptiles.org/\">&copy; OpenMapTiles</a> <a href=\"https://www.openstreetmap.org/copyright\">&copy; OpenStreetMap contributors</a>"
        private val TILE = Regex(Regex.escape(TILES) + "([^/]+)/(\\d+)/(\\d+)/(\\d+)\\.pbf")
        private val FONT = Regex("https://tiles\\.openfreemap\\.org/fonts/Noto(?: |%20)Sans(?: |%20)Regular/(\\d+-\\d+)\\.pbf")
    }
}
