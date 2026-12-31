package it.minimapnav

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.Deflater
import kotlin.math.PI
import kotlin.random.Random

/**
 * I messaggi per il display, byte per byte. Gli stessi esempi, scritti in firmware/prove/esempi.tsv, li legge anche il firmware (firmware/prove/messaggi.cpp):
 * accanto ai byte c'è scritto a parole che cosa ci deve trovare. Per riscrivere il file dopo una modifica voluta: SCRIVI_ESEMPI=1.
 */
class DisplayMessagesTest {
    private class Example(val name: String, val bytes: ByteArray, val text: String)

    private val file = listOf("firmware/prove/esempi.tsv", "../firmware/prove/esempi.tsv").map(::File).firstOrNull { it.parentFile.exists() } ?: File("firmware/prove/esempi.tsv")
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun point(x: Long, y: Long) = DisplayPoint(x, y)

    private fun examples(): List<Example> {
        val out = ArrayList<Example>()
        fun add(name: String, bytes: ByteArray, text: String) { out.add(Example(name, bytes, text)) }

        add("saluto", DisplayMessages.hello(0xCAFEBABEL, 150, "0.7"), "SALUTO 1.0 sessione 3405691582 ritardo 150 app '0.7'")

        val wide = listOf(1.5, 1.75, 2.25, 6.1, 14.63, 19.8, 24.0)
        val passes = listOf(
            DisplayStyle.Pass(3, DisplayStyle.Kind.FILL, 0xFF34503A.toInt(), 1.0),
            DisplayStyle.Pass(4, DisplayStyle.Kind.LINE, 0xFF868D94.toInt(), 0.5, wide, true, DisplayStyle.Join.ROUND, minZoom = 13.5, ahead = true),
            DisplayStyle.Pass(5, DisplayStyle.Kind.LINE, 0xFF000001.toInt(), 1.0, List(7) { 2.0 }, false, DisplayStyle.Join.BEVEL),
            DisplayStyle.Pass(0, DisplayStyle.Kind.VEIL, 0xFF05070A.toInt(), 0.4),
            DisplayStyle.Pass(6, DisplayStyle.Kind.ICON, 0, 1.0, size = 0.6, yields = true),
            DisplayStyle.Pass(7, DisplayStyle.Kind.TEXT, 0xFFEEF0F3.toInt(), 0.75, size = 13.0, halo = 0xFF1F2327.toInt(), haloWidth = 1.8))
        val (hash, style) = DisplayMessages.style(0xFF3F464E.toInt(), passes, 360.0 to 500.25, 1)
        add("stile", style, "STILE ${"%016x".format(hash)} pixel/dp 1.8750 sfondo #3f464e auto 360,500.25 simbolo 1" +
            " | tabella 1.5 1.75 2.25 6.10156 14.6289 19.8008 24 | tabella 2 2 2 2 2 2 2" +
            " | classe 3 riempi #34503a/255 da zoom 8 | classe 4 traccia #868d94/128 da zoom 13.5 tabella 0 angoli tondi estremi tondi solo davanti" +
            " | classe 5 traccia #000001/255 da zoom 8 tabella 1 angoli tagliati | classe 0 velo #05070a/102 da zoom 8" +
            " | classe 6 simboli #000000/255 da zoom 8 grande 0.601562 cede | classe 7 scritte #eef0f3/191 da zoom 8 alte 13 bordo #1f2327 1.8125 carattere 1")

        add("simbolo", DisplayMessages.symbol(300, DisplaySymbol(24.0, listOf(
            DisplaySymbol.Area(listOf(listOf(-0.5 to -0.5, 0.5 to -0.5, 0.5 to 0.5, -0.5 to 0.5), listOf(-0.25 to -0.25, -0.25 to 0.25, 0.25 to 0.0)), 0xFFF0821E.toInt()),
            DisplaySymbol.Line(listOf(-0.25 to 0.0, 0.25 to 0.125), 0.0625, 0x80FFFFFF.toInt(), caps = true, tinted = true),
            DisplaySymbol.Letter("Pè", 0.0, 0.25, 0.75, DisplayFont.Face.BOLD, 0xFFFFFFFF.toInt())))),
            "SIMBOLO 300 lato 24 | area #f0821e/255 (-0.500,-0.500;0.500,-0.500;0.500,0.500;-0.500,0.500;) (-0.250,-0.250;-0.250,0.250;0.250,0.000;)" +
            " | linea #ffffff/128 tonda tinta 0.062 (-0.250,0.000;0.250,0.125;) | lettera #ffffff/255 0.750 carattere 2 'Pè' (0.000,0.250;)")

        add("scena", DisplayMessages.scene(513, 15.5, 2, 0x0123456789ABCDEFL, point(2255000000, 1537000000), 412.5, listOf(-1L to true, 5L to false)),
            "SCENA 513 zoom 15.500 percorso 2 stile 0123456789abcdef centro 2255000000,1537000000 raggio 412.5 ffffffffffffffff! 0000000000000005")

        // Le forme, tutte e sette. La precisione 4 arrotonda a multipli di 16.
        val o = point(2255000000, 1537000000)
        fun p(x: Int, y: Int) = point(o.x + x, o.y + y)
        val shapes = listOf(
            DisplayShape.Line(9, listOf(p(0, 0), p(160, -320), p(-1600, 7))) to 4,
            DisplayShape.Line(9, listOf(p(32, 32), p(48, 9))) to 4,
            DisplayShape.Area(10, listOf(listOf(p(0, 0), p(640, 0), p(640, 640)), listOf(p(128, 64), p(192, 192), p(256, 192)))) to 5,
            DisplayShape.Icon(11, p(-5, 5), 4, 20, 90.0) to 0,
            DisplayShape.Measured(12, listOf(p(0, 0), p(1600, 0)), listOf(400.0, 415.3)) to 4,
            DisplayShape.Ribbon(13, listOf(p(0, 0), p(0, 1600)), listOf(3.5, 0.0), listOf(1.2, 300.0)) to 4,
            DisplayShape.Label(14, p(100000, -100000), 200, "Via Niccolò Copernico") to 0,
            DisplayShape.Tall(15, listOf(listOf(p(0, 0), p(320, 0), p(320, 320))), 25.4) to 5)
        val content = DisplayMessages.pieceContent(o, shapes)
        val name = DisplayBytes.fnv64(content)
        val told = "PEZZO ${"%016x".format(name)} origine 2255000000,1537000000 | classe 9 linea (0,0;160,-320;-1600,0;) | classe 9 linea (32,32;48,16;)" +
            " | classe 10 area (0,0;640,0;640,640;) (128,64;192,192;256,192;) | classe 11 simbolo 4 angolo 90.0 priorità 20 (-5,5;)" +
            " | classe 12 misurata (0,0@400.0;1600,0@415.3;) | classe 13 nastro (0,0<3.5>1.2;0,1600<0.0>300.0;)" +
            " | classe 14 scritta 'Via Niccolò Copernico' priorità 200 (100000,-100000;) | classe 15 alta 25.4 m (0,0;320,0;320,320;)"
        add("pezzo", DisplayBytes(200).u8(5).u64(name).u8(0).u16(content.size).bytes(content).done(), told)
        // Compresso, e grande abbastanza da usare tutto quello che la compressione sa fare.
        val random = Random(7)
        val many = List(700) { i -> DisplayShape.Line(i % 5, List(6) { k -> p(i * 160 + k * 320, if (i < 500) (i % 7) * 1600 else random.nextInt(-90000, 90000)) }) to 4 }
        val big = DisplayMessages.pieceContent(o, many)
        val packed = DisplayMessages.piece(DisplayBytes.fnv64(big), big)
        assertEquals("il pezzo grande è compresso", 1, packed[9].toInt())
        add("pezzo-compresso", packed, "PEZZO ${"%016x".format(DisplayBytes.fnv64(big))} origine 2255000000,1537000000" +
            many.groupBy { it.first.cls }.values.flatten().joinToString("") { (s, _) -> (s as DisplayShape.Line).let { l -> " | classe ${l.cls} linea (" +
                l.points.joinToString("") { q -> "${Math.floorDiv(q.x - o.x + 8, 16) * 16},${Math.floorDiv(q.y - o.y + 8, 16) * 16};" } + ")" } })

        // La compressione ha tre forme: senza comprimere, con la tabella fissa e con la sua. Il display le apre con codice suo.
        for ((how, level, strategy) in listOf(Triple("intero", Deflater.NO_COMPRESSION, Deflater.DEFAULT_STRATEGY), Triple("fisso", Deflater.BEST_COMPRESSION, Deflater.DEFAULT_STRATEGY),
            Triple("senza-ripetizioni", Deflater.BEST_SPEED, Deflater.HUFFMAN_ONLY))) {
            val d = Deflater(level, true)
            d.setStrategy(strategy)
            d.setInput(content)
            d.finish()
            val buffer = ByteArray(1000)
            var n = 0
            while (!d.finished()) n += d.deflate(buffer, n, buffer.size - n)
            d.end()
            add("pezzo-$how", DisplayBytes(200).u8(5).u64(name).u8(1).u16(content.size).bytes(buffer, 0, n).done(), told)
        }

        add("posizione", DisplayMessages.pose(DisplayPose(123456, LL(45.0, 9.0), PI / 2, 16.25, 13.89, 3, 1234.5, 5234.5, estimated = true, simulated = true, brightness = 80), 513, 0xBEEF),
            "POSIZIONE valida stimata simulata t 123456 in 2254857830,1545007269 direzione 90.00 zoom 16.250 velocità 13.89 percorso 3 fatti 1234.5 colorata 5234.5 inclinata 0 scena 513 interfaccia beef luce 80")
        add("posizione-ferma", DisplayMessages.pose(DisplayPose(0, LL(45.0, 9.0), -PI / 2, 14.01, 0.0, valid = false, paused = true, pitch = 45), 0, 0xFFFF),
            "POSIZIONE ferma t 0 in 2254857830,1545007269 direzione 270.00 zoom 14.010 velocità 0.00 percorso 0 fatti 0.0 colorata 0.0 inclinata 45 scena 0 interfaccia ffff luce 255")

        val white = -1
        add("gruppo", DisplayMessages.group(DisplayGroup(2, listOf(
            DisplayElement.Box(100.25, 20.0, 300.0, 70.0, 19.5, 0x94090B0F.toInt(), 1.5, white),
            DisplayElement.Text(360.0, 65.5, "2ª uscita · Via Roma", 30.0, DisplayFont.Face.MEDIUM, 0xFFEEF0F3.toInt(), 1, 446.0, 3.5, 0xE0090B0F.toInt()),
            DisplayElement.Icon(33, 129.0, 48.0, 43.0, white, 45.0),
            DisplayElement.Line(listOf(236.0 to 670.0, 460.0 to 670.0, -5.0 to 0.25), 7.0, 0xFF5CBF4A.toInt()),
            DisplayElement.Arc(360.0, 360.0, 345.0, 123.5, -62.0, 11.0, 0x33FFFFFF),
            DisplayElement.Touch(109.0, 368.0, 132.0, 168.0, 1, 0xFFFFFFFFL),
            DisplayElement.Free(0.0, 0.0, 15.0, 15.0)), guidance = true, untilM = 1300.5, route = 3, seconds = 12.0)),
            "GRUPPO 2 guida durata 12.0 fino a 1300.5 percorso 3 | riquadro 100.25,20 300x70 raggio 19.5 #090b0f/148 bordo 1.5 #ffffff/255" +
            " | testo 360,65.5 lato 1 carattere 1 alto 30 largo 446 #eef0f3/255 bordo 3.5 #090b0f/224 '2ª uscita · Via Roma' | simbolo 33 129,48 grande 43 angolo 45.00 #ffffff/255" +
            " | linea 7 tonda #5cbf4a/255 236,670 460,670 -5,0.25 | arco 360,360 raggio 345 da 123.5 per -62 spesso 11 tondo #ffffff/51" +
            " | tasto 109,368 132x168 azione 1 gettone 4294967295 | libera 0,0 15x15")
        add("gruppo-vuoto", DisplayMessages.group(DisplayGroup(9, emptyList())), "GRUPPO 9 durata 0.0 fino a 0.0 percorso 0")
        add("esito", DisplayMessages.touchResult(7, 2), "ESITO 7 2")
        add("verso", DisplayMessages.turn(2), "VERSO 1")
        add("verso-quarto", DisplayMessages.turn(1), "VERSO 2")
        val sha = ByteArray(32) { it.toByte() }
        add("firmware-inizio", DisplayMessages.updateBegin(1, 1234567, sha, "1.3.0"), "FIRMWARE INIZIO parte 1 lungo 1234567 sha 00..1f versione '1.3.0'")
        add("firmware-blocco", DisplayMessages.updateBlock(8, ByteArray(20) { it.toByte() }, 12), "FIRMWARE BLOCCO 8 lungo 12")
        add("firmware-fine", DisplayMessages.updateEnd(), "FIRMWARE FINE")
        add("firmware-annulla", DisplayMessages.updateCancel(), "FIRMWARE ANNULLA")
        return out
    }

    /** I messaggi del display, scritti qui a mano dal documento: il firmware deve fare gli stessi byte. */
    private val fromDisplay = listOf(
        Triple("display-saluto", "810100efbeadde0f000000d002d00200200000400000802d010" + "5312e322e3305332e312e30",
            FromDisplay.Hello(1, 0, 0xDEADBEEFL, 15, 720, 720, 8192, 4194304, 32768, 301, "1.2.3", "3.1.0")),
        Triple("display-mancanti", "8201020a000901", FromDisplay.Missing(513, listOf(true, false, false, true, false, false, false, false, true, false))),
        Triple("display-ricevuti", "8300286bee", FromDisplay.Received(4000000000)),
        Triple("display-tocco", "8407000104030201", FromDisplay.Touch(7, 1, 0x01020304)),
        Triple("display-mostrata", "850102", FromDisplay.Shown(513)),
        Triple("display-perso", "860203", FromDisplay.Lost(2, 3)),
        Triple("display-stato", "8701021cfb3930000003008051010001", FromDisplay.Status(513, 28, -5, 12345, 3, 86400, 2)),
        Triple("display-firmware", "a001030000010006", FromDisplay.Update(1, 3, 65536, 6)))

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun gliEsempiSonoSempreGliStessi() {
        val now = examples().map { "${it.name}\t${hex(it.bytes)}\t${it.text}" } + fromDisplay.map { (n, h, m) -> "$n\t$h\t$m" }
        if (System.getenv("SCRIVI_ESEMPI") != null) file.writeText("# nome, byte, che cosa dicono. Scritto da DisplayMessagesTest.\n" + now.joinToString("\n") + "\n")
        val saved = file.readLines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(now.size, saved.size)
        for ((a, b) in now.zip(saved)) assertEquals(a, b)
    }

    @Test fun siLeggonoIMessaggiDelDisplay() {
        for ((name, hex, m) in fromDisplay) {
            assertEquals(name, m, FromDisplay.read(bytes(hex)))
            // Un firmware di prima, che non si può girare.
            if (m is FromDisplay.Status) assertEquals(m.copy(turn = null), FromDisplay.read(bytes(hex.dropLast(2))))
            // Un campo in più in fondo, da un firmware più nuovo, non dà fastidio.
            assertEquals(name, m, FromDisplay.read(bytes(hex) + 1 + 2))
            // Troncato non dà mai valori inventati.
            for (n in 0 until bytes(hex).size - (if (m is FromDisplay.Status) 1 else 0)) assertNull("$name tagliato a $n", FromDisplay.read(bytes(hex).copyOf(n)))
        }
        assertNull(FromDisplay.read(bytes("99010203")))
    }

    @Test fun messaggiACasoNonFannoDanni() {
        val r = Random(3)
        repeat(100_000) {
            val m = r.nextBytes(r.nextInt(0, 60))
            if (m.isNotEmpty() && r.nextBoolean()) m[0] = (0x81 + r.nextInt(8)).toByte()
            FromDisplay.read(m)
        }
    }

    @Test fun conti() {
        assertEquals(0x29B1, DisplayBytes.crc16("123456789".toByteArray()))
        assertEquals("af63dc4c8601ec8c", "%016x".format(DisplayBytes.fnv64("a".toByteArray())))
        assertEquals("cbf29ce484222325", "%016x".format(DisplayBytes.fnv64(ByteArray(0))))
        assertArrayEquals(bytes("00017f8001ffffffff0f"), DisplayBytes().varint(0).varint(1).varint(127).varint(128).varint(-1).done())
        assertArrayEquals(bytes("00010203"), DisplayBytes().svarint(0).svarint(-1).svarint(1).svarint(-2).done())
        // Un testo troppo lungo si taglia prima di una lettera accentata, non a metà.
        val long = DisplayBytes().text("x".repeat(254) + "è").done()
        assertEquals(254, long[0].toInt() and 255)
        assertEquals(255, long.size)
        // Il polo e la linea del cambio di data non mandano i conti fuori dai 32 bit.
        for (p in listOf(LL(90.0, 180.0), LL(-90.0, -180.0), LL(0.0, 179.9999999))) DisplayPoint.of(p).let { assertTrue(it.x in 0..0xFFFFFFFFL && it.y in 0..0xFFFFFFFFL) }
    }
}
