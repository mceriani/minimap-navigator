package it.minimapnav

import kotlin.math.max
import kotlin.math.min

/**
 * Il dialogo con il display (firmware/PROTOCOLLO.md): tiene lo stato che il display deve avere, lo divide in pacchetti e rimanda quello che si perde.
 * Non sa niente di Bluetooth e non guarda l'orologio: chi lo usa gli passa i pacchetti arrivati e gli chiede il prossimo da mandare, sempre dallo stesso
 * thread. I tempi sono in millisecondi, di un orologio che va solo avanti.
 */
class DisplayLink(private val app: String, private val listener: Listener) {
    interface Listener {
        /** Un tasto toccato, chiamato una volta sola anche se il display lo ripete. Risponde [DONE], [REFUSED] o [EXPIRED]. */
        fun touched(action: Int, token: Long): Int
        /** Il display ha risposto al saluto: da qui si sa che cosa sa fare. */
        fun greeted(display: FromDisplay.Hello) {}
        fun updated(u: FromDisplay.Update) {}
        /** Il display dice come sta, ogni due secondi. */
        fun told(s: FromDisplay.Status) {}
    }

    /** Il firmware da mandare. */
    class Firmware(val part: Int, val version: String, val bytes: ByteArray, val sha256: ByteArray)

    /** Il pacchetto più lungo che si può mandare: l'MTU meno 3. */
    var packetSize = 20
    var display: FromDisplay.Hello? = null
        private set
    var status: FromDisplay.Status? = null
        private set
    /** Il display parla una versione che non si capisce: si può solo aggiornare. */
    val incompatible get() = display.let { it != null && it.major != DisplayMessages.MAJOR }
    /** Il numero della scena sullo schermo, se è l'ultima mandata. */
    val upToDate get() = scene != null && shown && waiting == null
    /** Quanto porta il collegamento, in byte al secondo, misurato mentre si manda la mappa. */
    var rate = FIRST_RATE
        private set

    // --- Quello che il display deve avere
    /** Gli stili delle scene in corso e in attesa, e il più recente. Quello del display è quello della scena in corso, se no non potrebbe finirla. */
    private val styles = LinkedHashMap<Long, ByteArray>()
    private var style = 0L
    private val symbols = LinkedHashMap<Int, ByteArray>()
    private val groups = java.util.TreeMap<Int, ByteArray>()
    /** I simboli nominati da ogni gruppo. */
    private val named = HashMap<Int, List<Int>>()
    private var pose: DisplayPose? = null
    private var poseWaiting = false

    // --- La scena: quella in corso, e l'ultima arrivata nel frattempo
    private var scene: DisplayScene? = null
    private var number = 0
    private var shown = false
    /** Alla scena in corso è stato tolto qualcosa perché il collegamento è lento: qui c'è quella intera. */
    private var whole: DisplayScene? = null
    private var waiting: DisplayScene? = null
    private var sceneAt = 0L
    /** Il display ha detto quali pezzi gli mancano. */
    private var answered = false
    /** Se il display ha finito la memoria: una scena non può pesare più di così. */
    private var mostBytes = Int.MAX_VALUE
    /** I pezzi che il display ha di sicuro: servono solo per stimare quanto ci vuole. */
    private val known = LinkedHashSet<Long>()

    // --- Il collegamento
    private var connected = false
    private var session = 0L
    private var helloAt = NEVER
    private var now = 0L
    private val quick = ArrayDeque<ByteArray>()
    private val queue = LinkedHashSet<Key>()
    /** Gli ultimi messaggi mandati sul canale 1, con l'ora: se il display ne ha perso uno è tra questi. */
    private val recent = ArrayDeque<Pair<Key, Long>>()
    /** Quello che sta partendo adesso sul canale 1. */
    private var going: Key? = null
    private val pieces = LinkedHashSet<Long>()
    private val out = Array(CHANNELS) { Out() }
    private val incoming = java.io.ByteArrayOutputStream()
    private var incomingCounter = -1
    private var incomingOpen = false
    /** Impronta dell'ultimo messaggio di ogni gruppo, per quelli non vuoti già mandati per intero. */
    private val sentGroups = java.util.TreeMap<Int, Int>()
    private val sentSymbols = HashSet<Int>()
    private var sentScene = 0
    private var sent = 0L
    private var acked = 0L
    private var ackedAt = 0L
    /** Da quando si misura la portata, e a che punto era il conto. Solo mentre c'è sempre qualcosa in viaggio. */
    private var rateAt = NEVER
    private var rateFrom = 0L
    /** Il tempo più breve tra un pacchetto e il conto che lo comprende: c'è anche con le code vuote. */
    private var roundMs = FIRST_ROUND_MS
    private var roundFrom = 0L
    private var roundAt = NEVER
    /** Quando si è rimandato tutto l'ultima volta, e quando va rifatto. */
    private var resentAt = NEVER
    private var resendAt = NEVER
    private var lostAt = NEVER
    private var boot = -1L
    private val touches = LinkedHashMap<Pair<Long, Int>, Int>()

    private var firmware: Firmware? = null
    private var firmwareAt = 0
    private var firmwareStep = Step.NONE
    private var firmwareHeard = 0L

    private enum class Step { NONE, BEGIN, WAIT, BLOCKS, END, VERIFY, CANCEL }
    private sealed class Key {
        object Style : Key()
        object Scene : Key()
        data class Symbol(val number: Int) : Key()
        data class Group(val number: Int) : Key()
    }

    /** Il messaggio che si sta mandando su un canale. */
    private class Out {
        var message: ByteArray? = null
        var at = 0
        var counter = 0
        var done: () -> Unit = {}
    }

    // ------------------------------------------------------------------ stato da mostrare

    /** Lo stile delle prossime scene, da dare prima di loro. Parte insieme alla prima che lo usa. */
    fun style(hash: Long, message: ByteArray) {
        if (hash in styles) return
        styles.keys.retainAll(setOf(style, scene?.style, whole?.style, waiting?.style))
        styles[hash] = message
        if (scene == null) startScene()
    }

    /**
     * Tutti i simboli che possono servire, da dare prima dei gruppi che li nominano. Un numero vuol dire sempre lo stesso disegno. Partono subito quelli della
     * mappa, che hanno un numero basso; gli altri quando un gruppo li nomina.
     */
    fun symbols(all: Map<Int, DisplaySymbol>) {
        for ((n, s) in all) if (n !in symbols) {
            symbols[n] = DisplayMessages.symbol(n, s)
            if (n < MAP_SYMBOLS) queue.add(Key.Symbol(n))
        }
        if (symbols.size > all.size) symbols.keys.retainAll(all.keys)
    }

    fun group(g: DisplayGroup) {
        val m = DisplayMessages.group(g)
        val before = groups[g.number]
        if (before?.contentEquals(m) == true || before == null && g.elements.isEmpty()) return
        groups[g.number] = m
        val icons = g.elements.mapNotNull { (it as? DisplayElement.Icon)?.symbol }
        named[g.number] = icons
        val missing = icons.filter { it !in sentSymbols && it >= MAP_SYMBOLS }
        if (missing.isNotEmpty()) {
            // Il disegno deve arrivare prima di chi lo nomina.
            queue.remove(Key.Group(g.number))
            missing.forEach { queue.add(Key.Symbol(it)) }
        }
        queue.add(Key.Group(g.number))
    }

    fun pose(p: DisplayPose) {
        pose = p
        poseWaiting = true
    }

    /** La mappa da mostrare. Se quella prima non è ancora arrivata aspetta: se no, con un collegamento lento, non ne arriverebbe mai una. */
    fun scene(s: DisplayScene) {
        waiting = s
        val now = scene
        if (now == null || shown || now.route != s.route) startScene()
    }

    /** [quarters]: quarti di giro in senso orario. Quelli dispari un display di prima li rifiuterebbe come un messaggio rovinato: non glieli si manda. */
    fun turn(quarters: Int) {
        if (connected && status?.turn != null && (quarters % 2 == 0 || display?.quarters == true)) quick.add(DisplayMessages.turn(quarters))
    }

    fun update(f: Firmware) {
        firmware = f
        firmwareAt = 0
        firmwareStep = Step.BEGIN
        firmwareHeard = now
    }

    fun cancelUpdate() {
        if (firmware != null) firmwareStep = Step.CANCEL
        firmware = null
    }

    // ------------------------------------------------------------------ collegamento

    /** Il display è collegato e può ricevere. [session] è a caso e nuova ogni volta. */
    fun connected(session: Long, now: Long) {
        disconnected()
        this.now = now
        this.session = session
        connected = true
        helloAt = NEVER
        out.forEach { it.message = null; it.counter = 0 }
        incomingCounter = -1
        incomingOpen = false
        quick.clear()
        queue.clear()
        recent.clear()
        going = null
        pieces.clear()
        sentGroups.clear()
        sentSymbols.clear()
        sentScene = 0
        sent = 0
        acked = 0
        ackedAt = now
        rate = FIRST_RATE
        lostAt = NEVER
        rateAt = NEVER
        roundMs = FIRST_ROUND_MS
        roundAt = NEVER
        resentAt = NEVER
        resendAt = NEVER
        // Un gruppo vuoto non serve più: il display nuovo non ne ha nessuno.
        groups.values.removeAll { it[EMPTY_AT].toInt() == 0 }
    }

    fun disconnected() {
        connected = false
        display = null
        status = null
        // Quello che è rimasto a metà si ricomincia dalla scena più recente.
        waiting = waiting ?: whole ?: scene
        scene = null
        whole = null
        shown = false
        if (firmware != null) firmwareStep = Step.BEGIN
    }

    /** Il prossimo pacchetto da mandare, o null se per ora non c'è niente. */
    fun next(now: Long): ByteArray? {
        this.now = now
        if (!connected) return null
        if (display == null) {
            if (out[0].message == null && now - helloAt >= AGAIN_MS) {
                helloAt = now
                quick.clear()
                quick.add(DisplayMessages.hello(session, DELAY_MS, app))
            }
            if (out[0].message == null) quick.removeFirstOrNull()?.let { start(0, it) }
            return packet(0)
        }
        check()
        for (c in out.indices) {
            if (out[c].message == null) fill(c)
            if (out[c].message != null && (c < 2 || roomFor(c))) return packet(c)
        }
        return null
    }

    fun received(p: ByteArray, now: Long) {
        this.now = now
        if (!connected || p.isEmpty()) return
        val head = p[0].toInt() and 0xFF
        // Il display parla solo sul canale 0.
        if (head shr 6 != 0) return
        val first = head and 0x20 != 0
        if (incomingCounter >= 0 && head and 15 != (incomingCounter + 1 and 15)) incomingOpen = false
        incomingCounter = head and 15
        if (first) {
            incoming.reset()
            incomingOpen = true
        }
        if (!incomingOpen) return
        incoming.write(p, 1, p.size - 1)
        if (incoming.size() > LONGEST_QUICK) incomingOpen = false
        if (!incomingOpen || head and 0x10 == 0) return
        incomingOpen = false
        val m = incoming.toByteArray()
        if (m.size < 3) return
        val body = m.copyOf(m.size - 2)
        if (DisplayBytes.crc16(body) != (m[m.size - 2].toInt() and 0xFF or (m[m.size - 1].toInt() and 0xFF shl 8))) return
        FromDisplay.read(body)?.let(::hear)
    }

    private fun hear(m: FromDisplay) {
        if (m is FromDisplay.Hello) {
            val fresh = display == null
            display = m
            if (!fresh) return
            ackedAt = now
            // Riacceso: non ha più i pezzi di prima.
            if (m.boot != boot) known.clear()
            boot = m.boot
            if (!incompatible) resendAll()
            listener.greeted(m)
            return
        }
        // Prima della risposta al saluto può arrivare solo qualcosa del collegamento di prima.
        if (display == null) return
        when (m) {
            is FromDisplay.Missing -> missing(m)
            is FromDisplay.Received -> passed(m.position)
            is FromDisplay.Touch -> {
                val key = display!!.boot to m.number
                val outcome = touches.getOrPut(key) { listener.touched(m.action, m.token) }
                while (touches.size > 16) touches.remove(touches.keys.first())
                quick.add(DisplayMessages.touchResult(m.number, outcome))
            }
            is FromDisplay.Shown -> if (m.scene == number) shown()
            is FromDisplay.Lost -> lost(m)
            is FromDisplay.Status -> {
                status = m
                listener.told(m)
                if (m.scene == number) shown()
            }
            is FromDisplay.Update -> update(m)
            is FromDisplay.Hello -> {}
        }
    }

    /** Quello che non è arrivato entro il suo tempo. */
    private fun check() {
        if (inFlight() > 0 && now - ackedAt >= AGAIN_MS) {
            // Persi: si riparte da un messaggio intero, che rimette a posto il conto.
            acked = sent
            ackedAt = now
            rateAt = NEVER
            for (c in 2 until CHANNELS) out[c].at = 0
        }
        if (resendAt != NEVER && now >= resendAt) resendAll()
        if (scene != null && !answered && sentScene == number && out[1].message == null && Key.Scene !in queue && now - sceneAt >= AGAIN_MS) queue.add(Key.Scene)
        if (firmware != null && firmwareStep != Step.BEGIN && now - firmwareHeard >= FIRMWARE_MS && inFlight() == 0L) {
            // Nessuna notizia: si richiede da dove riprendere, senza ricominciare.
            firmwareStep = Step.BEGIN
            firmwareHeard = now
        }
        val s = scene
        if (waiting != null && s != null && !shown && pose?.let { s.leaving(it.at) } == true) startScene()
        // La scena senza le parti tolte per il collegamento lento è a posto, e non ne arriva un'altra: adesso c'è tempo per quella intera.
        if (shown && waiting == null && whole != null && pieces.isEmpty() && out[2].message == null && inFlight() == 0L) whole?.let { begin(it, null) }
    }

    /** Il display ha perso qualcosa: gli si rimanda com'è adesso, mai il messaggio vecchio. */
    private fun lost(m: FromDisplay.Lost) {
        when {
            m.reason == FromDisplay.WRONG_GROUPS -> groups.keys.forEach { queue.add(Key.Group(it)) }
            m.reason == FromDisplay.WRONG_SCENE -> if (scene != null) queue.add(Key.Scene)
            m.reason == FromDisplay.NO_MEMORY -> scene?.let { s ->
                mostBytes = min(mostBytes, s.pieces.sumOf { it.content.size }) / 2
                begin(s, whole ?: s)
            }
            m.reason == FromDisplay.UNKNOWN -> {
                // Al massimo una volta al secondo: se si ripete non è un pacchetto perso, e rimandare tutto di continuo riempirebbe il collegamento.
                if (now - resentAt >= AGAIN_MS) resendAll() else resendAt = resentAt + AGAIN_MS
            }
            // Rimandare gli ultimi serve solo a fare prima: quello che manca il display lo scopre comunque da solo. Per questo basta una volta al secondo, se no con
            // tanti pacchetti persi non resterebbe posto per la mappa.
            m.channel == 1 -> if (now - lostAt >= AGAIN_MS) {
                lostAt = now
                val from = recent.indexOfFirst { now - it.second < LOST_MS + roundMs }.let { if (it < 0) recent.size else it }.coerceAtMost(max(0, recent.size - LAST_ONES))
                for (i in from until recent.size) queue.add(recent[i].first)
                going?.let(queue::add)
            }
            // Un pezzo si riconosce solo dal suo nome: si richiede l'elenco di quelli che mancano, appena partiti gli altri.
            m.channel == 2 -> if (scene != null) answered = false
            m.channel == 3 -> if (firmware != null) firmwareStep = Step.BEGIN
        }
    }

    private fun resendAll() {
        resentAt = now
        resendAt = NEVER
        // Quello che è già in coda resta al suo posto: ricominciare ogni volta da capo, con tanti pacchetti persi, non farebbe mai arrivare gli ultimi.
        if (style in styles) queue.add(Key.Style)
        symbols.keys.forEach { if (it < MAP_SYMBOLS) queue.add(Key.Symbol(it)) }
        groups.keys.forEach { g -> named[g]?.forEach { queue.add(Key.Symbol(it)) } }
        groups.keys.forEach { queue.add(Key.Group(it)) }
        if (scene == null) startScene() else queue.add(Key.Scene)
    }

    // ------------------------------------------------------------------ scena

    private fun startScene() {
        if (!connected || display == null || incompatible) return
        val s = waiting ?: return
        waiting = null
        val fit = fit(s)
        begin(fit, s.takeIf { fit !== it })
    }

    private fun begin(s: DisplayScene, whole: DisplayScene?) {
        if (s.style !in styles) {
            waiting = s
            return
        }
        if (style != s.style) {
            style = s.style
            queue.remove(Key.Scene)
            queue.add(Key.Style)
        }
        this.whole = whole
        scene = s
        number = if (number == 0xFFFF) 1 else number + 1
        shown = false
        answered = false
        sceneAt = now
        // I pezzi che la scena nuova non usa non partono più. Quello a metà si finisce.
        val used = s.pieces.mapTo(HashSet()) { it.hash }
        pieces.retainAll(used)
        queue.add(Key.Scene)
    }

    /** La scena, senza quello che con questo collegamento non arriverebbe in tempo. */
    private fun fit(s: DisplayScene): DisplayScene {
        fun cost(p: DisplayScene.Piece) = if (p.hash in known) 0 else p.packedSize
        // Un display con poca memoria deve tenerli tutti, anche quelli che ha già.
        var bytes = s.pieces.sumOf { it.content.size.toLong() }
        var toSend = s.pieces.sumOf { cost(it) }
        fun fits() = bytes <= mostBytes && toSend <= rate * MOST_S
        if (!fits()) {
            // Si rinuncia prima a quello che serve meno e, a parità, a quello più lontano: attorno all'auto la mappa resta la stessa.
            val dropped = HashSet<Long>()
            for (layer in GIVE_UP) for (p in s.pieces.filter { it.layer == layer }.sortedByDescending { it.awayM }) {
                if (fits()) break
                if (cost(p) == 0 && bytes <= mostBytes) continue
                dropped.add(p.hash)
                bytes -= p.content.size
                toSend -= cost(p)
            }
            if (dropped.isNotEmpty()) return fitNeeded(s.with(s.pieces.filter { it.hash !in dropped }, s.radiusM))
        }
        return fitNeeded(s)
    }

    /** Le strade servono presto: se neanche quelle arrivano in tempo il cerchio è più piccolo. */
    private fun fitNeeded(s: DisplayScene): DisplayScene {
        fun fits(l: List<DisplayScene.Piece>) = l.sumOf { it.content.size.toLong() } <= mostBytes && l.sumOf { if (it.hash in known || !it.needed) 0 else it.packedSize } <= rate * NEEDED_S
        if (fits(s.pieces)) return s
        var left = s.pieces
        for (part in listOf(0.75, 0.5, 0.35)) {
            left = left.filter { it.awayM <= s.radiusM * part || it.layer == DisplayMap.Layer.ROUTE }
            if (fits(left)) return s.with(left, s.radiusM * part)
        }
        return s.with(left, s.radiusM * 0.35)
    }

    private fun missing(m: FromDisplay.Missing) {
        val s = scene ?: return
        if (m.scene != number || m.pieces.size != s.pieces.size) return
        answered = true
        pieces.clear()
        for ((p, no) in s.pieces.zip(m.pieces)) if (no) {
            known.remove(p.hash)
            if (p.hash != sending) pieces.add(p.hash)
        } else known.add(p.hash)
        while (known.size > 4000) known.remove(known.first())
    }

    private fun shown() {
        if (shown) return
        shown = true
        if (waiting != null) startScene()
    }

    /** Il pezzo che sta partendo adesso. */
    private var sending = 0L

    // ------------------------------------------------------------------ invio

    private fun fill(c: Int) {
        if (incompatible && c in 1..2) return
        when (c) {
            0 -> {
                val m = quick.removeFirstOrNull()
                val p = pose
                if (m != null) start(0, m) else if (poseWaiting && p != null && !incompatible) {
                    poseWaiting = false
                    start(0, DisplayMessages.pose(p, sentScene, fingerprint()))
                }
            }
            1 -> while (out[1].message == null) {
                val k = queue.firstOrNull() ?: return
                queue.remove(k)
                when (k) {
                    Key.Style -> styles[style]?.let { start(1, it) }
                    is Key.Symbol -> symbols[k.number]?.let { m -> start(1, m) { sentSymbols.add(k.number) } }
                    is Key.Group -> groups[k.number]?.let { m ->
                        start(1, m) { if (m[EMPTY_AT].toInt() == 0) sentGroups.remove(k.number) else sentGroups[k.number] = DisplayBytes.crc16(m) }
                    }
                    Key.Scene -> scene?.let { s ->
                        val n = number
                        start(1, s.message(n)) { if (n == number) { sentScene = n; sceneAt = now } }
                    }
                }
                if (out[1].message != null) going = k
            }
            2 -> {
                val s = scene ?: return
                while (out[2].message == null) {
                    val hash = pieces.firstOrNull() ?: break
                    pieces.remove(hash)
                    sending = hash
                    s.piece(hash)?.let { p -> start(2, p.message) { sending = 0; known.add(hash) } }
                }
                // Finiti i pezzi dopo averne perso uno: si chiede subito che cosa manca.
                if (out[2].message == null && !answered && sentScene == number && Key.Scene !in queue && out[1].message == null && now - sceneAt >= LOST_MS) queue.add(Key.Scene)
            }
            3 -> firmwareNext()
        }
    }

    private fun start(c: Int, m: ByteArray, done: () -> Unit = {}) {
        val crc = DisplayBytes.crc16(m)
        out[c].message = m.copyOf(m.size + 2).also { it[m.size] = crc.toByte(); it[m.size + 1] = (crc shr 8).toByte() }
        out[c].at = 0
        out[c].done = done
    }

    private fun packet(c: Int): ByteArray? {
        val o = out[c]
        val m = o.message ?: return null
        val first = o.at == 0
        val counted = c >= 2
        val head = if (first && counted) 5 else 1
        val n = min(packetSize - head, m.size - o.at)
        val last = o.at + n == m.size
        val p = ByteArray(head + n)
        p[0] = (c shl 6 or (if (first) 0x20 else 0) or (if (last) 0x10 else 0) or o.counter).toByte()
        if (head == 5) for (i in 0..3) p[1 + i] = (sent shr (8 * i)).toByte()
        m.copyInto(p, head, o.at, o.at + n)
        o.counter = o.counter + 1 and 15
        o.at += n
        if (counted) {
            if (inFlight() == 0L) {
                ackedAt = now
                roundFrom = sent
                roundAt = now
            }
            sent = sent + p.size and 0xFFFFFFFFL
        }
        if (last) {
            o.message = null
            if (c == 1) going?.let {
                recent.addLast(it to now)
                if (recent.size > 100) recent.removeFirst()
                going = null
            }
            o.done()
        }
        return p
    }

    private fun fingerprint(): Int {
        val b = DisplayBytes(3 * sentGroups.size + 1)
        for ((g, crc) in sentGroups) b.u8(g).u16(crc)
        return DisplayBytes.crc16(b.done())
    }

    // ------------------------------------------------------------------ quanto ce n'è in viaggio

    private fun inFlight() = sent - acked and 0xFFFFFFFFL

    private fun roomFor(c: Int): Boolean {
        val o = out[c]
        val size = min(packetSize, (if (o.at == 0) 5 else 1) + (o.message?.size ?: 0) - o.at)
        val most = min(display?.window ?: 0, max(packetSize, (rate * (QUEUE_S + roundMs / 1000)).toInt()))
        return inFlight() == 0L || inFlight() + size <= most
    }

    private fun passed(position: Long) {
        val n = position - acked and 0xFFFFFFFFL
        // Indietro, o più avanti di quello che è partito: è un conto di prima.
        if (n == 0L || n > inFlight()) return
        // Il primo conto dopo un silenzio comprende l'attesa: si misura da lì in poi, e su un tempo abbastanza lungo da non contare i pacchetti che arrivano a gruppi.
        if (rateAt == NEVER) {
            rateAt = now
            rateFrom = position
        } else if (now - rateAt >= RATE_MS) {
            val measured = (position - rateFrom and 0xFFFFFFFFL) * 1000.0 / (now - rateAt)
            // Se la mappa era finita il collegamento poteva portare di più.
            if (out[2].message != null || out[3].message != null || pieces.isNotEmpty() || measured > rate) {
                rate = (rate + (measured - rate) * min(1.0, (now - rateAt) / 500.0)).coerceIn(LEAST_RATE, MOST_RATE)
            }
            rateAt = now
            rateFrom = position
        }
        if (roundAt != NEVER && (position - roundFrom and 0xFFFFFFFFL) in 1..0x7FFFFFFFL) {
            // Scende subito e risale piano: un ritardo può essere un pacchetto perso.
            val round = (now - roundAt).toDouble()
            roundMs = if (round < roundMs) round else min(MOST_ROUND_MS, roundMs + (round - roundMs) * 0.05)
            roundAt = NEVER
        }
        acked = position
        ackedAt = now
        if (inFlight() == 0L) rateAt = NEVER
    }

    // ------------------------------------------------------------------ firmware

    private fun firmwareNext() {
        val f = firmware
        when (firmwareStep) {
            Step.CANCEL -> { firmwareStep = Step.NONE; start(3, DisplayMessages.updateCancel()) }
            Step.BEGIN -> if (f != null) { firmwareStep = Step.WAIT; firmwareHeard = now; start(3, DisplayMessages.updateBegin(f.part, f.bytes.size, f.sha256, f.version)) }
            Step.BLOCKS -> if (f != null) {
                val n = min(BLOCK, f.bytes.size - firmwareAt)
                if (n > 0) start(3, DisplayMessages.updateBlock(firmwareAt, f.bytes, n))
                firmwareAt += n
                if (firmwareAt == f.bytes.size) firmwareStep = Step.END
            }
            Step.END -> { firmwareStep = Step.VERIFY; firmwareHeard = now; start(3, DisplayMessages.updateEnd()) }
            else -> {}
        }
    }

    private fun update(m: FromDisplay.Update) {
        val f = firmware ?: return
        if (m.part != f.part) return
        firmwareHeard = now
        when (m.state) {
            FromDisplay.UPDATE_READY -> if (firmwareStep == Step.WAIT) {
                firmwareAt = m.written.coerceIn(0, f.bytes.size.toLong()).toInt()
                firmwareStep = if (firmwareAt == f.bytes.size) Step.END else Step.BLOCKS
            }
            // Dopo la fine il display dice che gli manca un pezzo.
            FromDisplay.UPDATE_GOING -> if (firmwareStep == Step.VERIFY && m.written < f.bytes.size && inFlight() == 0L) firmwareStep = Step.BEGIN
            FromDisplay.UPDATE_DONE, FromDisplay.UPDATE_FAILED -> {
                firmware = null
                firmwareStep = Step.NONE
            }
        }
        listener.updated(m)
    }

    companion object {
        const val DONE = 0
        const val REFUSED = 1
        const val EXPIRED = 2
        /** Con quanto ritardo il display mostra le posizioni, per passare da una all'altra senza scatti. */
        const val DELAY_MS = 150

        private const val CHANNELS = 4
        private const val LONGEST_QUICK = 256
        /** Dove sta il numero di elementi in un messaggio GRUPPO. */
        private const val EMPTY_AT = 11
        private const val NEVER = Long.MIN_VALUE / 2
        private const val AGAIN_MS = 1000L
        private const val LOST_MS = 200L
        private const val FIRMWARE_MS = 5000L
        private const val BLOCK = 4096
        private const val FIRST_RATE = 20_000.0
        private const val LEAST_RATE = 500.0
        private const val MOST_RATE = 200_000.0
        /** Quanti messaggi si rimandano almeno, quando il display ne ha perso uno. */
        private const val LAST_ONES = 2
        /** I simboli della mappa e dell'auto hanno un numero più basso di questo e il display non li butta mai. */
        private const val MAP_SYMBOLS = 32
        private const val RATE_MS = 200L
        private const val FIRST_ROUND_MS = 100.0
        private const val MOST_ROUND_MS = 300.0
        /** Quanta mappa si tiene in coda oltre a quella già per strada: è quanto può aspettare una posizione. */
        private const val QUEUE_S = 0.15
        /** Una scena che ci mette di più si alleggerisce: intanto sul display resta quella di prima, che va bene ancora per qualche secondo. */
        private const val MOST_S = 2.5
        private const val NEEDED_S = 1.5
        private val GIVE_UP = listOf(DisplayMap.Layer.SHADOWS, DisplayMap.Layer.BUILDINGS, DisplayMap.Layer.GREEN, DisplayMap.Layer.LANES)
    }
}
