#pragma once

#include <functional>
#include <string>

#include "minimap/bytes.h"

/**
 * Il Bluetooth verso il telefono. Il display si annuncia e aspetta; un telefono solo, abbinato con il codice di 6 cifre. La radio sta in un altro chip, l'ESP32-C6.
 * Le funzioni di [Events] sono chiamate dal processo del Bluetooth: devono solo prendere nota.
 */
namespace radio {

struct Events {
    /** Qualcuno si è collegato, non si sa ancora se è il telefono giusto; e se n'è andato, che si sia fatto riconoscere o no. */
    std::function<void()> arrived, left;
    /** Il telefono è collegato, cifrato e in ascolto. [most]: il pacchetto più lungo che si può mandare. */
    std::function<void(size_t most)> connected;
    std::function<void()> disconnected;
    /** A collegamento già aperto è cambiato il pacchetto più lungo. */
    std::function<void(size_t most)> longest;
    std::function<void(minimap::Bytes&&)> packet;
    /** Il codice da mostrare; vuoto quando non serve più. */
    std::function<void(const std::string&)> code;
};

/** Che cosa va: il chip della radio non risponde, risponde ma il Bluetooth non parte, il telefono può vedere il display. */
enum class Found : uint8_t { Nothing, NoBluetooth, Everything };
/** Legge dagli appunti se c'è già un telefono abbinato. Prima di tutto il resto. */
void recall();
/** Può durare molti secondi. */
Found start(Events events);

/**
 * Riscrive il programma del C6 con quello che sta nella partizione "radio", mandandolo dallo stesso collegamento. Dal cavo USB non si può: ha un connettore suo.
 * Il C6 scrive nella copia che non sta usando e cambia copia solo alla fine, dopo averla controllata: se la corrente manca prima, riparte quella di adesso.
 * Se va bene bisogna riavviare tutto. [progress] da 0 a 100.
 */
bool repair(const std::function<void(int)>& progress);

/** Manda un pacchetto. false se la coda è piena. */
bool send(const minimap::Bytes& packet);

/** C'è un telefono abbinato. Si sa subito, prima ancora che la radio risponda: resta scritto dall'ultima volta. */
bool paired();
/** Dimentica il telefono abbinato: può collegarsene un altro. */
void forget();

/** La versione del firmware del C6, letta all'avvio. */
std::string version();

}  // namespace radio
