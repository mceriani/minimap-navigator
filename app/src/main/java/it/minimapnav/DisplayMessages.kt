package it.minimapnav

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/** Un punto della mappa come lo vuole il display: la Terra in Web Mercator è un quadrato di 2^32 unità per lato. */
data class DisplayPoint(val x: Long, val y: Long) {
    companion object {
        const val WORLD = 4294967296.0

        fun of(p: LL): DisplayPoint {
            val lat = Math.toRadians(p.lat.coerceIn(-85.0, 85.0))
            return DisplayPoint(floor((p.lon + 180) / 360 * WORLD).toLong() and 0xFFFFFFFFL,
                floor((1 - ln(tan(lat) + 1 / cos(lat)) / PI) / 2 * WORLD).toLong().coerceIn(0, 0xFFFFFFFFL))
        }

        /** Quante unità ci sono in un metro. */
        fun unitsPerMeter(lat: Double) = WORLD / 40_075_016.686 / cos(Math.toRadians(lat))
    }
}

/** Un disegno piccolo mandato una volta sola e poi mostrato per numero: icone, frecce delle svolte, l'auto. Lo zero è al centro, il lato vale 1. */
class DisplaySymbol(val side: Double, val parts: List<Part>) {
    sealed class Part(val color: Int, val tinted: Boolean)
    /** Contorni in senso orario pieni, al contrario buchi. [tinted]: il colore lo decide chi mostra il simbolo. */
    class Area(val rings: List<List<Pair<Double, Double>>>, color: Int, tinted: Boolean = false) : Part(color, tinted)
    class Line(val points: List<Pair<Double, Double>>, val width: Double, color: Int, val caps: Boolean = true, tinted: Boolean = false) : Part(color, tinted)
    class Letter(val text: String, val x: Double, val y: Double, val height: Double, val face: DisplayFont.Face, color: Int, tinted: Boolean = false) : Part(color, tinted)

    companion object {
        /** Un rettangolo con gli angoli tondi, dato con lo zero al centro. */
        fun roundRect(x0: Double, y0: Double, x1: Double, y1: Double, r: Double): List<Pair<Double, Double>> {
            if (r <= 0) return listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1)
            return listOf(Triple(x1 - r, y0 + r, -90), Triple(x1 - r, y1 - r, 0), Triple(x0 + r, y1 - r, 90), Triple(x0 + r, y0 + r, 180)).flatMap { (cx, cy, from) ->
                (0..6).map { i -> Math.toRadians(from + i * 15.0).let { a -> cx + r * cos(a) to cy + r * sin(a) } }
            }
        }

        fun circle(cx: Double, cy: Double, r: Double): List<Pair<Double, Double>> =
            (0 until 24).map { i -> Math.toRadians(i * 15.0).let { a -> cx + r * cos(a) to cy + r * sin(a) } }
    }
}

/** Un elemento dell'interfaccia. Le misure sono in punti di un cerchio di 720. I colori hanno la loro opacità. */
sealed class DisplayElement {
    data class Box(val x: Double, val y: Double, val w: Double, val h: Double, val radius: Double, val color: Int, val border: Double = 0.0, val borderColor: Int = 0) : DisplayElement()
    /** [align]: 0 comincia in x, 1 è centrato, 2 finisce in x. [maxWidth]: 0 = nessuna. */
    data class Text(val x: Double, val y: Double, val text: String, val size: Double, val face: DisplayFont.Face, val color: Int, val align: Int = 1, val maxWidth: Double = 0.0,
                    val border: Double = 0.0, val borderColor: Int = 0) : DisplayElement()
    data class Icon(val symbol: Int, val x: Double, val y: Double, val side: Double, val color: Int = 0, val angle: Double = 0.0) : DisplayElement()
    data class Line(val points: List<Pair<Double, Double>>, val width: Double, val color: Int, val caps: Boolean = true) : DisplayElement()
    /** Gradi, 0 = destra e poi in basso. */
    data class Arc(val x: Double, val y: Double, val radius: Double, val start: Double, val sweep: Double, val width: Double, val color: Int, val caps: Boolean = true) : DisplayElement()
    data class Touch(val x: Double, val y: Double, val w: Double, val h: Double, val action: Int, val token: Long) : DisplayElement()
    data class Free(val x: Double, val y: Double, val w: Double, val h: Double) : DisplayElement()
}

/** Un gruppo dell'interfaccia. [guidance]: dipende da dove si è. [untilM]: il metro del percorso oltre il quale non vale più, 0 = sempre. */
data class DisplayGroup(val number: Int, val elements: List<DisplayElement>, val guidance: Boolean = false, val untilM: Double = 0.0, val route: Int = 0, val seconds: Double = 0.0)

/** Dov'è l'auto. [timeMs] dall'inizio della sessione. [heading] in radianti, 0 = nord, in senso orario. */
data class DisplayPose(val timeMs: Long, val at: LL, val heading: Double, val zoom: Double, val speed: Double, val route: Int = 0, val doneM: Double = 0.0, val colouredM: Double = 0.0,
                       val valid: Boolean = true, val estimated: Boolean = false, val simulated: Boolean = false, val paused: Boolean = false, val pitch: Int = 0,
                       /** Da 0 a 100, o null se la decide il display. */
                       val brightness: Int? = null)

/** Una forma di un pezzo di mappa, già nelle unità del display. */
sealed class DisplayShape {
    abstract val cls: Int
    class Line(override val cls: Int, val points: List<DisplayPoint>) : DisplayShape()
    class Area(override val cls: Int, val rings: List<List<DisplayPoint>>) : DisplayShape()
    /** [priority]: 0 tiene il posto prima di tutti. [angle] in gradi. */
    class Icon(override val cls: Int, val at: DisplayPoint, val symbol: Int, val priority: Int, val angle: Double = 0.0) : DisplayShape()
    /** Una linea con i metri dall'inizio del percorso di ogni punto. */
    class Measured(override val cls: Int, val points: List<DisplayPoint>, val meters: List<Double>) : DisplayShape()
    /** Larga, a sinistra e a destra di ogni punto, tanti metri. */
    class Ribbon(override val cls: Int, val points: List<DisplayPoint>, val left: List<Double>, val right: List<Double>) : DisplayShape()
    class Label(override val cls: Int, val at: DisplayPoint, val priority: Int, val text: String) : DisplayShape()
    class Tall(override val cls: Int, val rings: List<List<DisplayPoint>>, val heightM: Double) : DisplayShape()
}

/** Quello che dice il display. */
sealed class FromDisplay {
    data class Hello(val major: Int, val minor: Int, val boot: Long, val capabilities: Long, val width: Int, val height: Int, val window: Int, val pieceMemory: Long, val longestPiece: Int,
                     val chipRevision: Int, val p4: String, val c6: String) : FromDisplay() {
        val pitch get() = capabilities and 1 != 0L
        val tall get() = capabilities and 2 != 0L
        val ribbons get() = capabilities and 4 != 0L
        /** Se si può aggiornare quella parte: 0 il P4, 1 il C6. */
        /** L'immagine si gira anche di un quarto. Prima della 0.1.4 solo di mezzo giro. */
        val quarters get() = capabilities and 32 != 0L
        fun updates(part: Int) = capabilities shr (3 + part) and 1 != 0L
    }
    data class Missing(val scene: Int, val pieces: List<Boolean>) : FromDisplay()
    data class Received(val position: Long) : FromDisplay()
    data class Touch(val number: Int, val action: Int, val token: Long) : FromDisplay()
    data class Shown(val scene: Int) : FromDisplay()
    data class Lost(val channel: Int, val reason: Int) : FromDisplay()
    data class Status(val scene: Int, val framesPerSecond: Int, val celsius: Int, val freeKb: Long, val errors: Int, val seconds: Long,
                      /** Di quanti quarti di giro in senso orario è girata l'immagine, da 0 a 3; null se quel firmware non la sa girare. */
                      val turn: Int? = null) : FromDisplay()
    data class Update(val part: Int, val state: Int, val written: Long, val error: Int) : FromDisplay()

    companion object {
        // Motivi di [Lost] che chiedono qualcosa di preciso.
        const val WRONG_GROUPS = 5
        const val WRONG_SCENE = 6
        const val NO_MEMORY = 7
        const val UNKNOWN = 8
        // Stati di [Update].
        const val UPDATE_READY = 0
        const val UPDATE_GOING = 1
        const val UPDATE_DONE = 2
        const val UPDATE_FAILED = 3

        /** null se il messaggio è rotto o di un tipo che questa versione non conosce. */
        fun read(m: ByteArray): FromDisplay? {
            if (m.isEmpty()) return null
            val r = DisplayReader(m, 1)
            val out = when (m[0].toInt() and 0xFF) {
                0x81 -> Hello(r.u8(), r.u8(), r.u32(), r.u32(), r.u16(), r.u16(), r.u16(), r.u32(), r.u16(), r.u16(), r.text(), r.text())
                0x82 -> {
                    val scene = r.u16()
                    val n = r.u16()
                    if ((n + 7) / 8 > r.left) return null
                    val bits = List((n + 7) / 8) { r.u8() }
                    Missing(scene, List(n) { bits[it / 8] shr (it % 8) and 1 == 1 })
                }
                0x83 -> Received(r.u32())
                0x84 -> Touch(r.u16(), r.u8(), r.u32())
                0x85 -> Shown(r.u16())
                0x86 -> Lost(r.u8(), r.u8())
                0x87 -> Status(r.u16(), r.u8(), r.u8().toByte().toInt(), r.u32(), r.u16(), r.u32(), if (r.left > 0) DisplayMessages.verse(r.u8()) else null)
                0xA0 -> Update(r.u8(), r.u8(), r.u32(), r.u8())
                else -> return null
            }
            return if (r.bad) null else out
        }
    }
}

/** I messaggi dell'app, pronti con il tipo davanti e senza CRC, come li descrive firmware/PROTOCOLLO.md. */
object DisplayMessages {
    const val MAJOR = 1
    const val MINOR = 0
    /** Quanti pixel ci sono in un dp: il raggio della vista tonda nell'app è 192 dp, sul display 360 pixel. */
    const val PIXELS_PER_DP = 360.0 / 192

    fun hello(session: Long, delayMs: Int, app: String) = start(0x01).u8(MAJOR).u8(MINOR).u32(session).u16(delayMs).text(app).done()

    /** Lo stile e la sua impronta, che le scene citano. */
    fun style(background: Int, passes: List<DisplayStyle.Pass>, car: Pair<Double, Double>, carSymbol: Int): Pair<Long, ByteArray> {
        val tables = passes.filter { it.kind == DisplayStyle.Kind.LINE }.map { it.widths }.distinct()
        require(tables.size < 256) { "troppe larghezze: ${tables.size}" }
        val b = DisplayBytes(4096).u16((PIXELS_PER_DP * 256).roundToInt()).rgb(background).i16(quarter(car.first)).i16(quarter(car.second)).u16(carSymbol)
        b.u8(tables.size).u8(14)
        for (t in tables) for (w in t) b.u16((w * 256).roundToInt().coerceIn(0, 65535))
        b.u16(passes.size)
        for (p in passes) {
            val e = DisplayBytes(24).u8(p.cls).u8(p.kind.ordinal).u8((if (p.caps) 1 else 0) or (p.join.ordinal shl 1) or (if (p.ahead) 8 else 0) or (if (p.yields) 16 else 0))
            e.rgb(p.color).u8((p.opacity * 255).roundToInt()).u8(((p.minZoom - 8) * 16).roundToInt().coerceIn(0, 255)).u8(255)
            when (p.kind) {
                DisplayStyle.Kind.LINE -> e.u8(tables.indexOf(p.widths))
                DisplayStyle.Kind.ICON -> e.u16((p.size * 256).roundToInt())
                DisplayStyle.Kind.TEXT -> e.u16((p.size * 16).roundToInt()).rgb(p.halo).u8((p.haloWidth * 16).roundToInt()).u8(DisplayFont.Face.MEDIUM.ordinal)
                else -> {}
            }
            b.u8(e.size).bytes(e.done())
        }
        val content = b.done()
        val hash = DisplayBytes.fnv64(content)
        return hash to start(0x02).u64(hash).bytes(content).done()
    }

    fun symbol(number: Int, s: DisplaySymbol): ByteArray {
        val b = start(0x03).u16(number).u16((s.side * 16).roundToInt()).u8(s.parts.size)
        fun unit(v: Double) = (v * 1024).roundToInt()
        for (p in s.parts) {
            val e = DisplayBytes()
            e.u8(when (p) { is DisplaySymbol.Area -> 0; is DisplaySymbol.Line -> 1; is DisplaySymbol.Letter -> 2 }).color(p.color)
            e.u8((if (p is DisplaySymbol.Line && p.caps) 1 else 0) or (if (p.tinted) 2 else 0))
            var x = 0
            var y = 0
            fun points(l: List<Pair<Double, Double>>) {
                e.varint(l.size)
                for ((px, py) in l) {
                    e.svarint(unit(px) - x).svarint(unit(py) - y)
                    x = unit(px)
                    y = unit(py)
                }
            }
            when (p) {
                is DisplaySymbol.Area -> { e.varint(p.rings.size); p.rings.forEach(::points) }
                is DisplaySymbol.Line -> { e.u16(unit(p.width)); points(p.points) }
                is DisplaySymbol.Letter -> e.u16(unit(p.height)).i16(unit(p.x)).i16(unit(p.y)).u8(p.face.ordinal).text(p.text)
            }
            b.part(e)
        }
        return b.done()
    }

    fun scene(number: Int, zoom: Double, route: Int, style: Long, centre: DisplayPoint, radiusM: Double, pieces: List<Pair<Long, Boolean>>): ByteArray {
        val b = start(0x04).u16(number).u16(zoom(zoom)).u16(route).u64(style).u32(centre.x).u32(centre.y).u32((radiusM * 10).roundToLong()).u16(pieces.size).u8(9)
        for ((hash, needed) in pieces) b.u64(hash).u8(if (needed) 0 else 1)
        return b.done()
    }

    /** Il contenuto di un pezzo: le forme con la stessa classe e lo stesso tipo stanno insieme. [step]: precisione, in unità di 2^step. */
    fun pieceContent(origin: DisplayPoint, shapes: List<Pair<DisplayShape, Int>>): ByteArray {
        val b = DisplayBytes(2048).u32(origin.x).u32(origin.y)
        for ((key, group) in shapes.groupBy { (s, step) -> Triple(s.cls, kind(s), step) }) {
            val (cls, kind, step) = key
            val e = DisplayBytes(1024).u8(cls).u8(kind).u8(step).varint(group.size)
            var x = 0L
            var y = 0L
            fun point(p: DisplayPoint) {
                // Si arrotonda la posizione, non la differenza: gli errori non si sommano lungo la linea.
                val px = round(p.x - origin.x, step)
                val py = round(p.y - origin.y, step)
                e.svarint((px - x).toInt()).svarint((py - y).toInt())
                x = px
                y = py
            }
            fun points(l: List<DisplayPoint>) { e.varint(l.size); l.forEach(::point) }
            for ((s, _) in group) when (s) {
                is DisplayShape.Line -> points(s.points)
                is DisplayShape.Area -> { e.varint(s.rings.size); s.rings.forEach(::points) }
                is DisplayShape.Icon -> { point(s.at); e.u16(s.symbol).u8((s.angle / 360 * 256).roundToInt() and 255).u8(s.priority) }
                is DisplayShape.Measured -> {
                    e.varint(s.points.size)
                    var dm = 0
                    for ((p, m) in s.points.zip(s.meters)) {
                        point(p)
                        val now = (m * 10).roundToInt()
                        e.svarint(now - dm)
                        dm = now
                    }
                }
                is DisplayShape.Ribbon -> {
                    e.varint(s.points.size)
                    for ((i, p) in s.points.withIndex()) { point(p); e.varint((s.left[i] * 10).roundToInt()).varint((s.right[i] * 10).roundToInt()) }
                }
                is DisplayShape.Label -> { point(s.at); e.u8(s.priority).text(s.text) }
                is DisplayShape.Tall -> { e.varint((s.heightM * 10).roundToInt()).varint(s.rings.size); s.rings.forEach(::points) }
            }
            b.part(e)
        }
        return b.done()
    }

    fun piece(hash: Long, content: ByteArray): ByteArray {
        val packed = DisplayBytes.deflate(content)
        return start(0x05).u64(hash).u8(if (packed == null) 0 else 1).u16(content.size).bytes(packed ?: content).done()
    }

    fun pose(p: DisplayPose, scene: Int, groups: Int): ByteArray {
        val at = DisplayPoint.of(p.at)
        val turn = (p.heading / (2 * PI) * 65536).roundToLong().toInt() and 0xFFFF
        return start(0x10).u8((if (p.valid) 1 else 0) or (if (p.estimated) 2 else 0) or (if (p.simulated) 4 else 0) or (if (p.paused) 8 else 0)).u32(p.timeMs)
            .u32(at.x).u32(at.y).u16(turn).u16(zoom(p.zoom)).u16((p.speed * 100).roundToInt().coerceIn(0, 65535)).u16(p.route).u32(dm(p.doneM)).u32(dm(p.colouredM))
            .u8(p.pitch).u16(scene).u16(groups).u8(p.brightness?.coerceIn(0, 100) ?: 255).done()
    }

    fun group(g: DisplayGroup): ByteArray {
        val b = start(0x11).u8(g.number).u8(if (g.guidance) 1 else 0).u16((g.seconds * 10).roundToInt()).u32(dm(g.untilM)).u16(g.route).u8(g.elements.size)
        fun DisplayBytes.q(v: Double) = i16(quarter(v))
        for (x in g.elements) {
            val e = DisplayBytes(64)
            when (x) {
                is DisplayElement.Box -> e.u8(0).q(x.x).q(x.y).q(x.w).q(x.h).q(x.radius).color(x.color).q(x.border).color(x.borderColor)
                is DisplayElement.Text -> e.u8(1).q(x.x).q(x.y).u8(x.align).u8(x.face.ordinal).q(x.size).q(x.maxWidth).color(x.color).q(x.border).color(x.borderColor).text(x.text)
                is DisplayElement.Icon -> e.u8(2).u16(x.symbol).q(x.x).q(x.y).q(x.side).u16((x.angle / 360 * 65536).roundToInt() and 0xFFFF).color(x.color)
                is DisplayElement.Line -> { e.u8(3).q(x.width).u8(if (x.caps) 1 else 0).color(x.color).u8(x.points.size); for ((px, py) in x.points) e.q(px).q(py) }
                is DisplayElement.Arc -> e.u8(4).q(x.x).q(x.y).q(x.radius).i16((x.start * 64).roundToInt()).i16((x.sweep * 64).roundToInt()).q(x.width).u8(if (x.caps) 1 else 0).color(x.color)
                is DisplayElement.Touch -> e.u8(5).q(x.x).q(x.y).q(x.w).q(x.h).u8(x.action).u32(x.token)
                is DisplayElement.Free -> e.u8(6).q(x.x).q(x.y).q(x.w).q(x.h)
            }
            b.part(e)
        }
        return b.done()
    }

    /** Gira l'immagine e il tocco di [quarters] quarti di giro in senso orario. Il display se lo ricorda. */
    fun turn(quarters: Int) = start(0x13).u8(verse(quarters)).done()

    /** Il verso come viaggia: 0 dritta, 1 mezzo giro, e poi 2 e 3, i due quarti di giro, che i display di prima non hanno. Va dai quarti di giro al verso e indietro. */
    fun verse(quarters: Int) = when (quarters) { 1 -> 2; 2 -> 1; else -> quarters and 3 }

    fun touchResult(number: Int, outcome: Int) = start(0x12).u16(number).u8(outcome).done()
    fun updateBegin(part: Int, size: Int, sha256: ByteArray, version: String) = start(0x20).u8(part).u32(size).bytes(sha256).text(version).done()
    fun updateBlock(at: Int, b: ByteArray, count: Int) = start(0x21).u32(at).bytes(b, at, count).done()
    fun updateEnd() = start(0x22).done()
    fun updateCancel() = start(0x23).done()

    private fun start(type: Int) = DisplayBytes().u8(type)
    private fun quarter(v: Double) = (v * 4).roundToInt()
    private fun zoom(z: Double) = (z * 2048).roundToInt().coerceIn(0, 65535)
    private fun dm(m: Double) = (m * 10).roundToLong().coerceIn(0, 0xFFFFFFFFL)
    private fun round(v: Long, step: Int) = if (step == 0) v else (v + (1L shl (step - 1))) shr step
    private fun kind(s: DisplayShape) = when (s) {
        is DisplayShape.Line -> 0
        is DisplayShape.Area -> 1
        is DisplayShape.Icon -> 2
        is DisplayShape.Measured -> 3
        is DisplayShape.Ribbon -> 4
        is DisplayShape.Label -> 5
        is DisplayShape.Tall -> 6
    }
}
