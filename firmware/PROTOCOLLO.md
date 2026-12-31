# Protocollo tra app e display

Versione 1.0, approvata dal controllo qualità il 25 dicembre 2026. Descrive come l'app Android e il firmware ESP32-P4 si parlano via Bluetooth LE.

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

| Bit dell'intestazione | Significato |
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
"primo pacchetto" e il display manda `PERSO` con il canale e il motivo, al massimo una volta ogni 200 ms per canale. L'app rimanda com'è **adesso** quello che si è perso,
mai il messaggio vecchio.

Sul canale 1 il display non sa quale messaggio mancava: l'app rimanda gli ultimi, al massimo una volta al secondo e in coda dietro a quelli che aspettano. Serve solo a fare prima, perché ogni
cosa ha anche un controllo suo: i gruppi e la scena con lo stato ripetuto, lo stile e i simboli con il motivo 8, che il display ripete ogni secondo finché gli mancano. Rimandare tutto a ogni
perdita, nelle prove con molti pacchetti persi, non lasciava mai posto alla mappa.

Il contatore non basta: un pacchetto perso si nota solo con quello dopo, e 16 persi di fila non si notano. Per questo ogni `POSIZIONE` ripete **che cosa il display dovrebbe avere**
in quel momento, interfaccia e scena, e il display confronta (sezione 8, "Stato ripetuto").

### Flusso

Senza un limite la mappa riempirebbe le code del telefono e le posizioni resterebbero dietro. Il display dichiara quanti byte dei canali 2 e 3 può ricevere (`finestra`, 8 KB) e l'app
non ne tiene in viaggio di più.

- Si contano i pacchetti dei canali 2 e 3 interi, intestazione compresa, dall'inizio del collegamento. È la **posizione nel flusso**, u32.
- Sui canali 2 e 3 il **primo pacchetto** di ogni messaggio porta, dopo l'intestazione, la posizione nel flusso a cui comincia (u32). Il display mette lì il suo conto, anche se in mezzo
  si è perso qualcosa: **i byte persi risultano passati**, e la finestra non si chiude.
- Il display manda `RICEVUTI` con il suo conto ogni 2 KB, o dopo 50 ms se è cambiato.
- Se per 1 secondo ci sono byte in viaggio e il conto non avanza, l'app li considera persi e riparte da un messaggio intero, che riallinea il conto.
- L'app tiene in viaggio al massimo il minore tra la finestra e quello che il collegamento porta in 150 ms più il tempo di andata e ritorno, misurati da `RICEVUTI`, ma almeno un pacchetto. Una
  posizione aspetta quindi circa 150 ms nel caso peggiore. Senza contare l'andata e ritorno, con pacchetti piccoli la misura si abbasserebbe da sola.

## 4. Regole di compatibilità

App e firmware si aggiornano in momenti diversi. La versione è `principale.secondaria`.

- Una versione secondaria può solo **aggiungere**: messaggi, campi in fondo, tipi di elemento, di forma o di passata.
- Chi riceve legge i campi che conosce e **salta il resto**. Per poterlo fare ogni elenco dice quanto è lunga una voce: una volta sola in testa se sono tutte uguali, altrimenti davanti a
  ognuna. Tipi di messaggio, di blocco, di passata e di elemento sconosciuti si saltano senza errore.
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
| 0x01 | SALUTO | 0 | principale u8, secondaria u8, sessione u32 casuale, ritardo di riproduzione u16 ms, versione dell'app (testo) |
| 0x02 | STILE | 1 | sezione 7 |
| 0x03 | SIMBOLO | 1 | sezione 7 |
| 0x04 | SCENA | 1 | sezione 7 |
| 0x05 | PEZZO | 2 | sezione 7 |
| 0x10 | POSIZIONE | 0 | sotto |
| 0x11 | GRUPPO | 1 | sezione 8 |
| 0x12 | ESITO | 0 | numero del tocco u16, esito u8: 0 fatto, 1 rifiutato, 2 gettone scaduto |
| 0x13 | VERSO | 0 | verso u8. Si manda solo se lo `STATO` del display dice già il suo; 2 e 3 solo se ha la capacità 5 |
| 0x20 | FIRMWARE INIZIO | 3 | parte u8 (0 P4, 1 C6), lunghezza u32, SHA-256 (32 byte), versione (testo) |
| 0x21 | FIRMWARE BLOCCO | 3 | posizione u32, poi fino a 4.096 byte |
| 0x22 | FIRMWARE FINE | 3 | niente |
| 0x23 | FIRMWARE ANNULLA | 3 | niente |

### Dal display

| Tipo | Nome | Canale | Contenuto |
| --- | --- | --- | --- |
| 0x81 | SALUTO | 0 | principale u8, secondaria u8, accensione u32 casuale, capacità u32, larghezza u16, altezza u16, finestra u16, memoria per i pezzi u32 (byte), messaggio più lungo del canale 2 u16, revisione del chip P4 u16 (per 100), versione P4 (testo), versione C6 (testo) |
| 0x82 | MANCANTI | 0 | scena u16, numero di pezzi u16, poi un bit per pezzo nell'ordine dell'elenco, dal meno significativo: 1 = manca |
| 0x83 | RICEVUTI | 0 | posizione nel flusso u32 |
| 0x84 | TOCCO | 0 | numero u16, azione u8, gettone u32 |
| 0x85 | MOSTRATA | 0 | scena u16 |
| 0x86 | PERSO | 0 | canale u8, motivo u8 |
| 0x87 | STATO | 0 | ogni 2 s: scena mostrata u16, fotogrammi al secondo u8 (da fermo circa 1: se non cambia niente non si ridisegna), temperatura i8 (°C), memoria libera u32 (KB), errori dall'accensione u16, secondi dall'accensione u32, verso u8 (se manca il display non si può girare). Parte subito anche dopo un `VERSO` |
| 0xA0 | FIRMWARE | 0 | parte u8, stato u8, byte già scritti u32, errore u8 (sezione 11) |

I testi sono UTF-8 con la lunghezza davanti (u8).

- **Capacità:** bit 0 vista inclinata, 1 aree alte, 2 nastri, 3 si aggiorna il P4, 4 si aggiorna il C6, 5 quattro versi. Gli altri bit sono zero.
- **Verso:** 0 com'è il pannello, 1 mezzo giro, 2 un quarto di giro in senso orario, 3 un quarto in senso antiorario. Con il verso 0 le prese USB stanno in alto per chi guarda, con 1 in basso, con
  2 a sinistra, con 3 a destra. Un'app di prima legge 2 e 3 come "non girata": il suo interruttore mostra spento, e toccandolo il display passa a 1. Un display senza la capacità 5 rifiuta 2 e 3.
- **Motivi di PERSO:** 1 contatore saltato, 2 messaggio troppo lungo, 3 CRC, 4 contenuto non valido, 5 l'interfaccia non è quella annunciata, 6 la scena annunciata non è arrivata,
  7 memoria finita, 8 manca uno stile o un simbolo nominato da un altro messaggio (l'app rimanda lo stile e tutti i simboli).

`MANCANTI` ha al massimo 1.900 pezzi (il messaggio più lungo del canale 0 è 256 byte). Una vista ne ha circa 50 in città e, con i pezzi più piccoli, fino a 247 in autostrada: da lontano l'app fa pezzi più grandi.

### POSIZIONE

| Campo | Tipo | Note |
| --- | --- | --- |
| condizioni | u8 | bit 0 posizione valida, 1 stimata (galleria), 2 simulazione, 3 in pausa: che cosa si vede sta nella sezione 8 |
| istante | u32 | ms dall'inizio della sessione, orologio del telefono |
| x, y | u32, u32 | sezione 5 |
| direzione | u16 | 65536 = giro completo, da nord in senso orario |
| zoom | u16 | |
| velocità | u16 | cm/s |
| percorso | u16 | numero del percorso, 0 = nessuno |
| fatti | u32 | dm dall'inizio della linea |
| colorata fino a | u32 | dm |
| inclinazione | u8 | gradi, 0 = dall'alto |
| scena | u16 | numero dell'ultima `SCENA` mandata, 0 = nessuna |
| interfaccia | u16 | impronta dei gruppi mandati (sezione 8) |
| luminosità | u8 | da 0 a 100; 255 = la decide il display |

35 byte (39 con intestazione, tipo e CRC), 10 volte al secondo in viaggio e 2 da fermi. Il display la mostra con 150 ms di ritardo e passa da una all'altra in modo continuo: rotazione, zoom e
accorciamento della linea sono fluidi al ritmo dello schermo, anche se un pacchetto arriva tardi. L'app compensa quei 150 ms spostando in avanti la posizione.

## 7. Mappa

### Pezzo

Un gruppo di forme vicine. Il suo **nome è l'impronta del contenuto** (FNV-1a a 64 bit): lo stesso pezzo ha sempre lo stesso nome, uno cambiato ne ha un altro, e uno arrivato
rotto si riconosce.

`impronta u64 | codifica u8 (0 così com'è, 1 deflate) | lunghezza vera u16 | contenuto`

Il contenuto comincia con l'origine (`x u32, y u32`) e prosegue a blocchi:
`lunghezza varint | classe u8 | tipo u8 | passo u8 | numero di forme varint | forme`. La lunghezza conta quello che segue: un blocco di tipo sconosciuto si salta.

I **punti** sono due `svarint`, x e y: la differenza dal punto prima in unità di 2^passo. Il primo di ogni forma parte dall'ultimo della forma prima, il primo del blocco dall'origine.
Passo 4 (circa 10 cm) per le strade, 5 per i palazzi, 6 per il verde.

| Tipo | Forma | Dati |
| --- | --- | --- |
| 0 | Linea | numero di punti varint, punti |
| 1 | Area | numero di contorni varint, e per ognuno numero di punti varint e punti. **Orario = pieno, antiorario = buco**, guardando con il nord in alto. L'ultimo punto non ripete il primo |
| 2 | Punto con simbolo | punto, simbolo u16, angolo u8 (256 = giro, 0 = dritto sullo schermo), priorità u8 |
| 3 | Linea misurata | numero di punti varint, e per ognuno il punto e uno svarint: i dm dal punto prima, il primo dall'inizio del percorso |
| 4 | Nastro | numero di punti varint, e per ognuno il punto e due varint: quanto è largo a sinistra e a destra, in dm |
| 5 | Scritta | punto, priorità u8, testo |
| 6 | Area alta | altezza varint in dm, poi come l'area |

Priorità: 0 si disegna per prima e tiene il posto, 255 per ultima. A pari priorità vale l'ordine di arrivo. Una scritta o un simbolo che ne toccherebbe un altro già messo non si disegna.
Sotto 16 può stare anche sopra la linea del percorso e accanto all'auto finché non è passato (bandierina, semafori del percorso); gli altri simboli e tutte le scritte la lasciano libera.
Le linee misurate della stessa classe che si toccano o si sovrappongono fino a 1,5 m il display le unisce in una sola: disegnate una sull'altra, alla giunta si vedrebbe un nodo.
Il verso dei contorni lo sistema l'app: il display non deve indovinare che cos'è un buco. Il nastro serve alle strade che si stringono accanto a un'isola, l'area alta alla vista inclinata.
Come dividere la mappa in pezzi lo decide l'app e può cambiare. Oggi toglie i punti che spostano un bordo di meno di 0,2 pixel, comincia ogni contorno sempre dallo stesso punto e divide i quadrati
più pieni: tra una scena e l'altra cambiano poche forme e si rimandano solo i pezzi che le contengono. In autostrada e in tangenziale i dati nuovi a ogni scena si sono circa dimezzati.
Il contorno di un prato o di un lago viaggia come linee a parte: nel pezzo l'area arriva tagliata e il bordo si disegnerebbe anche lungo il taglio.

### Stile

`impronta u64 | pixel per dp u16 (1/256) | sfondo RGB | auto x i16, y i16 (quarti di pixel), simbolo u16 | numero di tabelle u8 | lunghezza di una tabella u8 | tabelle | numero di passate u16 | passate`

- **Tabella:** 7 numeri u16, la larghezza in 1/256 di dp agli zoom interi da 12 a 18; in mezzo si va in linea retta, come fa MapLibre.
- **Passata:** `lunghezza u8 | classe u8 | tipo u8 | opzioni u8 | colore RGB | opacità u8 | zoom minimo u8 | zoom massimo u8 | altri campi del tipo` (zoom in 1/16, contati da 8).

| Tipo di passata | Vale per | Altri campi |
| --- | --- | --- |
| 0 riempi | aree | |
| 1 traccia | linee, contorno delle aree, nastri | tabella u8 (i nastri non la usano) |
| 2 velo | tutto lo schermo, la classe non conta | |
| 3 simboli | punti con simbolo | grandezza u16 (1/256 di quella del simbolo) |
| 4 scritte | scritte | altezza u16 (1/16 di dp), colore del bordo RGB, spessore del bordo u8 (1/16 di dp), carattere u8 |

Opzioni: bit 0 estremi tondi; bit 1-2 angoli (0 tondi, 1 a punta, 2 tagliati); bit 3 solo la parte di percorso ancora da fare; bit 4 si spegne sotto l'interfaccia; bit 5 tratteggio.
Un angolo a punta più lungo del doppio di mezza linea si taglia, come in MapLibre.

Le passate si eseguono in ordine, dal fondo in su. L'app non le scrive a mano: le ricava dallo stile che usa sul telefono, perciò un ritocco allo stile arriva da solo anche qui.
Sono 50-140 secondo lo stile, circa 2 KB. L'app aggiunge classi e non ne cambia mai il numero, così i pezzi già mandati restano validi.
Uno stile nuovo parte insieme alla prima scena che lo usa: mandato prima, il display non potrebbe più finire quella in corso.

### Simbolo

`numero u16 | lato u16 (1/16 di dp) | numero di parti u8 | parti`. Una parte: `lunghezza varint | tipo u8 | colore RGB | opacità u8 | opzioni u8 | dati`.

| Tipo | Dati |
| --- | --- |
| 0 area | come l'area di un pezzo, passo 0 |
| 1 linea | spessore u16, poi come la linea di un pezzo, passo 0 |
| 2 lettera | altezza u16, centro (due i16), carattere u8, testo |

Coordinate e misure in 1/1024 del lato, con lo zero al centro. Opzioni: bit 0 estremi tondi, bit 1 usa il colore di chi mostra il simbolo.

**In un collegamento un numero vuol dire sempre lo stesso disegno.** Se l'app riusasse un numero e il messaggio si perdesse, resterebbe la freccia di un'altra svolta. Per lo stesso motivo un gruppo
non usa i simboli arrivati nei collegamenti prima: aspetta quelli nuovi. I numeri sotto 32 (auto, semafori, bandierina) il display non li butta mai; degli altri tiene almeno gli ultimi 200.

### Scena

`numero u16 | zoom di riferimento u16 | percorso u16 | stile u64 | centro x u32, y u32 | raggio u32 (dm) | numero di pezzi u16 | lunghezza di una voce u8 | voci`

Una voce è `impronta u64 | livello u8`: 0 necessario, 1 può arrivare dopo. Il numero della scena non è mai 0. Centro e raggio dicono dove la mappa è completa.

1. L'app calcola il disegno e manda l'elenco dei pezzi, prima le strade, poi verde e acqua, poi i palazzi. Sono necessarie le strade che si vedono.
2. Il display risponde con quelli che gli mancano. Quelli già visti li ha ancora: non si rimandano.
3. La scena nuova sostituisce la vecchia **in un fotogramma solo**. Di regola quando ci sono tutti i pezzi. Bastano i necessari se la vecchia non va più bene (percorso o stile diverso, auto che
   vede oltre il suo cerchio) o se sono passati 3 secondi: gli altri compaiono dopo, e fino ad allora il display disegna le aree e le linee non necessarie della scena vecchia, se lo stile è lo stesso.
   Senza questa regola palazzi e semafori sparirebbero per un attimo a ogni scena.
4. Il display manda `MOSTRATA`. Se si perde vale il numero della scena mostrata che sta in `STATO`, ogni 2 secondi.

Se `MANCANTI` non arriva entro 1 secondo l'app rimanda la stessa `SCENA`. Se la scena non è completa e da 1 secondo non arriva nessun pezzo, il display ripete `MANCANTI`: vale anche
quando si è perso proprio l'ultimo.

Raccordi e bordi sono calcolati per uno zoom preciso, quello di riferimento. Il display prende le larghezze a quello zoom e scala tutto insieme: anche se la scena
nuova tarda, strade e raccordi combaciano. L'app la rifà ogni 0,1 livelli di zoom, come già fa sul telefono, e alla sostituzione una strada cambia di circa un pixel.

I pezzi fuori dall'elenco restano in memoria finché c'è posto e poi si tolgono dal meno usato, mai quelli della scena mostrata o di quella in arrivo.

**Collegamento lento.** Una scena deve sempre arrivare in fondo, altrimenti la mappa non cambierebbe mai:

- L'app **non ne comincia un'altra finché quella in corso non è `MOSTRATA`**. Fanno eccezione il percorso che cambia e l'auto che sta per uscire dal cerchio della scena in corso.
- Quando ne comincia un'altra toglie dalla coda i pezzi che la nuova non usa e finisce quello a metà. Quelli già arrivati restano validi: il lavoro fatto non si perde.
- Prima di mandarla confronta i byte che mancano con la portata misurata. Se ci vogliono più di 2,5 secondi rinuncia nell'ordine a ombre, palazzi, verde, strade private, cominciando dai pezzi più
  lontani. Se i pezzi necessari da soli ne vogliono più di 1,5, manda solo quelli in un cerchio più piccolo.

## 8. Interfaccia

Tutto quello che sta sopra la mappa è diviso in **gruppi** (indicazione, numeri in basso, riga del viaggio, avvisi, tasti, strada più veloce). `GRUPPO` sostituisce un gruppo intero:

`gruppo u8 | opzioni u8 | durata u16 (1/10 s, 0 = sempre) | vale fino a u32 (dm del percorso, 0 = sempre) | percorso u16 (0 = qualsiasi) | numero di elementi u8 | elementi`

Opzioni: bit 0 dipende dalla posizione (si nasconde con i dati vecchi). Un gruppo con zero elementi è vuoto. I gruppi si disegnano dal numero più basso al più alto.

Un elemento è `lunghezza varint | tipo u8 | campi`. Posizioni e misure sono i16 in quarti di pixel su un cerchio di 720; i colori sono RGB e opacità (4 byte).

| Tipo | Elemento | Campi |
| --- | --- | --- |
| 0 | Riquadro | x, y, larghezza, altezza, raggio degli angoli, colore, spessore del bordo, colore del bordo |
| 1 | Testo | x, y della base, allineamento u8 (0 sinistra, 1 centro, 2 destra), carattere u8 (0 normale, 1 medio, 2 grassetto), altezza, larghezza massima (0 = nessuna), colore, spessore del bordo, colore del bordo, testo |
| 2 | Simbolo | numero u16, x, y del centro, lato, angolo u16, colore |
| 3 | Linea | spessore, opzioni u8 (bit 0 estremi tondi), colore, numero di punti u8, punti |
| 4 | Arco | x, y del centro, raggio, inizio e ampiezza (i16, 1/64 di grado, 0 = destra e poi in basso), spessore, opzioni u8, colore |
| 5 | Zona da toccare | x, y, larghezza, altezza, azione u8 (1 strada chiusa, 2 annulla, 3 resto sulla mia strada, 4 cambio con quella più veloce), gettone u32 |
| 6 | Zona libera | x, y, larghezza, altezza: lì sotto la mappa non mette nomi, icone e frecce |

Un testo più lungo della larghezza massima si stringe fino all'80% e poi si accorcia con i puntini. Le scritte dell'interfaccia le compone l'app; il firmware ha di suo solo quelle che
servono quando l'app non c'è: attesa, codice di abbinamento, collegamento perso, aggiornamento.

### Stato ripetuto

Il campo `interfaccia` di `POSIZIONE` è l'**impronta dei gruppi che il display dovrebbe avere**: il CRC-16 della fila `gruppo u8 | CRC del suo ultimo messaggio u16`, per ogni gruppo già
consegnato al Bluetooth e non vuoto, dal numero più basso. Il display la calcola su quelli che ha ricevuto, compresi quelli che nel frattempo ha nascosto. Il campo `scena` è il
numero dell'ultima mandata.

Se non coincidono da 300 ms il display manda `PERSO` (motivo 5 o 6) e l'app rimanda la scena, o tutti i gruppi compresi quelli vuoti. Trecento millisecondi perché la posizione passa davanti alla coda e per
poco è normale che annunci qualcosa che sta ancora arrivando. Così anche l'ultimo messaggio perso si scopre da solo, senza aspettare il prossimo.

### Dati vecchi

Il display controlla da solo, senza aspettare l'app. "Guida" sono i gruppi che dipendono dalla posizione: indicazione, velocità, numeri del viaggio, tasti.

| Situazione | Che cosa fa |
| --- | --- |
| Nessuna posizione da 1 s | L'auto si ferma dov'è (fino a lì prosegue alla stessa velocità) |
| Da 2,5 s, o collegamento caduto | La guida sparisce, la mappa si spegne a metà, "Collegamento perso" |
| Da 30 s | Mappa e percorso cancellati, schermata di attesa |
| Interfaccia diversa da quella annunciata da 1 s | La guida sparisce finché non coincide: meglio nessuna distanza che una vecchia |
| Auto oltre il punto "vale fino a" | Il gruppo sparisce: una svolta superata non resta mai |
| Percorso del gruppo o della scena diverso da quello della posizione | Non si mostrano né l'indicazione né la linea |
| Durata scaduta | Il gruppo sparisce |
| **Posizione non valida** (GPS perso) | L'app manda sempre l'ultimo punto e l'ultimo zoom buoni, e prepara la mappa per quelli; il display li mostra come sono, con l'auto grigia. Dopo 2,5 s la guida sparisce, anche se le posizioni continuano ad arrivare. L'avviso "GPS perso" lo manda l'app in un gruppo che non dipende dalla posizione |
| **Posizione stimata** (galleria) | Come una valida: l'app ha già i suoi limiti di tempo e di strada, e quando non si fida più la dichiara non valida |
| **In pausa** | L'auto sta ferma e la guida resta, anche con due posizioni al secondo: è ferma anche la situazione |
| **Simulazione** | Come una valida. Che è finta lo scrive l'app |
| **Auto fuori dal cerchio della scena** | La mappa mostra quello che ha, sul colore del terreno, con "Mappa in arrivo". Indicazione, distanza e velocità restano: sono buone |
| Scena in ritardo ma auto dentro il cerchio | Resta la scena di prima, ingrandita o girata quanto serve |

### Tocchi

- Una zona da toccare ha un'**azione** e un **gettone** scelto dall'app, che cambia ogni volta che il tasto cambia significato.
- Un tocco vale quando il dito **si appoggia e si alza** sulla stessa zona. Una zona con un gettone nuovo non risponde per 1 secondo, come già nell'app, e finché il dito non si è alzato almeno una volta: così un dito che
  rimbalza su "Strada chiusa" non preme "Annulla", che compare nello stesso posto.
- Al tocco il tasto si accende subito e il display manda `TOCCO` con un numero progressivo, ripetendolo ogni 300 ms fino a `ESITO`, per 3 secondi al massimo.
- L'app esegue ogni tocco **una volta sola** e risponde uguale alle ripetizioni. Il tocco si riconosce da **accensione del display e numero insieme**: dopo un riavvio i numeri ripartono, ma
  l'accensione è un'altra. Se il collegamento cade, il display rinuncia al tocco e non lo ripete in quello dopo.
- Un gettone non più valido dà "scaduto": non si chiude una strada per un tasto di prima.
- La conferma visibile è il gruppo nuovo mandato dall'app ("Strada chiusa segnalata", con "Annulla"). Senza risposta il display scrive "Nessuna risposta dal telefono": non dice che la
  strada non è stata chiusa, perché può essersi persa solo la risposta. Quando il collegamento torna, l'interfaccia dell'app dice com'è andata.
- Le regole di "strada chiusa" restano tutte nell'app.

### Collegamento e ripresa

1. Il display annuncia sempre, da scollegato. L'app, durante un viaggio, tiene aperta una richiesta di collegamento e riprova da sola.
2. **Comincia l'app:** appena può ricevere le notifiche manda `SALUTO`, con una sessione nuova a ogni collegamento, e lo ripete ogni secondo finché non arriva quello del display. Prima non
   manda altro. Il display risponde a ogni `SALUTO`; se la sessione è nuova azzera contatori, conto del flusso e messaggi a metà e **svuota tutti i gruppi**, così non ne resta
   nessuno che l'app non conosce. Se la sessione è la stessa risponde e basta.
3. L'app manda **sempre lo stato completo**: stile, simboli, gruppi, scena, posizione. Il display toglie "Collegamento perso" solo quando ha posizione, interfaccia e una scena
   della sessione nuova.
4. I pezzi rimasti in memoria valgono ancora, perché il nome garantisce il contenuto: dopo una caduta breve passa quasi solo l'elenco.

Vale lo stesso per telefono riavviato, app chiusa e display riacceso: cambia solo quanti pezzi mancano.

Se il telefono ha dimenticato l'abbinamento, il display rifiuta il collegamento e l'app spiega che cosa fare: tenere premuto "Collega un altro telefono" sul display e riscrivere il codice.
Nell'app servono i permessi `BLUETOOTH_SCAN` e `BLUETOOTH_CONNECT` e, per il servizio in primo piano, il tipo `connectedDevice` accanto a `location`.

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

A questi si aggiungono circa 0,4 KB/s di posizioni, l'elenco intero dei pezzi rimandato a ogni scena (da 0,16 KB/s a Milano a 0,41 sulla tangenziale) e, stimati e non misurati, 0,5 KB/s di
interfaccia, nomi delle vie, frecce e icone.

**Ricalcolo**, a parità di posto e zoom: a Milano passano 4,3-6,1 KB nuovi (metà della vista), a Genova 5,3-12,4 KB, più circa 0,4 KB di elenco. A 20 KB/s sono 0,2-0,6 s.
Fino ad allora la linea vecchia è nascosta e la mappa resta.

| Collegamento | Portata | Vista intera peggiore (26 KB) |
| --- | --- | --- |
| Tra due schede ESP32 con PHY 2M ([Espressif](https://docs.espressif.com/projects/esp-faq/en/latest/software-framework/bt/ble.html)) | circa 170 KB/s | 0,2 s |
| Obiettivo di progetto, con musica verso l'autoradio | 20 KB/s | 1,3 s |
| MTU 23, intervallo 30 ms, 4 pacchetti per volta (stima) | circa 2,6 KB/s | 10 s, prima le strade |

L'obiettivo di 20 KB/s **è un'ipotesi prudente da verificare** con il Pixel, il display e l'autoradio insieme. Se il collegamento porta meno, l'app rinuncia nell'ordine a
ombre, palazzi lontani e frequenza delle scene; posizione e indicazioni non ne risentono.

**Misura con tutto insieme.** Il programma vero dell'app e il firmware vero, con un Bluetooth finto in mezzo, per i primi 30-50 secondi di viaggio partendo da fermi: è il momento peggiore, perché
lo zoom cambia e la mappa si rifà quasi tutta. Stile, simboli, interfaccia, posizioni ed elenchi compresi:

| Percorso | Media | Vista più pesante | Bordo della mappa in ritardo a 15 KB/s | a 10 KB/s |
| --- | --- | --- | --- | --- |
| Milano, 40 km/h | 5,4 KB/s | 17,7 KB | mai | mai |
| Genova, 40 km/h | 7,9 KB/s | 25,9 KB | mai | 25% del tempo, al massimo un quinto del raggio |
| Siena, 30 km/h | 6,2 KB/s | 22,1 KB | mai | mai |
| Tangenziale, 90 km/h | 6,7 KB/s | 35,4 KB | 3% del tempo, un ottavo del raggio | 14%, più di metà del raggio |
| Autostrada, 130 km/h | 6,7 KB/s | 25,0 KB | 1% del tempo, meno di un decimo | 13%, un quarto del raggio |

Quindi **sotto i 15 KB/s in velocità il bordo della mappa può arrivare tardi**. Strada davanti, linea, svolta e numeri restano giusti.

## 10. Quanto costa disegnare

Il P4 non ha una scheda grafica e il suo acceleratore 2D (PPA) gira le immagini solo di 90 gradi alla volta. Il disegno è già scritto (`firmware/components/minimap`) e provato su sei viste vere: il
risultato coincide con quello di MapLibre sul telefono. Istruzioni contate eseguendo il programma compilato per il processore della scheda in un emulatore; i tempi sono una **stima**
a 360 MHz con un'istruzione per ciclo, da verificare sulla scheda, dove la memoria esterna può rallentare.

| Scena vera | Contorni | Ridisegnare tutto a ogni fotogramma | Foglio più grande, da rifare con la scena | Fotogramma copiato dal foglio |
| --- | --- | --- | --- | --- |
| Milano, 40 km/h | 25.600 punti | 32 milioni, 90 ms | 96 milioni, 270 ms | 8,8 milioni, 25 ms |
| Genova, 40 km/h | 47.600 | 50 milioni, 140 ms | 107 milioni, 300 ms | 7,9 milioni, 22 ms |
| Siena, stile con bagliori | 61.600 | 75 milioni, 210 ms | 138 milioni, 385 ms | 9,3 milioni, 26 ms |
| Tangenziale, 90 km/h | 50.000 | 46 milioni, 130 ms | 99 milioni, 275 ms | 8,3 milioni, 23 ms |
| Autostrada, 130 km/h | 45.700 | 27 milioni, 75 ms | 77 milioni, 215 ms | 7,9 milioni, 22 ms |

Ridisegnare tutto darebbe 5-13 fotogrammi al secondo. Perciò il display disegna la scena una volta su un **foglio** di 1024x1024 con il nord in alto, in sottofondo, e a ogni fotogramma lo copia
girato e ingrandito; linea del percorso, scritte e interfaccia si disegnano sopra, sempre nitide. I tempi dell'ultima colonna sono la sola copia, su un processore: linea, scritte e interfaccia si aggiungono, e i due processori si dividono il lavoro.
**30 fotogrammi al secondo sono un obiettivo, non una misura.** Sulla scheda vera la 0.1.3 ci metteva circa 50 ms a fotogramma, quasi tutti di attesa della memoria esterna: vedi "Dove se ne va il tempo" in
[LEGGIMI](LEGGIMI.md).
Il costo di un fotogramma non dipende da quanto è fitta la mappa.

**Schermo girato di lato.** Il quarto di giro non è un lavoro in più: mappa, linea, scritte e tasti si disegnano già girati, e al pannello si scrive sempre riga per riga. Contato al computer con un modello della cache del P4 (256 KB, 8 vie,
righe da 128 byte, due nuclei, un foglio senza nessuna zona in tinta unita), in migliaia di righe lette e scritte nella memoria esterna per fotogramma, media e massimo su tutte le direzioni:

| | media | massimo |
| --- | ---: | ---: |
| disegnata già girata, con 64 pixel in più in fondo a ogni riga del foglio | 38 | 44 |
| dritta, con lo stesso foglio | 38 | 44 |
| dritta e poi scritta per colonne, con lo stesso foglio | 60 | 73 |
| dritta, con il foglio di prima, largo 4096 byte tondi | 148 | 345 |

L'ultima riga valeva già con lo schermo dritto: andando verso est o ovest i pixel letti in colonna finivano tutti negli stessi pochi posti della cache. Girare con la PPA avrebbe voluto un'immagine in più da
1,5 MB, e avrebbe riletto e riscritto tutto: la PPA porta solo le strisce già girate. **È un modello, non una misura**: i tempi veri li dice la scheda, nella riga dei fotogrammi al secondo.

**Se la scheda ne fa solo 10 il protocollo non cambia.** Le posizioni arrivano comunque 10 volte al secondo e il display disegna quando può. I rimedi sono tutti nel firmware: meno colori nel
foglio (16 bit), istruzioni vettoriali del P4, copia a metà righe mentre si gira in fretta.

## 11. Aggiornamento del firmware

L'app contiene il firmware e lo manda al display via Bluetooth: `INIZIO`, tanti `BLOCCO` in ordine, `FINE`.

| Stato | Significato |
| --- | --- |
| 0 pronto | Risposta a `INIZIO`, con i byte già scritti: se la SHA-256 è la stessa di un invio interrotto si riprende da lì |
| 1 in corso | Ogni 32 KB |
| 2 verificato | Risposta a `FINE`: la SHA-256 torna, il display si riavvia |
| 3 errore | 1 spazio, 2 scrittura, 3 SHA-256, 4 chip sbagliato, 5 blocco fuori posto, 6 non ora |

- Solo da fermi e dopo una conferma sul telefono.
- Il display scrive nella copia non in uso. Quella buona resta intatta fino alla fine.
- Le revisioni del P4 prima e dopo la 3.0 vogliono firmware diversi: `SALUTO` dice quale c'è, l'app contiene tutti e due e il display rifiuta quello sbagliato.
- La versione nuova è **in prova** finché non completa un `SALUTO`. Torna quella di prima se si blocca o si riavvia da sola 3 volte, oppure se qualcuno si collega 3 volte senza che il `SALUTO` riesca,
  anche se il collegamento cade prima di essere cifrato, oppure se resta accesa 30 minuti di fila senza nessun `SALUTO`. Accensioni più brevi senza telefono non contano, nemmeno se sono cento.
- **C6.** Sulla scheda i piedini per riscrivere un C6 rotto (IO9 e seriale) arrivano solo a un connettore, non al P4: il display **non può ripararlo da solo**. Perciò: il C6 si aggiorna solo
  se serve davvero (ESP-Hosted 3 del P4 parla anche con le versioni prima); scrive nella sua seconda copia; se il P4 non riesce a parlargli entro 60 s dal riavvio, lo riavvia
  e il C6 torna alla copia di prima. Quest'ultimo passaggio dipende dal programma di avvio del C6 e va provato sulla scheda: **finché non è provato il display non dichiara la capacità 4** e il C6
  non si aggiorna via Bluetooth.

La **prima** installazione passa dal cavo USB-C.

## 12. Che cosa è già previsto

| Funzione | Dove |
| --- | --- |
| Corsie alle diramazioni | Simboli e riquadri in un gruppo; sulla mappa, linee di una classe nuova |
| Semafori, "giro al secondo semaforo" | Punti con simbolo; testo nel gruppo dell'indicazione |
| Rotonde, frecce qualsiasi | Il disegno della freccia è un `SIMBOLO` mandato dall'app |
| Vista inclinata | Campo inclinazione, area alta, capacità dichiarata dal display |
| A piedi | Stessi messaggi, altro zoom e altri gruppi |
| Stili nuovi, tolti o modificati | `STILE` |
| Barre colorate sul bordo | Elemento arco |

## 13. Che cosa va ancora verificato

- Con la scheda vera: portata reale con il Pixel, convivenza con l'audio dell'autoradio, stabilità di ESP-Hosted, versione del firmware del C6 di fabbrica, revisione del chip P4,
  tempi del disegno, tocco, luminosità al sole, ritorno alla versione di prima del C6.
- Con il telefono vero: abbinamento con codice, ripresa a schermo spento, Protezione avanzata.
- Codifica e decodifica si provano prima al computer: gli stessi messaggi d'esempio, byte per byte, in Kotlin e in C++, più messaggi rotti e casuali.
