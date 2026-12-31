/**
 * La prova di velocità del display.
 *   velocita VIAGGIO main/viaggio.bin          prepara i pacchetti che il firmware si porta dietro, dal viaggio in una città inventata registrato con REGISTRA
 *   velocita VIAGGIO main/viaggio.bin prova [IMMAGINE]
 *                                              controlla che siano quelli, e che la prova faccia vedere davvero la mappa, girata in tutte e quattro le posizioni. Qui i
 *                                              tempi non vogliono dire niente: quelli veri si leggono solo sulla scheda.
 */
#include <fstream>
#include <iostream>
#include <iterator>
#include <sstream>

#include "minimap/speed.h"

using namespace minimap;

namespace {
int bad = 0;
void check(bool ok, const std::string& what) {
    std::cout << (ok ? "sì  " : "NO  ") << what << "\n";
    if (!ok) bad++;
}

Bytes pack(const char* file) {
    std::ifstream in(file);
    Bytes out;
    for (std::string line; std::getline(in, line);) {
        std::istringstream words(line);
        std::string what, hex;
        uint32_t now = 0;
        words >> what >> now;
        if (what != "C" && what != "P") continue;
        if (now > Speed::kFromMs + Speed::kRunMs) break;
        if (what == "P") words >> hex;
        for (int k = 0; k < 4; k++) out.push_back(static_cast<uint8_t>(now >> (8 * k)));
        out.push_back(static_cast<uint8_t>(hex.size() / 2));
        for (size_t i = 0; i + 1 < hex.size(); i += 2) out.push_back(static_cast<uint8_t>(std::stoi(hex.substr(i, 2), nullptr, 16)));
    }
    return out;
}

void save(const std::vector<uint32_t>& p, const std::string& file) {
    std::ofstream out(file, std::ios::binary);
    out << "P6 720 720 255\n";
    for (const uint32_t v : p) out.put(static_cast<char>(v >> 16)).put(static_cast<char>(v >> 8)).put(static_cast<char>(v));
}
}  // namespace

int main(int n, char** a) {
    if (n < 3) return 2;
    const Bytes trip = pack(a[1]);
    if (n < 4) {
        std::ofstream(a[2], std::ios::binary).write(reinterpret_cast<const char*>(trip.data()), static_cast<std::streamsize>(trip.size()));
        return 0;
    }
    std::ifstream in(a[2], std::ios::binary);
    check(Bytes(std::istreambuf_iterator<char>(in), {}) == trip, "main/viaggio.bin è il viaggio registrato");

    std::vector<uint32_t> first(Sheet::pixels(Screen::kSheet)), second = first, now(720 * 720), before;
    uint32_t* sheets[2] = {first.data(), second.data()};
    Speed speed(trip.data(), trip.size(), sheets, {{0, true}, {1, true}, {2, true}, {3, true}, {0, false}});
    Raster raster(720, 16);
    size_t row = 0;
    int maps = 0, frames = 0, still = 0, wrong = 0;
    float least = 9, most = -9;
    bool all = true;
    uint32_t waited = 0, longest = 0;
    for (uint32_t t = 5000; !speed.done() && t < 200'000; t += 40) {
        const bool draw = speed.tick(t);
        speed.build();
        waited = draw ? 0 : waited + 40;
        longest = std::max(longest, waited);
        if (!draw) continue;
        const Screen::View& v = speed.screen().view();
        frames++;
        maps += v.map && v.bare <= 0 && v.route && v.groups.size() >= 4;
        least = std::min(least, v.heading);
        most = std::max(most, v.heading);
        for (int y = 0; y < 720; y += 16) {
            raster.strip(y, 16);
            speed.screen().draw(raster, &now[static_cast<size_t>(y) * 720]);
        }
        for (uint32_t& p : now) p &= 0xffffff;
        if (!speed.screen().changed()) {
            still++;
            wrong += now != before;
        }
        speed.screen().shown();
        before = now;
        speed.painted(1000, t, !speed.run().dma);
        speed.state(199, 29);
        if (n > 4 && frames % 199 == 50) save(now, std::string(a[4]) + "-" + std::to_string(row++) + ".ppm");
        all = all && speed.run().turn == speed.screen().turn();
    }
    check(speed.done() && all, "le quattro posizioni, e la prima di nuovo nell'altro modo");
    check(frames == maps && frames > 900, std::to_string(maps) + " fotogrammi su " + std::to_string(frames) + " con la mappa intera, il percorso e i riquadri");
    check(longest < Speed::kLeastWaitMs + 200, "tra una e l'altra passano " + std::to_string(longest) + " ms");
    check(least < 0.1f && most > 1.5f, "dentro c'è la svolta");
    check(wrong == 0, std::to_string(still) + " fotogrammi dichiarati uguali a quello prima, e lo sono");
    bool counted = speed.rows().size() == 5;
    for (const Speed::Row& r : speed.rows()) counted = counted && r.frames >= 199 && r.mean() == 1000 && r.gap <= 80 && r.perSecond() > 24 && r.perSecond() < 26;
    check(counted, "i conti tornano");
    bool drawn = true;
    for (const Speed::Row& r : speed.rows()) drawn = drawn && r.maps >= 1;
    check(drawn, "in ogni posizione intanto si è preparata almeno una mappa nuova");
    for (const std::string& l : speed.lines()) std::cout << "      " << l << "\n";
    for (const std::string& l : speed.report()) std::cout << "      " << l << "\n";
    std::cout << (bad == 0 ? "tutto bene\n" : "PROVE ANDATE MALE\n");
    return bad == 0 ? 0 : 1;
}
