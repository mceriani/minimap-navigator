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

## Schermo montato con le prese in alto

L'immagine e il tocco si girano di mezzo giro tenendo premuto il tasto in basso nella prova dello schermo, oppure dall'app: Menu, Display, "Gira l'immagine". Il display se lo ricorda anche
spento.

## Che cosa non è ancora provato

Il firmware compila per tutti e due i tipi di chip, ma **non ha ancora girato su una scheda vera**. Restano da provare lì:

- pannello, colori, tocco, regolazione della luce (l'app per ora non la cambia mai: sta sempre al massimo, anche di notte);
- fotogrammi al secondo e quanto è occupata la memoria esterna (tre immagini da 1,5 MB lette di continuo dal pannello);
- Bluetooth: abbinamento, velocità vera, convivenza con l'audio verso l'autoradio;
- che il C6 di fabbrica risponda, e i suoi aggiornamenti: finché non sono provati il display non dichiara di saperli fare;
- display spento e riacceso, telefono riavviato: devono ricollegarsi da soli, senza toccare niente;
- il C6 che si blocca durante un viaggio;
- temperatura al sole e leggibilità.

Ogni 10 secondi il firmware scrive sulla seriale fotogrammi al secondo, tempo del fotogramma più lento e della mappa più lenta, temperatura e memoria libera.

## Licenze

I comandi di accensione del pannello (`main/panel.c`) sono di Waveshare, licenza Apache 2.0: il testo è in `main/licenze`. I componenti scaricati durante la compilazione hanno le loro.
