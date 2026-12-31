package it.minimapnav

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Quello che si vede sul display mentre si va: dove sta l'auto, la mappa attorno, la linea del viaggio e le indicazioni. Fa per il display quello che
 * [MainActivity] fa per la vista tonda del telefono, ma non ha bisogno che lo schermo del telefono sia acceso.
 *
 * Non usa niente di Android. Si usa da un thread solo, lo stesso di [link]; i disegni, che prendono tempo, si preparano con [work] e tornano con [back].
 */
class DisplayTrip(private val link: DisplayLink, private val world: World, private val work: (() -> Unit) -> Unit, private val back: (() -> Unit) -> Unit) {
    /** La mappa, e i tasti. */
    interface World {
        /** Chiede i riquadri, come [NearTiles.want]. */
        fun want(tiles: Collection<TileId>)
        fun get(tiles: Collection<TileId>): Map<TileId, RoadTile>
        /** Un riquadro com'è arrivato, null se non c'è. Lo chiama chi prepara i disegni. */
        fun raw(tile: TileId): ByteArray?
        fun lights(near: LL, meters: Double): List<LL>
        /** "Strada chiusa" toccata sul display. Chi la esegue poi chiama [closedNoted], o [nothingClosed]. */
        fun closeRoad()
        fun undoClosed()
        /** "Cambia" toccato sul display. Se intanto non si può più, chi lo esegue chiama [fasterGone]. */
        fun takeFaster(f: FasterRoute)
        fun refuseFaster(f: FasterRoute)
    }

    data class Look(val style: RadarStyle, val detail: MapStyle.Detail, val options: Set<MapStyle.Option>, val solidLabels: Boolean = false, val sideBars: Boolean = false)

    /** Come stanno le cose adesso. */
    class Now(
        val look: Look,
        /** L'ultima posizione del GPS, e quanti secondi ha: serve quando non c'è un viaggio. */
        val fix: Fix? = null, val fixAgo: Double = 0.0,
        /** C'è un viaggio, anche se il percorso non è ancora arrivato. */
        val traveling: Boolean = false,
        val trip: Trip? = null, val tripAgo: Double = 0.0, val lights: List<Double> = emptyList(), val drivenM: Double = 0.0, val arrived: Boolean = false,
        val wanted: Ask? = null, val simulated: Boolean = false, val paused: Boolean = false, val times: Int = 1,
        val online: Boolean = true,
        /** I secondi all'arrivo con le code: gli stessi del telefono, se no i due direbbero ore diverse. Null = quelli del viaggio. */
        val leftS: Double? = null, val queues: Queues = Queues.OFF,
        /** La strada più veloce da proporre adesso. */
        val faster: FasterRoute? = null,
        /** L'ora vera, per la luce ([DisplayLight]), e la correzione scelta da chi guida. Null = la luce la decide il display. */
        val utcMs: Long? = null, val light: Int = 0,
        /** L'ora di arrivo già scritta, dati i secondi che mancano. */
        val arrival: (Double) -> String = { "" })

    /** La linea attorno all'auto. I metri mandati al display sono quelli della linea più [offsetM], che non cambiano quando la linea si rifà più avanti. */
    private class Live(val trip: LiveTrip, val offsetM: Double) {
        fun at(m: Double) = trip.lineM(m) + offsetM
    }

    // --- L'auto
    private var started = false
    private var last = 0L
    private var lat = 0.0
    private var lon = 0.0
    private var heading = 0.0
    private var speed = 0.0
    private var zoom = 0.0
    private var toZoom = 0.0
    private var targetFix: Fix? = null
    private val glide = Glide()
    private var glideOn: Route? = null
    private var onLine = false
    /** I metri fatti sul percorso [shownOn], come li mostra il display. */
    private var shownM = 0.0
    private var shownOn: Route? = null
    /** Fino a poco fa mancava il segnale: l'auto intanto è andata avanti, e non deve sembrare che ci arrivi volando. */
    private var wasStill = false
    private val jumpM get() = if (wasStill) BACK_JUMP_M else JUMP_M
    private var asideLat = 0.0
    private var asideLon = 0.0

    // --- La linea
    private var live: Live? = null
    private var making = false
    private var liveTiles = emptySet<TileId>()
    private var liveChecked = NEVER
    private var liveLights: List<Double>? = null
    private val rings = RingsAround()

    // --- La mappa
    private val feed = DisplayFeed()
    private var look: DisplayFeed.Look? = null
    private var lookOf: Look? = null
    /** Usati solo da chi prepara i disegni. */
    private val grounds = HashMap<TileId, DisplayMap.Companion.Ground>()
    private var drawing = false
    private var drawn: RoadPicture.View? = null
    private var drawnAt = NEVER
    private var drawnLook: Look? = null
    private var drawnLive: Live? = null
    private var drawnTiles = emptySet<TileId>()

    // --- Le scritte
    private val hud = DisplayHud()
    private var street = ""
    private var streetAt = NEVER
    private var failed: Why? = null
    private var closing = ""
    private var banner = ""
    private var bannerUntil = NEVER
    private var traveling = false

    // --- I tasti
    private val offer = ClosedOffer()
    private var token = 1L
    private var side = 0
    private var undoSide = -1
    private var undoUntil = NEVER
    /** La strada più veloce che si vede, e quella a cui si è già risposto: sparisce subito, senza aspettare che lo sappia il viaggio. */
    private var faster: FasterRoute? = null
    private var answered: FasterRoute? = null

    /** Da chiamare una decina di volte al secondo finché il display è collegato. [now] in millisecondi, di un orologio che va solo avanti. */
    fun step(now: Long, n: Now) {
        val dt = if (last == 0L) 0.0 else ((now - last) / 1000.0).coerceIn(0.0, 0.5)
        last = now
        if (n.traveling != traveling) {
            traveling = n.traveling
            failed = null
            undoUntil = NEVER
            offer.reset()
            if (!traveling) {
                live = null
                glideOn = null
            }
        }
        val go = if (n.paused) 0.0 else dt * n.times
        val t = n.trip
        // Senza segnale il display lascia l'auto dov'è e com'è. Deve farlo anche la mappa che gli si prepara: se qui si rallentasse e ci si avvicinasse, sarebbe
        // ritagliata per un ingrandimento che il display non mostra, e attorno resterebbe il vuoto.
        val still = started && !valid(n)
        val m = when {
            still -> {
                onLine = false
                toZoom = zoom
                if (t != null) prepare(now, t, n.lights)
                if (t == null || t.route === shownOn) shownM else t.done
            }
            t != null -> follow(now, t, n, go)
            else -> { onLine = false; free(n, go) }
        }
        wasStill = still
        shownM = m
        shownOn = t?.route
        val turn = if (n.arrived) Maneuver(Turn.ARRIVE, 0.0, LL(lat, lon)) else t?.takeIf { !it.offRoute }?.now
        val then = if (n.arrived || turn == null) null else t?.then?.takeIf { Guidance.gap(turn, it) <= THEN_MAX_M }
        if (started && !still || zoom == 0.0) {
            var radius = Geo.viewRadiusFor(speed.toFloat())
            if (turn != null && turn.turn != Turn.STRAIGHT) radius = Geo.radiusForTurn(radius, turn.distanceM, Geo.dialAheadShare(then != null, turn.turn == Turn.ARRIVE), then?.distanceM)
            toZoom = max(Geo.FINEST_ZOOM, Geo.zoomFor(radius, RADIUS_DP, lat))
            zoom = if (zoom == 0.0) toZoom else zoom + (toZoom - zoom) * (1 - exp(-go * 1.5))
        }
        if (started) {
            val l = live?.takeIf { it.trip.route === t?.route }
            val metres = when {
                t == null -> 0.0
                l != null -> l.at(m)
                else -> m
            }
            val coloured = if (l == null) metres else l.offsetM + l.trip.shownTo(metres - l.offsetM, ROUTE_SHOWN_M)
            link.pose(DisplayPose(now, LL(lat, lon), heading, zoom, speed, number(t?.route), max(0.0, metres), max(0.0, coloured), valid = valid(n), estimated = t?.guessed == true,
                simulated = n.simulated, paused = n.paused, brightness = n.utcMs?.let { DisplayLight.percent(LL(lat, lon), it, n.light) }))
            names(now)
            draw(now, n)
        }
        interfaceFor(now, n, turn, then)
    }

    private fun valid(n: Now): Boolean = when {
        n.trip != null -> !n.trip.blind
        n.simulated -> true
        else -> n.fix != null && n.fixAgo < GPS_LOST_S
    }

    // ------------------------------------------------------------------ l'auto

    /** Sulla linea se c'è, dove dice il viaggio se se n'è usciti. Dà i metri fatti sul percorso. */
    private fun follow(now: Long, t: Trip, n: Now, go: Double): Double {
        prepare(now, t, n.lights)
        val l = live
        if (l == null || l.trip.route !== t.route || t.offRoute) {
            onLine = false
            val p = Fix(t.at, t.heading, t.speed, 0.0, 0)
            move(p, if (n.paused) 0.0 else n.tripAgo, go, fresh = p.at != targetFix?.at)
            return t.done
        }
        if (glideOn !== t.route || !onLine) {
            glideOn = t.route
            glide.reset(t.done)
        }
        val m = glide.step(t.done, if (t.guessed) 0.0 else n.tripAgo, t.speed, go).coerceAtMost(t.route.length)
        val done = l.trip.lineM(m)
        val p = l.trip.line.at(done)
        if (!onLine) {
            onLine = true
            asideLat = lat - p.lat
            asideLon = lon - p.lon
            // Da lontano non si scivola sui palazzi.
            if (!started || Geo.distance(lat, lon, p.lat, p.lon) > jumpM) {
                asideLat = 0.0
                asideLon = 0.0
                if (wasStill) arrive(l.trip.mapBearing(done), t.speed)
            }
        }
        val k = Glide.fade(go)
        asideLat *= k
        asideLon *= k
        val to = l.trip.mapBearing(done)
        if (!started) heading = to
        started = true
        targetFix = null
        lat = p.lat + asideLat
        lon = p.lon + asideLon
        turnTo(to, if (t.blind) 0.0 else t.speed, go)
        return m
    }

    private fun free(n: Now, go: Double): Double {
        val f = n.fix ?: return 0.0
        move(f, n.fixAgo, go, fresh = f !== targetFix)
        return 0.0
    }

    /** Insegue una posizione del GPS: tra una e l'altra va avanti da sola, ma solo per pochi secondi. */
    private fun move(f: Fix, ago: Double, go: Double, fresh: Boolean) {
        val h = f.heading?.takeIf { f.speed > 2 } ?: heading
        if (fresh) targetFix = f
        val (la, lo) = if (f.speed > 0) Geo.move(f.at.lat, f.at.lon, h, f.speed * ago.coerceIn(0.0, MOST_AHEAD_S)) else f.at.lat to f.at.lon
        if (!started || Geo.distance(lat, lon, la, lo) > jumpM) {
            started = true
            lat = la
            lon = lo
            heading = h
            speed = f.speed
            if (wasStill) arrive(h, f.speed)
            return
        }
        val k = 1 - exp(-go * 4)
        lat += (la - lat) * k
        lon += (lo - lon) * k
        turnTo(h, if (ago > GPS_LOST_S) 0.0 else f.speed, go)
    }

    /** In un posto nuovo si arriva già girati, veloci e ingranditi come si deve: la mappa di lì va preparata per quello, non per com'era prima. */
    private fun arrive(h: Double, v: Double) {
        heading = h
        speed = v
        zoom = 0.0
    }

    private fun turnTo(h: Double, v: Double, go: Double) {
        speed += (v - speed) * (1 - exp(-go * 4))
        heading += Geo.angleDiff(h, heading) * (1 - exp(-go * 2))
    }

    /** Rifà la linea come il telefono: quando cambia il percorso, quando si è andati avanti e quando arrivano strade nuove. */
    private fun prepare(now: Long, t: Trip, lights: List<Double>) {
        if (making) return
        val stale = live?.trip?.goodFor(t.route, t.done) != true
        if (!stale && now - liveChecked < 1000) return
        liveChecked = now
        val near = Geo.tilesAround(t.at, NEAR_M)
        val tiles = world.get(near)
        if (!stale && tiles.keys == liveTiles && lights === liveLights) return
        making = true
        liveTiles = tiles.keys
        liveLights = lights
        val done = t.done
        work {
            val made = guarded { LiveTrip(t.route, done, rings.of(tiles.values), tiles.values.flatMap { it.drawn }, lights) }
            back {
                making = false
                if (made == null) return@back
                // I metri mandati al display continuano da dove erano: se no la linea e "vale fino a" salterebbero.
                val before = live?.takeIf { it.trip.route === made.route }
                val here = if (glideOn === made.route) glide.m else done
                live = Live(made, (before?.at(here) ?: here) - made.lineM(here))
            }
        }
    }

    // ------------------------------------------------------------------ la mappa

    private fun draw(now: Long, n: Now) {
        val here = LL(lat, lon)
        val radius = RADIUS_DP * Geo.metersPerDp(zoom, lat)
        val view = RoadPicture.View(here, heading, zoom, radius, true, toZoom)
        val seen = Geo.tilesAround(view.middle, view.reachM)
        val end = n.trip?.route?.points?.last()
        world.want((seen + Geo.tilesAround(here, NEAR_M) + if (end == null) emptyList() else Geo.tilesAround(end, END_M)).distinct())
        if (drawing) return
        val tiles = world.get(seen)
        val l = live?.takeIf { it.trip.route === n.trip?.route }
        val before = drawn
        val moved = if (before == null) Double.MAX_VALUE else Geo.distance(before.middle, view.middle) / radius
        val changed = before == null || n.look != drawnLook || l !== drawnLive || tiles.keys != drawnTiles || abs(before.drawnAt - view.drawnAt) > ZOOM_STEP || moved > FAR
        // Un ritocco ogni tanto anche andando piano: la strada percorsa si colora e le frecce si spostano.
        if (tiles.isEmpty() || !changed && (now - drawnAt < REDO_MS || moved < NEAR)) return
        val done = l?.trip?.lineM(shownM) ?: 0.0
        val longest = link.display?.longestPiece ?: DisplayCutter.LONGEST
        val lights = world.lights(here, LIGHTS_M)
        val number = number(n.trip?.route)
        drawn = view
        drawnAt = now
        drawnLook = n.look
        drawnLive = l
        drawnTiles = tiles.keys
        // Per ultimo: con un errore qui sopra resterebbe acceso, e la mappa non si rifarebbe mai più.
        drawing = true
        work {
            val made = guarded {
                if (lookOf != n.look) {
                    look = DisplayFeed.Look(n.look.style, n.look.detail, n.look.options)
                    lookOf = n.look
                }
                val s = look!!
                grounds.keys.retainAll(tiles.keys)
                // Un riquadro senza il suo terreno per ora si disegna così: al prossimo giro si riprova.
                for (t in tiles.keys) if (t !in grounds) world.raw(t)?.let { grounds[t] = GroundTile.read(it, t.first, t.second) }
                val g = grounds.values
                val ground = DisplayMap.Companion.Ground(g.flatMap { it.water }, g.flatMap { it.rivers }, g.flatMap { it.greens }, g.flatMap { it.parks })
                val scene = feed.scene(s, view, DisplayFeed.Around(tiles.values, lights, ground), l?.let { DisplayFeed.Trip(it.trip, done, it.offsetM, number) }, longest)
                scene to s.message()
            }
            back {
                drawing = false
                if (made == null) {
                    // Con la memoria piena o un dato strano si riprova, senza insistere.
                    drawnAt = now + REDO_MS
                    return@back
                }
                val (scene, message) = made
                // Intanto è cambiato il percorso: il display non mostrerebbe questa linea. Si rifà subito.
                if (l != null && l.trip.route !== live?.trip?.route) {
                    drawn = null
                    return@back
                }
                link.style(message.first, message.second)
                link.scene(scene)
            }
        }
    }

    /** Un errore qui non deve chiudere l'app né fermare le indicazioni. */
    private fun <T> guarded(make: () -> T): T? = try {
        make()
    } catch (e: OutOfMemoryError) {
        trouble.put(e)
        RoadGaps.forget()
        null
    } catch (e: Throwable) {
        trouble.put(e)
        null
    }

    /** L'ultimo disegno non riuscito, per il registro. */
    val trouble = DisplayNewest<Throwable>()

    // ------------------------------------------------------------------ le scritte

    private fun names(now: Long) {
        if (now - streetAt < 1000) return
        streetAt = now
        val p = LL(lat, lon)
        street = Guidance.streetAlong(world.get(Geo.tilesAround(p, 50.0)).values.flatMap { it.names }, p, heading)
    }

    private fun interfaceFor(now: Long, n: Now, turn: Maneuver?, then: Maneuver?) {
        val t = n.trip
        if (t == null || n.arrived) offer.reset() else offer.tick(t.leftRoad, t.route.number, t.now?.turn, now)
        if (offer.side != side) {
            side = offer.side
            // Un tasto nuovo ha un gettone nuovo: un tocco su quello di prima non vale più.
            token++
            if (side != 0) undoSide = side
        }
        val (status, detail) = status(n) ?: ("" to "")
        // Uno alla volta: chi sta dicendo che una strada è chiusa non deve toccare un'altra cosa per sbaglio.
        val propose = n.faster?.takeIf { it !== answered && t != null && !n.arrived && status.isEmpty() && side == 0 && now >= undoUntil }
        if (propose !== faster) {
            faster = propose
            token++
        }
        val note = when {
            now < bannerUntil -> banner
            detail.isNotEmpty() -> detail
            t == null || n.wanted == null || failed != Why.NO_ANSWER -> ""
            n.online -> "Nessuna risposta: percorso di prima"
            else -> "Manca internet: percorso di prima"
        }
        val leftM = if (n.arrived) 0.0 else t?.leftM
        val leftS = if (n.arrived) 0.0 else if (t == null) null else n.leftS ?: t.leftS
        val l = live?.takeIf { it.trip.route === t?.route }
        val turnM = if (t == null || turn == null) 0.0 else (t.done + turn.distanceM).let { l?.at(it) ?: it }
        val state = DisplayHud.State(n.look.style, n.look.solidLabels, n.look.sideBars, speed = if (started && valid(n)) speed else null,
            remainingM = leftM, remainingS = leftS, progress = leftM?.let { if (it + n.drivenM <= 0) 0.0 else n.drivenM / (it + n.drivenM) }, arrival = leftS?.let(n.arrival) ?: "",
            maneuver = turn, into = turn?.let(Guidance::roadLabel) ?: "", then = then, street = street,
            lightsToTurn = if (turn == null || turn.turn in NO_LIGHTS || MapStyle.Option.LIGHTS !in n.look.options) 0 else turn.lights,
            turnM = turnM, route = number(t?.route), status = status, note = note,
            closedSide = side, closedToken = token, undoSide = if (now < undoUntil) undoSide else 0, undoToken = token,
            queues = if (t == null || n.arrived) Queues.OFF else n.queues, faster = propose, fasterToken = token)
        val groups = hud.groups(state)
        link.symbols(hud.symbols)
        groups.forEach(link::group)
    }

    /** Che cosa manca, al posto dell'indicazione: le stesse parole del telefono. */
    private fun status(n: Now): Pair<String, String>? {
        val t = n.trip
        val what = when {
            !n.traveling -> return if (!started) "Attesa del GPS…" to "" else if (!valid(n)) "GPS perso" to "" else null
            t == null -> "Calcolo il percorso…"
            t.blind -> return "GPS perso" to "Aspetto che torni il segnale"
            n.wanted == Ask.CLOSED && (t.offRoute || failed != Why.NO_ANSWER) -> "Cerco un'altra strada…"
            t.offRoute && !n.arrived -> "Ricalcolo…"
            else -> return null
        }
        return what to when {
            failed == Why.NO_ANSWER -> if (n.online) "Il servizio non risponde" else "Manca internet: riprovo da solo"
            n.wanted == Ask.CLOSED && closing.isNotEmpty() -> "Evito $closing"
            else -> ""
        }
    }

    private fun say(text: String, ms: Long) {
        banner = text
        bannerUntil = last + ms
    }

    // --- Quello che succede nel viaggio, come [NavigationListener]

    fun routeReady(why: Ask, closedAnyway: Boolean) {
        failed = null
        if (why == Ask.CLOSED && closedAnyway) say("Non c'è un'altra strada: si passa di lì", 6000)
    }

    fun routeFailed(why: Why, ask: Ask) {
        failed = why
        if (why != Why.NO_ANSWER) say(if (ask == Ask.START) "Non riesco a calcolare il percorso" else "Non trovo un altro percorso", 6000)
    }

    fun closedNoted(name: String) {
        failed = null
        offer.taken()
        closing = name
        undoUntil = last + UNDO_MS
        token++
    }

    fun closedCorrected(name: String) { closing = name }

    fun nothingClosed() = say("Qui non c'è una strada da evitare", 3000)

    fun fasterGone() = say(FasterBox.PASSED, 4000)

    fun gpsLost(inTunnel: Boolean) { if (inTunnel) say("Galleria: vado avanti a stima", 4000) }

    // --- I tasti del display

    /** Come [DisplayLink.Listener.touched]. */
    fun touched(action: Int, token: Long): Int {
        if (token != this.token) return DisplayLink.EXPIRED
        when {
            action == DisplayHud.CLOSE_ROAD && side != 0 -> {
                offer.taken()
                world.closeRoad()
            }
            action == DisplayHud.UNDO && last < undoUntil -> {
                undoUntil = NEVER
                failed = null
                say("Strada di nuovo aperta", 3000)
                world.undoClosed()
            }
            (action == DisplayHud.TAKE_FASTER || action == DisplayHud.REFUSE_FASTER) && faster != null -> {
                val f = faster!!
                answered = f
                faster = null
                if (action == DisplayHud.TAKE_FASTER) world.takeFaster(f) else world.refuseFaster(f)
            }
            else -> return DisplayLink.EXPIRED
        }
        this.token++
        return DisplayLink.DONE
    }

    /** Il numero del percorso per il display: mai 0, che vuol dire nessuno. */
    private fun number(r: Route?) = if (r == null) 0 else r.number % 0xFFFF + 1

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
        /** Il raggio della vista tonda, in dp. */
        const val RADIUS_DP = 192.0
        const val JUMP_M = 200.0
        const val BACK_JUMP_M = 30.0
        const val THEN_MAX_M = 150.0
        const val NEAR_M = 1700.0
        const val END_M = 100.0
        const val LIGHTS_M = 2500.0
        const val ROUTE_SHOWN_M = 4000.0
        const val UNDO_MS = 12_000L
        const val MOST_AHEAD_S = 3.0
        const val GPS_LOST_S = 5.0
        /** Quando rifare la mappa: cambio di ingrandimento, o strada fatta in parti del raggio. */
        const val ZOOM_STEP = 0.1
        const val FAR = 0.25
        const val NEAR = 0.03
        const val REDO_MS = 1500L
        val NO_LIGHTS = setOf(Turn.STRAIGHT, Turn.ARRIVE, Turn.ROUNDABOUT)
    }
}
