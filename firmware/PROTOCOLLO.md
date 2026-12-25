# Protocollo tra app e display

Versione 1.0, bozza da approvare. Descrive come l'app Android e il firmware ESP32-P4 si parlano via Bluetooth LE.

## 1. Principio

**L'app decide, il display disegna.** Il telefono ha già la mappa pronta: strade con la loro grandezza, raccordi, isole, palazzi, linea del percorso, testi.
Al display arrivano forme geometriche in coordinate geografiche, una tabella che dice con che colore e larghezza disegnarle, gli elementi dell'interfaccia e,
dieci volte al secondo, la posizione dell'auto. Il display ruota, scala e anima da solo, a ogni fotogramma.

Il firmware non sa che cosa sia una rotonda o uno stile "Neon": conosce linee, aree, simboli e testi. Stili, corsie, semafori, disposizione dei numeri e
regole della mappa cambiano aggiornando l'app, senza riprogrammare il display.

| Alternativa | Perché no |
| --- | --- |
| Mandare immagini o video | Un fotogramma 720x720 compresso pesa 40-60 KB: a 10 al secondo servono circa 500 KB/s, più di quanto il Bluetooth LE porti anche in condizioni ideali |
| Mandare i dati grezzi e far decidere al firmware | Le regole della mappa (oltre 4.000 righe) andrebbero riscritte in C++ e tenute uguali; ogni ritocco grafico vorrebbe un aggiornamento del display |
| Wi-Fi | Regge il video, ma occupa il Wi-Fi del telefono e consuma di più. Resta possibile: i messaggi (dalla sezione 4) non dipendono dal trasporto |
| Canali L2CAP al posto di GATT | Un po' più veloci, ma i conti della sezione 9 dicono che GATT basta, ed è la strada più provata su Android |

## 2. Hardware e collegamento

- L'ESP32-P4 **non ha radio**. Sulla scheda Waveshare ESP32-P4-WIFI6-Touch-LCD-4C il Bluetooth 5 (solo LE) è in un modulo ESP32-C6-MINI-1 collegato con SDIO a
  4 bit ([documentazione](https://docs.waveshare.com/ESP32-P4-WIFI6-Touch-LCD-XC), [schema](https://files.waveshare.com/wiki/ESP32-P4-WIFI6-Touch-LCD-XC/ESP32-P4-WIFI6-Touch-LCD-XC-Schematic.pdf):
  GPIO 14-19 per SDIO, GPIO 54 per il reset del C6).
- Sul C6 gira il controller, sul P4 lo stack NimBLE: i pacchetti HCI passano su SDIO con
  [ESP-Hosted](https://components.espressif.com/components/espressif/esp_hosted). Il firmware del C6 va tenuto alla stessa versione principale di quello del P4.
- Il C6 non ha il Bluetooth classico: l'audio resta tra telefono e autoradio e non passa mai dal display.
- **Il display è periferica e server GATT, il telefono è centrale.** Un solo telefono alla volta.

### Servizio

| | UUID | Proprietà |
| --- | --- | --- |
| Servizio | `6102842f-cc7d-465f-ae98-c465915d74ff` | |
| Verso il display | `61028430-cc7d-465f-ae98-c465915d74ff` | Write Without Response, solo cifrato e autenticato |
| Verso il telefono | `61028431-cc7d-465f-ae98-c465915d74ff` | Notify, solo cifrato e autenticato |

Parametri chiesti: MTU 517 (da Android 14 il sistema [la chiede così](https://developer.android.com/about/versions/14/behavior-changes-all)), PHY 2M, pacchetti
radio lunghi, `CONNECTION_PRIORITY_HIGH`. **Nessuno è obbligatorio:** il protocollo funziona con qualsiasi MTU da 23 in su, solo più lentamente.

### Chi si può collegare

La posizione è un dato privato.

- Abbinamento LE Secure Connections con **codice di 6 cifre mostrato dal display** e scritto sul telefono. L'abbinamento senza codice è rifiutato.
- Il display ricorda un solo telefono. Per cambiarlo si tiene premuto 3 secondi il tasto "Collega un altro telefono", visibile solo da scollegato.
- Prima dell'abbinamento non si scambia nessun messaggio. Il nome annunciato è "Minimap", senza dati personali.
- Posizione, percorso e mappa stanno solo nella RAM del display e si cancellano dopo 30 secondi senza telefono.

## 3. Pacchetti

Ogni scrittura o notifica GATT è un pacchetto: un byte di intestazione, poi i dati.

| Bit | Significato |
| --- | --- |
| 7-6 | Canale |
| 5 | Primo pacchetto di un messaggio |
| 4 | Ultimo pacchetto di un messaggio |
| 3-0 | Contatore del canale, da 0 a 15 e poi da capo |

| Canale | Contenuto | Messaggio più lungo |
| --- | --- | --- |
| 0 | Posizione, tocchi, saluti, controllo | 256 byte |
| 1 | Interfaccia, stile, simboli, elenco della scena | 8 KB |
| 2 | Pezzi di mappa | 32 KB |
| 3 | Aggiornamento del firmware | 4 KB + intestazione |

I pacchetti di canali diversi si possono alternare. **L'app manda sempre prima il canale con il numero più basso:** una posizione passa anche in mezzo a un pezzo
di mappa. Nella coda del canale 0 una posizione non ancora partita viene sostituita dalla più recente; lo stesso per un gruppo dell'interfaccia.

Un messaggio ricomposto è `tipo (1 byte) | contenuto | CRC-16/CCITT-FALSE (2 byte)`, con il CRC calcolato su tipo e contenuto. I numeri sono little endian.

**Errori.** Contatore saltato, messaggio troppo lungo, CRC sbagliato o contenuto che non torna: il messaggio si butta per intero, il canale aspetta il prossimo
"primo pacchetto" e il display manda `PERSO` con il numero del canale. L'app rimanda lo stato attuale di quel canale (sezione 6), mai il messaggio vecchio.

### Flusso

Senza un limite la mappa riempirebbe le code del telefono e le posizioni resterebbero dietro. Il display comunica quanti byte di canale 2 e 3 può ricevere
(`finestra`, 8 KB) e manda `RICEVUTI` con il totale dei byte arrivati ogni 2 KB o 50 ms. L'app tiene in viaggio al massimo il minore tra la finestra e quello che il
collegamento sta portando in 150 ms, misurato da `RICEVUTI`, ma almeno un pacchetto. Una posizione aspetta quindi circa 150 ms nel caso peggiore.

## 4. Regole di compatibilità

App e firmware si aggiornano in momenti diversi. La versione è `principale.secondaria`.

- Una versione secondaria può solo **aggiungere**: messaggi, campi in fondo, tipi di elemento, di forma o di passata.
- Chi riceve legge i campi che conosce e **salta il resto**: ogni voce di un elenco comincia con la sua lunghezza. Tipi di messaggio sconosciuti si ignorano senza errore.
- Il display dichiara le sue `capacità`. L'app non usa quello che manca e trova un ripiego: per esempio manda la vista dall'alto a un display senza vista inclinata.
- Con versioni principali diverse il display mostra "Aggiornamento necessario". Pacchetti, forma dei messaggi, `SALUTO` e canale 3 **non cambiano mai**: l'aggiornamento
  resta sempre possibile.

## 5. Coordinate

La Terra in proiezione Web Mercator è un quadrato di 2^32 unità per lato: `x = (lon + 180) / 360 * 2^32`, y uguale da nord verso sud. Un'unità vale meno di 1 cm, un
punto sta in due `u32`, e non serve un'origine da spostare durante il viaggio. Le differenze si calcolano tra interi, senza perdita di precisione.

`zoom` è quello di MapLibre in 1/2048. I punti (dp) diventano pixel con `pixel per dp`: 360 / 192 = 1,875, perché il raggio della vista tonda nell'app è 192 dp.

## 6. Messaggi

`varint` = LEB128 senza segno; `svarint` = zigzag e poi varint.

### Dal telefono

| Tipo | Nome | Canale | Contenuto |
| --- | --- | --- | --- |
| 0x01 | SALUTO | 0 | versione (u8 principale, u8 secondaria), sessione u32 casuale, ritardo di riproduzione u16 ms, versione dell'app (testo) |
| 0x02 | STILE | 1 | sezione 7 |
| 0x03 | SIMBOLO | 1 | numero u16, parti: riempimento o linea con spessore, colore, punti i16 in 1/1024 del lato |
| 0x04 | SCENA | 1 | sezione 7 |
| 0x05 | PEZZO | 2 | sezione 7 |
| 0x10 | POSIZIONE | 0 | sotto |
| 0x11 | GRUPPO | 1 | sezione 8 |
| 0x12 | ESITO | 0 | numero del tocco u16, esito u8 (fatto, rifiutato, scaduto) |
| 0x13 | SCHERMO | 0 | luminosità u8 da 0 a 100 |
| 0x20-0x22 | FIRMWARE | 3 | sezione 10 |

### Dal display

| Tipo | Nome | Canale | Contenuto |
| --- | --- | --- | --- |
| 0x81 | SALUTO | 0 | versione, accensione u32 casuale, capacità u32, larghezza u16, altezza u16, finestra u16, memoria per i pezzi u32, pezzo più grande u16, versioni di P4 e C6 (testo) |
| 0x82 | MANCANTI | 0 | scena u16, un bit per ogni pezzo che non ha |
| 0x83 | RICEVUTI | 0 | byte di canale 2 e 3 arrivati, u32 |
| 0x84 | TOCCO | 0 | numero u16, azione u8, gettone u32 |
| 0x85 | MOSTRATA | 0 | scena u16 |
| 0x86 | PERSO | 0 | canale u8, motivo u8 |
| 0x87 | STATO | 0 | ogni 10 s: fotogrammi al secondo, memoria libera, errori contati, temperatura |
| 0xA0 | FIRMWARE | 0 | stato u8, byte già scritti u32, errore u8 |

I testi sono UTF-8 con la lunghezza davanti (u8).

### POSIZIONE

| Campo | Tipo | Note |
| --- | --- | --- |
| condizioni | u8 | bit 0 posizione valida, 1 stimata (galleria), 2 simulazione, 3 in pausa |
| istante | u32 | ms dall'inizio della sessione, orologio del telefono |
| x, y | u32, u32 | sezione 5 |
| direzione | u16 | 65536 = giro completo, da nord in senso orario |
| zoom | u16 | |
| velocità | u16 | cm/s |
| percorso | u16 | numero del percorso, 0 = nessuno |
| fatti | u32 | dm dall'inizio della linea |
| colorata fino a | u32 | dm |
| inclinazione | u8 | gradi, 0 = dall'alto |

30 byte (34 con intestazione e CRC), 10 volte al secondo in viaggio e 2 da fermi. Il display la mostra con 150 ms di ritardo e passa da una all'altra in modo continuo: rotazione, zoom e
accorciamento della linea sono fluidi al ritmo dello schermo, anche se un pacchetto arriva tardi. L'app compensa quei 150 ms spostando in avanti la posizione.

## 7. Mappa

### Pezzo

Un gruppo di forme vicine. Il suo **nome è l'impronta del contenuto** (FNV-1a a 64 bit): lo stesso pezzo ha sempre lo stesso nome, uno cambiato ne ha un altro, e uno arrivato
rotto si riconosce.

`impronta u64 | codifica u8 (0 così com'è, 1 deflate) | lunghezza vera u16 | contenuto`

Il contenuto comincia con l'origine (`x u32, y u32`) e prosegue a blocchi:
`classe u8 | tipo u8 | passo u8 | lunghezza varint | numero di forme varint | forme`. I punti sono `svarint`, differenze dal punto prima in unità di 2^passo; passo 4
(circa 10 cm) per le strade, 5 per i palazzi, 6 per il verde.

| Tipo | Forma | Dati |
| --- | --- | --- |
| 0 | Linea | punti |
| 1 | Area | contorni, buchi compresi (regola pari-dispari) |
| 2 | Punti con simbolo | simbolo u16, angolo u8, priorità u8, punto |
| 3 | Linea misurata | punti, e per ognuno i dm dall'inizio del percorso |
| 4 | Nastro | punti, e per ognuno la larghezza a sinistra e a destra in dm |
| 5 | Scritta | testo, priorità u8, punto |
| 6 | Area alta | altezza in dm, contorni |

Il nastro serve alle strade che si stringono accanto a un'isola, l'area alta alla vista inclinata. Come dividere la mappa in pezzi lo decide l'app e può cambiare.

### Stile

`impronta u64 | pixel per dp u16 (1/256) | sfondo RGB | tabelle | passate`

- **Tabella:** larghezza in 1/256 di dp a ogni zoom intero da 12 a 18; in mezzo si va in linea retta, come fa MapLibre.
- **Passata:** `lunghezza u8 | classe u8 | tipo u8 | opzioni u8 | colore RGBA | tabella u8 | zoom minimo u8 | zoom massimo u8` (zoom in 1/8, contati da 8).
  Tipi: riempi, traccia, velo su tutto, simboli, scritte. Opzioni: estremi tondi, solo la parte di percorso ancora da fare, tratteggio, si spegne sotto le scritte.

Le passate si eseguono in ordine, dal fondo in su. Sono gli stessi livelli dello stile di MapLibre che usa l'app: circa 60, meno di 1 KB.

### Scena

`numero u16 | zoom di riferimento u16 | percorso u16 | stile u64 | elenco di (impronta u64, necessario u8)`

1. L'app calcola il disegno e manda l'elenco dei pezzi, prima le strade, poi verde e acqua, poi i palazzi.
2. Il display risponde con quelli che gli mancano. Quelli già visti li ha ancora: non si rimandano.
3. Arrivati tutti i necessari, la scena nuova sostituisce la vecchia **in un fotogramma solo**. I palazzi possono comparire dopo.
4. Il display manda `MOSTRATA`. Fino ad allora, o per 3 secondi, l'app non manda un'altra scena, a meno che cambi il percorso.

Raccordi e bordi sono calcolati per uno zoom preciso, quello di riferimento. Il display prende le larghezze a quello zoom e scala tutto insieme: anche se la scena
nuova tarda, strade e raccordi combaciano. L'app la rifà ogni 0,1 livelli di zoom, come già fa sul telefono, e alla sostituzione una strada cambia di circa un pixel.

I pezzi fuori dall'elenco restano in memoria finché c'è posto e poi si tolgono dal meno usato.

## 8. Interfaccia

Tutto quello che sta sopra la mappa è diviso in **gruppi** (indicazione, numeri in basso, riga del viaggio, avvisi, tasti). `GRUPPO` sostituisce un gruppo intero:

`gruppo u8 | opzioni u8 | durata u16 (1/10 s) | vale fino a u32 (dm del percorso) | percorso u16 | elementi`

Elementi, ognuno con la sua lunghezza davanti: riquadro arrotondato, testo (carattere, grandezza, colore, bordo, larghezza massima), simbolo, linea, arco, zona da toccare.
Le posizioni sono in quarti di pixel su un cerchio di 720. Un riquadro può chiedere alla mappa di non metterci sotto nomi e icone.

### Dati vecchi

Il display controlla da solo, senza aspettare l'app:

| Situazione | Che cosa fa |
| --- | --- |
| Nessuna posizione da 1 s | L'auto si ferma dov'è (fino a lì prosegue alla stessa velocità) |
| Da 2,5 s, o collegamento caduto | Spariscono indicazione, velocità e tasti; la mappa si spegne a metà; "Collegamento perso" |
| Da 30 s | Mappa e percorso cancellati, schermata di attesa |
| Auto oltre il punto "vale fino a" | Il gruppo sparisce: una svolta superata non resta mai |
| Percorso del gruppo o della scena diverso da quello della posizione | Non si mostrano né l'indicazione né la linea |
| Durata scaduta | Il gruppo sparisce |

### Tocchi

- Una zona da toccare ha un'**azione** (strada chiusa, annulla) e un **gettone** scelto dall'app, che cambia ogni volta che il tasto cambia significato.
- Al tocco il tasto si accende subito e il display manda `TOCCO` con un numero progressivo, ripetendolo ogni 300 ms fino a `ESITO`, per 3 secondi al massimo.
- L'app esegue ogni numero **una volta sola** e risponde uguale alle ripetizioni. Un gettone non più valido dà "scaduto": non si chiude una strada per un tasto di prima.
- La conferma visibile è il gruppo nuovo mandato dall'app ("Strada chiusa segnalata", con "Annulla"). Senza risposta il display scrive "Non inviato, riprova".
- Le regole di "strada chiusa" restano tutte nell'app.

### Collegamento e ripresa

1. Il display annuncia sempre, da scollegato. L'app, durante un viaggio, tiene aperta una richiesta di collegamento e riprova da sola.
2. A ogni collegamento le due parti azzerano i contatori e i messaggi a metà e si scambiano `SALUTO`.
3. L'app manda **sempre lo stato completo**: stile, simboli, gruppi, scena, posizione. Il display toglie "Collegamento perso" solo quando ha posizione, interfaccia e una scena
   della sessione nuova.
4. I pezzi rimasti in memoria valgono ancora, perché il nome garantisce il contenuto: dopo una caduta breve passa quasi solo l'elenco.

Vale lo stesso per telefono riavviato, app chiusa e display riacceso: cambia solo quanti pezzi mancano.

## 9. Quanti dati servono

Misurato facendo girare il codice vero dell'app (`RoadPicture`, `RoadShapes`, `Houses`) su mappe e percorsi veri, con accelerazioni, soste ai semafori e zoom della vista tonda.
Vista intera e media sono compresse e la media comprende le impronte; pezzi di circa 107 m (214 per la vista intera). La media comprende la prima vista.

| Percorso | Vista intera (tipica / massima) | Media | Punta su 5 s, non compressa |
| --- | --- | --- | --- |
| Milano centro, 50 km/h, 1,5 km | 9,9 / 15,2 KB | 1,7 KB/s | 8,1 KB/s |
| Milano centro con ombre dei palazzi | 15,0 / 24,0 KB | 2,4 KB/s | 10,1 KB/s |
| Genova centro, 50 km/h, 1,5 km | 16,5 / 25,6 KB | 4,2 KB/s | 21,6 KB/s |
| Siena, 50 km/h, 1,2 km | 13,3 / 22,6 KB | 2,5 KB/s | 13,7 KB/s |
| Tangenziale di Milano, 90 km/h, 5 km | 18,5 / 26,6 KB | 2,0 KB/s | 11,1 KB/s |
| Autostrada, 130 km/h, 9 km | 5,7 / 22,6 KB | 1,1 KB/s | 7,7 KB/s |

A questi si aggiungono circa 0,4 KB/s di posizioni e, stimati, 0,5 KB/s di interfaccia.

**Ricalcolo**, a parità di posto e zoom: a Milano passano 4,3-6,1 KB nuovi (metà della vista), a Genova 5,3-12,4 KB, più circa 0,4 KB di elenco. A 20 KB/s sono 0,2-0,6 s.
Fino ad allora la linea vecchia è nascosta e la mappa resta.

| Collegamento | Portata | Vista intera peggiore (26 KB) |
| --- | --- | --- |
| Tra due schede ESP32 con PHY 2M ([Espressif](https://docs.espressif.com/projects/esp-faq/en/latest/software-framework/bt/ble.html)) | circa 170 KB/s | 0,2 s |
| Obiettivo di progetto, con musica verso l'autoradio | 20 KB/s | 1,3 s |
| MTU 23, intervallo 30 ms, 4 pacchetti per volta (stima) | circa 2,6 KB/s | 10 s, prima le strade |

L'obiettivo di 20 KB/s **è un'ipotesi prudente da verificare** con il Pixel, il display e l'autoradio insieme. Se il collegamento porta meno, l'app rinuncia nell'ordine a
ombre, palazzi lontani e frequenza delle scene; posizione e indicazioni non ne risentono.

## 10. Aggiornamento del firmware

L'app contiene il firmware e lo manda al display via Bluetooth: `INIZIO` (P4 o C6, lunghezza, SHA-256, versione), `BLOCCO` (posizione u32, fino a 4 KB), `FINE`.

- Solo da fermi e dopo una conferma sul telefono.
- Il display scrive nella copia non in uso e risponde con i byte già scritti: dopo una caduta si riprende da lì.
- Riavvia solo se lo SHA-256 torna. Se la versione nuova non completa un `SALUTO` con il telefono entro tre accensioni, torna da sola a quella di prima.

La **prima** installazione passa dal cavo USB-C.

## 11. Che cosa è già previsto

| Funzione | Dove |
| --- | --- |
| Corsie alle diramazioni | Simboli e riquadri in un gruppo; sulla mappa, linee di una classe nuova |
| Semafori, "giro al secondo semaforo" | Punti con simbolo; testo nel gruppo dell'indicazione |
| Rotonde, frecce qualsiasi | Il disegno della freccia è un `SIMBOLO` mandato dall'app |
| Vista inclinata | Campo inclinazione, area alta, capacità dichiarata dal display |
| A piedi | Stessi messaggi, altro zoom e altri gruppi |
| Stili nuovi, tolti o modificati | `STILE` |
| Barre colorate sul bordo | Elemento arco |

## 12. Che cosa va ancora verificato

- Con la scheda vera: portata reale con il Pixel, convivenza con l'audio dell'autoradio, stabilità di ESP-Hosted, versione del firmware del C6 di fabbrica, revisione del chip P4,
  fluidità del disegno, tocco, luminosità al sole.
- Con il telefono vero: abbinamento con codice, ripresa a schermo spento, Protezione avanzata.
- Codifica e decodifica si provano prima al computer: gli stessi messaggi d'esempio, byte per byte, in Kotlin e in C++, più messaggi rotti e casuali.
