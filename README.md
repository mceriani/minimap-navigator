# Minimap Navigator

Navigatore per Android con la mappa disegnata come la minimappa rotonda dei videogiochi.

## Stato

In sviluppo, versione 0.5. L'app:

- mostra la minimappa con la posizione GPS vera e le strade vere di OpenStreetMap, a tutto schermo sul telefono oppure tonda
  come sul monitor che si userà in auto;
- cerca una destinazione e calcola il percorso, con o senza strade a pedaggio;
- guida con svolte, uscite delle rotonde, semafori e voce, e ricalcola il percorso se si sbaglia strada;
- con il tasto "strada chiusa" cerca un'altra strada che evita quel tratto;
- simula un viaggio verso una destinazione, con la pausa, per provarla da fermi.

Mancano ancora traffico, corsie e autovelox. Tutto si cambia dal tasto menu: opzioni di viaggio, aspetto della mappa (vista
intera o rotonda, stile, dettaglio, cosa si vede) e voce.

## Internet e dati personali

Mappa, ricerca e percorsi usano internet. La ricerca passa dal server pubblico di [Photon](https://photon.komoot.io), il calcolo
del percorso da quello di [FOSSGIS](https://valhalla1.openstreetmap.de): ricevono il testo cercato, la partenza e la destinazione.

La voce funziona senza nessuna chiave, con frasi già registrate nell'app. Chi vuole sentire anche i nomi delle vie può mettere
nell'app una propria chiave di Google Cloud Text-to-Speech: è facoltativa, resta cifrata sul telefono e non sta né nel codice né
nell'app da scaricare. Con la chiave, Google riceve i nomi delle vie del percorso.

## Licenza

Il codice è distribuito con licenza [MIT](LICENSE). I dati delle mappe e le librerie hanno le loro licenze, elencate qui sotto.

## Dati

© OpenFreeMap, © OpenMapTiles, strade © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori (licenza ODbL).
Le strade arrivano dalle tile vettoriali gratuite di [OpenFreeMap](https://openfreemap.org) (schema OpenMapTiles), disegnate con [MapLibre](https://maplibre.org).
Le licenze complete sono nella cartella [licenze](app/src/main/assets/licenze) e nell'app, alla voce "Versione e licenze" del menu.
I semafori d'Italia (`app/src/main/assets/semafori.bin`) sono un estratto di OpenStreetMap, sotto ODbL: lo rifà il lavoro
"Semafori d'Italia" con [scripts/semafori.py](scripts/semafori.py), dai dati di [Geofabrik](https://download.geofabrik.de/europe/italy.html).
Anche le strade e il percorso usati nelle prove (`strade-milano.txt.gz`, `percorso-vero.json` e `rotonde-vere.json` in `app/src/test/resources`, `scripts/prova-navigazione.json.gz`) vengono da OpenStreetMap e
restano sotto ODbL.

## Voce

Le frasi in `app/src/main/assets/voce` sono create con Google Cloud Text-to-Speech, voci Chirp 3 HD Callirrhoe (`1`) e Despina (`2`). Il nome di ogni
file viene dalle parole della frase (`VoicePhrases.file`): se una frase cambia va creata di nuovo, e una prova controlla che non ne manchi nessuna.
