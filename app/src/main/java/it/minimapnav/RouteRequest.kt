package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject

/**
 * Un pezzo di strada che il percorso deve evitare, nel verso dei punti. È un peso e non un divieto: se non c'è altra strada il
 * percorso si trova lo stesso. Serve per le strade chiuse e per cercare strade diverse, mai per dire al motore dov'è una coda vista da Google: le sue
 * condizioni lo vietano.
 */
class Avoid(val points: List<LL>, val factor: Double) {
    val length = DemoRoute.length(points)
}

/** Cosa si chiede al motore. [heading] in radianti, null se non si sa da che parte va l'auto. */
class RouteRequest(
    val from: LL, val heading: Double?, val to: LL, val tolls: Boolean = true, val avoid: List<Avoid> = emptyList(),
    /** Punti di strade da non usare in nessun caso: per i motori che non conoscono i pesi. */
    val forbid: List<LL> = emptyList(),
) {
    /** La richiesta per Valhalla: uguale per quello dentro il telefono e per quello in rete. */
    fun json(): String {
        val start = place(from)
        if (heading != null) {
            start.put("heading", Math.round((Math.toDegrees(heading) + 360) % 360).toInt() % 360).put("heading_tolerance", 60)
        }
        val auto = JSONObject()
        if (!tolls) auto.put("use_tolls", 0).put("exclude_tolls", true)
        return JSONObject()
            .put("locations", JSONArray().put(start).put(place(to)))
            .put("costing", "auto")
            .put("costing_options", JSONObject().put("auto", auto))
            .put("format", "osrm").put("language", "it-IT").put("units", "kilometers")
            .apply {
                if (avoid.isNotEmpty()) put("linear_cost_factors", JSONArray(avoid.map {
                    JSONObject().put("shape", Polyline.encode(it.points)).put("factor", it.factor)
                }))
                if (forbid.isNotEmpty()) put("exclude_locations", JSONArray(forbid.map { place(it) }))
            }.toString()
    }

    /** La stessa domanda, con un'altra strada da evitare. */
    fun with(a: Avoid) = RouteRequest(from, heading, to, tolls, avoid + a, forbid)

    private fun place(p: LL) = JSONObject().put("lat", p.lat).put("lon", p.lon)
}

/** Chi calcola il percorso: il motore dentro il telefono o lo stesso motore in rete. */
fun interface RouteEngine {
    /** La risposta in formato OSRM. Va chiamata fuori dal thread che disegna. */
    @Throws(RouteFailure::class)
    fun route(request: RouteRequest): String
}

/** Perché il percorso non c'è. */
enum class Why {
    /** Il motore non risponde, o manca la rete: si può riprovare. */
    NO_ANSWER,
    /** Il motore ha risposto che un percorso non esiste, o che la richiesta non va: rifarla uguale non serve. Non si sa quale delle due: a chi guida si dice "non riesco a calcolare il percorso". */
    NO_ROUTE,
}

class RouteFailure(val why: Why, detail: String) : Exception(detail)
