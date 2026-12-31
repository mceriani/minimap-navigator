# Installare il firmware dal PC

La pagina `creata/installa-schermo.html` è un file solo, con dentro tutto: si apre con Chrome o Edge su Windows, senza internet e senza installare niente. Riconosce il chip, salva una copia del programma di fabbrica, installa quello giusto, controlla che sia uguale al file, riavvia lo schermo e legge che cosa dice.

## Per chi installa (Windows)

1. Salva `installa-schermo.html` sul PC e aprilo con Chrome: tasto destro sul file, «Apri con», Google Chrome. Va bene anche Edge.
2. Attacca il cavo USB alla presa dello schermo con scritto **USB TO UART**. Quella di fianco, con scritto USB, non va bene.
3. Premi «Collega lo schermo», scegli la riga con COM e un numero, premi «Connetti».
4. Premi «Salva la copia» e aspetta circa 7 minuti. Solo la prima volta: se il nostro programma c'è già la pagina lo riconosce e manda direttamente al punto 5. La copia salvata allora resta buona.
5. Premi «Installa» e aspetta un paio di minuti. Sullo schermo compare «Prova dello schermo» (se aspetta un telefono già abbinato: spegni il Bluetooth del telefono e tieni premuto «Prova dello schermo»): la scritta PRESE USB QUI deve stare dalla parte delle prese. Se non è dritta, tieni premuto il tasto in basso: ogni volta fa un quarto di giro.

Se sullo schermo c'è già il nostro programma, l'abbinamento con il telefono e il verso dell'immagine restano. La pagina tiene gli appunti solo se la tabella è la nostra e ogni loro pagina ha l'impronta giusta: dopo una prima installazione interrotta lì c'è ancora roba di fabbrica, e la svuota. Per svuotarli comunque c'è «Ricomincia da zero».

Se qualcosa non va, la pagina dice che cosa fare. Il tasto «Copia i messaggi» copia tutto quello che serve a chi aiuta.

Se l'installazione si interrompe: riattacca il cavo, ricarica la pagina, premi «Collega lo schermo», poi «Ho già la copia», poi «Installa». Non serve un'altra copia, e la pagina rifiuta di farla: sullo schermo c'è già un pezzo del nostro programma.

Se si interrompe mentre si rimette il programma di fabbrica, invece, si sceglie di nuovo il file: la pagina se lo ricorda e lo dice.

Se lo schermo resta nero ma la pagina dice «il pannello non si accende», il display ha provato tre volte e poi è rimasto acceso ad aspettare; tra parentesi c'è a che punto si è fermato. Riprova da capo solo staccando la corrente.

Se lo schermo riparte sempre da capo si installa lo stesso: la pagina lo ferma prima di scrivere. Se lo vede ripartire tre volte lo dice, con che cosa fare dopo; se è la radio che non risponde dice che ci sta riprovando, ed è previsto. «Copia i messaggi» tiene la prima partenza, le ultime e quelle finite in modo diverso.

Per tornare al programma di fabbrica va bene il file salvato al punto 4, oppure l'immagine ufficiale di Waveshare per questo schermo, da 16 MB, che sta nel loro repository `ESP32-P4-WIFI6-Touch-LCD-XC`, cartella `firmware`. Quella del 6/11/2026 è solo per i chip 3.x: su un altro chip la pagina la rifiuta.

## Se la pagina non va: esptool

`esptool` di Espressif, dalla pagina delle versioni del suo repository, è un programma solo per Windows. COM3 è il numero che si legge in Gestione dispositivi, Porte.

    esptool --port COM3 flash-id
    esptool --port COM3 --baud 921600 read-flash 0 0x2000000 copia-di-fabbrica.bin
    esptool --port COM3 --baud 921600 write-flash 0x2000 riserva-chip-da-300-a-399.bin
    esptool --port COM3 --baud 921600 write-flash 0 copia-di-fabbrica.bin

Il primo comando dice la revisione: per quelle 1.x si usa `riserva-chip-da-100-a-199.bin`. L'ultimo rimette il programma di fabbrica.

## Per chi la crea

    idf.py -B build/v3 -D SDKCONFIG=build/v3/sdkconfig build
    idf.py -B build/v1 -D SDKCONFIG=build/v1/sdkconfig -D SDKCONFIG_DEFAULTS="sdkconfig.defaults;sdkconfig.v1" build
    (cd radio && idf.py -B ../build/c6 -D SDKCONFIG=../build/c6/sdkconfig build)
    cd installazione && npm ci
    node crea.mjs ../build/v3 ../build/v1 ../build/c6
    # con la foto di dove si attacca il cavo, che non sta nel repository
    DISEGNO=/altrove/foto.jpg node crea.mjs ../build/v3 ../build/v1 ../build/c6 /altrove/pagina.html
    # solo la pagina, con dentro i programmi di una già fatta
    node crea.mjs --da VECCHIA.html
    CHROME=/percorso/chrome node prove/prove.mjs
    # la prossima edizione, fuori da creata/
    PAGINA=/altrove/pagina.html CHROME=/percorso/chrome node prove/prove.mjs

Le prove usano la pagina vera con una scheda finta (`prove/finta.js`), anche con il cavo che si stacca, byte rovinati e chip sbagliati. Non provano la scheda vera. La libreria è esptool-js di Espressif, licenza Apache 2.0; la 0.7.1 non legge la memoria in modo affidabile, dalla 0.8.1 confronta ogni pezzo con l'impronta calcolata dal chip. Gli eFuse non si scrivono mai.

## Il programma della radio

Il C6 resta con il programma di fabbrica. Solo se risponde ma il suo Bluetooth non parte, lo schermo chiede se riscriverlo, tenendo premuto un tasto: il nuovo sta nella partizione `radio`. Il C6 ha due copie e scrive in quella che non usa: se manca la corrente mentre scrive riparte quella di prima. Una volta passato al nuovo, il programma di avvio di fabbrica non torna indietro da solo; lo fa il nostro (`radio/main/main.c`) se dopo tre accensioni il Bluetooth non è mai partito. Se il nuovo non arriva nemmeno a partire serve un adattatore seriale sul connettore C6_UART.
