package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Il display rotondo, per il resto dell'app: mette insieme il Bluetooth ([DisplayDevice]), il dialogo ([DisplayLink]) e quello che si vede ([DisplayTrip]).
 * Va avanti anche con lo schermo del telefono spento, finché un viaggio tiene viva l'app.
 *
 * Si usa solo dal thread principale. Il suo lavoro lo fa in due thread suoi: uno per il collegamento, che deve rispondere subito, e uno per i disegni.
 */
class Display private constructor(private val app: Context) : NavigationListener {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("display", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val drawing = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "display-disegni") }

    /** Le strade attorno all'auto. Le chiede solo quando il display è collegato. */
    @Volatile var tiles: Tiles? = null

    /** Da dove vengono i riquadri: vedi [NearTiles]. Le funzioni sono chiamate da thread diversi. */
    interface Tiles {
        fun want(tiles: Collection<TileId>)
        fun get(tiles: Collection<TileId>): Map<TileId, RoadTile>
        fun raw(tile: TileId): ByteArray?
    }

    /** L'aspetto da mostrare: lo stesso scelto sul telefono. */
    var look = DisplayTrip.Look(RadarStyle.ALL[0], MapStyle.Detail.MED, MapStyle.Option.DEFAULT)
    /** L'ultima posizione del GPS, da aggiornare a ogni dato: serve finché non c'è un percorso. */
    var fix: Fix? = null
    /** Chiamata a ogni cambio di [status]. */
    var changed: ((DisplayDevice.Status) -> Unit)? = null
    var status = DisplayDevice.Status.OFF
        private set
    /** Versioni e capacità del display collegato. */
    var hello: FromDisplay.Hello? = null
        private set
    private var running = false

    private val lights by lazy { TrafficLights(app.assets.open("semafori.bin").use { it.readBytes() }) }

    private val world = object : DisplayTrip.World {
        override fun want(tiles: Collection<TileId>) { this@Display.tiles?.want(tiles) }
        override fun get(tiles: Collection<TileId>) = this@Display.tiles?.get(tiles).orEmpty()
        override fun raw(tile: TileId) = this@Display.tiles?.raw(tile)
        override fun lights(near: LL, meters: Double) = lights.near(near, meters)
        override fun closeRoad() {
            main.post { if (Journey.running()?.closeRoad() == null) handler.post { trip.nothingClosed() } }
        }
        override fun undoClosed() {
            main.post { Journey.running()?.undoClosed() }
        }
    }

    // --- Solo sul thread del display
    private val listener = object : DisplayLink.Listener {
        override fun touched(action: Int, token: Long): Int = trip.touched(action, token)
        override fun greeted(display: FromDisplay.Hello) {
            Log.i(TAG, "display collegato: firmware ${display.p4}, radio ${display.c6}, chip ${display.chipRevision}, protocollo ${display.major}.${display.minor}")
            main.post { hello = display }
        }
        override fun updated(u: FromDisplay.Update) { main.post { onUpdate?.invoke(u) } }
    }
    private val link = DisplayLink("${BuildConfig.VERSION_NAME} ${BuildConfig.GIT_SHA}", listener)
    private val device: DisplayDevice by lazy { DisplayDevice(app, handler, link) { s -> main.post { told(s) } } }
    private val trip: DisplayTrip = DisplayTrip(link, world, work = { drawing.execute(it) }, back = { handler.post(it) })
    /** Lo stato più recente non ancora letto: se il thread è in ritardo quelli vecchi non servono. */
    @Volatile private var latest: DisplayTrip.Now? = null

    /** Notizie di un aggiornamento del firmware. */
    var onUpdate: ((FromDisplay.Update) -> Unit)? = null

    /**
     * Tiene aperto il collegamento, se un display è stato abbinato. Da chiamare quando l'app torna davanti e quando parte un viaggio, anche se era già partito:
     * chi sta per guidare non deve aspettare la prossima prova.
     */
    fun start() {
        if (running) {
            handler.post { device.hurry() }
            return
        }
        running = true
        handler.post { device.start() }
        main.post(beat)
    }

    /** L'app non è più davanti e non c'è un viaggio: il display non ha niente da mostrare. */
    fun stop() {
        running = false
        main.removeCallbacks(beat)
        handler.post { device.stop() }
    }

    /** Cerca un display nuovo. Il permesso ([DisplayDevice.PERMISSIONS]) va chiesto prima. */
    fun pair() {
        start()
        handler.post { device.pair() }
    }

    fun forget() = handler.post { device.forget() }

    fun update(f: DisplayLink.Firmware) = handler.post { link.update(f) }

    private fun told(s: DisplayDevice.Status) {
        status = s
        if (s != DisplayDevice.Status.READY) hello = null
        changed?.invoke(s)
    }

    private val beat = object : Runnable {
        override fun run() {
            if (!running) return
            if (status == DisplayDevice.Status.READY) {
                val waiting = latest != null
                latest = now()
                if (!waiting) handler.post(step)
            }
            main.postDelayed(this, BEAT_MS)
        }
    }

    private val step = Runnable {
        val n = latest ?: return@Runnable
        latest = null
        trip.step(Journey.now(), n)
        trip.trouble?.let {
            trip.trouble = null
            Log.e(TAG, "disegno per il display saltato", it)
        }
        device.pump()
    }

    private fun now(): DisplayTrip.Now {
        val j = Journey.running()
        val f = fix
        return DisplayTrip.Now(look, f, if (f == null) 0.0 else (Journey.now() - f.timeMs) / 1000.0, traveling = j != null, trip = j?.trip,
            tripAgo = if (j == null) 0.0 else (j.clock() - j.seenAt) / 1000.0, lights = j?.routeLights.orEmpty(), drivenM = j?.drivenM ?: 0.0, arrived = j?.arrived == true, wanted = j?.wanted,
            simulated = j?.simulated == true, paused = j?.paused == true, times = j?.times ?: 1, online = online(), arrival = ::arrival)
    }

    private var onlineAt = 0L
    private var online = true

    /** Chiederlo ad Android dieci volte al secondo non serve. */
    private fun online(): Boolean {
        val now = Journey.now()
        if (now - onlineAt > 1000) {
            onlineAt = now
            val cm = app.getSystemService(ConnectivityManager::class.java)
            online = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
        return online
    }

    private fun arrival(seconds: Double): String {
        val t = Calendar.getInstance().apply { add(Calendar.SECOND, seconds.toInt()) }
        return String.format(Locale.ITALY, "%d:%02d", t.get(Calendar.HOUR_OF_DAY), t.get(Calendar.MINUTE))
    }

    // --- Il viaggio: chi lo tiene ([Journey]) lo racconta anche qui

    override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) { handler.post { trip.routeReady(why, closedAnyway) } }
    override fun routeFailed(why: Why, ask: Ask) { handler.post { trip.routeFailed(why, ask) } }
    override fun closedNoted(closed: ClosedRoad) { handler.post { trip.closedNoted(closed.name) } }
    override fun closedCorrected(closed: ClosedRoad) { handler.post { trip.closedCorrected(closed.name) } }
    override fun gpsLost(inTunnel: Boolean) { handler.post { trip.gpsLost(inTunnel) } }

    companion object {
        private const val TAG = "MinimapNav"
        private const val BEAT_MS = 100L

        @SuppressLint("StaticFieldLeak")
        private var one: Display? = null

        fun get(context: Context): Display = one ?: Display(context.applicationContext).also { one = it }
    }
}
