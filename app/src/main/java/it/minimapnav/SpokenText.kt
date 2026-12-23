package it.minimapnav

import java.util.Locale

/**
 * Parole da dire: nomi di vie, sigle, numeri e distanze scritti come si pronunciano. I dati della mappa contengono abbreviazioni
 * ("Via G. Verdi", "Via S. Anna"), numeri romani ("Via XX Settembre", "Via Pio XI") e sigle ("SS36") che lette così sono sbagliate.
 */
object SpokenText {
    private val UNITS = listOf("zero", "uno", "due", "tre", "quattro", "cinque", "sei", "sette", "otto", "nove", "dieci", "undici",
        "dodici", "tredici", "quattordici", "quindici", "sedici", "diciassette", "diciotto", "diciannove")
    private val TENS = listOf("", "", "venti", "trenta", "quaranta", "cinquanta", "sessanta", "settanta", "ottanta", "novanta")
    private val ORDINALS = listOf("", "primo", "secondo", "terzo", "quarto", "quinto", "sesto", "settimo", "ottavo", "nono", "decimo")

    /** Numero in lettere, fino a 999.999. */
    fun number(n: Int): String {
        require(n in 0..999_999) { "Numero fuori misura: $n" }
        return when {
            n < 20 -> UNITS[n]
            n < 100 -> {
                val u = n % 10
                val t = TENS[n / 10]
                // Ventuno e ventotto perdono la vocale, ventitré prende l'accento.
                (if (u == 1 || u == 8) t.dropLast(1) else t) + when (u) { 0 -> ""; 3 -> "tré"; else -> UNITS[u] }
            }
            n < 1000 -> (if (n / 100 == 1) "" else UNITS[n / 100]) + "cento" + tail(n % 100)
            else -> (if (n / 1000 == 1) "mille" else number(n / 1000).replace("tré", "tre") + "mila") + tail(n % 1000)
        }
    }

    private fun tail(n: Int) = when (n) { 0 -> ""; 3 -> "tré"; else -> number(n) }

    /** Primo, secondo, ventitreesimo; al femminile per le uscite: prima, seconda. */
    fun ordinal(n: Int, feminine: Boolean = false): String {
        val m = if (n in 1..10) ORDINALS[n] else {
            val c = number(n)
            when {
                // Ventitré e ventisei tengono la loro vocale finale, gli altri la perdono.
                n % 10 == 3 && n % 100 != 13 -> c.dropLast(1) + "eesimo"
                n % 10 == 6 && n % 100 != 16 -> c + "esimo"
                c.endsWith("mille") -> c.dropLast(1) + "esimo"
                else -> c.dropLast(1) + "esimo"
            }
        }
        return if (feminine) m.dropLast(1) + "a" else m
    }

    /** Una distanza come la direbbe una persona: "ottanta metri", "trecento metri", "un chilometro e mezzo". */
    fun distance(m: Double): String {
        if (m < 975) return number(roundMeters(m)) + " metri"
        val half = Math.round(m / 500).toInt()
        if (m >= 9_750) return number(Math.round(m / 1000).toInt()) + " chilometri"
        val km = if (half / 2 == 1) "un chilometro" else number(half / 2) + " chilometri"
        return if (half % 2 == 1) "$km e mezzo" else km
    }

    /** I metri che si dicono: decine sotto i 100, poi cinquantine. Mai zero. */
    fun roundMeters(m: Double): Int =
        if (m < 95) (Math.round(m / 10) * 10).toInt().coerceAtLeast(10) else (Math.round(m / 50) * 50).toInt()

    /** Parole che in un nome di via si trovano abbreviate. Le chiavi sono senza punti e in minuscolo. */
    private val SHORT = mapOf(
        "f.lli" to "fratelli", "flli" to "fratelli", "fll" to "fratelli", "dott" to "dottor", "dr" to "dottor", "ing" to "ingegner", "avv" to "avvocato",
        "prof" to "professor", "mons" to "monsignor", "gen" to "generale", "cap" to "capitano", "cav" to "cavalier", "col" to "colonnello",
        "ten" to "tenente", "serg" to "sergente", "magg" to "maggiore", "mar" to "maresciallo", "on" to "onorevole", "sen" to "senatore",
        "card" to "cardinal", "arch" to "architetto", "geom" to "geometra", "rag" to "ragionier", "comm" to "commendator",
        "str" to "strada", "loc" to "località", "fraz" to "frazione", "pza" to "piazza", "p.za" to "piazza", "p.zza" to "piazza", "p.le" to "piazzale", "ple" to "piazzale",
        "pzza" to "piazza", "v.le" to "viale", "vle" to "viale", "v" to "via", "c.so" to "corso", "cso" to "corso", "l.go" to "largo", "lgo" to "largo",
        "vic" to "vicinale", "com" to "comunale", "prov" to "provinciale", "nazion" to "nazionale", "priv" to "privata", "trav" to "traversa",
        "ss.ma" to "santissima", "ss.mo" to "santissimo", "b.v" to "beata vergine", "b.ta" to "borgata")

    private val MONTHS = setOf("gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio", "agosto", "settembre", "ottobre",
        "novembre", "dicembre")
    /** Dopo un numero romano queste parole si contano ("cinque giornate"), non si mettono in ordine. */
    private val COUNTED = MONTHS + setOf("giornate", "martiri", "vie", "ponti", "torri", "case")

    /** Nomi di santi maschili che finiscono in "a", e santi che si chiamano "Santo". */
    private val MALE_A = setOf("andrea", "nicola", "luca", "mattia", "elia", "geremia", "zaccaria", "isaia", "gerolamo")

    /** Tipi di strada femminili: davanti a loro un numero d'ordine è femminile ("traversa seconda"). */
    private val FEMININE = setOf("traversa", "strada", "via", "calle", "rampa", "contrada", "località", "zona", "salita")

    /** Tipi di strada con cui si dice "in": "gira a destra in via Verdi". */
    private val IN_TYPES = setOf("via", "viale", "corso", "piazza", "piazzale", "piazzetta", "largo", "vicolo", "strada", "contrada", "viottolo",
        "località", "borgo", "galleria", "calle", "salita", "vico", "stradone", "frazione", "stradella", "viuzza", "stradina", "borgata")
    /** Strade su cui si sta "sopra", con l'articolo già attaccato alla preposizione. */
    private val ON_TYPES = mapOf("tangenziale" to "sulla ", "circonvallazione" to "sulla ", "superstrada" to "sulla ", "statale" to "sulla ",
        "provinciale" to "sulla ", "regionale" to "sulla ", "autostrada" to "sull'", "autostrade" to "sulle ", "raccordo" to "sul ", "ponte" to "sul ",
        "cavalcavia" to "sul ", "sottopasso" to "nel ", "lungolago" to "sul ", "lungomare" to "sul ", "lungofiume" to "sul ", "traforo" to "nel ",
        "variante" to "sulla ", "bretella" to "sulla ", "rampa" to "sulla ", "sopraelevata" to "sulla ", "litoranea" to "sulla ", "piazzola" to "nella ")

    // Preparate una volta sola: i nomi si rileggono a ogni aggiornamento della posizione.
    private val SEVERAL = Regex("\\s*/\\s*|\\s+[-–]\\s+|\\s*;\\s*")
    private val JUNCTION = Regex("\\bsvinc", RegexOption.IGNORE_CASE)
    private val HOUSE = Regex(",\\s*\\d+\\s*\\p{L}?$")
    private val NOTES = Regex("\\([^)]*\\)")
    private val QUOTES = Regex("[\"“”«»]")
    private val STUCK_DOT = Regex("\\.(?=\\p{Lu})")
    private val SPACES = Regex("\\s+")
    private val ROMAN = Regex("(?=[MDCLXVI])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")
    private val NUMBERED = Regex("strada (statale|provinciale|regionale)\\b.*", RegexOption.IGNORE_CASE)

    /** Nome della via come si pronuncia, senza cambiare la mappa: qui serve solo alla voce. */
    fun street(raw: String): String {
        var name = raw.trim()
        if (name.isEmpty()) return ""
        // "Via Roma / Romstraße", "Bahnhofstraße - Via Stazione": una lingua sola, quella con un tipo di strada italiano.
        val parts = name.split(SEVERAL).filter { it.isNotBlank() }
        name = parts.firstOrNull { firstWord(it) in IN_TYPES || firstWord(it) in ON_TYPES } ?: parts.firstOrNull() ?: return ""
        // Nomi tecnici degli svincoli ("A4 Svinc. direz. A52 nord") e soli numeri: a chi guida non dicono niente.
        if ('>' in name || JUNCTION.containsMatchIn(name) || name.none { it.isLetter() }) return ""
        // Il numero civico finito dentro il nome: "Alzaia Naviglio Pavese,60".
        name = name.replace(HOUSE, "")
        // "(già Via Roma)", "(privata)": spiegazioni, non nome. Le virgolette dei soprannomi non si dicono.
        name = name.replace(NOTES, " ").replace(QUOTES, " ").replace('’', '\'').replace('`', '\'')
        // "G.Verdi" e "S.Anna" attaccati: spazio dopo il punto, ma "F.lli" e "C.so" restano interi.
        name = name.replace(STUCK_DOT, ". ")
        val words = name.split(SPACES).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for ((i, w) in words.withIndex()) {
            val next = words.getOrNull(i + 1)
            val key = w.lowercase(Locale.ITALIAN).trimEnd('.', ',')
            val dotted = w.endsWith(".")
            val said = when {
                key == "s" && dotted -> saint(next)
                key == "ss" || key == "s.s" -> saints(next)
                // Iniziale del nome di battesimo: "Via G. Verdi" si dice via Verdi. La "V." all'inizio è "via".
                key.length == 1 && dotted && !(i == 0 && key == "v") -> if (next == null) w.trimEnd('.') else ""
                (dotted || '.' in w || key in setOf("flli", "vle", "cso", "pza", "pzza", "lgo")) && key in SHORT -> SHORT[key]!!
                else -> numeral(w, words.getOrNull(i - 1), next)
            }
            if (said.isNotEmpty()) out.add(said)
        }
        if (out.isEmpty()) return ""
        // "Via" in mezzo alla frase è minuscola: per la pronuncia non cambia, ma le frasi uguali restano uguali.
        val first = out[0].lowercase(Locale.ITALIAN)
        if (first in IN_TYPES || first in ON_TYPES) out[0] = first
        return out.joinToString(" ") { shout(it) }.replace("Sant' ", "Sant'")
    }

    private fun firstWord(s: String) = s.trim().substringBefore(' ').lowercase(Locale.ITALIAN).let { SHORT[it.trimEnd('.')] ?: it }

    /** "S. Anna" → "Sant'Anna", "S. Maria" → "Santa Maria", "S. Stefano" → "Santo Stefano". */
    private fun saint(next: String?): String {
        val n = next?.lowercase(Locale.ITALIAN)?.trimEnd('.', ',') ?: return "San"
        return when {
            n[0] in "aeiouàèéìòù" -> "Sant'"
            n.startsWith("st") || n.startsWith("sp") -> "Santo"
            n.endsWith("a") && n !in MALE_A -> "Santa"
            else -> "San"
        }
    }

    /** "SS. Trinità" è la Santissima, "SS. Pietro e Paolo" sono i santi. */
    private fun saints(next: String?): String = when (next?.lowercase(Locale.ITALIAN)) {
        "trinità", "trinita", "trinita'", "annunziata", "vergine", "concezione" -> "Santissima"
        "crocifisso", "sacramento", "salvatore", "redentore", "rosario", "nome" -> "Santissimo"
        else -> "Santi"
    }

    /** Numeri arabi e romani in lettere; il resto passa com'è. */
    private fun numeral(w: String, prev: String?, next: String?): String {
        val bare = w.trimEnd(',', '.')
        val mark = bare.trimEnd('°', 'º', 'ª', '^')
        val ordered = mark.length < bare.length
        val feminine = bare.endsWith('ª') || (prev?.lowercase(Locale.ITALIAN) in FEMININE)
        val before = next?.lowercase(Locale.ITALIAN)?.trimEnd(',', '.')
        val n = mark.toIntOrNull()?.takeIf { it in 1..9999 && !mark.startsWith("0") } ?: roman(mark)?.takeIf { v ->
            // Una lettera sola può essere davvero una lettera ("Strada C") o un articolo ("Via I Platani").
            mark.length > 1 || ordered || before in COUNTED ||
                (mark != "C" && mark != "L" && mark != "D" && mark != "M" && next == null && prev != null && prev.lowercase(Locale.ITALIAN) !in IN_TYPES)
        } ?: return w
        val arabic = mark[0].isDigit()
        return when {
            n == 1 && before in MONTHS -> "primo"
            before in COUNTED -> number(n)
            ordered -> ordinal(n, feminine)
            arabic -> number(n)
            // "Vittorio Emanuele II", "Pio XI"; davanti a un nome invece è un reparto: "Via III Armata".
            next == null -> ordinal(n, feminine)
            before!!.endsWith("a") -> ordinal(n, true)
            else -> ordinal(n)
        }
    }

    /** Valore di un numero romano scritto bene, altrimenti null ("MILANO", "IIII", "LC"). */
    fun roman(s: String): Int? {
        if (!ROMAN.matches(s)) return null
        val v = s.map { mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)[it]!! }
        return v.indices.sumOf { if (it + 1 < v.size && v[it] < v[it + 1]) -v[it] else v[it] }
    }

    /** "MILANO" sui cartelli è tutto maiuscolo: scritto così la voce potrebbe leggerlo lettera per lettera. */
    private fun shout(w: String): String =
        if (w.length > 3 && w.all { it.isUpperCase() || it == '\'' }) w[0] + w.substring(1).lowercase(Locale.ITALIAN) else w

    private val REF = Regex("(A|RA|SS|SR|SP|SC|SGC|NSA|T|E)\\s*(EX\\s*SS\\s*)?(\\d{1,4})\\s*(BIS|DIR|VAR|TER|RACC)?.*", RegexOption.IGNORE_CASE)

    /** Sigla della strada con la sua preposizione: "sull'autostrada A quattro", "sulla statale trentasei". Vuoto se non si dice. */
    fun ref(raw: String): String {
        val m = REF.matchEntire(raw.substringBefore(';').trim()) ?: return ""
        val n = number(m.groupValues[3].toInt())
        val more = when (m.groupValues[4].uppercase()) { "BIS" -> " bis"; "TER" -> " ter"; "DIR" -> " diramazione"; "VAR" -> " variante"; else -> "" }
        // Sui cartelli "SP ex SS 35": tutti la conoscono ancora come la statale.
        if (m.groupValues[2].isNotEmpty()) return "sulla ex statale $n$more"
        return when (m.groupValues[1].uppercase()) {
            "A" -> "sull'autostrada A $n$more"
            "RA" -> "sul raccordo $n$more"
            "SS" -> "sulla statale $n$more"
            "SR" -> "sulla regionale $n$more"
            "SP" -> "sulla provinciale $n$more"
            // Strade europee, comunali e codici interni non stanno sui cartelli in un modo che aiuti.
            else -> ""
        }
    }

    /**
     * Dove porta la manovra: "in via Verdi", "sull'autostrada A quattro". Un nome di tipo sconosciuto ("Alzaia Naviglio Grande")
     * si aggiunge dopo una virgola, che è sempre italiano corretto. Comincia già con lo spazio o la virgola.
     */
    fun into(street: String, ref: String): String {
        // Una strada senza nome ha la sigla anche al posto del nome.
        val coded = REF.matches(street.trim())
        val road = ref(ref).ifEmpty { if (coded) ref(street) else "" }
        val s = if (coded) "" else street(street)
        // In autostrada sul cartello c'è la sigla, non "Autostrada dei Laghi"; le tangenziali invece le chiamano tutti per nome.
        if (road.startsWith("sull'autostrada") && !s.startsWith("tangenziale")) return " $road"
        if (s.isEmpty()) return if (road.isEmpty()) "" else " $road"
        val type = s.substringBefore(' ').lowercase(Locale.ITALIAN)
        // "Strada Statale 36", "Strada Provinciale 14" sono la sigla scritta per esteso.
        if (type == "strada" && NUMBERED.matches(s)) return if (road.isEmpty()) " sulla $s" else " $road"
        return when (type) {
            in IN_TYPES -> " in $s"
            in ON_TYPES -> " ${ON_TYPES[type]}$s"
            else -> ", $s"
        }
    }

    /** La direzione dei cartelli: al massimo due luoghi, "verso Milano e Venezia". */
    fun toward(raw: String): String {
        val places = raw.replace(" - ", ";").split(';', ',').map { street(it) }.filter { it.isNotEmpty() && REF.matchEntire(it) == null }.distinct().take(2)
        return if (places.isEmpty()) "" else " verso " + places.joinToString(" e ")
    }
}
