package it.minimapnav

import it.minimapnav.DisplayConnection.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un errore nel lavoro per il display, messo apposta: l'app va avanti, il display si scollega e si riprova qualche volta. */
class DisplayGuardTest {
    private var now = 1_000L
    private val planned = ArrayList<Pair<Long, () -> Unit>>()
    private val log = ArrayList<String>()
    /** Che cosa va male. */
    private var writeFails = false
    private var closeFails = false
    private var stepFails = false
    private var traveling = false
    private var opened = 0
    private var steps = 0

    /** Il Bluetooth che risponde subito, con un errore vero quando glielo si chiede. */
    private inner class Radio : DisplayConnection.Radio {
        override fun open(soon: Boolean): Boolean { opened++; plan(100) { connection.opened(now) }; return true }
        override fun bonded() = true
        override fun bond() = true
        override fun longer(): Boolean { plan(10) { connection.longer(100, now) }; return true }
        override fun find(): Boolean { plan(10) { connection.found(true, now) }; return true }
        override fun listen(): Boolean { plan(10) { connection.listening(true, now) }; return true }
        override fun write(packet: ByteArray): DisplayConnection.Sent {
            check(!writeFails) { "errore messo apposta" }
            plan(10) { connection.written(now) }
            return DisplayConnection.Sent.YES
        }
        override fun close() { check(!closeFails) { "errore anche nel chiudere" } }
    }

    private val link = DisplayLink("prova", object : DisplayLink.Listener { override fun touched(action: Int, token: Long) = DisplayLink.DONE })
    private val connection: DisplayConnection = DisplayConnection(Radio(), link, { 1L })
    private val guard: DisplayGuard = DisplayGuard({ s, _ -> log.add(s) }, { now }, { ms, f -> plan(ms, f) }, { traveling }, { connection.stop() }, { connection.start(false, now) })

    private fun plan(ms: Long, f: () -> Unit) { planned.add(now + ms to f) }

    /** Il thread del display per [ms] millisecondi: come in [Display], ogni cosa passa dalla protezione. */
    private fun live(ms: Long) {
        val end = now + ms
        while (now < end) {
            now += 10
            val due = planned.filter { it.first <= now }
            planned.removeAll(due)
            for ((_, f) in due) guard.run(f)
            guard.run { connection.tick(now) }
            if (now % 100 == 0L && connection.state == State.READY) guard.run { steps++; check(!stepFails) { "errore messo apposta" } }
        }
    }

    @Test fun dopoUnErroreSiScollegaESiRicollega() {
        guard.run { connection.start(false, now) }
        live(1_000)
        assertEquals(State.READY, connection.state)
        stepFails = true
        live(200)
        assertEquals("scollegato", State.OFF, connection.state)
        assertTrue(guard.held)
        assertEquals(1, log.size)
        stepFails = false
        live(4_000)
        assertEquals("non subito", 1, opened)
        live(2_000)
        assertEquals("ricollegato", State.READY, connection.state)
        val before = steps
        live(1_000)
        assertTrue(steps > before)
    }

    @Test fun senzaUnViaggioNonSiRiprovaAllInfinito() {
        stepFails = true
        guard.run { connection.start(false, now) }
        live(3_600_000)
        assertEquals("la prima e una per ogni attesa", 1 + DisplayGuard.WAITS_MS.size, opened)
        assertTrue(guard.tooMany)
        assertEquals(State.OFF, connection.state)
        // Chi usa l'app può riprovare, e si ricomincia a contare.
        stepFails = false
        guard.again()
        live(1_000)
        assertEquals(State.READY, connection.state)
        assertFalse(guard.tooMany)
    }

    /** Chi guida non può rientrare nell'app: si riprova ogni cinque minuti finché il viaggio c'è, e appena il guasto passa il display torna. */
    @Test fun inViaggioSiInsisteOgniCinqueMinuti() {
        traveling = true
        stepFails = true
        guard.run { connection.start(false, now) }
        live(3_600_000)
        assertTrue(guard.tooMany)
        // Le prime quattro attese durano poco più di sei minuti, poi ce ne stanno altre dieci.
        assertTrue("$opened", opened in 14..16)
        stepFails = false
        live(301_000)
        assertEquals(State.READY, connection.state)
        assertFalse(guard.tooMany)
        // Finito il viaggio ci si ferma.
        stepFails = true
        live(3_600_000)
        traveling = false
        live(301_000)
        val before = opened
        live(3_600_000)
        assertEquals(before, opened)
        assertEquals(State.OFF, connection.state)
    }

    @Test fun lErrorePuoEssereAncheNelBluetooth() {
        writeFails = true
        closeFails = true
        guard.run { connection.start(false, now) }
        live(1_000)
        assertEquals(State.OFF, connection.state)
        assertTrue(guard.held)
        writeFails = false
        closeFails = false
        live(10_000)
        assertEquals(State.READY, connection.state)
    }

    @Test fun gliErroriLontaniNonSiSommano() {
        guard.run { connection.start(false, now) }
        repeat(10) {
            live(1_000_000)
            assertEquals("volta $it", State.READY, connection.state)
            stepFails = true
            live(200)
            stepFails = false
        }
        live(6_000)
        assertEquals(State.READY, connection.state)
    }
}
