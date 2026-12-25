#include "minimap/packets.h"

namespace minimap {

namespace {
/** Il messaggio più lungo di ogni canale, tipo e CRC compresi. */
constexpr size_t kLongest[kChannels] = {256, 8 * 1024, 32 * 1024, 4 * 1024 + 16};
}  // namespace

void Assembler::reset() {
    for (In& i : in_) {
        i.data.clear();
        i.last = -1;
        i.open = false;
    }
    position_ = 0;
}

Assembler::Outcome Assembler::add(const uint8_t* p, size_t n) {
    Outcome o;
    if (n == 0) return o;
    const uint8_t head = p[0];
    o.channel = head >> 6;
    const bool first = (head & 0x20) != 0, last = (head & 0x10) != 0;
    const int counter = head & 15;
    In& in = in_[o.channel];

    // Un messaggio che ricomincia senza che quello prima sia finito è un pacchetto perso anche se il contatore torna.
    if ((in.last >= 0 && counter != ((in.last + 1) & 15)) || (first && in.open)) {
        in.open = false;
        o.gap = true;
        o.what = Outcome::Lost;
    }
    in.last = counter;

    size_t at = 1;
    if (o.channel >= 2) {
        if (first) {
            if (n < 5) {
                in.open = false;
                o.what = Outcome::Lost;
                o.reason = LostReason::Content;
                return o;
            }
            position_ = static_cast<uint32_t>(p[1]) | static_cast<uint32_t>(p[2]) << 8 | static_cast<uint32_t>(p[3]) << 16 | static_cast<uint32_t>(p[4]) << 24;
            at = 5;
        }
        position_ += static_cast<uint32_t>(n);
    }

    if (first) {
        in.open = true;
        in.data.clear();
    }
    // Il seguito di un messaggio già buttato: si aspetta il prossimo inizio.
    if (!in.open) return o;
    if (in.data.size() + n - at > kLongest[o.channel]) {
        in.open = false;
        o.what = Outcome::Lost;
        o.reason = LostReason::TooLong;
        return o;
    }
    in.data.insert(in.data.end(), p + at, p + n);
    if (!last) return o;

    in.open = false;
    const size_t size = in.data.size();
    o.what = Outcome::Lost;
    o.reason = LostReason::Crc;
    if (size < 3) return o;
    in.crc = static_cast<uint16_t>(in.data[size - 2] | in.data[size - 1] << 8);
    if (crc16(in.data.data(), size - 2) != in.crc) return o;
    in.data.resize(size - 2);
    o.what = Outcome::Message;
    return o;
}

}  // namespace minimap
