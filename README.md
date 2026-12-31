# Minimap Navigator

![Stato: in sviluppo](https://img.shields.io/badge/stato-in%20sviluppo-orange) ![Android 11+](https://img.shields.io/badge/Android-11%2B-3ddc84) [![Licenza MIT](https://img.shields.io/badge/licenza-MIT-blue)](LICENSE)

Software di navigazione per auto con mappa in stile minimappa da videogioco. Comprende un'app Android e un firmware per ESP32-P4, che comunicano via Bluetooth Low Energy.

**Stato:** l'app è alla versione 0.5 e funziona in modo autonomo. Il firmware e il protocollo di comunicazione sono in progettazione e non sono ancora nel repository.

## Componenti

### App Android (`app/`)

Scritta in Kotlin (`minSdk` 30).

- **Navigazione:** percorso richiesto a Valhalla, map matching delle posizioni GPS (1 Hz), rilevamento dell'uscita dal percorso e ricalcolo. In galleria la posizione è stimata lungo il tracciato. La logica non dipende dalle API Android ed è coperta da test unitari.
- **Rendering:** MapLibre Native con tile vettoriali OpenMapTiles. Rotonde, raccordi, bordi dei ponti e tracciato sono generati dall'app fuori dal thread di rendering. La posizione è interpolata tra due letture GPS.
- **Guida vocale:** le frasi senza nomi propri sono registrate e incluse nell'app; quelle con i nomi delle vie sono sintetizzate in rete, se è configurata una chiave Google Cloud.
- **Traffico (facoltativo, spento in partenza):** l'ora di arrivo conta le code, con i tempi della Routes API di Google chiesti per il percorso calcolato
  dall'app. Una strada più veloce viene proposta, mai scelta da sola. Serve una propria chiave Google.
- **Esecuzione in background:** il viaggio prosegue in un foreground service, anche a schermo spento.

### Firmware ESP32-P4 (in programma)

Client di visualizzazione: riceve dall'app lo stato della navigazione e la geometria della mappa ed esegue il rendering in locale, a 720x720. Non calcola percorsi e non accede alla rete.

## Comunicazione (in progettazione)

Il collegamento previsto è Bluetooth Low Energy, con l'app come sorgente dei dati. La mappa è trasmessa come geometria vettoriale semplificata, non come immagine, per restare nella banda disponibile.

| Direzione | Contenuto | Frequenza |
| --- | --- | --- |
| App → firmware | Posizione, direzione, velocità | Continua |
| App → firmware | Prossima manovra, distanza, ora di arrivo | A ogni variazione |
| App → firmware | Strade vicine e tracciato del percorso | Allo spostamento dell'area visibile e a ogni ricalcolo |
| Firmware → app | Eventi di input, come la segnalazione di strada chiusa, che avvia il ricalcolo escludendo il tratto | Su evento |

Servizi GATT, formato dei messaggi e gestione della riconnessione sono da definire.

## Funzionalità

**Disponibili**

- Ricerca di indirizzi e luoghi
- Percorsi in auto, con o senza pedaggi
- Indicazioni con nome della via, uscita della rotonda e riferimento ai semafori
- Guida vocale in italiano
- Ricalcolo automatico e stima della posizione in galleria
- Segnalazione di strada chiusa, con esclusione del tratto dal nuovo percorso
- Zoom automatico in base alla velocità
- Livelli della mappa configurabili

**In sviluppo**

- Stili grafici selezionabili
- Vista inclinata

**Previste**

- Firmware ESP32-P4 e collegamento Bluetooth
- Indicazione delle corsie
- Traffico e proposta di percorsi più veloci
- Mappe e calcolo del percorso offline
- Navigazione a piedi

## Requisiti

- **App:** Android 11 o successivo
- **Firmware:** Waveshare ESP32-P4-WIFI6-Touch-LCD-4C
- **Compilazione:** JDK 17 e Android SDK 35

## Servizi e librerie

| Funzione | Soluzione |
| --- | --- |
| Rendering della mappa | [MapLibre Native](https://maplibre.org) |
| Dati della mappa | [OpenStreetMap](https://www.openstreetmap.org), tramite [OpenFreeMap](https://openfreemap.org) |
| Calcolo del percorso | [Valhalla](https://github.com/valhalla/valhalla), server pubblico [FOSSGIS](https://valhalla1.openstreetmap.de) |
| Ricerca | [Photon](https://photon.komoot.io) |
| Sintesi vocale | Google Cloud Text-to-Speech |
| Traffico | Google Maps Platform, Routes API |

## Compilazione

```
./gradlew testDebugUnitTest   # prove automatiche
./gradlew assembleRelease     # APK firmato con la chiave di prova di Android
```

Non sono distribuiti APK già compilati.

### Strumenti di sviluppo

- **Vista tonda:** riproduce sul telefono l'area del display esterno.
- **Viaggio simulato:** percorre un itinerario senza GPS, per provare indicazioni, voce e ricalcolo.
- **Server alternativi:** le variabili d'ambiente `PROVA_PERCORSI` (Valhalla), `PROVA_RICERCA` (Photon) e `PROVA_TRAFFICO` (Google Routes), impostate prima
  della compilazione, sostituiscono i server veri. Vanno usate per le prove ripetute, perché i server pubblici richiedono un uso moderato.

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
| Google Routes API (facoltativo) | Posizione, destinazione e alcuni punti del percorso, a ogni controllo del traffico |

I servizi di Google si attivano solo inserendo nell'app una propria chiave, che resta cifrata sul telefono. Il traffico va poi acceso dal menu: il suo uso è
soggetto ai [Termini aggiuntivi di Google Maps](https://maps.google.com/help/terms_maps/) e alle
[Norme sulla privacy di Google](https://policies.google.com/privacy). I tempi di Google restano in memoria solo durante il viaggio.
Le destinazioni recenti sono salvate solo sul telefono.

## Licenze

Il codice è distribuito con licenza [MIT](LICENSE). I testi completi delle licenze di terzi sono in [licenze](app/src/main/assets/licenze) e nell'app.

- **Mappa:** © OpenFreeMap, © OpenMapTiles, dati © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori, licenza ODbL.
- **Semafori** (`app/src/main/assets/semafori.bin`): estratto di OpenStreetMap, licenza ODbL, generato con [scripts/semafori.py](scripts/semafori.py)
  dai dati di [Geofabrik](https://download.geofabrik.de/europe/italy.html).
- **Dati di prova** (`strade-milano.txt.gz`, `percorso-vero.json` e `rotonde-vere.json` in `app/src/test/resources`, `scripts/prova-navigazione.json.gz`):
  derivati da OpenStreetMap, licenza ODbL.

Progetto indipendente, non collegato a produttori di videogiochi.
