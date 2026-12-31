package it.minimapnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.abs

class DisplayLightTest {
    private val milan = LL(45.4642, 9.19)
    private val palermo = LL(38.1157, 13.3615)
    private fun at(t: String) = Instant.parse(t).toEpochMilli()

    /** Le ore ufficiali dell'alba e del tramonto: lì il centro del sole è a -0,83 gradi, per l'aria e per metà del disco. */
    @Test fun ilSoleTramontaAllOraGiusta() {
        for ((place, time) in listOf(milan to "2026-06-21T19:15:00Z", milan to "2026-06-21T03:34:00Z", milan to "2026-12-21T15:42:00Z", milan to "2026-12-21T06:59:00Z",
            palermo to "2026-06-21T18:32:00Z", palermo to "2026-12-21T15:49:00Z"))
            assertEquals(time, -0.83, DisplayLight.sun(place, at(time)), 0.4)
        assertEquals("a mezzogiorno del primo giorno d'estate", 90 - 45.46 + 23.44, DisplayLight.sun(milan, at("2026-06-21T11:25:00Z")), 0.3)
    }

    @Test fun pienaDiGiornoBassaDiNotte() {
        for (day in listOf("2026-01-15", "2026-06-21", "2026-12-21")) {
            assertEquals(day, 100, DisplayLight.percent(milan, at("${day}T12:00:00Z"), 0))
            assertEquals(day, DisplayLight.NIGHT.toInt(), DisplayLight.percent(milan, at("${day}T23:00:00Z"), 0))
        }
    }

    /** Il passaggio dura circa venti minuti in ogni stagione, scende e basta, e mai di colpo. */
    @Test fun ilPassaggioEGraduale() {
        for (place in listOf(milan, palermo)) for (month in 1..12) {
            val noon = at("2026-%02d-21T12:00:00Z".format(month))
            val all = (0 until 12 * 360).map { DisplayLight.percent(place, noon + it * 10_000L, 0) }
            assertTrue("solo in giù", all.zipWithNext().all { (a, b) -> b <= a })
            assertTrue("mai più di due punti ogni dieci secondi", all.zipWithNext().all { (a, b) -> a - b <= 2 })
            val minutes = all.count { it in DisplayLight.NIGHT.toInt() + 1..99 } / 6.0
            assertTrue("mese $month: $minutes minuti", minutes in 17.0..29.0)
        }
    }

    @Test fun ilCursoreCorregge() {
        val day = at("2026-06-21T12:00:00Z")
        val night = at("2026-06-21T23:00:00Z")
        for (t in listOf(day, night)) {
            val all = (-DisplayLight.STEPS..DisplayLight.STEPS).map { DisplayLight.percent(milan, t, it) }
            assertTrue("$all", all.zipWithNext().all { (a, b) -> b >= a } && all.min() >= DisplayLight.LEAST && all.max() == 100)
        }
        assertTrue(abs(DisplayLight.percent(milan, night, 5) - 50) <= 1)
        // Un valore salvato fuori misura non spegne lo schermo.
        assertEquals(DisplayLight.percent(milan, night, -DisplayLight.STEPS), DisplayLight.percent(milan, night, -500))
    }
}
