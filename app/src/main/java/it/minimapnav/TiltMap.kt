package it.minimapnav

import android.graphics.PointF
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * La vista inclinata sulla mappa vera: chiede i quadrati che servono, muove la telecamera e tiene aggiornate le forme. I conti stanno in
 * [TiltCells], [TiltTrip] e [TiltShapes]; qui c'è solo quello che ha bisogno di Android.
 *
 * Due lavori in sottofondo: [slow] prepara la linea e le forme ferme quando arriva un quadrato, [fast] la foschia e i semafori mentre si va.
 */
class TiltMap(val colors: TiltColors, private val tiles: NearTiles, private val post: (() -> Unit) -> Unit) {
    private val cells = TiltCells({ t -> tiles.raw(t)?.let { LandTile.read(it, t.first, t.second) } }, tiles::settled,
        { c, ms, cpu -> Log.i(TAG, "quadrato ${c.x}/${c.y}: $ms ms, di cui $cpu di conti") }, SystemClock::currentThreadTimeMillis) { c, e -> Log.e(TAG, "quadrato saltato: $c", e) }
    private val pace = TiltPace()
    /** Un fotogramma dell'app, [ms] millisecondi dopo quello prima. */
    fun paced(ms: Double) {
        pace.frame(SystemClock.elapsedRealtime(), ms, cells.working)?.let { Log.i(TAG, it) }
    }
    /** La mappa ha disegnato un fotogramma in [ms] millisecondi. */
    fun drewIn(ms: Double) = pace.drawn(ms, cells.working)

    private val slow = worker()
    private val fast = worker()
    @Volatile private var closed = false

    /**
     * L'auto e lo schermo in questo fotogramma. [doneM] e [shownToM]: a che metro della linea è l'auto e fin dove colorarla; [onLine]: se l'auto
     * è sulla linea, altrimenti la linea si vede ma si segue il GPS; [goal]: la meta, null finché non si sa.
     */
    class Now(val lat: Double, val lon: Double, val heading: Double, val kmh: Double, val trip: ShownTrip?, val onLine: Boolean, val doneM: Double, val shownToM: Double,
              val goal: LL?, val showLights: Boolean, val hidden: Set<String>) {
        /** Con i metri contati come in [TiltTrip]. */
        fun from(startM: Double) = Now(lat, lon, heading, kmh, trip, onLine, doneM + startM, shownToM + startM, goal, showLights, hidden)
    }

    fun style(green: Boolean, lat: Double): Style.Builder {
        named.clear()
        pushed = null
        nearAt = 0L
        farFrom = Double.NaN
        hazeFor = null
        signsWere = ""
        cleared = false
        scale = 0.0
        onLine = false
        wasLat = 0.0
        return Style.Builder().fromJson(TiltStyle.build(colors, lat, green)).withImage(TiltStyle.LIGHT_ICON, TiltIcons.light())
    }

    /** Se [style] è già quello inclinato basta accendere o spegnere il verde: ricaricarlo farebbe sparire tutto per un attimo. */
    fun update(style: Style?, green: Boolean): Boolean {
        if (style == null || !style.isFullyLoaded || style.getSource(TiltStyle.GROUND) == null) return false
        style.getLayer(TiltStyle.GREENS)?.setProperties(PropertyFactory.visibility(if (green) Property.VISIBLE else Property.NONE))
        return true
    }

    private var shown: ShownTrip? = null
    /** Lo legge anche [slow], per smettere quando il viaggio cambia. */
    @Volatile private var trip: TiltTrip? = null
    private var signs: TiltSigns? = null
    private var scale = 0.0
    // La linea vera e quella nella corsia giusta distano qualche metro: quando si passa dall'una all'altra ci si scivola sopra.
    private var wasLat = 0.0
    private var wasLon = 0.0
    private var wasHeading = 0.0
    private var offLat = 0.0
    private var offLon = 0.0
    private var offHeading = 0.0
    private var onLine = false
    /** La linea è appena stata rifatta: può essersi spostata di poco. */
    private var retaken = false
    private var side = 1

    /** I riquadri di mappa che servono ai quadrati chiesti, dal più urgente. */
    @Volatile var wantedTiles: List<TileId> = emptyList()
        private set
    val readyCells get() = cells.ready().size

    /** Con la mappa rotonda la mappa è grande come il cerchio: così la prospettiva è la stessa del monitor. */
    fun place(map: MapView, hud: HudView) {
        val b = hud.border(hud.width.toFloat(), hud.height.toFloat())
        val p = map.layoutParams as FrameLayout.LayoutParams
        val side = b?.let { (it.third * 2).roundToInt() } ?: FrameLayout.LayoutParams.MATCH_PARENT
        val left = b?.let { (it.first - it.third).roundToInt() } ?: 0
        val top = b?.let { (it.second - it.third).roundToInt() } ?: 0
        if (p.width == side && p.leftMargin == left && p.topMargin == top) return
        map.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.START).apply { setMargins(left, top, 0, 0) }
    }

    /** Torna grande quanto lo schermo, per la mappa vista dall'alto. */
    fun spread(map: MapView) {
        map.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    /** Come si vedrebbe adesso con la vista inclinata. */
    private fun standing(hud: HudView, now: Now): TiltView {
        val dp = hud.resources.displayMetrics.density.toDouble()
        val point = hud.carPoint(hud.width.toFloat(), hud.height.toFloat(), true)
        val t = trip?.takeIf { now.onLine }
        val car = t?.at(now.doneM) ?: LL(now.lat, now.lon)
        val heading = t?.mapBearing(now.doneM) ?: now.heading
        val b = hud.border(hud.width.toFloat(), hud.height.toFloat())
            ?: return TiltView(car, heading, TiltView.scaleFor(now.kmh, null), hud.width / dp, hud.height / dp, point.x / dp, point.y / dp)
        val side = b.third * 2 / dp
        return TiltView(car, heading, TiltView.scaleFor(now.kmh, side), side, side, (point.x - b.first + b.third) / dp, (point.y - b.second + b.third) / dp)
    }

    /** Mentre si guarda dall'alto: prepara i quadrati e la linea. */
    fun prepare(hud: HudView, given: Now) {
        if (hud.width == 0) return
        val now = take(given)
        ask(standing(hud, now), trip, now)
    }

    /** true se attorno all'auto, fino a [near] metri, è tutto pronto; il secondo valore vale fino a [far] metri, linea compresa. */
    fun covered(hud: HudView, given: Now, near: Double, far: Double): Pair<Boolean, Boolean> {
        if (hud.width == 0) return false to false
        val now = take(given)
        val view = standing(hud, now)
        val gap = view.cells().filter { cells.ready(it) == null }.minOfOrNull { FlatPlane.of(it).outside(view.car) } ?: Double.MAX_VALUE
        return (gap > near) to (gap > far && (!now.onLine || trip?.ready(now.doneM) != false))
    }

    /** true quando in [style] ci sono già isolati e strade. */
    fun drawn(style: Style?) = style != null && pushed?.style === style

    /** Un fotogramma: muove la telecamera e fa partire quello che c'è da rifare. */
    fun frame(map: MapLibreMap, view: MapView, hud: HudView, given: Now, dt: Double) {
        if (view.width == 0 || hud.width == 0) return
        val dp = hud.resources.displayMetrics.density
        val now = take(given)
        allowPitch(map, hud, view, now)
        val t = trip
        val ready = t != null && now.onLine && t.ready(now.doneM)
        val p = if (t != null && ready) t.at(now.doneM) else LL(now.lat, now.lon)
        val h = if (t != null && ready) t.mapBearing(now.doneM) else now.heading
        if (ready != onLine || retaken) {
            onLine = ready
            retaken = false
            // Un salto lungo è un posto nuovo: lì si va subito.
            val near = Geo.distance(p.lat, p.lon, wasLat, wasLon) < 30
            offLat = if (near) wasLat - p.lat else 0.0
            offLon = if (near) wasLon - p.lon else 0.0
            offHeading = if (near) Geo.angleDiff(wasHeading, h) else 0.0
        }
        val k = exp(-dt * 3)
        offLat *= k; offLon *= k; offHeading *= k
        val car = LL(p.lat + offLat, p.lon + offLon)
        val heading = h + offHeading
        wasLat = car.lat; wasLon = car.lon; wasHeading = heading

        val width = view.width / dp.toDouble()
        val height = view.height / dp.toDouble()
        val diameter = if (hud.round) width else null
        val want = TiltView.scaleFor(now.kmh, diameter)
        scale = if (scale == 0.0 || diameter != diameterWas) want else scale + (want - scale) * (1 - exp(-dt * 1.5))
        diameterWas = diameter
        val point = hud.carPoint(hud.width.toFloat(), hud.height.toFloat())
        val carX = (point.x - view.left) / dp.toDouble()
        val carY = (point.y - view.top) / dp.toDouble()
        val see = TiltView(car, heading, scale, width, height, carX, carY)
        val top = (2 * carY - height).coerceAtLeast(0.0) * dp
        val bottom = (height - 2 * carY).coerceAtLeast(0.0) * dp
        map.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(car.lat, car.lon))
            .zoom(ln(Geo.metersPerDp(0.0, car.lat) / scale) / ln(2.0)).bearing(Math.toDegrees(heading)).tilt(TiltView.PITCH).padding(0.0, top, 0.0, bottom).build()))

        // Sopra la mappa: la freccia nel disco, il nord e la meta.
        val unit = (diameter ?: 720.0) / 720
        val free = if (hud.round) null else hud.tiltFree().let { TiltView.Free(it.left / dp.toDouble(), it.top / dp.toDouble(), it.right / dp.toDouble(), it.bottom / dp.toDouble(),
            hud.tiltSides().first / dp.toDouble(), hud.tiltSides().second / dp.toDouble()) }
        val north = see.toward(carX - Math.sin(heading) * 9, carY - Math.cos(heading) * 9).first
        if (abs(north) > .2) side = if (north < 0) -1 else 1
        val turn = if (t != null && ready) Geo.angleDiff(t.carBearing(now.doneM), heading) else 0.0
        fun shown(d: TiltView.Dot) = HudView.Dot(((d.x * dp) + view.left).toFloat(), ((d.y * dp) + view.top).toFloat(), (d.radius * dp).toFloat(), d.seen.toFloat())
        val goal = now.goal?.let { g -> see.goalDot(g, unit, free, if (see.toward(carX + 1, carY).first < 0) -1 else side) }
        val n = see.northDot(unit, free, side).let { if (free == null) it else see.apart(it, goal) }
        hud.tilt = HudView.Tilt(turn, (if (hud.round) 31 * unit else 21.0).toFloat() * dp, shown(n), goal?.let(::shown), colors.route)

        val style = map.style ?: return
        ask(see, t, now)
        shape(style, see, t, now)
        if (t != null) line(style, t, now) else clearLine(style)
        haze(style, see, t, now)
        signs(style, see, hud, now, dt, unit, dp)
    }

    private var diameterWas: Double? = null
    private var pitchOf: MapLibreMap? = null
    private var pitchTold = false
    private var sizeWas = 0
    private var steady = 0

    /**
     * Con l'auto in basso MapLibre non inclina fino al suo massimo: a 60 gradi toglie quello che l'auto sta sotto il centro, e ne restano 53.
     * Il motore accetta un massimo più alto e allora i 60 gradi ci stanno tutti, ma la classe Java lo rifiuta: si passa dal campo privato.
     * Se una versione nuova lo cambia la mappa resta un po' meno inclinata, e nel registro si legge.
     */
    private fun allowPitch(map: MapLibreMap, hud: HudView, view: MapView, now: Now) {
        if (pitchOf !== map) {
            pitchOf = map
            try {
                val engine = MapLibreMap::class.java.getDeclaredField("nativeMapView").apply { isAccessible = true }.get(map)!!
                engine.javaClass.getMethod("setMaxPitch", Double::class.javaPrimitiveType).apply { isAccessible = true }.invoke(engine, TiltView.PITCH + PITCH_ROOM)
            } catch (e: Exception) {
                Log.w(TAG, "inclinazione massima non cambiata", e)
            }
        } else if (view.width != sizeWas) {
            sizeWas = view.width
            steady = 0
        } else if (!pitchTold && ++steady > 10) {
            // Solo quando la mappa ha già la sua misura da un po': nei primi fotogrammi con la mappa rotonda è ancora grande come lo schermo.
            pitchTold = true
            // Quanta strada si vede davanti all'auto, chiesta alla mappa e secondo i nostri conti: devono tornare.
            val dp = hud.resources.displayMetrics.density
            val see = standing(hud, now).let { TiltView(it.car, it.heading, scale, it.width, it.height, it.carX, it.carY) }
            fun ahead(y: Double) = map.projection.fromScreenLocation(PointF((see.carX * dp).toFloat(), (y * dp).toFloat())).let { Geo.distance(wasLat, wasLon, it.latitude, it.longitude).roundToInt() }
            fun told(y: Double) = "${ahead(y)} m (attesi ${see.aheadAt(y).roundToInt()})"
            val panel = if (hud.round) "" else ", sotto il pannello ${told((hud.tiltFree().top - view.top) / dp.toDouble())}"
            Log.i(TAG, "inclinazione vera: ${map.cameraPosition.tilt.roundToInt()} gradi, si vede fino a ${told(0.0)}$panel, ${if (hud.round) "mappa rotonda" else "telefono"}")
        }
    }

    /** Se il viaggio è cambiato rifà la linea, tenendo quello che resta buono. Ritorna [now] con i metri contati come in [trip]. */
    private fun take(now: Now): Now {
        val d = now.trip
        if (d !== shown) {
            val (made, before) = TiltTrip.next(shown, d, trip)
            shown = d
            trip = made
            signs = made?.let { t -> TiltSigns(t, d!!.lights.map { it + t.startM }, d.plan.map { it.copy(distanceM = it.distanceM + t.startM) }, signs.takeIf { before }) }
            retaken = true
            farFrom = Double.NaN
            pushed = null
        }
        return trip?.let { now.from(it.startM) } ?: now
    }

    // --- Quadrati ---

    private var asked = 0L
    private var asking = false

    /** Una volta al secondo: quali quadrati servono adesso e tra poco. */
    private fun ask(see: TiltView, t: TiltTrip?, now: Now) {
        val time = SystemClock.elapsedRealtime()
        if (asking || time - asked < 500) return
        asking = true
        asked = time
        slow.execute {
            try {
                val list = LinkedHashSet<CellId>()
                val seen = see.cells()
                list.addAll(seen)
                if (t != null) {
                    // La linea guarda anche un po' dietro e un po' più avanti di quello che si vede. Il pezzo lontano viene per ultimo.
                    list.addAll(t.cells(now.doneM - 60, now.doneM + AHEAD_STEPS * AHEAD_STEP_M))
                    // Quello che si vedrà più avanti, dopo le svolte.
                    for (m in 1..AHEAD_STEPS) {
                        val at = now.doneM + m * AHEAD_STEP_M
                        if (at < t.endM) list.addAll(TiltView(t.at(at), t.mapBearing(at), see.metersPerDp, see.width, see.height, see.carX, see.carY).cells())
                    }
                    list.addAll(t.cells(now.doneM, now.doneM + LINE_AHEAD_M))
                }
                val order = list.toList()
                wantedTiles = order.flatMap { it.tiles }.distinct()
                cells.want(order)
                visible = seen
                while (!closed && t != null && t === trip && t.work(now.doneM, LINE_AHEAD_M, cells.ready(), cells::coming)) Unit
            } catch (e: Exception) {
                Log.e(TAG, "vista inclinata: giro saltato", e)
            }
            post { asking = false }
        }
    }

    @Volatile private var visible: List<CellId> = emptyList()

    // --- Forme ferme ---

    /** Con cosa sono state fatte le forme che si vedono. */
    private class Pushed(val style: Style, val cells: Set<CellId>, val missing: Set<CellId>, val version: Int, val tripVersion: Int)
    private var pushed: Pushed? = null
    private var shaping = false
    private var shapedAt = 0L

    private fun shape(style: Style, see: TiltView, t: TiltTrip?, now: Now) {
        val time = SystemClock.elapsedRealtime()
        if (shaping || time - shapedAt < 400) return
        val seen = visible
        if (seen.isEmpty()) return
        val version = cells.version
        val tripVersion = t?.version ?: -1
        val old = pushed
        if (old != null && old.style === style && old.version == version && old.tripVersion == tripVersion && seen.all { it in old.cells || it in old.missing }) return
        shaping = true
        shapedAt = time
        slow.execute {
            val t0 = System.nanoTime()
            val made = try {
                val all = cells.ready()
                // Anche quelli attorno, se ci sono: girando l'auto si vedono subito.
                val near = all.values.sortedBy { b -> b.plane.fromLL(see.car).let { it.x * it.x + it.y * it.y } }.take(SHOWN)
                val show = (seen.mapNotNull { all[it] } + near).distinct()
                val missing = seen.filter { it !in all }
                Triple(TiltShapes.ground(show, missing, t), TiltShapes.towers(show, t), Pushed(style, show.map { it.cell }.toSet(), missing.toSet(), version, tripVersion))
            } catch (e: Exception) {
                Log.e(TAG, "forme saltate", e)
                null
            }
            val ms = (System.nanoTime() - t0) / 1_000_000
            post {
                shaping = false
                // Dopo un errore si riprova con calma: a ogni giro sarebbe lo stesso.
                if (made == null) shapedAt = SystemClock.elapsedRealtime() + SHAPE_RETRY_MS
                if (made == null || !style.isFullyLoaded) return@post
                val (ground, towers, what) = made
                set(style, TiltStyle.GROUND, ground)
                set(style, TiltStyle.TOWERS, towers)
                pushed = what
                Log.i(TAG, "forme: ${what.cells.size} quadrati, ${what.missing.size} mancanti, ${ground.length / 1024} KB in $ms ms; quadrati fatti ${cells.count}, " +
                    "in media ${cells.totalMs / cells.count.coerceAtLeast(1)} ms, il più lungo ${cells.worstMs} ms")
            }
        }
    }

    // --- Percorso ---

    private var nearAt = 0L
    private var farFrom = Double.NaN
    private var farVersion = -1
    private var cleared = false

    private fun line(style: Style, t: TiltTrip, now: Now) {
        cleared = false
        val time = SystemClock.elapsedRealtime()
        if (time - nearAt < 45) return
        nearAt = time
        val m = now.doneM
        val end = minOf(t.endM, now.shownToM)
        // Il primo pezzo compare piano sotto la freccia e va con lei; il resto è fermo e si rifà ogni tanto.
        set(style, TiltStyle.ROUTE_NEAR, TiltShapes.line(nearLine(t, m, end)))
        if (m - farFrom in 0.0..FAR_STEP_M && farVersion == t.version) return
        farFrom = m
        farVersion = t.version
        val k = TiltView.growth(now.kmh)
        val fade = m + TiltStyle.END_FROM_M * k
        set(style, TiltStyle.ROUTE_FAR, TiltShapes.line(t.between(m + TiltStyle.FADE_IN_M + FAR_STEP_M, minOf(end, fade))))
        set(style, TiltStyle.ROUTE_END, TiltShapes.line(t.between(fade - 1, minOf(end, m + TiltStyle.END_TO_M * k), 2.0)))
    }

    /** I primi metri davanti all'auto, al massimo fino alla meta: la sfumatura è una frazione della loro lunghezza. */
    private fun nearLine(t: TiltTrip, m: Double, end: Double): List<LL> = t.between(m, minOf(end, m + TiltStyle.NEAR_LINE_M))

    private fun clearLine(style: Style) {
        if (cleared) return
        cleared = true
        for (s in listOf(TiltStyle.ROUTE_NEAR, TiltStyle.ROUTE_FAR, TiltStyle.ROUTE_END)) set(style, s, TiltShapes.NOTHING)
    }

    // --- Foschia e segni ---

    private class HazeFor(val style: Style, val view: TiltView, val trip: TiltTrip?, val version: Int)
    private var hazeFor: HazeFor? = null
    private var hazing = false

    private fun haze(style: Style, see: TiltView, t: TiltTrip?, now: Now) {
        val old = hazeFor
        if (hazing || old != null && old.style === style && old.trip === t && old.version == (t?.version ?: -1) &&
            Geo.distance(old.view.car.lat, old.view.car.lon, see.car.lat, see.car.lon) < 1.5 && abs(Geo.angleDiff(old.view.heading, see.heading)) < .007 &&
            abs(old.view.metersPerDp / see.metersPerDp - 1) < .01) return
        hazing = true
        hazeFor = HazeFor(style, see, t, t?.version ?: -1)
        fast.execute {
            val made = try {
                val k = TiltView.growth(now.kmh)
                val m = now.doneM
                val end = minOf(t?.endM ?: 0.0, now.shownToM)
                val fade = m + TiltStyle.END_FROM_M * k
                val step = (TiltStyle.END_TO_M - TiltStyle.END_FROM_M) * k / FADES
                TiltShapes.haze(see, colors, t?.between(m + TiltStyle.FADE_IN_M, minOf(end, fade), 4.0).orEmpty(),
                    if (t == null) emptyList() else (0 until FADES).map { i -> t.between(fade + i * step - .5, minOf(end, fade + (i + 1) * step), 4.0) to 1 - (i + .5) / FADES })
            } catch (e: Exception) {
                Log.e(TAG, "foschia saltata", e)
                null
            }
            post {
                hazing = false
                if (made != null && style.isFullyLoaded) set(style, TiltStyle.HAZE, made)
            }
        }
    }

    private var signing = false
    private var signedS = 0.0
    private var signsWere = ""
    private val named = HashSet<String>()

    private fun signs(style: Style, see: TiltView, hud: HudView, now: Now, dt: Double, unit: Double, dp: Float) {
        signedS += dt
        val s = signs
        if (s == null) {
            if (signsWere != TiltShapes.NOTHING) { signsWere = TiltShapes.NOTHING; set(style, TiltStyle.SIGNS, TiltShapes.NOTHING) }
            return
        }
        if (signing || signedS < .05) return
        signing = true
        val passed = signedS
        signedS = 0.0
        val round = hud.round
        val size = if (round) 22 * unit.toFloat() else 14f
        val areas = hud.areasFromCar(hud.width.toFloat(), hud.height.toFloat())
        val top = if (round) (if (hud.maneuverThen != null) 178 else 130) * unit else hud.tiltFree().top / dp.toDouble() - 18
        val screen = TiltSigns.Screen(round, if (round) unit else 1.0, areas, top)
        val t = trip
        fast.execute {
            val made = try {
                s.step(now.doneM, see, screen, now.showLights, now.hidden, { TiltIcons.nameWidth(it, size).toDouble() }, size.toDouble(), passed) { m ->
                    TiltView(t!!.at(m), t.mapBearing(m), TiltView.scaleFor(0.0, if (round) see.width else null), see.width, see.height, see.carX, see.carY)
                }
            } catch (e: Exception) {
                Log.e(TAG, "segni saltati", e)
                null
            }
            val text = made?.let(TiltShapes::signs)
            post {
                signing = false
                if (made == null || text == signsWere || !style.isFullyLoaded) return@post
                for (n in made) if (n.icon != TiltStyle.LIGHT_ICON && named.add(n.icon)) style.addImage(n.icon, TiltIcons.name(n.icon, size, colors))
                signsWere = text!!
                set(style, TiltStyle.SIGNS, text)
            }
        }
    }

    private fun set(style: Style, source: String, data: String) { style.getSourceAs<GeoJsonSource>(source)?.setGeoJson(data) }

    fun close() {
        closed = true
        slow.shutdownNow()
        fast.shutdownNow()
        cells.close()
    }

    companion object {
        private const val TAG = "MinimapNav"
        private const val LINE_AHEAD_M = 1400.0
        /** Quanto il massimo del motore deve stare sopra: con l'auto in fondo allo schermo ne toglie 15. */
        private const val PITCH_ROOM = 20.0
        private const val AHEAD_STEPS = 4
        private const val SHAPE_RETRY_MS = 5000L
        private const val AHEAD_STEP_M = 150.0
        /** Ogni quanti metri si rifà la parte lontana del percorso: comincia dove il primo pezzo è già pieno. */
        private const val FAR_STEP_M = 12.0
        private const val FADES = 10
        /** Quanti quadrati attorno all'auto tenere disegnati. */
        private const val SHOWN = 9

        /** Dopo la chiusura i lavori nuovi si scartano. */
        private fun worker(): ExecutorService = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadPoolExecutor.DiscardPolicy())
    }
}
