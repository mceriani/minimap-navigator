/** Un pannello che non si accende non deve far ripartire il display per sempre, in qualunque modo si rompa. Il conto provato è quello vero, attempts.h. */
#include <cstring>
#include <iostream>

#include "minimap/attempts.h"

using minimap::Attempts;

namespace {
int bad = 0;
void check(bool ok, const char* what) {
    std::cout << (ok ? "sì  " : "NO  ") << what << "\n";
    if (!ok) bad++;
}

enum Fault { Works, Refuses, Hangs };

/** Parte e riparte da solo finché resta acceso. Dà quante volte ha provato ad accendere il pannello; -1 se non smette mai. */
int boot(Attempts& a, bool powered, uint32_t program, Fault fault, bool& on) {
    for (int tried = 0; tried < 50; powered = false) {
        a.wake(powered, program);
        if (!a.begin(3)) {
            on = false;
            return tried;
        }
        tried++;
        a.at(4);
        a.at(5);
        if (fault == Hangs) continue;
        if (fault == Refuses) {
            a.failed(0x107);
            continue;
        }
        a.passed();
        on = true;
        return tried;
    }
    return -1;
}
}  // namespace

int main() {
    bool on = false;
    for (const int dirt : {0x00, 0xff, 0x5a}) {
        Attempts a;
        memset(&a, dirt, sizeof(a));
        check(boot(a, true, 1, Refuses, on) == 3 && !on, "non risponde: tre prove e poi resta acceso");
        check(a.step == 5 && a.error == 0x107, "  e si sa a che punto e con quale errore");
        check(boot(a, false, 1, Works, on) == 0 && !on, "  un riavvio da solo non ricomincia il giro");
        check(boot(a, true, 1, Works, on) == 1 && on, "  staccando la corrente si riprova");
        check(boot(a, true, 1, Hangs, on) == 3 && !on && a.step == 5 && a.error == 0, "si blocca a metà: tre prove, e si sa dove");
        check(boot(a, false, 2, Works, on) == 1 && on, "  un programma nuovo riprova subito, senza staccare la corrente");
        check(boot(a, false, 2, Refuses, on) == 3 && boot(a, false, 1, Works, on) == 1 && on, "  e anche quello di prima, se si torna indietro");
        memset(&a, dirt, sizeof(a));
        check(boot(a, false, 1, Refuses, on) == 3 && !on, "memoria con numeri qualunque: conta lo stesso giusto");
    }
    std::cout << (bad == 0 ? "tutto bene\n" : "PROVE ANDATE MALE\n");
    return bad == 0 ? 0 : 1;
}
