#include "minimap/outline.h"

#include <algorithm>
#include <cmath>

namespace minimap {

namespace {

constexpr float kPi = 3.14159265f;
/** Un punto più vicino di così al precedente non dà una direzione affidabile. */
constexpr float kNear = 0.02f;
/** Quanto ci si può scostare dalla forma esatta senza che si veda, in pixel. */
constexpr float kError = 0.1f;
/** Una punta più lunga di così, rispetto a metà linea, si taglia: come fa MapLibre. */
constexpr float kMiterLimit = 2.0f;

/** Di quanti radianti si può saltare su un arco senza che si vedano gli spigoli. */
float arcStep(float radius) {
    return radius < 0.3f ? 1.6f : 2.0f * std::acos(1.0f - std::min(kError / radius, 0.5f));
}

/** I punti di un arco tra [from] e [from] + [turn], estremi esclusi. */
void arcInside(std::vector<Pt>& out, Pt c, float radius, float from, float turn) {
    const int n = std::max(1, static_cast<int>(std::ceil(std::fabs(turn) / arcStep(radius))));
    for (int i = 1; i < n; i++) {
        const float a = from + turn * static_cast<float>(i) / static_cast<float>(n);
        out.push_back({c.x + radius * std::cos(a), c.y + radius * std::sin(a)});
    }
}

bool toward(Pt a, Pt b, Pt& u, float& length) {
    const float dx = b.x - a.x, dy = b.y - a.y;
    length = std::sqrt(dx * dx + dy * dy);
    if (!(length > kNear)) return false;
    u = {dx / length, dy / length};
    return true;
}

/** Segue una linea e ne scrive i due fianchi: il sinistro in avanti e il destro da girare alla fine. */
class Sides {
public:
    Sides(std::vector<Pt>& left, std::vector<Pt>& right) : left_(left), right_(right) {}

    void ends(Pt p, Pt u, float half) { ends(p, u, half, half); }
    void ends(Pt p, Pt u, float toLeft, float toRight) {
        left_.push_back({p.x + u.y * toLeft, p.y - u.x * toLeft});
        right_.push_back({p.x - u.y * toRight, p.y + u.x * toRight});
    }

    /** L'angolo in [p] tra le direzioni [u] e [v]. [room]: la lunghezza del più corto dei due tratti. */
    void corner(Pt p, Pt u, Pt v, float room, float toLeft, float toRight, Join join) {
        const float cross = u.x * v.y - u.y * v.x;
        const float dot = u.x * v.x + u.y * v.y;
        // Girando a destra il fuori è il fianco sinistro.
        const bool right = cross > 0;
        std::vector<Pt>& outer = right ? left_ : right_;
        std::vector<Pt>& inner = right ? right_ : left_;
        const float outHalf = right ? toLeft : toRight, inHalf = right ? toRight : toLeft;
        const float side = right ? 1.0f : -1.0f;
        const Pt nu = {u.y * side, -u.x * side}, nv = {v.y * side, -v.x * side};
        // 1 + dot = 2 cos²(metà angolo): da qui la punta e quanto se ne va dei due tratti, senza trigonometria.
        const float open = 1.0f + dot;
        const float tip = open > 0.02f ? std::sqrt(2.0f / open) : 100.0f;
        const Pt miter = {(nu.x + nv.x) / std::max(open, 0.02f), (nu.y + nv.y) / std::max(open, 0.02f)};

        if ((tip - 1) * outHalf < kError || (join == Join::Miter && tip <= kMiterLimit)) {
            outer.push_back({p.x + miter.x * outHalf, p.y + miter.y * outHalf});
        } else {
            outer.push_back({p.x + nu.x * outHalf, p.y + nu.y * outHalf});
            if (join == Join::Round) arcInside(outer, p, outHalf, std::atan2(nu.y, nu.x), std::atan2(std::fabs(cross), dot) * side);
            outer.push_back({p.x + nv.x * outHalf, p.y + nv.y * outHalf});
        }
        const float eaten = std::fabs(cross) / std::max(open, 0.02f) * inHalf;
        if (eaten < room * 0.5f) {
            inner.push_back({p.x - miter.x * inHalf, p.y - miter.y * inHalf});
        } else {
            // Non c'è posto per incrociare i due fianchi: si passa dal centro, e i due tratti si sovrappongono.
            inner.push_back({p.x - nu.x * inHalf, p.y - nu.y * inHalf});
            inner.push_back(p);
            inner.push_back({p.x - nv.x * inHalf, p.y - nv.y * inHalf});
        }
    }

private:
    std::vector<Pt>& left_;
    std::vector<Pt>& right_;
};

struct Step {
    Pt p, u;
    float length;
    int index;
};

/** I tratti veri di una linea, senza punti ripetuti. Memoria tenuta da parte, una per compito. */
std::vector<Step>& steps(const Pt* p, int n, bool closed) {
    static thread_local std::vector<Step> s;
    s.clear();
    int last = 0;
    for (int i = 1; i < n + (closed ? 1 : 0); i++) {
        Pt u;
        float l;
        if (!toward(p[last], p[i < n ? i : 0], u, l)) continue;
        s.push_back({p[last], u, l, last});
        last = i < n ? i : 0;
    }
    if (!s.empty() && !closed) s.push_back({p[last], s.back().u, 0, last});
    return s;
}

std::vector<Pt>& spare() {
    static thread_local std::vector<Pt> v;
    v.clear();
    return v;
}

}  // namespace

void Rings::close() {
    if (pts.size() - open() < 3) pts.resize(open());
    else ends.push_back(static_cast<uint32_t>(pts.size()));
}

void addArea(Rings& out, const Pt* p, const uint32_t* ends, int rings) {
    uint32_t from = 0;
    for (int r = 0; r < rings; r++) {
        out.pts.insert(out.pts.end(), p + from, p + ends[r]);
        out.close();
        from = ends[r];
    }
}

void addLine(Rings& out, const Pt* p, int n, float half, bool caps, Join join) {
    if (n < 1 || !(half > 0)) return;
    const std::vector<Step>& s = steps(p, n, false);
    if (s.empty()) {
        if (caps) addCircle(out, p[0], half);
        return;
    }
    std::vector<Pt>& right = spare();
    Sides sides(out.pts, right);
    sides.ends(s[0].p, s[0].u, half);
    for (size_t i = 1; i + 1 < s.size(); i++) sides.corner(s[i].p, s[i - 1].u, s[i].u, std::min(s[i - 1].length, s[i].length), half, half, join);
    const Step& e = s.back();
    sides.ends(e.p, e.u, half);
    if (caps) arcInside(out.pts, e.p, half, std::atan2(-e.u.x, e.u.y), kPi);
    out.pts.insert(out.pts.end(), right.rbegin(), right.rend());
    if (caps) arcInside(out.pts, s[0].p, half, std::atan2(s[0].u.x, -s[0].u.y), kPi);
    out.close();
}

void addBorder(Rings& out, const Pt* p, int n, float half, Join join) {
    if (n < 2 || !(half > 0)) return;
    const std::vector<Step>& s = steps(p, n, true);
    if (s.size() < 2) return;
    std::vector<Pt>& right = spare();
    Sides sides(out.pts, right);
    for (size_t i = 0; i < s.size(); i++) {
        const Step& before = s[i > 0 ? i - 1 : s.size() - 1];
        sides.corner(s[i].p, before.u, s[i].u, std::min(before.length, s[i].length), half, half, join);
    }
    out.close();
    out.pts.insert(out.pts.end(), right.rbegin(), right.rend());
    out.close();
}

void addRibbon(Rings& out, const Pt* p, const float* left, const float* right, int n) {
    if (n < 2) return;
    const std::vector<Step>& s = steps(p, n, false);
    if (s.empty()) return;
    std::vector<Pt>& back = spare();
    Sides sides(out.pts, back);
    sides.ends(s[0].p, s[0].u, left[s[0].index], right[s[0].index]);
    for (size_t i = 1; i + 1 < s.size(); i++)
        sides.corner(s[i].p, s[i - 1].u, s[i].u, std::min(s[i - 1].length, s[i].length), left[s[i].index], right[s[i].index], Join::Round);
    const Step& e = s.back();
    sides.ends(e.p, e.u, left[e.index], right[e.index]);
    out.pts.insert(out.pts.end(), back.rbegin(), back.rend());
    out.close();
}

void addCircle(Rings& out, Pt c, float radius) {
    if (!(radius > 0)) return;
    out.pts.push_back({c.x + radius, c.y});
    arcInside(out.pts, c, radius, 0, 2 * kPi);
    out.close();
}

void addRoundRect(Rings& out, float x, float y, float w, float h, float radius) {
    if (!(w > 0 && h > 0)) return;
    const float k = std::max(0.0f, std::min(radius, std::min(w, h) / 2));
    const Pt centres[4] = {{x + w - k, y + k}, {x + w - k, y + h - k}, {x + k, y + h - k}, {x + k, y + k}};
    for (int c = 0; c < 4; c++) {
        const float a = kPi / 2 * static_cast<float>(c - 1);
        out.pts.push_back({centres[c].x + k * std::cos(a), centres[c].y + k * std::sin(a)});
        if (k < 0.3f) continue;
        arcInside(out.pts, centres[c], k, a, kPi / 2);
        out.pts.push_back({centres[c].x + k * std::cos(a + kPi / 2), centres[c].y + k * std::sin(a + kPi / 2)});
    }
    out.close();
}

void addArc(Rings& out, Pt c, float radius, float start, float sweep, float half, bool caps) {
    const float from = start * kPi / 180, turn = std::max(-2 * kPi, std::min(2 * kPi, sweep * kPi / 180));
    std::vector<Pt> p;
    p.push_back({c.x + radius * std::cos(from), c.y + radius * std::sin(from)});
    arcInside(p, c, radius, from, turn);
    p.push_back({c.x + radius * std::cos(from + turn), c.y + radius * std::sin(from + turn)});
    addLine(out, p.data(), static_cast<int>(p.size()), half, caps);
}

}  // namespace minimap
