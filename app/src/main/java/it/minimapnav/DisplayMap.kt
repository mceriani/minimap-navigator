package it.minimapnav

/**
 * La mappa attorno all'auto, pronta per il display: le stesse forme che il telefono dà a MapLibre, ognuna con la sua classe ([DisplayStyle]).
 */
class DisplayMap(val shapes: List<Shape>) {
    /** Nell'ordine in cui si mandano. La linea del viaggio e le strade servono per mostrare la mappa, il resto può comparire dopo. */
    enum class Layer(val needed: Boolean) { ROUTE(true), ROADS(true), LANES(true), SIGNS(false), GREEN(false), BUILDINGS(false), SHADOWS(false) }

    /**
     * Una forma. Le linee hanno un elemento solo. Le aree uno o più contorni: quelli in senso orario sono pieni, gli altri sono buchi. Il display non
     * lo può indovinare, quindi il verso si mette a posto qui.
     */
    class Shape(val cls: Int, val layer: Layer, val area: Boolean, val rings: List<List<LL>>)

    companion object {
        /** Quello che sta sotto a tutto, com'è nei dati della mappa. Un'area può avere più contorni pieni: girano come il primo, e i buchi al contrario. */
        class Ground(val water: List<List<List<LL>>> = emptyList(), val rivers: List<List<LL>> = emptyList(), val greens: List<List<List<LL>>> = emptyList(),
                     val parks: List<List<List<LL>>> = emptyList())

        /** Quello che non viene da [RoadPicture]. */
        class Extras(val ground: Ground = Ground(),
                     /** Palazzi e strade dei dati, per quando la mappa è così lontana che l'app non prepara i suoi palazzi e le sue stradine. */
                     val buildings: List<Building> = emptyList(), val lanes: List<DrawnRoad> = emptyList(),
                     /** Le frecce dei sensi unici, con la classe della loro strada. */
                     val arrows: List<Pair<String, List<LL>>> = emptyList(), val route: List<TripLine.Part> = emptyList())

        /**
         * Mette insieme quello che si vede. [heights]: "Altezza dei palazzi" accesa, cioè con le ombre. [near]: si disegnano i palazzi e le stradine preparati
         * dall'app; se no quelli dei dati, come fa il telefono da lontano. L'app può averli già pronti anche se è presto per mostrarli.
         */
        fun of(style: DisplayStyle, p: RoadPicture, extras: Extras, heights: Boolean, near: Boolean): DisplayMap {
            val out = ArrayList<Shape>()
            fun add(source: String, layer: Layer, area: Boolean, rings: List<List<LL>>, vararg tags: Pair<String, Any?>) {
                if (rings.isEmpty() || rings[0].size < (if (area) 3 else 2)) return
                val cls = style.classOf(source, tags.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()) ?: return
                out.add(Shape(cls, layer, area, if (area) rings.filter { it.size > 2 }.mapIndexed { i, r -> if (clockwise(r) == (i == 0)) r else r.reversed() } else rings))
            }
            fun ground(source: String, rings: List<List<LL>>, vararg tags: Pair<String, Any?>) {
                val parts = rings.filter { it.size > 2 }.ifEmpty { return }
                val turn = clockwise(parts[0])
                val known = tags.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
                style.classOf(source, known, DisplayStyle.Part.INSIDE)?.let { cls -> out.add(Shape(cls, Layer.GREEN, true, if (turn) parts else parts.map { it.reversed() })) }
                // Un prato è grande e nei pezzi arriva tagliato: il suo contorno va a parte, se no si disegnerebbe anche lungo i tagli.
                style.classOf(source, known, DisplayStyle.Part.EDGE)?.let { cls -> parts.forEach { out.add(Shape(cls, Layer.GREEN, false, listOf(it + it.take(2)))) } }
            }
            fun yes(b: Boolean): Any? = if (b) true else null
            fun one(b: Boolean): Any? = if (b) 1 else null
            fun line(source: String, points: List<LL>, vararg tags: Pair<String, Any?>) = add(source, Layer.ROADS, false, listOf(points), *tags)
            fun area(source: String, s: RoadShapes.Shape, vararg tags: Pair<String, Any?>) = add(source, Layer.ROADS, true, listOf(s.points) + s.holes, *tags)

            for (g in extras.ground.greens) ground("${MapStyle.SOURCE}/landcover", g, "class" to MapStyle.GRASS[0])
            for (g in extras.ground.parks) ground("${MapStyle.SOURCE}/park", g)
            for (w in extras.ground.water) ground("${MapStyle.SOURCE}/water", w)
            for (r in extras.ground.rivers) add("${MapStyle.SOURCE}/waterway", Layer.GREEN, false, listOf(r))
            for (h in if (near) p.houses.shapes else extras.buildings) add(MapStyle.HOUSE_SOURCE, Layer.BUILDINGS, true, h.rings, "render_height" to step(h.heightM))
            if (heights && near) for (s in p.houses.shadows) add(MapStyle.SHADOW_SOURCE, Layer.SHADOWS, true, listOf(s))

            val s = p.shapes
            for ((r, over) in s.roads.map { it to false } + s.bridges.map { it to true }) {
                val tags = arrayOf("class" to MapStyle.roadClass(r.size), "ramp" to one(r.ramp), "oneway" to one(r.half), "brunnel" to (if (r.tunnel) "tunnel" else if (over) "bridge" else null))
                line(MapStyle.ROAD_SOURCE, r.points, *tags)
                // Le gallerie il telefono le prende dai dati anche da vicino.
                if (r.tunnel) line("${MapStyle.SOURCE}/transportation", r.points, *tags)
            }
            for (r in if (near) p.nearLanes else extras.lanes) add(MapStyle.LANE_SOURCE, if (r.private) Layer.LANES else Layer.ROADS, false, listOf(r.points), "spenta" to yes(r.quiet), "ramp" to one(r.ramp))
            for (r in s.passages) line(MapStyle.PASSAGE_SOURCE, r)
            for (r in s.rings + s.passing) line(MapStyle.RIDDEN_SOURCE, r.points, "tipo" to r.size, "k" to Math.round(r.wide * 16) / 16.0, "sopra" to yes(r.over))
            for (r in p.ridden) line(MapStyle.RIDDEN_SOURCE, r.points, "tipo" to r.size)
            for (i in s.islands) area(MapStyle.ISLAND_SOURCE, i, "verde" to i.green)
            for (j in s.joints + s.gaps + p.narrowed) if (near || j.size != RoadWidths.SERVICE) area(MapStyle.JOINT_SOURCE, j, "tipo" to j.size, "senza-bordo" to yes(j.bare), "sopra" to yes(j.over), "ramp" to one(j.ramp),
                "spenta" to yes(j.quiet), "con" to j.with.takeIf { it >= 0 })
            for (r in s.rails) line(MapStyle.RAIL_SOURCE, r)
            for (r in s.railsOver) line(MapStyle.RAIL_SOURCE, r, "sopra" to true)
            for (b in s.borders) for (i in 0..MapStyle.RIMS) add(MapStyle.BORDER_SOURCE, Layer.ROADS, true, listOf(b.outline(MapStyle.rimWide(i))), "con" to b.with, "tipo" to b.size, "giro" to i)
            for ((road, a) in extras.arrows) add(MapStyle.ARROW_SOURCE, Layer.ROADS, true, listOf(a), "class" to road)
            // La tinta attorno alla linea passa piano da una strada all'altra: a ottavi il salto non si vede.
            for (r in extras.route) line(MapStyle.ROUTE_SOURCE, r.points, "tipo" to Math.round(r.size * 8) / 8.0)
            return DisplayMap(out)
        }

        /** true se [r] gira in senso orario, guardando la mappa con il nord in alto. */
        private fun clockwise(r: List<LL>): Boolean = r.indices.sumOf { i ->
            val a = r[i]
            val b = r[(i + 1) % r.size]
            (a.lon - r[0].lon) * (b.lat - r[0].lat) - (b.lon - r[0].lon) * (a.lat - r[0].lat)
        } < 0

        /** L'altezza a scalini: due palazzi quasi uguali hanno lo stesso colore. Quella sconosciuta resta riconoscibile. */
        private fun step(m: Double): Number = when {
            m == MapStyle.UNKNOWN_HEIGHT.toDouble() -> MapStyle.UNKNOWN_HEIGHT
            m < 16 -> Math.round(m / 2) * 2.0
            else -> minOf(Math.round(m / 4) * 4.0, 100.0)
        }
    }
}
