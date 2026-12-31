/**
 * Prova del disegno con messaggi rovinati ma con i controlli in regola, come li manderebbe un'app con un difetto: mai un accesso fuori posto.
 *   disegno FILE GIRI SEME...
 * FILE è il collegamento registrato da DisplayScreen.kt (REGISTRA=file) in una città inventata. Si compila con -fsanitize.
 */
#include <algorithm>
#include <fstream>
#include <iostream>
#include <random>
#include <sstream>
#include <vector>

#include "minimap/screen.h"

using namespace minimap;

namespace {

constexpr int kSide = 720, kRows = 24;
constexpr uint8_t kStyleType = 1, kSceneType = 4, kPieceType = 5;

struct Message {
    int channel;
    Bytes data;
};

/** I messaggi interi della registrazione. */
std::vector<Message> load(const char* path) {
    std::vector<Message> out;
    std::ifstream in(path);
    std::string line;
    Assembler assembler;
    assembler.reset();
    while (std::getline(in, line)) {
        std::istringstream words(line);
        std::string what, hex;
        uint32_t when = 0;
        words >> what >> when;
        if (what == "C") assembler.reset();
        if (what != "P") continue;
        words >> hex;
        Bytes packet;
        for (size_t i = 0; i + 1 < hex.size(); i += 2) packet.push_back(static_cast<uint8_t>(std::stoi(hex.substr(i, 2), nullptr, 16)));
        const auto done = assembler.add(packet.data(), packet.size());
        if (done.what == Assembler::Outcome::Message) out.push_back({done.channel, assembler.message(done.channel)});
    }
    return out;
}

void put(Bytes& b, uint64_t v, int bytes) {
    for (int i = 0; i < bytes; i++) b.push_back(static_cast<uint8_t>(v >> (8 * i)));
}

class Trial {
public:
    Trial(std::vector<Message> messages, uint32_t seed) : messages_(std::move(messages)), random_(seed), pixels_(kSide * kRows) {
        screen_.session().connect(244, now_);
    }

    void turn() {
        for (size_t i = 0; i < messages_.size(); i++) {
            Bytes m = messages_[i].data;
            if (m[0] != kStyleType && pick(12) == 0) {
                if (m[0] == kPieceType) {
                    if (!spoilPiece(m)) continue;
                } else {
                    for (size_t k = 1 + pick(3); k > 0; k--) m[1 + pick(m.size() - 1)] = static_cast<uint8_t>(random_());
                }
                spoiled++;
            }
            send(messages_[i].channel, std::move(m));
            if (pick(4) == 0) frame();
        }
    }

    int spoiled = 0, maps = 0, still = 0, wrong = 0;

private:
    size_t pick(size_t n) { return random_() % n; }

    /** Rovina quello che c'è dentro il pezzo, gli dà il nome giusto e lo mette nelle scene al posto di quello vero: se no verrebbe scartato subito. */
    bool spoilPiece(Bytes& m) {
        Reader r(m.data() + 1, m.size() - 1);
        const uint64_t before = r.u64();
        const bool packed = r.u8() != 0;
        const size_t size = r.u16(), left = r.left();
        const uint8_t* p = r.take(left);
        Bytes content(p, p + left);
        if (packed && !inflate(p, left, size, content)) return false;
        for (size_t k = 1 + pick(4); k > 0; k--) content[pick(content.size())] = static_cast<uint8_t>(random_());
        Bytes name;
        put(name, fnv64(content.data(), content.size()), 8);
        m.assign(1, kPieceType);
        m.insert(m.end(), name.begin(), name.end());
        m.push_back(0);
        put(m, content.size(), 2);
        m.insert(m.end(), content.begin(), content.end());
        Bytes old;
        put(old, before, 8);
        for (Message& scene : messages_) {
            if (scene.data[0] != kSceneType) continue;
            for (auto at = scene.data.begin(); (at = std::search(at, scene.data.end(), old.begin(), old.end())) != scene.data.end(); at += 8) {
                std::copy(name.begin(), name.end(), at);
            }
        }
        return true;
    }

    /** Come i pacchetti dell'app: PROTOCOLLO.md, sezione 4. */
    void send(int channel, Bytes m) {
        put(m, crc16(m.data(), m.size()), 2);
        for (size_t at = 0; at < m.size();) {
            Bytes packet(1, static_cast<uint8_t>(channel << 6 | (at == 0 ? 32 : 0) | (counters_[channel]++ & 15)));
            if (at == 0 && channel >= 2) put(packet, flow_, 4);
            const size_t n = std::min<size_t>(m.size() - at, 230);
            packet.insert(packet.end(), m.begin() + static_cast<ptrdiff_t>(at), m.begin() + static_cast<ptrdiff_t>(at + n));
            at += n;
            if (at == m.size()) packet[0] |= 16;
            if (channel >= 2) flow_ += static_cast<uint32_t>(packet.size());
            screen_.session().packet(packet.data(), packet.size(), now_);
        }
    }

    void frame() {
        // Ogni tanto lo stesso istante due volte, come da fermi.
        if (random_() % 5 != 0) now_ += 33;
        // Chi gira lo schermo mentre succede di tutto.
        if (random_() % 40 == 0) screen_.turn(static_cast<uint8_t>(random_() % 4));
        screen_.session().tick(now_);
        screen_.plan(now_);
        uint64_t seen = 14695981039346656037u;
        for (int y = 0; y < kSide; y += kRows) {
            raster_.strip(y, kRows);
            screen_.draw(raster_, pixels_.data());
            for (int i = 0; i < kSide * kRows; i++) seen = (seen ^ (pixels_[static_cast<size_t>(i)] & 0xffffff)) * 1099511628211u;
        }
        if (!screen_.changed()) {
            still++;
            // Chi salta un fotogramma uguale deve poter contare che lo sia davvero.
            if (seen != seen_) wrong++;
        }
        screen_.shown();
        seen_ = seen;
        screen_.build();
        maps += screen_.view().map;
    }

    static SessionConfig config() {
        SessionConfig c;
        c.hello = {1, kCapabilities, kSide, kSide, 8192, 4 * 1024 * 1024, 32767, 301, "", ""};
        c.send = [](const Bytes&) { return true; };
        c.status = [] { return Status{}; };
        return c;
    }

    uint64_t seen_ = 0;
    std::vector<Message> messages_;
    std::mt19937 random_;
    std::vector<uint32_t> pixels_, first_ = std::vector<uint32_t>(Sheet::pixels(Screen::kSheet)), second_ = first_;
    uint32_t* sheets_[2] = {first_.data(), second_.data()};
    Screen screen_{config(), sheets_};
    Raster raster_{kSide, kRows};
    uint32_t now_ = 1, flow_ = 0;
    uint8_t counters_[4] = {};
};

}  // namespace

int main(int argc, char** argv) {
    if (argc < 4) return 2;
    const std::vector<Message> messages = load(argv[1]);
    for (int i = 3; i < argc; i++) {
        Trial trial(messages, static_cast<uint32_t>(std::stoul(argv[i])));
        for (int k = std::stoi(argv[2]); k > 0; k--) trial.turn();
        std::cout << "disegno, seme " << argv[i] << ": " << trial.spoiled << " messaggi rovinati, " << trial.maps << " fotogrammi con la mappa, " << trial.still << " uguali a quello prima" << (trial.wrong != 0 ? ", MA NON LO ERANO " + std::to_string(trial.wrong) : "") << std::endl;
        // Se la mappa non si vede la prova non prova niente.
        if (trial.spoiled < 20 || trial.maps < 50 || trial.still < 50 || trial.wrong != 0) return 1;
    }
}
