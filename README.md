# Minimap Navigator

Navigatore per Android con la mappa disegnata come la minimappa rotonda dei videogiochi.

## Stato

In sviluppo. Oggi l'app mostra la minimappa con la posizione GPS vera e le strade vere di OpenStreetMap, a tutto schermo
sul telefono oppure tonda come sul monitor che si userà in auto. Un viaggio simulato fa provare svolte, distanze e ora
di arrivo. Non calcola ancora percorsi verso una destinazione.

Tutto si cambia dal tasto menu: stile e dettaglio della mappa, vista intera o tonda, sfondo delle scritte, barre
colorate, opzioni della mappa e viaggio simulato.

## Licenza

Il codice è distribuito con licenza [MIT](LICENSE). I dati delle mappe e le librerie hanno le loro licenze, elencate qui sotto.

## Dati

© OpenFreeMap, © OpenMapTiles, strade © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori (licenza ODbL).
Le strade arrivano dalle tile vettoriali gratuite di [OpenFreeMap](https://openfreemap.org) (schema OpenMapTiles), disegnate con [MapLibre](https://maplibre.org).
Le licenze complete sono nella cartella [licenze](app/src/main/assets/licenze) e nell'app, alla voce "Licenze" del menu.
I semafori d'Italia (`app/src/main/assets/semafori.bin`) sono un estratto di OpenStreetMap, sotto ODbL: lo rifà il lavoro
"Semafori d'Italia" con [scripts/semafori.py](scripts/semafori.py), dai dati di [Geofabrik](https://download.geofabrik.de/europe/italy.html).
Anche le strade e il percorso usati nelle prove (`strade-milano.txt.gz`, `percorso-vero.json` e `rotonde-vere.json` in `app/src/test/resources`, `scripts/prova-navigazione.json.gz`) vengono da OpenStreetMap e
restano sotto ODbL.

## Voce

Le frasi in `app/src/main/assets/voce` sono create con Google Cloud Text-to-Speech, voci Chirp 3 HD Callirrhoe (`1`) e Despina (`2`). Il nome di ogni
file viene dalle parole della frase (`VoicePhrases.file`): se una frase cambia va creata di nuovo, e una prova controlla che non ne manchi nessuna.
