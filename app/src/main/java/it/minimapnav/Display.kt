package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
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
    /**
     * Tutto quello che succede sul thread del display passa da qui: i lavori mandati dal resto dell'app, le risposte del Bluetooth, le notizie di Android. Così un
     * errore, dovunque sia, lo prende [guard] e non chiude l'app.
     */
    private val handler = object : Handler(thread.looper) {
        override fun dispatchMessage(msg: Message) = guard.run { super.dispatchMessage(msg) }
    }
    private val guard: DisplayGuard = DisplayGuard({ what, e -> Log.e(TAG, what, e) }, { Journey.now() }, { ms, f -> handler.postDelayed(f, ms) }, { traveling }, { device.hold(guard.tooMany) }, { device.release() })
    private val drawing = Executors.newSingleThreadExecutor { r -> Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "display-disegni") }

    /** Le strade attorno all'auto. Le chiede solo quando il display è collegato. */
    private val tiles get() = PhoneMap.around

    /** L'aspetto da mostrare: lo stesso scelto sul telefono. */
    var look = DisplayTrip.Look(RadarStyle.ALL[0], MapStyle.Detail.MED, MapStyle.Option.DEFAULT)
    /** L'ultima posizione del GPS, da aggiornare a ogni dato: serve finché non c'è un percorso. */
    var fix: Fix? = null
    /** Quanto correggere la luce, in passi di [DisplayLight]. */
    var light = 0
    /** Chiamata a ogni cambio di [status]. */
    var changed: ((DisplayDevice.Status) -> Unit)? = null
    var status = DisplayDevice.Status.OFF
        private set
    /** Versioni e capacità del display collegato. */
    var hello: FromDisplay.Hello? = null
        private set
    /** Quarti di giro dell'immagine in senso orario; null finché il display non lo dice. */
    var turn: Int? = null
        private set
    /** Il permesso è stato chiesto e Android ha risposto, da quando l'app è aperta. */
    var asked = false
    private var running = false
    /** C'è un viaggio, anche simulato. Lo legge anche il thread del display. */
    @Volatile private var traveling = false
    /** L'app è davanti. */
    private var front = false

    private val lights by lazy { TrafficLights(app.assets.open("semafori.bin").use { it.readBytes() }) }

    private val world = object : DisplayTrip.World {
        override fun want(tiles: Collection<TileId>) { this@Display.tiles.want(tiles, NearTiles.DISPLAY) }
        override fun get(tiles: Collection<TileId>) = this@Display.tiles.get(tiles)
        override fun raw(tile: TileId) = this@Display.tiles.raw(tile)
        override fun lights(near: LL, meters: Double) = lights.near(near, meters)
        override fun closeRoad() {
            main.post { if (Journey.running()?.closeRoad() == null) handler.post { trip.nothingClosed() } }
        }
        override fun undoClosed() {
            main.post { Journey.running()?.undoClosed() }
        }
        // Vale solo per la proposta che si vedeva: nel frattempo può essercene un'altra, o nessuna.
        override fun takeFaster(f: FasterRoute) {
            main.post {
                val j = Journey.running()
                if (j == null || j.traffic.offer !== f || !j.takeFaster()) handler.post { trip.fasterGone() }
            }
        }
        override fun refuseFaster(f: FasterRoute) {
            main.post { Journey.running()?.traffic?.let { if (it.offer === f) it.refuse() } }
        }
    }

    // --- Solo sul thread del display
    private val listener = object : DisplayLink.Listener {
        override fun touched(action: Int, token: Long): Int = trip.touched(action, token)
        override fun greeted(display: FromDisplay.Hello) {
            Log.i(TAG, "display collegato: firmware ${display.p4}, radio ${display.c6}, chip ${display.chipRevision}, protocollo ${display.major}.${display.minor}")
            main.post { hello = display }
        }
        override fun told(s: FromDisplay.Status) {
            main.post {
                if (turn == s.turn) return@post
                turn = s.turn
                changed?.invoke(status)
            }
        }
        override fun updated(u: FromDisplay.Update) { main.post { onUpdate?.invoke(u) } }
    }
    private val link = DisplayLink("${BuildConfig.VERSION_NAME} ${BuildConfig.GIT_SHA}", listener)
    private val device: DisplayDevice by lazy { DisplayDevice(app, handler, link) { s -> main.post { told(s) } } }
    private val trip: DisplayTrip = DisplayTrip(link, world, work = { drawing.execute(it) }, back = { handler.post(it) })
    /** Lo stato più recente non ancora letto: se il thread è in ritardo quelli vecchi non servono. */
    private val latest = DisplayNewest<DisplayTrip.Now>()

    /** Notizie di un aggiornamento del firmware. */
    var onUpdate: ((FromDisplay.Update) -> Unit)? = null

    /** L'app è tornata davanti, o non lo è più. */
    fun front(on: Boolean) {
        front = on
        needed()
    }

    /** È partito o finito un viaggio. */
    fun journeyChanged() = needed()

    /** Senza l'app davanti il display serve solo in un viaggio vero: una simulazione si ferma quando si esce. */
    private fun needed() {
        main.removeCallbacks(later)
        traveling = Journey.running() != null
        when {
            front || Journey.running()?.simulated == false -> start()
            // Il codice si scrive in una finestra di Android, che può coprire l'app: scollegarsi adesso lo renderebbe inutile.
            status == DisplayDevice.Status.PAIRING -> main.postDelayed(later, PAIRING_MS)
            else -> stop()
        }
    }

    private val later = Runnable { needed() }

    /** Tiene aperto il collegamento, se un display è stato abbinato. Se era già partito riprova subito: chi sta per guidare non deve aspettare la prossima prova. */
    private fun start() {
        if (running) {
            handler.post {
                if (guard.tooMany) guard.again()
                device.hurry()
            }
            return
        }
        running = true
        handler.post {
            guard.again()
            device.start()
        }
        main.post(beat)
    }

    private fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(beat)
        handler.post { device.stop() }
    }

    /** Cerca un display nuovo. Il permesso ([DisplayDevice.PERMISSIONS]) va chiesto prima. */
    fun pair() {
        start()
        handler.post {
            guard.again()
            device.pair()
        }
    }

    /** Per chi monta lo schermo con le prese da un'altra parte: quarti di giro in senso orario. Il display se lo ricorda. */
    fun turn(quarters: Int) = handler.post { link.turn(quarters) }

    fun forget() = handler.post { device.forget() }

    fun update(f: DisplayLink.Firmware) = handler.post { link.update(f) }

    private fun told(s: DisplayDevice.Status) {
        val before = status
        status = s
        if (s != DisplayDevice.Status.READY) {
            hello = null
            turn = null
            // Nessuno le guarda: la memoria serve al resto. Dal thread del display, dopo l'ultimo disegno chiesto.
            if (before == DisplayDevice.Status.READY) handler.post { tiles.want(emptyList(), NearTiles.DISPLAY) }
        }
        changed?.invoke(s)
    }

    private val beat = object : Runnable {
        override fun run() {
            if (!running) return
            if (status == DisplayDevice.Status.READY) {
                try { if (latest.put(now())) handler.post(step) } catch (e: RuntimeException) { handler.post { guard.failed(e) } }
            }
            main.postDelayed(this, BEAT_MS)
        }
    }

    private val step = Runnable {
        val n = latest.take() ?: return@Runnable
        trip.step(Journey.now(), n)
        trip.trouble.take()?.let { Log.e(TAG, "disegno per il display saltato", it) }
        device.pump()
    }

    private fun now(): DisplayTrip.Now {
        val j = Journey.running()
        val f = fix
        return DisplayTrip.Now(look, f, if (f == null) 0.0 else (Journey.now() - f.timeMs) / 1000.0, traveling = j != null, trip = j?.trip,
            tripAgo = if (j == null) 0.0 else (j.clock() - j.seenAt) / 1000.0, lights = j?.routeLights.orEmpty(), drivenM = j?.drivenM ?: 0.0, arrived = j?.arrived == true, wanted = j?.wanted,
            simulated = j?.simulated == true, paused = j?.paused == true, times = j?.times ?: 1, online = online(),
            leftS = j?.leftS, queues = j?.traffic?.queues ?: Queues.OFF, faster = j?.traffic?.offer, utcMs = System.currentTimeMillis(), light = light, arrival = ::arrival)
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
        private const val PAIRING_MS = 60_000L

        @SuppressLint("StaticFieldLeak")
        private var one: Display? = null

        fun get(context: Context): Display = one ?: Display(context.applicationContext).also { one = it }
    }
}
