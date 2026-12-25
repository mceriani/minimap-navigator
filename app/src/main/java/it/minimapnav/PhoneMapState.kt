package it.minimapnav

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** La mappa sul telefono come la racconta il menu. */
data class PhoneMapState(
    /** Ce n'è una, anche se incompleta. */
    val present: Boolean = false,
    /** C'è tutta l'Italia. */
    val whole: Boolean = false,
    /** Di quando sono i dati, "2026-12-24T21:20:00Z". */
    val data: String = "",
    val bytes: Long = 0,
    /** Si sta scaricando o aggiornando. */
    val working: Boolean = false,
    /** L'ha chiesto chi usa l'app, e Android non l'ha ancora fatta partire: manca il Wi-Fi, o si aspetta un altro tentativo. */
    val waiting: Boolean = false,
    /** C'è una rete con cui si può scaricare. */
    val wifi: Boolean = false,
    /** La si vuole: se non c'è tutta, continua da sola. */
    val wanted: Boolean = false,
    /** Quanto è stato scaricato, in percento, e se è la mappa intera o solo le differenze. */
    val percent: Int = 0,
    val updating: Boolean = false,
    /** Quando si è guardato l'ultima volta se ce n'è una nuova, in millisecondi dal 1970. */
    val checked: Long = 0,
    val trouble: String = "",
    /** Il motore dei percorsi ha fatto cadere l'app più volte, e non si usa più. */
    val stuck: Boolean = false,
) {
    /** Una riga per la voce del menu. */
    val short: String get() = when {
        working && updating -> "La sto aggiornando"
        working -> "Scaricata al $percent%"
        waiting -> if (wifi) "Riprendo tra poco" else "Aspetto il Wi-Fi"
        whole && stuck -> "C'è, ma i percorsi usano internet"
        whole -> "Tutta l'Italia, dati ${ofDay()}"
        present || wanted -> "Incompleta: continua con il Wi-Fi"
        else -> "Non c'è: percorsi e mappa usano internet"
    }

    /** Le frasi della pagina. */
    val long: List<String> get() = (if (stuck) listOf(STUCK) else emptyList()) + when {
        working && updating -> listOf("Sto prendendo quello che è cambiato. La mappa di prima si usa fino alla fine.")
        working -> listOf("Scaricata al $percent%.", "Puoi usare altre app: va avanti da sola. Se parti per un viaggio si ferma, e riprende dopo.")
        waiting && wifi -> listOf("Riprendo da solo tra poco, anche con l'app chiusa. Se sei in viaggio, riprendo quando arrivi.")
        waiting -> listOf("Aspetto il Wi-Fi. Appena c'è parto da solo, anche con l'app chiusa.")
        whole -> listOf("Tutta l'Italia, dati ${ofDay()}. Occupa ${giga(bytes)}.", "Ogni notte, con il Wi-Fi, prende da sola quello che è cambiato." +
            if (checked > 0) " Ultimo controllo: ${DateTimeFormatter.ofPattern("d MMMM, H:mm", Locale.ITALIAN).format(Instant.ofEpochMilli(checked).atZone(ZoneId.systemDefault()))}." else "") +
            (stale()?.let { listOf("Da $it giorni non esce una mappa nuova. Quella che hai continua a funzionare.") } ?: emptyList())
        present || wanted -> listOf("Manca ancora un pezzo. Continua da sola di notte con il Wi-Fi, oppure adesso.")
        else -> listOf("Con la mappa sul telefono strade, percorsi e ricalcoli funzionano anche senza rete, in tutta Italia. La ricerca degli indirizzi ha ancora bisogno di internet.",
            "Si scarica una volta con il Wi-Fi: ${giga(DOWNLOAD)}, e sul telefono ne occupa ${giga(ROOM)}. Poi ogni notte prende solo quello che è cambiato.")
    }

    /** Da quanti giorni sono fermi i dati, se il telefono ha guardato da poco e non c'era niente di nuovo: si è fermato chi la prepara. Altrimenti null. */
    private fun stale(): Long? {
        val now = System.currentTimeMillis()
        val days = try { Duration.between(Instant.parse(data), Instant.ofEpochMilli(now)).toDays() } catch (e: DateTimeParseException) { return null }
        return days.takeIf { it > STALE_DAYS && now - checked < 2 * 86_400_000L }
    }

    /** "del 24 dicembre", "dell'8 dicembre", "del 1° gennaio". */
    private fun ofDay(): String = day().let { d ->
        when (d.substringBefore(' ')) { "1" -> "del 1°${d.drop(1)}"; "8", "11" -> "dell'$d"; else -> "del $d" }
    }

    private fun day(): String = try {
        val d = Instant.parse(data).atZone(ZoneId.of("Europe/Rome")).toLocalDate()
        d.format(DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "d MMMM" else "d MMMM yyyy", Locale.ITALIAN))
    } catch (e: DateTimeParseException) { "?" }

    companion object {
        /** Quanto pesa la mappa: misurato, e cambia poco da un mese all'altro. */
        private const val DOWNLOAD = 2_300_000_000L
        private const val ROOM = 3_900_000_000L
        private const val STALE_DAYS = 5
        private const val STUCK = "Per ora senza internet i percorsi e i ricalcoli non funzionano: su questo telefono il calcolo ha fatto chiudere l'app più volte, e l'ho spento. " +
            "La mappa si vede lo stesso. Ci riprovo con la prossima versione dell'app."
        fun giga(b: Long): String = String.format(Locale.ITALIAN, "%.1f GB", b / 1e9)
    }
}
