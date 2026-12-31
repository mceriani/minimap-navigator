#pragma once

#include <cstddef>
#include <cstdint>

/** La scheda Waveshare ESP32-P4-WIFI6-Touch-LCD-4C: pannello, luce, tocco e temperatura. */
namespace board {

constexpr int kSide = 720;
/** Rosso, verde e blu, 8 bit l'uno: con meno colori le sfumature della mappa farebbero le righe. */
constexpr int kPixelBytes = 3;

/**
 * Accende il pannello, con la luce spenta, il tocco e il termometro. Se il pannello non parte riavvia, fino a tre volte; poi va avanti senza: Bluetooth e porta
 * seriale servono proprio a capire che cosa non va. [powered]: è arrivata la corrente, non un riavvio. [program]: un numero diverso per ogni programma.
 */
void start(bool powered, uint32_t program);

/** Il pannello è acceso. Se no [image] e [show] non si possono usare. */
bool shows();
/** Dove si è fermato il pannello e l'errore, su una riga sola. Vuoto se va. */
const char* trouble();

/** L'immagine da riempire: [kSide] righe di [kSide] pixel, ognuno blu, verde e rosso. */
uint8_t* image();
/** La mostra tutta insieme e passa alla prossima. */
void show();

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
