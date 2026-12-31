#include "minimap/raster.h"

#include <algorithm>
#include <cstdlib>
#include <cstring>

namespace minimap {

namespace {

/** Un pixel intero, nelle coordinate a virgola fissa. */
constexpr int kOne = 256;

inline void mark(int16_t* acc, uint8_t* touched, int x, int v) {
    acc[x] = static_cast<int16_t>(acc[x] + v);
    touched[x >> 3] = 1;
}

inline void solid(uint32_t* p, uint32_t* end, uint32_t color) {
    for (; end - p >= 8; p += 8) {
        p[0] = color;
        p[1] = color;
        p[2] = color;
        p[3] = color;
        p[4] = color;
        p[5] = color;
        p[6] = color;
        p[7] = color;
    }
    while (p < end) *p++ = color;
}

int roundUp(int v, int step) { return (v + step - 1) / step * step; }

}  // namespace

// Un pixel in più a destra raccoglie quello che esce, e le righe sono un numero intero di gruppi.
Raster::Raster(int width, int maxRows, Memory where)
    : width_(width), stride_(roundUp(width + 1, 32)), groups_(stride_ / 8), first_(maxRows), acc_(where, static_cast<size_t>(maxRows) * stride_),
      touched_(where, static_cast<size_t>(maxRows) * groups_) {}

void Raster::strip(int top, int rows) {
    top_ = top;
    rows_ = rows;
    first_ = rows;
    last_ = -1;
}

void Raster::edge(Fix a, Fix b) {
    int cover = 1;
    if (a.y > b.y) {
        std::swap(a, b);
        cover = -1;
    }
    const int start = top_ * kOne;
    const int ya = a.y - start, yb = b.y - start;
    const int bottom = rows_ * kOne, right = width_ * kOne;
    if (yb <= 0 || ya >= bottom || ya == yb || (a.x >= right && b.x >= right)) return;

    int y = std::max(ya, 0);
    const int end = std::min(yb, bottom);
    int row = y >> 8;
    const int lastRow = (end - 1) >> 8;
    if (row < first_) first_ = row;
    if (lastRow > last_) last_ = lastRow;
    int16_t* acc = &acc_[static_cast<size_t>(row) * stride_];
    uint8_t* touched = &touched_[static_cast<size_t>(row) * groups_];

    // La maggior parte dei lati sta in una riga sola: lì non serve la pendenza.
    const bool one = row == lastRow && ya >= 0 && yb <= bottom;
    const float slope = one ? 0.0f : static_cast<float>(b.x - a.x) / static_cast<float>(yb - ya);
    int x = y == ya ? a.x : a.x + static_cast<int>(slope * static_cast<float>(y - ya));
    for (; row <= lastRow; row++, acc += stride_, touched += groups_) {
        const int next = std::min((row + 1) * kOne, end);
        const int nx = next == yb ? b.x : a.x + static_cast<int>(slope * static_cast<float>(next - ya));
        const int c = (next - y) * cover;
        const int lo = std::min(x, nx), hi = std::max(x, nx);
        const int cell = lo >> 8;
        if (hi <= 0) {
            mark(acc, touched, 0, c);
        } else if (cell == hi >> 8 && lo >= 0) {
            if (cell < width_) {
                // Un pixel solo: la parte a destra del lato è coperta, il resto comincia dal pixel dopo.
                const int here = c * (2 * kOne - (lo & 255) - (hi & 255)) >> 9;
                mark(acc, touched, cell, here);
                mark(acc, touched, cell + 1, c - here);
            }
        } else if (lo < right) {
            slant(acc, touched, lo, hi, c);
        }
        y = next;
        x = nx;
    }
}

/** Un lato che in una riga sola attraversa più pixel, da [xa] a [xb]. [cover] è quanta riga attraversa. */
void Raster::slant(int16_t* acc, uint8_t* touched, int xa, int xb, int cover) const {
    // Quanta riga per ogni 1/256 di pixel, in 1/65536.
    const int per = static_cast<int>(static_cast<float>(cover * 65536) / static_cast<float>(xb - xa));
    int x = xa, done = 0;
    if (x < 0) {
        done = static_cast<int>(static_cast<float>(cover) * static_cast<float>(-xa) / static_cast<float>(xb - xa));
        mark(acc, touched, 0, done);
        x = 0;
    }
    const int end = std::min(xb, width_ * kOne);
    int sum = done * 65536;
    while (x < end) {
        const int c = x >> 8;
        const int next = std::min((c + 1) * kOne, xb);
        sum += per * (next - x);
        const int upTo = next == xb ? cover : sum >> 16;
        const int part = upTo - done;
        const int here = part * (2 * kOne - (x - c * kOne) - (next - c * kOne)) >> 9;
        mark(acc, touched, c, here);
        mark(acc, touched, c + 1, part - here);
        done = upTo;
        x = next;
    }
}

template <typename Run>
inline void Raster::sweep(Run run) {
    for (int row = first_; row <= last_; row++) {
        int16_t* acc = &acc_[static_cast<size_t>(row) * stride_];
        uint8_t* touched = &touched_[static_cast<size_t>(row) * groups_];
        int sum = 0, from = 0, cover = 0;
        for (int g = 0; g < groups_; g += 4) {
            uint32_t four;
            std::memcpy(&four, touched + g, 4);
            if (four == 0) continue;
            std::memset(touched + g, 0, 4);
            for (int k = g; four != 0; k++, four >>= 8) {
                if ((four & 255) == 0) continue;
                for (int x = k * 8, last = x + 8; x < last; x++) {
                    const int d = acc[x];
                    if (d == 0) continue;
                    acc[x] = 0;
                    if (cover != 0 && x > from) run(row, from, x, cover);
                    sum += d;
                    cover = std::min(std::abs(sum), kOne);
                    from = x;
                }
            }
        }
        if (cover != 0 && from < width_) run(row, from, width_, cover);
    }
    first_ = rows_;
    last_ = -1;
}

void Raster::fill(Rgb color, int alpha, uint32_t* pixels) {
    const int full = alpha + (alpha >> 7);
    sweep([=, this](int row, int from, int to, int cover) {
        uint32_t* p = pixels + static_cast<size_t>(row) * width_ + from;
        const uint32_t part = static_cast<uint32_t>(cover * full) >> 8;
        if (to - from == 1) {
            if (from < width_) *p = part == 256 ? color : blend(*p, color, part);
        } else if (part == 256) {
            solid(p, p + (std::min(to, width_) - from), color);
        } else {
            for (uint32_t* end = p + (std::min(to, width_) - from); p < end; p++) *p = blend(*p, color, part);
        }
    });
}

void Raster::clear(Rgb color, uint32_t* pixels) const { solid(pixels, pixels + static_cast<size_t>(rows_) * width_, color); }

void Raster::cover(Rgb color, int alpha, uint32_t* pixels) const {
    const uint32_t part = static_cast<uint32_t>(alpha + (alpha >> 7));
    const size_t all = static_cast<size_t>(rows_) * width_;
    for (size_t i = 0; i < all; i++) pixels[i] = blend(pixels[i], color, part);
}

void Raster::mask(uint8_t* out) {
    sweep([=, this](int row, int from, int to, int cover) {
        const int end = std::min(to, width_);
        if (from < end) std::memset(out + static_cast<size_t>(row) * width_ + from, std::min(cover, 255), static_cast<size_t>(end - from));
    });
}

}  // namespace minimap
