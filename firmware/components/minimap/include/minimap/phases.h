#pragma once

#include <cstdint>

namespace minimap {

/** Quanto tempo se ne va in ogni parte del disegno, in colpi di [clock]. Ognuno dei due che disegnano ha il suo; chi misura li somma. */
struct Phases {
    uint32_t (*clock)() = nullptr;
    /** La mappa copiata dal foglio; linee e percorso sopra; nomi, scritte e auto; il passaggio all'immagine del pannello. */
    uint32_t map = 0, lines = 0, signs = 0, write = 0;

    /** Quello che è passato da [since] va in [where], e si riparte da adesso. */
    void add(uint32_t Phases::*where, uint32_t& since) {
        if (clock == nullptr) return;
        const uint32_t now = clock();
        this->*where += now - since;
        since = now;
    }
    void clear() { map = lines = signs = write = 0; }
};

}  // namespace minimap
