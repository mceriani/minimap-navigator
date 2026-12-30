package it.minimapnav

import kotlin.math.floor
import org.json.JSONException
import org.json.JSONObject

/** Un file da scaricare, con il peso e lo SHA-256 che deve avere. */
open class MapFile(val name: String, val size: Long, val sha256: String)

/** Una zona della mappa intera: un quadrato di mezzo grado, o quello che serve ovunque (strade grandi, vista da lontano, semafori). */
class MapZone(name: String, size: Long, sha256: String, val cell: Pair<Int, Int>?,
              /** Quanto occupa sul telefono, aperta. */
              val room: Long) : MapFile(name, size, sha256) {
    companion object {
        private const val DEGREES = 0.5
        fun cell(p: LL) = floor(p.lat / DEGREES).toInt() to floor(p.lon / DEGREES).toInt()
        fun centre(cell: Pair<Int, Int>) = LL((cell.first + 0.5) * DEGREES, (cell.second + 0.5) * DEGREES)
    }
}

class MapBase(val version: String, val zones: List<MapZone>) {
    val size = zones.sumOf { it.size }
    val room = zones.sumOf { it.room }
}

/** Le differenze da una versione alla seguente. */
class MapDay(val from: String, val to: String, name: String, size: Long, sha256: String) : MapFile(name, size, sha256)

/** L'elenco di quello che è pubblicato, scritto da scripts/mappa/pacchi.py. Le versioni sono date, "20261224". */
class MapIndex(val version: String, /** Di quando sono i dati di OpenStreetMap, "2026-12-24T21:20:00Z". */ val data: String, val bases: List<MapBase>, val days: List<MapDay>) {
    /** Le differenze per arrivare da [from] all'ultima versione: vuoto se c'è già, null se non si può. */
    fun path(from: String): List<MapDay>? {
        if (from >= version) return emptyList()
        val out = ArrayList<MapDay>()
        var at = from
        while (at != version) {
            val day = days.firstOrNull { it.from == at && it.to > at } ?: return null
            out.add(day)
            at = day.to
        }
        return out
    }

    companion object {
        /** Cambia quando un'app vecchia non saprebbe più leggere i file: allora l'elenco nuovo ha un altro nome, e lei resta con la sua mappa. */
        const val NAME = "indice-1.json"

        @Throws(BadMapFile::class)
        fun parse(text: String): MapIndex = try {
            val o = JSONObject(text)
            val bases = o.getJSONArray("basi").let { a -> List(a.length()) { a.getJSONObject(it) } }.map { b ->
                MapBase(b.getString("versione"), b.getJSONArray("zone").let { z -> List(z.length()) { z.getJSONObject(it) } }.map { z ->
                    MapZone(name(z), z.getLong("peso"), z.getString("sha256"), if (z.has("riga")) z.getInt("riga") to z.getInt("colonna") else null, z.getLong("spazio"))
                })
            }
            val days = o.getJSONArray("giorni").let { a -> List(a.length()) { a.getJSONObject(it) } }
                .map { MapDay(it.getString("da"), it.getString("a"), name(it), it.getLong("peso"), it.getString("sha256")) }
            MapIndex(o.getString("versione"), o.getString("dati"), bases, days)
        } catch (e: JSONException) {
            throw BadMapFile("elenco della mappa illeggibile")
        }

        /** Il nome diventa un file sul telefono: niente cartelle. */
        private fun name(o: JSONObject): String = o.getString("nome").also { if (!Regex("[\\w.-]+").matches(it) || it.startsWith(".")) throw BadMapFile("nome strano nell'elenco") }
    }
}
