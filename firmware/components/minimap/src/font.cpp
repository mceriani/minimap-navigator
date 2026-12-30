#include "minimap/font.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace minimap {

namespace {

constexpr float kUnits = 2048;
constexpr float kNarrowest = 0.8f;
const char kDots[] = "\xE2\x80\xA6";

/** La lettera che comincia in [i], che avanza alla prossima. Byte rotti danno zero, e non fanno mai uscire dal testo. */
uint32_t next(const std::string& s, size_t& i) {
    const uint8_t a = static_cast<uint8_t>(s[i++]);
    if (a < 0x80) return a;
    const int more = a >= 0xF0 ? 3 : a >= 0xE0 ? 2 : a >= 0xC0 ? 1 : 0;
    uint32_t code = more == 0 ? 0 : a & (0x3F >> more);
    for (int k = 0; k < more; k++) {
        if (i >= s.size() || (static_cast<uint8_t>(s[i]) & 0xC0) != 0x80) return 0;
        code = code << 6 | (static_cast<uint8_t>(s[i++]) & 0x3F);
    }
    return code;
}

const Font::Glyph& glyph(const Font& f, uint32_t code) {
    const Font::Glyph* end = f.glyphs + f.count;
    const Font::Glyph* g = std::lower_bound(f.glyphs, end, code, [](const Font::Glyph& a, uint32_t c) { return a.code < c; });
    // Il primo della tabella è lo spazio.
    return g != end && g->code == code ? *g : f.glyphs[0];
}

/** Una curva in tratti dritti, abbastanza corti da non vedersi. */
void curve(std::vector<Pt>& out, Pt a, Pt b, Pt c) {
    const float bend = std::fabs(a.x - 2 * b.x + c.x) + std::fabs(a.y - 2 * b.y + c.y);
    const int n = std::max(1, std::min(12, static_cast<int>(std::ceil(std::sqrt(bend * 1.8f)))));
    for (int i = 1; i <= n; i++) {
        const float t = static_cast<float>(i) / static_cast<float>(n), s = 1 - t;
        out.push_back({a.x * s * s + 2 * b.x * s * t + c.x * t * t, a.y * s * s + 2 * b.y * s * t + c.y * t * t});
    }
}

Pt middle(Pt a, Pt b) { return {(a.x + b.x) / 2, (a.y + b.y) / 2}; }

}  // namespace

float textWidth(const std::string& text, Face face, float size) {
    int w = 0;
    for (size_t i = 0; i < text.size();) w += glyph(kFonts[static_cast<int>(face)], next(text, i)).width;
    return static_cast<float>(w) * size / kUnits;
}

void addText(Rings& out, const std::string& text, Face face, float size, Pt at, float narrow, float grow) {
    const Font& f = kFonts[static_cast<int>(face)];
    const float ky = size / kUnits, kx = ky * narrow;
    struct Dot {
        Pt p;
        bool on;
    };
    std::vector<Dot> dots;
    std::vector<Pt> ring;
    for (size_t i = 0; i < text.size();) {
        const Font::Glyph& g = glyph(f, next(text, i));
        const int16_t* d = f.data + g.at;
        for (int contours = *d++; contours > 0; contours--) {
            const int n = *d++;
            dots.clear();
            for (int k = 0; k < n; k++, d += 2) dots.push_back({{at.x + static_cast<float>(d[0] >> 1) * kx, at.y + static_cast<float>(d[1]) * ky}, (d[0] & 1) != 0});
            // Tra due punti fuori dalla linea ce n'è uno sottinteso, a metà. Si parte da un punto che sta sulla linea.
            const auto on = std::find_if(dots.begin(), dots.end(), [](const Dot& q) { return q.on; });
            if (on == dots.end()) dots.insert(dots.begin(), {middle(dots.front().p, dots.back().p), true});
            else std::rotate(dots.begin(), on, dots.end());
            ring.clear();
            Pt now = dots[0].p;
            const size_t all = dots.size();
            for (size_t k = 1; k <= all; k++) {
                const Dot& q = dots[k % all];
                if (q.on) {
                    if (k < all) ring.push_back(q.p);
                    else ring.push_back(dots[0].p);
                    now = q.p;
                    continue;
                }
                const Dot& after = dots[(k + 1) % all];
                const Pt to = after.on ? after.p : middle(q.p, after.p);
                curve(ring, now, q.p, to);
                now = to;
                if (after.on) k++;
            }
            out.pts.insert(out.pts.end(), ring.begin(), ring.end());
            out.close();
            if (grow > 0) addBorder(out, ring.data(), static_cast<int>(ring.size()), grow);
        }
        at.x += static_cast<float>(g.width) * kx;
    }
}

Fitted fitText(const std::string& text, Face face, float size, float room) {
    const float w = textWidth(text, face, size);
    if (w <= room) return {text, 1, w};
    if (w * kNarrowest <= room) return {text, room / w, room};
    std::string cut = text;
    float width = w;
    while (!cut.empty() && (width + textWidth(kDots, face, size)) * kNarrowest > room) {
        do cut.pop_back();
        while (!cut.empty() && (static_cast<uint8_t>(cut.back()) & 0xC0) == 0x80);
        // Il primo byte di una lettera accentata rimasto da solo.
        if (!cut.empty() && static_cast<uint8_t>(cut.back()) >= 0xC0) cut.pop_back();
        while (!cut.empty() && cut.back() == ' ') cut.pop_back();
        width = textWidth(cut, face, size);
    }
    cut += kDots;
    return {cut, kNarrowest, textWidth(cut, face, size) * kNarrowest};
}

}  // namespace minimap
