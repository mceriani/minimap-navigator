#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace minimap {

using Bytes = std::vector<uint8_t>;

/** Legge un messaggio senza mai uscirne: oltre la fine dà zeri e si segna che è rotto. */
class Reader {
public:
    Reader(const uint8_t* p, size_t n) : p_(p), end_(p + n) {}
    explicit Reader(const Bytes& b) : Reader(b.data(), b.size()) {}

    bool bad() const { return bad_; }
    void fail() { bad_ = true; }
    size_t left() const { return static_cast<size_t>(end_ - p_); }

    uint8_t u8() { return static_cast<uint8_t>(number(1)); }
    uint16_t u16() { return static_cast<uint16_t>(number(2)); }
    int16_t i16() { return static_cast<int16_t>(number(2)); }
    uint32_t u32() { return static_cast<uint32_t>(number(4)); }
    uint64_t u64() { return number(8); }
    /** Tre byte: rosso, verde, blu. */
    uint32_t rgb() {
        const uint32_t v = static_cast<uint32_t>(number(3));
        return (v & 0xff) << 16 | (v & 0xff00) | v >> 16;
    }
    uint32_t varint() {
        uint32_t v = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            const uint8_t b = u8();
            v |= static_cast<uint32_t>(b & 0x7f) << (shift & 31);
            if ((b & 0x80) == 0) return v;
        }
        fail();
        return 0;
    }
    int32_t svarint() {
        const uint32_t v = varint();
        return static_cast<int32_t>(v >> 1 ^ (0u - (v & 1)));
    }
    /** Quante voci ci sono, se ognuna occupa almeno [each] byte: un numero impossibile è un messaggio rotto, non memoria da chiedere. */
    uint32_t count(size_t each) {
        const uint32_t n = varint();
        return fits(n, each) ? n : 0;
    }
    bool fits(uint32_t n, size_t each) {
        if (n <= left() / each) return true;
        fail();
        return false;
    }
    std::string text() { return raw(u8()); }
    std::string raw(size_t n) {
        const uint8_t* from = take(n);
        return from == nullptr ? std::string() : std::string(reinterpret_cast<const char*>(from), n);
    }
    /** I prossimi [n] byte come lettore a parte: qualsiasi cosa ci sia dentro, si riprende subito dopo. */
    Reader part(size_t n) {
        const uint8_t* from = take(n);
        Reader r(from == nullptr ? end_ : from, from == nullptr ? 0 : n);
        r.bad_ = from == nullptr;
        return r;
    }
    const uint8_t* take(size_t n) {
        if (n > left()) {
            fail();
            p_ = end_;
            return nullptr;
        }
        const uint8_t* from = p_;
        p_ += n;
        return from;
    }

private:
    uint64_t number(size_t n) {
        const uint8_t* from = take(n);
        uint64_t v = 0;
        if (from != nullptr) for (size_t i = 0; i < n; i++) v |= static_cast<uint64_t>(from[i]) << (8 * i);
        return v;
    }

    const uint8_t* p_;
    const uint8_t* end_;
    bool bad_ = false;
};

class Writer {
public:
    Writer& u8(uint32_t v) { return number(v, 1); }
    Writer& u16(uint32_t v) { return number(v, 2); }
    Writer& u32(uint32_t v) { return number(v, 4); }
    Writer& text(const std::string& s) {
        const size_t n = s.size() < 255 ? s.size() : 255;
        u8(static_cast<uint32_t>(n));
        out.insert(out.end(), s.begin(), s.begin() + static_cast<std::ptrdiff_t>(n));
        return *this;
    }
    Bytes out;

private:
    Writer& number(uint32_t v, int n) {
        for (int i = 0; i < n; i++) out.push_back(static_cast<uint8_t>(v >> (8 * i)));
        return *this;
    }
};

/** CRC-16/CCITT-FALSE, a pezzi: si parte da 0xFFFF. */
uint16_t crc16(const uint8_t* p, size_t n, uint16_t crc = 0xFFFF);

/** FNV-1a a 64 bit: il nome dei pezzi di mappa e degli stili. */
uint64_t fnv64(const uint8_t* p, size_t n);

/** Apre dati compressi con deflate, senza intestazione. false se sono rotti o non danno esattamente [size] byte. */
bool inflate(const uint8_t* p, size_t n, size_t size, Bytes& out);

}  // namespace minimap
