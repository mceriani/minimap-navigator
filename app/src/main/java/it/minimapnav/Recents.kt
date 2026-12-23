package it.minimapnav

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Le ultime destinazioni, la più recente per prima. Restano solo sul telefono. */
object Recents {
    private const val MAX = 12
    /** Più vicini di così, con lo stesso nome, sono lo stesso posto. */
    private const val SAME_M = 50.0

    fun with(old: List<Place>, p: Place): List<Place> =
        (listOf(p) + old.filter { it.name != p.name || Geo.distance(it.at, p.at) > SAME_M }).take(MAX)

    fun write(l: List<Place>): String = JSONArray(l.map {
        JSONObject().put("name", it.name).put("where", it.where).put("lat", it.at.lat).put("lon", it.at.lon)
    }).toString()

    /** Un elenco rovinato vale come vuoto: non deve impedire di cercare. */
    fun read(s: String?): List<Place> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map { Place(it.getString("name"), it.optString("where"), LL(it.getDouble("lat"), it.getDouble("lon"))) }
    } catch (e: JSONException) {
        emptyList()
    }
}
