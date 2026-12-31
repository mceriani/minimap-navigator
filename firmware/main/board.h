#pragma once

#include <cstddef>
#include <cstdint>

/** La scheda Waveshare ESP32-P4-WIFI6-Touch-LCD-4C: pannello, luce, tocco e temperatura. */
namespace board {

constexpr int kSide = 720;
/** Rosso, verde e blu, 8 bit l'uno: con meno colori le sfumature della mappa farebbero le righe. */
constexpr int kPixelBytes = 3;

/**
 * Accende il pannello, con la luce spenta. Se non parte riavvia, fino a tre volte; poi va avanti senza: Bluetooth e porta seriale servono proprio a capire che
 * cosa non va.
 */
void start();
/** Accende il tocco e il termometro. Senza, il display funziona lo stesso. */
void startSenses();

/** Il pannello è acceso. Se no [image] e [show] non si possono usare. */
bool shows();
/** Dove si è fermato il pannello e l'errore, su una riga sola. Vuoto se va. */
const char* trouble();

/** L'immagine da riempire: [kSide] righe di [kSide] pixel, ognuno blu, verde e rosso. */
uint8_t* image();
/** La mostra tutta insieme e passa alla prossima. [written]: l'hanno scritta i processori, e una parte può essere ancora nella cache. */
void show(bool written = true);
/** Quante volte il pannello ha letto un'immagine intera, dall'accensione. */
uint32_t refreshes();
/**
 * Dall'ultima volta che lo si è chiesto il pannello è rimasto almeno una volta senza pixel: la memoria esterna non glieli ha dati in tempo, e l'immagine può essere
 * saltata. Costa quanto leggere un registro.
 */
bool starved();

/** La luce, da 0 a 100. */
void light(int percent);

/** true se c'è un dito, e dove. */
bool finger(float& x, float& y);

/** Il chip del tocco ha risposto all'accensione. */
bool touches();

int celsius();

/** La revisione del chip per 100: 301 è la 3.1. */
uint16_t revision();

}  // namespace board
