# Firmware del display

Il display disegna quello che gli manda il telefono: mappa, percorso, svolte e avvisi. Non calcola percorsi e non conosce le strade. Il dialogo tra i due è in [PROTOCOLLO.md](PROTOCOLLO.md).

Scheda: Waveshare ESP32-P4-WIFI6-Touch-LCD-4C, rotonda, 720x720. Il chip principale è un ESP32-P4; il Bluetooth sta in un secondo chip, un ESP32-C6.

| Cartella | Contenuto |
| --- | --- |
| `components/minimap` | Tutto quello che non dipende dalla scheda: messaggi, mappa, disegno, interfaccia, avvisi. Si compila anche al computer |
| `main` | La scheda: pannello, tocco, luce, Bluetooth (NimBLE), aggiornamenti |
| `radio` | Il firmware dell'ESP32-C6: [ESP-Hosted](https://components.espressif.com/components/espressif/esp_hosted) di Espressif con il solo Bluetooth |
| `prove` | Prove e schermo simulato |

## Provarlo senza la scheda

Bastano `g++` (C++20) e `make`:

```
make -C firmware/prove prove     # messaggi uguali byte per byte a quelli dell'app, messaggi rotti, disegno di dati rovinati, aggiornamenti andati male
make -C firmware/prove schermo   # lo schermo simulato, in /tmp/minimap-prove/schermo
```

Lo schermo simulato legge comandi da tastiera o da un programma (sono in cima a `prove/schermo.cpp`) e salva immagini. È lo stesso codice che gira sulla scheda. `DisplayLinkTest`, tra le
prove dell'app, lo collega al lato Android e simula pacchetti persi e collegamenti che cadono; `DisplayTripTest` ci fa viaggi interi con svolte, "strada chiusa", GPS perso e internet che manca.

### Il programma vero, senza la scheda

`prove/emulata/accensione.py` accende il firmware compilato per i chip 3.x nell'emulatore di Espressif, che ha il chip, la sua ROM e la sua memoria: tutta l'accensione gira davvero, dal
programma di avvio al primo fotogramma, a ESP-Hosted e a NimBLE. Pannello, tocco e C6 non ci sono: al loro posto rispondono i segnaposto di `pezzi.py`. Controlla che la memoria basti e che
un guasto, messo apposta in vari passi, non faccia ripartire il display per sempre. Se il programma si ferma anche una volta sola senza che sia stata la prova, la prova va male. La 0.1.0 lì dentro si ferma nello stesso punto in
cui si è fermata sulla scheda. L'emulatore ha un difetto con le istruzioni che leggono i segnali dei numeri con la virgola (`fflags`): la prova lo riconosce guardando l'istruzione, lo rimedia, e scrive quante volte è servito.

```
# qemu-system-riscv32 si scarica da github.com/espressif/qemu/releases, dalla esp-develop-9.2.2-20261109 in poi
QEMU=/percorso/qemu-system-riscv32 python3 firmware/prove/emulata/accensione.py build/v3
```

## Compilarlo

Serve [ESP-IDF](https://docs.espressif.com/projects/esp-idf/en/v5.5.7/esp32p4/get-started/index.html) 5.5, dalla 5.5.5 in su; provato con la 5.5.7.

```
# ESP32-P4 dalla revisione 3.0 in su
idf.py -C firmware -B build/v3 -DSDKCONFIG=build/v3/sdkconfig build

# ESP32-P4 prima della 3.0: il chip è diverso e vuole un firmware suo
idf.py -C firmware -B build/v1 -DSDKCONFIG=build/v1/sdkconfig "-DSDKCONFIG_DEFAULTS=sdkconfig.defaults;sdkconfig.v1" build

# ESP32-C6
idf.py -C firmware/radio -B build/c6 -DSDKCONFIG=build/c6/sdkconfig build
```

La revisione del chip la scrive il programma di installazione appena si collega (`esptool chip_id`). Il firmware sbagliato non parte, ma non fa danni.

La prima installazione passa dal cavo USB-C, dalla pagina di [installazione](installazione/LEGGIMI.md), oppure `idf.py -C firmware -B build/v3 flash monitor`. Dopo, gli aggiornamenti arrivano dal telefono. Un firmware nuovo resta in prova finché il telefono non
riesce a parlarci: se si riavvia da solo tre volte, se tre collegamenti non riescono o se in mezz'ora nessuno riesce a parlarci, torna quello di prima.

## La memoria del chip

È poca, e ci devono stare insieme il disegno, le pile dei compiti e la radio. Chi chiede un pezzo grosso dice dove lo vuole (`minimap/memory.h`): nessuna impostazione generale decide per lui.
Misurata nell'emulatore con la 0.1.4 e senza PPA; in KB, solo quella che può usare anche la radio:

| | presi | restano |
| --- | ---: | ---: |
| all'accensione | | 382 |
| appunti, pannello, tocco, schermo | 1 | 381 |
| i due che disegnano: strisce da 16 righe, 69 KB l'uno, e la pila di `strisce` | 152 | 229 |
| pile di `schermo` e `mappa` | 25 | 204 |
| ESP-Hosted: pacchetti, code e quattro compiti | 38 | 166 |
| NimBLE: pila e oggetti; le sue code stanno in quella esterna | 8 | 158 |
| quando il C6 risponde: due pezzi da 30 KB se ha il programma di fabbrica, tre da 15 se ha il nostro | 61 | 97 |
| i compiti che ESP-Hosted accende per poco | 4 | **93 di margine** |

**Questi numeri vengono dall'emulatore**, dove pannello, collegamento I2C, tocco e luce sono finti. **Sulla scheda vera, con la 0.1.3**: 382 KB liberi all'accensione, il pezzo più grande 296; a regime, con il Bluetooth acceso e il C6 di
fabbrica, 199 liberi, il pezzo più grande 92; della memoria esterna 16,2 MB. Resta più del previsto perché parte di quello che ESP-Hosted chiede lì finisce nella memoria esterna.

La 0.1.4 prende in più:

| | memoria del chip | memoria esterna |
| --- | ---: | ---: |
| la terza striscia, solo se la PPA funziona | 46 KB: a regime ne restano circa 153, **da verificare sulla scheda** | |
| i fogli della mappa, con righe che non si pestano i piedi nella cache | | 512 KB |
| la prova di velocità, solo mentre gira | | 8,5 MB |

Il viaggio della prova di velocità occupa 55 KB della flash. La memoria che i riavvii non cancellano cresce di 28 byte.

Il pezzo intero più grande, prima degli ultimi due, è di 94 KB: ne serve uno da 30. Le ultime due righe non sono misurate, vengono dal codice di ESP-Hosted. Nella memoria esterna stanno le tre immagini del pannello, i due fogli
della mappa, da 4,25 MB l'uno, i loro segni (128 KB l'uno) e chi li prepara: li usa solo chi disegna una mappa nuova, non ogni fotogramma.

## Dove se ne va il tempo

Il pannello legge di continuo la sua immagine dalla memoria esterna, circa 200 MB al secondo, e chi disegna usa la stessa memoria: quasi tutto il tempo di un fotogramma è attesa. Sulla scheda vera la 0.1.3 ci metteva 47-52 ms, e faceva
13 fotogrammi al secondo mentre si toccava e 7 da ferma. Per questo dalla 0.1.4:

- se non è cambiato niente non si ridisegna, tranne una volta al secondo (`Screen::changed`);
- le strisce finite le porta al pannello la **PPA** (`main/writer.h`), la parte del chip fatta per spostare immagini, mentre i processori disegnano già le altre. All'accensione si controlla che scriva gli stessi byte dei processori e in
  meno di 20 ms; se no, se dà un errore o se smette di rispondere, tornano i processori, per sempre. Se il programma si ferma due volte di fila con la PPA, la volta dopo si parte senza (vedi sotto quando se lo ricorda);
- le parti opache delle scritte si copiano, e il fondo si cancella solo dove la mappa non lo copre;
- chi disegna si riposa un quinto del tempo che ha lavorato, non un terzo.

Ogni 10 secondi, dopo la riga dei fotogrammi al secondo, c'è quella dei tempi, in microsecondi per fotogramma:

    TEMPI us per fotogramma: prepara= aspetta-pannello= disegna= mostra= (mappa= linee= scritte= scrive=) scrive-con=ppa pannello-al-secondo= senza-dati: ppa= processori= altro=

I primi quattro sono tempo che passa; quelli tra parentesi stanno dentro `disegna` e sommano i due processori, attese comprese: `scrive` è quanto portano al pannello, o quanto aspettano la PPA. `SCRITTURA per immagine` esce una volta
all'accensione, e confronta la PPA con un processore solo.

**La prova di velocità** si fa dalla prova dello schermo, tenendo premuto "prova velocità": 40-50 secondi di un viaggio inventato (`main/viaggio.bin`), con la mappa che gira, la linea e i riquadri, nelle quattro posizioni. Se c'è la PPA la
prima si rifà con i processori. Un tocco la ferma, e un telefono che si collega anche. I risultati restano sullo schermo fino a un tocco, e nei messaggi si ripetono ogni minuto:

    VELOCITA verso=270 scrive=ppa al-secondo= media-us= peggiore-us= pausa-ms= fotogrammi= memoria-kb= gradi=

`verso` è di quanto è girata l'immagine, in senso orario: 270 è con le prese a destra. `pausa-ms` è il tempo più lungo tra un'immagine e la successiva. `viaggio.bin` lo rifà `make -C firmware/prove viaggio`, da un viaggio
registrato in `DisplayTripTest` in una città che non esiste.

A metà di ogni posizione si rifà la mappa, come guidando (`mappe-nuove=`). Con un telefono già abbinato la prova dello schermo non compare da sola: a Bluetooth del telefono spento, tenere premuto "Prova dello schermo" mentre lo aspetta.

**Se il pannello resta senza dati** l'immagine salta. Pannello, PPA e processori leggono la stessa memoria esterna, e nessuno ha la precedenza. Il programma se ne accorge da solo (`board::starved`): dopo ogni fotogramma e a ogni giro legge il segno grezzo del chip (`underrun_int_raw`), che resta acceso finché non lo si cancella. L'interruzione di IDF che lo cancellerebbe è spenta, quindi il messaggio `can't fetch data from external memory fast enough` non esce più: c'è `il pannello è rimasto senza dati mentre ...`, la prima volta per ogni caso, e il conto da quando si è acceso in `senza-dati`:

- `ppa`: mentre scriveva la PPA. Alla prima volta tornano i processori, e la scelta resta negli appunti;
- `processori`: mentre scrivevano loro. Il problema è altrove;
- `altro`: all'accensione del pannello, o mentre nessuno mostrava un fotogramma, per esempio preparando una mappa. Non è colpa della PPA.

Prima di provare la PPA si guarda il pannello a riposo, tre volte per 50 ms: se resta senza dati ogni volta quel segno non dice niente, lo si scrive e non la si toglie.

**La scelta di non usare la PPA** sta negli appunti (`scelte`, `senza-ppa`) insieme al programma per cui vale: uno nuovo la riprova. Si scrive se toglie dati al pannello, se smette di rispondere, se con lei il programma si è fermato due volte di fila e senza di lei va bene per un minuto, o a mano. A mano: nella prova dello schermo tenere premuta per sei secondi la riga piccola "Programma ..., PPA accesa"; lo schermo riparte con l'altro modo. Il conto delle partenze finite male torna a zero solo dopo un minuto con la PPA e il pannello sempre servito.

## Se il display non parte

Ogni passo dell'accensione scrive nei messaggi quanta memoria resta e si segna in un pezzo di memoria che i riavvii non cancellano (`main/boot.cpp`, `minimap/boots.h`). Se il programma si
ferma, si blocca o si riavvia da solo, alla partenza dopo lo dice, con il passo, il motivo, il compito e l'indirizzo. Dopo tre partenze finite male di fila parte in **modo minimo**: niente mappa e niente compiti, solo una frase
già disegnata sul pannello e il Bluetooth, così il telefono può mandare un programma nuovo. Se si ferma due volte anche quello resta la frase, senza Bluetooth; se invece è il pannello a fermarlo non lo si tocca più. Ogni
dieci secondi scrive la riga PROVA, con `avvio=minimo` e la causa:

    PROVA tocco=no radio=si versione=2.13.1 bluetooth=si pannello=si avvio=minimo causa=strisce: il programma si è fermato, abort() was called at PC 0x4008bc71 on core 0, compito main

Il conto riparte da zero dopo un minuto con tutto in funzione, staccando la corrente, o con un programma nuovo. Pannello e radio hanno un conto loro, e quando finisce si va avanti senza. Un
firmware arrivato dal telefono e ancora in prova torna invece a quello di prima.

## Se la radio cade

ESP-Hosted, quando perde il C6, ferma tutto il programma: non c'è modo di riprendere il collegamento senza riavviare. Succeda mentre la radio parte o a viaggio iniziato, quella partenza va sul conto della radio
e non porta mai al modo minimo: si riparte con la mappa, e si riprova. Alla quarta caduta senza un minuto buono in mezzo si parte senza radio, con la frase "Il Bluetooth non risponde. Stacca e riattacca la corrente.". Se invece ogni
volta funziona per più di un minuto si riparte sempre con la radio, senza limite: un viaggio con qualche interruzione è meglio di un viaggio senza indicazioni.

Che sia stata la radio lo dicono `eh_host_port_restart_host`, da cui ESP-Hosted passa prima di fermarsi, e il compito che si è fermato: `schermo`, `strisce` e `mappa` sono nostri, a meno che stessero mandando qualcosa. Nel dubbio
è la radio: se poi il guasto continua anche senza, da lì in poi conta come gli altri.

**Il C6 di fabbrica** si presenta senza dire la versione e non risponde a nessuna domanda: ognuna costa 5 secondi, e con la 0.1.3 il Bluetooth si accendeva dopo 29. Il suo Bluetooth però è già acceso. Perciò a un C6 che non dice la versione non si
chiede niente e si parte subito; solo se dopo 5 secondi il Bluetooth non risponde gli si chiede di accenderlo. A un C6 con un programma recente si chiede come sempre.

## Se il pannello non si accende

Riavvia fino a tre volte, poi resta acceso con lo schermo nero: il Bluetooth e la porta seriale servono a capire che cosa non va. Ogni dieci secondi scrive una riga come questa, che la pagina di installazione sa leggere:

    PROVA tocco=si radio=si versione=2.13.1 bluetooth=si pannello=no avvio=completo causa=comandi di accensione: ESP_ERR_TIMEOUT

La causa è il passo dell'accensione (`kSteps` in `main/board.cpp`) e l'errore, oppure `bloccato` se non ha mai risposto. Si riprova staccando la corrente, o con un programma nuovo.

## Da che parte stanno le prese

Nel verso del pannello le prese USB stanno in alto: si parte così. Lo schermo si può montare anche con le prese a destra, in basso o a sinistra, e l'immagine e il tocco si girano insieme:

- nella prova dello schermo, tenendo premuto il tasto in basso: ogni volta un quarto di giro, e le prese passano dall'alto a sinistra, in basso, a destra. "PRESE USB QUI" sta sempre dalla loro parte;
- dall'app: Menu, Display, "Gira l'immagine: dove vedi le prese USB?".

Il display se lo ricorda anche spento, negli appunti, con i numeri di `verse` (`minimap/messages.h`): 0 e 1 sono gli stessi di quando si girava solo di mezzo giro, quindi aggiornando l'immagine resta com'era. Il verso resta anche
in una memoria che i riavvii non cancellano, per la frase del modo minimo quando gli appunti non si aprono; se in più è mancata la corrente la frase esce nel verso del pannello.

Tornando a un firmware prima della 0.1.4 con le prese di lato, quello mostra l'immagine girata di mezzo giro.

## Che cosa non è ancora provato

Su una scheda vera (chip 3.2) la 0.1.3 parte: l'immagine è nitida e non specchiata, i colori sono giusti, il tocco segue il dito anche con l'immagine a rovescio, la radio con il programma di fabbrica risponde e il Bluetooth si accende. **Il resto non ha ancora girato su una scheda vera**, e il firmware per i chip prima della 3.0 nemmeno nell'emulatore. Restano da provare lì:

- lo schermo girato di lato, regolazione della luce: quanto si legge al sole e quanto disturba di notte (i valori stanno tutti in `DisplayLight.kt`, nell'app);
- la PPA, i fotogrammi al secondo con la mappa in movimento e se il pannello riesce sempre a leggere in tempo: li dice la prova di velocità;
- il Bluetooth acceso in pochi secondi con il C6 di fabbrica;
- Bluetooth: abbinamento, velocità vera, convivenza con l'audio verso l'autoradio;
- gli aggiornamenti del C6: finché non sono provati il display non dichiara di saperli fare;
- display spento e riacceso, telefono riavviato: devono ricollegarsi da soli, senza toccare niente;
- il C6 che si blocca durante un viaggio;
- temperatura al sole e leggibilità.

Ogni 10 secondi il firmware scrive sulla seriale fotogrammi al secondo (da fermo circa uno: non c'è niente da ridisegnare), tempo del fotogramma più lento e della mappa più lenta, temperatura, memoria libera e quanto resta delle pile dei compiti.

## Licenze

I comandi di accensione del pannello (`main/panel.c`) sono di Waveshare, licenza Apache 2.0: il testo è in `main/licenze`. I componenti scaricati durante la compilazione hanno le loro.
