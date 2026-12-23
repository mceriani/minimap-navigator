package it.minimapnav

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** I pezzi piccoli del viaggio vero: la freccia che scorre, le destinazioni recenti, i semafori del percorso, il nome sotto la distanza. */
class JourneyTest {
    /** Guida a [v] metri al secondo: il GPS arriva ogni secondo, in ritardo e un po' sbagliato; lo schermo si ridisegna 50 volte. */
    @Test fun freccia_scorre_senza_scatti() {
        val g = Glide()
        val v = 25.0
        var last = 0.0
        var seen = 0.0
        var seenAt = 0.0
        for (i in 0 until 3000) {
            val t = i / 50.0
            if (i % 50 == 0) { seenAt = t; seen = v * t + listOf(4.0, -5.0, 2.0, -3.0)[i / 50 % 4] }
            val m = g.step(seen, t - seenAt, v, 0.02)
            assertTrue("passo di ${m - last} a $t s", m - last in 0.0..1.0)
            assertTrue("errore di ${m - v * t} a $t s", abs(m - v * t) < 8)
            last = m
        }
    }

    @Test fun freccia_ferma_non_torna_indietro_per_il_gps_che_balla() {
        val g = Glide()
        g.reset(100.0)
        repeat(200) { g.step(if (it / 50 % 2 == 0) 92.0 else 97.0, 0.5, 0.0, 0.02) }
        assertEquals(100.0, g.m, 0.001)
        // Un errore vero invece si corregge, e da lontano ci si va di colpo.
        repeat(200) { g.step(60.0, 0.5, 0.0, 0.02) }
        assertTrue(g.m < 80)
        assertEquals(5000.0, g.step(5000.0, 0.0, 10.0, 0.02), 0.001)
    }

    @Test fun senza_notizie_la_freccia_si_ferma() {
        val g = Glide()
        for (i in 1..1000) g.step(0.0, i * 0.02, 20.0, 0.02)
        assertEquals(60.0, g.m, 2.0)
    }

    @Test fun destinazioni_recenti() {
        val lodi = Place("Lodi", "", LL(45.31, 9.5))
        val roma = Place("Via Roma 1", "Comazzo \"alto\"", LL(45.44, 9.46), "1")
        val other = Place("Via Roma 1", "Lodi", LL(45.31, 9.5))
        var l = Recents.with(emptyList(), lodi)
        l = Recents.with(l, roma)
        l = Recents.with(l, other)
        assertEquals(listOf(other, roma, lodi), l)
        assertEquals(listOf(lodi, other, roma), Recents.with(l, Place("Lodi", "", LL(45.3101, 9.5001))).map { if (it.name == "Lodi") lodi else it })
        val back = Recents.read(Recents.write(l))
        assertEquals(l.map { it.name to it.where }, back.map { it.name to it.where })
        assertEquals(l.map { it.at }, back.map { it.at })
        for (bad in listOf(null, "", "ciao", "{}", "[1]", "[{\"name\":\"x\"}]")) assertEquals(0, Recents.read(bad).size)
        assertEquals(12, (1..30).fold(emptyList<Place>()) { a, i -> Recents.with(a, Place("$i", "", LL(45.0, i / 10.0))) }.size)
    }

    /** Su un viaggio lungo si guarda solo attorno alla linea: devono uscire gli stessi semafori che guardandoli tutti, e in fretta. */
    @Test fun semafori_di_un_viaggio_lungo() {
        val all = TrafficLights(File("src/main/assets/semafori.bin").readBytes())
        // Una linea a zigzag che passa da semafori veri di Milano, uno ogni tanto.
        val center = LL(45.4642, 9.1900)
        val path = all.near(center, 3000.0).sortedBy { it.lon }.filterIndexed { i, _ -> i % 10 == 0 }
        val near = TrafficLights.onLongRoute(path, all::near)
        assertTrue("${near.size}", near.size >= path.size / 2)
        assertEquals(TrafficLights.along(path, all.near(center, 6000.0)), near)
        val long = (0..12_000).map { LL(45.45 - it * 0.0002, 9.19 + it * 0.0002) }
        val t = System.nanoTime()
        TrafficLights.onLongRoute(long, all::near)
        val ms = (System.nanoTime() - t) / 1e6
        assertTrue("$ms ms", ms < 3000)
        println("semafori: ${near.size}; viaggio di ${(DemoRoute.length(long) / 1000).toInt()} km in ${ms.toInt()} ms")
    }

    @Test fun nome_sotto_la_distanza() {
        fun label(street: String, ref: String, toward: String, turn: Turn = Turn.EXIT_RIGHT) =
            Guidance.roadLabel(Maneuver(turn, 100.0, LL(45.0, 9.0), street, ref = ref, toward = toward))
        assertEquals("Via Padova", label("Via Padova", "", ""))
        assertEquals("Via Emilia", label("Via Emilia", "SS9", "LODI"))
        assertEquals("A7 verso Genova", label("Autostrada dei Giovi - Serravalle", "A7", "GENOVA"))
        assertEquals("A7 verso Genova", label("A7", "A7", "GENOVA"))
        assertEquals("SP30 verso Abbiategrasso", label("SP30", "SP30", "ABBIATEGRASSO"))
        assertEquals("Tangenziale Ovest", label("Tangenziale Ovest", "A50", "Genova"))
        assertEquals("Verso Binasco", label("", "", "Binasco"))
        assertEquals("Verso Ronco Scrivia", label("A7 dir. Genova - Svincolo Ronco Scrivia", "", "Ronco Scrivia"))
        // Senza cartello un nome tecnico è meglio di niente.
        assertEquals("Svincolo Ronco Scrivia", label("Svincolo Ronco Scrivia", "", ""))
        assertEquals("", label("", "", ""))
        assertEquals("", label("", "", "", Turn.ARRIVE))
    }
}
