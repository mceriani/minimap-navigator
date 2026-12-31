#include "minimap/sheet.h"

#include <algorithm>
#include <cstdlib>

namespace minimap {

namespace {

/** I bit di [m] che hanno uguali a uno anche i [r] prima e i [r] dopo. [n] parole; [r] è 4 o 8. */
void narrow(const uint32_t* m, uint32_t* out, int n, int r) {
    uint32_t before = 0;
    // Di seguito a destra: 2, 4, 8 (e 16) bit, più l'ultimo.
    for (int i = 0; i < n; i++) {
        uint64_t w = m[i] | static_cast<uint64_t>(i + 1 < n ? m[i + 1] : 0) << 32;
        const uint64_t last = w >> (2 * r);
        w &= w >> 1;
        w &= w >> 2;
        w &= w >> 4;
        if (r == 8) w &= w >> 8;
        const uint32_t from = static_cast<uint32_t>(w & last);
        out[i] = from << r | before >> (32 - r);
        before = from;
    }
}

}  // namespace

void Sheet::finish() {
    const int n = words_;
    // L'ultima riga e l'ultima colonna restano senza segno: lì il pixel accanto non c'è, e [sample] non ci arriva.
    std::fill(plain_.end() - n, plain_.end(), 0);
    for (int y = 0; y + 1 < side_; y++) {
        const uint32_t* p = row(y);
        const uint32_t* below = row(y + 1);
        uint32_t* bits = &plain_[static_cast<size_t>(y) * n];
        uint32_t a = p[0], c = below[0];
        for (int w = 0; w < n; w++) {
            uint32_t word = 0;
            for (int k = 0; k < 32; k++) {
                const int x = w * 32 + k + 1;
                if (x == side_) break;
                const uint32_t b = p[x], d = below[x];
                if (((a ^ b) | (a ^ c) | (a ^ d)) == 0) word |= 1u << k;
                a = b;
                c = d;
            }
            bits[w] = word;
        }
    }
    std::vector<uint32_t> tall(n), wide4(n), wide8(n);
    for (int y = 0; y + 1 < side_; y++) {
        for (const int r : {4, 8}) {
            std::vector<uint32_t>& wide = r == 4 ? wide4 : wide8;
            if (y < r || y + r >= side_) {
                std::fill(wide.begin(), wide.end(), 0);
                continue;
            }
            for (int w = 0; w < n; w++) {
                const uint32_t* q = &plain_[static_cast<size_t>(y - r) * n + w];
                uint32_t all = *q;
                for (int k = 0; k < 2 * r && all != 0; k++) all &= *(q += n);
                tall[w] = all;
            }
            narrow(tall.data(), wide.data(), n, r);
        }
        uint32_t* p = row(y);
        const uint32_t* bits = &plain_[static_cast<size_t>(y) * n];
        for (int w = 0; w < n; w++, p += 32) {
            uint32_t b1 = bits[w], b4 = wide4[w], b8 = wide8[w];
            if (b8 == 0xffffffff) {
                for (int k = 0; k < 32; k++) p[k] |= kPlain | kWide4 | kWide8;
                continue;
            }
            for (int k = 0; b1 != 0; k++, b1 >>= 1, b4 >>= 1, b8 >>= 1)
                if (b1 & 1) p[k] |= kPlain | (b4 & 1) * kWide4 | (b8 & 1) * kWide8;
        }
    }
}

void Sheet::sample(uint32_t* out, int count, int32_t u, int32_t v, int32_t du, int32_t dv, uint32_t outside) const {
    const uint32_t limit = static_cast<uint32_t>(side_ - 1) << 16;
    const auto inside = [limit](int32_t a, int32_t b) { return static_cast<uint32_t>(a) < limit && static_cast<uint32_t>(b) < limit; };
    // I pezzi fuori dal foglio possono stare solo in fondo o all'inizio: in mezzo non serve controllare.
    for (; count > 0 && !inside(u, v); count--, u += du, v += dv) *out++ = outside;
    int past = 0;
    while (count > 0 && !inside(u + du * (count - 1), v + dv * (count - 1))) {
        count--;
        past++;
    }
    const uint32_t* const pixels = pixels_;
    const int stride = stride_;
    // 7 passi in 8 pixel: vale finché un passo non è più lungo di 8/7.
    const bool shrunk = std::max(std::abs(du), std::abs(dv)) > 65536 * 8 / 7;
    const uint32_t wide = shrunk ? 0 : kWide4;
    for (uint32_t* const end = out + count; out < end; u += du, v += dv) {
        const uint32_t* p = pixels + (v >> 16) * stride + (u >> 16);
        const uint32_t a = p[0];
        if (a & kPlain) {
            const uint32_t color = a & kColor;
            if (a & wide) {
                // Otto o quattro pixel in una volta: anche rimpicciolendo un po', restano tutti nello stesso colore.
                int more = (a & kWide8) ? 7 : 3;
                more = std::min(more, static_cast<int>(end - out) - 1);
                u += du * more;
                v += dv * more;
                for (; more > 0; more--) *out++ = color;
            }
            *out++ = color;
            continue;
        }
        // Prima in orizzontale e poi in verticale, rosso e blu insieme.
        const uint32_t fx = static_cast<uint32_t>(u >> 8) & 255, fy = static_cast<uint32_t>(v >> 8) & 255;
        *out++ = blend(blend(a, p[1], fx), blend(p[stride], p[stride + 1], fx), fy);
    }
    while (past-- > 0) *out++ = outside;
}

}  // namespace minimap
