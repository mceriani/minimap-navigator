#include "minimap/overlay.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>

#include "minimap/font.h"

namespace minimap {

namespace {

constexpr int kRows = 32;
/** Sotto questa lunghezza spezzare un tratto per copiarlo costa più che mescolarlo. */
constexpr int kLeastSolid = 16;
std::atomic<uint32_t> made{0};

/** [v] moltiplicato per [part] / 256, sui quattro canali. */
inline uint32_t times(uint32_t v, uint32_t part) { return (((v & 0xff00ff) * part) >> 8 & 0xff00ff) | ((v >> 8 & 0xff00ff) * part & 0xff00ff00); }

inline uint32_t over(uint32_t below, uint32_t above) { return (above + times(below, 256 - (above >> 24))) & 0xffffff; }

/**
 * Disegna [d] tenendo la trasparenza: una volta sul nero e una sul bianco. Dove le due sono uguali il disegno copre tutto, dove restano nero e bianco non c'è
 * niente; la prima è già il colore moltiplicato per l'opacità. [use] riceve ogni riga.
 */
template <typename Use>
void render(const Drawing& d, Pt zero, int width, int height, int from, int to, Use use) {
    Raster r(width, kRows);
    Frame f;
    f.place(d, {{0, 0}, zero, 0, 1}, width, height);
    std::vector<uint32_t> black(static_cast<size_t>(width) * kRows), white(black.size());
    for (int y = from; y < to; y += kRows) {
        const int rows = std::min(kRows, to - y);
        r.strip(y, rows);
        r.clear(0, black.data());
        r.clear(0xffffff, white.data());
        f.draw(r, black.data());
        f.draw(r, white.data());
        for (int k = 0; k < rows; k++) {
            uint32_t* b = &black[static_cast<size_t>(k) * width];
            const uint32_t* w = &white[static_cast<size_t>(k) * width];
            for (int x = 0; x < width; x++) {
                const int a = 255 - std::max(0, static_cast<int>(w[x] >> 8 & 255) - static_cast<int>(b[x] >> 8 & 255));
                // Gli arrotondamenti possono lasciare un'ombra dove non c'è niente.
                b[x] = a < 2 ? 0 : (b[x] & 0xffffff) | static_cast<uint32_t>(a) << 24;
            }
            use(y + k, static_cast<const uint32_t*>(b));
        }
    }
}

struct Bounds {
    int x0, y0, x1, y1;
};
Bounds bounds(const Drawing& d) {
    float x0 = kFar, y0 = kFar, x1 = -kFar, y1 = -kFar;
    for (const Pt p : d.outlines().pts) {
        x0 = std::min(x0, p.x);
        y0 = std::min(y0, p.y);
        x1 = std::max(x1, p.x);
        y1 = std::max(y1, p.y);
    }
    if (x1 < x0) return {0, 0, 0, 0};
    return {static_cast<int>(std::floor(x0)), static_cast<int>(std::floor(y0)), static_cast<int>(std::ceil(x1)), static_cast<int>(std::ceil(y1))};
}

}  // namespace

Overlay::Overlay(const Drawing& d, int width, int height) {
    const Bounds b = bounds(d);
    const int from = std::max(0, b.y0), to = std::min(height, b.y1);
    top_ = from;
    // Si prepara solo la larghezza che serve: un numero che cambia ogni secondo non deve costare quanto tutto lo schermo.
    const int left = std::max(0, b.x0), wide = std::min(width, b.x1) - left;
    if (from >= to || wide <= 0) return;
    render(d, {static_cast<float>(-left), 0}, wide, height, from, to, [&](int, const uint32_t* row) {
        rows_.push_back(static_cast<uint32_t>(runs_.size()));
        const auto add = [&](int start, int end, bool solid) {
            if (start == end) return;
            runs_.push_back({static_cast<uint16_t>(left + start), static_cast<uint16_t>((end - start) | (solid ? kSolid : 0)), static_cast<uint32_t>(pixels_.size())});
            pixels_.insert(pixels_.end(), row + start, row + end);
        };
        for (int x = 0; x < wide;) {
            if (row[x] == 0) {
                x++;
                continue;
            }
            int start = x;
            while (x < wide && row[x] != 0) {
                int end = x;
                while (end < wide && row[end] >> 24 == 255) end++;
                if (end - x >= kLeastSolid) {
                    add(start, x, false);
                    add(x, end, true);
                    start = end;
                }
                x = std::max(x + 1, end);
            }
            add(start, x, false);
        }
    });
    rows_.push_back(static_cast<uint32_t>(runs_.size()));
    if (!runs_.empty()) id_ = ++made;
}

void Overlay::draw(const Strip& s, int alpha) const {
    if (alpha <= 0 || rows_.empty()) return;
    const uint32_t part = static_cast<uint32_t>(alpha + 1);
    const int from = std::max(s.top, top_), to = std::min(s.top + s.rows, top_ + static_cast<int>(rows_.size()) - 1);
    for (int y = from; y < to; y++) {
        uint32_t* const row = s.pixels + static_cast<ptrdiff_t>(y - s.top) * s.width;
        for (uint32_t i = rows_[y - top_]; i < rows_[y - top_ + 1]; i++) {
            const Run& run = runs_[i];
            uint32_t* out = row + run.x;
            const uint32_t* p = &pixels_[run.at];
            const int n = run.n & ~kSolid;
            if (part == 256 && n != run.n) std::memcpy(out, p, static_cast<size_t>(n) * sizeof(*out));
            else if (part == 256) for (int k = run.n; k > 0; k--, out++) *out = over(*out, *p++);
            else for (int k = n; k > 0; k--, out++) *out = over(*out, times(*p++, part));
        }
    }
}

Sprite::Sprite(const Drawing& d) {
    const Bounds b = bounds(d);
    if (b.x1 <= b.x0 || b.y1 <= b.y0) return;
    left_ = b.x0 - 1;
    top_ = b.y0 - 1;
    width_ = std::min(b.x1 - b.x0, 1024) + 2;
    height_ = std::min(b.y1 - b.y0, 512) + 2;
    id_ = ++made;
    pixels_.reserve(static_cast<size_t>(width_) * height_);
    render(d, {static_cast<float>(-left_), static_cast<float>(-top_)}, width_, height_, 0, height_, [&](int, const uint32_t* row) { pixels_.insert(pixels_.end(), row, row + width_); });
}

void Sprite::draw(const Strip& s, Pt at, int alpha) const {
    if (alpha <= 0 || pixels_.empty()) return;
    const float fx = at.x + left(), fy = at.y + top();
    const int x0 = static_cast<int>(std::floor(fx)), y0 = static_cast<int>(std::floor(fy));
    const uint32_t rx = static_cast<uint32_t>((fx - static_cast<float>(x0)) * 256), ry = static_cast<uint32_t>((fy - static_cast<float>(y0)) * 256);
    const uint32_t part = static_cast<uint32_t>(alpha + 1);
    // Ogni pixel dello schermo è la media dei quattro che gli stanno sotto, spostati della parte che avanza.
    const uint32_t w11 = (256 - rx) * (256 - ry) >> 8, w01 = rx * (256 - ry) >> 8, w10 = (256 - rx) * ry >> 8, w00 = 256 - w11 - w01 - w10;
    const int from = std::max(s.top, y0 + 1), to = std::min(s.top + s.rows, y0 + height_);
    const int left = std::max(0, x0 + 1), right = std::min(s.width, x0 + width_);
    for (int y = from; y < to; y++) {
        const uint32_t* p = &pixels_[static_cast<size_t>(y - y0) * width_ + (left - x0)];
        const uint32_t* q = p - width_;
        uint32_t* out = s.pixels + static_cast<ptrdiff_t>(y - s.top) * s.width + left;
        for (int x = left; x < right; x++, p++, q++, out++) {
            if ((p[0] | p[-1] | q[0] | q[-1]) == 0) continue;
            uint32_t v = times(p[0], w11) + times(p[-1], w01) + times(q[0], w10) + times(q[-1], w00);
            if (part != 256) v = times(v, part);
            *out = over(*out, v);
        }
    }
}

void addSymbol(Drawing& d, const Symbol& s, Pt at, float side, float angle, Color tint) {
    const float cs = std::cos(angle) * side, sn = std::sin(angle) * side;
    const auto place = [&](Pt p) { return Pt{at.x + p.x * cs - p.y * sn, at.y + p.x * sn + p.y * cs}; };
    std::vector<Pt> pts;
    for (const SymbolPart& p : s.parts) {
        pts.clear();
        for (const Pt q : p.pts) pts.push_back(place(q));
        const float size = static_cast<float>(p.size) / 1024 * side;
        if (p.kind == SymbolPart::Area) addArea(d.rings(), pts.data(), p.ends.data(), static_cast<int>(p.ends.size()));
        else if (p.kind == SymbolPart::Line) addLine(d.rings(), pts.data(), static_cast<int>(pts.size()), size / 2, (p.options & SymbolPart::Caps) != 0);
        // Le lettere restano dritte. Le maiuscole sono alte 0,711 del carattere: così stanno in mezzo.
        else if (!pts.empty()) addText(d.rings(), p.text, static_cast<Face>(p.face), size, {pts[0].x - textWidth(p.text, static_cast<Face>(p.face), size) / 2, pts[0].y + size * 0.3555f});
        const bool tinted = (p.options & SymbolPart::Tinted) != 0;
        d.paint(tinted ? tint.rgb : p.color.rgb, tinted ? static_cast<uint8_t>(p.color.alpha * tint.alpha / 255) : p.color.alpha);
    }
}

void addLabel(Drawing& d, const std::string& text, Face face, float size, Pt at, int align, float room, Color color, float border, Color borderColor) {
    const Fitted f = room > 0 ? fitText(text, face, size, room) : Fitted{text, 1, textWidth(text, face, size)};
    at.x -= align == 1 ? f.width / 2 : align == 2 ? f.width : 0;
    if (border > 0) {
        addText(d.rings(), f.text, face, size, at, f.narrow, border / 2);
        d.paint(borderColor.rgb, borderColor.alpha);
    }
    addText(d.rings(), f.text, face, size, at, f.narrow);
    d.paint(color.rgb, color.alpha);
}

}  // namespace minimap
