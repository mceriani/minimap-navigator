/**
 * Lo schermo simulato: il firmware vero, senza la scheda. Legge comandi, uno per riga, e a ognuno risponde con i pacchetti che manderebbe al telefono
 * ("p BYTE"), eventuali righe di risposta, e un punto. I tempi sono in millisecondi.
 *   C ora lunghezza     il telefono si è collegato; lunghezza del pacchetto più lungo
 *   D ora               si è scollegato
 *   P ora BYTE          pacchetto dal telefono
 *   F ora               un fotogramma
 *   T ora giù x y       il dito
 *   I FILE              scrive l'ultimo fotogramma in un'immagine PPM
 *   S                   che cosa si vede e che cosa ha ricevuto
 *   A                   spento e riacceso
 *   B radio bluetooth tocco riparazione percento
 *                       quello che il display sa di sé: 0 aspetta, 1 bene, 2 male; tocco 0 o 1; riparazione come in [Checks::Repair]. "R" se si conferma la riscrittura,
 *                       "P" se si chiede la prova di velocità, "W" se si cambia chi porta l'immagine al pannello
 *   L 0 o 1             c'è già un telefono abbinato
 *   G da 0 a 3          il verso salvato all'accensione, in quarti di giro in senso orario; poi serve un fotogramma. Anche come risposta, quando cambia da solo
 *   V CAPACITÀ          dalla prossima accensione dice di saper fare questo, come un firmware di prima
 *   K CODICE            mostra il codice di abbinamento
 * Il foglio della mappa si prepara ogni 300 ms, come se ci volesse quel tempo.
 */
#include <chrono>
#include <fstream>
#include <iostream>
#include <sstream>

#include "minimap/pixels.h"
#include "minimap/screen.h"

using namespace minimap;

namespace {

Bytes unhex(const std::string& h) {
    Bytes b;
    for (size_t i = 0; i + 1 < h.size(); i += 2) b.push_back(static_cast<uint8_t>(std::stoi(h.substr(i, 2), nullptr, 16)));
    return b;
}

void hex(const Bytes& b) {
    static const char* const digits = "0123456789abcdef";
    std::string s = "p ";
    for (const uint8_t x : b) {
        s += digits[x >> 4];
        s += digits[x & 15];
    }
    std::cout << s << "\n";
}

/** Un aggiornamento finto: tiene i byte e controlla solo che ci siano tutti. */
class FakeUpdater : public Updater {
public:
    Error begin(const UpdateBegin& m, uint32_t& written) override {
        if (m.sha256 != sha_) bytes.clear();
        sha_ = m.sha256;
        size_ = m.size;
        written = static_cast<uint32_t>(bytes.size());
        return None;
    }
    Error write(uint32_t at, const uint8_t* p, size_t n) override {
        if (at != bytes.size()) return WriteFailed;
        bytes.insert(bytes.end(), p, p + n);
        return None;
    }
    Error finish() override { return bytes.size() == size_ ? None : BadHash; }
    void cancel() override { bytes.clear(); }
    Bytes bytes;

private:
    std::array<uint8_t, 32> sha_{};
    size_t size_ = 0;
};

struct Device {
    std::vector<uint32_t> memory[2] = {std::vector<uint32_t>(Sheet::pixels(Screen::kSheet)), std::vector<uint32_t>(Sheet::pixels(Screen::kSheet))};
    FakeUpdater updater;
    std::unique_ptr<Screen> screen;
    /** Quarti di giro in senso orario. */
    int turn = 0;
    uint32_t boot = 100, builtAt = 0, can = kCapabilities;

    void start() {
        SessionConfig c;
        c.hello = {boot++, can, 720, 720, 8192, 4 * 1024 * 1024, 32767, 301, "prova", "prova"};
        c.send = [](const Bytes& b) { hex(b); return true; };
        c.status = [this] { return Status{0, 30, 40, 20000, 0, 1, screen->turn()}; };
        c.updater = &updater;
        uint32_t* sheets[2] = {memory[0].data(), memory[1].data()};
        screen = std::make_unique<Screen>(std::move(c), sheets);
        // Come la memoria della scheda: resta anche spegnendo.
        screen->turn(turn);
        screen->onTurn = [this](uint8_t t) {
            turn = t;
            std::cout << "G " << turn << "\n";
        };
    }
};

const char* const kNotices[] = {"", "attesa", "codice", "versione", "perso", "in-arrivo", "nessuna-risposta", "aggiornamento", "guasto", "prova", "riscrivi-radio", "foglio"};

}  // namespace

int main() {
    std::ios::sync_with_stdio(false);
    Device d;
    d.start();
    Raster raster(Screen::kSide, 48);
    std::vector<uint32_t> pixels(Screen::kSide * Screen::kSide);
    std::string line;
    while (std::getline(std::cin, line)) {
        std::istringstream in(line);
        std::string what, text;
        uint32_t now = 0;
        in >> what;
        Session& s = d.screen->session();
        if (what == "C") {
            size_t most = 20;
            in >> now >> most;
            s.connect(most, now);
        } else if (what == "D") {
            s.disconnect();
        } else if (what == "P") {
            in >> now >> text;
            const Bytes b = unhex(text);
            s.packet(b.data(), b.size(), now);
        } else if (what == "F") {
            in >> now;
            s.tick(now);
            d.screen->plan(now);
            if (now - d.builtAt >= 300) {
                d.builtAt = now;
                d.screen->build();
            }
        } else if (what == "T") {
            int down = 0;
            float x = 0, y = 0;
            in >> now >> down >> x >> y;
            d.screen->finger(down != 0, x, y, now);
        } else if (what == "I") {
            in >> text;
            for (int y = 0; y < Screen::kSide; y += 48) {
                raster.strip(y, std::min(48, Screen::kSide - y));
                d.screen->draw(raster, &pixels[static_cast<size_t>(y) * Screen::kSide]);
            }
            std::ofstream out(text, std::ios::binary);
            out << "P6 720 720 255\n";
            // Come arriva al pannello della scheda: blu, verde, rosso, e girata se serve.
            const bool turned = d.screen->upsideDown();
            std::vector<uint32_t> panel(720 * 720 * 3 / 4);
            for (int y = 0; y < 720; y++) packRow(&pixels[static_cast<size_t>(y) * 720], &panel[static_cast<size_t>(turned ? 719 - y : y) * 540], 720, turned);
            const uint8_t* const bytes = reinterpret_cast<const uint8_t*>(panel.data());
            std::string row(720 * 3, '\0');
            for (int y = 0; y < 720; y++) {
                for (int x = 0; x < 720; x++) {
                    const float dx = static_cast<float>(x) - 359.5f, dy = static_cast<float>(y) - 359.5f;
                    const uint8_t* const p = bytes + (static_cast<size_t>(y) * 720 + x) * 3;
                    const bool lit = dx * dx + dy * dy < 360 * 360;
                    for (int c = 0; c < 3; c++) row[3 * x + c] = static_cast<char>(lit ? p[2 - c] : 0);
                }
                out << row;
            }
        } else if (what == "K") {
            in >> text;
            d.screen->pairing(text);
        } else if (what == "G") {
            in >> d.turn;
            d.screen->turn(d.turn);
        } else if (what == "B") {
            int radio = 0, bluetooth = 0, touch = 1, repair = 0;
            Checks c;
            in >> radio >> bluetooth >> touch >> repair >> c.repairPercent;
            c.version = "0.1.0";
            c.chip = 301;
            c.touch = touch != 0;
            c.radio = static_cast<Checks::State>(radio);
            c.radioVersion = radio == 1 ? "2.13.1" : "";
            c.bluetooth = static_cast<Checks::State>(bluetooth);
            c.repair = static_cast<Checks::Repair>(repair);
            c.writes = "PPA accesa";
            d.screen->checks(c);
            d.screen->onRepairRadio = [] { std::cout << "R\n"; };
            // Come sulla scheda: la prova dello schermo ha due tasti.
            d.screen->onSpeed = [] { std::cout << "P\n"; };
            d.screen->onSwitchWriter = [] { std::cout << "W\n"; };
        } else if (what == "L") {
            in >> d.screen->paired;
        } else if (what == "V") {
            in >> d.can;
        } else if (what == "A") {
            d.start();
        } else if (what == "S") {
            const Screen::View& v = d.screen->view();
            std::cout << "s avviso=" << kNotices[v.notice] << " mappa=" << v.map << " spenta=" << v.dim << " guida=" << v.guidance << " linea=" << v.route << " grigia=" << v.greyCar
                      << " scena=" << v.scene << " x=" << v.at.x << " y=" << v.at.y << " zoom=" << v.zoom << " fatti=" << v.doneDm << " luce=" << d.screen->brightness() << " scoperto=" << v.bare << " gruppi=";
            for (const uint8_t g : v.groups) std::cout << int(g) << ",";
            std::cout << " ricevuti=";
            for (const auto& [n, g] : s.groups()) std::cout << int(n) << ":" << g.crc << ",";
            std::cout << " mostrata=" << s.shownScene() << " stile=" << (s.style() ? s.style()->hash : 0) << " tocco=" << int(s.touchState()) << " firmware=" << d.updater.bytes.size() << ":" << fnv64(d.updater.bytes.data(), d.updater.bytes.size());
            // I simboli nominati da un gruppo che non ci sono, o che ha mandato un'app di prima.
            int missing = 0;
            for (const auto& [n, g] : s.groups()) {
                for (const Element& e : g.group->elements) missing += e.kind == Element::Symbol && s.groupSymbol(e.symbol) == nullptr;
            }
            std::cout << " simboli-mancanti=" << missing << "\n";
        }
        std::cout << "." << std::endl;
    }
}
