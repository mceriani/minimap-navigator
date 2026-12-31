/** Un guasto non deve far ripartire il display per sempre, in qualunque passo e in qualunque modo. I conti provati sono quelli veri, attempts.h e boots.h. */
#include <cstring>
#include <iostream>

#include "minimap/attempts.h"
#include "minimap/boots.h"

using minimap::Attempts;
using minimap::Boots;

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

/** La memoria che resta: i tre conti che ci sono davvero sulla scheda. */
struct Kept {
    Boots boots;
    Attempts panel, radio;
};
/** Un guasto che torna ogni volta, al passo [step]; [end]: come si vede da fuori. [ours]: si ferma un compito del disegno. */
struct Failure {
    Boots::Step step;
    Boots::End end;
    bool ours = false;
};
enum Mode { Forever, Whole, Minimal, Bare };

/** Lo stesso ordine di main.cpp. Dà come resta acceso e, in [starts], dopo quante partenze. */
Mode power(Kept& k, bool fresh, uint32_t program, const Failure* f, int& starts) {
    Boots::End end = Boots::Asked;
    bool ours = false;
    for (starts = 1; starts <= 50; starts++, fresh = false) {
        Boots& b = k.boots;
        b.wake(fresh, program, end, ours);
        k.radio.wake(fresh, program);
        k.panel.wake(fresh, program);
        const Boots::Step failed = static_cast<Boots::Step>(b.step);
        const auto stops = [&](Boots::Step s) {
            if (f == nullptr || f->step != s) return false;
            end = f->end;
            ours = f->ours;
            return true;
        };
        const auto careful = [&](Boots::Step s, Attempts& tries, uint32_t most, Boots::Care care) {
            const bool can = tries.begin(most);
            b.at(s, can ? care : Boots::Mine);
            if (can && stops(s)) return false;
            if (can) tries.passed();
            return true;
        };
        if (b.bare()) return Bare;
        if (!b.minimal() || failed != Boots::Notes) {
            b.at(Boots::Notes);
            if (stops(Boots::Notes)) continue;
        }
        if (b.minimal()) {
            if (failed != Boots::Panel && !careful(Boots::Panel, k.panel, 3, Boots::PanelTries)) continue;
            if (failed != Boots::Radio && !careful(Boots::Radio, k.radio, 4, Boots::RadioTries)) continue;
            b.at(Boots::Running);
            return Minimal;
        }
        if (!careful(Boots::Panel, k.panel, 3, Boots::PanelTries)) continue;
        bool stopped = false;
        for (const Boots::Step s : {Boots::Touch, Boots::Sheets, Boots::Display, Boots::Strips, Boots::Tasks}) {
            b.at(s);
            if ((stopped = stops(s))) break;
        }
        if (stopped || !careful(Boots::Radio, k.radio, 4, Boots::RadioTries)) continue;
        b.at(Boots::Running);
        if (stops(Boots::Running)) continue;
        return Whole;
    }
    return Forever;
}

void boots() {
    int n = 0;
    for (const int dirt : {0x00, 0xff, 0x5a}) {
        Kept k;
        memset(&k, dirt, sizeof(k));
        check(power(k, dirt == 0, 1, nullptr, n) == Whole && n == 1 && k.boots.bad == 0, "memoria con numeri qualunque: parte, e non conta niente");
    }
    bool minimal = true, slow = false;
    for (const Boots::Step s : {Boots::Notes, Boots::Touch, Boots::Sheets, Boots::Display, Boots::Strips, Boots::Tasks, Boots::Running}) {
        for (const Boots::End e : {Boots::Asked, Boots::Crashed, Boots::Stuck}) {
            Kept k;
            memset(&k, 0x5a, sizeof(k));
            const Failure f{s, e};
            minimal = power(k, true, 1, &f, n) == Minimal && k.boots.bad == 3 && minimal;
            slow = slow || n != 4;
            minimal = power(k, true, 1, nullptr, n) == Whole && n == 1 && minimal;
        }
    }
    check(minimal && !slow, "un guasto a ogni avvio, in qualunque passo e modo: tre prove, alla quarta il modo minimo; staccando la corrente si riprova");
    Kept k;
    const auto from = [&](Failure f) {
        memset(&k, 0x5a, sizeof(k));
        return power(k, true, 1, &f, n);
    };
    check(from({Boots::Panel, Boots::Stuck}) == Whole && n == 4 && k.boots.bad == 0, "il pannello che si blocca: tre prove, poi tutto il resto senza pannello");
    check(from({Boots::Radio, Boots::Asked}) == Whole && n == 5 && k.boots.bad == 0, "la radio che non va: quattro prove, poi tutto il resto senza radio");
    check(from({Boots::Radio, Boots::Crashed}) == Whole && n == 5, "  anche se è il suo programma a fermarsi");
    check(from({Boots::Radio, Boots::Crashed, true}) == Minimal && n == 4, "  ma se mentre parte si ferma il disegno, la colpa non è sua");
    from({Boots::Strips, Boots::Crashed});
    Failure f{Boots::Radio, Boots::Stuck};
    check(power(k, false, 1, &f, n) == Bare, "si ferma anche il modo minimo: restano solo i messaggi sul cavo");
    from({Boots::Strips, Boots::Crashed});
    check(power(k, false, 2, nullptr, n) == Whole && n == 1, "un programma nuovo riprova subito, senza staccare la corrente");
    k.boots.wake(false, 2, Boots::Crashed, false);
    k.boots.wake(false, 2, Boots::Crashed, false);
    k.boots.stable();
    k.boots.wake(false, 2, Boots::Crashed, false);
    check(k.boots.bad == 1, "dopo un minuto con tutto in funzione le partenze di prima non contano più");
    k.boots.plan();
    k.boots.wake(false, 2, Boots::Asked, false);
    check(k.boots.bad == 1, "un riavvio voluto non conta");
    k.boots.say("una frase più lunga del posto che c'è, così lunga che senza un limite finirebbe sopra a quello che viene dopo, e il conto non tornerebbe più");
    k.boots.wake(false, 2, Boots::Crashed, false);
    check(k.boots.bad == 2 && strlen(k.boots.what) == sizeof(k.boots.what) - 1, "un messaggio troppo lungo si taglia, e il conto resta giusto");
}
}  // namespace

int main() {
    boots();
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
