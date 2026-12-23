package it.minimapnav

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test fun numeriInLettere() {
        val want = mapOf(1 to "uno", 21 to "ventuno", 23 to "ventitré", 28 to "ventotto", 80 to "ottanta", 103 to "centotré", 108 to "centootto",
            150 to "centocinquanta", 1000 to "mille", 2023 to "duemilaventitré", 23_000 to "ventitremila")
        for ((n, w) in want) assertEquals(w, SpokenText.number(n))
        val ord = mapOf(1 to "primo", 11 to "undicesimo", 13 to "tredicesimo", 16 to "sedicesimo", 23 to "ventitreesimo", 26 to "ventiseiesimo")
        for ((n, w) in ord) assertEquals(w, SpokenText.ordinal(n))
        assertEquals("terza", SpokenText.ordinal(3, true))
    }

    @Test fun distanzeComeSiDicono() {
        val want = mapOf(3.0 to "dieci metri", 83.0 to "ottanta metri", 97.0 to "cento metri", 310.0 to "trecento metri", 974.0 to "novecentocinquanta metri",
            980.0 to "un chilometro", 1400.0 to "un chilometro e mezzo", 2030.0 to "due chilometri", 9_700.0 to "nove chilometri e mezzo", 12_400.0 to "dodici chilometri")
        for ((m, w) in want) assertEquals(w, SpokenText.distance(m))
    }

    @Test fun nomiDelleVie() {
        val want = mapOf(
            "Via G. Verdi" to "via Verdi", "Via G.B. Pergolesi" to "via Pergolesi", "Via S. Anna" to "via Sant'Anna", "Via S. Maria" to "via Santa Maria",
            "Via S. Andrea" to "via Sant'Andrea", "Via S. Nicola" to "via San Nicola", "Via S.Francesco" to "via San Francesco", "Via S. Stefano" to "via Santo Stefano",
            "Via SS. Trinità" to "via Santissima Trinità", "Via XX Settembre" to "via venti Settembre", "Via IV Novembre" to "via quattro Novembre",
            "Via 25 Aprile" to "via venticinque Aprile", "Via 1° Maggio" to "via primo Maggio", "Via I Maggio" to "via primo Maggio",
            "Via Papa Giovanni XXIII" to "via Papa Giovanni ventitreesimo", "Corso Vittorio Emanuele II" to "corso Vittorio Emanuele secondo",
            "Via Carlo V" to "via Carlo quinto", "Via III Armata" to "via terza Armata", "Via V Giornate" to "via cinque Giornate", "Strada C" to "strada C",
            "Via I Platani" to "via I Platani", "P.zza V. Veneto" to "piazza Veneto", "Via F.lli Cervi" to "via fratelli Cervi", "VIA MILANO" to "via Milano",
            "Romstraße / Via Roma" to "via Roma", "Via Roma (privata)" to "via Roma", "Alzaia Naviglio Pavese,60" to "Alzaia Naviglio Pavese",
            "Viale Ca' Granda" to "viale Ca' Granda", "Svincolo A4 - Cascina Merlata" to "", "10818" to "", "" to "", "  " to "")
        for ((raw, w) in want) assertEquals(raw, w, SpokenText.street(raw))
    }

    @Test fun preposizioniESigle() {
        assertEquals(" in via Verdi", SpokenText.into("Via Verdi", ""))
        assertEquals(", Alzaia Naviglio Grande", SpokenText.into("Alzaia Naviglio Grande", ""))
        assertEquals(" sull'autostrada A otto", SpokenText.into("Autostrada dei Laghi", "A8"))
        assertEquals(" sulla tangenziale Est", SpokenText.into("Tangenziale Est", "A51"))
        assertEquals(" sulla statale trentasei", SpokenText.into("Strada Statale 36 del Lago di Como", "SS36"))
        assertEquals(" sulla provinciale quattordici", SpokenText.into("", "SP14;SP15"))
        assertEquals(" sulla ex statale trentacinque", SpokenText.into("", "SPexSS35sud"))
        assertEquals("", SpokenText.into("", "E64"))
        assertEquals(" verso Milano e Venezia", SpokenText.toward("MILANO;Venezia;Bologna"))
    }

    /** I nomi veri non devono far cadere la voce, né lasciarle abbreviazioni da leggere. */
    @Test fun nomiStrani() {
        for (s in listOf(".", "S.", "S. ", "/", " - ", "()", "Via", "V.", "I", "Via °", "Via S.", "Via 0", "Via 99999999999", "«»", "A", "Via n.1", "Via -", "'", ";"))
            SpokenText.into(s, s)
    }

    private class Step(val turn: Turn, val at: Double, val fast: Boolean = false, val len: Double = 0.0)

    private class Said(val key: String, val d: Double, val t: Long, val words: Words, val urgent: Boolean, val ready: Boolean) { val text get() = words.full }

    /** Un viaggio lungo le manovre date, cinque aggiornamenti al secondo, con il GPS che balla di qualche metro. */
    private fun drive(steps: List<Step>, jitterM: Double, seed: Long, speed: (Double) -> Double): List<Said> {
        val rnd = Random(seed)
        val g = VoiceGuide()
        val out = ArrayList<Said>()
        val prepared = HashSet<Words>()
        var x = 0.0
        var t = 0L
        while (x < steps.last().at) {
            val here = x + rnd.nextGaussian() * jitterM
            val i = steps.indexOfFirst { it.at + it.len > here + 6 || it.turn == Turn.ARRIVE }
            fun cue(k: Int) = steps.getOrNull(k)?.let {
                Cue("1-$k", it.turn, (it.at - here).coerceAtLeast(0.0), "Via Verdi", exit = 2, fast = it.fast, lengthM = it.len, inside = it.at < here)
            }
            prepared += g.soon(cue(i), cue(i + 1))
            g.update(cue(i), cue(i + 1), speed(x), t)?.let { out.add(Said("1-$i", steps[i].at - x, t, it.words, it.urgent, it.words in prepared)) }
            x += speed(x) * 0.2
            t += 200
        }
        return out
    }

    @Test fun ogniSvoltaSiAnnunciaUnaVoltaSolaEInTempo() {
        for (seed in 1L..30L) {
            val rnd = Random(seed)
            val fast = seed % 3 == 0L
            var at = 120.0
            val turns = listOf(Turn.LEFT, Turn.RIGHT, Turn.SLIGHT_LEFT, Turn.ROUNDABOUT, Turn.FORK_RIGHT)
            val steps = List(12) {
                at += if (fast) 700 + rnd.nextDouble() * 6000 else 40 + rnd.nextDouble() * rnd.nextDouble() * 1500
                Step(turns[rnd.nextInt(turns.size)], at, fast)
            } + Step(Turn.ARRIVE, at + 600)
            val v = if (fast) 33.0 else 7 + rnd.nextDouble() * 12
            val said = drive(steps, 3.0, seed) { v }
            for ((i, s) in steps.withIndex()) {
                val mine = said.filter { it.key == "1-$i" }
                val now = mine.filter { it.urgent }
                assertEquals("giro $seed, manovra $i: ${mine.map { it.text }}", 1, now.size)
                if (s.turn != Turn.ARRIVE) {
                    // Almeno tre secondi per agire, salvo quando la svolta prima è appena lì.
                    val room = s.at - (steps.getOrNull(i - 1)?.at ?: 0.0)
                    assertTrue("giro $seed, manovra $i tardi: ${now[0].d} m a $v m/s", now[0].d / v >= minOf(3.0, (room - 25) / v))
                    assertTrue("giro $seed, manovra $i troppo presto: ${now[0].d / v} s", now[0].d / v < 14)
                }
                assertTrue("giro $seed, manovra $i: ${mine.map { it.text }}", mine.size <= 4)
                assertEquals(mine.size, mine.map { it.text }.distinct().size)
            }
            // Una frase non urgente non parte mai mentre si sta parlando.
            for ((a, b) in said.zipWithNext()) if (!b.urgent) assertTrue("giro $seed: ${a.text} / ${b.text}", b.t - a.t >= a.text.length * 1000L / 14)
            // Senza rete ogni frase deve esistere già registrata.
            for (s in said) assertTrue("giro $seed, non registrata: ${s.words.plain}", s.words.plain in recorded)
            // Le svolte devono trovare la voce già pronta: crearla in quel momento sarebbe tardi.
            for (s in said) if (s.urgent) assertTrue("giro $seed, non preparata: ${s.text}", s.ready)
        }
    }

    private val recorded = VoicePhrases.all().toSet()

    /** Se una frase cambia di una parola la sua registrazione non si trova più, e l'app resterebbe zitta senza dirlo. */
    @Test fun ogniRegistrazioneENellApp() {
        val assets = listOf("src/main/assets", "app/src/main/assets").map(::File).first { it.isDirectory }
        val want = VoicePhrases.all().associateBy { VoicePhrases.file(it) }
        for (folder in listOf("voce/1", "voce/2")) {
            val files = File(assets, folder).listFiles().orEmpty().associateBy { it.name }
            assertEquals("mancano in $folder", emptyList<String>(), want.filterKeys { it !in files }.values.toList())
            assertEquals("di troppo in $folder", emptySet<String>(), files.keys - want.keys)
            // Meno di così è un file rotto o muto: anche la frase più corta pesa di più.
            for (f in files.values) assertTrue("$folder/${f.name}: ${want[f.name]}", f.length() > 2_000 && f.readBytes().take(4) == "OggS".toByteArray().toList())
        }
    }

    /** Tutte le manovre possibili, anche quelle rare che i viaggi di prova non fanno. */
    @Test fun ogniFraseSenzaNomiERegistrata() {
        val all = VoicePhrases.all()
        assertEquals(all.size, all.toSet().size)
        val cues = Turn.entries.filter { it != Turn.STRAIGHT }.flatMap { t -> (0..10).map { Cue("k", t, 0.0, "Via Verdi", "SS36", "Milano", exit = it) } }
        for (c in cues) {
            for (l in 0..5) for (d in 80..2_050 step 7) VoiceGuide.ahead(c.copy(lights = l), d.toDouble()).plain.let { assertTrue(it, it in recorded) }
            VoiceGuide.immediate(c, null).plain.let { assertTrue(it, it in recorded) }
            for (n in cues) if (n.turn != Turn.ARRIVE) VoiceGuide.immediate(c, n).plain.let { assertTrue(it, it in recorded) }
        }
        for (km in 20..14_000) VoiceGuide.onward(km * 100.0).let { assertTrue(it, it in recorded) }
        for (e in VoiceEvent.entries) VoiceGuide().event(e, 0)?.let { assertTrue(it.words.plain, it.words.plain in recorded) }
        println("${all.size} frasi, ${all.sumOf { it.length }} caratteri")
    }

    @Test fun dueSvolteAttaccateInUnaFrase() {
        val said = drive(listOf(Step(Turn.RIGHT, 400.0), Step(Turn.LEFT, 460.0), Step(Turn.ARRIVE, 1500.0)), 0.0, 1) { 12.0 }
        assertTrue(said.any { it.text == "Gira a destra, poi subito a sinistra." })
        assertTrue(said.any { it.key == "1-1" && it.text == "Gira a sinistra in via Verdi." })
    }

    @Test fun fermiAlSemaforoNonSiRipete() {
        val said = drive(listOf(Step(Turn.RIGHT, 400.0), Step(Turn.ARRIVE, 900.0)), 4.0, 2) { if (it in 330.0..331.0) 0.02 else 12.0 }
        assertEquals(1, said.count { it.key == "1-0" && it.urgent })
        assertEquals(2, said.count { it.key == "1-0" })
    }

    @Test fun ricalcoliDiFilaSiDiconoUnaVolta() {
        val g = VoiceGuide()
        assertNotNull(g.event(VoiceEvent.OFF_ROUTE, 0))
        assertNull(g.event(VoiceEvent.OFF_ROUTE, 5_000))
        assertNotNull(g.event(VoiceEvent.OFF_ROUTE, 60_000))
        // Dopo "strada chiusa" il ricalcolo è già sottinteso.
        assertEquals(VoiceGuide.CLOSED, g.event(VoiceEvent.ROAD_CLOSED, 100_000)!!.words.full)
        assertNull(g.event(VoiceEvent.OFF_ROUTE, 101_000))
    }

    @Test fun autostrada() {
        val c = Cue("1-0", Turn.EXIT_RIGHT, 2000.0, toward = "Cinisello Balsamo;Sesto San Giovanni", fast = true)
        assertEquals("Tra due chilometri, esci a destra verso Cinisello Balsamo e Sesto San Giovanni.", VoiceGuide.ahead(c, 2000.0).full)
        val ring = Cue("1-2", Turn.ROUNDABOUT, 200.0, toward = "MILANO", exit = 3)
        assertEquals("Alla rotonda prendi la terza uscita verso Milano.", VoiceGuide.immediate(ring, null).full)
        val into = Cue("1-1", Turn.SLIGHT_RIGHT, 300.0, "Autostrada Serenissima", "A4", "Venezia;Bologna")
        assertEquals("Tieni la destra sull'autostrada A quattro verso Venezia.", VoiceGuide.immediate(into, null).full)
        val light = Cue("1-2", Turn.LEFT, 300.0, "Via Verdi", lights = 2)
        assertEquals("Al secondo semaforo, gira a sinistra in via Verdi.", VoiceGuide.ahead(light, 300.0).full)
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!ok()) { assertTrue("Tempo scaduto: $what", System.nanoTime() < end); Thread.sleep(2) }
    }

    @Test fun laFraseUrgenteFermaQuellaInCorso() {
        val log = Collections.synchronizedList(ArrayList<String>())
        val started = CountDownLatch(1)
        val q = VoiceQueue<String>({ it.plain }, { s, stop ->
            log += "inizia $s"
            started.countDown()
            if (s == "lunga") { until("la frase lunga si fermi") { stop() }; log += "fermata" }
        }, { 0 })
        q.say(Phrase(Words("lunga"), false, 10))
        assertTrue(started.await(5, TimeUnit.SECONDS))
        q.say(Phrase(Words("gira"), true, 10))
        // Quella normale non scavalca l'urgente che aspetta.
        q.say(Phrase(Words("prosegui"), false, 10))
        until("l'urgente parta") { "inizia gira" in log }
        q.close()
        assertEquals(listOf("inizia lunga", "fermata", "inizia gira"), log.take(3))
    }

    @Test fun laProvaDellaVoceNonDisturbaLeIndicazioni() {
        val log = Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(1)
        val q = VoiceQueue({ it.full }, { s, _ -> log += s; if (s == "indicazione") done.await(2, TimeUnit.SECONDS) }, { 0L })
        q.say(Phrase(Words("indicazione"), false, 100))
        until("l'indicazione") { "indicazione" in log }
        q.sayIfFree(Phrase(Words("prova"), false, 100))
        q.say(Phrase(Words("svolta"), false, 100))
        q.sayIfFree(Phrase(Words("prova"), false, 100))
        done.countDown()
        until("la svolta") { "svolta" in log }
        Thread.sleep(50)
        q.sayIfFree(Phrase(Words("prova"), false, 100))
        until("la prova") { "prova" in log }
        q.close()
        assertEquals(listOf("indicazione", "svolta", "prova"), log)
    }

    /** Errori che non sono di rete: il decodificatore del telefono, il chip della chiave. */
    @Test fun unGuastoInattesoNonFermaINomi() {
        val dir = Files.createTempDirectory("guasto").toFile()
        try {
            var now = 0L
            var broken = true
            val errors = Collections.synchronizedList(ArrayList<Exception>())
            val n = VoiceNames(dir, { "voce" }, { _, _ -> if (broken) throw IllegalStateException("rotto"); byteArrayOf(1) }, { now }, { 0 }, {},
                { throw IllegalArgumentException("suono illeggibile") }, failed = { errors += it })
            val verdi = Words("Gira a destra in via Verdi.", "Gira a destra.")
            n.prepare(listOf(verdi))
            until("il guasto") { errors.size == 1 }
            broken = false
            n.retry()
            until("il nome, anche se il tono non si misura") { n.find(verdi) != null }
            n.close()
            assertEquals(2, errors.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun leFrasiScaduteSiButtanoEUnErroreNonZittisceLaVoce() {
        val log = Collections.synchronizedList(ArrayList<String>())
        val errors = Collections.synchronizedList(ArrayList<Throwable>())
        val q = VoiceQueue<String>({ it.plain }, { s, _ -> if (s == "rotta") throw IOException("file rotto"); log += s }, { 100 }, { errors += it })
        q.say(Phrase(Words("vecchia"), true, 99))
        q.say(Phrase(Words("rotta"), true, 200))
        until("l'errore") { errors.size == 1 }
        q.say(Phrase(Words("buona"), false, 200))
        until("la frase dopo") { "buona" in log }
        q.close()
        assertEquals(listOf("buona"), log)
    }

    @Test fun laFraseCheSembraUnaDomandaSiRifa() {
        val dir = Files.createTempDirectory("tono").toFile()
        try {
            val asked = Collections.synchronizedList(ArrayList<String>())
            // Il primo suono sale tanto, il secondo un po', il terzo di più: resta il secondo. L'altra frase va bene subito.
            val rises = mapOf(1 to 9.0, 2 to 4.0, 3 to 6.0, 4 to 0.5)
            val n = VoiceNames(dir, { "voce" }, { _, text -> asked += text; byteArrayOf(asked.size.toByte()) }, { 0L }, { 0 }, {}, { rises.getValue(it.readBytes()[0].toInt()) })
            val verdi = Words("Gira a destra in via Verdi.", "Gira a destra.")
            val roma = Words("Gira a sinistra in via Roma.", "Gira a sinistra.")
            n.prepare(listOf(verdi, roma))
            until("le due frasi") { n.find(roma) != null }
            n.close()
            assertEquals(listOf(verdi.full, verdi.full, "Gira a destra in via Verdi!", roma.full), asked)
            assertEquals(2, n.find(verdi)!!.readBytes()[0].toInt())
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Un suono con il tono dato, in Hz, momento per momento: una "voce" fatta di denti di sega. */
    private fun hum(rate: Int, seconds: Double, hz: (Double) -> Double): FloatArray {
        var phase = 0.0
        return FloatArray((rate * seconds).toInt()) { i -> phase += hz(i.toDouble() / rate) / rate; (0.5 * (2 * (phase % 1.0) - 1)).toFloat() }
    }

    @Test fun ilFinaleCheSaleSiRiconosce() {
        for (rate in listOf(24_000, 48_000)) {
            // Scende da 240 a 150 Hz; uguale, ma in fondo risale a 300; piatta.
            val down = { t: Double -> 240 - 60 * t }
            assertEquals(0.0, ToneCheck.rise(hum(rate, 1.5, down), rate), 0.01)
            val up = ToneCheck.rise(hum(rate, 1.5) { t -> if (t < 1.2) down(t) else down(1.2) + (t - 1.2) * 450 }, rate)
            assertTrue("$up", up > 6)
            assertTrue(ToneCheck.rise(hum(rate, 1.5) { 200.0 }, rate) < 1)
        }
        assertEquals(0.0, ToneCheck.rise(FloatArray(24_000), 24_000), 0.0)
        assertEquals(0.0, ToneCheck.rise(FloatArray(10), 24_000), 0.0)
    }

    /** Un respiro è un fruscio debole prima della voce: si salta quello, mai la voce. */
    @Test fun ilRespiroPrimaDellaVoceSiSalta() {
        val noise = Random(1)
        for (rate in listOf(24_000, 48_000)) {
            val voice = hum(rate, 1.5) { t -> 240 - 60 * t }
            fun after(seconds: Double) = FloatArray((seconds * rate).toInt()) { (noise.nextFloat() - 0.5f) * 0.06f } + voice
            assertEquals(0.4 - 0.075, ToneCheck.start(after(0.4), rate), 0.02)
            assertEquals("già pronta", 0.0, ToneCheck.start(after(0.1), rate), 0.0)
            assertEquals("troppo tardi per essere un respiro", 0.0, ToneCheck.start(after(1.5), rate), 0.0)
        }
        assertEquals(0.0, ToneCheck.start(FloatArray(24_000), 24_000), 0.0)
        assertEquals(0.0, ToneCheck.start(FloatArray(10), 24_000), 0.0)
    }

    @Test fun ilFileSiAccorciaSenzaRifarlo() {
        val ogg = listOf("src/main/assets", "app/src/main/assets").map { File(it, "voce/silenzio.ogg") }.first { it.exists() }.readBytes()
        fun skipped(b: ByteArray) = (b[38].toInt() and 255) or (b[39].toInt() and 255 shl 8)
        // Con zero secondi non cambia niente: vuol dire che la somma di controllo è fatta come quella di chi ha creato il file.
        assertArrayEquals(ogg, OpusSkip.skip(ogg, 0.0))
        val short = OpusSkip.skip(ogg, 0.25)
        assertEquals(skipped(ogg) + 12_000, skipped(short))
        assertEquals("cambiano solo il salto e la somma", emptyList<Int>(), ogg.indices.filter { ogg[it] != short[it] } - (22..25) - (38..39))
        assertThrows(IOException::class.java) { OpusSkip.skip(byteArrayOf(1, 2), 0.1) }

        val dir = Files.createTempDirectory("respiro").toFile()
        try {
            val errors = Collections.synchronizedList(ArrayList<Exception>())
            var broken = false
            // Il lettore del telefono: la frase dura due secondi, meno quello che il file dice di saltare.
            var reader = { f: File -> 2 - skipped(f.readBytes()) / 48_000.0 }
            val n = VoiceNames(dir, { "voce" }, { _, _ -> ogg }, { 0L }, { 0 }, {}, start = { if (broken) throw IllegalStateException("rotto") else 0.25 },
                length = { reader(it) }, failed = { errors += it })
            val verdi = Words("Gira a destra in via Verdi.", "Gira a destra.")
            val roma = Words("Gira a destra in via Roma.", "Gira a destra.")
            n.prepare(listOf(verdi))
            until("la frase accorciata") { n.find(verdi) != null }
            assertArrayEquals(short, n.find(verdi)!!.readBytes())
            broken = true
            n.prepare(listOf(roma))
            until("la frase com'era, se il taglio non riesce") { n.find(roma) != null }
            assertArrayEquals(ogg, n.find(roma)!!.readBytes())
            assertEquals(1, errors.size)
            broken = false
            // Un telefono che ignora il salto, e uno che il file accorciato non lo legge proprio.
            val odd = listOf<(File) -> Double>({ 2.0 }, { f -> if (f.readBytes().contentEquals(ogg)) 2.0 else throw IOException("non si legge") })
            for ((i, r) in odd.withIndex()) {
                reader = r
                val w = Words("Gira a destra in via Milano $i.", "Gira a destra.")
                n.prepare(listOf(w))
                until("la frase intera, se accorciata non si legge") { n.find(w) != null }
                assertArrayEquals(ogg, n.find(w)!!.readBytes())
            }
            assertTrue("${errors[1]}", errors[1] is VoiceNames.NotShortened)
            assertEquals(3, errors.size)
            n.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun lOttavaUscita() {
        assertEquals("Alla rotonda prendi l'ottava uscita.", VoiceGuide.immediate(Cue("k", Turn.ROUNDABOUT, 0.0, exit = 8), null).plain)
        assertEquals("Alla rotonda prendi la settima uscita.", VoiceGuide.immediate(Cue("k", Turn.ROUNDABOUT, 0.0, exit = 7), null).plain)
    }

    @Test fun iNomiSiCreanoUnaVoltaESenzaReteSiAspetta() {
        val dir = Files.createTempDirectory("nomi").toFile()
        try {
            var now = 0L
            var online = false
            var month = 0
            val asked = Collections.synchronizedList(ArrayList<String>())
            fun names() = VoiceNames(dir, { "voce" }, { _, text -> asked += text; if (!online) throw IOException("niente rete"); byteArrayOf(1, 2) }, { now }, { month }, { month += it })
            val verdi = Words("Gira a destra in via Verdi.", "Gira a destra.")
            val roma = Words("Gira a sinistra in via Roma.", "Gira a sinistra.")
            val n = names()
            n.prepare(listOf(Words("Ricalcolo."), verdi, roma, verdi))
            until("la prima richiesta") { asked.size == 1 }
            assertNull(n.find(verdi))
            Thread.sleep(50)
            assertEquals("senza rete non deve insistere", 1, asked.size)
            online = true
            n.retry()
            until("i due nomi") { n.find(verdi) != null && n.find(roma) != null }
            n.close()
            assertEquals(listOf(verdi.full, verdi.full, roma.full), asked)
            // Una frase senza nomi è già registrata: non si chiede mai.
            assertNull(n.find(Words("Ricalcolo.")))
            // Al viaggio dopo i file ci sono già; finiti i caratteri gratis non si chiede altro.
            month = VoiceNames.MONTH_CHARS
            val again = names()
            again.prepare(listOf(verdi, Words("Gira a destra in via Nuova.", "Gira a destra.")))
            Thread.sleep(50)
            assertNotNull(again.find(verdi))
            assertEquals(3, asked.size)
            again.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
