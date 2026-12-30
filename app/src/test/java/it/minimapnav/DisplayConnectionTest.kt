package it.minimapnav

import it.minimapnav.DisplayConnection.Sent
import it.minimapnav.DisplayConnection.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Il collegamento Bluetooth con il display, con un Bluetooth finto che può andare male a ogni passo. Quando smette di andare male deve sempre tornare a posto. */
class DisplayConnectionTest {
    /** Il Bluetooth di Android: una richiesta alla volta, e la risposta arriva dopo un po', o non arriva. */
    private inner class Air(seed: Int = 1) : DisplayConnection.Radio {
        val random = Random(seed)
        var now = 1000L
        /** Il display è acceso e vicino. */
        var there = true
        var bond = true
        /** Che cosa risponde il display al codice; null: nessuno lo scrive. */
        var code: Boolean? = true
        /** Quante volte su cento un passo va male, in uno dei modi possibili. */
        var trouble = 0
        /** Il display si trova ma non si lascia usare. */
        var refuses = false
        val opens = ArrayList<Pair<Long, Boolean>>()
        val asked = ArrayList<String>()
        val states = ArrayList<Pair<Long, State>>()
        val sessions = ArrayList<Long>()
        var written = 0
        private var open = false
        private var waiting: String? = null
        private var turn = 0
        private val later = ArrayList<Pair<Long, () -> Unit>>()
        val link = DisplayLink("prova", object : DisplayLink.Listener { override fun touched(action: Int, token: Long) = DisplayLink.DONE })
        val connection = DisplayConnection(this, link, { random.nextLong(1, 0xFFFFFFFFL).also { sessions.add(it) } }, { states.add(now to it) })

        /** La risposta a [what] tra [ms] millisecondi, a meno che nel frattempo si chiuda. */
        private fun answer(what: String, ms: Int, use: () -> Unit): Boolean {
            asked.add(what)
            assertEquals("Android accetta una richiesta alla volta", null, waiting)
            if (random.nextInt(100) < trouble) when (random.nextInt(4)) {
                0 -> return false
                1 -> return true.also { waiting = what }
                2 -> { waiting = what; after(ms) { waiting = null; fall() }; return true }
            }
            waiting = what
            after(ms) { waiting = null; use() }
            return true
        }

        private fun after(ms: Int, use: () -> Unit) {
            val t = turn
            later.add(now + ms to { if (t == turn) use() })
        }

        /** Il collegamento cade da solo. */
        fun fall() {
            if (!open) return
            shut()
            connection.closed(now)
        }

        private fun shut() {
            open = false
            waiting = null
            turn++
        }

        override fun open(soon: Boolean): Boolean {
            assertFalse("prima si chiude", open)
            open = true
            opens.add(now to soon)
            if (!there) {
                asked.add("apri")
                if (soon) after(30_000) { fall() } else background = true
                return true
            }
            return answer("apri", 400) { connection.opened(now) }
        }
        private var background = false

        /** Il display si accende mentre il telefono lo aspetta senza fretta. */
        fun arrives() {
            there = true
            if (background && open) after(1000) { connection.opened(now) }
            background = false
        }

        override fun bonded() = bond
        override fun bond(): Boolean {
            asked.add("codice")
            val c = code
            if (c != null) after(8000) { bond = c; connection.bonded(c, now) }
            return true
        }
        override fun longer() = answer("lungo", 50) { connection.longer(509, now) }
        override fun find() = if (refuses) answer("trova", 50) { fall() } else answer("trova", 300) { connection.found(random.nextInt(100) >= trouble / 2, now) }
        override fun listen() = answer("ascolta", 50) { connection.listening(random.nextInt(100) >= trouble / 2, now) }
        override fun write(packet: ByteArray): Sent {
            assertTrue("si scrive solo a collegamento aperto", open)
            if (random.nextInt(1000) < trouble) return Sent.LATER
            if (random.nextInt(1000) < trouble) return Sent.NO
            written++
            answer("scrivi", 15) { connection.written(now) }
            return Sent.YES
        }
        override fun close() {
            background = false
            shut()
        }

        fun run(ms: Int) = repeat(ms / 10) {
            now += 10
            val due = later.filter { it.first <= now }
            later.removeAll(due.toSet())
            due.forEach { it.second() }
            connection.tick(now)
        }
    }

    @Test fun siCollegaInMenoDiDueSecondi() {
        val a = Air()
        a.connection.start(false, a.now)
        a.run(2000)
        assertEquals(listOf(State.SEARCHING, State.OPENING, State.READY), a.states.map { it.second })
        assertEquals(listOf("apri", "lungo", "trova", "ascolta"), a.asked.take(4))
        assertEquals(1, a.sessions.size)
        assertEquals(509, a.link.packetSize)
        assertTrue("saluta il display", a.written > 0)
        a.connection.stop()
        assertEquals(State.OFF, a.connection.state)
        val asked = a.asked.size
        a.run(60_000)
        assertEquals("spento non fa più niente", asked, a.asked.size)
    }

    @Test fun iGuastiACasoPassano() {
        var slowest = 0
        var slow = 0
        for (seed in 1..300) {
            val a = Air(seed)
            a.connection.start(false, a.now)
            a.trouble = 10 + seed % 5 * 20
            repeat(20) {
                a.run(a.random.nextInt(10, 1000) * 10)
                if (a.random.nextInt(3) == 0) a.fall()
                if (a.random.nextInt(6) == 0) a.connection.hurry(a.now)
            }
            a.trouble = 0
            var ms = 0
            // Al massimo: l'attesa senza fretta rimasta senza risposta, più un giro.
            while (a.connection.state != State.READY) {
                a.run(100)
                ms += 100
                assertTrue("prova $seed ancora ${a.connection.state} dopo $ms ms", ms <= 320_000)
            }
            slowest = maxOf(slowest, ms)
            if (ms > 20_000) slow++
            val before = a.sessions.size
            a.run(20_000)
            // Una scrittura rimasta senza risposta può far ricominciare una volta sola.
            assertTrue("prova $seed non regge", a.connection.state == State.READY && a.sessions.size <= before + 1)
            assertEquals("ogni collegamento è una sessione nuova", a.sessions.size, a.sessions.toSet().size)
        }
        println("dopo guasti a caso: collegato entro $slowest ms, $slow volte su 300 dopo più di 20 secondi")
    }

    @Test fun seCadeSiRiprendeSubito() {
        val a = Air()
        a.connection.start(false, a.now)
        a.run(3000)
        a.fall()
        a.run(1000)
        assertEquals(State.READY, a.connection.state)
        assertEquals(2, a.sessions.size)
    }

    @Test fun unaScritturaSenzaRispostaNonBloccaTutto() {
        val a = Air()
        a.connection.start(false, a.now)
        a.run(3000)
        // Da qui le richieste restano senza risposta o vanno male; poi il Bluetooth torna a posto.
        a.trouble = 100
        a.run(8000)
        assertTrue(a.sessions.size == 1)
        a.trouble = 0
        a.run(40_000)
        assertEquals(State.READY, a.connection.state)
    }

    @Test fun conIlDisplaySpentoNonConsumaENonSiArrende() {
        val a = Air()
        a.there = false
        a.connection.start(false, a.now)
        a.run(3 * 3600_000)
        assertEquals(State.SEARCHING, a.connection.state)
        assertTrue("prove con impegno: ${a.opens.count { it.second }}", a.opens.count { it.second } <= 4)
        assertTrue("poi si aspetta e basta: ${a.opens.size}", a.opens.size <= 42)
        a.arrives()
        a.run(3000)
        assertEquals(State.READY, a.connection.state)
    }

    @Test fun ilBluetoothRiaccesoRiprovaSubito() {
        val a = Air()
        a.there = false
        a.connection.start(false, a.now)
        a.run(200_000)
        a.there = true
        a.connection.hurry(a.now)
        a.run(2000)
        assertEquals(State.READY, a.connection.state)
        // Già collegato: non deve cadere.
        a.connection.hurry(a.now)
        a.run(1000)
        assertEquals(1, a.sessions.size)
    }

    @Test fun chiPartePerUnViaggioNonAspetta() {
        val a = Air()
        a.there = false
        a.connection.start(false, a.now)
        a.run(200_000)
        // Il display si accende ma il telefono, che aspettava senza fretta, non se ne accorge.
        a.there = true
        a.run(10_000)
        assertEquals(State.SEARCHING, a.connection.state)
        a.connection.hurry(a.now)
        a.run(2000)
        assertEquals(State.READY, a.connection.state)
    }

    @Test fun ilCodiceSiChiedeSoloQuandoSiAbbina() {
        val a = Air()
        a.bond = false
        a.connection.start(false, a.now)
        a.run(60_000)
        assertEquals("guidando non compare nessun codice", 0, a.asked.count { it == "codice" })
        assertEquals(State.NOT_PAIRED, a.connection.state)
        a.connection.start(true, a.now)
        a.run(2000)
        assertEquals(State.PAIRING, a.connection.state)
        a.run(8000)
        assertEquals(State.READY, a.connection.state)
        assertEquals(1, a.asked.count { it == "codice" })
    }

    @Test fun ilCodiceSbagliatoONonScritto() {
        for (code in listOf(false, null)) {
            val a = Air()
            a.bond = false
            a.code = code
            a.connection.start(true, a.now)
            a.run(300_000)
            assertEquals("codice $code", State.NOT_PAIRED, a.connection.state)
            assertEquals("non lo richiede da solo", 1, a.asked.count { it == "codice" })
            // Si riprova dal menu.
            a.code = true
            a.connection.start(true, a.now)
            a.run(12_000)
            assertEquals(State.READY, a.connection.state)
        }
    }

    @Test fun ilDisplayCheHaDimenticatoIlTelefono() {
        val a = Air()
        a.refuses = true
        a.connection.start(false, a.now)
        a.run(20_000)
        assertEquals(State.FORGOTTEN, a.connection.state)
        val states = a.states.size
        val opens = a.opens.size
        a.run(100_000)
        assertEquals("la scritta non lampeggia a ogni prova", states, a.states.size)
        assertTrue("riprova con calma: ${a.opens.size - opens}", a.opens.size - opens in 5..12)
        a.refuses = false
        a.run(12_000)
        assertEquals(State.READY, a.connection.state)
    }
}
