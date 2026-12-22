# Minimap Navigator

Navigatore per Android con la mappa disegnata come la minimappa rotonda dei videogiochi.

## Stato

In sviluppo. Oggi l'app mostra la minimappa con la posizione GPS vera e le strade vere di OpenStreetMap, a tutto schermo
sul telefono oppure tonda come sul monitor che si userà in auto. Un viaggio simulato fa provare svolte, distanze e ora
di arrivo. Non calcola ancora percorsi verso una destinazione.

Tutto si cambia dal tasto menu: stile e dettaglio della mappa, vista intera o tonda, sfondo delle scritte, opzioni della
mappa e viaggio simulato.

## Installare sul telefono

1. Dal telefono apri la pagina [Releases](../../releases) del repository e scarica `minimap-navigator.apk` dalla "Ultima versione".
2. Aprilo. La prima volta Android chiede di consentire l'installazione da quell'app (Chrome o File): consenti.
3. Ogni nuova versione si installa sopra la precedente. Fa eccezione la 0.2: prima va disinstallata, perché dalla
   versione dopo la firma dell'app è cambiata.

## Licenza

Il codice è distribuito con licenza [MIT](LICENSE). I dati delle mappe e le librerie hanno le loro licenze, elencate qui sotto.

## Dati

© OpenFreeMap, © OpenMapTiles, strade © [OpenStreetMap](https://www.openstreetmap.org/copyright) e collaboratori (licenza ODbL).
Le strade arrivano dalle tile vettoriali gratuite di [OpenFreeMap](https://openfreemap.org) (schema OpenMapTiles), disegnate con [MapLibre](https://maplibre.org).
Le licenze complete sono nella cartella [licenze](app/src/main/assets/licenze) e nell'app, alla voce "Licenze" del menu.
Anche le strade usate nelle prove (`app/src/test/resources/strade-milano.txt.gz`) vengono da OpenStreetMap e restano sotto ODbL.
