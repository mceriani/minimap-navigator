package it.minimapnav

import it.minimapnav.DisplayDevice.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayStateTest {
    @Test
    fun ogniStatoSiSpiegaEHaUnaViaDuscita() {
        for (s in Status.values()) {
            val d = DisplayState(s)
            assertTrue("$s", d.short.isNotEmpty() && d.long.isNotEmpty() && d.long.all { it.isNotEmpty() })
            // Mai una pagina senza niente da premere.
            assertTrue("$s", d.canConnect || d.paired)
        }
        // Chi ha tolto il display dal telefono deve poterlo ricollegare, ma prima va scritto che cosa fare.
        assertTrue(DisplayState(Status.FORGOTTEN).let { it.canConnect && it.long.size == 4 })
        assertFalse("collegato non si ricollega", DisplayState(Status.READY).canConnect)
    }

    @Test
    fun ilPermessoNegatoDiceDoveSiCambia() {
        assertTrue(DisplayState(Status.NONE, refused = true).long.any { "Autorizzazioni" in it })
        assertTrue(DisplayState(Status.NO_PERMISSION, refused = true).long.any { "Autorizzazioni" in it })
        assertFalse(DisplayState(Status.NONE).long.any { "Autorizzazioni" in it })
        assertEquals("Il display è collegato. Il suo programma è la versione 1.0.0.", DisplayState(Status.READY, version = "1.0.0").long.single())
    }
}
