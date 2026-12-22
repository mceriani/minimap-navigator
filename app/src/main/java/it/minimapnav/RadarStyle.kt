package it.minimapnav

/** Schemi di colore della minimappa, gli stessi del prototipo nel browser. */
class RadarStyle(
    val name: String,
    val land: Int,
    val building: Int,
    val park: Int,
    val water: Int,
    val roadOutline: Int,
    val street: Int,
    val main: Int,
    val highway: Int,
    val route: Int,
    val ring: Int,
    val glow: Float,
) {
    /** Tetto dei blocchi in rilievo della vista inclinata: poco più chiaro del terreno, più scuro delle strade. */
    val blockTop: Int get() = MapStyle.blend(land, street, 0.25f)

    companion object {
        /** "#rrggbb" -> colore opaco (calcolato a mano, così funziona anche nelle prove sul computer). */
        private fun c(hex: String): Int = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()

        val ALL = listOf(
            RadarStyle(
                "Asfalto", c("#2b3035"), c("#3f464e"), c("#34503a"), c("#3f6585"),
                c("#1f2327"), c("#868d94"), c("#a9afb5"), c("#c9b26a"), c("#b04df0"), c("#121417"), 0f,
            ),
            RadarStyle(
                "Neon", c("#170d27"), c("#2a1945"), c("#0f3a2e"), c("#06324f"),
                c("#0b0614"), c("#c9407f"), c("#ff6fb5"), c("#41e0ff"), c("#ffd23f"), c("#0b0614"), 10f,
            ),
            RadarStyle(
                "Giorno", c("#ece6d9"), c("#d3cbb9"), c("#b5d79e"), c("#90c4e5"),
                c("#c4bba8"), c("#ffffff"), c("#fff3c4"), c("#ffcd55"), c("#3e7bff"), c("#202428"), 0f,
            ),
            // Ispirato all'atmosfera delle città costiere anni '80: chiaro, pastello, strade rosa.
            RadarStyle(
                "Pastello", c("#f2d6c6"), c("#e3bba8"), c("#a9d9a2"), c("#4cc4d6"),
                c("#cc9d8c"), c("#ffffff"), c("#ff9dbb"), c("#ff5f8f"), c("#6a35ff"), c("#3b2233"), 0f,
            ),
            // Tutto grigio chiaro e sobrio, come le mappe delle città grigie e piovose.
            RadarStyle(
                "Nebbia", c("#9c9c96"), c("#87877f"), c("#8b9584"), c("#5f6f78"),
                c("#70706a"), c("#dcdcd5"), c("#efefe8"), c("#ffffff"), c("#d9a82e"), c("#2a2a28"), 0f,
            ),
            // Gare di notte: nero pieno, autostrade arancioni che brillano.
            RadarStyle(
                "Notturna", c("#06070a"), c("#13171d"), c("#0a140d"), c("#0b1b2c"),
                c("#000000"), c("#3d434c"), c("#8d939d"), c("#ff9a1f"), c("#ff3b30"), c("#000000"), 8f,
            ),
            // Festival di corse: blu profondo, strade bianche nette, percorso fucsia.
            RadarStyle(
                "Festival", c("#0e1c35"), c("#1a2b4c"), c("#123c35"), c("#0b4f7c"),
                c("#07101f"), c("#8fa7c9"), c("#e8effc"), c("#ffffff"), c("#ff2fa3"), c("#07101f"), 0f,
            ),
            // Dai colori della minimappa di GTA 6 di sera: isolati blu notte, strade grigio viola, percorso rosa.
            RadarStyle(
                "Costa sera", c("#1b1c33"), c("#22243d"), c("#1d2b33"), c("#2b2c55"),
                c("#1b1c33"), c("#3f3e57"), c("#4a4964"), c("#56556f"), c("#ff6fae"), c("#0e0f1d"), 0f,
            ),
            // Dai colori della minimappa di GTA 6 di giorno: tutto grigio caldo e morbido, parchi verde salvia.
            RadarStyle(
                "Costa giorno", c("#a7a29b"), c("#b0aba4"), c("#5f8569"), c("#9db4c8"),
                c("#a7a29b"), c("#c3beb7"), c("#cbc6bf"), c("#d4cfc8"), c("#ff6fae"), c("#2c2a28"), 0f,
            ),
        )
    }
}
