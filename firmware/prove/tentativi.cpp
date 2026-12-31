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
/**
 * Un guasto al passo [step], che torna [times] volte. [blame]: che cosa riesce a scrivere il programma mentre si ferma. [needsRadio]: succede solo se la radio è accesa.
 * [after]: dopo quanti millisecondi in funzione.
 */
struct Failure {
    Boots::Step step;
    Boots::Blame blame = Boots::Nobody;
    bool needsRadio = false;
    uint32_t after = 0;
    int times = 1000;
};
enum Mode { Forever, Whole, Minimal, Bare };
struct Result {
    Mode mode = Forever;
    int starts = 0;
    bool radio = false, picture = false;
    /** Il peggio che si è visto lungo la strada. */
    bool wasMinimal = false, wasBlack = false;
};

/** Lo stesso ordine di main.cpp, fino a quando resta acceso. */
Result power(Kept& k, bool fresh, uint32_t program, Failure* f) {
    Result r;
    for (r.starts = 1; r.starts <= 50; r.starts++, fresh = false) {
        Boots& b = k.boots;
        b.wake(fresh, program, false);
        k.radio.wake(fresh, program);
        k.panel.wake(fresh, program);
        const Boots::Step failed = static_cast<Boots::Step>(b.step);
        r.radio = r.picture = false;
        const auto stops = [&](Boots::Step s, uint32_t after = 0) {
            if (f == nullptr || f->times == 0 || f->step != s || f->after > after || (f->needsRadio && !r.radio)) return false;
            f->times--;
            b.blame = f->blame;
            b.seal();
            return true;
        };
        const auto careful = [&](Boots::Step s, Attempts& tries, uint32_t most, Boots::Care care, bool& on) {
            const bool can = tries.begin(most);
            b.at(s, can ? care : Boots::Mine);
            if (can && stops(s)) return false;
            on = can;
            return true;
        };
        r.wasMinimal = r.wasMinimal || b.minimal();
        if (!b.bare() && (!b.minimal() || failed != Boots::Notes)) {
            b.at(Boots::Notes);
            if (stops(Boots::Notes)) continue;
        }
        if (b.dark == 0) {
            if (!careful(Boots::Panel, k.panel, 3, Boots::PanelTries, r.picture)) continue;
            if (r.picture) k.panel.passed();
        }
        r.wasBlack = r.wasBlack || !r.picture;
        if (b.bare()) {
            r.mode = Bare;
            return r;
        }
        if (!b.minimal()) {
            bool stopped = false;
            for (const Boots::Step s : {Boots::Touch, Boots::Sheets, Boots::Display, Boots::Strips, Boots::Tasks}) {
                b.at(s);
                if ((stopped = stops(s))) break;
            }
            if (stopped) continue;
        }
        if (!careful(Boots::Radio, k.radio, 4, Boots::RadioTries, r.radio)) continue;
        b.at(Boots::Running);
        if (stops(Boots::Running)) continue;
        // È passato un minuto buono.
        if (r.radio) k.radio.passed();
        if (!b.minimal()) b.stable();
        if (stops(Boots::Running, 1'000'000)) continue;
        r.mode = b.minimal() ? Minimal : Whole;
        return r;
    }
    return r;
}

void boots() {
    Result r;
    for (const int dirt : {0x00, 0xff, 0x5a}) {
        Kept k;
        memset(&k, dirt, sizeof(k));
        r = power(k, dirt == 0, 1, nullptr);
        check(r.mode == Whole && r.starts == 1 && k.boots.bad == 0, "memoria con numeri qualunque: parte, e non conta niente");
    }
    bool good = true;
    for (const Boots::Step s : {Boots::Notes, Boots::Touch, Boots::Sheets, Boots::Display, Boots::Strips, Boots::Tasks, Boots::Running}) {
        for (const Boots::Blame w : {Boots::Nobody, Boots::Ours}) {
            // In funzione, se non si sa chi è stato, prima si prova a fare a meno della radio.
            const int most = s == Boots::Running && w == Boots::Nobody ? 8 : 4;
            Kept k;
            memset(&k, 0x5a, sizeof(k));
            Failure f{s, w};
            r = power(k, true, 1, &f);
            // Un guasto che continua anche nel modo minimo lascia comunque l'avviso.
            good = good && r.wasMinimal && !r.wasBlack && r.picture && (s == Boots::Running ? r.mode == Bare && r.starts == most + 2 : r.mode == Minimal && r.starts == most);
            r = power(k, true, 1, nullptr);
            good = good && r.mode == Whole && r.starts == 1;
        }
    }
    check(good, "un guasto a ogni avvio, in qualunque passo: tre prove, poi il modo minimo, sempre con l'avviso sul pannello; staccando la corrente si riprova");
    Kept k;
    const auto from = [&](Failure f) {
        memset(&k, 0x5a, sizeof(k));
        return r = power(k, true, 1, &f);
    };
    check(from({Boots::Panel}).mode == Whole && r.starts == 4 && k.boots.bad == 0, "il pannello che si blocca: tre prove, poi tutto il resto senza pannello");
    for (const Boots::Blame w : {Boots::Nobody, Boots::TheRadio}) {
        check(from({Boots::Radio, w}).mode == Whole && r.starts == 5 && !r.radio && !r.wasMinimal && !r.wasBlack, "la radio che si ferma mentre parte: quattro prove, poi tutto il resto senza radio");
        check(from({Boots::Running, w, true}).mode == Whole && r.starts == 5 && !r.radio && !r.wasMinimal && !r.wasBlack && k.boots.bad == 0, "  e lo stesso se cade appena tutto è in funzione");
        check(from({Boots::Running, w, true, 0, 1}).mode == Whole && r.starts == 2 && r.radio && k.boots.bad == 0 && k.radio.count == 0, "  se cade una volta sola riparte con la radio, e non resta niente");
        check(from({Boots::Running, w, true, 120'000, 20}).mode == Whole && r.starts == 21 && r.radio && !r.wasMinimal && !r.wasBlack && k.radio.count == 0, "  se cade ogni due minuti, ogni volta riparte tutto, con la radio");
    }
    check(from({Boots::Radio, Boots::Ours, false, 0, 3}).mode == Minimal && r.starts == 4 && r.radio, "se mentre la radio parte si ferma il disegno, la colpa non è sua");
    from({Boots::Strips, Boots::Ours});
    Failure falls{Boots::Running, Boots::TheRadio, true};
    r = power(k, false, 1, &falls);
    check(r.mode == Minimal && r.picture && !r.radio && k.boots.bad == 3, "la radio che cade nel modo minimo: resta l'avviso, senza radio");
    from({Boots::Strips, Boots::Ours});
    Failure panel{Boots::Panel, Boots::Ours};
    r = power(k, false, 1, &panel);
    check(r.mode == Minimal && !r.picture && r.radio && r.starts == 2, "il pannello che ferma il modo minimo: non lo si tocca più, resta la radio");
    from({Boots::Strips, Boots::Ours});
    r = power(k, false, 2, nullptr);
    check(r.mode == Whole && r.starts == 1, "un programma nuovo riprova subito, senza staccare la corrente");
    k.boots.wake(false, 2, true);
    k.boots.wake(false, 2, true);
    k.boots.stable();
    k.boots.wake(false, 2, true);
    check(k.boots.bad == 1, "dopo un minuto con tutto in funzione le partenze di prima non contano più");
    k.boots.plan();
    check(!k.boots.wake(false, 2, false) && k.boots.bad == 1, "un riavvio voluto non conta");
    k.boots.say("una frase più lunga del posto che c'è, così lunga che senza un limite finirebbe sopra a quello che viene dopo, e il conto non tornerebbe più");
    check(k.boots.wake(false, 2, true) && k.boots.bad == 2 && strlen(k.boots.what) == sizeof(k.boots.what) - 1, "un messaggio troppo lungo si taglia, e il conto resta giusto");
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
