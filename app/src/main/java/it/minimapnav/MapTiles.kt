package it.minimapnav

import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Risponde al posto di OpenFreeMap con la mappa sul telefono, per chi disegna e per [NearTiles]: gli indirizzi restano quelli, così senza
 * una mappa scaricata tutto funziona come prima.
 *
 * Vicino al confine il riquadro sul telefono è vuoto dall'altra parte: lì la rete ha la precedenza, e il telefono fa da riserva.
 *
 * [net] scarica un indirizzo (codice, contenuto), [letters] dà i caratteri che stanno nell'app, [known] tiene l'ultimo indirizzo vero dei riquadri.
 */
class MapTiles(private val data: () -> MapData?, private val net: (String) -> Pair<Int, ByteArray>, private val letters: (String) -> ByteArray?, private val known: File) {
    /** [seconds]: per quanto tempo si può tenere senza richiederla. */
    class Answer(val code: Int, val body: ByteArray, val type: String, val seconds: Int)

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
        val code = try {
            val (code, body) = net(if (mine) address().replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y") else url)
            if (code == 200) return Answer(code, RoadTile.unzip(body), PBF, DAY)
            if (code == 204) return Answer(code, ByteArray(0), PBF, DAY)
            // I dati di quella data non ci sono più: la prossima volta si chiede l'indirizzo nuovo.
            if (code == 404 && mine) known.delete()
            code
        } catch (e: IOException) {
            // Meglio mezzo riquadro che niente. Dura poco: con la rete arriva quello intero.
            if (local?.body != null) return tile(local.body, 60)
            throw e
        }
        return if (local?.body != null) tile(local.body, 60) else Answer(code, ByteArray(0), PBF, 0)
    }

    /** Per [NearTiles]: codice e contenuto. */
    fun fetch(url: String): Pair<Int, ByteArray> = answer(url)?.let { it.code to it.body } ?: net(url)

    private fun look(live: MapData.Live, z: Int, x: Int, y: Int): Local {
        val key = PieceId.tile(z, x, y).key
        val body = live.tiles.get(key)
        // Un riquadro che manca è vuoto davvero, per esempio in mare, se uno più grande lo contiene e sta tutto dentro la mappa.
        val inside = body == null && live.whole && (1..z).firstNotNullOfOrNull { up -> live.tiles.border(PieceId.tile(z - up, x shr up, y shr up).key) } == false
        return Local(body, live.tiles.border(key) == true, inside)
    }

    private fun tile(body: ByteArray, seconds: Int = DAY) = Answer(200, body, PBF, seconds)

    /** Dove stanno i riquadri. La versione è nell'indirizzo: a mappa nuova chi disegna li richiede tutti. */
    private fun source(): Answer? {
        val version = data()?.withMap { it?.version } ?: return null
        val o = JSONObject().put("tilejson", "3.0.0").put("minzoom", 0).put("maxzoom", 14).put("attribution", ATTRIBUTION)
            .put("tiles", JSONArray().put("$TILES$MINE$version/{z}/{x}/{y}.pbf"))
        return Answer(200, o.toString().toByteArray(), "application/json", 0)
    }

    /** L'indirizzo vero dei riquadri di OpenFreeMap. Si chiede una volta al giorno, e se non risponde vale l'ultimo. */
    @Synchronized
    private fun address(): String {
        val old = try { if (known.exists()) known.readText() else null } catch (e: IOException) { null }
        if (old != null && System.currentTimeMillis() - known.lastModified() < DAY * 1000L) return old
        try {
            val (code, body) = net(MapStyle.SOURCE_URL)
            if (code == 200) {
                val a = JSONObject(String(RoadTile.unzip(body))).getJSONArray("tiles").getString(0)
                known.parentFile?.mkdirs()
                known.writeText(a)
                return a
            }
        } catch (e: IOException) {
            if (old == null) throw e
        } catch (e: JSONException) { }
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
        private const val TILES = "https://tiles.openfreemap.org/planet/"
        private const val MINE = "telefono-"
        private const val ATTRIBUTION = "<a href=\"https://www.openmaptiles.org/\">&copy; OpenMapTiles</a> <a href=\"https://www.openstreetmap.org/copyright\">&copy; OpenStreetMap contributors</a>"
        private val TILE = Regex(Regex.escape(TILES) + "([^/]+)/(\\d+)/(\\d+)/(\\d+)\\.pbf")
        private val FONT = Regex("https://tiles\\.openfreemap\\.org/fonts/Noto(?: |%20)Sans(?: |%20)Regular/(\\d+-\\d+)\\.pbf")
    }
}
