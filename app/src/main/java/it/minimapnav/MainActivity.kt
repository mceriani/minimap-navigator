package it.minimapnav

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.PointF
import android.graphics.RectF
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Minimappa con la posizione vera dal GPS e le strade vere (OpenStreetMap, tramite OpenFreeMap).
 * Tasti sullo schermo: stile, vista tonda o intera, simulazione di un viaggio verso una destinazione o sulle strade vicine.
 */
class MainActivity : Activity(), LocationListener, Choreographer.FrameCallback {

    companion object {
        private const val TAG = "MinimapNav"
        /** Lunghezza del viaggio simulato, in metri. */
        private const val TRIP_DEFAULT_M = 5000.0
        /** La seconda manovra si annuncia ("Poi") se arriva entro questi metri dalla prima. */
        private const val THEN_MAX_M = 150.0
        /** Se la posizione nuova è più lontana di così, la mappa ci salta invece di scivolare. */
        private const val JUMP_M = 200.0
        /** Da una posizione più vecchia o più imprecisa di così non si parte: il percorso comincerebbe dal posto sbagliato. */
        private const val START_AGE_MS = 15_000L
        private const val START_ACCURACY_M = 60.0
        /** Quanto una destinazione aspetta il GPS prima che si rinunci. */
        private const val PENDING_MS = 5 * 60_000L
        private const val ASK_NOTES = 2
        /** Per quanto resta il tasto "Annulla" dopo aver segnalato una strada chiusa. */
        private const val UNDO_MS = 12_000L
        private const val ROADS_WAIT_MS = 12_000L
        /** Quanto davanti al centro della freccia comincia la linea del percorso: sotto la sua punta, che arriva a 18. */
        private const val ROUTE_START_DP = 8.0
        /** Quanta strada davanti si colora: più di quella che entra nello schermo a qualsiasi velocità. */
        private const val ROUTE_SHOWN_M = 4000.0
        /** Quanto aspettare le strade quando si chiede la simulazione. */
        private const val DEMO_WAIT_MS = 30_000L
        private const val NO_GPS_NOTE_MS = 3000L
        /** Una simulazione lasciata indietro per così tanto non si riprende: riaprendo l'app in auto non deve sembrare un viaggio vero. */
        private const val AWAY_MS = 10 * 60_000L
        /** Messa in pausa apposta, invece, si aspetta di più: si può essere usciti per scrivere quello che si è visto. */
        private const val AWAY_PAUSED_MS = 60 * 60_000L
        /** Semafori: quanti metri attorno all'auto, ogni quanti rifare la ricerca, e quanto stanno di fianco alla linea. */
        private const val LIGHTS_M = 2500.0
        private const val LIGHTS_EVERY_M = 500.0
        private const val PARKINGS_EVERY_M = 200.0
        /** Quanto spesso, al massimo, si rifanno rotonde, raccordi e strada percorsa. */
        private const val PICTURE_EVERY_MS = 700L
        /** Un fotogramma più lungo di così si vede come uno scatto. */
        private const val SLOW_FRAME_S = 0.025
        private const val LIGHT_ASIDE_DP = 19.0
        /** Quanto resta la scritta "Arrivato!", con la mappa ferma sull'arrivo. */
        private const val ARRIVED_MS = 3000L
        /** Fino a che distanza dall'auto mettere le frecce dei sensi unici. */
        private const val ARROWS_M = 1400.0
        /** Le frecce si ricalcolano quando l'auto si è spostata di così. */
        private const val ARROWS_EVERY_M = 400.0
        /** Quanto attorno all'auto e alla fine del viaggio servono le strade: più della ricerca del percorso, che guarda 600 m avanti. */
        private const val NEAR_M = 1700.0
        /** Vista inclinata: quanto percorso davanti può servire, e quanto vicino all'auto cercare la strada dove si è. */
        private const val TILT_SHOWN_M = 2500.0
        /** Più di così la mappa non resta coperta tra una vista e l'altra, anche se quella nuova non ha ancora disegnato. */
        private const val VEIL_MAX_MS = 2500L
        private const val STREET_M = 25.0
    }

    private lateinit var mapView: MapView
    private lateinit var hud: HudView
    private lateinit var search: SearchPanel
    private lateinit var voicePanel: VoicePanel
    private var map: MapLibreMap? = null
    private val main = Handler(Looper.getMainLooper())
    /** Strade, nomi e parcheggi attorno all'auto, letti per conto nostro. */
    private val nearTilesMade = lazy { NearTiles(File(cacheDir, "riquadri"), MapStyle.SOURCE_URL) }
    private val nearTiles by nearTilesMade
    private val routeSearch = Executors.newSingleThreadExecutor()
    /** Solo per [routeSearch]. */
    private val ringsAround = RingsAround()
    private val prefs by lazy { getSharedPreferences("impostazioni", MODE_PRIVATE) }
    private var styleIndex = 0
    private var detail = MapStyle.Detail.MED
    private var options: Set<MapStyle.Option> = MapStyle.Option.DEFAULT

    // Posizione voluta (dall'ultimo GPS) e posizione mostrata, che la insegue in modo fluido.
    private var hasFix = false
    /** Fino a questo momento la mappa resta ferma dov'è arrivata la simulazione. */
    private var holdUntil = 0L
    private var tLat = 0.0
    private var tLon = 0.0
    private var tHeading = 0.0
    private var tSpeed = 0f
    private var lat = 0.0
    private var lon = 0.0
    private var heading = 0.0
    private var speed = 0f
    private var zoom = 0.0
    private var lastFrameNanos = 0L
    private var lastStreetCheck = 0L

    private var demo: DemoDrive? = null
    /** La vista inclinata, se accesa. Non è ancora nel menu: si accende solo dalle prove (extra "inclinata": 1 notte, 2 giorno). */
    private var tilt: TiltMap? = null
    /** La vista inclinata se è lei che si vede adesso: dove non è pronta la mappa si guarda dall'alto, con gli stessi colori. */
    private val tiltShown get() = tilt?.takeIf { hud.tilted }
    private val tiltSwitch = TiltSwitch()
    /** Copre la mappa mentre si passa da una vista all'altra. */
    private lateinit var veil: View
    private var veilSince = 0L
    private var flatStyle: Style? = null
    private var tiltChecked = 0L
    /** Il viaggio vero, che va avanti anche senza questo schermo, e come lo si disegna quando c'è. */
    private val journey by lazy { Journey.get(this) }
    private var live: LiveDrive? = null
    /** Il viaggio da mostrare, vero o simulato. */
    private val ride: Ride? get() = demo ?: live?.takeIf { it.current() != null }
    /** L'auto scorre sulla linea del viaggio, e non dove dice il GPS. */
    private val onLine get() = demo != null || live?.onLine == true
    /** Si guarda un viaggio finto: il GPS vero non serve, e non deve spostare niente. */
    private val simulating get() = hud.demoRunning || journey.simulated
    /** C'è un viaggio vero: nessuna simulazione può cominciare. */
    private val traveling get() = Journey.running()?.simulated == false
    private var demoPaused = false
    /** La simulazione è ferma: niente si muove, nemmeno lo zoom, per guardare con calma. */
    private val paused get() = demoPaused || journey.paused

    // Stato per i messaggi in alto: vengono ricalcolati di continuo, così spariscono da soli quando il problema finisce.
    private var permissionDenied = false
    /** Android ha dato solo la posizione approssimativa: per navigare non basta. */
    private var onlyApproximate = false
    /** La richiesta si fa una volta per avvio: la sua finestra mette in pausa l'app, e rifarla a ogni ritorno la ripeterebbe. */
    private var permissionAsked = false
    private var gpsDisabled = false
    private var styleError: String? = null
    private var firstFixAt = 0L
    private var lastFixAt = 0L
    private var roadsSeen = false
    private var noMapTold = false
    private var lastRoadCheck = 0L
    private var lastStyleReload = 0L
    private var styleReloadDelay = 60_000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lo schermo resta acceso mentre l'app è aperta (in auto non deve spegnersi).
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        MapLibre.getInstance(this)

        mapView = MapView(this)
        hud = HudView(this)
        val root = FrameLayout(this)
        root.setBackgroundColor(HudView.BACKGROUND)
        root.addView(mapView)
        veil = View(this).apply { alpha = 0f }
        root.addView(veil)
        root.addView(hud)
        search = SearchPanel(this, Photon(BuildConfig.SEARCH), ::goTo, ::simulate) { if (!traveling) toggleDemo() }
        root.addView(search)
        voicePanel = VoicePanel(this, journey.voice, journey.googleKey) { journey.place != null }
        root.addView(voicePanel)
        // I tasti del volume regolano la voce anche quando non sta parlando.
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContentView(root)

        styleIndex = prefs.getInt("style", 0).coerceIn(0, RadarStyle.ALL.size - 1)
        hud.style = RadarStyle.ALL[styleIndex]
        hud.round = prefs.getBoolean("round", false)
        // Per le prove automatiche: vista e stile si possono scegliere all'avvio.
        if (intent.hasExtra("round")) hud.round = intent.getBooleanExtra("round", false)
        hud.sideBars = intent.getBooleanExtra("barre", prefs.getBoolean("side_bars", false))
        hud.solidLabels = prefs.getBoolean("solid_labels", false)
        if (intent.hasExtra("nero")) hud.solidLabels = intent.getBooleanExtra("nero", false)
        detail = MapStyle.Detail.values()[prefs.getInt("detail", 1).coerceIn(0, 1)]
        if (intent.hasExtra("detail")) detail = MapStyle.Detail.values()[intent.getIntExtra("detail", 1).coerceIn(0, 1)]
        hud.detailLabel = detail.label
        options = loadOptions()
        // Rete di sicurezza: se l'ultima opzione cambiata non è stata confermata (l'app si è chiusa
        // nei secondi dopo il cambio, magari per colpa dell'opzione), torno alle ultime opzioni buone.
        if (prefs.contains("options_pending")) {
            prefs.edit().remove("options_pending").commit()
            main.postDelayed({ hud.showBanner("Ultima opzione annullata: l'app si era chiusa", 6000) }, 1500)
            Log.i(TAG, "opzioni in sospeso annullate al riavvio")
        }
        // Per le prove automatiche: "all" accende tutto, altrimenti nomi separati da virgole.
        intent.getStringExtra("options")?.let { o ->
            options = if (o == "all") MapStyle.Option.MENU.toSet()
            else o.split(",").mapNotNull { n -> MapStyle.Option.MENU.firstOrNull { it.name == n.trim() } }.toSet()
        }
        hud.options = options
        hud.panelOpen = intent.getBooleanExtra("panel", false)
        hud.menuOpen = intent.getBooleanExtra("menu", false)
        if (intent.hasExtra("style")) {
            styleIndex = intent.getIntExtra("style", 0).coerceIn(0, RadarStyle.ALL.size - 1)
            hud.style = RadarStyle.ALL[styleIndex]
        }
        when (intent.getIntExtra("inclinata", 0)) { 1 -> TiltColors.NIGHT; 2 -> TiltColors.DAY; else -> null }?.let { c ->
            tilt = TiltMap(c, nearTiles) { r -> runOnUiThread(r) }
            hud.style = c.radar
        }
        hud.version = "v" + BuildConfig.VERSION_NAME + " · " + BuildConfig.GIT_SHA
        // Spazio occupato da barra di stato e tasti di Android: le scritte vanno messe dentro.
        hud.setOnApplyWindowInsetsListener { v, insets ->
            // Anche il foro della fotocamera: con la barra di stato nascosta systemBars() in alto vale 0.
            val bars = insets.getInsets(
                android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
            )
            hud.insetTop = bars.top.toFloat()
            hud.insetBottom = bars.bottom.toFloat()
            v.onApplyWindowInsets(insets)
        }
        hud.tolls = prefs.getBoolean("tolls", true)
        // Un viaggio può essere già in corso, se l'app era stata chiusa solo sullo schermo.
        if (Journey.running() != null) showJourney()
        updateStatus()

        mapView.onCreate(savedInstanceState)
        // Parte solo se lo stile della mappa non è valido; le tile mancanti le controlla checkRoads().
        mapView.addOnDidFailLoadingMapListener { msg -> styleError = msg ?: "errore sconosciuto" }
        mapView.addOnDidFinishLoadingStyleListener { styleError = null }
        if (tilt != null) mapView.addOnDidFinishRenderingFrameListener { _: Boolean, encoding: Double, rendering: Double -> tilt?.drewIn((encoding + rendering) * 1000) }
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.setAllGesturesEnabled(false)
            m.uiSettings.isCompassEnabled = false
            m.uiSettings.isLogoEnabled = false
            // L'attribuzione la scrive la nostra cornice in basso, sempre visibile.
            m.uiSettings.isAttributionEnabled = false
            applyStyle()
        }

        // Comandi solo con i tasti disegnati sullo schermo, così si vede cosa si può fare.
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (hud.panelOpen) {
                    val o = hud.optionAt(e.x, e.y)
                    if (o == null) hud.panelOpen = false else toggleOption(o)
                    return true
                }
                if (hud.menuOpen) {
                    // Stile e dettaglio lasciano il menu aperto, per provarli uno dopo l'altro.
                    when (hud.menuAt(e.x, e.y)) {
                        HudView.Button.STYLE -> nextStyle()
                        HudView.Button.DETAIL -> nextDetail()
                        HudView.Button.VIEW -> { hud.menuOpen = false; toggleView() }
                        HudView.Button.LABELS -> toggleLabels()
                        HudView.Button.BARS -> {
                            hud.sideBars = !hud.sideBars
                            prefs.edit().putBoolean("side_bars", hud.sideBars).apply()
                        }
                        HudView.Button.OPTIONS -> { hud.menuOpen = false; hud.panelOpen = true }
                        HudView.Button.VOICE -> { hud.menuOpen = false; voicePanel.open() }
                        HudView.Button.DEMO -> { hud.menuOpen = false; if (simulating) stopSimulation() else openSearch(simulated = true) }
                        HudView.Button.LICENSES -> showLicenses()
                        HudView.Button.SEARCH -> { hud.menuOpen = false; openSearch() }
                        HudView.Button.END -> { hud.menuOpen = false; endTrip() }
                        HudView.Button.REOPEN -> { hud.menuOpen = false; undoClosed() }
                        HudView.Button.TOLLS -> toggleTolls()
                        else -> hud.menuOpen = false
                    }
                    return true
                }
                when (hud.buttonAt(e.x, e.y)) {
                    HudView.Button.MENU -> hud.menuOpen = true
                    HudView.Button.SEARCH -> openSearch()
                    HudView.Button.CLOSED -> closeRoad()
                    HudView.Button.REOPEN -> undoClosed()
                    HudView.Button.PAUSE -> togglePause()
                    // Fuori dal menu è l'"Annulla" della destinazione che aspetta il GPS.
                    HudView.Button.END -> pendingPlace = null
                    null -> return false
                    else -> {}
                }
                return true
            }
        })
        // Non c'è nessun comando a pressione lunga: senza questo, un dito tenuto mezzo secondo su un tasto non farebbe niente.
        gestures.setIsLongpressEnabled(false)
        hud.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
    }

    private var licenses: AlertDialog? = null

    /** Crediti della mappa e licenze dei programmi usati: chi li ha scritti chiede che chi ha l'app possa leggerle. */
    private fun showLicenses() {
        if (licenses?.isShowing == true) return
        val body = TextView(this).apply {
            text = LICENSE_FILES.joinToString("\n\n") { f -> assets.open(f).bufferedReader().use { it.readText() } }
            textSize = 14f
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        licenses = AlertDialog.Builder(this)
            .setTitle("Licenze")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Chiudi", null)
            .show()
        Log.i(TAG, "licenze aperte: ${body.text.length} caratteri")
    }

    private fun nextStyle() {
        if (tilt != null) return
        styleIndex = (styleIndex + 1) % RadarStyle.ALL.size
        hud.style = RadarStyle.ALL[styleIndex]
        prefs.edit().putInt("style", styleIndex).apply()
        Log.i(TAG, "stile cambiato: ${hud.style.name}")
        applyStyle()
    }

    private fun nextDetail() {
        detail = MapStyle.Detail.values()[(detail.ordinal + 1) % MapStyle.Detail.values().size]
        hud.detailLabel = detail.label
        prefs.edit().putInt("detail", detail.ordinal).apply()
        applyStyle()
    }

    private fun loadOptions(): Set<MapStyle.Option> =
        MapStyle.Option.load(prefs.getString("options", null), prefs.getString("options_known", null))

    private fun saveOptions() {
        prefs.edit().putString("options", MapStyle.Option.names(options))
            .putString("options_known", MapStyle.Option.names(MapStyle.Option.values().toList()))
            .remove("options_pending").commit()
    }

    /** Momento (elapsedRealtime) dell'ultimo cambio di opzioni non ancora confermato, 0 se nessuno. */
    private var optionsPendingSince = 0L

    private fun toggleOption(o: MapStyle.Option) {
        options = MapStyle.Option.toggle(options, o)
        hud.options = options
        // Prima segno il cambio "in sospeso" (scritto subito su disco), lo confermo dopo 8 secondi di mappa viva.
        prefs.edit().putString("options_pending", MapStyle.Option.names(options)).commit()
        optionsPendingSince = SystemClock.elapsedRealtime()
        Log.i(TAG, "opzione cambiata: ${o.name} -> ${o in options}")
        applyStyle()
    }

    private fun toggleLabels() {
        hud.solidLabels = !hud.solidLabels
        prefs.edit().putBoolean("solid_labels", hud.solidLabels).apply()
    }

    private fun toggleView() {
        hud.round = !hud.round
        prefs.edit().putBoolean("round", hud.round).apply()
        // Con tutto fermo lo zoom non ci arriverebbe da solo.
        if (paused) zoom = 0.0
    }

    private fun applyStyle() {
        val m = map ?: return
        tiltShown?.let { t ->
            val green = MapStyle.Option.GREEN in options
            if (!t.update(m.style, green)) m.setStyle(t.style(green, if (hasFix) lat else 45.5))
            return
        }
        // Dopo il cambio di stile il percorso va ridisegnato nella nuova mappa.
        val builder = Style.Builder().fromJson(MapStyle.build(hud.style, detail, options))
            .withImage(MapStyle.ICON_FUEL, Icons.fuel())
            .withImage(MapStyle.ICON_PARKING, Icons.parking())
            .withImage(MapStyle.ICON_EMPTY, Icons.empty())
            .withImage(MapStyle.ICON_LIGHT, Icons.light())
            .withImage(MapStyle.ICON_SHIELD_GREEN, Icons.shield(Icons.SHIELD_GREEN))
            .withImage(MapStyle.ICON_SHIELD_BLUE, Icons.shield(Icons.SHIELD_BLUE))
        m.setStyle(builder) {
            flatStyle = it
            focusStyle = null
            picture?.let { p -> pushPicture(it, p) }
            pushRoute()
            arrowsRead = 0L
            arrowsZoom = 0.0
        }
    }

    private var arrowsBusy = false
    /** Stile, posto e riquadri dell'ultimo calcolo delle frecce dei sensi unici. */
    private var arrowsStyle: Style? = null
    private var arrowsAround = LL(0.0, 0.0)
    private var arrowsTiles = emptySet<TileId>()
    private val arrowSearch = Executors.newSingleThreadExecutor()

    private var tilesAsked = 0L

    /** Chiede i riquadri attorno all'auto e alla fine del viaggio: prima quello in cui si è, poi i vicini. */
    private fun wantTiles() {
        val now = SystemClock.elapsedRealtime()
        if (!hasFix || now - tilesAsked < 1000) return
        tilesAsked = now
        val here = LL(lat, lon)
        val end = demo?.current()?.path?.lastOrNull()
        nearTiles.want((Geo.tilesAround(here, 0.0) + tilt?.wantedTiles.orEmpty() + Geo.tilesAround(here, NEAR_M) + end?.let { Geo.tilesAround(it, NEAR_M) }.orEmpty()).distinct())
    }

    /**
     * Rimette le frecce dei sensi unici (una per isolato) quando arrivano nuovi riquadri o l'auto si è spostata. Il calcolo sta
     * fuori dal thread che disegna, così la mappa non scatta.
     */
    private fun updateArrows() {
        if (MapStyle.Option.ONEWAY !in options || arrowsBusy) return
        val style = map?.style ?: return
        // Da lontano (in autostrada) le frecce non si vedono: niente calcolo.
        if (!hasFix || zoom < MapStyle.ARROW_MIN_ZOOM) return
        val now = SystemClock.elapsedRealtime()
        if (now - arrowsRead < 1000) return
        arrowsRead = now
        val here = LL(lat, lon)
        val tiles = nearTiles.get(Geo.tilesAround(here, ARROWS_M))
        val moved = arrowsStyle !== style || Geo.distance(lat, lon, arrowsAround.lat, arrowsAround.lon) >= ARROWS_EVERY_M
        if (tiles.isEmpty() || !moved && tiles.keys == arrowsTiles) return
        arrowsBusy = true
        arrowSearch.execute {
            val t0 = System.nanoTime()
            // I riquadri coprono parecchi chilometri: bastano le strade che si possono vedere prima del prossimo calcolo.
            val near = tiles.values.flatMap { it.roads }.filter { r -> r.points.any { Geo.distance(here.lat, here.lon, it.lat, it.lon) < ARROWS_M } }
            val arrows = OneWayArrows.place(near)
            if (intent.getBooleanExtra("diag", false)) Log.i(TAG, "frecce: ${arrows.size} su ${near.size} strade " +
                "(${tiles.size} riquadri) in ${(System.nanoTime() - t0) / 1_000_000} ms")
            runOnUiThread {
                arrowsBusy = false
                arrowsStyle = style
                arrowsAround = here
                arrowsTiles = tiles.keys
                placed = arrows
                arrowsZoom = 0.0
            }
        }
    }

    private var arrowsRead = 0L
    private var placed = emptyList<OneWayArrow>()
    /** Zoom per cui sono state disegnate le frecce, 0 se sono da disegnare. */
    private var arrowsZoom = 0.0

    /** Quanto si vedeva ogni freccia nell'ultimo disegno. */
    private var arrowsSeen = emptyList<Double>()
    private val arrowFade = LabelFade(2.0)
    /** Le frecce mandate alla mappa, e dov'era l'auto quando sono state scelte. */
    private var arrowsNear = emptyList<OneWayArrow>()
    private var arrowsFrom = LL(0.0, 0.0)
    /** Per ognuna: la linea del percorso la copre. */
    private var arrowsUnder = emptyList<Boolean>()
    private var arrowsRoute = false

    /**
     * Ridisegna le frecce quando lo zoom cambia, perché sullo schermo restino sempre della stessa misura, e quando una si
     * avvicina a una scritta, alla linea del percorso o a un suo semaforo, o se ne allontana.
     */
    private fun drawArrows(dt: Double) {
        if (placed.isEmpty() || MapStyle.Option.ONEWAY !in options || zoom < MapStyle.ARROW_MIN_ZOOM) return
        val source = map?.style?.getSourceAs<GeoJsonSource>(MapStyle.ARROW_SOURCE) ?: return
        val scale = Geo.metersPerDp(zoom, lat)
        val car = LL(lat, lon)
        val w = mapView.width.toFloat()
        val h = mapView.height.toFloat()
        val redraw = abs(zoom - arrowsZoom) >= 0.15 || Geo.distance(lat, lon, arrowsFrom.lat, arrowsFrom.lon) > 60 * scale ||
            arrowsRoute != route.isNotEmpty()
        // Alla mappa vanno solo le frecce vicine allo schermo, con un margine per la strada fino al prossimo ridisegno.
        if (redraw) {
            arrowsNear = OneWayArrows.near(placed, car, (hud.reachDp(w, h) + 150) * scale)
            val lines = route.map { it.points }
            arrowsUnder = arrowsNear.map { OneWayArrows.covered(it, lines, scale, MapStyle.routeHalf(zoom)) }
            arrowsRoute = route.isNotEmpty()
        }
        val areas = hud.areasFromCar(w, h)
        val lights = routeLights.zip(routeLightsSeen).filter { it.second > 0 }.map { TrafficLights.box(it.first, car, heading, scale) }
        val seen = arrowFade.step(arrowsNear.map { it.at }, arrowsNear.zip(arrowsUnder).map { (a, under) ->
            if (under) 0.0 else OneWayArrows.visibility(a, car, heading, scale, areas, lights)
        }, dt)
        if (!redraw && seen == arrowsSeen) return
        if (redraw) {
            arrowsZoom = zoom
            arrowsFrom = car
        }
        arrowsSeen = seen
        source.setGeoJson(FeatureCollection.fromFeatures(arrowsNear.zip(seen).mapNotNull { (a, visible) ->
            if (visible == 0.0) return@mapNotNull null
            OneWayArrows.outline(a, scale)?.let { o ->
                Feature.fromGeometry(Polygon.fromLngLats(listOf(o.map { Point.fromLngLat(it.lon, it.lat) }))).apply {
                    addStringProperty("class", a.cls)
                    addNumberProperty("visibile", visible)
                }
            }
        }))
    }

    private var hudStyle: Style? = null
    private var hudAreas = emptyList<Pair<Float, Float>>()
    private var hudAt = LL(0.0, 0.0)

    /** Dice alla mappa dove sono le scritte sopra la mappa e dove finisce lo schermo. Le icone invisibili seguono l'auto, spostate ogni pochi dp. */
    private fun pushHudAreas() {
        val st = map?.style ?: return
        val areas = hud.keepClear(mapView.width.toFloat(), mapView.height.toFloat())
        val moved = Geo.distance(lat, lon, hudAt.lat, hudAt.lon) > 4 * Geo.metersPerDp(zoom, lat)
        if (hudStyle === st && areas == hudAreas && (areas.isEmpty() || !moved)) return
        val source = st.getSourceAs<GeoJsonSource>(MapStyle.HUD_SOURCE) ?: return
        hudStyle = st; hudAreas = areas; hudAt = LL(lat, lon)
        source.setGeoJson(FeatureCollection.fromFeatures(areas.map { (x, y) ->
            Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
                addProperty("da-auto", com.google.gson.JsonArray().apply { add(x); add(y) })
            }
        }))
    }

    private var parkings = emptyList<Parking>()
    private var parkingsShown = emptySet<LL>()
    private var parkingsAround = LL(0.0, 0.0)
    private var parkingsStep = 0.0
    private var parkingsTiles = emptySet<TileId>()
    private var parkingsRead = 0L

    /** Rimette i parcheggi, uno per zona, quando l'auto si è spostata, quando arrivano riquadri nuovi e quando cambia lo zoom. */
    private fun drawParkings() {
        if (MapStyle.Option.PARKING !in options || !hasFix || zoom == 0.0) return
        val step = Parkings.step(zoom, parkingsStep)
        val here = LL(lat, lon)
        val moved = Geo.distance(lat, lon, parkingsAround.lat, parkingsAround.lon) >= PARKINGS_EVERY_M
        val now = SystemClock.elapsedRealtime()
        if (!moved && step == parkingsStep && now - parkingsRead < 1000) return
        parkingsRead = now
        val tiles = nearTiles.get(Geo.tilesAround(here, NEAR_M))
        if (!moved && step == parkingsStep && tiles.keys == parkingsTiles) return
        if (tiles.keys != parkingsTiles) parkings = tiles.values.flatMap { it.parkings }
        parkingsTiles = tiles.keys
        parkingsAround = here
        parkingsStep = step
        val shown = Parkings.pick(parkings, step, parkingsShown)
        val places = shown.map { it.at }.toSet()
        if (places == parkingsShown) return
        parkingsShown = places
        parkingsPicked = shown
        pictureOld = true
    }

    private var parkingsPicked = emptyList<Parking>()

    // --- Strade come nelle immagini: rotonde, raccordi, strada percorsa ---

    private var picture: PictureFeatures? = null
    private var pictureBusy = false
    /** true quando è cambiato qualcosa (riquadri, viaggio, semafori, opzioni) e va rifatta anche da fermi. */
    private var pictureOld = true
    private var pictureTiles = emptySet<TileId>()
    private var pictureTrip: ShownTrip? = null
    private var pictureMinor = true
    private var pictureHeights = false
    private var pictureAt = 0L
    private val pictureWork = Executors.newSingleThreadExecutor()
    private var pictureNs = 0L
    private var pictures = 0

    /** Rifà rotonde, raccordi e strada percorsa quando servono: un calcolo alla volta, fuori dal thread che disegna. */
    private fun updatePicture() {
        if (!hasFix || pictureBusy || zoom == 0.0 || mapView.width == 0) return
        if (map?.style == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - pictureAt < PICTURE_EVERY_MS) return
        val here = LL(lat, lon)
        val mpd = Geo.metersPerDp(zoom, lat)
        val radius = hud.viewRadiusPx(mapView.width.toFloat(), mapView.height.toFloat()) / resources.displayMetrics.density * mpd
        val view = RoadPicture.View(here, heading, zoom, radius, hud.round)
        val tiles = nearTiles.get(Geo.tilesAround(view.middle, view.reachM))
        val trip = ride?.current()
        val minor = MapStyle.Option.MINOR_ROADS in options
        val heights = MapStyle.Option.HEIGHTS in options
        if (tiles.isEmpty() || !pictureOld && tiles.keys == pictureTiles && trip === pictureTrip && minor == pictureMinor && heights == pictureHeights && picture?.made?.covers(view) == true) return
        pictureBusy = true
        pictureOld = false
        pictureAt = now
        pictureTiles = tiles.keys
        pictureTrip = trip
        pictureMinor = minor
        pictureHeights = heights
        val before = picture
        val done = ride?.done ?: 0.0
        val lights = lightIcons.map { it.at to it.onRoute }
        val picked = parkingsPicked
        pictureWork.execute {
            val t0 = System.nanoTime()
            // Senza questo disegno la mappa funziona lo stesso: un errore qui non deve chiudere l'app.
            val features = try {
                PictureFeatures(before, RoadPicture.of(view, tiles.values, trip?.line, done, trip?.tripM ?: 0.0, minor, picked,
                    tiles.values.flatMap { it.fuels }.distinct(), lights, heights, before?.made))
            } catch (e: Exception) {
                Log.e(TAG, "disegno strade saltato", e)
                null
            }
            val ns = System.nanoTime() - t0
            runOnUiThread {
                pictureBusy = false
                if (features == null) return@runOnUiThread
                pictureNs += ns
                pictures++
                picture = features
                // Lo stile può essere stato cambiato durante il calcolo: vale quello di adesso. Se non è ancora pronto lo riceve da applyStyle.
                map?.style?.let { pushPicture(it, features) }
            }
        }
    }

    /** Il disegno già nella forma che vuole la mappa: si prepara insieme al calcolo, perché anche questo prende tempo. */
    private class PictureFeatures(before: PictureFeatures?, val made: RoadPicture) {
        private fun line(p: List<LL>) = LineString.fromLngLats(p.map { Point.fromLngLat(it.lon, it.lat) })
        private fun ring(p: List<LL>) = Polygon.fromLngLats(listOf((p + p[0]).map { Point.fromLngLat(it.lon, it.lat) }))
        private fun area(s: RoadShapes.Shape) = Feature.fromGeometry(ring(s.points))
        private fun points(p: List<LL>) = FeatureCollection.fromFeatures(p.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })

        private val shadows: FeatureCollection = before?.takeIf { it.made.shadows === made.shadows }?.shadows
            ?: FeatureCollection.fromFeatures(made.shadows.shapes.map { Feature.fromGeometry(ring(it)) })

        /** Per ogni sorgente dello stile, cosa metterci. */
        val sources = listOf(
            MapStyle.RIDDEN_SOURCE to FeatureCollection.fromFeatures(made.shapes.rings.map { r ->
                Feature.fromGeometry(line(r.points)).apply { addNumberProperty("tipo", r.size); addNumberProperty("k", r.wide) }
            } + made.ridden.map { r -> Feature.fromGeometry(line(r.points)).apply { addNumberProperty("tipo", r.size) } }),
            MapStyle.ISLAND_SOURCE to FeatureCollection.fromFeatures(made.shapes.islands.map { i -> area(i).apply { addBooleanProperty("verde", i.green) } }),
            MapStyle.JOINT_SOURCE to FeatureCollection.fromFeatures(made.shapes.joints.map { j -> area(j).apply { addNumberProperty("tipo", j.size) } }),
            MapStyle.CRUMB_SOURCE to FeatureCollection.fromFeatures(made.shapes.crumbs.map { c ->
                area(c).apply { addNumberProperty("tipo", c.size); addNumberProperty("tinta", c.tint) }
            }),
            MapStyle.RAIL_SOURCE to FeatureCollection.fromFeatures(made.shapes.rails.map { Feature.fromGeometry(line(it)) }),
            MapStyle.PASSAGE_SOURCE to FeatureCollection.fromFeatures(made.shapes.passages.map { Feature.fromGeometry(line(it)) }),
            MapStyle.SHADOW_SOURCE to shadows,
            MapStyle.FUEL_SOURCE to points(made.fuels),
            MapStyle.PARKING_SOURCE to points(made.parkings))
    }

    /** L'ultimo disegno mandato alla mappa, e a quale stile. */
    private var pushed: PictureFeatures? = null
    private var pushedStyle: Style? = null

    private fun pushPicture(style: Style, p: PictureFeatures) {
        val had = if (pushedStyle === style) pushed?.sources?.toMap().orEmpty() else emptyMap()
        for ((id, data) in p.sources) if (had[id] !== data) style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(data)
        pushedStyle = style
        pushed = p
    }

    /** I semafori d'Italia, letti la prima volta fuori dal thread che disegna. */
    private val trafficLights by lazy { TrafficLights(assets.open("semafori.bin").use { it.readBytes() }) }
    private var lightsBusy = false
    private var lightsStyle: Style? = null
    private var lightsTrip: ShownTrip? = null
    private var lightsLeft = 0
    private var lightsAround = LL(0.0, 0.0)
    private var lightsZoom = 0.0

    /**
     * Rimette i semafori sulla mappa quando servono altri: ogni 500 m, quando cambia il viaggio, e quando cambia lo zoom,
     * perché quelli sul percorso stanno di fianco alla linea a una distanza fissa sullo schermo.
     */
    private fun drawLights() {
        val style = map?.style ?: return
        if (MapStyle.Option.LIGHTS !in options || !hasFix || lightsBusy || zoom == 0.0) return
        val here = LL(lat, lon)
        val trip = ride?.current()
        val ahead = ride?.lightsAhead().orEmpty()
        if (lightsStyle === style && lightsTrip === trip && ahead.size == lightsLeft && abs(zoom - lightsZoom) < 0.15 &&
            Geo.distance(lat, lon, lightsAround.lat, lightsAround.lon) < LIGHTS_EVERY_M) return
        lightsBusy = true
        val z = zoom
        val aside = LIGHT_ASIDE_DP * Geo.metersPerDp(z, lat)
        arrowSearch.execute {
            val icons = TrafficLights.icons(trafficLights.near(here, LIGHTS_M), trip?.path.orEmpty(), ahead, aside)
            val features = icons.filter { !it.onRoute }.map { Feature.fromGeometry(Point.fromLngLat(it.at.lon, it.at.lat)) }
            runOnUiThread {
                lightsBusy = false
                if (map?.style !== style) return@runOnUiThread
                val source = style.getSourceAs<GeoJsonSource>(MapStyle.LIGHT_SOURCE) ?: return@runOnUiThread
                if (lightsStyle !== style || lightsTrip !== trip)
                    Log.i(TAG, "semafori: ${icons.count { it.onRoute }} sul percorso, ${icons.count { !it.onRoute }} altri vicini")
                source.setGeoJson(FeatureCollection.fromFeatures(features))
                routeLights = icons.filter { it.onRoute }
                lightIcons = icons
                pictureOld = true
                lightsStyle = style; lightsTrip = trip; lightsLeft = ahead.size; lightsAround = here; lightsZoom = z
            }
        }
    }

    /** Tutti i semafori disegnati: distributori e parcheggi non ci vanno sopra. */
    private var lightIcons = emptyList<LightIcon>()
    private var routeLights = emptyList<LightIcon>()
    /** L'elenco disegnato per ultimo, e quanto si vedeva ognuno. */
    private var routeLightsDrawn: List<LightIcon>? = null
    private var routeLightsSeen = emptyList<Double>()
    /** Meno attesa che per le frecce: un semaforo sul percorso serve appena si può vedere. */
    private val lightFade = LabelFade(1.0)

    /** Spegne poco a poco i semafori sul percorso che stanno per toccare una scritta o il bordo, e li riaccende quando sono lontani. */
    private fun drawRouteLights(dt: Double) {
        val style = map?.style ?: return
        if (MapStyle.Option.LIGHTS !in options || lightsStyle !== style) return
        val w = mapView.width.toFloat()
        val h = mapView.height.toFloat()
        val scale = Geo.metersPerDp(zoom, lat)
        val car = LL(lat, lon)
        val areas = hud.areasFromCar(w, h)
        val border = hud.borderFromCar(w, h)
        val seen = lightFade.step(routeLights.map { it.on to it.way }, routeLights.map { TrafficLights.visibility(it, car, heading, scale, areas, border) }, dt)
        if (seen == routeLightsSeen && routeLightsDrawn === routeLights) return
        val source = style.getSourceAs<GeoJsonSource>(MapStyle.ROUTE_LIGHT_SOURCE) ?: return
        routeLightsSeen = seen
        routeLightsDrawn = routeLights
        source.setGeoJson(FeatureCollection.fromFeatures(routeLights.zip(seen).filter { it.second > 0 }.map { (l, visible) ->
            Feature.fromGeometry(Point.fromLngLat(l.at.lon, l.at.lat)).apply { addNumberProperty("visibile", visible) }
        }))
    }

    /** Percorso da colorare sulla mappa, diviso per grandezza della strada sotto. */
    private var route: List<TripLine.Part> = emptyList()

    /** C'è un percorso disegnato, o dopo un ricalcolo sta per tornare: in quell'attimo il resto della mappa non deve cambiare. */
    private val hasLine: Boolean get() = route.isNotEmpty() || live?.lineComing == true

    /** Mappa a cui è già stato applicato il velo di "Percorso in risalto", e se era acceso. */
    private var focusStyle: Style? = null
    private var focusOn = false

    /** "Percorso in risalto": scurisce tutto tranne il percorso, ma solo se un percorso c'è. */
    private fun pushFocus() {
        val st = map?.style ?: return
        hud.hasRoute = hasLine
        val on = MapStyle.Option.FOCUS in options && hud.hasRoute
        // Il percorso si aggiorna di continuo mentre si viaggia: il velo si tocca solo quando cambia qualcosa.
        if (focusStyle === st && focusOn == on) return
        focusStyle = st
        focusOn = on
        val veil = if (on) MapStyle.veil(hud.style) else 0f
        st.getLayerAs<BackgroundLayer>(MapStyle.VEIL_LAYER)?.setProperties(PropertyFactory.backgroundOpacity(veil))
        st.getLayerAs<FillLayer>(MapStyle.DIM_ISLANDS)?.setProperties(PropertyFactory.fillOpacity(if (on) 1f else 0f))
        st.getLayerAs<LineLayer>(MapStyle.DIM_ISLANDS + "-bordo")?.setProperties(PropertyFactory.lineOpacity(if (on) 1f else 0f))
        for (id in listOf("poi-fuel", "poi-parking", "cartelli", "scritte-vie")) {
            st.getLayerAs<SymbolLayer>(id)?.setProperties(
                PropertyFactory.iconOpacity(if (on) MapStyle.FOCUS_ICONS else 1f),
                PropertyFactory.textOpacity(if (on) MapStyle.FOCUS_TEXT else 1f))
        }
        Log.i(TAG, "percorso in risalto: " + if (on) "acceso" else "spento")
    }

    private var clearStyle: Style? = null
    private var clearLine: TripLine? = null

    /** Dice alla mappa dove passa tutto il viaggio, per non scriverci sopra: solo quando il viaggio cambia, non a ogni passo. */
    private fun pushClearLine() {
        val st = map?.style ?: return
        val line = if (!hasLine) null else ride?.current()?.line
        if (clearStyle === st && clearLine === line) return
        val src = st.getSourceAs<GeoJsonSource>(MapStyle.CLEAR_SOURCE) ?: return
        clearStyle = st
        clearLine = line
        if (line == null) src.setGeoJson(FeatureCollection.fromFeatures(emptyList<Feature>()))
        else src.setGeoJson(LineString.fromLngLats(line.between(0.0, line.length).map { Point.fromLngLat(it.lon, it.lat) }))
    }

    private fun pushRoute() {
        pushFocus()
        pushClearLine()
        val src = map?.style?.getSourceAs<GeoJsonSource>(MapStyle.ROUTE_SOURCE) ?: return
        src.setGeoJson(FeatureCollection.fromFeatures(route.map { p ->
            Feature.fromGeometry(LineString.fromLngLats(p.points.map { Point.fromLngLat(it.lon, it.lat) })).apply { addNumberProperty("tipo", p.size) }
        }))
    }

    private var namesStyle: Style? = null
    private var namesHere: String? = null

    /** A tutto schermo la via dove si è sta già scritta in basso: sulla mappa non si ripete. */
    private fun pushNames() {
        val st = map?.style ?: return
        val here = if (hud.round) "" else hud.streetName
        if (namesStyle === st && namesHere == here) return
        namesStyle = st
        namesHere = here
        st.getLayerAs<SymbolLayer>(MapStyle.STREET_NAMES)?.setFilter(Expression.raw(MapStyle.namesFilter(here).toString()))
    }

    // --- Ciclo di vita della mappa (MapLibre vuole sapere quando l'app va in primo piano o si chiude) ---

    /** Quando si è usciti dall'app, e se la simulazione va fatta ripartire tornando. */
    private var leftAt = 0L
    private var resumeLater = false

    override fun onStart() {
        super.onStart()
        mapView.onStart()
        val away = if (paused && !resumeLater) AWAY_PAUSED_MS else AWAY_MS
        if (simulating && leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > away) stopSimulation()
        if (resumeLater) journey.pause(false)
        resumeLater = false
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        Choreographer.getInstance().postFrameCallback(this)
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            startGps()
        } else if (!permissionAsked) {
            permissionAsked = true
            Log.i(TAG, "chiedo il permesso di posizione")
            // Insieme, come vuole Android 12 in poi: la sola posizione precisa può essere ignorata.
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        } else {
            permissionMissing()
        }
    }

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun permissionMissing() {
        onlyApproximate = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissionDenied = !onlyApproximate
        Log.i(TAG, "permesso di posizione: " + if (onlyApproximate) "solo approssimativa" else "negato")
    }

    /** Con il menu o il pannello aperti, il tasto indietro chiude quelli e non l'app. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            search.isOpen -> search.close()
            voicePanel.isOpen -> voicePanel.close()
            hud.panelOpen -> hud.panelOpen = false
            hud.menuOpen -> { hud.menuOpen = false; Log.i(TAG, "menu chiuso con il tasto indietro") }
            // Durante un viaggio si esce senza chiudere niente: la voce e il percorso vanno avanti.
            traveling -> moveTaskToBack(true)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        // Uscire dall'app di proposito non è un crash: confermo subito le opzioni appena cambiate.
        if (optionsPendingSince != 0L) {
            optionsPendingSince = 0L
            saveOptions()
        }
        mapView.onPause()
        Choreographer.getInstance().removeFrameCallback(this)
        (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(this)
    }

    override fun onStop() {
        super.onStop()
        mapView.onStop()
        leftAt = SystemClock.elapsedRealtime()
        // L'altra simulazione si ferma da sé, perché va avanti con i fotogrammi.
        resumeLater = journey.simulated && !journey.paused
        journey.pause(true)
    }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }

    override fun onDestroy() {
        Log.i(TAG, "app chiusa")
        demo = null
        demoSearch = null
        live = null
        // Una simulazione invece no.
        if (journey.simulated) journey.stop()
        // Il viaggio può andare avanti senza schermo: non deve tenere in vita questo.
        Journey.running()?.let { if (it.screen === onJourney) { it.screen = null; it.ended = null; it.roadsNear = null } }
        search.shutdown()
        voicePanel.shutdown()
        licenses?.dismiss()
        routeSearch.shutdown()
        arrowSearch.shutdown()
        pictureWork.shutdown()
        veil.animate().cancel()
        tilt?.close()
        if (nearTilesMade.isInitialized()) nearTiles.close()
        super.onDestroy()
        mapView.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapView.onSaveInstanceState(outState)
    }

    // --- GPS ---

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == ASK_NOTES) {
            if (Journey.running() != null) JourneyService.up?.showNote()
            return
        }
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) startGps() else permissionMissing()
    }

    @Suppress("MissingPermission")
    private fun startGps() {
        permissionDenied = false
        onlyApproximate = false
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        gpsDisabled = !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
        // L'ultima posizione nota va bene solo se è recente (meno di 2 minuti).
        lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { loc ->
            val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
            if (ageMs in 0..120_000) onLocationChanged(loc)
        }
    }

    override fun onLocationChanged(loc: Location) {
        lastReal = Journey.fix(loc)
        // Durante la simulazione, e finché c'è scritto "Arrivato!", la mappa non segue il GPS vero.
        if (demo != null || journey.simulated || SystemClock.elapsedRealtime() < holdUntil) return
        dropOldPending()
        pendingPlace?.let { goTo(it) }
        savePosition(loc)
        // Con un viaggio vero l'auto sta sulla linea; quando la lascia si torna a seguire il GPS.
        if (live?.onLine == true) return
        val h = if (loc.hasBearing() && loc.speed > 2f) Math.toRadians(loc.bearing.toDouble()) else null
        setTarget(loc.latitude, loc.longitude, h, loc.speed)
    }

    /** L'ultima posizione vera: da lì parte un viaggio. */
    private var lastReal: Fix? = null

    /** Ricordo l'ultima posizione: serve per la simulazione quando il GPS non c'è (per esempio in casa). */
    private fun savePosition(loc: Location) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPosSave > 60_000) {
            lastPosSave = now
            prefs.edit().putFloat("lastLat", loc.latitude.toFloat()).putFloat("lastLon", loc.longitude.toFloat()).apply()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) gpsDisabled = false }
    override fun onProviderDisabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) gpsDisabled = true }

    private fun setTarget(la: Double, lo: Double, h: Double?, s: Float) {
        tLat = la; tLon = lo; tSpeed = s
        if (h != null) tHeading = h
        lastFixAt = SystemClock.elapsedRealtime()
        val first = !hasFix
        if (first) {
            hasFix = true
            firstFixAt = lastFixAt
            hud.hasPosition = true
        }
        // Salto lungo (fine della simulazione, GPS ritrovato lontano): ci vado di colpo, senza scivolare sui palazzi.
        if (first || Geo.distance(lat, lon, la, lo) > JUMP_M) {
            lat = la; lon = lo; heading = tHeading; speed = s
        }
    }

    // --- Animazione: a ogni fotogramma la mappa segue l'auto in modo fluido ---

    override fun doFrame(frameTimeNanos: Long) {
        val dt = if (lastFrameNanos == 0L) 0.0 else min(0.1, (frameTimeNanos - lastFrameNanos) / 1e9)
        if (lastFrameNanos != 0L) tilt?.paced((frameTimeNanos - lastFrameNanos) / 1e6)
        lastFrameNanos = frameTimeNanos
        // Quanto va avanti il viaggio in questo fotogramma. In pausa niente, ma si disegna lo stesso: stile e vista si possono cambiare.
        val go = if (paused) 0.0 else dt
        demo?.step(go)
        live?.step(go)
        if (hasFix && dt > 0) {
            // Tra un dato GPS e l'altro faccio avanzare il punto voluto lungo la direzione di marcia,
            // ma solo per pochi secondi: senza GPS per più di 3 secondi l'auto si ferma sulla mappa.
            if (!onLine && SystemClock.elapsedRealtime() - lastFixAt < 3000) {
                val moved = Geo.move(tLat, tLon, tHeading, tSpeed * go)
                tLat = moved.first; tLon = moved.second
            }
            val k = 1 - exp(-go * 4)
            if (!onLine) {
                lat += (tLat - lat) * k
                lon += (tLon - lon) * k
            } else {
                // Il viaggio avanza già a ogni fotogramma: inseguirlo in ritardo staccherebbe la linea dalla freccia.
                lat = tLat; lon = tLon
            }
            speed += ((tSpeed - speed) * k).toFloat()
            // La rotazione insegue la direzione più lentamente, così la mappa gira morbida e non a scatti.
            heading += Geo.angleDiff(tHeading, heading) * (1 - exp(-go * 2))
            updateCamera(go)
            val t0 = System.nanoTime()
            updateGuidance()
            logTimes(System.nanoTime() - t0, dt)
        }
        // Senza GPS da più di 5 secondi la velocità non è più attendibile: la mostro a zero.
        if (hasFix && !onLine && SystemClock.elapsedRealtime() - lastFixAt > 5000) tSpeed = 0f
        hud.speed = speed
        hud.simulating = simulating
        hud.canPause = demo != null || journey.simulated
        hud.paused = paused
        checkRoads()
        wantTiles()
        chooseView()
        if (tiltShown == null) {
            updateArrows()
            drawArrows(dt)
            drawLights()
            drawRouteLights(dt)
            drawParkings()
            updatePicture()
            pushNames()
            pushHudAreas()
        }
        confirmOptions()
        logLayerCounts()
        updateStatus()
        hud.invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private var guidanceNs = 0L
    private var guidanceFrames = 0
    private var slowFrames = 0
    private var timesSince = 0L

    /** Solo nelle prove (extra "diag"): fotogrammi al secondo e tempo speso nelle indicazioni a ogni fotogramma. */
    private fun logTimes(ns: Long, dt: Double) {
        if (!intent.getBooleanExtra("diag", false)) return
        val now = SystemClock.elapsedRealtime()
        if (timesSince == 0L) timesSince = now
        guidanceNs += ns
        guidanceFrames++
        if (dt > SLOW_FRAME_S) slowFrames++
        val ms = now - timesSince
        if (ms < 10_000) return
        Log.i(TAG, String.format(java.util.Locale.US, "tempi: %.1f fotogrammi/s, %d lenti, indicazioni %.2f ms, disegno strade %d volte da %.0f ms",
            guidanceFrames * 1000.0 / ms, slowFrames, guidanceNs / 1e6 / guidanceFrames, pictures, pictureNs / 1e6 / pictures.coerceAtLeast(1)))
        guidanceNs = 0; guidanceFrames = 0; slowFrames = 0; pictureNs = 0; pictures = 0; timesSince = now
    }

    private var lastGuidance = 0L
    private var flagLogged = false
    private var nowLogged: LL? = null

    /**
     * Indicazioni del navigatore: prossima manovra con distanza e via, km e minuti all'arrivo (5 volte al
     * secondo) e bandierina d'arrivo (a ogni fotogramma, perché si muove con la mappa).
     */
    private fun updateGuidance() {
        val d = ride
        val m = map
        if (d == null || m == null) {
            if (SystemClock.elapsedRealtime() < holdUntil) return
            hud.maneuver = null
            hud.maneuverThen = null
            hud.maneuverStreet = ""
            hud.remainingM = null
            hud.remainingS = null
            hud.progress = null
            hud.arrival = null
            return
        }
        val proj = m.projection
        // Bandierina solo se la fine è quella vera e cade nello spazio libero tra riquadro e barra.
        hud.arrival = null
        val end = d.end()
        if (end != null && isAhead(end)) {
            val e = proj.toScreenLocation(LatLng(end.lat, end.lon))
            if (hud.canShowFlag(e.x, e.y)) {
                hud.arrival = PointF(e.x, e.y)
                if (!flagLogged) {
                    flagLogged = true
                    Log.i(TAG, "bandierina d'arrivo nello spazio libero: ${e.x.toInt()},${e.y.toInt()} a ${d.remaining().toInt()} m")
                }
            }
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastGuidance < 200) return
        lastGuidance = now
        // Finché il viaggio demo si sta ancora allungando, la fine della linea non è l'arrivo.
        val growing = end == null && demo != null
        val (first, second) = d.upcoming()
        hud.progress = d.progress()
        val mv = if (growing && first?.turn == Turn.ARRIVE) first.copy(turn = Turn.STRAIGHT) else first
        val then = if (growing && second?.turn == Turn.ARRIVE) null else second
        if (mv != null && mv.turn != Turn.STRAIGHT && turnLogged != mv.at) {
            turnLogged = mv.at
            Log.i(TAG, "svolta: ${mv.turn}${if (mv.exit > 0) " ${mv.exit}" else ""}" +
                // Le vie di un viaggio vero non si scrivono nel registro.
                (if (demo != null) " in ${mv.street.ifEmpty { "una strada senza nome" }}" else "") + " a ${mv.distanceM.toInt()} m")
        }
        val close = mv != null && then != null && Guidance.gap(mv, then) <= THEN_MAX_M
        // Per le prove: il momento in cui il riquadro passa da "30 m" a "Ora".
        if (mv != null && mv.distanceM < 20 && nowLogged != mv.at) {
            nowLogged = mv.at
            Log.i(TAG, "manovra adesso: ${mv.turn}")
        }
        if (close && thenLogged != then!!.at) {
            thenLogged = then.at
            Log.i(TAG, "seconda svolta: ${then.turn} dopo ${Guidance.gap(mv!!, then).toInt()} m")
        }
        if (close && mv!!.distanceM < 230 && nearLogged != mv.at) {
            nearLogged = mv.at
            Log.i(TAG, "due svolte vicine, la prima a ${mv.distanceM.toInt()} m")
        }
        hud.maneuver = mv
        hud.maneuverThen = if (close) then else null
        hud.lightsToTurn = if (mv == null || mv.turn == Turn.STRAIGHT || MapStyle.Option.LIGHTS !in options) 0 else d.lightsToTurn(mv)
        val into = mv?.let(Guidance::roadLabel).orEmpty()
        // Solo per le prove: un nome scelto da fuori, per vedere come sta una via dal nome lungo.
        hud.maneuverStreet = if (into.isEmpty()) into else intent.getStringExtra("via")?.replace('_', ' ') ?: into
        // Solo per le prove: km e minuti scelti da fuori, per vedere i numeri molto lunghi e molto corti.
        hud.remainingM = intent.getFloatExtra("resta_m", 0f).toDouble().takeIf { it > 0 } ?: d.remaining()
        hud.remainingS = intent.getFloatExtra("resta_s", 0f).toDouble().takeIf { it > 0 } ?: d.remainingS()
    }

    /** true se il punto è davanti all'auto: quelli dietro non servono più. */
    private fun isAhead(p: LL): Boolean = Geo.distance(lat, lon, p.lat, p.lon) < 30 ||
        kotlin.math.abs(Geo.angleDiff(Geo.bearing(lat, lon, p.lat, p.lon), heading)) < Math.PI / 2

    /** Ultima seconda svolta scritta nel registro, per le prove. */
    private var thenLogged: LL? = null
    private var nearLogged: LL? = null
    private var turnLogged: LL? = null

    private fun updateCamera(dt: Double) {
        val m = map ?: return
        tiltShown?.let { tiltCamera(it, m, dt); return }
        val w = mapView.width.toFloat()
        val h = mapView.height.toFloat()
        if (w == 0f || h == 0f) return
        val dp = resources.displayMetrics.density
        val car = hud.carPoint(w, h)
        // Per le prove automatiche si può forzare quanti metri vedere (per controllare cartelli e icone).
        val forced = intent.getFloatExtra("radius", 0f).toDouble()
        var radius = if (forced > 0) forced else Geo.viewRadiusFor(speed)
        val turn = hud.maneuver
        if (forced <= 0 && hud.round && turn != null && turn.turn != Turn.STRAIGHT) {
            radius = Geo.radiusForTurn(radius, turn.distanceM, hud.clearAheadShare(), hud.maneuverThen?.distanceM)
        }
        var wantZoom = Geo.zoomFor(radius, (hud.viewRadiusPx(w, h) / dp).toDouble(), lat)
        // Mai sotto lo zoom dei riquadri più precisi: a 130 all'ora la mappa rotonda ci arriverebbe per un soffio, e perderebbe strade.
        if (forced <= 0) wantZoom = maxOf(wantZoom, Geo.FINEST_ZOOM)
        zoom = if (zoom == 0.0) wantZoom else zoom + (wantZoom - zoom) * (1 - exp(-dt * 1.5))
        // Con il margine in alto il punto seguito (l'auto) finisce in [car], non al centro dello schermo.
        val top = (2 * car.y - h).coerceAtLeast(0f).toDouble()
        val bottom = (h - 2 * car.y).coerceAtLeast(0f).toDouble()
        val pos = CameraPosition.Builder()
            .target(LatLng(lat, lon))
            .zoom(zoom)
            .bearing(Math.toDegrees(heading))
            .tilt(0.0)
            .padding(0.0, top, 0.0, bottom)
            .build()
        m.moveCamera(CameraUpdateFactory.newCameraPosition(pos))

        val now = SystemClock.elapsedRealtime()
        if (now - lastStreetCheck > 1000) {
            lastStreetCheck = now
            hud.streetName = streetAt(m, LL(lat, lon), heading)
        }
    }

    /** La vista inclinata muove la telecamera da sola: sa dov'è la corsia e quanto manca alla svolta. */
    private fun tiltCamera(t: TiltMap, m: MapLibreMap, dt: Double) {
        t.place(mapView, hud)
        t.frame(m, mapView, hud, tiltNow(), dt)
        val now = System.currentTimeMillis()
        if (now - lastStreetCheck > 1000) {
            lastStreetCheck = now
            hud.streetName = streetNear(LL(lat, lon), heading)
        }
    }

    private fun tiltNow(): TiltMap.Now {
        val r = ride
        // Appena arriva un percorso nuovo la linea vecchia non si deve più vedere, anche se quella nuova non è pronta.
        val trip = if (live?.lineComing == true) null else r?.current()
        val done = r?.done ?: 0.0
        return TiltMap.Now(lat, lon, heading, speed * 3.6, trip, onLine, done, trip?.shownTo(done, TILT_SHOWN_M) ?: 0.0, r?.end(), MapStyle.Option.LIGHTS in options,
            setOf(hud.streetName, hud.maneuverStreet))
    }

    /** Dove la vista inclinata non è pronta si passa da soli a quella dall'alto, e poi si torna. */
    private fun chooseView() {
        val t = tilt ?: return
        val now = SystemClock.elapsedRealtime()
        if (!hasFix || now - tiltChecked < 200) return
        tiltChecked = now
        val state = tiltNow()
        if (tiltShown == null) t.prepare(hud, state)
        if (veilSince > 0) {
            val style = map?.style
            val done = if (tiltShown != null) t.drawn(style) else style != null && style === flatStyle
            if (veil.alpha == 1f && hud.tilted == tiltSwitch.tilted && (done || now - veilSince > VEIL_MAX_MS)) {
                veilSince = 0L
                // Un attimo in più, perché la mappa abbia già disegnato quello che le è appena arrivato.
                veil.animate().alpha(0f).setStartDelay(150).setDuration(250)
            }
            return
        }
        val (near, far) = t.covered(hud, state, TiltSwitch.NEAR_M, TiltSwitch.FAR_M)
        if (tiltSwitch.step(now / 1000.0, near, far) == hud.tilted) return
        veilSince = now
        veil.setBackgroundColor(t.colors.block)
        veil.animate().alpha(1f).setStartDelay(0).setDuration(200).withEndAction {
            hud.tilted = tiltSwitch.tilted
            hud.tilt = null
            zoom = 0.0
            if (!hud.tilted) t.spread(mapView)
            Log.i(TAG, if (hud.tilted) "vista: inclinata" else "vista: dall'alto, i quadrati non sono pronti")
            applyStyle()
        }
    }

    /** Come [streetAt] ma dai riquadri letti dall'app: la vista inclinata sulla mappa non ha strade né nomi da interrogare. */
    private fun streetNear(p: LL, dir: Double): String =
        Guidance.streetAlong(nearTiles.get(Geo.tilesAround(p, STREET_M)).values.flatMap { it.names }.filter { passes(it.points, p) }, p, dir)

    private fun passes(l: List<LL>, p: LL) = l.zipWithNext().any { (a, b) -> DemoRoute.project(p, a, b).second < STREET_M }

    /**
     * Controlla ogni 2 secondi se sulla mappa ci sono strade. Se dopo 12 secondi dalla prima posizione
     * non è arrivata nessuna strada, vuol dire che le tile non si scaricano: lo dico sullo schermo.
     */
    private var autoDemoDone = false
    /** Simulazione chiesta col tasto prima che ci fossero le strade: parte appena arrivano. */
    private var demoRequested = false
    private var demoAskedAt = 0L
    /** true quando l'avviso che si aspettano le strade è già comparso. */
    private var demoWaitTold = false
    /** Ricerca del percorso della simulazione in corso, o null. */
    private var demoSearch: Any? = null
    private var lastCountLog = 0L
    private var lastPosSave = 0L

    private fun confirmOptions() {
        if (optionsPendingSince == 0L || map?.style?.isFullyLoaded != true) return
        if (SystemClock.elapsedRealtime() - optionsPendingSince < 8000) return
        optionsPendingSince = 0L
        saveOptions()
        Log.i(TAG, "opzioni confermate: " + MapStyle.Option.names(options))
    }

    /** Ogni 5 secondi scrive nel registro quanti elementi di ogni aggiunta si vedono (per le prove). */
    private fun logLayerCounts() {
        // Solo nelle prove automatiche: sul telefono queste ricerche rallenterebbero la mappa.
        if (!intent.getBooleanExtra("diag", false)) return
        val m = map ?: return
        val st = m.style ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastCountLog < 5000 || !st.isFullyLoaded) return
        lastCountLog = now
        val box = RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat())
        val ids = listOf("sensi-unici", "via-ponte", "cartelli", "scritte-vie", "poi-fuel", "poi-parking", "palazzi", "strada", "isole", "raccordi", "briciole")
        val parts = ids.filter { st.getLayer(it) != null }.map { id ->
            val n = try { m.queryRenderedFeatures(box, id).size } catch (e: Exception) { -1 }
            "$id=$n"
        }
        if (parts.isNotEmpty()) Log.i(TAG, "conteggio: " + parts.joinToString(" "))
    }

    private fun checkRoads() {
        val m = map ?: return
        if (demoRequested && hasFix && demoSearch == null && SystemClock.elapsedRealtime() - demoAskedAt > DEMO_WAIT_MS) giveUpWaiting()
        // Partita senza GPS: prima si legge da dove parte, poi che aspetta le strade.
        if (demoRequested && demoSearch == null && SystemClock.elapsedRealtime() - demoAskedAt > NO_GPS_NOTE_MS) tellWaiting()
        val wantAutoDemo = (intent.getBooleanExtra("demo", false) && !autoDemoDone) || demoRequested
        if (!hasFix || (roadsSeen && !wantAutoDemo)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRoadCheck < 2000) return
        lastRoadCheck = now
        val box = RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat())
        val t = tiltShown
        val n = if (t != null) t.readyCells else try {
            m.queryRenderedFeatures(box, *MapStyle.ROAD_LAYERS).size
        } catch (e: Exception) {
            0
        }
        if (n > 0) {
            roadsSeen = true
            Log.i(TAG, "strade visibili: $n")
            // Per le prove automatiche: simulazione di viaggio avviata da sola appena ci sono strade
            // (riprova ogni 2 secondi finché le strade arrivate bastano per un percorso).
            if (wantAutoDemo && demo == null && demoSearch == null) startDemo()
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Sceglie il messaggio in alto in base allo stato attuale; se va tutto bene non c'è messaggio. */
    private fun updateStatus() {
        val now = SystemClock.elapsedRealtime()
        dropOldPending()
        val travel = journeyStatus()
        // Le indicazioni valgono anche se la mappa sotto non è arrivata: un avviso al loro posto le nasconderebbe.
        val guided = travel == null && live != null && journey.trip != null
        val noRoads = hasFix && !roadsSeen && now - firstFixAt > ROADS_WAIT_MS
        if (guided && (noRoads || styleError != null) && !noMapTold) {
            noMapTold = true
            hud.showBanner("La mappa non arriva, le indicazioni sì", 6000)
        }
        val (status, detail) = when {
            // Una simulazione va anche senza GPS e senza permesso: gli avvisi coprirebbero le indicazioni.
            permissionDenied && !simulating -> "Serve il permesso di posizione" to "Concedilo dalle impostazioni dell'app"
            onlyApproximate && !simulating -> "Serve la posizione precisa" to "Attivala dalle impostazioni dell'app"
            styleError != null && !guided -> "Mappa non caricata" to (styleError ?: "")
            gpsDisabled && !simulating -> "GPS spento" to "Attiva la posizione dalle impostazioni rapide"
            !hasFix -> "In attesa del GPS…" to pendingPlace?.let { "Poi parto per ${it.name}" }.orEmpty()
            travel != null -> travel
            noRoads && !guided -> "Strade non arrivate" to (if (isOnline()) "Internet c'è, ma OpenFreeMap non risponde; riprovo"
                else "Nessuna connessione a internet")
            else -> "" to ""
        }
        hud.status = status
        hud.statusDetail = detail
        hud.note = if (status.isEmpty()) journeyNote() else ""
        hud.waiting = pendingPlace != null
        // Se le strade non arrivano ricarico lo stile, a intervalli crescenti (1, 2, 4 minuti, poi ogni 5):
        // non troppo spesso, perché la ricarica interrompe gli scaricamenti in corso.
        if (noRoads) {
            if (lastStyleReload == 0L) lastStyleReload = now
            if (now - lastStyleReload > styleReloadDelay) {
                lastStyleReload = now
                styleReloadDelay = (styleReloadDelay * 2).coerceAtMost(300_000L)
                Log.i(TAG, "strade non arrivate: ricarico lo stile")
                applyStyle()
            }
        }
    }

    /** Nome di una via o, se non ne ha uno, la sua sigla ("SS33"). */
    private fun streetName(f: Feature): String? = listOf("name", "ref").firstNotNullOfOrNull { k ->
        if (f.hasProperty(k)) f.getStringProperty(k).takeIf { it.isNotBlank() } else null
    }

    /** Nome della strada nel punto [p] andando verso [dir], oppure "" (anche se il punto non è sullo schermo). */
    private fun streetAt(m: MapLibreMap, p: LL, dir: Double): String {
        val q = m.projection.toScreenLocation(LatLng(p.lat, p.lon))
        if (q.x < 0 || q.x > mapView.width || q.y < 0 || q.y > mapView.height) return ""
        val r = 40 * resources.displayMetrics.density
        return try {
            val lines = ArrayList<NamedLine>()
            for (f in m.queryRenderedFeatures(RectF(q.x - r, q.y - r, q.x + r, q.y + r), MapStyle.NAME_LAYER)) {
                val name = streetName(f) ?: continue
                for (l in linesOf(f)) lines.add(NamedLine(name, l))
            }
            Guidance.streetAlong(lines, p, dir)
        } catch (e: Exception) {
            ""
        }
    }

    /** Le linee di un elemento della mappa, come liste di punti. */
    private fun linesOf(f: Feature): List<List<LL>> {
        val lines: List<List<Point>> = when (val g = f.geometry()) {
            is LineString -> listOf(g.coordinates())
            is MultiLineString -> g.coordinates()
            else -> emptyList()
        }
        return lines.map { l -> l.map { LL(it.latitude(), it.longitude()) } }
    }

    // --- Viaggio vero ---

    /** Un viaggio in corso, vero o simulato, come serve allo schermo. I metri sono quelli della linea di [current]. */
    private interface Ride {
        fun current(): ShownTrip?
        val done: Double
        fun lightsAhead(): List<Double>
        /** A quale semaforo si gira, contando da qui: 0 se la prossima manovra non è a un semaforo. */
        fun lightsToTurn(m: Maneuver): Int
        fun upcoming(): Pair<Maneuver?, Maneuver?>
        /** Il punto d'arrivo, o null finché non è vicino o non si sa. */
        fun end(): LL?
        /** Metri e secondi all'arrivo. */
        fun remaining(): Double
        fun remainingS(): Double
        fun progress(): Float
    }

    /** Dove si vuole andare, se si aspetta ancora il GPS per partire. */
    private var pendingPlace: Place? = null
        set(value) {
            if (value != null && field != value) pendingSince = SystemClock.elapsedRealtime()
            field = value
        }
    private var pendingSince = 0L

    /** Una destinazione scelta e poi dimenticata non deve far partire un viaggio mezz'ora dopo. */
    private fun dropOldPending() {
        if (pendingPlace == null || SystemClock.elapsedRealtime() - pendingSince < PENDING_MS) return
        pendingPlace = null
        hud.showBanner("Posizione non trovata: scegli di nuovo dove andare", 6000)
    }
    /** Perché l'ultimo percorso chiesto non è arrivato, null se è arrivato. */
    private var failed: Why? = null
    private var closing = ""

    /** Con [simulated] il posto scelto non fa partire un viaggio vero ma uno finto. */
    private fun openSearch(simulated: Boolean = false) {
        search.open(if (hasFix) LL(lat, lon) else if (simulated) lastKnown() else null, Recents.read(prefs.getString("recents", null)), simulated)
    }

    private fun remember(place: Place) {
        prefs.edit().putString("recents", Recents.write(Recents.with(Recents.read(prefs.getString("recents", null)), place))).apply()
    }

    /** L'ultima posizione nota, o Milano: da lì parte una simulazione quando il GPS non c'è, per esempio in casa. */
    private fun lastKnown() = LL(prefs.getFloat("lastLat", 45.4765f).toDouble(), prefs.getFloat("lastLon", 9.2080f).toDouble())

    /** Un viaggio finto verso [place]: percorso, indicazioni e voce sono quelli veri, l'auto va da sola. */
    private fun simulate(place: Place) {
        if (traveling) return
        pendingPlace = null
        if (simulating) stopSimulation()
        holdUntil = 0L
        if (!hasFix) {
            lastKnown().let { setTarget(it.lat, it.lon, 0.0, 0f) }
            hud.showBanner("Niente GPS: simulazione dall'ultima posizione nota", NO_GPS_NOTE_MS)
        }
        remember(place)
        journey.start(place, hud.tolls, Fix(LL(lat, lon), null, 0.0, 5.0, Journey.now()), simulated = true)
        showJourney()
    }

    private fun stopSimulation() {
        if (!journey.simulated) return toggleDemo()
        journey.stop()
        hud.showBanner("Simulazione finita", ARRIVED_MS)
    }

    private fun togglePause() {
        if (journey.simulated) journey.pause(!journey.paused) else demoPaused = demo != null && !demoPaused
    }

    /** Parte per [place], appena si sa con precisione da dove. */
    private fun goTo(place: Place) {
        // Mai una simulazione al posto di un viaggio vero, nemmeno mentre si aspetta il GPS. E l'auto torna subito dov'è davvero.
        if (simulating) {
            stopSimulation()
            lastReal?.let { setTarget(it.at.lat, it.at.lon, it.heading, 0f); lat = tLat; lon = tLon }
        }
        val from = lastReal?.takeIf { Journey.now() - it.timeMs < START_AGE_MS && it.accuracyM < START_ACCURACY_M }
        if (from == null || !granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            pendingPlace = place
            return
        }
        pendingPlace = null
        // Scelto prima e partito adesso, mentre si stava per simulare altro: il viaggio vero viene prima.
        if (search.isSimulating) search.close()
        holdUntil = 0L
        remember(place)
        journey.start(place, hud.tolls, from)
        showJourney()
        askForNotes()
        if (place.warning.isNotEmpty()) hud.showBanner("${place.name}: ${place.warning}", 6000)
    }

    /** Una volta sola, al primo viaggio: serve all'avviso "Viaggio in corso", da cui si torna qui o si finisce il viaggio. */
    private fun askForNotes() {
        if (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS) || prefs.getBoolean("notesAsked", false)) return
        prefs.edit().putBoolean("notesAsked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), ASK_NOTES)
    }

    /** "Fine del viaggio" nel menu, o la rinuncia a una destinazione che aspetta il GPS. */
    private fun endTrip() {
        pendingPlace = null
        journey.stop()
    }

    /** Mostra il viaggio in corso, appena partito o già avviato prima di aprire questo schermo. */
    private fun showJourney() {
        failed = null
        live = LiveDrive()
        journey.screen = onJourney
        journey.ended = ::hideJourney
        journey.roadsNear = { p -> nearTiles.get(Geo.tilesAround(p, 50.0)).values.flatMap { it.roads } }
        hud.traveling = true
        hud.closedRoads = journey.closedCount
        hud.offerUndo = false
    }

    private fun hideJourney() {
        live = null
        failed = null
        hud.traveling = false
        hud.closedRoads = 0
        hud.offerUndo = false
        hud.progress = null
        route = emptyList()
        pushRoute()
    }

    private fun closeRoad() {
        val c = journey.closeRoad()
        if (c == null) hud.showBanner("Qui non c'è una strada da evitare", 3000)
    }

    private fun undoClosed() {
        failed = null
        journey.undoClosed()
        hud.closedRoads = journey.closedCount
        hud.offerUndo = false
        hud.showBanner("Strada di nuovo aperta", 3000)
    }

    private fun toggleTolls() {
        failed = null
        hud.tolls = !hud.tolls
        prefs.edit().putBoolean("tolls", hud.tolls).apply()
        Journey.running()?.setTolls(hud.tolls)
    }

    private val hideUndo = Runnable { hud.offerUndo = false }

    /** Quello che chi guida deve sapere anche senza la voce. */
    private val onJourney = object : NavigationListener {
        override fun routeReady(route: Route, why: Ask, closedAnyway: Boolean) {
            failed = null
            if (why == Ask.CLOSED && closedAnyway) hud.showBanner("Non c'è un'altra strada: si passa di lì", 6000)
        }

        override fun routeFailed(why: Why, ask: Ask) {
            failed = why
            if (why == Why.NO_ANSWER) return
            hud.showBanner(if (ask == Ask.START) "Non riesco a calcolare il percorso" else "Non riesco a calcolare un altro percorso", 6000)
            // Riprovare uguale non serve: si sceglie un'altra destinazione.
            if (ask == Ask.START) main.post { journey.stop() }
        }

        override fun closedNoted(closed: ClosedRoad) {
            // Un tentativo andato male prima non dice niente di questo.
            failed = null
            closing = closed.name
            hud.closedRoads = journey.closedCount
            hud.offerUndo = true
            main.removeCallbacks(hideUndo)
            main.postDelayed(hideUndo, UNDO_MS)
        }

        override fun closedCorrected(closed: ClosedRoad) { closing = closed.name }
        /** Fuori dalle gallerie resta scritto finché dura: vedi [journeyStatus]. */
        override fun gpsLost(inTunnel: Boolean) { if (inTunnel) hud.showBanner("Galleria: vado avanti a stima", 4000) }
    }

    /** Cosa si sta aspettando durante il viaggio, da scrivere al posto dell'indicazione. Null se non manca niente. */
    private fun journeyStatus(): Pair<String, String>? {
        val j = Journey.running() ?: return pendingPlace?.let { "GPS impreciso" to "Poi parto per ${it.name}" }
        val t = j.trip
        val what = when {
            t == null -> "Calcolo il percorso…"
            t.blind -> return "GPS perso" to if (pendingPlace == null) "Aspetto che torni il segnale" else "Aspetto il GPS per cambiare meta"
            // Senza rete si torna alle indicazioni di prima, che valgono ancora oltre la strada chiusa: lo dice [journeyNote].
            j.wanted == Ask.CLOSED && (t.offRoute || failed != Why.NO_ANSWER) -> "Cerco un'altra strada…"
            t.offRoute && !j.arrived -> "Ricalcolo…"
            else -> return null
        }
        return what to when {
            failed == Why.NO_ANSWER -> if (isOnline()) "Il servizio non risponde: riprovo da solo" else "Manca internet: riprovo da solo"
            j.wanted == Ask.CLOSED && closing.isNotEmpty() -> "Evito $closing"
            else -> ""
        }
    }

    /** Quello che è bene sapere mentre le indicazioni vanno avanti. */
    private fun journeyNote(): String {
        val j = Journey.running() ?: return ""
        return when {
            pendingPlace != null -> "Aspetto il GPS per cambiare meta"
            j.trip == null || j.wanted == null || failed != Why.NO_ANSWER -> ""
            isOnline() -> "Nessuna risposta: percorso di prima"
            else -> "Manca internet: percorso di prima"
        }
    }

    /** Disegna il viaggio di [journey]: prepara la linea attorno all'auto, ci fa scorrere sopra la freccia, colora la strada davanti. */
    private inner class LiveDrive : Ride {
        private var shown: LiveTrip? = null
        private var making: Any? = null
        private var tilesUsed = emptySet<TileId>()
        private var checked = 0L
        private val glide = Glide()
        private var glideOn: Route? = null
        /** L'ultimo percorso arrivato, e da quando la sua linea si sta preparando. */
        private var wanted: Route? = null
        private var wantedAt = 0L
        /** La linea vecchia è già stata tolta e quella nuova non è ancora pronta. */
        var lineComing = false
            private set
        /** Quanto è spostata la freccia dalla linea, in gradi, mentre ci entra: sparisce in un secondo. */
        private var asideLat = 0.0
        private var asideLon = 0.0
        private var lastRouteUpdate = 0L
        var onLine = false
            private set
        override var done = 0.0
            private set

        fun step(dt: Double) {
            val t = journey.trip
            if (t == null) return
            prepare(t)
            val s = shown
            if (wanted !== t.route) {
                wanted = t.route
                wantedAt = SystemClock.elapsedRealtime()
            }
            val good = s != null && s.route === t.route && !t.offRoute
            if (!good) {
                onLine = false
                // Le indicazioni sono già quelle del percorso nuovo: quella vecchia non può restare disegnata, manderebbe da un'altra parte.
                if (s?.route !== t.route && route.isNotEmpty()) {
                    lineComing = true
                    lastRouteUpdate = 0L
                    route = emptyList()
                    pushRoute()
                } else if (route.isEmpty() && s != null && s.route === t.route) {
                    // Già di nuovo fuori dal percorso, e magari senza rete: la strada a cui tornare si deve vedere lo stesso.
                    showLine(s, s.lineM(t.done))
                }
                return
            }
            s!!
            val now = SystemClock.elapsedRealtime()
            if (glideOn !== t.route || !onLine) {
                glideOn = t.route
                glide.reset(t.done)
            }
            val m = glide.step(t.done, if (t.guessed) 0.0 else (journey.clock() - journey.seenAt) / 1000.0, t.speed, dt).coerceAtMost(t.route.length)
            done = s.lineM(m)
            val p = s.line.at(done)
            if (!onLine) {
                onLine = true
                asideLat = lat - p.lat
                asideLon = lon - p.lon
                // Da lontano non si scivola sui palazzi.
                if (!hasFix || Geo.distance(lat, lon, p.lat, p.lon) > JUMP_M) { asideLat = 0.0; asideLon = 0.0 }
            }
            val k = Glide.fade(dt)
            asideLat *= k
            asideLon *= k
            setTarget(p.lat + asideLat, p.lon + asideLon, s.mapBearing(done), if (t.blind) 0f else t.speed.toFloat())
            if (now - lastRouteUpdate >= 100) {
                lastRouteUpdate = now
                showLine(s, done)
            }
        }

        /** Colora la strada davanti, da [m] metri della linea. */
        private fun showLine(s: LiveTrip, m: Double) {
            done = m
            val hidden = ROUTE_START_DP * Geo.metersPerDp(zoom, lat)
            route = s.line.glow(m + hidden, s.shownTo(m, ROUTE_SHOWN_M))
            lineComing = false
            pushRoute()
        }

        /** Rifà la linea quando cambia il percorso, quando si è andati avanti, e quando arrivano strade nuove: danno la larghezza e le rotonde. */
        private fun prepare(t: Trip) {
            if (making != null) return
            val now = SystemClock.elapsedRealtime()
            val stale = shown?.goodFor(t.route, t.done) != true
            if (!stale && now - checked < 1000) return
            checked = now
            val tiles = nearTiles.get(Geo.tilesAround(t.at, NEAR_M))
            if (!stale && tiles.keys == tilesUsed) return
            val mine = Any()
            making = mine
            tilesUsed = tiles.keys
            val lights = journey.routeLights
            routeSearch.execute {
                val made = LiveTrip(t.route, t.done, ringsAround.of(tiles.values), tiles.values.flatMap { it.drawn }, lights)
                runOnUiThread {
                    if (making !== mine) return@runOnUiThread
                    making = null
                    if (live !== this || journey.trip == null) return@runOnUiThread
                    if (shown?.route !== made.route) {
                        arrowsZoom = 0.0
                        if (made.route === wanted) Log.i(TAG, "linea nuova dopo ${SystemClock.elapsedRealtime() - wantedAt} ms")
                    }
                    shown = made
                    pictureOld = true
                }
            }
        }

        override fun current(): ShownTrip? = shown
        override fun lightsAhead(): List<Double> = shown?.lights.orEmpty().filter { it > done - DemoTrip.LIGHT_PASSED_M }
        override fun lightsToTurn(m: Maneuver): Int = if (m.turn == Turn.ARRIVE || m.turn == Turn.ROUNDABOUT) 0 else m.lights
        /** Fuori dal percorso le indicazioni vecchie non valgono più. */
        override fun upcoming(): Pair<Maneuver?, Maneuver?> = if (journey.arrived) Maneuver(Turn.ARRIVE, 0.0, LL(lat, lon)) to null
            else journey.trip?.takeIf { !it.offRoute }?.let { it.now to it.then } ?: (null to null)
        override fun end(): LL? = shown?.end
        override fun remaining(): Double = if (journey.arrived) 0.0 else journey.trip?.leftM ?: 0.0
        override fun remainingS(): Double = if (journey.arrived) 0.0 else journey.trip?.leftS ?: 0.0
        override fun progress(): Float = remaining().let { left -> if (left + journey.drivenM <= 0) 0f else (journey.drivenM / (left + journey.drivenM)).toFloat() }
    }

    // --- Modalità prova ---

    private fun toggleDemo(arrived: Boolean = false) {
        val running = demo
        if (running != null || demoRequested || demoSearch != null) {
            demo = null
            demoSearch = null
            demoRequested = false
            demoPaused = false
            hud.demoRunning = false
            hud.progress = null
            route = emptyList()
            pushRoute()
            tSpeed = 0f
            if (arrived) {
                // "Arrivato!" al posto dell'indicazione, ancora per qualche secondo.
                holdUntil = SystemClock.elapsedRealtime() + ARRIVED_MS
                hud.maneuver = Maneuver(Turn.ARRIVE, 0.0, LL(lat, lon))
                hud.maneuverThen = null
                hud.maneuverStreet = ""
                hud.lightsToTurn = 0
                hud.remainingM = 0.0
                hud.remainingS = 0.0
                hud.progress = 1f
            } else {
                hud.showBanner("Simulazione finita", ARRIVED_MS)
            }
            return
        }
        pendingPlace = null
        val m = map
        if (m == null) {
            hud.showBanner("Aspetta che compaia la mappa")
            return
        }
        if (!hasFix) {
            // Senza GPS (per esempio in casa) la simulazione parte dall'ultima posizione nota, o da Milano.
            lastKnown().let { setTarget(it.lat, it.lon, 0.0, 0f) }
            demoRequested = true
            demoAskedAt = SystemClock.elapsedRealtime()
            demoWaitTold = false
            hud.demoRunning = true
            hud.showBanner("Niente GPS: simulazione dall'ultima posizione nota", NO_GPS_NOTE_MS)
            Log.i(TAG, "simulazione chiesta senza GPS")
            return
        }
        startDemo()
    }

    private fun tellWaiting() {
        if (demoWaitTold) return
        demoWaitTold = true
        Log.i(TAG, "simulazione in attesa delle strade")
        hud.showBanner("Carico le strade qui attorno…", DEMO_WAIT_MS)
    }

    /** Le strade per la simulazione non arrivano: parte con quelle che ci sono, o se non ce n'è nessuna lo dice e smette di aspettare. */
    private fun giveUpWaiting() {
        if (nearTiles.get(Geo.tilesAround(LL(lat, lon), NEAR_M)).isNotEmpty()) {
            startDemo(withWhatThereIs = true)
            return
        }
        demoRequested = false
        hud.demoRunning = false
        hud.showBanner("Strade non arrivate: controlla la connessione", 5000)
        Log.i(TAG, "simulazione rinunciata: nessuna strada arrivata")
    }

    /**
     * Cerca un percorso con le strade qui attorno e fa partire la simulazione. La ricerca può durare anche un secondo:
     * si fa fuori dal thread che disegna, così la mappa non si blocca. Se le strade non ci sono ancora resta in attesa
     * ([demoRequested]).
     */
    private fun startDemo(withWhatThereIs: Boolean = false) {
        hud.demoRunning = true
        val from = LL(lat, lon)
        val around = Geo.tilesAround(from, NEAR_M)
        if (!withWhatThereIs && !nearTiles.ready(around)) {
            if (!demoRequested) {
                demoRequested = true
                demoAskedAt = SystemClock.elapsedRealtime()
                demoWaitTold = false
                tellWaiting()
            }
            return
        }
        val search = Any()
        demoSearch = search
        val tiles = nearTiles.get(around).values
        val dir = heading
        routeSearch.execute {
            val directed = Roundabouts.direct(tiles.flatMap { it.roads })
            val tripM = intent.getFloatExtra("trip", 0f).toDouble().takeIf { it > 0 } ?: TRIP_DEFAULT_M
            val trip = DemoTrip.of(DemoRoute.build(directed.roads, from, dir), directed, tiles.flatMap { it.names }, tripM, trafficLights::near, tiles.flatMap { it.drawn })
            val path = trip.path
            val length = trip.length
            runOnUiThread {
                // Nel frattempo la simulazione può essere stata fermata dal tasto, o l'app chiusa.
                if (demoSearch !== search) return@runOnUiThread
                demoSearch = null
                if (path.size < 2 || length < 200) {
                    Log.i(TAG, "simulazione non avviata: percorso di ${length.toInt()} m con ${directed.roads.size} strade")
                    demoRequested = false
                    hud.demoRunning = false
                    hud.showBanner("Nessuna strada qui vicino")
                    return@runOnUiThread
                }
                demoRequested = false
                autoDemoDone = true
                demo = DemoDrive(trip)
                route = trip.line.glow(0.0, minOf(length, tripM, ROUTE_SHOWN_M))
                pushRoute()
                hud.showBanner("Simulazione: segui la linea colorata")
                Log.i(TAG, "simulazione avviata, percorso di ${length.toInt()} m")
            }
        }
    }

    /** Velocità massima credibile (m/s) sulla strada sotto l'auto: 50 km/h in città, di più su superstrade e autostrade. */
    private fun speedLimitAt(m: MapLibreMap, p: LL, dir: Double): Double {
        if (tiltShown != null) {
            val roads = nearTiles.get(Geo.tilesAround(p, STREET_M)).values.flatMap { it.roads }.filter { passes(it.points, p) }.map { NamedLine(it.cls, it.points) }
            return DemoRoute.speedLimitKmh(Guidance.streetAlong(roads, p, dir)) / 3.6
        }
        val q = m.projection.toScreenLocation(LatLng(p.lat, p.lon))
        val r = 20 * resources.displayMetrics.density
        val lines = ArrayList<NamedLine>()
        for (f in m.queryRenderedFeatures(RectF(q.x - r, q.y - r, q.x + r, q.y + r), *MapStyle.ROAD_LAYERS)) {
            val cls = if (f.hasProperty("class")) f.getStringProperty("class") else ""
            for (l in linesOf(f)) lines.add(NamedLine(cls, l))
        }
        return DemoRoute.speedLimitKmh(Guidance.streetAlong(lines, p, dir)) / 3.6
    }

    /**
     * Simulazione di viaggio: l'auto percorre il percorso colorato a velocità che cambia da sola, senza
     * superare quella credibile per la strada (50 km/h in città, di più in autostrada). Rallenta nelle curve.
     */
    private inner class DemoDrive(private var trip: DemoTrip) : Ride {
        /** Lunghezza del viaggio: 5 km, o quanto chiesto dalle prove automatiche (extra "trip"). */
        private val tripM get() = trip.tripM
        private val path get() = trip.path
        private val total get() = trip.length
        /** Metri fatti. */
        override var done = 0.0
            private set
        private var time = 0.0
        private var v = 8.0
        private var limit = 50 / 3.6
        private var lastLimit = -10.0
        private val stopAt = intent.getFloatExtra("stop", 0f).toDouble()
        private var lastRouteUpdate = 0.0
        private var lastExtendTry = -10.0
        private var extended = 0
        private var searching = false
        private var endPoint: LL? = null
        private val toggleLater = intent.getStringExtra("toggle_later")
            ?.let { n -> MapStyle.Option.values().firstOrNull { it.name == n } }
        /** Per le prove: dieci secondi dopo la fermata passa allo stile seguente. */
        private val styleLater = intent.getBooleanExtra("style_later", false)
        private var styleDone = false
        private var stoppedAt = 0.0

        fun step(dt: Double) {
            if (dt <= 0) return
            time += dt
            // Per le prove: l'auto si ferma a "stop" metri dall'arrivo, per guardare la mappa da ferma.
            if (stopAt > 0 && total >= tripM && remaining() <= stopAt) {
                if (v > 0) {
                    stoppedAt = time
                    Log.i(TAG, "auto ferma a ${remaining().toInt()} m dall'arrivo")
                }
                v = 0.0
                setTarget(tLat, tLon, null, 0f)
                if (styleLater && !styleDone && time - stoppedAt > 10) {
                    styleDone = true
                    nextStyle()
                }
                if (toggleLater != null && time - stoppedAt > 10 && time - dt - stoppedAt <= 10) toggleOption(toggleLater)
                return
            }
            if (time - lastLimit > 1.0) {
                lastLimit = time
                map?.let { limit = speedLimitAt(it, DemoRoute.at(path, done).first, heading) }
            }
            // Velocità voluta: sale e scende da sola sotto il limite, e nelle curve strette rallenta.
            val cruise = limit * (0.8 + 0.2 * kotlin.math.sin(time / 6.0 - Math.PI / 2))
            val want = minOf(cruise, trip.curveSpeed(done, limit))
            v += (want - v) * (1 - exp(-dt * 1.5))
            done += v * dt
            // Il viaggio si allunga da solo con le strade che compaiono davanti, fino a tripM metri.
            if (total - done < 350 && total < tripM && time - lastExtendTry > 1.0) {
                lastExtendTry = time
                extend()
            }
            // Se le strade finiscono prima (vicolo cieco, o si potrebbe proseguire solo contromano), l'arrivo è lì.
            if (total < tripM && total - done < 60 && !searching && nearTiles.ready(Geo.tilesAround(path.last(), NEAR_M))) {
                Log.i(TAG, "simulazione accorciata: nessuna strada oltre ${total.toInt()} m")
                trip = trip.endingHere()
            }
            if (done >= total || done >= tripM) {
                Log.i(TAG, "simulazione arrivata dopo ${done.toInt()} m (allungata $extended volte)")
                toggleDemo(arrived = true)
                return
            }
            val p = trip.line.at(done)
            setTarget(p.lat, p.lon, trip.mapBearing(done), v.toFloat())
            // Coloro solo la strada ancora da fare, aggiornata 10 volte al secondo.
            if (time - lastRouteUpdate > 0.1) {
                lastRouteUpdate = time
                // La linea comincia sempre sotto la freccia, che è lunga una trentina di dp: tra un aggiornamento e l'altro
                // l'auto avanza di pochi dp, quindi l'inizio non si vede mai muovere.
                val hidden = ROUTE_START_DP * Geo.metersPerDp(zoom, lat)
                route = trip.line.glow(done + hidden, minOf(tripM, trip.shownTo(done, ROUTE_SHOWN_M)))
                pushRoute()
            }
            // Per le prove automatiche: cambio un'opzione a viaggio in corso (ricarica dello stile).
            if (toggleLater != null && stopAt <= 0 && time > 6 && time - dt <= 6) toggleOption(toggleLater)
        }

        override fun current(): DemoTrip = trip

        override fun lightsAhead(): List<Double> = trip.lightsAhead(done)

        /** A quale semaforo si gira, contando da qui: 0 se la prossima manovra non è a un semaforo. */
        override fun lightsToTurn(m: Maneuver): Int =
            if (m.turn == Turn.ARRIVE || m.turn == Turn.ROUNDABOUT) 0 else TrafficLights.countTo(trip.lights, done, done + m.distanceM)

        override fun upcoming(): Pair<Maneuver?, Maneuver?> = Guidance.upcoming(trip.plan, done)

        /** Il punto d'arrivo, o null finché il viaggio si sta ancora allungando. */
        override fun end(): LL? {
            if (total < tripM) return null
            return endPoint ?: trip.line.at(tripM).also { endPoint = it }
        }

        /** Con la velocità media finora, tra 25 e 90 km/h. */
        override fun remainingS(): Double = remaining() / (if (time > 5) done / time else v).coerceIn(7.0, 25.0)

        override fun progress() = (done / tripM).toFloat()

        override fun remaining(): Double = (tripM - done).coerceAtLeast(0.0)

        private fun extend() {
            if (searching) return
            val soFar = trip
            val around = Geo.tilesAround(soFar.path.last(), NEAR_M)
            if (!nearTiles.ready(around)) return
            searching = true
            val tiles = nearTiles.get(around).values
            // La ricerca può durare qualche decina di millisecondi: fuori dal thread che disegna, così la mappa non scatta.
            routeSearch.execute {
                val longer = soFar.extended(Roundabouts.direct(tiles.flatMap { it.roads }), tiles.flatMap { it.names }, 1500.0, tiles.flatMap { it.drawn })
                runOnUiThread {
                    searching = false
                    if (demo === this && longer.length - soFar.length >= 60) {
                        trip = longer
                        extended++
                        Log.i(TAG, "simulazione allungata a ${total.toInt()} m")
                    }
                }
            }
        }
    }
}
