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
 * Può anche essere una simulazione: stesso percorso, stesse indicazioni e stessa voce, ma le posizioni le dà un'auto finta e si può mettere in
 * pausa. Quella va avanti solo con lo schermo davanti, senza [JourneyService].
 *
 * Si usa solo dal thread principale. Lo schermo legge [trip] quando vuole, e con [screen] sa cosa succede.
 */
class Journey private constructor(private val app: Context) : NavigationListener, LocationListener {
    private val main = Handler(Looper.getMainLooper())
    private val engine get() = PhoneMap.engine
    private val asking = Executors.newSingleThreadExecutor()
    private val helper = Executors.newSingleThreadExecutor()
    private val latest = AtomicInteger()
    /** I semafori dell'ultimo percorso arrivato: contarli su un viaggio lungo prende tempo, quindi si fa mentre lo si legge. */
    private var counted: Pair<List<LL>, List<Double>>? = null
    /** Le strade della mappa attorno a un punto. Le ha lo schermo, finché c'è: a schermo spento ci si accorge un po' più tardi di un'uscita sbagliata. */
    var roadsNear: ((LL) -> List<Road>)? = null
    private val nav = Navigator(::ask, this, { line -> counted?.takeIf { it.first === line }?.second.orEmpty() },
        { p, heading -> roadsNear?.let { RouteFollower.nearest(it(p), p, heading) } })
    val googleKey = GoogleKey(app)
    /** Senza chiave di Google dice le frasi registrate nell'app, senza i nomi delle vie. */
    val voice = Voice(app, googleKey)

    private val traffics = Executors.newSingleThreadExecutor()
    private val candidates = AtomicInteger(CANDIDATES)
    private val quota = app.getSharedPreferences("traffico", Context.MODE_PRIVATE).let { p ->
        TrafficQuota({ p.getString("richieste", null) }, { p.edit().putString("richieste", it).apply() })
    }
    /** Le code di Google, e una strada più veloce da proporre. Spento finché non lo si accende dal menu. */
    val traffic = Traffic(GoogleRoutes(BuildConfig.TRAFFIC, quota, ::trafficKey, googleKey::sign), ::candidate, quota::left,
        { traffics.execute(it) }, { main.post(it) }, { TrafficLights.onLongRoute(it, PhoneMap.lights()::near) })
    private val ride = object : Traffic.Ride {
        override val tolls get() = nav.tolls
        override val busy get() = nav.wanted != null || arrived
        override fun request() = nav.request()
        override fun closed() = nav.closedRoads.toList().takeIf { it.isNotEmpty() }?.let { all -> { r: Route -> all.any { it.check(r) != ClosedRoad.Check.GOOD } } }
    }
    /** La chiave per il traffico, null se manca. */
    fun trafficKey(): String? = if (GoogleRoutes.FAKE) GoogleRoutes.FAKE_KEY else googleKey.get()

    /** Secondi all'arrivo, contando le code se si sanno. */
    val leftS get() = trip?.let { traffic.leftS(it, clock()) }

    /** Una strada diversa da provare. Il motore è lo stesso, ma non deve sembrare che abbia risposto alla domanda del viaggio. */
    private fun candidate(request: RouteRequest): Route? = try {
        Route.parse(PhoneMap.search.route(request), candidates.incrementAndGet())
    } catch (e: org.json.JSONException) {
        null
    }

    /** Chi guida ha scelto la strada più veloce. False se intanto non si può più prendere. */
    fun takeFaster(): Boolean {
        val o = traffic.accept() ?: return false
        counted = o.route.points to o.lights
        return nav.switchTo(o.route, o.leaves, o.rejoin).also { Log.i(TAG, if (it) "strada più veloce scelta" else "strada più veloce non più buona") }
    }

    /** Dove si va, null se non c'è un viaggio. */
    var place: Place? = null
        private set
    /** A che punto si è, null finché non arriva il primo percorso. */
    var trip: Trip? = null
        private set
    /** Quando si è vista l'auto dove dice [trip], con l'ora di [clock]. */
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

    /** L'auto finta, se il viaggio è una simulazione. */
    private var car: SimulatedCar? = null
    private var pace: SimulatedCar.Pace? = null
    val simulated get() = car != null
    var paused = false
        private set
    /** Quante volte più in fretta del vero va la simulazione. */
    var times = 1
        private set
    /** L'ora di [clock] all'ultimo cambio di passo, e quella vera. */
    private var clockAt = 0L
    private var realAt = 0L

    /** L'ora del viaggio. In una simulazione sta ferma durante la pausa e corre quando la si manda avanti veloce. */
    fun clock() = if (simulated) clockAt + (now() - realAt) * (if (paused) 0 else times) else now()

    private fun setPace(paused: Boolean, times: Int) {
        clockAt = clock()
        realAt = now()
        this.paused = paused
        this.times = times
        // Andando più in fretta del vero le frasi arriverebbero tardi e una sull'altra.
        voice.silent = times > 1
    }

    /** Manda avanti la simulazione più in fretta, fino a [TIMES_MAX] volte, poi di nuovo al passo vero. */
    fun faster() {
        if (simulated && !arrived) setPace(paused, if (times >= TIMES_MAX) 1 else times * 2)
    }

    /** Ferma e fa ripartire una simulazione. Un viaggio vero non si ferma. */
    fun pause(on: Boolean) {
        if (!simulated || on == paused) return
        setPace(on, times)
        Log.i(TAG, if (on) "simulazione in pausa" else "simulazione ripresa")
    }

    /** Lo schermo, quando c'è. */
    var screen: NavigationListener? = null
    /** Il display rotondo: a differenza dello schermo resta sempre, anche quando l'app sul telefono è chiusa. */
    private val display by lazy { Display.get(app) }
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
                nav.retryNow(clock())
                voice.online()
            }
        }
    }

    /**
     * Parte per [to]. Va chiamata con l'app davanti e, se il viaggio non è [simulated], con il permesso della posizione precisa già dato: una
     * simulazione non usa il GPS.
     */
    @SuppressLint("MissingPermission")
    fun start(to: Place, tolls: Boolean, from: Fix, simulated: Boolean = false) {
        stop()
        place = to
        PhoneMap.traveling = true
        lastFix = from
        movedAt = now()
        if (simulated) {
            clockAt = movedAt
            realAt = movedAt
            car = SimulatedCar(from)
        } else {
            app.startForegroundService(Intent(app, JourneyService::class.java))
            app.getSystemService(LocationManager::class.java).requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            // Il limite serve solo se qualcosa andasse storto: nessun viaggio dura tanto.
            awake.acquire(AWAKE_MS)
        }
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        nav.start(to.at, tolls, from)
        display.fix = from
        display.journeyChanged()
        main.post(beat)
        Log.i(TAG, if (simulated) "viaggio simulato iniziato" else "viaggio iniziato")
    }

    fun stop() {
        if (place == null) return
        place = null
        PhoneMap.traveling = false
        MapJob.resume(app)
        trip = null
        arrived = false
        // Il posto dell'auto finta non è quello dove si è: il display aspetta il prossimo dato del GPS.
        if (simulated) display.fix = null
        car = null
        pace = null
        paused = false
        times = 1
        voice.silent = false
        drivenM = 0.0
        counted = null
        routeLights = emptyList()
        main.removeCallbacks(beat)
        app.getSystemService(LocationManager::class.java).removeUpdates(this)
        app.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        awake.release()
        traffic.stop()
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
        display.journeyChanged()
        Log.i(TAG, "viaggio finito")
    }

    /** Il tasto "strada chiusa". Dà la strada che si eviterà, null se non c'è niente da evitare. */
    fun closeRoad(): ClosedRoad? = nav.closeRoad(clock())

    fun undoClosed() = nav.undoClosed(clock())

    fun setTolls(on: Boolean) = nav.setTolls(on, clock())

    private val beat = object : Runnable {
        override fun run() {
            if (!paused) {
                car?.drive(clock())?.let(::seen)
                tick()
            }
            if (place != null) main.postDelayed(this, BEAT_MS)
        }
    }

    private fun tick() {
        if (place == null) return
        val now = clock()
        val before = trip
        val t = nav.tick(now)
        trip = t
        if (t != null && t.guessed && t.done != before?.done) seenAt = now
        // La voce ha l'ora vera: è quella con cui decide se una frase è ormai in ritardo.
        voice.trip.tick(t, now())
        // Un'auto finta non è in nessuna coda, e le richieste a Google sono contate.
        if (!simulated) traffic.tick(t, ride, now)
        // Dimenticato acceso con l'auto parcheggiata: consumerebbe la batteria tutto il giorno. All'arrivo invece si lascia il tempo alla voce
        // di dirlo e allo schermo di mostrarlo.
        if (now - movedAt > PARKED_MS || arrived && now - arrivedAt > ARRIVED_MS) stop()
    }

    override fun onLocationChanged(l: Location) {
        seen(fix(l))
        tick()
    }

    private fun seen(f: Fix) {
        val last = lastFix
        lastFix = f
        display.fix = f
        // Da fermi il GPS balla: contano solo i metri fatti davvero.
        if (f.speed > 1) {
            movedAt = f.timeMs
            if (last != null) drivenM += Geo.distance(last.at, f.at)
        }
        seenAt = f.timeMs
        nav.onFix(f)
    }

    private var lastFix: Fix? = null
    private var movedAt = 0L
    private var arrivedAt = 0L

    private fun interrupt() {
        if (engine.busy) helper.execute { engine.interrupt() }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    /** Chiede un percorso in un altro thread. Se intanto ne serve un altro, quello vecchio non parte o viene interrotto. */
    private fun ask(id: Int, request: RouteRequest) {
        latest.set(id)
        interrupt()
        val simulated = simulated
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
            val on = route?.let { TrafficLights.onLongRoute(it.points, PhoneMap.lights()::near) }.orEmpty()
            val speeds = route?.takeIf { simulated }?.let(SimulatedCar::Pace)
            main.post {
                if (latest.get() != id) return@post
                if (route == null) return@post nav.failed(id, why, clock())
                counted = route.points to on
                pace = speeds
                nav.answer(id, route, clock())
            }
        }
    }

    // --- Quello che succede: alla voce, e allo schermo se c'è ---

    private fun tell(what: (NavigationListener) -> Unit) {
        what(voice.trip)
        screen?.let(what)
        what(display)
    }

    override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) {
        routeLights = counted?.second.orEmpty()
        pace?.let { car?.follow(it) }
        trip = nav.tick(clock())
        // L'ora di prima parlava di un'altra strada: via subito.
        if (!simulated) traffic.tick(trip, ride, clock())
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
        // L'arrivo si vede e si sente al passo vero.
        if (simulated) setPace(paused, 1)
        arrivedAt = clock()
        Log.i(TAG, "arrivati")
        tell { it.arrived() }
    }

    companion object {
        private const val TAG = "MinimapNav"
        private const val BEAT_MS = 200L
        private const val AWAKE_MS = 24 * 3_600_000L
        private const val PARKED_MS = 3 * 3_600_000L
        const val ARRIVED_MS = 8_000L
        /** I numeri delle strade candidate, lontani da quelli dei percorsi chiesti: le manovre si distinguono da lì. */
        private const val CANDIDATES = 500_000
        private const val TIMES_MAX = 4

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
