package it.minimapnav

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayNewestTest {
    /** Come [Display]: un thread mette dieci volte al secondo, l'altro prende quando è avvisato. Qui a tutta velocità: se una consegna si perde, dopo non parte più niente. */
    @Test fun nonSiFermaMai() {
        val box = DisplayNewest<Long>()
        val reader = Executors.newSingleThreadExecutor()
        val last = AtomicLong(-1)
        try {
            var n = 0L
            val end = System.nanoTime() + 5_000_000_000
            while (System.nanoTime() < end) {
                repeat(2000) { if (box.put(++n)) reader.execute { box.take()?.let(last::set) } }
                // Dopo ogni raffica l'ultimo messo deve essere arrivato: chi prende non ha altro da fare.
                val until = System.nanoTime() + 2_000_000_000
                while (last.get() != n && System.nanoTime() < until) Thread.sleep(0, 100_000)
                assertEquals("fermo", n, last.get())
            }
            assertNull(box.take())
        } finally {
            reader.shutdownNow()
            reader.awaitTermination(1, TimeUnit.SECONDS)
        }
    }
}
