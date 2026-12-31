/** I tasti da tenere premuti. Uno riscrive la radio, e se va storto non si torna indietro: deve partire solo se chi guarda ha scelto proprio lui. */
#include <iostream>
#include <vector>

#include "minimap/pixels.h"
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
    std::vector<uint32_t> a = std::vector<uint32_t>(Sheet::pixels(Screen::kSheet)), b = a;
    uint32_t* sheets[2] = {a.data(), b.data()};
    Screen screen{SessionConfig{}, sheets};
    Checks checks;
    uint32_t now = 1000;
    int repaired = 0, turned = 0;
    bool down = false, wasDown = false;
    float x = 360, y = 0, wasX = 0, wasY = 0;
    int at = 0;

    Display() {
        checks.version = "0";
        checks.touch = true;
        checks.radio = Checks::Good;
        screen.onRepairRadio = [this] { repaired++; };
        screen.onTurn = [this](uint8_t) { turned++; };
        run(2000);
    }
    void run(uint32_t ms) {
        for (const uint32_t end = now + ms; now < end; now += 33) {
            screen.checks(checks);
            // Il punto è quello che vede chi guarda; il tocco lo dà il pannello, che non sa come è montato. Un dito fermo resta dov'è anche se l'immagine gira.
            if (down != wasDown || x != wasX || y != wasY) at = panelAt(static_cast<int>(x), static_cast<int>(y), Screen::kSide, screen.turn());
            wasDown = down;
            wasX = x;
            wasY = y;
            screen.finger(down, static_cast<float>(at % Screen::kSide), static_cast<float>(at / Screen::kSide), now);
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
    {
        Display d;
        bool good = true;
        for (const int next : {1, 2, 3, 0}) {
            d.x = 200;
            d.press(kTurn);
            d.run(2800);
            good = good && d.screen.turn() != next;
            d.run(500);
            good = good && d.screen.turn() == next;
            // Il dito resta lì: dopo il giro sotto c'è un altro punto dell'immagine, e da solo non deve girare ancora.
            d.run(5000);
            good = good && d.screen.turn() == next;
            d.down = false;
            d.run(300);
        }
        check(good && d.turned == 4, "  ogni volta un quarto di giro, e il tasto risponde dove si vede in tutte e quattro le posizioni");
    }
    {
        Display d;
        int tried = 0;
        d.screen.onSpeed = [&] { tried++; };
        d.run(1500);
        d.x = 460;
        d.press(kTurn);
        d.run(2800);
        const bool early = tried != 0;
        d.x = 260;
        d.run(3500);
        check(!early && tried == 0 && d.turned == 0, "due tasti: scivolando da uno all'altro non parte niente");
        d.down = false;
        d.run(300);
        d.press(kTurn);
        d.run(3300);
        check(tried == 0 && d.turned == 1, "  a sinistra gira l'immagine");
        d.down = false;
        d.run(300);
        d.x = 460;
        d.press(kTurn);
        d.run(3300);
        check(tried == 1 && d.turned == 1, "  a destra parte la prova di velocità");
        d.down = false;
        d.screen.sheet({"Titolo", "riga"});
        int closed = 0;
        d.screen.onSheetTouched = [&] { closed++; };
        d.run(2000);
        d.press(300);
        d.run(5000);
        check(d.screen.view().notice == Screen::View::Sheet && closed == 1 && tried == 1 && d.turned == 1, "  sui risultati un tocco, una volta sola");
    }
    for (const int turn : {0, 1, 2, 3}) {
        Display d;
        int changed = 0, tried = 0;
        d.screen.onSpeed = [&] { tried++; };
        d.screen.onSwitchWriter = [&] { changed++; };
        d.checks.writes = "PPA accesa";
        d.screen.turn(static_cast<uint8_t>(turn));
        d.run(1500);
        d.x = 360;
        d.press(552);
        d.run(5700);
        const bool early = changed != 0;
        d.run(500);
        check(!early && changed == 1 && tried == 0 && d.turned == 0, "la riga del programma: sei secondi, e solo quello");
        d.down = false;
        d.run(300);
        d.press(552);
        d.run(4000);
        d.y = 620;
        d.run(9000);
        check(changed == 1 && tried == 0 && d.turned == 0, "  scivolando fuori non cambia niente");
    }
    {
        Display d;
        int forgotten = 0;
        d.screen.onForgetPhone = [&] { forgotten++; };
        d.screen.paired = true;
        d.run(2000);
        check(d.screen.view().notice == Screen::View::Waiting, "con un telefono abbinato si aspetta lui");
        d.press(639);
        d.run(2800);
        const bool early = d.screen.view().notice != Screen::View::Waiting;
        d.run(500);
        check(!early && d.screen.view().notice == Screen::View::Check && forgotten == 0, "  tenendo premuto in basso torna la prova dello schermo");
        d.run(10'000);
        check(d.turned == 0 && forgotten == 0, "  e il dito rimasto lì non fa altro");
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
