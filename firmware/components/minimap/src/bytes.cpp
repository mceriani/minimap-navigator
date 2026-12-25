#include "minimap/bytes.h"

namespace minimap {

uint16_t crc16(const uint8_t* p, size_t n, uint16_t crc) {
    static const uint16_t kTable[16] = {0x0000, 0x1021, 0x2042, 0x3063, 0x4084, 0x50a5, 0x60c6, 0x70e7,
                                        0x8108, 0x9129, 0xa14a, 0xb16b, 0xc18c, 0xd1ad, 0xe1ce, 0xf1ef};
    for (size_t i = 0; i < n; i++) {
        crc = static_cast<uint16_t>(crc << 4 ^ kTable[(crc >> 12 ^ p[i] >> 4) & 15]);
        crc = static_cast<uint16_t>(crc << 4 ^ kTable[(crc >> 12 ^ p[i]) & 15]);
    }
    return crc;
}

uint64_t fnv64(const uint8_t* p, size_t n) {
    uint64_t h = 0xcbf29ce484222325u;
    for (size_t i = 0; i < n; i++) h = (h ^ p[i]) * 0x100000001b3u;
    return h;
}

namespace {

/** I bit di un flusso deflate. Oltre la fine dà zeri e lo segna. */
class Bits {
public:
    Bits(const uint8_t* p, size_t n) : p_(p), n_(n) {}
    int get(int count) {
        int v = 0;
        for (int i = 0; i < count; i++) v |= bit() << i;
        return v;
    }
    int bit() {
        if (left_ == 0) {
            if (at_ >= n_) {
                bad = true;
                return 0;
            }
            byte_ = p_[at_++];
            left_ = 8;
        }
        const int b = byte_ & 1;
        byte_ >>= 1;
        left_--;
        return b;
    }
    /** Salta al prossimo byte intero. */
    void align() { left_ = 0; }
    bool bad = false;

private:
    const uint8_t* p_;
    size_t n_, at_ = 0;
    int byte_ = 0, left_ = 0;
};

/** Un codice di Huffman: quanti simboli hanno ogni lunghezza, e i simboli in ordine. */
struct Code {
    uint16_t count[16];
    uint16_t symbol[288];

    /** false se le lunghezze promettono più codici di quanti ce ne stiano. */
    bool build(const uint8_t* lengths, int n) {
        std::memset(count, 0, sizeof count);
        for (int i = 0; i < n; i++) count[lengths[i]]++;
        count[0] = 0;
        int room = 1;
        uint16_t from[16] = {};
        for (int l = 1; l < 16; l++) {
            room = room * 2 - count[l];
            if (room < 0) return false;
            if (l < 15) from[l + 1] = static_cast<uint16_t>(from[l] + count[l]);
        }
        for (int i = 0; i < n; i++) if (lengths[i] != 0) symbol[from[lengths[i]]++] = static_cast<uint16_t>(i);
        return true;
    }

    int read(Bits& b) const {
        int code = 0, first = 0, index = 0;
        for (int l = 1; l < 16; l++) {
            code |= b.bit();
            if (code - first < count[l]) return symbol[index + code - first];
            index += count[l];
            first = (first + count[l]) * 2;
            code *= 2;
        }
        b.bad = true;
        return 0;
    }
};

const uint16_t kLength[] = {3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258};
const uint8_t kLengthBits[] = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0};
const uint16_t kBack[] = {1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577};

bool lengths(Bits& b, Code& literal, Code& distance) {
    static const uint8_t kOrder[] = {16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15};
    const int n = b.get(5) + 257, d = b.get(5) + 1, c = b.get(4) + 4;
    if (n > 286 || d > 30) return false;
    uint8_t l[320] = {};
    for (int i = 0; i < c; i++) l[kOrder[i]] = static_cast<uint8_t>(b.get(3));
    Code code;
    if (!code.build(l, 19)) return false;
    std::memset(l, 0, sizeof l);
    for (int i = 0; i < n + d && !b.bad;) {
        const int s = code.read(b);
        if (s < 16) {
            l[i++] = static_cast<uint8_t>(s);
            continue;
        }
        if (s == 16 && i == 0) return false;
        const uint8_t v = s == 16 ? l[i - 1] : 0;
        int times = s == 16 ? 3 + b.get(2) : s == 17 ? 3 + b.get(3) : 11 + b.get(7);
        if (i + times > n + d) return false;
        while (times-- > 0) l[i++] = v;
    }
    return !b.bad && literal.build(l, n) && distance.build(l + n, d);
}

}  // namespace

bool inflate(const uint8_t* p, size_t n, size_t size, Bytes& out) {
    Bits b(p, n);
    out.clear();
    out.reserve(size);
    bool last = false;
    while (!last) {
        last = b.bit() != 0;
        const int kind = b.get(2);
        if (b.bad || kind == 3) return false;
        if (kind == 0) {
            b.align();
            const int len = b.get(16);
            if ((b.get(16) ^ 0xffff) != len || out.size() + static_cast<size_t>(len) > size) return false;
            for (int i = 0; i < len && !b.bad; i++) out.push_back(static_cast<uint8_t>(b.get(8)));
            continue;
        }
        Code literal, distance;
        if (kind == 1) {
            uint8_t l[288];
            for (int i = 0; i < 288; i++) l[i] = i < 144 ? 8 : i < 256 ? 9 : i < 280 ? 7 : 8;
            literal.build(l, 288);
            std::memset(l, 5, 30);
            distance.build(l, 30);
        } else if (!lengths(b, literal, distance)) {
            return false;
        }
        while (true) {
            const int s = literal.read(b);
            if (b.bad) return false;
            if (s == 256) break;
            if (s < 256) {
                if (out.size() >= size) return false;
                out.push_back(static_cast<uint8_t>(s));
                continue;
            }
            if (s > 285) return false;
            const size_t len = kLength[s - 257] + static_cast<size_t>(b.get(kLengthBits[s - 257]));
            const int k = distance.read(b);
            if (b.bad || k > 29) return false;
            const size_t back = kBack[k] + static_cast<size_t>(b.get(k < 2 ? 0 : k / 2 - 1));
            if (b.bad || back > out.size() || out.size() + len > size) return false;
            for (size_t i = 0; i < len; i++) out.push_back(out[out.size() - back]);
        }
    }
    return !b.bad && out.size() == size;
}

}  // namespace minimap
