package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/**
 * Il viaggio vero, dalla scelta della destinazione all'arrivo: tiene GPS, percorso e voce. Non dipende dallo schermo, quindi va avanti
 * anche spento o con un'altra app davanti: finché c'è un viaggio, [JourneyService] dice ad Android di non fermarci.
 *
 * Si usa solo dal thread principale. Lo schermo legge [trip] quando vuole, e con [screen] sa cosa succede.
 */
class Journey private constructor(private val app: Context) : NavigationListener, LocationListener {
    private val main = Handler(Looper.getMainLooper())
    private val engine = OnlineEngine(BuildConfig.ROUTES)
    private val asking = Executors.newSingleThreadExecutor()
    private val helper = Executors.newSingleThreadExecutor()
    private val latest = AtomicInteger()
    private val lights by lazy { TrafficLights(app.assets.open("semafori.bin").use { it.readBytes() }) }
    /** I semafori dell'ultimo percorso arrivato: contarli su un viaggio lungo prende tempo, quindi si fa mentre lo si legge. */
    private var counted: Pair<List<LL>, List<Double>>? = null
    /** Le strade della mappa attorno a un punto. Le ha lo schermo, finché c'è: a schermo spento ci si accorge un po' più tardi di un'uscita sbagliata. */
    var roadsNear: ((LL) -> List<Road>)? = null
    private val nav = Navigator(::ask, this, { line -> counted?.takeIf { it.first === line }?.second.orEmpty() },
        { p, heading -> roadsNear?.let { RouteFollower.nearest(it(p), p, heading) } })
    val googleKey = GoogleKey(app)
    /** Senza chiave di Google dice le frasi registrate nell'app, senza i nomi delle vie. */
    val voice = Voice(app, googleKey)

    /** Dove si va, null se non c'è un viaggio. */
    var place: Place? = null
        private set
    /** A che punto si è, null finché non arriva il primo percorso. */
    var trip: Trip? = null
        private set
    /** Quando si è vista l'auto dove dice [trip], in millisecondi da quando il telefono è acceso. */
    var seenAt = 0L
        private set
    /** Semafori del percorso, in metri dall'inizio. */
    var routeLights = emptyList<Double>()
        private set
    /** Metri fatti dall'inizio del viaggio, anche fuori dal percorso o su percorsi poi cambiati. */
    var drivenM = 0.0
        private set
    var arrived = false
        private set
    val closedCount get() = nav.closedPresses
    /** Il percorso che si aspetta, null se non serve niente. */
    val wanted get() = nav.wanted

    /** Lo schermo, quando c'è. */
    var screen: NavigationListener? = null
    /** Il viaggio è finito, o qualcuno l'ha fermato: anche dall'avviso di Android, a schermo spento. */
    var ended: (() -> Unit)? = null

    /**
     * A schermo spento il telefono si addormenta tra un dato GPS e l'altro, e in galleria di dati non ne arrivano: senza questo il viaggio
     * smetterebbe di avanzare e la voce tacerebbe fino all'uscita.
     */
    private val awake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "minimapnav:viaggio")
        .apply { setReferenceCounted(false) }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post {
                if (place == null) return@post
                nav.retryNow(now())
                voice.online()
            }
        }
    }

    /** Parte per [to]. Va chiamata con l'app davanti e il permesso della posizione precisa già dato. */
    @SuppressLint("MissingPermission")
    fun start(to: Place, tolls: Boolean, from: Fix) {
        stop()
        place = to
        lastFix = from
        movedAt = now()
        app.startForegroundService(Intent(app, JourneyService::class.java))
        app.getSystemService(LocationManager::class.java).requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        // Il limite serve solo se qualcosa andasse storto: nessun viaggio dura tanto.
        awake.acquire(AWAKE_MS)
        nav.start(to.at, tolls, from)
        main.post(beat)
        Log.i(TAG, "viaggio iniziato")
    }

    fun stop() {
        if (place == null) return
        place = null
        trip = null
        arrived = false
        drivenM = 0.0
        counted = null
        routeLights = emptyList()
        main.removeCallbacks(beat)
        app.getSystemService(LocationManager::class.java).removeUpdates(this)
        app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        awake.release()
        nav.stop()
        latest.incrementAndGet()
        interrupt()
        voice.stop()
        // Se non è ancora partito si ferma da solo: fermarlo prima farebbe chiudere l'app.
        JourneyService.up?.stopSelf()
        // Lo schermo di questo viaggio può essere chiuso da un pezzo quando ne parte un altro: non lo si tiene.
        val tellEnded = ended
        screen = null
        ended = null
        roadsNear = null
        tellEnded?.invoke()
        Log.i(TAG, "viaggio finito")
    }

    /** Il tasto "strada chiusa". Dà la strada che si eviterà, null se non c'è niente da evitare. */
    fun closeRoad(): ClosedRoad? = nav.closeRoad(now())

    fun undoClosed() = nav.undoClosed(now())

    fun setTolls(on: Boolean) = nav.setTolls(on, now())

    private val beat = object : Runnable {
        override fun run() {
            tick()
            if (place != null) main.postDelayed(this, BEAT_MS)
        }
    }

    private fun tick() {
        val now = now()
        val before = trip
        val t = nav.tick(now)
        trip = t
        if (t != null && t.guessed && t.done != before?.done) seenAt = now
        voice.trip.tick(t, now)
        // Dimenticato acceso con l'auto parcheggiata: consumerebbe la batteria tutto il giorno.
        if (now - movedAt > PARKED_MS) stop()
    }

    override fun onLocationChanged(l: Location) {
        val f = fix(l)
        val last = lastFix
        lastFix = f
        // Da fermi il GPS balla: contano solo i metri fatti davvero.
        if (f.speed > 1) {
            movedAt = f.timeMs
            if (last != null) drivenM += Geo.distance(last.at, f.at)
        }
        seenAt = f.timeMs
        nav.onFix(f)
        tick()
    }

    private var lastFix: Fix? = null
    private var movedAt = 0L

    private fun interrupt() {
        val old = engine.open ?: return
        helper.execute { old.disconnect() }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    /** Chiede un percorso in un altro thread. Se intanto ne serve un altro, quello vecchio non parte o viene interrotto. */
    private fun ask(id: Int, request: RouteRequest) {
        latest.set(id)
        interrupt()
        asking.execute {
            if (latest.get() != id) return@execute
            var why = Why.NO_ROUTE
            val route = try {
                Route.parse(engine.route(request), id)
            } catch (e: RouteFailure) {
                Log.w(TAG, "percorso non arrivato: ${e.message}")
                why = e.why
                null
            } catch (e: RuntimeException) {
                // Una risposta fatta in un modo che non conosciamo non deve chiudere l'app. Il testo dell'errore può contenerne un pezzo: non si scrive.
                Log.e(TAG, "percorso illeggibile: ${e.javaClass.simpleName}")
                null
            } catch (e: org.json.JSONException) {
                Log.e(TAG, "percorso illeggibile: ${e.javaClass.simpleName}")
                null
            }
            val on = route?.let { TrafficLights.onLongRoute(it.points, lights::near) }.orEmpty()
            main.post {
                if (latest.get() != id) return@post
                if (route == null) return@post nav.failed(id, why, now())
                counted = route.points to on
                nav.answer(id, route, now())
            }
        }
    }

    // --- Quello che succede: alla voce, e allo schermo se c'è ---

    private fun tell(what: (NavigationListener) -> Unit) {
        what(voice.trip)
        screen?.let(what)
    }

    override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) {
        routeLights = counted?.second.orEmpty()
        trip = nav.tick(now())
        Log.i(TAG, "percorso pronto ($why): ${route.length.toInt()} m, ${route.plan.size} manovre" + if (closedAnyway) ", passa dalla strada chiusa" else "")
        tell { it.routeReady(route, why, closedAnyway) }
    }

    override fun routeFailed(why: Why, ask: Ask) = tell { it.routeFailed(why, ask) }
    override fun closedNoted(closed: ClosedRoad) = tell { it.closedNoted(closed) }
    override fun closedCorrected(closed: ClosedRoad) = tell { it.closedCorrected(closed) }
    override fun gpsLost(inTunnel: Boolean) = tell { it.gpsLost(inTunnel) }
    override fun gpsFound() = tell { it.gpsFound() }

    override fun arrived() {
        arrived = true
        Log.i(TAG, "arrivati")
        tell { it.arrived() }
        // Si lascia il tempo alla voce di dirlo e allo schermo di mostrarlo.
        val done = place
        main.postDelayed({ if (place === done) stop() }, ARRIVED_MS)
    }

    companion object {
        private const val TAG = "MinimapNav"
        private const val BEAT_MS = 200L
        private const val AWAKE_MS = 24 * 3_600_000L
        private const val PARKED_MS = 3 * 3_600_000L
        const val ARRIVED_MS = 8_000L

        @SuppressLint("StaticFieldLeak")
        private var one: Journey? = null

        fun get(context: Context): Journey = one ?: Journey(context.applicationContext).also { one = it }

        /** Il viaggio in corso, senza prepararne uno. */
        fun running(): Journey? = one?.takeIf { it.place != null }

        /** L'ora del viaggio: non cambia se si sposta l'orologio del telefono. */
        fun now() = SystemClock.elapsedRealtime()

        fun fix(l: Location) = Fix(LL(l.latitude, l.longitude), if (l.hasBearing()) Math.toRadians(l.bearing.toDouble()) else null,
            max(0f, l.speed).toDouble(), if (l.hasAccuracy()) l.accuracy.toDouble() else UNKNOWN_M, l.elapsedRealtimeNanos / 1_000_000)

        private const val UNKNOWN_M = 20.0
    }
}
