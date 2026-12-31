package it.minimapnav

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil

/** La mappa sul telefono, per tutta l'app: la aprono il viaggio, il disegno e [MapJob], ed è sempre la stessa. */
@SuppressLint("StaticFieldLeak")
object PhoneMap {
    private const val TAG = "MinimapNav"

    /** A che punto è lo scaricamento, null se è fermo. */
    @Volatile var progress: MapUpdate.Progress? = null
    /** C'è un viaggio: la mappa non si aggiorna, né prima di cominciare né a metà. */
    @Volatile var traveling = false

    private lateinit var app: Context
    @Volatile private var opened: MapData? = null
    private var failedAt = 0L
    /** C'è chi disegna: un aggiornamento di notte non ha schermo. */
    @Volatile private var drawing = false

    /** Dove si è, se si sa: la prima mappa si scarica cominciando da qui. */
    @Volatile var near: LL? = null

    /**
     * Strade, nomi e parcheggi attorno all'auto, letti per conto nostro. Uno solo per lo schermo del telefono e per il display, che va avanti anche quando quello non c'è
     * più: due si scaricherebbero le stesse cose nella stessa cartella.
     */
    val around by lazy { NearTiles(File(app.cacheDir, "riquadri"), MapStyle.SOURCE_URL, tiles::fetch) }

    fun prepare(context: Context) { app = context.applicationContext }

    /** Da qui in poi chi disegna riceve i riquadri del telefono. Va chiamata una volta, dopo che MapLibre è pronto. Il disco lo legge un altro thread. */
    @Synchronized
    fun install(context: Context) {
        if (drawing) return
        prepare(context)
        drawing = true
        // Il limite per server è quello che usa MapLibre da solo.
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 }).addInterceptor { chain ->
            val a = tiles.answer(chain.request().url.toString()) ?: return@addInterceptor chain.proceed(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(a.code).message("dal telefono")
                .header("Cache-Control", "max-age=${a.seconds}").body(a.body.toResponseBody(a.type.toMediaType())).build()
        }.build())
        Thread({
            val what = data()?.withMap { if (it == null) "nessuna" else it.version + if (it.whole) "" else ", incompleta" }
            Log.i(TAG, "mappa sul telefono: $what")
            changed()
        }, "mappa").start()
        app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                tiles.online()
                reconnect()
            }
        })
    }

    /** La mappa, o null se non si riesce ad aprire. La prima volta legge il disco: mai dal thread che disegna. */
    @Synchronized
    fun data(): MapData? {
        opened?.let { return it }
        // Se il disco dà errore si riprova, ma non a ogni riquadro.
        if (failedAt != 0L && System.nanoTime() - failedAt < TimeUnit.MINUTES.toNanos(1)) return null
        return try {
            // Fuori dalle copie di sicurezza di Android: si riscarica.
            MapData(File(app.noBackupFilesDir, "mappa")) { SqlTiles(it) }.also { opened = it }
        } catch (e: Exception) {
            failedAt = System.nanoTime()
            Log.e(TAG, "mappa sul telefono: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Che mappa c'è, per il menu. Si legge da qualunque thread senza aspettare. */
    @Volatile private var have = PhoneMapState()

    fun state(): PhoneMapState {
        val p = progress
        return have.copy(working = p != null, updating = p?.whole == false, waiting = p == null && MapJob.waiting(app), wifi = freeNetwork(), wanted = MapJob.wanted(app), checked = MapJob.checked(app), trouble = if (p == null) MapJob.trouble(app) else "",
            percent = if (p == null || p.total == 0L) 0 else (p.done * 100 / p.total).toInt())
    }

    /** C'è una rete con cui la mappa si può scaricare: di solito il Wi-Fi. */
    private fun freeNetwork(): Boolean {
        val c = app.getSystemService(ConnectivityManager::class.java)
        val can = c.getNetworkCapabilities(c.activeNetwork ?: return false) ?: return false
        return can.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && can.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun look() {
        val data = opened ?: return
        // Il motore si blocca solo facendo cadere l'app: basta guardarlo all'avvio e quando cambia la mappa.
        val stuck = phone.stuck
        have = data.withMap { m -> if (m == null) PhoneMapState() else PhoneMapState(true, m.whole, m.data, if (m.whole) data.size() else 0, stuck = stuck) }
    }

    /** Toglie la mappa e non la aggiorna più: si torna a usare la rete. */
    fun remove() {
        MapJob.forget(app)
        Thread({ data()?.clear(); changed() }, "togli-mappa").start()
    }

    /** È cambiata la mappa. Non va chiamata dal thread che disegna: legge il disco. */
    fun changed() {
        look()
        reconnect()
    }

    private fun reconnect() {
        if (!drawing) return
        val here = have.present
        Handler(Looper.getMainLooper()).post {
            // Senza rete MapLibre non chiederebbe niente, nemmeno a noi. Spento e riacceso, riprova subito quello che non era arrivato.
            if (here) { MapLibre.setConnected(false); MapLibre.setConnected(true) } else MapLibre.setConnected(null)
        }
    }

    private val phone by lazy {
        PhoneEngine(data()!!, { app.assets.open("valhalla.json").use { String(it.readBytes()) } }, File(app.noBackupFilesDir, "valhalla.json"),
            File(app.noBackupFilesDir, "calcolo-in-corso"), BuildConfig.GIT_SHA, ::NativeValhalla)
    }

    /** Il server pubblico vuole al massimo una domanda al secondo in tutto: il conto è uno per tutti e due i motori. */
    private val asked = AtomicLong()

    val engine: TripEngine by lazy { TripEngine({ phone.route(it) }, OnlineEngine(BuildConfig.ROUTES, last = asked), ::data) }

    /** Per le strade più veloci: una ricerca in più non deve cambiare quello che [engine] dice dell'ultimo percorso, né farlo aspettare. */
    val search: TripEngine by lazy { TripEngine({ phone.route(it) }, OnlineEngine(BuildConfig.ROUTES, 1_500, asked), ::data, first = engine) }

    val tiles by lazy {
        MapTiles(::data, { NearTiles.download(it, 4_000, 15_000) }, { range -> try { app.assets.open("caratteri/$range.pbf").use { it.readBytes() } } catch (e: IOException) { null } },
            File(app.filesDir, "openfreemap.txt"))
    }

    private var lightsOf: MapData.Live? = null
    private var lightsRead: TrafficLights? = null

    /** I semafori della mappa scaricata, o quelli arrivati con l'app. */
    @Synchronized
    fun lights(): TrafficLights = (data()?.withMap { live ->
        val f = live?.let { File(it.roads, MapData.LIGHTS) }
        if (f == null || !f.exists()) null else {
            if (lightsOf !== live) try { lightsRead = TrafficLights(f.readBytes()); lightsOf = live } catch (e: Exception) { Log.e(TAG, "semafori: ${e.javaClass.simpleName}") }
            lightsRead.takeIf { lightsOf === live }
        }
    }) ?: own

    private val own by lazy { TrafficLights(app.assets.open("semafori.bin").use { it.readBytes() }) }
}
