# Minimap Navigator

Un navigatore per auto che mostra la strada come la minimappa di un videogioco, su un piccolo schermo rotondo appoggiato sul cruscotto.

L'idea nasce dalle minimappe di giochi come GTA: una mappa tonda, pulita, che gira con l'auto e fa vedere solo quello che serve. Qui però le strade
sono quelle vere e le indicazioni portano davvero a destinazione.

> Progetto personale, ancora in sviluppo. Lo schermo esterno non è ancora collegato: oggi il navigatore funziona sul telefono.

## Come è fatto

- **Il telefono Android è il cervello.** L'app usa il GPS, cerca la destinazione, calcola il percorso, disegna la mappa e parla.
- **Lo schermo rotondo mostra la minimappa.** È un Waveshare ESP32-P4-WIFI6-Touch-LCD-4C: 4 pollici, 720x720 punti, programmabile. Riceverà dal telefono,
  via Bluetooth, quello che serve per disegnarla.
- **La voce resta al telefono**, così le indicazioni possono uscire dagli altoparlanti dell'auto.

Senza lo schermo esterno l'app si usa da sola, con la mappa a tutto schermo sul telefono.

## A che punto è

**Funziona già, sul telefono (versione 0.5)**

- Ricerca di indirizzi e luoghi, e percorso in auto con o senza strade a pedaggio.
- Indicazioni con distanza, nome della via, uscita della rotonda e semaforo a cui girare ("al secondo semaforo").
- Ora di arrivo, minuti e chilometri che mancano, velocità.
- Voce in italiano, che funziona anche senza internet con le frasi già registrate nell'app.
- Ricalcolo quando si sbaglia strada, e posizione stimata nelle gallerie, dove il GPS manca.
- Tasto "strada chiusa": si preme quando una strada non si può fare, e il nuovo percorso non riporta allo stesso punto.
- Nove stili di colore, e dettagli della mappa da accendere e spegnere: palazzi, verde, semafori, parcheggi, distributori, sensi unici.

**In lavorazione**

- Disegno della mappa più preciso da vicino.
- Vista inclinata, con la strada che si allontana davanti all'auto.
- Menu più semplice.

**Previsto**

- Collegamento con lo schermo rotondo, il prossimo passo importante.
- Corsie da tenere a svincoli e uscite.
- Traffico, e strade più veloci proposte ma mai scelte da sole.
- Mappa e percorsi salvati sul telefono, per viaggiare anche senza internet.
- Percorsi a piedi.

## Internet e dati personali

Oggi mappa, ricerca e percorsi hanno bisogno di internet. L'app non ha un proprio server e non raccoglie dati, ma si appoggia a servizi pubblici:

- [OpenFreeMap](https://openfreemap.org) fornisce la mappa della zona in cui ci si trova;
- [Photon](https://photon.komoot.io) riceve il testo cercato e la posizione, per trovare prima i posti vicini;
- il server Valhalla di [FOSSGIS](https://valhalla1.openstreetmap.de) riceve partenza, destinazione e strade da evitare.

Le ultime destinazioni restano solo sul telefono. Chi vuole sentire dalla voce anche i nomi delle vie può inserire nell'app una propria chiave di Google
Cloud Text-to-Speech. È facoltativa e resta cifrata sul telefono. In quel caso Google riceve i nomi delle vie e delle uscite del percorso.

## Per chi sviluppa

Non c'è un'app pronta da scaricare: va compilata. Servono JDK 17 e l'SDK di Android 35; l'app gira da Android 11 in su.

```
./gradlew testDebugUnitTest   # prove automatiche
./gradlew assembleRelease     # app da installare, firmata con la chiave di prova di Android
```

Due cose dell'app servono solo a svilupparla:

- la vista tonda sul telefono imita lo schermo esterno, per lavorarci prima di averlo;
- il viaggio simulato fa provare percorsi, voce e ricalcoli da fermi.

I server pubblici chiedono un uso leale. Per prove ripetute si possono indicare i propri, prima di compilare, con `PROVA_PERCORSI` (Valhalla) e
`PROVA_RICERCA` (Photon).

Le frasi in `app/src/main/assets/voce` sono create con Google Cloud Text-to-Speech, voci Chirp 3 HD Callirrhoe (`1`) e Despina (`2`). Il nome di ogni
file viene dalle parole della frase (`VoicePhrases.file`): se una frase cambia va creata di nuovo, e una prova controlla che non ne manchi nessuna.

## Licenze

Il codice è distribuito con licenza [MIT](LICENSE). I dati delle mappe e le librerie hanno le loro licenze: i testi completi sono in
[licenze](app/src/main/assets/licenze) e nell'app, alla voce "Licenze" del menu.

- Mappa: © OpenFreeMap, © OpenMapTiles, dati © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori (licenza ODbL), disegnati con
  [MapLibre](https://maplibre.org).
- Semafori d'Italia (`app/src/main/assets/semafori.bin`): estratto di OpenStreetMap sotto ODbL. Lo rifà il lavoro "Semafori d'Italia" con
  [scripts/semafori.py](scripts/semafori.py), dai dati di [Geofabrik](https://download.geofabrik.de/europe/italy.html).
- Strade e percorsi delle prove (`strade-milano.txt.gz`, `percorso-vero.json` e `rotonde-vere.json` in `app/src/test/resources`,
  `scripts/prova-navigazione.json.gz`): vengono da OpenStreetMap e restano sotto ODbL.

Il progetto non è collegato a Rockstar Games né ad altri produttori di videogiochi.
