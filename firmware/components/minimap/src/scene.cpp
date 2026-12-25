#include "minimap/scene.h"

#include <algorithm>
#include <cmath>

#include "minimap/playback.h"

namespace minimap {

namespace {

uint32_t mixKey(uint32_t h, uint32_t v) { return (h ^ v) * 0x01000193u; }

}  // namespace

float widthAt(const std::array<uint16_t, 7>& table, float zoom) {
    const float z = std::clamp(zoom - 12, 0.0f, 6.0f);
    const int i = std::min(5, static_cast<int>(z));
    const float a = table[i], b = table[i + 1];
    return (a + (b - a) * (z - static_cast<float>(i))) / 256;
}

std::shared_ptr<const MapScene> prepare(std::shared_ptr<const SceneParts> parts, World centre, Sheet& sheet, Raster& raster, int rows, const std::atomic<bool>& stop) {
    auto out = std::make_shared<MapScene>();
    MapScene& m = *out;
    const Style& style = *parts->style;
    m.centre = centre;
    m.zoom = static_cast<float>(parts->scene.zoom) / 2048;
    const float ppdp = static_cast<float>(style.pixelsPerDp) / 256;
    // Allo zoom 0 il mondo è largo 512 dp.
    m.pixelsPerUnit = 512 * ppdp * std::exp2(m.zoom - 32);
    m.sheet = &sheet;

    // Le forme, in pixel dal centro del foglio. Quelle che non lo toccano non servono.
    std::vector<Shape> shapes;
    std::vector<std::vector<uint16_t>> routes(256);
    struct Found {
        uint8_t cls;
        MapScene::Sign sign;
    };
    std::vector<Found> signs;
    const float half = static_cast<float>(sheet.side()) / 2, far = half + 64;
    const float pixelsPerDm = m.pixelsPerUnit * unitsPerMeter(centre) / 10;
    std::vector<Pt> pts;
    const auto add = [&](const Piece& piece, bool lent) {
        World origin{};
        // I pezzi si controllano quando arrivano: qui sono buoni.
        eachShape(piece.content, origin, [&](const PieceShape& s) {
            // Dalla scena di prima solo le forme: icone e nomi si vedrebbero due volte.
            if (lent && s.kind != PieceShape::Area && s.kind != PieceShape::Tall && s.kind != PieceShape::Line) return;
            const Pt o = m.place(origin);
            pts.clear();
            float x0 = kFar, y0 = kFar, x1 = -kFar, y1 = -kFar;
            for (const Fix q : s.pts) {
                const Pt p = {o.x + static_cast<float>(q.x) * m.pixelsPerUnit, o.y + static_cast<float>(q.y) * m.pixelsPerUnit};
                pts.push_back(p);
                x0 = std::min(x0, p.x);
                y0 = std::min(y0, p.y);
                x1 = std::max(x1, p.x);
                y1 = std::max(y1, p.y);
            }
            if (pts.empty() || x1 < -far || x0 > far || y1 < -far || y0 > far) return;
            switch (s.kind) {
                case PieceShape::Line: shapes.push_back({s.cls, Shape::Line, pts, s.ends}); break;
                case PieceShape::Area:
                case PieceShape::Tall: shapes.push_back({s.cls, Shape::Area, pts, s.ends}); break;
                case PieceShape::Ribbon: {
                    std::vector<float> left, right;
                    for (size_t i = 0; i < pts.size(); i++) {
                        left.push_back(static_cast<float>(s.along[2 * i]) * pixelsPerDm);
                        right.push_back(static_cast<float>(s.along[2 * i + 1]) * pixelsPerDm);
                    }
                    Rings r;
                    addRibbon(r, pts.data(), left.data(), right.data(), static_cast<int>(pts.size()));
                    if (!r.pts.empty()) shapes.push_back({s.cls, Shape::Ribbon, r.pts, r.ends});
                    break;
                }
                case PieceShape::Measured:
                    if (pts.size() < 2 || m.route.size() >= 0xFFFF) break;
                    routes[s.cls].push_back(static_cast<uint16_t>(m.route.size()));
                    m.route.push_back({pts, s.along});
                    break;
                default: {
                    const World world = {origin.x + static_cast<uint32_t>(s.pts[0].x), origin.y + static_cast<uint32_t>(s.pts[0].y)};
                    MapScene::Sign g{pts[0], s.priority, 0, 0, world, s.symbol, static_cast<float>(s.angle) * (6.2831853f / 256), s.text, nullptr};
                    g.what = mixKey(0x811c9dc5u, s.symbol);
                    for (const char c : s.text) g.what = mixKey(g.what, static_cast<uint8_t>(c));
                    g.key = mixKey(mixKey(g.what, world.x), world.y);
                    signs.push_back({s.cls, std::move(g)});
                }
            }
        });
    };
    for (const auto* list : {&parts->lent, &parts->pieces}) {
        for (const auto& piece : *list) {
            if (stop) return nullptr;
            add(*piece, list == &parts->lent);
        }
    }

    // In ordine di percorso, così il disegno li unisce in una linea sola.
    for (auto& r : routes) std::stable_sort(r.begin(), r.end(), [&](uint16_t i, uint16_t k) { return m.route[i].along.front() < m.route[k].along.front(); });

    // I passaggi: sul foglio quelli prima del primo che cambia a ogni fotogramma, gli altri sopra.
    std::vector<Pass> below;
    std::vector<std::vector<const Shape*>> byClass(256);
    for (const Shape& s : shapes) byClass[s.cls].push_back(&s);
    bool moving = false;
    for (const StylePass& p : style.passes) {
        const float from = 8 + static_cast<float>(p.minZoom) / 16, to = p.maxZoom == 255 ? 99 : 8 + static_cast<float>(p.maxZoom) / 16;
        if (m.zoom < from || m.zoom >= to || p.color.alpha == 0) continue;
        if (p.kind == StylePass::Symbols || p.kind == StylePass::Labels) {
            for (const Found& f : signs) {
                if (f.cls != p.cls || f.sign.text.empty() != (p.kind == StylePass::Symbols)) continue;
                m.signs.push_back(f.sign);
                m.signs.back().pass = &p;
            }
            continue;
        }
        Pass q{p.cls, static_cast<Pass::Kind>(p.kind), p.color.rgb, p.color.alpha, 0, (p.options & StylePass::Caps) != 0, static_cast<Join>(std::min(2, p.options >> 1 & 3))};
        if (p.kind == StylePass::Line) q.width = widthAt(style.tables[p.table], m.zoom) * ppdp;
        if ((p.options & (StylePass::Ahead | StylePass::Yields)) != 0) moving = true;
        if (!moving) {
            below.push_back(q);
            continue;
        }
        MapScene::Over over{q, (p.options & StylePass::Ahead) != 0, (p.options & StylePass::Yields) != 0, {}, {}};
        if (p.kind != StylePass::Veil) {
            for (const Shape* s : byClass[p.cls]) over.shapes.push_back(*s);
            if (p.kind == StylePass::Line) over.route = routes[p.cls];
            if (over.shapes.empty() && over.route.empty()) continue;
        }
        m.over.push_back(std::move(over));
    }
    std::stable_sort(m.signs.begin(), m.signs.end(), [](const MapScene::Sign& a, const MapScene::Sign& b) { return a.priority < b.priority; });
    if (stop) return nullptr;

    Drawing d;
    d.build(style.background, below, shapes);
    shapes.clear();
    if (stop) return nullptr;
    Frame f;
    f.place(d, {{0, 0}, {half, half}, 0, 1}, sheet.side(), sheet.side());
    for (int y = 0; y < sheet.side(); y += rows) {
        if (stop) return nullptr;
        raster.strip(y, std::min(rows, sheet.side() - y));
        raster.clear(d.background(), sheet.row(y));
        f.draw(raster, sheet.row(y));
    }
    sheet.finish();
    m.parts = std::move(parts);
    return out;
}

}  // namespace minimap
