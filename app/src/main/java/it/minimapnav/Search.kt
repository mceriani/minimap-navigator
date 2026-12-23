package it.minimapnav

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Un posto trovato dalla ricerca. */
class Place(
    /** "Via Roma 12", "Stazione Centrale", "Lodi". */
    val name: String,
    /** Dove si trova: "Sesto San Giovanni, Milano". Per un locale c'è anche la via. */
    val where: String,
    val at: LL,
    /** Il numero civico chiesto e non trovato: si arriva alla via, o al numero scritto in [name], e va detto. Null se non manca niente. */
    val missingNumber: String? = null,
    /** Il comune scritto in cui questa via non c'è: il posto è in un altro, e va detto. Null se torna tutto. */
    val notIn: String? = null,
    /** Il comune, quando somiglia soltanto a quello scritto: "Lodi" e "Lodi Vecchio". Va detto quale dei due è. */
    val actually: String? = null,
    /** Con [missingNumber], il numero più vicino a cui si arriva: "14". Null se si arriva in un punto della via. */
    val reached: String? = null,
) {
    /** Quello che non corrisponde a quanto si è scritto, vuoto se torna tutto. */
    val warning: String get() = (town + listOfNotNull(missingNumber?.let { "il numero $it non c'è, si arriva $end" })).joinToString(", ")

    /** Lo stesso alla partenza, dove c'è una riga sola e la fine può essere tagliata: "Si arriva al 14, non al 12". */
    val notice: String get() = (listOfNotNull(missingNumber?.let { "si arriva $end, non ${to(it)}" }) + town).joinToString(", ").replaceFirstChar { it.uppercase() }

    private val end get() = reached?.let(::to) ?: "nella via"

    private val town get() = listOfNotNull(notIn?.let { "non è a $it" }, actually?.let { "è a $it" })

    /** "Al 12", ma "all'1", "all'8" e "all'11". */
    private fun to(n: String) = if (n.startsWith("8") || n.takeWhile { it.isDigit() } in setOf("1", "11")) "all'$n" else "al $n"
}

/**
 * Quello che si è scritto, diviso: "v.le Monza 12/a, 20127 Milano" è la via "viale monza", il numero "12a" e il luogo "milano". Se non si
 * capisce dove finisce la via, [street] ha tutte le parole e [town] nessuna.
 */
private class Asked(text: String, placeName: Set<String> = emptySet()) {
    val words = words(text)
    private val house = HOUSE.findAll(text).lastOrNull()
    val number: String? = house?.let { tidy(it.groupValues[1]) }
    /** Senza il numero. */
    val bare = house?.let { (text.substring(0, it.groups[1]!!.range.first).trimEnd(' ', ',') + text.substring(it.range.last + 1)).trim() } ?: text
    val street: List<String>
    val town: List<String>
    /** Il luogo come è stato scritto. */
    val townText: String
    /** Quello che sta davanti alla via: il comune, "Lecco via Digione 4", o un negozio, "Esselunga, viale Piave 38". */
    val front: List<String>

    init {
        // Dopo il numero o la virgola c'è il luogo. Può stare anche davanti: "Lecco via Digione 4".
        val comma = text.indexOf(',').takeIf { house == null && it > 0 && words(text.substring(0, it)).firstOrNull() in KINDS }
        val end = house?.groups?.get(1)?.range?.first ?: comma ?: text.length
        val rest = house?.let { text.substring(it.range.last + 1) } ?: comma?.let { text.substring(it + 1) } ?: ""
        val before = Regex("\\S+").findAll(text.substring(0, end)).toList()
        val kind = if (end == text.length) 0 else before.indexOfFirst { words(it.value).firstOrNull() in KINDS }.coerceAtLeast(0)
        street = before.drop(kind).flatMap { words(it.value) }
        front = before.take(kind).flatMap { words(it.value) }
        townText = capitals(place((before.take(kind).map { it.value }.filter { w -> words(w).none { it in placeName } } + rest).joinToString(" ")))
        town = words(townText)
    }

    /** Quante parole mancano rispetto a [name]: per "via Garibaldi" va bene "Via Giuseppe Garibaldi", per "via Dante" "Via Dante Alighieri". Null se è un'altra via. */
    fun lacking(name: String): Int? = lacking(name) { a, b -> a == b }

    /** Come [lacking], ma passa sopra a un errore di battitura: "via Garibladi". */
    fun lackingWithTypos(name: String): Int? = lacking(name, ::alike)

    /** Le parole scritte che nel nome della via non ci sono: in "via Garibaldi Lodi 5" il comune è finito lì. */
    fun left(name: String): List<String> = words(name).map { NUMERALS[it] ?: it }.let { w -> street.filter { it !in KINDS && (NUMERALS[it] ?: it) !in w } }

    private fun lacking(name: String, same: (String, String) -> Boolean): Int? {
        val w = words(name).map { NUMERALS[it] ?: it }
        val asked = street.map { NUMERALS[it] ?: it }
        val kind = asked.firstOrNull()?.takeIf { it in KINDS }
        if (w.isEmpty() || kind != null && w.first() != kind) return null
        val core = asked.filter { it !in KINDS }
        fun typed(x: String) = asked.any { same(it, x) }
        val shorter = typed(w.first()) && typed(w.last())
        return if (core.isNotEmpty() && core.all { c -> w.any { same(c, it) } } || shorter) w.count { !typed(it) } else null
    }

    /** "Via 8 Marzo 1908" e "12 Apostoli": il numero è nel nome del posto, che deve avere anche il resto. */
    fun numberIsIn(name: String, isStreet: Boolean): Boolean {
        val w = words(name)
        val core = street.filter { it !in KINDS }
        // In "via 4 Novembre 4" il nome ha già il suo.
        return number !in street && number in w && if (isStreet) w.containsAll(core) else (core + town).any { it in w }
    }

    companion object {
        private val SMALL_WORDS = setOf("di", "de", "del", "della", "dello", "dei", "degli", "delle", "da", "d", "l", "la", "le", "il", "lo", "i")
        private val SHORT = mapOf("s" to "san", "sant" to "san", "santo" to "san", "santa" to "san", "v" to "via", "vle" to "viale", "cso" to "corso", "pza" to "piazza", "pzza" to "piazza", "ple" to "piazzale", "lgo" to "largo", "ss" to "statale", "sp" to "provinciale")
        /** "Via 4 Novembre" e "Via Quattro Novembre" sono la Via IV Novembre. Da solo "v" vuol dire "via". */
        private val NUMERALS = mapOf("primo" to "1", "due" to "2", "ii" to "2", "tre" to "3", "iii" to "3", "quattro" to "4", "iv" to "4", "cinque" to "5", "otto" to "8", "viii" to "8",
            "undici" to "11", "xi" to "11", "venti" to "20", "xx" to "20", "ventidue" to "22", "xxii" to "22", "ventiquattro" to "24", "xxiv" to "24", "venticinque" to "25", "xxv" to "25")

        /** La stessa parola con una lettera sbagliata, in più, in meno o scambiata con la vicina. Le parole corte e i numeri devono essere uguali. */
        fun alike(a: String, b: String): Boolean {
            if (a == b) return true
            if (minOf(a.length, b.length) < 5 || abs(a.length - b.length) > 1 || a.any { it.isDigit() }) return false
            val start = a.commonPrefixWith(b).length
            val end = a.substring(start).commonSuffixWith(b.substring(start)).length
            val x = a.substring(start, a.length - end)
            val y = b.substring(start, b.length - end)
            return x.length <= 1 && y.length <= 1 || x.length == 2 && y == x.reversed()
        }

        private val KINDS = setOf("via", "viale", "corso", "piazza", "piazzale", "largo", "vicolo", "strada", "alzaia", "ripa", "lungarno", "lungolago", "contrada", "localita", "frazione", "statale", "provinciale")
        /** Un numero dopo una parola, e non subito dopo "via" o "corso": lì è il nome. Di "12/14" conta il primo. Dopo può esserci il CAP. */
        private val HOUSE = Regex("(?i)(?<!\\p{L})(?!(?:via|viale|corso|piazza|piazzale|largo|vicolo|strada|ss|sp|sr)\\.?,?\\s)\\p{L}[\\p{L}.']*\\.?,?\\s+" +
            "(\\d{1,4}(?:\\s?[/ -]?\\s?(?:[a-zA-Z]|bis|ter))?)(?:\\s?[/-]\\s?\\d{1,4})?(?=\\s*(?:,|$)|\\s+(?:-\\s+)?(?:\\d{5}(?!\\d)|\\p{L}{2,}|\\p{L}['’]|s\\.))")
        private val HOUSE_SIGN = Regex("(?i)(?<=\\p{L}|,)\\s+n(?:umero\\s|r?[.°º])\\s*(?=\\d)")
        /** "v.Roma", senza lo spazio. */
        private val GLUED = Regex("(?i)(?<![\\p{L}\\d])((?:s|v|v\\.?le|c\\.?so|p\\.?z?za|p\\.?le|l\\.?go)\\.)(?=\\p{L}{3,})")
        /** Dentro il palazzo in auto non ci si va, e quel numero non è il civico. */
        private val INSIDE = Regex("(?i)(?<=\\d[a-z]?),?\\s+(?:int|interno|scala|piano)\\.?\\s*\\w{1,3}(?!\\w)")
        private val ABBREVIATION = Regex("(?i)(?<![\\p{L}\\d])(v\\.?le|c\\.?so|p\\.?z?za|p\\.?le|l\\.?go|v)\\.?(?=\\s+\\p{L})")

        fun tidy(n: String) = n.lowercase().replace(Regex("[\\s/-]"), "")

        /** Le parole che contano, senza accenti e con le abbreviazioni sciolte: "V.le dell'Industria" dà viale, industria. */
        fun words(t: String): List<String> = Normalizer.normalize(t.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
            .replace(Regex("(?<=\\p{L})\\.(?=\\p{L})"), "").split(Regex("[^\\p{L}\\d]+")).filter { it.isNotEmpty() && it !in SMALL_WORDS }.map { SHORT[it] ?: it }

        /** Il servizio non conosce le abbreviazioni: "v.le Lombardia n. 3" diventa "viale Lombardia 3". */
        fun spelled(q: String): String = ABBREVIATION.replace(HOUSE_SIGN.replace(GLUED.replace(INSIDE.replace(q, ""), "$1 "), " ")) { SHORT[it.value.lowercase().replace(".", "")] ?: it.value }

        private val SMALL = setOf("d", "di", "de", "del", "dell", "della", "dei", "degli", "delle", "in", "nel", "nell", "nella", "al", "all", "alla", "con", "e", "su", "sul", "sull", "sulla")

        /** Un luogo scritto in fretta, come si scrive: "cassano d'adda" diventa "Cassano d'Adda". */
        fun capitals(t: String): String = Regex("\\p{L}+").replace(t) { w ->
            val s = w.value.lowercase()
            if (w.range.first > 0 && s in SMALL) s else s.replaceFirstChar(Char::uppercase)
        }

        /** Il luogo senza CAP, sigla della provincia e segni attorno: "- 20099 Sesto San Giovanni MI" dà "Sesto San Giovanni". */
        private fun place(t: String): String = t.replace(Regex("(?<!\\d)\\d{5}(?!\\d)"), " ").replace(Regex("(?i)[,\\s]+\\(?[a-z]{2}\\)?\\s*$"), "")
            .replace(Regex("(?i),?\\s*italia\\s*$"), "").trim { !it.isLetterOrDigit() }.replace(Regex("\\s+"), " ")
    }
}

/** Chi cerca i posti: il servizio in rete o, più avanti, l'indice dentro il telefono. */
fun interface PlaceSearch {
    /** I posti che corrispondono, prima i migliori. Va chiamata fuori dal thread che disegna. */
    @Throws(IOException::class)
    fun find(text: String, near: LL?): List<Place>
}

/**
 * Photon, la ricerca di komoot sui dati OpenStreetMap. Il server pubblico ammette un uso ragionevole e non garantisce niente. Riceve
 * il testo cercato e la zona in cui si è, arrotondata a circa un chilometro.
 */
class Photon(private val url: String) : PlaceSearch {
    override fun find(text: String, near: LL?): List<Place> {
        val q = spelled(text.trim())
        typed(q)?.let { return listOf(it) }
        if (q.length < MIN_LETTERS) return emptyList()
        val first = get(address(q, near))
        val asked = Asked(q)
        // Se il numero manca dai dati, il servizio dà quel numero in altre vie o in altre città. Allora si chiede la via da sola.
        val more = if (asked.number == null || hasStreet(first, q, near)) null else try {
            get(address(asked.bare, near))
        } catch (e: IOException) {
            // La prima risposta c'è: meglio quella che niente.
            null
        }
        return try { read(listOfNotNull(first, more), q, near) } catch (e: JSONException) { throw IOException("ricerca: risposta illeggibile") }
    }

    private fun get(address: String): String {
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6_000
            c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "minimap-navigator")
            if (c.responseCode != 200) throw IOException("ricerca: ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun address(q: String, near: LL?): String {
        // I nomi li vogliamo come sono scritti sul posto: l'italiano tra le lingue del server non c'è.
        val a = StringBuilder(url).append("?q=").append(URLEncoder.encode(q, "UTF-8")).append("&limit=$ASKED&lang=default")
        if (near != null) a.append("&lat=${round(near.lat)}&lon=${round(near.lon)}&zoom=12")
        for (t in STOPS) a.append("&osm_tag=").append(URLEncoder.encode("!$t", "UTF-8"))
        return a.toString()
    }

    private fun round(v: Double) = Math.round(v * 100) / 100.0

    companion object {
        const val MIN_LETTERS = 3
        private const val ASKED = 15
        private const val SHOWN = 8
        /** Due risultati con lo stesso nome più vicini di così sono lo stesso posto: una via lunga arriva a pezzi. */
        private const val SAME_M = 3000.0
        /** Se il servizio li mette in due frazioni diverse possono essere due vie, a meno che siano attaccati. */
        private const val SAME_ZONES_M = 500.0

        /** Fermate e banchine: in auto non servono, e "stazione centrale" darebbe solo quelle. */
        private val STOPS = listOf("highway:bus_stop", "highway:platform", "railway:tram_stop", "railway:platform", "railway:stop", "railway:subway_entrance", "public_transport")

        private const val AROUND_M = 60_000.0
        /** Senza il comune scritto, una via con lo stesso nome più lontana di così può non essere quella che si voleva. */
        private const val CLOSE_M = 5_000.0
        /** Quanta strada in più vale trovare proprio il numero: oltre, la stessa via qui vicino viene prima anche senza. */
        private const val NUMBER_M = 5_000.0
        /** Lo stesso per ogni parola in più nel nome: "Via Giuseppe Garibaldi" per "via Garibaldi". */
        private const val WORD_M = 1_000.0

        /** Coordinate scritte a mano, "45.4642, 9.1900". */
        fun typed(q: String): Place? {
            val m = Regex("(-?\\d{1,2}\\.\\d+)\\s*[,; ]\\s*(-?\\d{1,3}\\.\\d+)").matchEntire(q) ?: return null
            val lat = m.groupValues[1].toDouble()
            val lon = m.groupValues[2].toDouble()
            return if (lat in -85.0..85.0 && lon in -180.0..180.0) Place("${m.groupValues[1]}, ${m.groupValues[2]}", "", LL(lat, lon)) else null
        }

        /** Il numero civico in quello che si è scritto: "via Roma 12/a, Lodi" dà "12a". In "via 25 Aprile" non ce n'è. */
        fun number(q: String): String? = Asked(q).number

        fun spelled(q: String): String = Asked.spelled(q)

        /** Quello che si è scritto senza il numero civico. */
        fun withoutNumber(q: String): String = Asked(q).bare

        private class Found(p: JSONObject, xy: JSONArray, asked: Asked) {
            val at = LL(xy.getDouble(1), xy.getDouble(0))
            private val key = p.optString("osm_key")
            val stop = key == "public_transport" || "$key:${p.optString("osm_value")}" in STOPS
            val isStreet = key == "highway" && p.optString("type", "street") == "street"
            val house = p.optString("housenumber")
            val street = if (isStreet) p.optString("name") else p.optString("street")
            private val address = if (house.isEmpty()) street else "$street $house"
            val name = p.optString("name").ifEmpty { address }
            val isAddress = isStreet || name == address
            private val town = listOf("city", "town", "village", "locality").map { p.optString(it) }.firstOrNull { it.isNotEmpty() && it != name }.orEmpty()
            /** 0 se è nel comune o nel quartiere scritto, 1 se il nome coincide solo in parte ("Sesto", ma anche "Lodi" e "Lodi Vecchio"), 2 se è altrove. */
            val away = listOf(town, p.optString("district")).map(Asked::words).filter { it.isNotEmpty() }.let { l ->
                val typed = asked.town.toSet()
                when {
                    typed.isEmpty() -> 2
                    l.any { it.toSet() == typed } || l.size == 2 && l.flatten().toSet() == typed -> 0
                    l.any { typed.containsAll(it) || it.containsAll(typed) } -> 1
                    else -> 2
                }
            }
            val townName = town
            val lacks = asked.lacking(street)
            val almost = asked.lackingWithTypos(street)
            private val left = asked.left(street)
            /** Il comune scritto è rimasto tra le parole della via, ed è questo. */
            val townInStreet = left.isNotEmpty() && Asked.words("$town ${p.optString("district")}").containsAll(left)
            val nothingLeft = left.isEmpty()
            /** La stessa via dello stesso comune. */
            val road = listOf(street.lowercase(), town, p.optString("county"))
            /** Un negozio o un locale scritto davanti al suo indirizzo, come negli indirizzi copiati: qui le parole del suo nome che ci sono. */
            private val ownName = if (isAddress) emptySet() else Asked.words(name).toSet() - Asked.words("$street $town").toSet()
            val named = ownName.any { it in asked.front }
            /** Il nome del locale conta solo se il suo è l'indirizzo scritto: "Monza" davanti a una via è il comune, anche se tra le risposte c'è la città. */
            val placeName = ownName.takeIf { lacks != null && it.isNotEmpty() && asked.front.containsAll(it) }.orEmpty()
            private val type = p.optString("type")
            /** Province e regioni: non ci si va, e hanno il nome del capoluogo. */
            val area = type == "county" || type == "state" || type == "country"
            /** Il quartiere o la frazione che per il servizio è lì attorno: spesso è un'altra, a un chilometro. Serve solo a distinguere due vie uguali. */
            val zone = p.optString("district").takeIf { it != town }.orEmpty()
            /** L'indirizzo e il suo comune, senza il negozio che ci sta: chi ha scritto un numero civico cerca quello. */
            val door = address
            val doorTown = run {
                val county = p.optString("county").removePrefix("Provincia di ").removePrefix("Città metropolitana di ").replace("Monza e della Brianza", "Monza e Brianza").removeSuffix(" Capitale")
                val code = p.optString("countrycode", "IT")
                listOf(town + county.takeIf { it != town && it != name && it.isNotEmpty() && code == "IT" }?.let { if (town.isEmpty()) "provincia di $it" else " (prov. $it)" }.orEmpty(), if (code == "IT") "" else Locale("", code).getDisplayCountry(Locale.ITALIAN))
                    .filter { it.isNotEmpty() }.distinct().joinToString(", ")
            }
            val where = listOf(if (isAddress) "" else address, doorTown).filter { it.isNotEmpty() }.distinct().joinToString(", ")
            /** Contiene tutto quello che si è scritto. Una città vale ovunque sia, un locale solo se è in zona. */
            val whole = Asked.words("$name $where ${if (isStreet) zone else ""}").containsAll(asked.words) && Asked.words(name).any { it in asked.words }
            val city = type == "city"
            /** Negozi e locali: se ce ne sono tanti con lo stesso nome conta quello vicino. */
            val chain = key in setOf("shop", "amenity", "leisure", "tourism") && !isAddress
        }

        private fun found(json: String, asked: Asked): List<Found> {
            val list = JSONObject(json).getJSONArray("features")
            return (0 until list.length()).map { list.getJSONObject(it) }.map { Found(it.getJSONObject("properties"), it.getJSONObject("geometry").getJSONArray("coordinates"), asked) }
                .filter { !it.stop && !it.area && it.name.isNotBlank() }
        }

        /** Quello che si è scritto, senza prendere per il comune il nome di un negozio che è tra le risposte. */
        private fun asked(text: String, answers: List<String>): Asked = Asked(text).let { a -> answers.flatMap { found(it, a) }.flatMap { it.placeName }.toSet().let { if (it.isEmpty()) a else Asked(text, it) } }

        /** Tra le risposte c'è la via che si è chiesta, nel comune che si è scritto o, se non si è scritto, qui vicino. */
        fun hasStreet(json: String, text: String, near: LL? = null): Boolean {
            val asked = asked(text, listOf(json))
            return found(json, asked).any { it.lacks != null && when {
                asked.town.isNotEmpty() -> it.away == 0
                near == null || it.townInStreet -> true
                else -> it.nothingLeft && Geo.distance(it.at, near) < CLOSE_M
            } }
        }

        fun read(json: String, text: String, near: LL? = null) = read(listOf(json), text, near)

        /** Due vie con lo stesso nome nello stesso comune, ma in due frazioni: non sono due pezzi della stessa. */
        private fun twins(a: Found, b: Found) = a.street.isNotEmpty() && a.road == b.road && a.zone.isNotEmpty() && b.zone.isNotEmpty() && a.zone != b.zone && Geo.distance(a.at, b.at) > SAME_ZONES_M

        /** Mette insieme le risposte: prima i posti che corrispondono di più a quello che si è scritto. */
        fun read(answers: List<String>, text: String, near: LL? = null): List<Place> {
            val asked = asked(text, answers)
            val all = answers.map { found(it, asked) }
            var list = all.flatten()
            val number = asked.number?.takeIf { list.none { f -> (f.isStreet || !f.isAddress) && asked.numberIsIn(f.name, f.isStreet) } }
            // La via chiesta. Con un errore di battitura vale quella che ci somiglia, ma solo se quella esatta non c'è da nessuna parte.
            val typos = number != null && list.none { it.lacks != null }
            fun lacks(f: Found) = if (typos) f.almost else f.lacks
            val streetFound = number != null && list.any { lacks(it) != null }
            if (number != null && streetFound) {
                val digits = number.takeWhile { it.isDigit() }.toInt()
                // Quanto è lontano il numero: 0 è quello, la via senza numero viene dopo i vicini di casa.
                fun away(f: Found) = when {
                    Asked.tidy(f.house) == number -> 0
                    f.house.isEmpty() -> 30
                    else -> 1 + (f.house.takeWhile { it.isDigit() }.toIntOrNull()?.let { abs(it - digits) } ?: 1000)
                }
                // Una via può riempire l'elenco da sola: ne restano il numero giusto oppure il più vicino e la via, e prima il negozio che si è scritto.
                val roads = list.filter { lacks(it) != null }.groupBy { it.road }.values.map { road ->
                    val best = road.sortedWith(compareBy({ away(it) }, { !it.isAddress }))
                    val kept = LinkedHashSet(best.filter { it.named }.take(2))
                    if (away(best[0]) == 0) kept += best.filter { away(it) == 0 } else {
                        kept += best[0]
                        kept += best.filter { it.isStreet }.take(2).ifEmpty { best.filter { it.door != best[0].door }.take(1) }
                    }
                    // Un'altra via uguale nello stesso comune, in un'altra frazione: può essere quella che si voleva.
                    for (f in best) if (kept.all { twins(it, f) }) kept += f
                    kept.toList()
                }
                fun hasNumber(road: List<Found>) = road.any { away(it) == 0 }
                // Senza il comune conta la via più vicina a dove si è, anche se il numero manca: quello giusto può essere in un'altra città.
                fun far(road: List<Found>) = if (asked.town.isNotEmpty() || near == null) 0.0 else
                    road.minOf { Geo.distance(it.at, near) + (lacks(it) ?: 0) * WORD_M } + if (hasNumber(road)) 0.0 else NUMBER_M
                val best = roads.sortedWith(compareBy({ r -> r.minOf { it.away } }, { r -> r.none { it.townInStreet } }, { far(it) }, { r -> r.minOf { lacks(it) ?: 9 } }, { r -> r.minOf { away(it) } }, { !it[0].isAddress }))
                // Una con il numero e una senza: le vie Roma dei paesi vicini non devono nascondere l'unica che ha quel numero, né il contrario.
                list = if (asked.town.isNotEmpty() || near == null) best.flatten() else
                    best.groupBy { hasNumber(it) }.values.flatMap { it.withIndex() }.sortedBy { it.index }.flatMap { it.value }
            } else if (number != null) {
                // Nessuna via somiglia: un posto dalla domanda intera e uno dalla via da sola, altrimenti si vedrebbe solo quel numero in altre vie.
                list = (0 until all.maxOf { it.size }).flatMap { i -> all.mapNotNull { it.getOrNull(i) } }.sortedBy { it.away }
            } else if (near != null) {
                list = list.sortedWith(compareBy({ if (asked.town.isEmpty()) 0 else it.away }, { if (!it.whole) 2 else if (it.city || Geo.distance(it.at, near) < AROUND_M) 0 else 1 }))
                // Tanti negozi con lo stesso nome: prima il più vicino, al posto che avevano nell'elenco.
                val same = list.filter { it.chain }.groupBy { it.name }.mapValues { (_, l) -> l.sortedBy { Geo.distance(it.at, near) }.iterator() }
                list = list.map { if (!it.chain) it else same.getValue(it.name).next() }
            }
            fun name(f: Found) = if (streetFound && !f.named) f.door else f.name
            fun where(f: Found) = if (streetFound && !f.named) f.doorTown else f.where
            val shown = ArrayList<Found>()
            for (f in list) if (shown.none { name(it) == name(f) && where(it) == where(f) && Geo.distance(it.at, f.at) < SAME_M && !twins(it, f) }) shown.add(f)
            return shown.take(SHOWN).let { l -> l.map { f ->
                val isAsked = streetFound || f.lacks != null
                val missing = number?.takeIf { (streetFound || f.isStreet) && Asked.tidy(f.house) != it }
                val notIn = asked.townText.takeIf { asked.town.isNotEmpty() && isAsked && f.away == 2 }
                val actually = f.townName.takeIf { it.isNotEmpty() && isAsked && f.away == 1 }
                val twin = l.any { twins(it, f) }
                Place(name(f), if (twin) "${where(f)}, zona ${f.zone}" else where(f), f.at, missing, notIn, actually, f.house.takeIf { missing != null && it.isNotEmpty() })
            } }
        }
    }
}

/**
 * La casella di ricerca mentre si scrive: aspetta che ci si fermi un attimo, fa una domanda alla volta e butta le risposte vecchie.
 * Va chiamata da un thread solo.
 */
class SearchBox(private val ask: (Int, String) -> Unit, private val show: (List<Place>, failed: Boolean) -> Unit) {
    private var text = ""
    private var number = 0
    private var due = -1L
    private var busy = false

    fun typed(t: String, timeMs: Long) {
        if (t.trim() == text) return
        text = t.trim()
        number++
        due = if (text.length < Photon.MIN_LETTERS) -1L else timeMs + QUIET_MS
        if (due < 0) show(emptyList(), false)
    }

    /** Va chiamata spesso finché la casella è aperta. */
    fun tick(timeMs: Long) {
        if (busy || due < 0 || timeMs < due) return
        due = -1L
        busy = true
        ask(number, text)
    }

    /** La risposta alla domanda [id]; null se non è arrivata. */
    fun answer(id: Int, places: List<Place>?) {
        busy = false
        if (id == number) show(places.orEmpty(), places == null)
    }

    private companion object {
        const val QUIET_MS = 350L
    }
}
