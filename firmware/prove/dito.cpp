/** I tasti da tenere premuti. Uno riscrive la radio, e se va storto non si torna indietro: deve partire solo se chi guarda ha scelto proprio lui. */
#include <iostream>
#include <vector>

#include "minimap/screen.h"

using namespace minimap;

namespace {
int bad = 0;
void check(bool ok, const char* what) {
    std::cout << (ok ? "sì  " : "NO  ") << what << "\n";
    if (!ok) bad++;
}

/** Lo schermo appena installato, senza telefono, con lo stesso ordine di main.cpp: prima quello che si sa, poi il dito, poi il fotogramma. */
struct Display {
    std::vector<uint32_t> a = std::vector<uint32_t>(Screen::kSheet * Screen::kSheet), b = a;
    uint32_t* sheets[2] = {a.data(), b.data()};
    Screen screen{SessionConfig{}, sheets};
    Checks checks;
    uint32_t now = 1000;
    int repaired = 0, turned = 0;
    bool down = false;
    float x = 360, y = 0;

    Display() {
        checks.version = "0";
        checks.touch = true;
        checks.radio = Checks::Good;
        screen.onRepairRadio = [this] { repaired++; };
        screen.onTurn = [this](bool) { turned++; };
        run(2000);
    }
    void run(uint32_t ms) {
        for (const uint32_t end = now + ms; now < end; now += 33) {
            screen.checks(checks);
            screen.finger(down, x, y, now);
            screen.plan(now);
        }
    }
    void press(float py) {
        down = true;
        y = py;
    }
    void offer() {
        checks.bluetooth = Checks::Bad;
        checks.repair = Checks::Offered;
    }
};
/** Dove i due tasti si vedono, e un punto che sta in tutti e due: "gira l'immagine" va da 592 a 650, "riscrivi" da 520 a 596. */
constexpr float kTurn = 620, kRepair = 558, kBoth = 594;
}  // namespace

int main() {
    {
        Display d;
        d.press(kTurn);
        d.run(3300);
        check(d.turned == 1 && d.repaired == 0, "gira l'immagine: tre secondi");
    }
    for (const float at : {kBoth, kTurn}) {
        Display d;
        d.press(at);
        d.run(1500);
        d.offer();
        d.run(10'000);
        check(d.repaired == 0 && d.turned == 0, "si tiene premuto \"gira l'immagine\" e compare \"riscrivi\": non parte niente");
        d.down = false;
        d.run(300);
        d.press(kRepair);
        d.run(2800);
        check(d.repaired == 0, "  alzando il dito e toccando quello giusto, prima di tre secondi ancora niente");
        d.run(500);
        check(d.repaired == 1, "  dopo tre secondi sì");
        d.run(10'000);
        check(d.repaired == 1, "  una volta sola");
    }
    {
        Display d;
        d.press(kRepair);
        d.run(1000);
        d.offer();
        d.run(10'000);
        check(d.repaired == 0, "il dito era già fermo lì da prima: niente");
        d.down = false;
        d.run(66);
        d.down = true;
        d.run(10'000);
        check(d.repaired == 0, "  nemmeno se il tocco lo perde per un attimo");
    }
    {
        Display d;
        d.offer();
        d.run(100);
        d.press(kRepair);
        d.run(10'000);
        check(d.repaired == 0, "un dito arrivato nello stesso momento del tasto non vale");
    }
    {
        Display d;
        d.offer();
        d.run(2000);
        d.press(kRepair);
        d.run(2000);
        d.y = 300;
        d.run(300);
        d.y = kRepair;
        d.run(10'000);
        check(d.repaired == 0, "il dito che scivola fuori e torna ricomincia da capo, alzandosi");
        d.down = false;
        d.run(300);
        d.press(kRepair);
        d.run(3300);
        check(d.repaired == 1, "  e poi va");
    }
    std::cout << (bad == 0 ? "tutto bene\n" : "PROVE ANDATE MALE\n");
    return bad == 0 ? 0 : 1;
}
