package it.minimapnav

import org.junit.Assert.assertEquals
import org.junit.Test

class MenuTest {
    @Test
    fun everyMapOptionHasOneSwitch() {
        assertEquals(MapStyle.Option.MENU.sorted(), LookPages.GROUPS.flatMap { it.second }.sorted())
    }

    @Test
    fun switchesWithNoEffectSaySo() {
        val all = MapLook(options = MapStyle.Option.MENU.toSet())
        assertEquals(" (durante il viaggio)", LookPages.note(MapStyle.Option.FOCUS, all))
        assertEquals("", LookPages.note(MapStyle.Option.FOCUS, all.copy(hasRoute = true)))
        assertEquals("", LookPages.note(MapStyle.Option.BUILDINGS, all))
        val plain = all.copy(detail = MapStyle.Detail.MIN)
        for (o in listOf(MapStyle.Option.BUILDINGS, MapStyle.Option.HEIGHTS, MapStyle.Option.GREEN)) {
            assertEquals(" (non in \"Minimo\")", LookPages.note(o, plain))
            assertEquals("", LookPages.note(o, plain.copy(options = emptySet())))
        }
        assertEquals("", LookPages.note(MapStyle.Option.NAMES, plain))
    }

    @Test
    fun lookInWords() {
        assertEquals("Stile Asfalto, dettaglio completo", MapLook().words)
        assertEquals("Stile Costa giorno, dettaglio minimo", MapLook(style = 8, detail = MapStyle.Detail.MIN).words)
    }
}
