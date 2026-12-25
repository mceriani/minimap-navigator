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

/** false se la radio non risponde. Può durare qualche secondo. */
bool start(Events events);

/** Manda un pacchetto. false se la coda è piena. */
bool send(const minimap::Bytes& packet);

/** C'è un telefono abbinato. */
bool paired();
/** Dimentica il telefono abbinato: può collegarsene un altro. */
void forget();

/** La versione del firmware del C6, letta all'avvio. */
std::string version();

}  // namespace radio
