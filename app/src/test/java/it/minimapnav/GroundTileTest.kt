package it.minimapnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Acqua e verde letti da un riquadro fatto a mano, nel formato delle mappe. */
class GroundTileTest {
    private fun varint(v: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var x = v
        while (x >= 128) { out.write(x and 127 or 128); x = x ushr 7 }
        return out.apply { write(x) }.toByteArray()
    }
    private fun message(field: Int, content: ByteArray) = varint(field shl 3 or 2) + varint(content.size) + content
    private fun number(field: Int, v: Int) = varint(field shl 3) + varint(v)
    private fun text(field: Int, s: String) = message(field, s.toByteArray())
    private fun zigzag(v: Int) = varint(v shl 1 xor (v shr 31))

    /** I contorni [rings], uno dopo l'altro: ogni punto è uno spostamento da quello prima. */
    private fun shape(close: Boolean, vararg rings: List<Pair<Int, Int>>): ByteArray {
        var out = ByteArray(0)
        var x = 0
        var y = 0
        for (r in rings) {
            for ((i, p) in r.withIndex()) {
                if (i == 0) out += varint(1 shl 3 or 1)
                if (i == 1) out += varint(r.size - 1 shl 3 or 2)
                out += zigzag(p.first - x) + zigzag(p.second - y)
                x = p.first
                y = p.second
            }
            if (close) out += varint(1 shl 3 or 7)
        }
        return out
    }
    private fun square(x: Int, y: Int, side: Int) = listOf(x to y, x + side to y, x + side to y + side, x to y + side)
    private fun feature(kind: Int, shape: ByteArray, cls: Int? = null) = message(2, (if (cls == null) ByteArray(0) else message(2, varint(0) + varint(cls))) + number(3, kind) + message(4, shape))
    private fun layer(name: String, vararg parts: ByteArray) = message(3, number(15, 2) + text(1, name) + parts.fold(ByteArray(0)) { a, b -> a + b } + number(5, 4096))

    @Test fun acquaVerdeEFiumi() {
        val lake = shape(true, square(0, 0, 1000), square(200, 200, 300).reversed(), square(2000, 2000, 500))
        val data = layer("water", feature(3, lake)) +
            layer("waterway", feature(2, shape(false, listOf(0 to 0, 4096 to 4096)))) +
            layer("landcover", feature(3, shape(true, square(0, 0, 100)), 0), feature(3, shape(true, square(0, 0, 100)), 1), text(3, "class"), message(4, text(1, "grass")), message(4, text(1, "ice"))) +
            layer("transportation", feature(2, shape(false, listOf(0 to 0, 9 to 9))))
        val g = GroundTile.read(data, 8611, 5862)
        assertEquals("un lago con un'isola e uno senza", listOf(2, 1), g.water.map { it.size })
        assertEquals(1, g.rivers.size)
        assertEquals("il ghiaccio non è verde", 1, g.greens.size)
        assertEquals(0, g.parks.size)
        // Dall'angolo in alto a sinistra a quello in basso a destra: dove comincia il riquadro di fianco e sotto.
        val square = RoadTile.Square(8611, 5862)
        val (a, b) = g.rivers[0]
        assertEquals(square.west, a.lon, 1e-9)
        assertEquals(square.north, a.lat, 1e-9)
        assertEquals(square.east, b.lon, 1e-9)
        assertEquals(square.south, b.lat, 1e-9)
    }

    @Test fun riquadroVuoto() = assertTrue(GroundTile.read(ByteArray(0), 1, 1).water.isEmpty())
}
