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
 */
class PhoneEngine(private val data: MapData, private val settings: () -> String, private val config: File, private val trace: File,
                  private val app: String, private val open: (File) -> Valhalla) : RouteEngine {
    private var engine: Valhalla? = null
    private var on: MapData.Live? = null

    @Synchronized
    override fun route(request: RouteRequest): String = data.withMap { live ->
        if (live == null) throw RouteFailure(Why.NO_ANSWER, "nessuna mappa sul telefono")
        val mark = "$app ${live.version}"
        val falls = falls(mark)
        if (falls >= FALLS) throw RouteFailure(Why.NO_ANSWER, "il motore sul telefono si è bloccato $falls volte")
        val answer = try {
            write(trace, "$mark ${falls + 1}")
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

    /** true se il motore non si usa più, perché si è bloccato: finché non arriva un'altra mappa o un'altra versione dell'app. */
    val stuck: Boolean get() = data.withMap { it != null && falls("$app ${it.version}") >= FALLS }

    /** Quante volte di fila l'app è morta durante un calcolo, con questa app e questa mappa. */
    private fun falls(mark: String): Int {
        val said = try { if (trace.exists()) trace.readText() else "" } catch (e: IOException) { "" }
        return if (said.startsWith("$mark ")) said.substringAfterLast(' ').toIntOrNull() ?: 0 else 0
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
    }
}
