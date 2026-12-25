package it.minimapnav

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * L'app e il display che si parlano attraverso un Bluetooth finto, che perde pacchetti, cade e riparte. Il display è il firmware vero, compilato per il
 * computer con "make -C firmware/prove schermo": se non c'è, queste prove si saltano. Alla fine il display deve sempre trovarsi nello stato giusto.
 */
class DisplayLinkTest {
    /** Lo schermo simulato, un comando alla volta. */
    private class Screen(path: String) {
        private val process = ProcessBuilder(path).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        private val to = process.outputStream.bufferedWriter()
        private val from = process.inputStream.bufferedReader()
        fun ask(command: String): List<String> {
            to.write(command + "\n")
            to.flush()
            return generateSequence { checkNotNull(from.readLine()) { "lo schermo si è chiuso dopo: ${command.take(100)}" } }.takeWhile { it != "." }.toList()
        }
        fun state() = ask("S").last { it.startsWith("s ") }.substring(2).split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
        fun close() = process.destroy()
    }

    /**
     * Come è fatto il collegamento: a ogni intervallo passa un po' di roba in tutte e due le direzioni. [loss]: quanti se ne perdono ogni 244 byte. Il Bluetooth
     * vero ripete da solo quello che si perde per strada; qui si perde lo stesso, come quando una coda si riempie.
     */
    private data class Air(val packet: Int = 244, val intervalMs: Int = 30, val bytesPerSecond: Int = 20_000, val queue: Int = 8, val loss: Double = 0.0)

    /** [drop] decide se un messaggio, riconosciuto dal tipo, si perde per intero. */
    private inner class Run(var air: Air, seed: Int, var drop: (type: Int, fromApp: Boolean) -> Boolean = { _, _ -> false }) {
        val random = Random(seed)
        val screen = Screen(program!!).also { screens.add(it) }
        var now = 1000L
        val touched = ArrayList<Pair<Int, Long>>()
        val updates = ArrayList<FromDisplay.Update>()
        var link = newLink()
        var connected = false
        private val down = ArrayDeque<ByteArray>()
        private val up = ArrayDeque<ByteArray>()
        private var credit = 0.0
        private val dropping = HashMap<Pair<Int, Boolean>, Boolean>()
        var sentBytes = 0L

        fun newLink() = DisplayLink("prova", object : DisplayLink.Listener {
            override fun touched(action: Int, token: Long): Int {
                touched.add(action to token)
                return DisplayLink.DONE
            }
            override fun updated(u: FromDisplay.Update) { updates.add(u) }
        }).also { it.packetSize = air.packet }

        fun connect() {
            down.clear()
            up.clear()
            hear(screen.ask("C $now ${air.packet}"))
            link.packetSize = air.packet
            link.connected(random.nextLong(1, 0xFFFFFFFFL), now)
            connected = true
        }

        fun disconnect() {
            down.clear()
            up.clear()
            link.disconnected()
            screen.ask("D $now")
            connected = false
        }

        private fun hear(lines: List<String>) = lines.forEach { if (it.startsWith("p ")) up.add(bytes(it.substring(2))) }

        fun finger(down: Boolean, x: Int, y: Int) = hear(screen.ask("T $now ${if (down) 1 else 0} $x $y"))

        private fun lost(p: ByteArray, fromApp: Boolean): Boolean {
            val channel = p[0].toInt() shr 6 and 3
            if (p[0].toInt() and 0x20 != 0) dropping[channel to fromApp] = drop(p[if (fromApp && channel >= 2) 5 else 1].toInt() and 0xFF, fromApp)
            return dropping[channel to fromApp] == true || random.nextDouble() < air.loss * p.size / 244
        }

        /** Avanti di [ms] millisecondi, 10 alla volta. */
        fun run(ms: Int, step: (Long) -> Unit = {}) {
            repeat(ms / 10) {
                now += 10
                step(now)
                if (connected) {
                    while (down.size < air.queue) down.add(link.next(now) ?: break)
                    if (now / 10 % (air.intervalMs / 10) == 0L) {
                        val most = air.bytesPerSecond * air.intervalMs / 1000.0
                        credit = minOf(credit + most, most)
                        while (up.isNotEmpty() && credit > 0) up.removeFirst().let { p ->
                            credit -= p.size + 7
                            if (!lost(p, false)) link.received(p, now)
                        }
                        while (down.isNotEmpty() && credit > 0) down.removeFirst().let { p ->
                            credit -= p.size + 7
                            sentBytes += p.size
                            if (!lost(p, true)) hear(screen.ask("P $now ${hex(p)}"))
                        }
                    }
                }
                if (now % 40 == 0L) hear(screen.ask("F $now"))
            }
        }
    }

    /** Un viaggio inventato: strade, frecce e numeri a caso, ma con le misure di quelli veri. */
    private class Trip(private val random: Random) {
        private val white = -1
        private val table = List(7) { 4.0 + it * 3 }
        private val styles: List<Pair<Long, ByteArray>> = List(3) { i ->
            DisplayMessages.style(0xFF202020.toInt() + i, List(30) { c -> DisplayStyle.Pass(c % 12, DisplayStyle.Kind.LINE, 0xFF808080.toInt() + c, 1.0, table) }, 360.0 to 500.0, 1)
        }
        var style: Pair<Long, ByteArray> = styles[0]
        val groups = java.util.TreeMap<Int, DisplayGroup>()
        val symbols = LinkedHashMap<Int, DisplaySymbol>()
        var at = LL(45.0, 9.0)
        var done = 0.0
        var route = 1
        var scene: DisplayScene? = null
        private var arrow = 32
        /** La mappa è cambiata e l'app non l'ha ancora mandata. */
        private var tell = false
        private val known = HashMap<Long, DisplayScene.Piece>()

        init {
            for (n in 1..7) symbols[n] = drawing(n)
            repeat(6) { change(it + 1) }
            map()
        }

        private fun drawing(n: Int) = DisplaySymbol(24.0, List(4) { k -> DisplaySymbol.Line(List(6) { i -> (i * n * 7 + k) % 10 / 20.0 to (i * 3 + n) % 10 / 20.0 }, 0.05, white, tinted = true) })

        /** Una freccia mai vista, dentro un gruppo che la nomina. */
        fun change(number: Int = random.nextInt(1, 7)) {
            if (number == 6) {
                // I tasti: "strada chiusa" c'è o non c'è.
                groups[6] = DisplayGroup(6, if (random.nextInt(3) == 0) emptyList() else listOf(DisplayElement.Touch(100.0, 300.0, 200.0, 120.0, 1, random.nextLong(1, 1000))), guidance = true)
                return
            }
            val n = arrow++
            symbols[n] = drawing(n)
            while (symbols.size > 40) symbols.remove(symbols.keys.first { it >= 32 })
            groups[number] = DisplayGroup(number, listOf(DisplayElement.Box(250.0, 20.0 + number * 90, 200.0, 60.0, 15.0, 0x94090B0F.toInt()),
                DisplayElement.Icon(n, 280.0, 50.0 + number * 90, 40.0, white), DisplayElement.Text(320.0, 60.0 + number * 90, "${random.nextInt(1000)} m", 30.0, DisplayFont.Face.BOLD, white, 0)), guidance = true)
        }

        fun restyle() {
            style = styles[random.nextInt(3)]
            map()
        }

        fun reroute() {
            route++
            map()
        }

        /** La mappa attorno all'auto, in quadretti che da una volta all'altra restano gli stessi. */
        fun map() {
            val o = DisplayPoint.of(at)
            val pieces = ArrayList<DisplayScene.Piece>()
            for (i in -3..3) for (j in -3..3) {
                val cx = (o.x shr 15) + i
                val cy = (o.y shr 15) + j
                pieces.add(known.getOrPut(cx * 1_000_003 + cy) {
                    val r = Random(cx * 31 + cy)
                    val origin = DisplayPoint(cx shl 15, cy shl 15)
                    val content = DisplayMessages.pieceContent(origin, List(6) { DisplayShape.Line(it, List(r.nextInt(2, 12)) { DisplayPoint(origin.x + r.nextInt(32768), origin.y + r.nextInt(32768)) }) to 4 })
                    val away = maxOf(kotlin.math.abs(i), kotlin.math.abs(j))
                    DisplayScene.Piece(DisplayBytes.fnv64(content), content, if (r.nextBoolean()) DisplayMap.Layer.ROADS else DisplayMap.Layer.BUILDINGS, away * 107.0, away < 2)
                })
            }
            scene = DisplayScene(16.0, route, style.first, at, 370.0, pieces)
            tell = true
        }

        fun drive(now: Long, link: DisplayLink, changing: Boolean) {
            if (now % 100 != 0L) return
            if (changing) {
                at = LL(at.lat + 1.2e-5, at.lon)
                done += 1.3
                if (random.nextInt(8) == 0) change()
                if (random.nextInt(25) == 0) map()
                if (random.nextInt(150) == 0) restyle()
                if (random.nextInt(150) == 0) reroute()
            }
            give(link, now)
        }

        fun give(link: DisplayLink, now: Long, all: Boolean = false) {
            link.style(style.first, style.second)
            link.symbols(symbols)
            groups.values.forEach(link::group)
            if (tell || all) scene?.let(link::scene)
            tell = false
            link.pose(DisplayPose(now, at, 0.0, 16.0, 13.0, route, done, done + 500))
        }

        /** Come deve trovarsi il display. */
        fun crcs() = groups.values.filter { it.elements.isNotEmpty() }.joinToString("") { "${it.number}:${DisplayBytes.crc16(DisplayMessages.group(it))}," }
        /** Il display con la mappa davanti agli occhi, tutto giusto? null se sì. */
        fun wrong(r: Run): String? {
            val s = r.screen.state()
            return when {
                s["ricevuti"] != crcs() -> "gruppi ${s["ricevuti"]} invece di ${crcs()}"
                s["simboli-mancanti"] != "0" -> "simboli mancanti ${s["simboli-mancanti"]}"
                s["stile"] != java.lang.Long.toUnsignedString(style.first) -> "stile ${s["stile"]}"
                s["avviso"] != "" -> "avviso ${s["avviso"]}"
                s["mappa"] != "1" || s["guida"] != "1" -> "mappa ${s["mappa"]} guida ${s["guida"]}"
                s["scena"] == "0" || s["mostrata"] != s["scena"] -> "scena ${s["scena"]} mostrata ${s["mostrata"]}"
                !r.link.upToDate -> "l'app non sa che la scena è mostrata"
                else -> null
            }
        }
    }

    private val screens = ArrayList<Screen>()
    @After fun close() = screens.forEach { it.close() }

    /** Fermo il viaggio, quanto ci mette il display a tornare giusto. */
    private fun settle(name: String, r: Run, t: Trip, most: Int): Int {
        var ms = 0
        while (true) {
            r.run(100) { t.drive(it, r.link, false) }
            ms += 100
            val wrong = t.wrong(r) ?: return ms
            assertTrue("$name: dopo $ms ms ancora $wrong", ms < most)
        }
    }

    @Test fun conPacchettiPersiACaso() {
        assumeTrue(program != null)
        val airs = listOf(Air(), Air(packet = 20, intervalMs = 50, bytesPerSecond = 4000), Air(packet = 182, bytesPerSecond = 8000, queue = 3), Air(packet = 509, intervalMs = 50, bytesPerSecond = 60_000, queue = 15))
        val told = StringBuilder()
        for (loss in listOf(0.0, 0.01, 0.05, 0.2)) for ((k, air) in airs.withIndex()) {
            val slowest = (0 until 3).maxOf { n ->
                val r = Run(air.copy(loss = loss), k * 100 + n)
                val t = Trip(r.random)
                r.connect()
                r.run(15_000) { t.drive(it, r.link, true) }
                // Cambia tutto un'ultima volta. I pacchetti continuano a perdersi: deve farcela lo stesso, non solo quando il collegamento torna perfetto.
                for (g in 1..5) t.change(g)
                t.reroute()
                settle("persi $loss, collegamento $k, prova $n", r, t, 30_000).also { r.screen.close() }
            }
            told.append("persi ${(loss * 100).toInt()}% ${air.packet} byte ${air.bytesPerSecond} B/s: giusto entro $slowest ms\n")
        }
        println(told)
    }

    /** Ogni messaggio, uno alla volta, che non arriva mai le prime volte: proprio quando serve. */
    @Test fun ogniMessaggioPerso() {
        assumeTrue(program != null)
        val app = mapOf(0x01 to "saluto", 0x02 to "stile", 0x03 to "simbolo", 0x04 to "scena", 0x05 to "pezzo", 0x10 to "posizione", 0x11 to "gruppo")
        val display = mapOf(0x81 to "saluto", 0x82 to "mancanti", 0x83 to "ricevuti", 0x85 to "mostrata", 0x86 to "perso", 0x87 to "stato")
        for ((types, fromApp) in listOf(app to true, display to false)) for ((type, name) in types) {
            val label = "$name ${if (fromApp) "dell'app" else "del display"}"
            for (times in listOf(1, 3)) {
                // All'inizio del collegamento.
                var left = times
                val dropOne = { x: Int, a: Boolean -> x == type && a == fromApp && left-- > 0 }
                val r = Run(Air(), 7, dropOne)
                val t = Trip(r.random)
                r.connect()
                val first = settle("$label, primi $times", r, t, 15_000)
                r.run(3000) { t.drive(it, r.link, true) }
                settle("$label, dopo il viaggio", r, t, 10_000)
                // L'ultimo: cambia tutto una volta sola, e quello che si perde non lo segue più niente.
                left = times
                for (g in 1..5) t.change(g)
                t.restyle()
                val last = settle("$label, ultimi $times", r, t, 15_000)
                println("$label perso $times volte: $first ms all'inizio, $last ms l'ultimo")
                r.screen.close()
            }
            // Un tipo di messaggio del display che non arriva mai: la mappa deve cambiare lo stesso.
            if (!fromApp && type in setOf(0x83, 0x85, 0x86, 0x87)) {
                val r = Run(Air(), 8) { x, a -> x == type && a == fromApp }
                val t = Trip(r.random)
                r.connect()
                r.run(5000) { t.drive(it, r.link, true) }
                println("$label mai arrivato: ${settle("$label mai", r, t, 40_000)} ms")
                r.screen.close()
            }
        }
    }

    /** Il collegamento cade a metà di qualunque cosa, il display si riaccende, l'app riparte da capo. */
    @Test fun collegamentoCheCade() {
        assumeTrue(program != null)
        var slowest = 0
        for (n in 0 until 12) {
            val r = Run(Air(packet = listOf(20, 100, 244)[n % 3], bytesPerSecond = 8000 + 4000 * (n % 4), loss = if (n % 2 == 0) 0.0 else 0.03), 50 + n)
            val t = Trip(r.random)
            r.connect()
            repeat(8) {
                r.run(r.random.nextInt(5, 400) * 10) { t.drive(it, r.link, true) }
                r.disconnect()
                when (r.random.nextInt(3)) {
                    0 -> r.screen.ask("A")
                    1 -> {
                        r.link = r.newLink()
                        t.give(r.link, r.now, true)
                    }
                }
                r.run(r.random.nextInt(0, 300) * 10) { t.drive(it, r.link, true) }
                r.connect()
            }
            slowest = maxOf(slowest, settle("caduta $n", r, t, 20_000))
            r.screen.close()
        }
        println("dopo 8 cadute: giusto entro $slowest ms")
    }

    /** Senza notizie dal telefono la guida sparisce: mai una svolta vecchia mostrata come buona. */
    @Test fun ilSilenzioSiVede() {
        assumeTrue(program != null)
        val r = Run(Air(), 1)
        val t = Trip(r.random)
        r.connect()
        r.run(5000) { t.drive(it, r.link, true) }
        settle("prima", r, t, 5000)
        r.drop = { _, fromApp -> fromApp }
        r.run(5000)
        val s = r.screen.state()
        assertEquals("perso", s["avviso"])
        assertEquals("0", s["guida"])
        r.drop = { _, _ -> false }
        println("tornato giusto in ${settle("dopo il silenzio", r, t, 5000)} ms")
    }

    /** Un tocco arriva all'app una volta sola, anche se il display lo ripete perché la risposta si perde. */
    @Test fun unToccoUnaVoltaSola() {
        assumeTrue(program != null)
        for (loss in listOf(0.0, 0.3)) for (n in 0 until 6) {
            val r = Run(Air(loss = 0.0), 20 + n)
            val t = Trip(r.random)
            t.groups[6] = DisplayGroup(6, listOf(DisplayElement.Touch(100.0, 300.0, 200.0, 120.0, 1, 77)), guidance = true)
            r.connect()
            settle("prima del tocco", r, t, 5000)
            r.air = r.air.copy(loss = loss)
            // La risposta si perde le prime due volte.
            var left = 2
            r.drop = { type, a -> type == 0x12 && a && left-- > 0 }
            // Sulla scheda il dito si legge di continuo, anche quando non c'è. Un tasto appena comparso per un po' non risponde.
            r.finger(false, 0, 0)
            r.run(1500) { t.drive(it, r.link, false) }
            r.finger(true, 200, 360)
            r.run(100) { t.drive(it, r.link, false) }
            r.finger(false, 200, 360)
            r.run(5000) { t.drive(it, r.link, false) }
            // Se si perde proprio il tocco, e i suoi tentativi, il display lo dice; ma due volte mai.
            val state = r.screen.state()["tocco"]
            assertEquals("tocco con persi $loss, $state", listOf(1 to 77L), r.touched)
            assertEquals("2", state)
            r.screen.close()
        }
    }

    /** L'aggiornamento del firmware arriva intero anche con pacchetti persi e il collegamento che cade a metà. */
    @Test fun aggiornamentoInterrotto() {
        assumeTrue(program != null)
        val bytes = Random(9).nextBytes(150_000)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        for (loss in listOf(0.0, 0.02)) {
            val r = Run(Air(loss = loss, bytesPerSecond = 40_000), 3)
            val t = Trip(r.random)
            r.connect()
            settle("prima dell'aggiornamento", r, t, 5000)
            r.link.update(DisplayLink.Firmware(0, "1.1", bytes, sha))
            repeat(3) {
                r.run(1500) { t.drive(it, r.link, false) }
                r.disconnect()
                r.run(500)
                r.connect()
            }
            var ms = 0
            while (r.updates.none { it.state == FromDisplay.UPDATE_DONE }) {
                r.run(500) { t.drive(it, r.link, false) }
                ms += 500
                assertTrue("fermo a ${r.screen.state()["firmware"]}, ultimo ${r.updates.lastOrNull()}", ms < 60_000)
            }
            assertEquals("${bytes.size}:${java.lang.Long.toUnsignedString(DisplayBytes.fnv64(bytes))}", r.screen.state()["firmware"])
            println("aggiornamento di 150 KB con persi $loss e 3 cadute: finito in ${ms + 6000} ms")
            r.screen.close()
        }
    }

    private companion object {
        /** Dove "make -C firmware/prove schermo" mette il programma, o dove dice SCHERMO. */
        val program = listOfNotNull(System.getenv("SCHERMO"), "/tmp/minimap-prove/schermo").firstOrNull { File(it).canExecute() }
        fun hex(b: ByteArray): String {
            val s = StringBuilder(b.size * 2)
            for (x in b) s.append("0123456789abcdef"[x.toInt() shr 4 and 15]).append("0123456789abcdef"[x.toInt() and 15])
            return s.toString()
        }
        fun bytes(h: String) = ByteArray(h.length / 2) { (Character.digit(h[2 * it], 16) * 16 + Character.digit(h[2 * it + 1], 16)).toByte() }
    }
}
