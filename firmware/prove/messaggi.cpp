/**
 * Prove dei messaggi al computer.
 *   messaggi esempi FILE   gli esempi scritti dalla prova dell'app (DisplayMessagesTest): il firmware ci legge le stesse cose, e scrive gli stessi byte
 *   messaggi rotti FILE N  gli stessi, rovinati a caso N volte, e dati a caso: mai un accesso fuori posto (si compila con -fsanitize)
 */
#include <fstream>
#include <iostream>
#include <random>
#include <vector>

#include "minimap/session.h"
#include "racconta.h"

using namespace minimap;

struct Example {
    std::string name, text;
    Bytes bytes;
};

static std::vector<Example> load(const char* path) {
    std::vector<Example> out;
    std::ifstream in(path);
    std::string line;
    while (std::getline(in, line)) {
        if (line.empty() || line[0] == '#') continue;
        const size_t a = line.find('\t'), b = line.find('\t', a + 1);
        Example e{line.substr(0, a), line.substr(b + 1), {}};
        for (size_t i = a + 1; i + 1 < b; i += 2) e.bytes.push_back(static_cast<uint8_t>(std::stoi(line.substr(i, 2), nullptr, 16)));
        out.push_back(e);
    }
    return out;
}

/** Quello che scrive il display, con gli stessi valori della prova dell'app. */
static Bytes fromDisplay(const std::string& name) {
    if (name == "display-saluto") return write(DeviceHello{0xDEADBEEF, 0b1111, 720, 720, 8192, 4194304, 32768, 301, "1.2.3", "3.1.0"});
    if (name == "display-mancanti") return writeMissing(513, {true, false, false, true, false, false, false, false, true, false});
    if (name == "display-ricevuti") return writeReceived(4000000000u);
    if (name == "display-tocco") return writeTouch(7, 1, 0x01020304);
    if (name == "display-mostrata") return writeShown(513);
    if (name == "display-perso") return writeLost(2, LostReason::Crc);
    if (name == "display-stato") return write(Status{513, 28, -5, 12345, 3, 86400, true});
    if (name == "display-firmware") return writeUpdate(1, 3, 65536, 6);
    return {};
}

static int examples(const char* path) {
    int bad = 0, good = 0;
    for (const Example& e : load(path)) {
        bool ok;
        if (e.name.rfind("display-", 0) == 0) {
            ok = fromDisplay(e.name) == e.bytes;
        } else {
            const std::string t = racconta::tell(e.bytes);
            ok = t == e.text;
            if (!ok) std::cout << "DIVERSO " << e.name << "\n  app:     " << e.text << "\n  display: " << t << "\n";
        }
        (ok ? good : bad)++;
        if (!ok) std::cout << "NO " << e.name << "\n";
    }
    std::cout << good << " esempi uguali, " << bad << " diversi\n";
    return bad == 0 && good > 0 ? 0 : 1;
}

static int broken(const char* path, int times) {
    const std::vector<Example> all = load(path);
    std::mt19937 random(12345);
    const auto pick = [&](size_t n) { return static_cast<size_t>(random() % n); };
    // Una sessione vera, che riceve pacchetti: così si prova anche tutto quello che succede dopo la lettura.
    size_t answers = 0;
    SessionConfig c;
    c.hello = {1, 0, 720, 720, 8192, 200000, 32768, 301, "", ""};
    c.send = [&](const Bytes&) { answers++; return true; };
    c.status = [] { return Status{}; };
    Session session(c);
    uint32_t now = 1, flow = 0;
    session.connect(244, now);
    uint8_t counters[4] = {};
    size_t messages = 0, readable = 0;
    const auto send = [&](Bytes m, uint8_t channel, bool honest) {
        uint16_t crc = crc16(m.data(), m.size());
        if (!honest) crc = static_cast<uint16_t>(random());
        m.push_back(static_cast<uint8_t>(crc));
        m.push_back(static_cast<uint8_t>(crc >> 8));
        for (size_t at = 0; at < m.size();) {
            Bytes p(1, static_cast<uint8_t>(channel << 6 | (at == 0 ? 0x20 : 0) | (counters[channel]++ & 15)));
            if (at == 0 && channel >= 2) for (int i = 0; i < 4; i++) p.push_back(static_cast<uint8_t>(flow >> (8 * i)));
            const size_t n = std::min<size_t>(m.size() - at, 1 + pick(240));
            p.insert(p.end(), m.begin() + static_cast<std::ptrdiff_t>(at), m.begin() + static_cast<std::ptrdiff_t>(at + n));
            at += n;
            if (at == m.size()) p[0] |= 0x10;
            // Ogni tanto l'intestazione è sbagliata, o il pacchetto non arriva o arriva corto.
            const size_t luck = pick(400);
            if (luck == 0) p[0] = static_cast<uint8_t>(random());
            if (luck == 1) continue;
            if (luck == 2) p.resize(pick(p.size()));
            if (channel >= 2) flow += static_cast<uint32_t>(p.size());
            session.packet(p.data(), p.size(), now);
        }
    };
    for (int k = 0; k < times; k++) {
        const Example& e = all[pick(all.size())];
        Bytes m = e.bytes;
        const size_t how = pick(10);
        if (how < 6) for (size_t n = 1 + pick(4); n > 0; n--) m[pick(m.size())] = static_cast<uint8_t>(random());
        else if (how == 6) m.resize(1 + pick(m.size()));
        else if (how == 7) for (size_t n = pick(40); n > 0; n--) m.push_back(static_cast<uint8_t>(random()));
        else if (how == 8) { m.resize(1 + pick(300)); for (size_t i = 1; i < m.size(); i++) m[i] = static_cast<uint8_t>(random()); }
        // Un pezzo rovinato ha il nome sbagliato e si ferma subito: qui si rimette a posto, per provare anche chi legge le forme.
        if (m[0] == static_cast<uint8_t>(Type::Piece) && m.size() > 12 && m[9] == 0 && pick(4) != 0) {
            const size_t n = m.size() - 12;
            m[10] = static_cast<uint8_t>(n);
            m[11] = static_cast<uint8_t>(n >> 8);
            const uint64_t h = fnv64(m.data() + 12, n);
            for (int i = 0; i < 8; i++) m[1 + i] = static_cast<uint8_t>(h >> (8 * i));
        }
        messages++;
        if (racconta::tell(m) != "rotto") readable++;
        static const uint8_t channels[] = {0, 1, 1, 1, 2};
        const uint8_t channel = m[0] >= 0x20 && m[0] < 0x30 ? 3 : m[0] >= 0x10 ? (m[0] == 0x11 ? 1 : 0) : m[0] >= 1 && m[0] <= 5 ? channels[m[0] - 1] : static_cast<uint8_t>(pick(4));
        send(m, channel, pick(20) != 0);
        now += static_cast<uint32_t>(pick(30));
        session.tick(now);
        session.takeScene(now);
        if (pick(2000) == 0) {
            session.connect(20 + pick(500), now);
            flow = 0;
            for (uint8_t& x : counters) x = 0;
        }
        if (!session.greeted() || pick(500) == 0) for (const Example& h : all) if (h.name == "saluto") send(h.bytes, 0, true);
    }
    // Dopo tutto questo deve ancora funzionare.
    session.connect(244, now);
    flow = 0;
    for (uint8_t& x : counters) x = 0;
    session.packet(nullptr, 0, now);
    for (int i = 0; i < 3 && !session.greeted(); i++) for (const Example& h : all) if (h.name == "saluto") send(h.bytes, 0, true);
    std::cout << messages << " messaggi, " << readable << " ancora leggibili, " << answers << " risposte, " << (session.greeted() ? "alla fine risponde" : "ALLA FINE NON RISPONDE") << "\n";
    return session.greeted() ? 0 : 1;
}

int main(int argc, char** argv) {
    const std::string what = argc > 2 ? argv[1] : "";
    if (what == "esempi") return examples(argv[2]);
    if (what == "rotti" && argc > 3) return broken(argv[2], std::atoi(argv[3]));
    std::cerr << "messaggi esempi FILE | messaggi rotti FILE N\n";
    return 2;
}
