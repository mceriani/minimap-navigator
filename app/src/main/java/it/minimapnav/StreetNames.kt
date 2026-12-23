package it.minimapnav

/**
 * Nomi di vie accorciati quando non ci stanno: si toglie prima quello che serve meno a riconoscere la via. Da "Via Monsignor
 * Giovanni Battista Montini" restano "Via Mons. Giovanni Battista Montini" e poi "Via Mons. G. B. Montini": il cognome c'è sempre.
 */
object StreetNames {
    /** Il testo intero e poi le versioni via via più corte. Può avere altro davanti, vedi [BEFORE]. */
    fun shorter(s: String): List<String> {
        val titles = roman(s.replaceWords(ROADS).replaceWords(TITLES))
        val initials = initials(titles)
        val types = initials.replaceWords(TYPES)
        val saints = types.replace(Regex("(?<!\\S)(San|Santa|Santo) "), "S. ").replace(Regex(" [Pp]rivat[ao](?= )"), "")
        return listOf(s, titles, initials, types, saints, surnameOnly(s) ?: firstOfTwo(saints)).distinct()
    }

    /** L'ultima possibilità per le vie dedicate a una persona: "Via Camillo Benso conte di Cavour" diventa "Via Cavour". */
    private fun surnameOnly(s: String): String? {
        val before = BEFORE.find(s)?.value.orEmpty()
        val words = s.substring(before.length).split(' ')
        val person = words.drop(1).any { it in GIVEN || it in TITLES }
        if (!person || words.size < 3 || hasSaint(words) || "e" in words || words.last().matches(NUMERAL)) return null
        // Fanno parte del cognome anche "Dalla" Chiesa, "de la" Barca e "Melzi" d'Eril; "di" minuscolo ("conte di Cavour") no.
        var from = words.size - 1
        while (from > 1 && (words[from - 1] in PARTICLES || words[from].startsWith("d'"))) from--
        return before + (words.take(1) + words.drop(from)).joinToString(" ").replaceWords(TYPES)
    }

    /** Per le vie con due nomi il primo: "Via F.lli Cervi e Martiri della Libertà" diventa "Via F.lli Cervi". */
    private fun firstOfTwo(s: String): String {
        val first = s.substringBefore(" e ")
        val last = first.substringAfterLast(' ')
        return if (last in GIVEN || last.endsWith(".")) s else first
    }

    /** I papi e i re: "Papa Giovanni Ventitreesimo" diventa "Papa Giovanni XXIII". Solo dopo un nome: "Via Quarto" è un'altra cosa. */
    private fun roman(s: String): String {
        val words = s.split(' ')
        val number = ORDINALS[words.last()]
        return if (number != null && words.size > 2 && words[words.size - 2] in GIVEN) (words.dropLast(1) + number).joinToString(" ") else s
    }

    // I santi si riconoscono dal nome: "Via San Giovanni Battista" resta com'è.
    private fun hasSaint(words: List<String>) = words.any { it in SAINTS || it.startsWith("Sant'") || it.startsWith("Sant’") }

    private fun String.replaceWords(short: Map<String, String>) =
        short.entries.fold(this) { t, (long, brief) -> t.replace(Regex("(?<!\\S)$long(?!\\S)"), brief) }

    private fun initials(s: String): String {
        val words = s.split(' ')
        if (hasSaint(words)) return s
        // L'ultima parola è il cognome, anche quando dopo c'è un numero: "Corso V. Emanuele II".
        val last = words.indexOfLast { !it.matches(NUMERAL) }
        return words.mapIndexed { i, w -> if (i < last && w in GIVEN) "${w[0]}." else w }.joinToString(" ")
    }

    /** Quello che può stare davanti al nome: "2ª uscita · Via Roma", "su Via Roma". */
    private val BEFORE = Regex("^(.* · |su )")
    private val ORDINALS = mapOf(
        "Primo" to "I", "Secondo" to "II", "Terzo" to "III", "Quarto" to "IV", "Quinto" to "V", "Sesto" to "VI", "Settimo" to "VII",
        "Ottavo" to "VIII", "Nono" to "IX", "Decimo" to "X", "Undicesimo" to "XI", "Dodicesimo" to "XII", "Tredicesimo" to "XIII",
        "Quattordicesimo" to "XIV", "Quindicesimo" to "XV", "Sedicesimo" to "XVI", "Ventitreesimo" to "XXIII")
    private val NUMERAL = Regex("[IVXL]+|" + ORDINALS.keys.joinToString("|"))
    private val PARTICLES = setOf("Da", "Dal", "Dalla", "De", "Dei", "Del", "Della", "Di", "La", "Li", "Lo",
        "de", "dei", "del", "della", "dalla", "la")
    private val SAINTS = setOf("San", "Santa", "Santo", "Santi", "Sante", "S.", "Beato", "Beata", "Madonna", "Immacolato", "Immacolata", "Regina")
    private val ROADS = mapOf("Strada Provinciale" to "SP", "Strada Statale" to "SS", "Strada Regionale" to "SR", "Strada Comunale" to "SC")
    private val TITLES = mapOf(
        "Monsignor" to "Mons.", "Monsignore" to "Mons.", "Cardinale" to "Card.", "Cardinal" to "Card.", "Generale" to "Gen.",
        "Colonnello" to "Col.", "Capitano" to "Cap.", "Tenente" to "Ten.", "Sergente" to "Serg.", "Maresciallo" to "M.llo",
        "Ammiraglio" to "Amm.", "Professoressa" to "Prof.ssa", "Professore" to "Prof.", "Professor" to "Prof.", "Dottore" to "Dott.", "Dottor" to "Dott.",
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
        "Stefano Teodoro Teresa Tito Tommaso Torquato Tullio Ugo Umberto Urbano Valentino Vincenzo Virgilio Vitaliano Vittorio Vittoria " +
        "Amadeus Anselmo Bettino Clelia Duccio Erasmo Fabrizio Fitzgerald Giampietro Giocondo Giovannino Gregorio Isaia John Karamchand Laura " +
        "Luther Maddalena Martin Massimiliano Mohandas Osvalda Ottaviano Reginaldo Rosina Tancredi Terenzio Uberto Wolfgang").split(' ').toSet()
}
