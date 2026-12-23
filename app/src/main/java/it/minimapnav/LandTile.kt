package it.minimapnav

import kotlin.math.ceil
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Envelope
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.geom.util.GeometryFixer
import org.locationtech.jts.geom.util.LinearComponentExtracter
import org.locationtech.jts.geom.util.PolygonExtracter
import org.locationtech.jts.operation.overlayng.OverlayNG
import org.locationtech.jts.operation.overlayng.OverlayNGRobust

/**
 * Una strada per la vista inclinata. [cls] è la classe di OpenMapTiles ("minor" sono le vie normali), [link] uno svincolo, [lanes] il numero
 * di corsie se la mappa lo dice: oggi OpenFreeMap no.
 */
class LandRoad(val points: List<Coordinate>, val cls: String, val link: Boolean, val oneWay: Boolean, val bridge: Boolean, val lanes: Int? = null)

/** Un palazzo visto dall'alto; [heightM] è null se la mappa non dice quanto è alto. */
class LandBuilding(val shape: Geometry, val heightM: Double?)

/** Il nome di una strada grande, scritto dove la si incrocia. */
class LandName(val name: String, val points: List<Coordinate>)

/**
 * Quello che serve alla vista inclinata in un riquadro di zoom 14: strade, viette, palazzi, verde e acqua. Le coordinate sono in una griglia
 * unica per tutto il mondo, [TileLayer.GRID] punti per riquadro, con la y verso sud.
 */
class LandTile(val roads: List<LandRoad>, val lanes: List<List<Coordinate>>, val buildings: List<LandBuilding>, val greens: List<Geometry>,
               val waters: List<Geometry>, val names: List<LandName> = emptyList()) {
    companion object {
        val EMPTY = LandTile(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val ROADS = setOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor")
        private val WITH_LINKS = ROADS - "minor"
        private val NAMED = setOf("primary", "secondary", "tertiary")
        private val GREENS = setOf("grass", "wood", "farmland")
        private val NOT_LANES = setOf("parking_aisle", "drive-through", "driveway")
        private val factory = GeometryFactory()
        /** OpenFreeMap mette 5 quando l'altezza manca. */
        private const val UNKNOWN_HEIGHT = 5
        /** OpenFreeMap conta 3,66 m a piano e arrotonda in su, noi 3,2: dai suoi metri si torna ai piani. */
        private const val FLOOR_M = 3.2
        private val FLOORS = (1..60).associateBy { ceil(it * 3.66 - 1e-9).toInt() }

        fun read(data: ByteArray, x: Int, y: Int): LandTile {
            if (data.isEmpty()) return EMPTY
            val bytes = RoadTile.unzip(data)
            val roads = ArrayList<LandRoad>()
            val lanes = ArrayList<List<Coordinate>>()
            val buildings = ArrayList<LandBuilding>()
            val greens = ArrayList<Geometry>()
            val waters = ArrayList<Geometry>()
            val names = ArrayList<LandName>()
            val x0 = x.toDouble() * TileLayer.GRID
            val y0 = y.toDouble() * TileLayer.GRID
            // I riquadri sporgono un po' oltre il bordo: senza tagliarli lì, i pezzi in comune sarebbero doppi.
            val edge = Envelope(x0, x0 + TileLayer.GRID, y0, y0 + TileLayer.GRID)
            val square = factory.toGeometry(edge)
            fun moved(l: List<Coordinate>) = l.map { Coordinate(it.x + x0, it.y + y0) }
            fun clipped(g: Geometry) = if (edge.contains(g.envelopeInternal)) g else OverlayNGRobust.overlay(g, square, OverlayNG.INTERSECTION)
            fun line(l: List<Coordinate>): List<List<Coordinate>> {
                val g = clipped(factory.createLineString(moved(l).toTypedArray()))
                return linesOf(g).map { it.coordinates.toList() }.filter { it.size > 1 }
            }
            fun areas(rings: List<List<Coordinate>>) = polygons(rings.map(::moved)).map { FlatShapes.areas(clipped(it)) }.filter { !it.isEmpty }
            val tile = TileReader(bytes, 0, bytes.size)
            while (tile.next()) {
                if (tile.field != 3) { tile.skip(); continue }
                val layer = TileLayer(tile.message(), x, y)
                when (layer.name) {
                    "transportation" -> layer.eachOnGrid(TileLayer.LINE) { tags, lines ->
                        val cls = tags["class"] as? String ?: return@eachOnGrid
                        if (cls in ROADS) {
                            val link = cls in WITH_LINKS && number(tags["ramp"]) == 1
                            for (l in lines()) if (l.size > 1) for (p in line(l))
                                roads.add(LandRoad(p, cls, link, number(tags["oneway"]) ?: 0 != 0, tags["brunnel"] == "bridge", number(tags["lanes"])))
                        } else if (cls == "service" && tags["service"] !in NOT_LANES && tags["access"] != "no" || cls == "path" && tags["subclass"] == "pedestrian") {
                            for (l in lines()) if (l.size > 1) lanes.addAll(line(l))
                        }
                    }
                    "transportation_name" -> layer.eachOnGrid(TileLayer.LINE) { tags, lines ->
                        val name = tags["name"] as? String
                        if (!name.isNullOrBlank() && tags["class"] in NAMED) for (l in lines()) if (l.size > 1) for (p in line(l)) names.add(LandName(name, p))
                    }
                    "building" -> layer.eachOnGrid(TileLayer.AREA) { tags, rings ->
                        val h = number(tags["render_height"])?.takeIf { it != UNKNOWN_HEIGHT }?.let { FLOORS[it]?.times(FLOOR_M) ?: it.toDouble() }
                        for (g in areas(rings())) buildings.add(LandBuilding(g, h))
                    }
                    "landcover" -> layer.eachOnGrid(TileLayer.AREA) { tags, rings -> if (tags["class"] in GREENS) greens.addAll(areas(rings())) }
                    "landuse" -> layer.eachOnGrid(TileLayer.AREA) { tags, rings -> if (tags["class"] == "pitch") greens.addAll(areas(rings())) }
                    "water" -> layer.eachOnGrid(TileLayer.AREA) { _, rings -> waters.addAll(areas(rings())) }
                }
            }
            return LandTile(roads, lanes, buildings, greens, waters, names)
        }

        private fun number(v: Any?) = (v as? Number)?.toInt()

        /** Nei riquadri un contorno in senso orario comincia un'area nuova, uno al contrario è un buco dell'ultima. */
        private fun polygons(rings: List<List<Coordinate>>): List<Geometry> {
            val shells = ArrayList<Pair<List<Coordinate>, ArrayList<List<Coordinate>>>>()
            for (r in rings) {
                if (r.size < 3) continue
                if (area(r) > 0 || shells.isEmpty()) shells.add(r to ArrayList()) else shells.last().second.add(r)
            }
            fun ring(r: List<Coordinate>) = factory.createLinearRing((r + r[0].copy()).toTypedArray())
            return shells.map { (shell, holes) ->
                val p = factory.createPolygon(ring(shell), holes.map(::ring).toTypedArray())
                if (p.isValid) p else GeometryFixer.fix(p)
            }
        }

        private fun area(r: List<Coordinate>): Double {
            var a = 0.0
            for (i in r.indices) { val p = r[i]; val q = r[(i + 1) % r.size]; a += p.x * q.y - q.x * p.y }
            return a
        }

        fun linesOf(g: Geometry): List<LineString> = LinearComponentExtracter.getLines(g).map { it as LineString }
        fun polygonsOf(g: Geometry): List<Polygon> = ArrayList<Polygon>().also { PolygonExtracter.getPolygons(g, it) }
    }
}
