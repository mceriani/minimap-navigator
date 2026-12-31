/**
 * Lo schermo si può montare in quattro posizioni. In ognuna si deve vedere la stessa immagine, solo girata: la mappa di un viaggio vero, il codice, la frase del modo minimo.
 *   giro VIAGGIO [IMMAGINE]   scrive anche le quattro immagini, IMMAGINE-0.ppm ... IMMAGINE-3.ppm, come le vede chi guarda
 */
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <sstream>
#include <vector>

#include "minimap/pixels.h"
#include "minimap/screen.h"

using namespace minimap;

namespace {
constexpr int kSide = Screen::kSide;
int bad = 0;
void check(bool ok, const std::string& what) {
    std::cout << (ok ? "sì  " : "NO  ") << what << "\n";
    if (!ok) bad++;
}

using Picture = std::vector<uint8_t>;

/** Il pannello com'è dentro la scheda, disegnato come fa main.cpp. */
Picture panel(const Screen& s) {
    constexpr int kRows = 16;
    static Raster raster(kSide, kRows);
    std::vector<uint32_t> pixels(kSide * kRows), out(kSide * kSide * 3 / 4);
    for (int y = 0; y < kSide; y += kRows) {
        raster.strip(y, kRows);
        s.draw(raster, pixels.data());
        for (int k = 0; k < kRows; k++) packRow(&pixels[static_cast<size_t>(k) * kSide], &out[static_cast<size_t>(s.upsideDown() ? kSide - 1 - y - k : y + k) * kSide * 3 / 4], kSide, s.upsideDown());
    }
    const auto* const p = reinterpret_cast<const uint8_t*>(out.data());
    return Picture(p, p + kSide * kSide * 3);
}

/** Come la vede chi guarda, con le prese dalla parte che dice [turn]. */
Picture seen(const Picture& panel, int turn) {
    Picture out(panel.size());
    for (int y = 0; y < kSide; y++) for (int x = 0; x < kSide; x++) for (int c = 0; c < 3; c++) out[(y * kSide + x) * 3 + c] = panel[panelAt(x, y, kSide, turn) * 3 + c];
    return out;
}

/** Quanti pixel cambiano a vista d'occhio, nel cerchio: gli arrotondamenti dei bordi sfumati non contano. */
int different(const Picture& a, const Picture& b) {
    int n = 0;
    for (int y = 0; y < kSide; y++) for (int x = 0; x < kSide; x++) {
        const float dx = static_cast<float>(x) - 359.5f, dy = static_cast<float>(y) - 359.5f;
        if (dx * dx + dy * dy > 358 * 358) continue;
        int most = 0;
        for (int c = 0; c < 3; c++) most = std::max(most, std::abs(a[(y * kSide + x) * 3 + c] - b[(y * kSide + x) * 3 + c]));
        n += most > 24;
    }
    return n;
}

void save(const Picture& p, const std::string& file) {
    std::ofstream out(file, std::ios::binary);
    out << "P6 " << kSide << " " << kSide << " 255\n";
    for (size_t i = 0; i < p.size(); i += 3) out.put(static_cast<char>(p[i + 2])).put(static_cast<char>(p[i + 1])).put(static_cast<char>(p[i]));
}

struct Display {
    std::vector<uint32_t> a = std::vector<uint32_t>(Sheet::pixels(Screen::kSheet)), b = a;
    uint32_t* sheets[2] = {a.data(), b.data()};
    Screen screen{[] {
                      SessionConfig c;
                      c.hello = {1, kCapabilities, kSide, kSide, 8192, 4 * 1024 * 1024, 32767, 301, "", ""};
                      c.send = [](const Bytes&) { return true; };
                      c.status = [] { return Status{}; };
                      return c;
                  }(),
                  sheets};

    /** La stessa cosa nelle quattro posizioni, nello stesso istante. Dà quanti pixel cambiano, il caso peggiore. */
    int compare(uint32_t now, const std::string& file = "") {
        int worst = 0;
        Picture straight;
        for (int turn = 0; turn < 4; turn++) {
            screen.turn(static_cast<uint8_t>(turn));
            // I nomi si rifanno due per fotogramma.
            for (int k = 0; k < 50; k++) screen.plan(now);
            const Picture p = seen(panel(screen), turn);
            if (turn == 0) straight = p;
            worst = std::max(worst, different(straight, p));
            if (!file.empty()) save(p, file + "-" + std::to_string(turn) + ".ppm");
        }
        screen.turn(0);
        screen.plan(now);
        return worst;
    }
};
}  // namespace

int main(int n, char** a) {
    if (n < 2) return 2;
    const std::string file = n > 2 ? a[2] : "";
    {
        std::vector<uint8_t> two(kSide * 320 / 4);
        for (size_t i = 0; i < two.size(); i++) two[i] = static_cast<uint8_t>(i * 7 + i / 180);
        Picture first;
        bool same = true;
        for (int turn = 0; turn < 4; turn++) {
            Picture p(kSide * kSide * 3, 1);
            showPlain(two.data(), 320, p.data(), kSide, turn);
            p = seen(p, turn);
            if (turn == 0) first = p;
            same = same && p == first;
        }
        check(same && first[0] == 0 && first[200 * kSide * 3 + 3] == (two[0] >> 2 & 3) * 85, "la frase del modo minimo, uguale nelle quattro posizioni");
        bool there = true;
        for (uint8_t q = 0; q < 4; q++) there = there && verse(verse(q)) == q;
        check(there && verse(0) == 0 && verse(2) == 1, "0 e 1 negli appunti sono ancora dritta e mezzo giro");
    }
    {
        Display d;
        d.screen.pairing("271828");
        const int worst = d.compare(1000);
        check(worst == 0, "il codice: al massimo " + std::to_string(worst) + " pixel diversi");
    }
    Display d;
    std::ifstream in(a[1]);
    int maps = 0, worst = 0;
    uint32_t drawn = 0, compared = 0;
    for (std::string line; std::getline(in, line);) {
        std::istringstream words(line);
        std::string what, hex;
        uint32_t now = 0;
        words >> what >> now;
        if (what == "C") {
            size_t most = 244;
            words >> most;
            d.screen.session().connect(most, now);
        }
        if (what != "P") continue;
        words >> hex;
        Bytes b;
        for (size_t i = 0; i + 1 < hex.size(); i += 2) b.push_back(static_cast<uint8_t>(std::stoi(hex.substr(i, 2), nullptr, 16)));
        d.screen.session().packet(b.data(), b.size(), now);
        if (now - drawn < 33) continue;
        drawn = now;
        d.screen.session().tick(now);
        d.screen.plan(now);
        d.screen.build();
        if (!d.screen.view().map || now - compared < 5000) continue;
        compared = now;
        worst = std::max(worst, d.compare(now, maps == 2 ? file : ""));
        maps++;
    }
    // Una riga bianca su un fondo scuro spostata di mezzo pixel ne cambierebbe migliaia.
    check(maps > 5 && worst < 60, "la mappa in " + std::to_string(maps) + " punti di un viaggio: al massimo " + std::to_string(worst) + " pixel diversi su 400.000");
    std::cout << (bad == 0 ? "tutto bene\n" : "PROVE ANDATE MALE\n");
    return bad == 0 ? 0 : 1;
}
