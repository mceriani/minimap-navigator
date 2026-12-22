package it.minimapnav

/**
 * Nomi di vie accorciati quando non ci stanno: si toglie prima quello che serve meno a riconoscere la via. Da "Via Monsignor
 * Giovanni Battista Montini" restano "Via Mons. Giovanni Battista Montini" e poi "Via Mons. G. B. Montini": il cognome c'è sempre.
 */
object StreetNames {
    /** Il testo intero e poi le versioni via via più corte. Può avere altro davanti, come "2ª uscita · ". */
    fun shorter(s: String): List<String> {
        val titles = s.replaceWords(ROADS).replaceWords(TITLES)
        val initials = initials(titles)
        return listOf(s, titles, initials, initials.replaceWords(TYPES)).distinct()
    }

    private fun String.replaceWords(short: Map<String, String>) =
        short.entries.fold(this) { t, (long, brief) -> t.replace(Regex("(?<!\\S)$long(?!\\S)"), brief) }

    private fun initials(s: String): String {
        val words = s.split(' ')
        // I santi si riconoscono dal nome: "Via San Giovanni Battista" resta com'è.
        if (words.any { it in SAINTS || it.startsWith("Sant'") || it.startsWith("Sant’") }) return s
        // L'ultima parola è il cognome, anche quando dopo c'è un numero: "Corso V. Emanuele II".
        val last = words.indexOfLast { !it.matches(ROMAN) }
        return words.mapIndexed { i, w -> if (i < last && w in GIVEN) "${w[0]}." else w }.joinToString(" ")
    }

    private val ROMAN = Regex("[IVXL]+")
    private val SAINTS = setOf("San", "Santa", "Santo", "Santi", "Sante", "S.", "Beato", "Beata", "Madonna")
    private val ROADS = mapOf("Strada Provinciale" to "SP", "Strada Statale" to "SS", "Strada Regionale" to "SR", "Strada Comunale" to "SC")
    private val TITLES = mapOf(
        "Monsignor" to "Mons.", "Monsignore" to "Mons.", "Cardinale" to "Card.", "Cardinal" to "Card.", "Generale" to "Gen.",
        "Colonnello" to "Col.", "Capitano" to "Cap.", "Tenente" to "Ten.", "Sergente" to "Serg.", "Maresciallo" to "M.llo",
        "Ammiraglio" to "Amm.", "Professore" to "Prof.", "Professor" to "Prof.", "Dottore" to "Dott.", "Dottor" to "Dott.",
        "Ingegnere" to "Ing.", "Ingegner" to "Ing.", "Avvocato" to "Avv.", "Architetto" to "Arch.", "Presidente" to "Pres.",
        "Senatore" to "Sen.", "Onorevole" to "On.", "Fratelli" to "F.lli", "Brigadiere" to "Brig.", "Commendatore" to "Comm.")
    private val TYPES = mapOf(
        "Viale" to "V.le", "Piazza" to "P.za", "Piazzale" to "P.le", "Corso" to "C.so", "Largo" to "L.go", "Vicolo" to "V.lo",
        "Strada" to "Str.", "Contrada" to "C.da", "Circonvallazione" to "Circ.")
    private val GIVEN = ("Achille Adolfo Agostino Alberto Alcide Aldo Alessandro Alfonso Alfredo Amedeo Amerigo Andrea Angelo Anna Antonio " +
        "Armando Arnaldo Arrigo Arturo Attilio Augusto Aurelio Baldassarre Bartolomeo Battista Benedetto Benvenuto Bernardino Bernardo Bruno " +
        "Camillo Carlo Carla Caterina Cesare Clemente Cosimo Costantino Cristoforo Damiano Daniele Dante Dino Domenico Edmondo Edoardo " +
        "Eleonora Elena Elio Emanuele Emilio Emma Enea Enrico Enzo Ercole Ermenegildo Ernesto Ettore Eugenio Fabio Faustino Fausto Federico " +
        "Felice Ferdinando Ferruccio Filippo Flavio Francesco Francesca Franco Gabriele Gaetano Galeazzo Galileo Gaspare Gerolamo " +
        "Giacinto Giacomo Giambattista Giancarlo Gian Gianni Gino Gioacchino Giordano Giorgio Giosuè Giovanna Giovanni Girolamo Giulia Giuliano " +
        "Giulio Giuseppe Giuseppina Giustino Grazia Guglielmo Guido Gustavo Ignazio Ippolito Jacopo Lazzaro Leonardo Leone Leopoldo Lodovico " +
        "Lorenzo Luca Luciano Lucio Ludovico Luigi Luigia Luisa Marcello Marco Maria Mario Martino Massimo Matilde Matteo Maurizio Michelangelo " +
        "Michele Natale Nazario Niccolò Nicola Nino Oreste Orazio Ottavio Pandolfo Paolo Pasquale Pellegrino Piero Pier Pierluigi Pietro Pio " +
        "Raffaele Raffaello Renato Riccardo Roberto Rodolfo Romolo Rosa Rosalba Ruggero Salvatore Sandro Saverio Sebastiano Silvio Simone " +
        "Stefano Teodoro Teresa Tito Tommaso Torquato Tullio Ugo Umberto Urbano Valentino Vincenzo Virgilio Vitaliano Vittorio Vittoria").split(' ').toSet()
}
