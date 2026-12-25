#pragma once

#include <deque>

#include "minimap/session.h"

namespace minimap {

/** Dov'è l'auto in questo istante, in mezzo tra due posizioni del telefono. */
struct Moment {
    World at;
    /** Radianti, 0 = nord, in senso orario. */
    float heading;
    float zoom;
    /** Metri al secondo e decimetri. */
    float speed;
    float doneDm, colouredDm;
    /** L'ultima posizione già cominciata: da lì vengono le cose che non si possono mescolare. */
    Pose pose;
};

/**
 * Le posizioni arrivano dieci volte al secondo, e non sempre puntuali: si mostrano con un piccolo ritardo, passando da una all'altra senza scatti.
 * L'orologio del telefono si ricava dal pacchetto arrivato più in fretta tra gli ultimi.
 */
class Playback {
public:
    /** false se non c'è ancora nessuna posizione valida. [delayMs] lo dice l'app nel saluto. */
    bool at(const std::deque<Session::Arrived>& poses, uint32_t delayMs, uint32_t now, Moment& out);
    void reset() { known_ = false; }

private:
    bool known_ = false;
    /** Quanto l'orologio del display è avanti su quello del telefono, in ms, senza ritardi. Si sposta piano: un salto si vedrebbe come uno scatto. */
    float ahead_ = 0;
    uint32_t base_ = 0, last_ = 0;
};

/** Quante unità della mappa ci sono in un metro, a quell'altezza. */
float unitsPerMeter(World at);

}  // namespace minimap
