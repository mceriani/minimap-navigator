# Minimap Navigator

![Stato: in sviluppo](https://img.shields.io/badge/stato-in%20sviluppo-orange) ![Android 11+](https://img.shields.io/badge/Android-11%2B-3ddc84) [![Licenza MIT](https://img.shields.io/badge/licenza-MIT-blue)](LICENSE)

Navigatore per auto con la grafica di una minimappa da videogioco, pensato per uno schermo rotondo esterno collegato a un telefono Android.

## Panoramica

Il telefono gestisce GPS, ricerca, calcolo del percorso, mappa e voce. Un display rotondo da 4 pollici, sul cruscotto, mostrerà la minimappa con
le informazioni essenziali per la guida. L'app si può usare anche senza display, con la mappa a tutto schermo sul telefono.

**Stato attuale:** versione 0.6, per solo telefono. Il collegamento con il display è la prossima fase di sviluppo.

## Schermate

*In preparazione: saranno aggiunte con la nuova grafica della mappa.*

## Funzioni

| Funzione | Stato |
| --- | --- |
| Ricerca di indirizzi e luoghi | Disponibile |
| Percorso in auto, con o senza pedaggi | Disponibile |
| Indicazioni con nome della via, uscita della rotonda e semaforo a cui girare | Disponibile |
| Voce in italiano, con frasi registrate utilizzabili senza rete | Disponibile |
| Ricalcolo automatico e posizione stimata in galleria | Disponibile |
| Segnalazione di strada chiusa, con un percorso che non riporta allo stesso punto | Disponibile |
| Livelli della mappa configurabili | Disponibile |
| Stili grafici selezionabili | In definizione |
| Vista inclinata | In sviluppo |
| Collegamento Bluetooth con il display rotondo | Previsto |
| Indicazione delle corsie | Previsto |
| Traffico e percorsi alternativi, su conferma | Previsto |
| Mappe e calcolo del percorso senza rete | Previsto |
| Navigazione a piedi | Previsto |

## Componenti

| Componente | Soluzione |
| --- | --- |
| App | Kotlin, Android 11 o successivo |
| Disegno della mappa | [MapLibre Native](https://maplibre.org) |
| Dati della mappa | [OpenStreetMap](https://www.openstreetmap.org), tramite [OpenFreeMap](https://openfreemap.org) |
| Calcolo del percorso | [Valhalla](https://github.com/valhalla/valhalla), server pubblico [FOSSGIS](https://valhalla1.openstreetmap.de) |
| Ricerca | [Photon](https://photon.komoot.io) |
| Voce | Google Cloud Text-to-Speech, frasi già incluse nell'app |
| Display | Waveshare ESP32-P4-WIFI6-Touch-LCD-4C, 4 pollici, 720x720 |

## Compilazione

Requisiti: JDK 17 e Android SDK 35.

```
./gradlew testDebugUnitTest   # prove automatiche
./gradlew assembleRelease     # APK firmato con la chiave di prova di Android
```

Non sono distribuiti APK già compilati.

### Strumenti di sviluppo

- **Vista tonda:** riproduce sul telefono l'area del display esterno.
- **Viaggio simulato:** percorre un itinerario senza GPS, per provare indicazioni, voce e ricalcolo.
- **Server alternativi:** le variabili d'ambiente `PROVA_PERCORSI` (Valhalla) e `PROVA_RICERCA` (Photon), impostate prima della compilazione, sostituiscono
  i server pubblici. Vanno usate per le prove ripetute, perché i server pubblici richiedono un uso moderato.

Le frasi in `app/src/main/assets/voce` usano le voci Chirp 3 HD Callirrhoe (`1`) e Despina (`2`). Il nome di ogni file deriva dal testo della frase
(`VoicePhrases.file`): una frase modificata va generata di nuovo, e una prova automatica verifica che non ne manchino.

## Dati personali

Il progetto non ha un proprio server e non raccoglie dati. Per funzionare, l'app contatta questi servizi:

| Servizio | Dati inviati |
| --- | --- |
| OpenFreeMap | Zona della mappa da visualizzare |
| Photon | Testo cercato e posizione |
| FOSSGIS | Partenza, destinazione e strade da evitare |
| Google Cloud Text-to-Speech (facoltativo) | Nomi delle vie e delle uscite del percorso |

L'ultimo servizio si attiva solo inserendo nell'app una propria chiave Google, per ascoltare anche i nomi delle vie. La chiave resta cifrata sul telefono.
Le destinazioni recenti sono salvate solo sul telefono.

## Licenze

Il codice è distribuito con licenza [MIT](LICENSE). I testi completi delle licenze di terzi sono in [licenze](app/src/main/assets/licenze) e nell'app.

- **Mappa:** © OpenFreeMap, © OpenMapTiles, dati © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori, licenza ODbL.
- **Semafori** (`app/src/main/assets/semafori.bin`): estratto di OpenStreetMap, licenza ODbL, generato con [scripts/semafori.py](scripts/semafori.py)
  dai dati di [Geofabrik](https://download.geofabrik.de/europe/italy.html).
- **Dati di prova** (`strade-milano.txt.gz`, `percorso-vero.json` e `rotonde-vere.json` in `app/src/test/resources`, `scripts/prova-navigazione.json.gz`):
  derivati da OpenStreetMap, licenza ODbL.

Progetto indipendente, non collegato a produttori di videogiochi.
