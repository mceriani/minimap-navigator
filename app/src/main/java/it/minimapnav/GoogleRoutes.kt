package it.minimapnav

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Un punto da cui passare, con la direzione di marcia in radianti. [via]: ci si passa e basta, senza chiedere i tempi fin lì. */
class Stop(val at: LL, val heading: Double?, val via: Boolean = false)

/** Tra due punti: secondi con il traffico di adesso e senza, e la strada che è stata cronometrata. */
class LegTime(val seconds: Double, val freeSeconds: Double, val points: List<LL>)

/** Chi cronometra una strada con il traffico di adesso. Va chiamato fuori dal thread che disegna. */
fun interface TrafficClock {
    /** I tempi tra un punto e il prossimo, saltando i punti di passaggio. Con [tolls] false la strada, dove la sceglie lui, è senza pedaggi. */
    @Throws(TrafficFailure::class)
    fun times(stops: List<Stop>, tolls: Boolean): List<LegTime>
}

class TrafficFailure(val why: Why, detail: String) : Exception(detail) {
    enum class Why {
        /** Rete assente o risposta storta: si salta al controllo dopo. */
        MISSED,
        /** La chiave o la richiesta non va bene: insistere non serve. */
        REFUSED,
        /** Richieste finite per oggi. */
        FINISHED,
        /** Non serve più: il traffico è stato spento, il viaggio è finito o c'è da ricalcolare. La richiesta non è partita. */
        STOPPED,
    }
}

/**
 * Le richieste a Google in un giorno. Il limite vero sta nella console di Google; questo è lo stesso numero contato qui, prima di spedire, così un
 * errore dell'app non lo consuma tutto. [saved] e [save]: quello che resta scritto sul telefono, "giorno numero".
 */
class TrafficQuota(private val saved: () -> String?, private val save: (String) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    @Synchronized
    fun take(): Boolean {
        val n = used()
        if (n >= DAY_MAX) return false
        save("${day()} ${n + 1}")
        return true
    }

    /** Google dice che sono finite: fino a domani non si chiede più. */
    @Synchronized
    fun finish() = save("${day()} $DAY_MAX")

    val left: Int @Synchronized get() = DAY_MAX - used()

    private fun used(): Int = saved()?.split(" ")?.takeIf { it.size == 2 && it[0] == day() }?.get(1)?.toIntOrNull() ?: 0

    /** Google conta i giorni con l'ora del Pacifico: da noi cambiano alle 9 di mattina. */
    private fun day(): String = Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles")).apply { timeInMillis = now() }
        .let { "${it.get(Calendar.YEAR)}-${it.get(Calendar.DAY_OF_YEAR)}" }

    companion object {
        /** 5.000 gratis al mese, divise per 31 giorni e arrotondate in giù. */
        const val DAY_MAX = 150
    }
}

/**
 * I tempi di Google (Routes API) per una strada decisa da noi. Regole: i minuti restano in memoria e solo per il viaggio, mai su disco, nei registri o
 * a voce; la linea serve a controllare che la strada cronometrata sia la nostra, poi si butta. Si chiedono solo questi campi: pedaggi e colori delle
 * code costerebbero di più.
 */
class GoogleRoutes(private val url: String, private val quota: TrafficQuota, private val key: () -> String?,
                   private val sign: (HttpURLConnection, String) -> Unit) : TrafficClock {
    override fun times(stops: List<Stop>, tolls: Boolean): List<LegTime> {
        val k = key() ?: throw TrafficFailure(TrafficFailure.Why.REFUSED, "manca la chiave")
        if (!quota.take()) throw TrafficFailure(TrafficFailure.Why.FINISHED, "richieste di oggi finite")
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                // Un rimando a un altro indirizzo porterebbe con sé la chiave: vale come errore.
                c.instanceFollowRedirects = false
                c.connectTimeout = WAIT_MS
                c.readTimeout = WAIT_MS
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("X-Goog-FieldMask", FIELDS)
                sign(c, k)
                c.outputStream.use { it.write(body(stops, tolls).toByteArray()) }
                val code = c.responseCode
                if (code != 200) throw TrafficFailure(when (code) {
                    400, 401, 403 -> TrafficFailure.Why.REFUSED
                    429 -> { quota.finish(); TrafficFailure.Why.FINISHED }
                    else -> TrafficFailure.Why.MISSED
                }, "$code")
                return read(c.inputStream.bufferedReader().use { it.readText() }, stops.drop(1).count { !it.via })
            } finally {
                c.disconnect()
            }
        } catch (e: IOException) {
            throw TrafficFailure(TrafficFailure.Why.MISSED, e.javaClass.simpleName)
        } catch (e: JSONException) {
            throw TrafficFailure(TrafficFailure.Why.MISSED, e.javaClass.simpleName)
        } catch (e: IndexOutOfBoundsException) {
            // La linea è tagliata a metà.
            throw TrafficFailure(TrafficFailure.Why.MISSED, e.javaClass.simpleName)
        }
    }

    companion object {
        /** L'app è compilata per una prova, con un Google finto. Non è protetto: la chiave vera non deve mai arrivarci. */
        val FAKE = BuildConfig.TRAFFIC.startsWith("http://")
        const val FAKE_KEY = "PROVA"
        private const val WAIT_MS = 8_000
        /** Punti in mezzo, al massimo: con di più la richiesta viene rifiutata. */
        const val BETWEEN_MAX = 25
        private const val FIELDS = "routes.legs.duration,routes.legs.staticDuration,routes.legs.polyline.encodedPolyline"

        fun body(stops: List<Stop>, tolls: Boolean): String = JSONObject()
            .put("origin", place(stops.first())).put("destination", place(stops.last()))
            .put("intermediates", JSONArray(stops.subList(1, stops.size - 1).map { s -> place(s).apply { if (s.via) put("via", true) } }))
            .put("travelMode", "DRIVE").put("routingPreference", "TRAFFIC_AWARE_OPTIMAL").put("polylineQuality", "HIGH_QUALITY")
            .apply { if (!tolls) put("routeModifiers", JSONObject().put("avoidTolls", true)) }
            .toString()

        private fun place(s: Stop) = JSONObject().put("location", JSONObject()
            .put("latLng", JSONObject().put("latitude", s.at.lat).put("longitude", s.at.lon))
            .apply { if (s.heading != null) put("heading", (Math.round(Math.toDegrees(s.heading)).toInt() % 360 + 360) % 360) })

        fun read(json: String, legs: Int): List<LegTime> {
            val l = JSONObject(json).getJSONArray("routes").getJSONObject(0).getJSONArray("legs")
            if (l.length() != legs) throw JSONException("tratte")
            return (0 until legs).map { i ->
                val o = l.getJSONObject(i)
                val s = seconds(o.getString("duration"))
                LegTime(s, o.optString("staticDuration").takeIf { it.isNotEmpty() }?.let(::seconds) ?: s,
                    Polyline.decode(o.getJSONObject("polyline").getString("encodedPolyline"), 1e5))
            }
        }

        /** "165s". */
        private fun seconds(t: String) = t.removeSuffix("s").toDoubleOrNull() ?: throw JSONException("durata")
    }
}
