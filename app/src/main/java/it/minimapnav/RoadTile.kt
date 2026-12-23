package it.minimapnav

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/** Una strada come si disegna. [size] è la grandezza (vedi [RoadWidths]); [half]: ha un senso solo, cioè può essere metà di una strada. */
class DrawnRoad(val points: List<LL>, val size: Int, val half: Boolean, val ramp: Boolean, val tunnel: Boolean, val private: Boolean,
                val bridge: Boolean = false)

/** Un prato o un bosco: i suoi contorni, buchi compresi. */
class Green(private val rings: List<List<LL>>) {
    private val south = rings.minOf { r -> r.minOf { it.lat } }
    private val north = rings.maxOf { r -> r.maxOf { it.lat } }

    operator fun contains(p: LL): Boolean {
        if (p.lat < south || p.lat > north) return false
        var odd = false
        for (r in rings) for (i in r.indices) {
            val a = r[i]
            val b = r[(i + 1) % r.size]
            if ((a.lat > p.lat) != (b.lat > p.lat) && p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon) odd = !odd
        }
        return odd
    }
}

/**
 * Quello che l'app legge per conto suo in un riquadro di zoom 14. Per percorso, indicazioni e frecce: strade, nomi delle vie e parcheggi.
 * Per disegnare: tutte le strade con la loro grandezza ([drawn]), i distributori e i prati.
 */
class RoadTile(val roads: List<Road>, val names: List<NamedLine>, val parkings: List<Parking>, val drawn: List<DrawnRoad> = emptyList(),
               val fuels: List<LL> = emptyList(), val greens: List<Green> = emptyList()) {
    companion object {
        val EMPTY = RoadTile(emptyList(), emptyList(), emptyList())

        /** Legge il riquadro [x], [y] dal formato delle mappe vettoriali (Mapbox Vector Tile 2), anche compresso. */
        fun read(data: ByteArray, x: Int, y: Int): RoadTile {
            val bytes = unzip(data)
            val roads = ArrayList<Road>()
            val names = ArrayList<NamedLine>()
            val parkings = ArrayList<Parking>()
            val drawn = ArrayList<DrawnRoad>()
            val fuels = ArrayList<LL>()
            val greens = ArrayList<Green>()
            val tile = TileReader(bytes, 0, bytes.size)
            while (tile.next()) {
                if (tile.field != 3) { tile.skip(); continue }
                val layer = TileLayer(tile.message(), x, y)
                when (layer.name) {
                    "transportation" -> layer.each(TileLayer.LINE) { tags, lines ->
                        val cls = tags["class"] as? String ?: return@each
                        val size = MapStyle.sizeOf(cls) ?: return@each
                        val oneway = (tags["oneway"] as? Number)?.toInt() ?: 0
                        val ramp = (tags["ramp"] as? Number)?.toInt() == 1
                        for (l in lines()) if (l.size >= 2) {
                            if (cls in MapStyle.DEMO_ROADS) roads.add(Road(l, oneway, cls))
                            drawn.add(DrawnRoad(l, size, oneway != 0, ramp, tags["brunnel"] == "tunnel", MapStyle.isPrivate(tags), tags["brunnel"] == "bridge"))
                        }
                    }
                    "transportation_name" -> layer.each(TileLayer.LINE) { tags, lines ->
                        val name = streetName(tags) ?: return@each
                        for (l in lines()) names.add(NamedLine(name, l))
                    }
                    "poi" -> layer.each(TileLayer.POINT) { tags, points ->
                        when (tags["class"]) {
                            "parking" -> {
                                val rank = (tags["rank"] as? Number)?.toInt() ?: 999
                                for (p in points()) parkings.add(Parking(p[0], rank))
                            }
                            // Tra i distributori ci sono anche le colonnine elettriche, che sono di più dei benzinai.
                            "fuel" -> if (tags["subclass"] != "charging_station") for (p in points()) fuels.add(p[0])
                        }
                    }
                    "landcover" -> layer.each(TileLayer.AREA) { tags, rings ->
                        if (tags["class"] in MapStyle.GRASS) greens.add(Green(rings()))
                    }
                }
            }
            return RoadTile(roads, names, parkings, drawn, fuels, greens)
        }

        /** [data] senza la compressione gzip, se ce l'ha. */
        fun unzip(data: ByteArray): ByteArray =
            if (data.size > 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }
            else data

        /** Nome di una via o, se non ne ha uno, la sua sigla ("SS33"). */
        private fun streetName(tags: Map<String, Any>): String? =
            listOf("name", "ref").firstNotNullOfOrNull { k -> (tags[k] as? String)?.takeIf { it.isNotBlank() } }
    }
}
