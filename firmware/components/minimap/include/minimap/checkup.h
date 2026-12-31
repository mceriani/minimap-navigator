#pragma once

#include <string>

#include "minimap/overlay.h"

namespace minimap {

/** Quello che il display sa di sé, da dire a parole a chi lo ha appena acceso. */
struct Checks {
    enum State : uint8_t { Wait, Good, Bad };
    /** La versione del firmware, e la revisione del chip per 100: 301 è la 3.1. */
    std::string version;
    int chip = 0;
    bool touch = true;
    /** Chi porta l'immagine al pannello, in due parole. Vuoto se non si può scegliere. */
    std::string writes;
    /** Il chip della radio risponde; la sua versione. */
    State radio = Wait;
    std::string radioVersion;
    /** Il telefono può vedere il display. */
    State bluetooth = Wait;

    /** La radio risponde ma il Bluetooth no: si può riscrivere il suo programma, ma solo se chi guarda lo conferma. */
    enum Repair : uint8_t { None, Offered, Running, Done, Failed } repair = None;
    int repairPercent = 0;

    bool operator==(const Checks&) const = default;
};

/**
 * La prova dello schermo: si vede finché nessun telefono è abbinato. Serve a capire a occhio, senza il telefono, se l'immagine è dritta e centrata, se i
 * colori sono giusti, se il tocco risponde e se il Bluetooth è acceso. La mappa è inventata.
 */
class Checkup {
public:
    /** [touched]: un dito ha già toccato lo schermo. [turn]: di quanti quarti di giro è girata l'immagine. Rifà solo quello che è cambiato. */
    void update(const Checks& c, bool touched, int turn);
    /** La riga del programma, in basso: dove comincia e quanto è alta. Tenendola premuta a lungo si cambia chi porta l'immagine al pannello. */
    static constexpr float kFootTop = 530, kFootHigh = 48;
    const Overlay& picture() const { return picture_; }
    const Overlay& words() const { return words_; }

private:
    Overlay picture_, words_;
    Checks drawn_;
    bool touched_ = false, ready_ = false;
    int turn_ = 0;
};

/** La domanda prima di riscrivere il programma della radio, e come sta andando. */
void addRepair(Drawing& d, const Checks& c);

}  // namespace minimap
