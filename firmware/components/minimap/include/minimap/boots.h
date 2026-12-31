#pragma once

#include <cstddef>
#include <cstdint>

namespace minimap {

/**
 * Quante partenze di fila sono finite male, e dove. Sta nella memoria che resta anche riavviando. Una partenza è finita bene solo quando il display è rimasto
 * acceso [Boots::kStableMs] con tutto in funzione; prima di allora ogni riavvio che nessuno ha chiesto conta, qualunque cosa l'abbia provocato. Dopo [kMost] il
 * display non riprova più tutto da capo: parte in modo minimo e dice che cosa è successo.
 *
 * Il pannello e la radio hanno un conto loro ([Attempts]) e un'uscita migliore: andare avanti senza. Finché tocca a quello, qui non si conta. Per la radio vale finché è
 * accesa, non solo mentre parte: se il collegamento con il C6 cade, ESP-Hosted ferma tutto il programma. Nel dubbio la colpa è sua, perché il suo conto finisce con la
 * mappa sullo schermo; e se a fermarsi era altro, spenta la radio continua, e da lì in poi si conta qui.
 *
 * Non ha costruttore: all'accensione dentro c'è un numero qualunque, e lo si riconosce da [check].
 */
struct Boots {
    enum Step : uint32_t { Notes, Panel, Touch, Sheets, Display, Strips, Tasks, Radio, Running, Steps };
    enum Care : uint32_t { Mine, PanelTries, RadioTries };
    /** Di chi è stata la colpa. Nobody: non si sa, il programma non ha fatto in tempo a scriverlo. */
    enum Blame : uint32_t { Nobody, Ours, TheRadio };
    static constexpr uint32_t kMost = 3;
    /** Due volte nel modo minimo e si ferma anche quello: da lì in poi solo l'avviso sul pannello, se non è lui a fermare tutto, e le parole sul cavo. */
    static constexpr uint32_t kMostMinimal = kMost + 2;
    static constexpr uint32_t kStableMs = 60'000;

    uint32_t program, bad, step, care, planned;
    /** In questa partenza si è accesa la radio; di chi è la colpa; il pannello ha fermato anche il modo minimo, e non lo si tocca più. */
    uint32_t radio, blame, dark;
    /** Che cosa si è fermato: l'indirizzo dell'istruzione, chi l'aveva chiamata, e la memoria che mancava. */
    uint32_t address, caller, wanted, caps;
    char what[80], task[16];
    uint32_t check;

    /** Da chiamare a ogni partenza, prima di ogni altra cosa. [fresh]: è arrivata la corrente o si è premuto RESET. [ours]: di sicuro non è stata la radio. Dà
     *  true se la partenza di prima è finita male, chiunque la conti. */
    bool wake(bool fresh, uint32_t now, bool ours) {
        bool ended = true;
        if (fresh || check != sum() || program != now) {
            clear();
            program = now;
            ended = false;
        } else if (planned != 0) {
            // Un riavvio voluto non dice niente, né in bene né in male.
            ended = false;
        } else if (step == Panel && minimal()) {
            dark = 1;
        } else if (care == PanelTries || (radio != 0 && !ours && blame != Ours)) {
            // Lo conta già chi accende quel pezzo, e quando le prove finiscono va avanti senza.
        } else {
            bad++;
        }
        planned = radio = 0;
        care = Mine;
        seal();
        return ended;
    }
    bool minimal() const { return bad >= kMost; }
    /** Anche il modo minimo si è fermato: niente radio, solo l'avviso. */
    bool bare() const { return bad >= kMostMinimal; }
    void at(Step s, Care c = Mine) {
        step = s;
        care = c;
        if (c == RadioTries) radio = 1;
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
        address = caller = wanted = caps = blame = 0;
        what[0] = task[0] = 0;
        seal();
    }
    void clear() {
        bad = step = care = planned = radio = dark = 0;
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
