#pragma once

#include <cstddef>
#include <cstdint>

namespace minimap {

/**
 * Quante partenze di fila sono finite male, e dove. Sta nella memoria che resta anche riavviando. Una partenza è finita bene solo quando il display è rimasto
 * acceso [Boots::kStableMs] con tutto in funzione; prima di allora ogni riavvio che nessuno ha chiesto conta, qualunque cosa l'abbia provocato. Dopo [kMost] il
 * display non riprova più tutto da capo: parte in modo minimo e dice che cosa è successo.
 *
 * Il pannello e la radio hanno un conto loro ([Attempts]) e un'uscita migliore: andare avanti senza. Finché tocca a quello, qui non si conta.
 *
 * Non ha costruttore: all'accensione dentro c'è un numero qualunque, e lo si riconosce da [check].
 */
struct Boots {
    enum Step : uint32_t { Notes, Panel, Touch, Sheets, Display, Strips, Tasks, Radio, Running, Steps };
    enum Care : uint32_t { Mine, PanelTries, RadioTries };
    /** Come è finita l'altra volta: qualcuno ha chiesto il riavvio, il programma si è fermato, si è bloccato. */
    enum End : uint32_t { Asked, Crashed, Stuck };
    static constexpr uint32_t kMost = 3;
    /** Due volte nel modo minimo e si ferma anche quello: da lì in poi solo parole sul cavo. */
    static constexpr uint32_t kMostMinimal = kMost + 2;
    static constexpr uint32_t kStableMs = 60'000;

    uint32_t program, bad, step, care, planned;
    /** Che cosa si è fermato: l'indirizzo dell'istruzione, chi l'aveva chiamata, e la memoria che mancava. */
    uint32_t address, caller, wanted, caps;
    char what[80], task[16];
    uint32_t check;

    /** Da chiamare a ogni partenza, prima di ogni altra cosa. [fresh]: è arrivata la corrente o si è premuto RESET. [ours]: si è fermato un compito del disegno. */
    void wake(bool fresh, uint32_t now, End end, bool ours) {
        if (fresh || check != sum() || program != now) {
            clear();
            program = now;
        } else if (planned != 0) {
            // Un riavvio voluto non dice niente, né in bene né in male.
        } else if (care == PanelTries || (care == RadioTries && end != Stuck && !ours)) {
            // Lo conta già chi accende quel pezzo, e quando le prove finiscono va avanti senza.
        } else {
            bad++;
        }
        planned = 0;
        care = Mine;
        seal();
    }
    bool minimal() const { return bad >= kMost; }
    /** Anche il modo minimo si è fermato: niente pannello e niente radio. */
    bool bare() const { return bad >= kMostMinimal; }
    void at(Step s, Care c = Mine) {
        step = s;
        care = c;
        forget();
    }
    /** Il prossimo riavvio è voluto. */
    void plan() {
        planned = 1;
        seal();
    }
    void stable() {
        bad = 0;
        seal();
    }
    void say(const char* text) {
        copy(what, sizeof(what), text);
        seal();
    }
    void seal() { check = sum(); }

    /** Senza funzioni di libreria: lo usa anche chi raccoglie i resti di un programma fermo. */
    static void copy(char* to, size_t room, const char* from) {
        size_t n = 0;
        for (; from != nullptr && from[n] != 0 && n + 1 < room; n++) to[n] = from[n] >= ' ' ? from[n] : ' ';
        to[n] = 0;
    }

private:
    void forget() {
        address = caller = wanted = caps = 0;
        what[0] = task[0] = 0;
        seal();
    }
    void clear() {
        bad = step = care = planned = 0;
        forget();
    }
    uint32_t sum() const {
        uint32_t s = 0x3c6ef372;
        const auto* p = reinterpret_cast<const unsigned char*>(this);
        for (size_t i = 0; i < offsetof(Boots, check); i++) s = (s ^ p[i]) * 16777619u;
        return s;
    }
};

}  // namespace minimap
