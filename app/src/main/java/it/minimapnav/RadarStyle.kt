package it.minimapnav

/**
 * Schemi di colore della minimappa. Asfalto, Neon e Giorno hanno i colori del primo prototipo; gli altri il loro terreno e il loro percorso.
 * In tutti le forme sono quelle del prototipo: isolati pieni con una cornice, strade larghe della stessa tinta, pochi elementi.
 */
class RadarStyle(
    val name: String,
    /** Lo spazio tra le strade: un isolato pieno. */
    val land: Int,
    /** La cornice dell'isolato, lungo le strade. */
    val band: Int,
    val building: Int,
    /** Lo spazio tra le strade quando si vedono i palazzi. */
    val ground: Int,
    val roadOutline: Int,
    val street: Int,
    val service: Int,
    val main: Int,
    val highway: Int,
    /** Le strade sterrate. */
    val track: Int,
    val park: Int,
    val water: Int,
    val route: Int,
    val text: Int,
    val textHalo: Int,
    /** Quanto brillano le strade ai bordi: 0 = bordo scuro e basta. */
    val glow: Float = 0f,
    /** Sulle mappe chiare lo sfondo di numeri e scritte è più scuro, altrimenti il bianco non si legge. */
    val darkLabels: Boolean = false,
    /** Colore delle frecce dei sensi unici, se non lo decide quello della strada. */
    val arrows: Int? = null,
) {
    companion object {
        /** "#rrggbb" -> colore opaco (calcolato a mano, così funziona anche nelle prove sul computer). */
        private fun c(hex: String): Int = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()

        val ALL = listOf(
            RadarStyle(
                "Asfalto", land = c("#3f464e"), band = c("#353b42"), building = c("#3f464e"), ground = c("#2b3035"),
                roadOutline = c("#1f2327"), street = c("#868d94"), service = c("#747b82"), main = c("#a9afb5"), highway = c("#c9b26a"),
                track = c("#747b82"), park = c("#34503a"), water = c("#3f6585"), route = c("#b04df0"),
                text = c("#eef0f3"), textHalo = c("#1f2327"),
            ),
            RadarStyle(
                "Neon", land = c("#2a1945"), band = c("#201336"), building = c("#2a1945"), ground = c("#170d27"),
                roadOutline = c("#0b0614"), street = c("#c9407f"), service = c("#a03670"), main = c("#ff6fb5"), highway = c("#41e0ff"),
                track = c("#a13670"), park = c("#0f3a2e"), water = c("#06324f"), route = c("#ffd23f"),
                text = c("#ffe9f5"), textHalo = c("#170d27"), glow = 0.55f,
            ),
            RadarStyle(
                "Giorno", land = c("#d3cbb9"), band = c("#e0d8c9"), building = c("#d3cbb9"), ground = c("#ece6d9"),
                roadOutline = c("#c4bba8"), street = c("#ffffff"), service = c("#f4f1ed"), main = c("#fff3c4"), highway = c("#ffcd55"),
                track = c("#9c8f74"), park = c("#b5d79e"), water = c("#90c4e5"), route = c("#3e7bff"),
                text = c("#2c2a24"), textHalo = c("#ffffff"), darkLabels = true,
            ),
            // Ispirato all'atmosfera delle città costiere anni '80: chiaro e pastello, strade bianche.
            RadarStyle(
                "Pastello", land = c("#f2d6c6"), band = c("#f9e8df"), building = c("#e3bba8"), ground = c("#f2d6c6"),
                roadOutline = c("#cc9d8c"), street = c("#fff7f3"), service = c("#fceee7"), main = c("#ffffff"), highway = c("#ffecb8"),
                track = c("#cc9d8c"), park = c("#a9d9a2"), water = c("#4cc4d6"), route = c("#6a35ff"),
                text = c("#4a1f38"), textHalo = c("#fff5ec"), darkLabels = true,
            ),
            // Tutto grigio chiaro e sobrio, come le mappe delle città grigie e piovose.
            RadarStyle(
                "Nebbia", land = c("#9c9c96"), band = c("#a7a7a1"), building = c("#87877f"), ground = c("#9c9c96"),
                roadOutline = c("#70706a"), street = c("#dcdcd5"), service = c("#cbcbc5"), main = c("#efefe8"), highway = c("#ffffff"),
                track = c("#70706a"), park = c("#8b9584"), water = c("#5f6f78"), route = c("#d9a82e"),
                text = c("#23262b"), textHalo = c("#dcdcd5"),
            ),
            // Gare di notte: nero pieno e strade grigie appena illuminate.
            RadarStyle(
                "Notturna", land = c("#06070a"), band = c("#0d1015"), building = c("#13171d"), ground = c("#06070a"),
                roadOutline = c("#000000"), street = c("#3d434c"), service = c("#2f333b"), main = c("#535a65"), highway = c("#6b7482"),
                track = c("#2f343c"), park = c("#0a140d"), water = c("#0b1b2c"), route = c("#ff3b30"),
                text = c("#f1f4f8"), textHalo = c("#000000"), glow = 0.35f,
            ),
            // Festival di corse: blu profondo, strade azzurre, percorso fucsia.
            RadarStyle(
                "Festival", land = c("#0e1c35"), band = c("#13233f"), building = c("#1a2b4c"), ground = c("#0e1c35"),
                roadOutline = c("#07101f"), street = c("#8fa7c9"), service = c("#6d83a3"), main = c("#aec1de"), highway = c("#d5e2f4"),
                track = c("#6f84a4"), park = c("#123c35"), water = c("#0b4f7c"), route = c("#ff2fa3"),
                text = c("#ffffff"), textHalo = c("#07101f"),
            ),
            // Dai colori della minimappa di GTA 6 di sera: isolati blu notte, strade grigio viola, percorso rosa.
            RadarStyle(
                "Costa sera", land = c("#1b1c33"), band = c("#21223b"), building = c("#292b48"), ground = c("#1b1c33"),
                roadOutline = c("#1b1c33"), street = c("#5d5b7c"), service = c("#4c4b69"), main = c("#6f6d92"), highway = c("#8280a6"),
                track = c("#4c4b6a"), park = c("#1d2b33"), water = c("#2b2c55"), route = c("#ff6fae"),
                text = c("#fff0f8"), textHalo = c("#13142a"), arrows = c("#c8ced6"),
            ),
            // Dai colori della minimappa di GTA 6 di giorno: tutto grigio caldo e morbido, parchi verde salvia.
            RadarStyle(
                "Costa giorno", land = c("#a7a29b"), band = c("#aeaaa3"), building = c("#bdb8b0"), ground = c("#a7a29b"),
                roadOutline = c("#8f8a83"), street = c("#e4dfd8"), service = c("#d4cfc8"), main = c("#f0ece6"), highway = c("#fbf8f4"),
                track = c("#d8d3cb"), park = c("#5f8569"), water = c("#9db4c8"), route = c("#ff6fae"),
                text = c("#2c2a28"), textHalo = c("#ffffff"), darkLabels = true,
            ),
        )
    }
}
