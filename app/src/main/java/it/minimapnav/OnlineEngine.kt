package it.minimapnav

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONException
import org.json.JSONObject

/**
 * Valhalla sul server pubblico di FOSSGIS, l'associazione tedesca di OpenStreetMap. Regole: al massimo una richiesta al secondo,
 * uso leale, e dire che programma è. Riceve solo partenza, arrivo e strade da evitare.
 */
class OnlineEngine(
    private val url: String,
    private val everyMs: Long = 1_100L,
) : RouteEngine {
    private var last = 0L
    /** La richiesta in corso. Chiuderla la interrompe: con una rete cattiva quella dopo non deve aspettare una risposta che non serve più. */
    @Volatile
    var open: HttpURLConnection? = null
        private set

    @Synchronized
    override fun route(request: RouteRequest): String {
        val wait = last + everyMs - System.nanoTime() / 1_000_000
        if (last != 0L && wait > 0) Thread.sleep(wait)
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                open = c
                c.connectTimeout = 8_000
                c.readTimeout = 20_000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("User-Agent", CLIENT)
                c.setRequestProperty("X-Client-Id", CLIENT)
                c.outputStream.use { it.write(request.json().toByteArray()) }
                val code = c.responseCode
                if (code == 200) return c.inputStream.bufferedReader().use { it.readText() }
                val text = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                // "Troppe richieste" e i guasti del server passano: si riprova. Il resto vuol dire che questa richiesta non avrà mai risposta.
                val passes = code == 408 || code == 429 || code >= 500
                val said = try { JSONObject(text).optString("code") } catch (e: JSONException) { "" }
                throw RouteFailure(if (passes) Why.NO_ANSWER else Why.NO_ROUTE, "$code $said")
            } finally {
                open = null
                c.disconnect()
            }
        } catch (e: IOException) {
            throw RouteFailure(Why.NO_ANSWER, e.javaClass.simpleName)
        } finally {
            last = System.nanoTime() / 1_000_000
        }
    }

    private companion object {
        const val CLIENT = "minimap-navigator"
    }
}
