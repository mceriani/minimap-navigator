package it.minimapnav

import it.minimapnav.DisplayDevice.Status

/** A che punto è il display rotondo, a parole, per il menu. */
data class DisplayState(
    val status: Status = Status.NONE,
    /** Quarti di giro dell'immagine in senso orario; null se non lo si sa, e allora non si può cambiare. */
    val turn: Int? = null,
    /** Il display sa girarla anche di un quarto. */
    val quarters: Boolean = false,
    /** La versione del programma del display. */
    val version: String = "",
    /** Il permesso è già stato chiesto e non c'è: Android non lo chiede più. */
    val refused: Boolean = false,
    /** La correzione della luce, in passi di [DisplayLight]. */
    val light: Int = 0,
) {
    private val noPermission get() = refused && (status == Status.NONE || status == Status.NO_PERMISSION)

    /** Si può scegliere da che parte stanno le prese USB, tra [SOCKETS]. Se no si può solo capovolgere. */
    val anySide get() = turn != null && quarters

    /** Accanto al nome, nel primo menu. */
    val short: String get() = when (status) {
        Status.READY -> "Collegato"
        Status.NONE, Status.NOT_FOUND, Status.NOT_PAIRED -> "Nessun display collegato"
        Status.NO_PERMISSION -> "Manca un permesso"
        Status.BLUETOOTH_OFF -> "Il Bluetooth è spento"
        Status.LOOKING -> "Lo sto cercando"
        Status.PAIRING -> "Aspetta il codice"
        Status.OFF, Status.SEARCHING, Status.OPENING -> "Non collegato"
        Status.FORGOTTEN -> "Va collegato di nuovo"
        Status.BROKEN -> "Fermo per un errore"
    }

    /** Che cosa succede e che cosa fare, una frase per riga. */
    val long: List<String> get() = if (noPermission) listOf("Per parlare con il display serve il permesso \"Dispositivi nelle vicinanze\".",
        "Se Android non te lo chiede più: Impostazioni, App, Minimap, Autorizzazioni, Dispositivi nelle vicinanze, Consenti. Poi torna qui.")
    else when (status) {
        Status.NONE -> listOf("Accendi il display e tienilo vicino al telefono, poi premi \"Collega il display\".",
            "Sul display compare un codice di sei cifre: scrivilo sul telefono quando te lo chiede.")
        Status.NO_PERMISSION -> listOf("Per parlare con il display serve il permesso \"Dispositivi nelle vicinanze\". Premi il tasto e scegli Consenti.")
        Status.BLUETOOTH_OFF -> listOf("Il Bluetooth del telefono è spento. Accendilo: il resto va avanti da solo.")
        Status.LOOKING -> listOf("Sto cercando il display. Ci può volere mezzo minuto.")
        Status.NOT_FOUND -> listOf("Non ho trovato nessun display.",
            "Guarda che sia acceso e vicino. Se c'è scritto \"In attesa del telefono\" è già di un altro telefono: tieni premuto \"Collega un altro telefono\" sul display, poi riprova.")
        Status.PAIRING -> listOf("Scrivi sul telefono il codice di sei cifre che vedi sul display. Se la richiesta non si apre, guarda tra le notifiche.")
        Status.NOT_PAIRED -> listOf("Il collegamento non è riuscito: il codice era sbagliato, o è passato troppo tempo.", "Riprova: il display mostrerà un codice nuovo.")
        Status.READY -> listOf("Il display è collegato." + if (version.isEmpty()) "" else " Il suo programma è la versione $version.")
        Status.OFF, Status.SEARCHING -> listOf("Il display non si sente: può essere spento o lontano.", "Appena lo accendi si collega da solo.")
        Status.OPENING -> listOf("Mi sto collegando al display.")
        Status.FORGOTTEN -> listOf("Il display non riconosce più questo telefono. Vanno collegati da capo:",
            "1. Sul telefono apri Impostazioni, Dispositivi connessi. Tocca la rotellina accanto a Minimap e scegli Elimina.",
            "2. Sul display tieni premuto \"Collega un altro telefono\".",
            "3. Torna qui e premi \"Collega il display\".")
        Status.BROKEN -> listOf("L'app ha avuto troppi errori con il display e l'ha scollegato. La navigazione sul telefono continua.",
            "Durante un viaggio riprova da sola ogni 5 minuti. Per riprovare subito esci dall'app e rientra.")
    }

    val canConnect get() = status in listOf(Status.NONE, Status.NO_PERMISSION, Status.NOT_FOUND, Status.NOT_PAIRED, Status.FORGOTTEN)
    val connect get() = if (status == Status.NOT_FOUND || status == Status.NOT_PAIRED) "Riprova" else "Collega il display"
    val leave get() = if (status == Status.LOOKING) "Ferma la ricerca" else "Scollega"
    /** C'è un display da lasciare, o una ricerca da fermare. */
    val paired get() = status !in listOf(Status.NONE, Status.NOT_FOUND, Status.NOT_PAIRED)

    companion object {
        /**
         * Dove stanno le prese USB per chi guarda, e i quarti di giro in senso orario che ci vogliono perché lì l'immagine sia dritta. Nel verso del pannello le prese
         * stanno sopra.
         */
        val SOCKETS = listOf("Sopra" to 0, "Destra" to 3, "Sotto" to 2, "Sinistra" to 1)
    }
}
