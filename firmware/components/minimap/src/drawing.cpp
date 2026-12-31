#include "minimap/drawing.h"

#include <algorithm>
#include <cmath>

namespace minimap {

void Drawing::clear(Rgb background) {
    background_ = background;
    rings_.clear();
    ops_.clear();
}

void Drawing::paint(Rgb color, uint8_t alpha) {
    const uint32_t end = static_cast<uint32_t>(rings_.ends.size());
    if (end == (ops_.empty() ? 0 : ops_.back().end)) return;
    // Due passaggi di fila dello stesso colore sono una forma sola: si riempie una volta, e tra i due non può restare un filo.
    if (!ops_.empty() && !ops_.back().veil && ops_.back().color == color && ops_.back().alpha == 255 && alpha == 255) ops_.back().end = end;
    else ops_.push_back({color, alpha, false, end});
}

void Drawing::veil(Rgb color, uint8_t alpha) { ops_.push_back({color, alpha, true, static_cast<uint32_t>(rings_.ends.size())}); }

void Drawing::quarter(int height) {
    for (Pt& p : rings_.pts) p = {static_cast<float>(height) - p.y, p.x};
}

void Drawing::build(Rgb background, const std::vector<Pass>& passes, const std::vector<Shape>& shapes) {
    clear(background);
    std::vector<std::vector<const Shape*>> byClass(256);
    for (const Shape& s : shapes) byClass[s.cls].push_back(&s);
    for (const Pass& p : passes) {
        if (p.alpha == 0) continue;
        if (p.kind == Pass::Veil) {
            veil(p.color, p.alpha);
            continue;
        }
        for (const Shape* s : byClass[p.cls]) add(p, *s);
        paint(p.color, p.alpha);
    }
}

void Drawing::add(const Pass& p, const Shape& s) {
    if (p.kind == Pass::Fill ? s.kind == Shape::Area : s.kind == Shape::Ribbon) {
        addArea(rings_, s.pts.data(), s.ends.data(), static_cast<int>(s.ends.size()));
        return;
    }
    if (p.kind == Pass::Fill) return;
    uint32_t start = 0;
    for (const uint32_t end : s.ends) {
        const int n = static_cast<int>(end - start);
        if (s.kind == Shape::Area) addBorder(rings_, &s.pts[start], n, p.width / 2, p.join);
        else addLine(rings_, &s.pts[start], n, p.width / 2, p.caps, p.join);
        start = end;
    }
}

void Frame::place(const Drawing& d, const Camera& c, int width, int height) {
    drawing_ = &d;
    const size_t n = d.rings_.pts.size();
    pts_.resize(n);
    boxes_.resize(d.rings_.ends.size());
    const float cs = std::cos(c.turn) * c.scale, sn = std::sin(c.turn) * c.scale;
    const float ox = c.car.x - (c.at.x * cs - c.at.y * sn), oy = c.car.y - (c.at.x * sn + c.at.y * cs);
    const int32_t right = width * 256, low = height * 256;
    size_t i = 0;
    for (size_t r = 0; r < boxes_.size(); r++) {
        int32_t x0 = INT32_MAX, x1 = INT32_MIN, y0 = INT32_MAX, y1 = INT32_MIN;
        for (const size_t end = d.rings_.ends[r]; i < end; i++) {
            const Pt p = d.rings_.pts[i];
            const Fix q = {toFix(p.x * cs - p.y * sn + ox), toFix(p.x * sn + p.y * cs + oy)};
            pts_[i] = q;
            x0 = std::min(x0, q.x);
            x1 = std::max(x1, q.x);
            y0 = std::min(y0, q.y);
            y1 = std::max(y1, q.y);
        }
        const bool seen = x1 > 0 && x0 < right && y1 > 0 && y0 < low;
        boxes_[r] = seen ? Box{y0, y1} : Box{INT32_MAX, INT32_MIN};
    }
}

void Frame::draw(Raster& r, uint32_t* pixels) const {
    const int32_t top = r.top() * 256, bottom = (r.top() + r.rows()) * 256;
    const std::vector<uint32_t>& ends = drawing_->rings_.ends;
    uint32_t ring = 0;
    for (const Drawing::Op& op : drawing_->ops_) {
        if (op.veil) {
            r.cover(op.color, op.alpha, pixels);
            continue;
        }
        bool any = false;
        for (; ring < op.end; ring++) {
            if (boxes_[ring].bottom <= top || boxes_[ring].top >= bottom) continue;
            any = true;
            Fix a = pts_[ends[ring] - 1];
            for (uint32_t i = ring > 0 ? ends[ring - 1] : 0; i < ends[ring]; i++) {
                const Fix b = pts_[i];
                r.edge(a, b);
                a = b;
            }
        }
        if (any) r.fill(op.color, op.alpha, pixels);
    }
}

}  // namespace minimap
