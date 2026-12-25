package it.minimapnav

import java.io.Closeable
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** Valhalla aperto su una cartella di strade. */
interface Valhalla : Closeable {
    /** La risposta a [request], o un errore: `{"code":numero,"message":"..."}`. */
    fun route(request: String): String
}

/**
 * Il motore dentro il telefono, sulle strade di [data]. [settings] è il contenuto di assets/valhalla.json, [open] apre il motore con un file
 * di impostazioni.
 *
 * Il motore è scritto in C++: se inciampa si porta via tutta l'app, e nessuno può impedirlo. Allora prima di ogni calcolo si scrive un segno in
 * [trace] e dopo lo si toglie: se per due volte di fila l'app è morta lì in mezzo, con questa mappa non lo si usa più e i percorsi arrivano dalla rete.
 * Con la mappa della notte dopo si riprova una volta: se muore anche lì il guasto non è nella mappa, e il motore resta spento fino alla prossima
 * versione dell'app.
 */
class PhoneEngine(private val data: MapData, private val settings: () -> String, private val config: File, private val trace: File,
                  private val app: String, private val open: (File) -> Valhalla) : RouteEngine {
    private var engine: Valhalla? = null
    private var on: MapData.Live? = null

    @Synchronized
    override fun route(request: RouteRequest): String = data.withMap { live ->
        if (live == null) throw RouteFailure(Why.NO_ANSWER, "nessuna mappa sul telefono")
        val falls = falls()
        if (stuck(falls, live.version)) throw RouteFailure(Why.NO_ANSWER, "il motore sul telefono si è bloccato $falls")
        val answer = try {
            write(trace, (listOf(app) + (falls + (live.version to (falls[live.version] ?: 0) + 1)).map { "${it.key} ${it.value}" }).joinToString("\n"))
            ready(live).route(request.json())
        } catch (e: IOException) {
            throw RouteFailure(Why.NO_ANSWER, "motore: ${e.message}")
        } catch (e: LinkageError) {
            throw RouteFailure(Why.NO_ANSWER, "motore: ${e.javaClass.simpleName}")
        } catch (e: ReflectiveOperationException) {
            throw RouteFailure(Why.NO_ANSWER, "motore: ${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            // Non si è aperto: percorsi dalla rete.
            throw RouteFailure(Why.NO_ANSWER, "motore: ${e.javaClass.simpleName}")
        } finally {
            trace.delete()
        }
        // Gli errori hanno un numero, le risposte buone "Ok".
        if (answer.length < 1000) try {
            val code = JSONObject(answer).opt("code")
            if (code != "Ok") throw RouteFailure(Why.NO_ROUTE, "motore sul telefono: $code")
        } catch (e: JSONException) {
            throw RouteFailure(Why.NO_ROUTE, "motore sul telefono: risposta illeggibile")
        }
        answer
    }

    /** true se il motore non si usa più, perché si è bloccato: lo dice il menu. Aspetta il calcolo in corso, che ha il suo segno sul disco. */
    val stuck: Boolean @Synchronized get() = data.withMap { it != null && stuck(falls(), it.version) }

    private fun stuck(falls: Map<String, Int>, version: String) = falls.size >= MAPS || (falls[version] ?: 0) >= FALLS

    /** Quante volte l'app è morta durante un calcolo dall'ultimo riuscito, con ogni mappa. Le cadute di un'altra versione dell'app non contano. */
    private fun falls(): Map<String, Int> {
        val lines = try { if (trace.exists()) trace.readLines() else emptyList() } catch (e: IOException) { emptyList() }
        if (lines.firstOrNull() != app) return emptyMap()
        return lines.drop(1).mapNotNull { l -> l.substringAfter(' ').toIntOrNull()?.let { l.substringBefore(' ') to it } }.toMap()
    }

    private fun ready(live: MapData.Live): Valhalla {
        // Con strade nuove si riapre tutto: i pezzi già letti sono di un'altra costruzione.
        engine?.takeIf { on === live }?.let { return it }
        close()
        val o = JSONObject(settings())
        o.getJSONObject("mjolnir").put("tile_dir", live.roads.path)
        write(config, o.toString())
        return open(config).also { engine = it; on = live }
    }

    private fun write(f: File, text: String) {
        f.parentFile?.mkdirs()
        f.writeText(text)
    }

    @Synchronized fun close() {
        engine?.close()
        engine = null
        on = null
    }

    private companion object {
        const val FALLS = 2
        /** Con così tante mappe diverse il guasto è nel motore. */
        const val MAPS = 2
    }
}
