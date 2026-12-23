package it.minimapnav

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** La ricerca della destinazione, con risposte scritte a mano nella forma di Photon. */
class SearchTest {
    private fun answer(vararg places: Map<String, Any>) = JSONObject().put("features", JSONArray(places.map { p ->
        JSONObject().put("geometry", JSONObject().put("coordinates", JSONArray(listOf(p["lon"] ?: 9.19, p["lat"] ?: 45.46)))).put("properties", JSONObject(p - "lat" - "lon"))
    })).toString()

    private val street = mapOf("osm_key" to "highway", "type" to "street", "name" to "Via Roma", "city" to "Lodi", "county" to "Lodi", "countrycode" to "IT")
    private val house = mapOf("osm_key" to "building", "type" to "house", "street" to "Via Roma", "housenumber" to "12", "city" to "Sesto San Giovanni", "county" to "Milano", "countrycode" to "IT")

    @Test
    fun findsTheHouseNumberInWhatIsTyped() {
        assertEquals("12", Photon.number("via Roma 12"))
        assertEquals("12a", Photon.number("Via Roma, 12/A"))
        assertEquals("12bis", Photon.number("Via Roma 12 bis, Lodi"))
        assertEquals("12", Photon.number("via Roma 12 Lodi"))
        assertNull(Photon.number("Via 25 Aprile"))
        assertNull(Photon.number("via Roma"))
        assertNull(Photon.number("20121 Milano"))
    }

    @Test
    fun saysWhenOnlyTheStreetWasFound() {
        val p = Photon.read(answer(street), "via roma 12 lodi").single()
        assertEquals("Via Roma", p.name)
        assertEquals("Lodi", p.where)
        assertEquals("12", p.missingNumber)
        assertNull(Photon.read(answer(street), "via roma lodi").single().missingNumber)
    }

    @Test
    fun theExactNumberComesFirst() {
        val r = Photon.read(answer(street, house), "via roma 12")
        assertEquals("Via Roma 12", r[0].name)
        assertEquals("Sesto San Giovanni (prov. Milano)", r[0].where)
        assertNull(r[0].missingNumber)
        assertEquals("12", r[1].missingNumber)
    }

    @Test
    fun aNumberInTheStreetNameIsNotAHouse() {
        assertNull(Photon.read(answer(street + ("name" to "Via 8 Marzo 1908")), "via 8 marzo 1908").single().missingNumber)
    }

    @Test
    fun aLongStreetInPiecesIsShownOnce() {
        val r = Photon.read(answer(street, street + ("lat" to 45.465), street + ("lat" to 45.60)), "via roma")
        assertEquals("il terzo pezzo è un'altra via con lo stesso nome", 2, r.size)
    }

    @Test
    fun aShopShowsItsStreetAndAForeignPlaceItsCountry() {
        val shop = mapOf("osm_key" to "shop", "type" to "house", "name" to "Panificio", "street" to "Via Roma", "housenumber" to "3", "city" to "Lodi", "county" to "Lodi", "countrycode" to "IT")
        assertEquals("Via Roma 3, Lodi", Photon.read(answer(shop), "panificio").single().where)
        val lugano = mapOf("osm_key" to "place", "type" to "city", "name" to "Lugano", "country" to "Schweiz/Suisse/Svizzera/Svizra", "countrycode" to "CH")
        assertEquals("il nome del paese è in italiano", "Svizzera", Photon.read(answer(lugano), "lugano").single().where)
    }

    @Test
    fun aMissingNumberFallsBackToTheRightStreetAndNotToTheSameNumberElsewhere() {
        // Risposte vere a "viale Monza 100": quel numero, ma in altre vie.
        val other = house + mapOf("street" to "Viale Libertà", "housenumber" to "100", "city" to "Monza")
        val right = street + mapOf("name" to "Viale Monza", "city" to "Milano", "county" to "Milano")
        assertEquals("viale Monza", Photon.withoutNumber("viale Monza 100"))
        assertEquals("via Roma Lodi", Photon.withoutNumber("via Roma, 12/a Lodi"))
        assertEquals(false, Photon.hasStreet(answer(other), "viale Monza 100"))
        val r = Photon.read(listOf(answer(other), answer(right)), "viale Monza 100").single()
        assertEquals("Viale Monza", r.name)
        assertEquals("100", r.missingNumber)
    }

    @Test
    fun theTownThatWasTypedAndTheNearestNumberComeFirst() {
        val near = house + mapOf("housenumber" to "13a", "city" to "Pavia", "county" to "Pavia")
        val far = near + ("housenumber" to "29a")
        val village = house + mapOf("city" to "San Genesio ed Uniti", "county" to "Pavia")
        val wrong = house + mapOf("street" to "Via Pavia", "city" to "Milano")
        val r = Photon.read(answer(wrong, village, far, near), "via Roma 12/a Pavia")
        assertEquals(listOf("Via Roma 13a", "Via Roma 29a", "Via Roma 12"), r.map { it.name })
        assertEquals("si arriva al 13a, e va detto", "12a", r[0].missingNumber)
    }

    @Test
    fun acceptsAShortenedStreetName() {
        val full = house + mapOf("street" to "Viale Giuseppe Garibaldi", "housenumber" to "5")
        assertEquals("Viale Giuseppe Garibaldi 5", Photon.read(answer(house + ("housenumber" to "5"), full), "v.le garibaldi 5").single().name)
    }

    @Test
    fun busStopsAreNotDestinationsAndTheNearestShopComesFirst() {
        val stop = mapOf("osm_key" to "highway", "osm_value" to "bus_stop", "type" to "house", "name" to "Stazione Centrale M2 M3", "city" to "Milano")
        val station = mapOf("osm_key" to "railway", "osm_value" to "station", "type" to "house", "name" to "Milano Centrale", "city" to "Milano")
        assertEquals("Milano Centrale", Photon.read(answer(stop, station), "stazione centrale").single().name)
        val shop = mapOf("osm_key" to "shop", "type" to "house", "name" to "Esselunga", "city" to "Milano", "street" to "Via Feltre", "lat" to 45.49)
        val closer = shop + mapOf("street" to "Viale Piave", "lat" to 45.471)
        assertEquals("Viale Piave, Milano", Photon.read(answer(shop, closer), "esselunga", LL(45.47, 9.19)).first().where)
    }

    @Test
    fun writesAbbreviationsInFull() {
        assertEquals("viale Lombardia 20", Photon.spelled("v.le Lombardia 20"))
        assertEquals("piazza Duomo Como", Photon.spelled("p.za Duomo Como"))
        assertEquals("corso Como", Photon.spelled("C.so Como"))
        assertEquals("via Verdi, Lecco", Photon.spelled("via Verdi, Lecco"))
    }

    @Test
    fun aCityWinsWhereverItIsButAStationHasToBeAround() {
        val here = LL(45.47, 9.19)
        val far = mapOf("osm_key" to "railway", "osm_value" to "station", "type" to "house", "name" to "Stazione Centrale FS", "city" to "Reggio Emilia", "lat" to 44.69, "lon" to 10.63)
        val milan = far + mapOf("name" to "Milano Stazione Centrale", "city" to "Milano", "lat" to 45.485, "lon" to 9.204)
        val area = mapOf("osm_key" to "boundary", "type" to "district", "name" to "Municipio 2", "city" to "Milano")
        assertEquals(listOf("Milano Stazione Centrale", "Stazione Centrale FS", "Municipio 2"), Photon.read(answer(far, area, milan), "stazione centrale", here).map { it.name })
        val hotel = mapOf("osm_key" to "tourism", "type" to "house", "name" to "Roma", "city" to "Milano")
        val rome = mapOf("osm_key" to "place", "type" to "city", "name" to "Roma", "county" to "Roma Capitale", "lat" to 41.89, "lon" to 12.48)
        val province = rome + mapOf("type" to "county", "lat" to 42.0)
        assertEquals(listOf("", "Milano"), Photon.read(answer(rome, province, hotel), "roma", here).map { it.where })
    }

    @Test
    fun saysWhenTheTownThatWasTypedDoesNotHaveThatStreet() {
        // Risposta vera a "via Roma 12 Lodi": Lodi non ha una via Roma, ma i paesi della sua provincia sì.
        val village = house + mapOf("city" to "Comazzo", "county" to "Lodi")
        assertEquals("si chiede ancora, senza numero", false, Photon.hasStreet(answer(village), "via Roma 12 Lodi"))
        val p = Photon.read(answer(village), "via Roma 12 Lodi").single()
        assertEquals("Comazzo (prov. Lodi)", p.where)
        assertEquals("non è a Lodi", p.warning)
        assertEquals("non è a Lodi", Photon.read(answer(village), "via Roma, Lodi").single().warning)
        for ((typed, shown) in listOf("lodi" to "Lodi", "CASSANO D'ADDA" to "Cassano d'Adda", "reggio nell'emilia" to "Reggio nell'Emilia", "san donato" to "San Donato", "l'aquila" to "L'Aquila"))
            assertEquals(typed, "non è a $shown", Photon.read(answer(village), "via roma 12 $typed").single().warning)
        assertEquals("", Photon.read(answer(village), "via Roma 12, 26833 Comazzo LO").single().warning)
        assertEquals("", Photon.read(answer(village), "via Roma 12 Comazzo, Italia").single().warning)
    }

    @Test
    fun aTownWithASimilarNameIsNotTheTownThatWasTyped() {
        // Nei dati la Via Roma c'è a Lodi Vecchio e non a Lodi.
        val old = house + mapOf("city" to "Lodi Vecchio", "county" to "Lodi")
        val lodi = street + mapOf("city" to "Lodi", "county" to "Lodi")
        assertEquals(false, Photon.hasStreet(answer(old), "via Roma 12 Lodi"))
        assertEquals("è a Lodi Vecchio", Photon.read(answer(old), "via Roma 12 Lodi").single().warning)
        assertEquals(listOf("il numero 12 non c'è, si arriva nella via", "è a Lodi Vecchio"), Photon.read(answer(old, lodi), "via Roma 12 Lodi").map { it.warning })
        assertEquals("è a Lodi, il numero 12 non c'è, si arriva nella via", Photon.read(answer(lodi), "via Roma 12 Lodi Vecchio").single().warning)
        assertEquals("è a Sesto San Giovanni", Photon.read(answer(house), "via Roma 12 Sesto").single().warning)
        assertEquals("senza numero conta lo stesso", "Lodi", Photon.read(answer(old, lodi), "via Roma, Lodi", LL(45.47, 9.19)).first().where)
    }

    @Test
    fun saintsCanBeShortened() {
        val lodi = house + mapOf("city" to "Lodi", "county" to "Lodi")
        val donato = house + mapOf("city" to "San Donato Milanese")
        val angelo = house + mapOf("city" to "Sant'Angelo Lodigiano", "housenumber" to "14")
        for (q in listOf("via Roma 12 S. Donato Milanese", "via Roma 12 S.Donato Milanese", "via Roma 12, San Donato Milanese").map(Photon::spelled))
            assertEquals(q, listOf("", "non è a"), Photon.read(answer(lodi, donato), q).map { it.warning.take(7) })
        assertEquals("il numero 12 non c'è, si arriva al 14", Photon.read(answer(lodi, angelo), "via Roma 12 S. Angelo Lodigiano").first().warning)
        val francis = street + ("name" to "Via San Francesco")
        assertEquals("il numero 3 non c'è, si arriva nella via", Photon.read(answer(francis), Photon.spelled("via S.Francesco 3 Lodi")).single().warning)
    }

    @Test
    fun theTownCountsMoreThanTheExactName() {
        val other = house + mapOf("street" to "Via Mazzini", "housenumber" to "5", "city" to "Lissone")
        val right = street + mapOf("name" to "Via Giuseppe Mazzini", "city" to "Monza")
        val r = Photon.read(answer(other, right), "via Mazzini 5 Monza")
        assertEquals(listOf("Via Giuseppe Mazzini", "Via Mazzini 5"), r.map { it.name })
        assertEquals(listOf("il numero 5 non c'è, si arriva nella via", "non è a Monza"), r.map { it.warning })
        // Il comune non si cerca nel nome della via.
        val inMilan = house + mapOf("street" to "Via Milano", "housenumber" to "3", "city" to "Milano")
        assertEquals("Como", Photon.read(answer(inMilan, inMilan + ("city" to "Como") + ("county" to "Como")), "via Milano 3 Como").first().where)
        assertEquals("Via Digione", Photon.read(answer(house + ("street" to "Via Lecco"), street + mapOf("name" to "Via Digione", "city" to "Lecco")), "Lecco via Digione 4").first().name)
    }

    @Test
    fun recognizesAStreetFromTheFirstPartOfItsName() {
        val wrong = house + mapOf("street" to "Via Milano", "housenumber" to "5", "city" to "Lodi", "county" to "Lodi")
        for ((asked, name) in listOf("via Dante 5 Lodi" to "Via Dante Alighieri", "corso Vittorio Emanuele 5 Lodi" to "Corso Vittorio Emanuele II",
            "Garibaldi 5 Lodi" to "Via Giuseppe Garibaldi", "via Giuseppe Garibaldi 5 Lodi" to "Via Garibaldi")) {
            val p = Photon.read(answer(wrong, street + ("name" to name)), asked).single()
            assertEquals(name, p.name)
            assertEquals("il numero 5 non c'è, si arriva nella via", p.warning)
        }
    }

    @Test
    fun aNumberCanBeInTheNameOfThePlace() {
        val noise = street + mapOf("name" to "Viale 20", "city" to "Milano")
        val near = house + mapOf("street" to "Viale Lombardia", "housenumber" to "22", "city" to "Milano")
        assertEquals("il numero 20 non c'è, si arriva al 22", Photon.read(answer(noise, near), "viale Lombardia 20").single().warning)
        val apostles = mapOf("osm_key" to "amenity", "type" to "house", "name" to "12 Apostoli", "street" to "Vicolo San Marco", "housenumber" to "3", "city" to "Verona")
        val other = apostles + mapOf("name" to "Ristorante Roma", "housenumber" to "12")
        assertEquals("12 Apostoli", Photon.read(answer(apostles, other), "ristorante 12 Apostoli").first().name)
    }

    @Test
    fun readsNumbersAsPeopleWriteThem() {
        for (q in listOf("via Roma n. 12", "via Roma n.12 Lodi", "via Roma n°12", "via Roma numero 12", "via Roma 12 20099 Sesto", "via Roma 12/14 Lodi", "via Roma 12-14",
            "via Roma 12 - Lodi", "v.Roma 12 int. 3", "via Roma 12, scala B, Lodi", "via Roma, 12, 20099 Sesto San Giovanni MI")) assertEquals(q, "12", Photon.number(Photon.spelled(q)))
        assertEquals("via Roma Lodi", Photon.withoutNumber("via Roma 12/14 Lodi"))
        assertEquals("piazza Napoli", Photon.spelled("P.za Napoli"))
        assertEquals("via Leonardo 3", Photon.spelled("v.Leonardo 3"))
        assertEquals("viale Zara 9 Milano", Photon.spelled("v.le Zara 9 int 2 Milano"))
        assertEquals("largo Augusto 2", Photon.spelled("l.go Augusto 2"))
    }

    @Test
    fun theHamletIsShownOnlyToTellTwoStreetsApart() {
        // Il servizio scrive la frazione che gli sembra vicina, anche per una via del centro.
        val center = street + mapOf("district" to "Cascina Nuova", "city" to "Lodi")
        assertEquals("Lodi", Photon.read(answer(center), "via Roma 3 Lodi").single().where)
        assertEquals("Lodi", Photon.read(answer(center), "via Roma Lodi").single().where)
        val other = center + mapOf("district" to "Cascina Vecchia", "lat" to 45.48)
        for (q in listOf("via Roma 3 Lodi", "via Roma Lodi"))
            assertEquals(q, listOf("Lodi, zona Cascina Nuova", "Lodi, zona Cascina Vecchia"), Photon.read(answer(center, other), q).map { it.where })
        assertEquals("due pezzi attaccati sono la stessa via", "Lodi", Photon.read(answer(center, other + ("lat" to 45.461)), "via Roma Lodi").single().where)
        assertEquals("il quartiere scritto conta anche se non si mostra", 45.48, Photon.read(answer(center, other), "via Roma Cascina Vecchia Lodi", here).first().at.lat, 1e-9)
        // C'è solo un numero, con la lettera: ci si arriva, e si dice.
        val only = house + mapOf("housenumber" to "7/B", "city" to "Lodi", "county" to "Lodi")
        assertEquals(listOf("il numero 3 non c'è, si arriva al 7/B", "il numero 3 non c'è, si arriva nella via"), Photon.read(answer(center, only), "via Roma 3 Lodi").map { it.warning })
    }

    @Test
    fun twoStreetsWithTheSameNameInOneTownAreBothShown() {
        fun at(p: Map<String, Any>, zone: String, lat: Double) = p + mapOf("city" to "Lodi", "county" to "Lodi", "district" to zone, "lat" to lat)
        val high = at(house, "Alta", 45.46)
        val low = at(street, "Bassa", 45.48)
        val r = Photon.read(answer(high, at(street, "Alta", 45.46), low), "via Roma 12 Lodi", here)
        assertEquals("il numero c'è in una sola", listOf("Via Roma 12: Lodi, zona Alta", "Via Roma: Lodi, zona Bassa"), r.map { "${it.name}: ${it.where}" })
        assertEquals("c'è in tutte e due", listOf("Lodi, zona Alta", "Lodi, zona Bassa"), Photon.read(answer(high, at(house, "Bassa", 45.48)), "via Roma 12 Lodi", here).map { it.where })
        assertEquals("due pezzi attaccati sono la stessa via", listOf("Lodi"), Photon.read(answer(high, at(street, "Bassa", 45.463)), "via Roma 12 Lodi", here).map { it.where })
    }

    @Test
    fun aPlaceWrittenWithItsAddressKeepsItsName() {
        val theatre = house + mapOf("osm_key" to "amenity", "name" to "Teatro Verdi", "city" to "Lodi", "county" to "Lodi")
        val q = "Teatro Verdi, Via Roma 12, Lodi"
        val r = Photon.read(answer(theatre + ("name" to "Panificio"), theatre), q)
        assertEquals(listOf("Teatro Verdi: Via Roma 12, Lodi", "Via Roma 12: Lodi"), r.map { "${it.name}: ${it.where}" })
        assertEquals("il nome non è un comune", listOf("", ""), r.map { it.warning })
        assertEquals(true, Photon.hasStreet(answer(theatre), q))
        assertEquals("il numero 14 non c'è, si arriva al 12", Photon.read(answer(theatre), "Teatro Verdi via Roma 14 Lodi").first().warning)
        assertEquals("senza il suo nome conta l'indirizzo", "Via Roma 12", Photon.read(answer(theatre), "via Roma 12 Lodi").single().name)
        // Un comune davanti alla via resta un comune, anche se un negozio lontano si chiama così.
        assertEquals("non è a Lecco", Photon.read(answer(theatre + ("name" to "Bar Lecco")), "Lecco via Roma 12").first().warning)
    }

    @Test
    fun aDateInTheStreetNameIsNotTheHouseNumber() {
        val november = street + ("name" to "Via 4 Novembre")
        assertEquals("il numero 4 non c'è, si arriva nella via", Photon.read(answer(november), "via 4 Novembre 4 Lodi").single().warning)
        assertEquals("", Photon.read(answer(november), "via 4 Novembre Lodi").single().warning)
    }

    @Test
    fun saysWhereItGoesInOneShortLine() {
        fun p(missing: String?, reached: String? = null, notIn: String? = null) = Place("Via Roma", "Lodi", LL(45.0, 9.0), missing, notIn, reached = reached).notice
        assertEquals("", p(null))
        assertEquals("Si arriva nella via, non al 12", p("12"))
        assertEquals("Si arriva all'8, non all'11", p("11", "8"))
        assertEquals("Si arriva all'1, non al 100", p("100", "1"))
        assertEquals("Si arriva all'84a, non al 110", p("110", "84a"))
        assertEquals("Si arriva al 14, non al 12, non è a Lodi", p("12", "14", "Lodi"))
    }

    private val here = LL(45.47, 9.19)
    private fun far(n: String) = house + mapOf("street" to "Via Garibaldi", "housenumber" to n, "city" to "Genova", "county" to "Genova", "lat" to 44.41, "lon" to 8.93)
    private val garibaldi = street + mapOf("name" to "Via Garibaldi", "city" to "Milano", "county" to "Milano", "lat" to 45.48)

    @Test
    fun theStreetNearbyIsShownEvenIfOnlyFarOnesHaveThatNumber() {
        // Senza il comune: la via è qui vicino ma senza quel numero, che c'è solo in un'altra città.
        assertEquals("si chiede ancora, senza numero", false, Photon.hasStreet(answer(far("12")), "via Garibaldi 12", here))
        val r = Photon.read(listOf(answer(far("12")), answer(garibaldi)), "via Garibaldi 12", here)
        assertEquals(listOf("Milano", "Genova"), r.map { it.where })
        assertEquals(listOf("il numero 12 non c'è, si arriva nella via", ""), r.map { it.warning })
        // Il numero giusto nel paese accanto viene prima della via senza numero.
        val next = far("12") + mapOf("city" to "Sesto San Giovanni", "county" to "Milano", "lat" to 45.50, "lon" to 9.19)
        assertEquals(listOf("Sesto San Giovanni (prov. Milano)", "Milano"), Photon.read(answer(garibaldi, next), "via Garibaldi 12", here).map { it.where })
        // Tante vie vicine senza il numero non nascondono quella che ce l'ha.
        val many = (1..10).map { garibaldi + mapOf("city" to "Paese $it", "lat" to 45.48 + it / 100.0) }.toTypedArray()
        assertEquals(listOf("Paese 1 (prov. Milano)", "Genova"), Photon.read(answer(*many, far("12")), "via Garibaldi 12", here).take(2).map { it.where })
        // Il comune può essere finito tra le parole della via.
        assertEquals("Genova", Photon.read(answer(garibaldi, far("12")), "via Garibaldi Genova 12", here).first().where)
        assertEquals(true, Photon.hasStreet(answer(garibaldi, far("12")), "via Garibaldi Genova 12", here))
        assertEquals(false, Photon.hasStreet(answer(garibaldi), "via Garibaldi Genova 12", here))
    }

    @Test
    fun aStreetWithoutTheNumberGivesTheNearestOneAndNotItsShops() {
        val shops = (1..15).map { garibaldi + mapOf("osm_key" to "shop", "type" to "house", "name" to "Negozio $it", "street" to "Via Garibaldi", "housenumber" to "${it * 2}") }
        val r = Photon.read(answer(*shops.toTypedArray(), garibaldi, far("41")), "via Garibaldi 41", here)
        assertEquals(listOf("Via Garibaldi 30", "Via Garibaldi", "Via Garibaldi 41"), r.map { it.name })
        assertEquals(listOf("il numero 41 non c'è, si arriva al 30", "il numero 41 non c'è, si arriva nella via", ""), r.map { it.warning })
    }

    @Test
    fun aMistypedStreetIsStillFound() {
        val noise = (1..15).map { house + mapOf("street" to "Via Numero $it", "housenumber" to "12", "city" to "Milano") }.toTypedArray()
        for (q in listOf("via Garibladi 12", "via Garibaldo 12", "via Garbaldi 12", "via Garibbaldi 12")) {
            val r = Photon.read(listOf(answer(*noise), answer(garibaldi)), q, here).single()
            assertEquals(q, "Via Garibaldi: il numero 12 non c'è, si arriva nella via", "${r.name}: ${r.warning}")
        }
        // Se quella scritta esiste, una che ci somiglia non conta.
        val like = garibaldi + ("name" to "Via Garibaldo")
        assertEquals(listOf("Via Garibaldi"), Photon.read(answer(like, garibaldi), "via Garibaldi 12", here).map { it.name })
        assertEquals("le parole corte devono essere uguali", false, Photon.read(answer(house + ("street" to "Via Toma")), "via Roma 12", here).single().warning.isNotEmpty())
        // Nessuna somiglia: la via trovata senza numero si vede lo stesso, tra le prime.
        val other = Photon.read(listOf(answer(*noise), answer(garibaldi)), "via dei Mille 12", here)[1]
        assertEquals("Via Garibaldi: il numero 12 non c'è, si arriva nella via", "${other.name}: ${other.warning}")
    }

    @Test
    fun theTownBeforeTheStreetCountsEvenWhenAPlaceHasTheSameName() {
        val monza = mapOf("osm_key" to "place", "osm_value" to "city", "type" to "city", "name" to "Monza", "countrycode" to "IT")
        val roma = house + mapOf("street" to "Via Roma", "housenumber" to "12")
        // Tra le risposte c'è la città stessa, e un'altra via Roma con quel numero viene prima.
        val r = Photon.read(answer(monza, roma + ("city" to "Sesto San Giovanni"), roma + mapOf("city" to "Monza", "county" to "Monza")), "Monza via Roma 12")
        assertEquals("Via Roma 12, Monza: ", "${r[0].name}, ${r[0].where}: ${r[0].warning}")
        assertEquals("non è a Monza", r.first { "Sesto" in it.where }.warning)
        // Un negozio che si chiama come il comune, da un'altra parte.
        val shop = house + mapOf("osm_key" to "shop", "name" to "Lodi", "street" to "Via Dante", "housenumber" to "3", "city" to "Milano")
        val l = Photon.read(answer(shop, roma + ("city" to "Milano"), roma + mapOf("city" to "Lodi", "county" to "Lodi")), "Lodi via Roma 12")
        assertEquals("Via Roma 12, Lodi", "${l[0].name}, ${l[0].where}")
        assertEquals("non è a Lodi", l.first { it.name == "Via Roma 12" && "Milano" in it.where }.warning)
    }

    @Test
    fun datesInStreetNamesCanBeWrittenInAnyWay() {
        for ((asked, name) in listOf("via 4 Novembre 12" to "Via IV Novembre", "via IV Novembre 12" to "Via Quattro Novembre", "via XXV Aprile 12" to "Via 25 Aprile", "via Venti Settembre 12" to "Via XX Settembre"))
            assertEquals(asked, "il numero 12 non c'è, si arriva nella via", Photon.read(answer(house, street + ("name" to name)), asked).single().warning)
    }

    @Test
    fun coordinatesNeedNoServer() {
        val p = Photon("http://127.0.0.1:1/").find("45.4642, 9.1900", null).single()
        assertEquals(LL(45.4642, 9.19), p.at)
        assertEquals(0, Photon("http://127.0.0.1:1/").find("ab", null).size)
    }

    @Test
    fun asksOnceWhenTypingStopsAndIgnoresOldAnswers() {
        val asked = ArrayList<Pair<Int, String>>()
        val shown = ArrayList<String>()
        val box = SearchBox({ id, t -> asked.add(id to t) }, { p, failed -> shown.add(if (failed) "guasto" else p.joinToString { it.name }) })
        var t = 0L
        for (n in 1..8) { box.typed("via roma".take(n), t); box.tick(t); t += 100 }
        t += 400
        box.tick(t)
        assertEquals(listOf("via roma"), asked.map { it.second })
        // Mentre aspetta si scrive altro: la prima risposta non va mostrata.
        box.typed("via roma 1", t)
        t += 400
        box.tick(t)
        assertEquals("una domanda alla volta", 1, asked.size)
        shown.clear()
        box.answer(asked[0].first, listOf(Place("Vecchia", "", LL(0.0, 0.0))))
        assertEquals(emptyList<String>(), shown)
        box.tick(t)
        box.answer(asked[1].first, listOf(Place("Nuova", "", LL(0.0, 0.0))))
        assertEquals(listOf("Nuova"), shown)
        box.typed("lodi", t)
        box.tick(t + 400)
        box.answer(asked[2].first, null)
        assertEquals("guasto", shown.last())
    }
}
