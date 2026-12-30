#pragma once

#include <algorithm>
#include <cstdint>

#include "minimap/bytes.h"
#include "minimap/messages.h"

namespace minimap {

constexpr int kChannels = 4;

/** Rimette insieme i messaggi dai pacchetti Bluetooth, e conta quello che passa sui canali della mappa e del firmware. */
class Assembler {
public:
    /** Da chiamare a ogni collegamento. */
    void reset();

    struct Outcome {
        enum What : uint8_t { Nothing, Message, Lost } what = Nothing;
        /** Un messaggio può arrivare intero e insieme rivelare che prima se n'è perso un altro. */
        bool gap = false;
        LostReason reason = LostReason::Gap;
        uint8_t channel = 0;
    };
    Outcome add(const uint8_t* p, size_t n);

    /** L'ultimo messaggio completo del canale: tipo e contenuto, senza CRC. Vale fino al prossimo pacchetto. */
    const Bytes& message(uint8_t channel) const { return in_[channel].data; }
    uint16_t crc(uint8_t channel) const { return in_[channel].crc; }

    /** A che punto del flusso si è, byte persi compresi. */
    uint32_t position() const { return position_; }

private:
    struct In {
        Bytes data;
        int last = -1;
        bool open = false;
        uint16_t crc = 0;
    };
    In in_[kChannels];
    uint32_t position_ = 0;
};

/** Divide un messaggio (tipo e contenuto) in pacchetti lunghi al massimo [most] byte, che vanno dal display al telefono sul canale 0. */
class Splitter {
public:
    void reset() { counter_ = 0; }
    /** false se [send] ha rifiutato un pacchetto: la coda del Bluetooth è piena e il messaggio è perso. */
    template <typename Send>
    bool send(const Bytes& message, size_t most, Send send) {
        Bytes all = message;
        const uint16_t crc = crc16(message.data(), message.size());
        all.push_back(static_cast<uint8_t>(crc));
        all.push_back(static_cast<uint8_t>(crc >> 8));
        Bytes packet;
        for (size_t at = 0; at < all.size();) {
            const size_t n = std::min(most - 1, all.size() - at);
            const bool first = at == 0, last = at + n == all.size();
            packet.assign(1, static_cast<uint8_t>((first ? 0x20 : 0) | (last ? 0x10 : 0) | (counter_++ & 15)));
            packet.insert(packet.end(), all.begin() + static_cast<std::ptrdiff_t>(at), all.begin() + static_cast<std::ptrdiff_t>(at + n));
            if (!send(packet)) return false;
            at += n;
        }
        return true;
    }

private:
    uint8_t counter_ = 0;
};

}  // namespace minimap
