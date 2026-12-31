#pragma once

#include <cstdint>

namespace minimap {

/**
 * Quante volte di fila si è provato ad accendere qualcosa senza riuscirci. Sta nella memoria che resta anche riavviando: si conta PRIMA di provare, perché chi
 * si blocca o riavvia tutto a metà non torna qui a dirlo. Senza il conto il display ripartirebbe per sempre senza spiegare niente a chi guarda.
 *
 * Non ha costruttore: all'accensione dentro c'è un numero qualunque, e lo si riconosce da [check].
 */
struct Attempts {
    uint32_t count, step, error, owner, check;

    /**
     * Da chiamare a ogni partenza. Si ricomincia da zero se è arrivata la corrente o si è premuto RESET ([powered]), e se il programma è un altro ([program]): dopo un
     * aggiornamento, o tornando a quello di prima, i tentativi falliti dell'altro non contano.
     */
    void wake(bool powered, uint32_t program) {
        if (!powered && check == sum() && owner == program) return;
        owner = program;
        passed();
    }
    /** Si può provare ancora, e la prova è contata. false dopo [most] prove. */
    bool begin(uint32_t most) {
        if (count >= most) return false;
        count++;
        step = 0;
        error = 0;
        seal();
        return true;
    }
    /** A che punto si è: se ci si blocca qui, alla partenza dopo si sa. */
    void at(uint32_t s) {
        step = s;
        seal();
    }
    void failed(uint32_t e) {
        error = e;
        seal();
    }
    void passed() {
        count = step = error = 0;
        seal();
    }

private:
    uint32_t sum() const { return (((count * 31 + step) * 31 + error) * 31 + owner) ^ 0x5a17c6e1; }
    void seal() { check = sum(); }
};

}  // namespace minimap
