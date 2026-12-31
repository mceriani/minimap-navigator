package it.minimapnav

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONException
import org.json.JSONObject

/**
 * Sceglie chi calcola il percorso: il telefono, se la sua mappa basta, o la rete.
 *
 * - Partenza e arrivo dentro la mappa: il telefono. La rete serve solo se lui non ci riesce, o se la strada trovata è molto più lunga del
 *   normale: potrebbe esserci un passaggio dall'estero che qui non si vede.
 * - Vicino al confine, o con la mappa ancora incompleta: si chiede a tutti e due, e la rete ha la precedenza se risponde in fretta.
 * - Fuori dalla mappa: solo la rete.
 *
 * Con [first] è il motore di chi cerca strade in più, e passa sempre dopo: appena [first] ha una domanda lascia perdere quella in rete e non ne comincia altre. Un
 * calcolo già cominciato sul telefono invece va finito, perché il motore non si può fermare a metà: [first] aspetta al massimo quello. Per la rete servono due
 * [OnlineEngine], perché ognuno fa una domanda alla volta, e quello di chi passa dopo con un passo più lento.
 */
class TripEngine(private val phone: RouteEngine, private val online: OnlineEngine, private val data: () -> MapData?, private val waitMs: Long = 6_000,
                 private val first: TripEngine? = null) : RouteEngine {
    private enum class Place { INSIDE, EDGE, OUTSIDE }

    /** L'ultima richiesta non si poteva fare con la mappa del telefono: senza rete quella strada non c'è, e riprovare non basta. */
    @Volatile var outside = false
        private set
    /** Chi ha dato l'ultima risposta. */
    @Volatile var fromPhone = false
        private set
    private val asking = Executors.newCachedThreadPool { r -> Thread(r, "percorso-rete").apply { isDaemon = true } }
    /** Le domande in corso, comprese quelle che aspettano il loro turno. */
    private val questions = AtomicInteger()
    /** Chi passa dopo. */
    @Volatile private var behind: TripEngine? = null

    init { first?.behind = this }

    override fun route(request: RouteRequest): String {
        questions.incrementAndGet()
        try {
            // Chiudere un collegamento può farsi aspettare: in un altro thread.
            behind?.takeIf { it.busy }?.let { asking.execute(it::interrupt) }
            return find(request)
        } finally {
            questions.decrementAndGet()
        }
    }

    private fun yields() {
        if (first != null && first.questions.get() > 0) throw RouteFailure(Why.NO_ANSWER, "prima il viaggio")
    }

    private fun askPhone(request: RouteRequest): String { yields(); return phone.route(request) }

    private fun askNet(request: RouteRequest): String { yields(); return online.route(request) }

    private fun find(request: RouteRequest): String {
        fromPhone = false
        val place = data()?.withMap { live -> if (live == null) null else place(live, request) }
        outside = place == Place.OUTSIDE
        return when (place) {
            null, Place.OUTSIDE -> askNet(request)
            Place.EDGE -> both(request)
            Place.INSIDE -> {
                val answer = try { askPhone(request) } catch (e: RouteFailure) {
                    try { return askNet(request) } catch (o: RouteFailure) {
                        // Chi ha guardato tutta la mappa e non ha trovato niente ne sa più di una rete che non risponde.
                        throw if (e.why == Why.NO_ROUTE) e else o
                    }
                }
                if (detour(request, answer)) shorter(answer, request) else answer.also { fromPhone = true }
            }
        }
    }

    /** Lascia perdere la richiesta in rete che sta andando. */
    fun interrupt() { online.open?.disconnect() }

    /** true se c'è qualcosa da lasciar perdere. */
    val busy get() = online.open != null

    private fun place(live: MapData.Live, r: RouteRequest): Place {
        if (!live.covers(r.from) || !live.covers(r.to)) return Place.OUTSIDE
        return if (!live.whole || live.border(r.from) == true || live.border(r.to) == true) Place.EDGE else Place.INSIDE
    }

    private fun both(request: RouteRequest): String {
        val start = System.nanoTime()
        val net = asking.submit(Callable { askNet(request) })
        val mine = try { askPhone(request) } catch (e: RouteFailure) { null }
        // Se il telefono non ce l'ha fatta si aspetta la rete quanto serve.
        return fromNet(net, if (mine == null) null else waitMs - (System.nanoTime() - start) / 1_000_000) ?: mine!!.also { fromPhone = true }
    }

    /** Tra [mine] e la strada della rete, quella che ci mette meno. */
    private fun shorter(mine: String, request: RouteRequest): String {
        val other = fromNet(asking.submit(Callable { askNet(request) }), waitMs)
        return if (other != null && summary(other).second < summary(mine).second) other else mine.also { fromPhone = true }
    }

    /** La risposta della rete, o null se non arriva entro [ms]. Con [ms] null si aspetta, e se la rete non risponde è un errore. */
    private fun fromNet(net: java.util.concurrent.Future<String>, ms: Long?): String? = try {
        if (ms == null) net.get() else net.get(maxOf(ms, 0), TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
        net.cancel(true)
        interrupt()
        null
    } catch (e: ExecutionException) {
        if (ms == null) throw (e.cause as? RouteFailure ?: RouteFailure(Why.NO_ANSWER, "${e.cause?.javaClass?.simpleName}")) else null
    }

    /** true se la strada è così lunga, rispetto alla linea d'aria, che conviene sentire anche la rete. Con le strade chiuse è normale: non si guarda. */
    private fun detour(request: RouteRequest, answer: String): Boolean {
        val straight = Geo.distance(request.from, request.to)
        return request.avoid.isEmpty() && straight > FAR_M && summary(answer).first > straight * DETOUR
    }

    /** Metri e secondi del percorso. */
    private fun summary(answer: String): Pair<Double, Double> = try {
        JSONObject(answer).getJSONArray("routes").getJSONObject(0).let { it.getDouble("distance") to it.getDouble("duration") }
    } catch (e: JSONException) {
        0.0 to Double.MAX_VALUE
    }

    private companion object {
        const val FAR_M = 10_000
        /** Le strade vere sono lunghe di solito da 1,2 a 1,6 volte la linea d'aria, di più solo in montagna. */
        const val DETOUR = 2.2
    }
}
