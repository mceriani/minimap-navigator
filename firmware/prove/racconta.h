#pragma once

#include <cstdarg>
#include <cstdio>
#include <string>

#include "minimap/messages.h"

/** Scrive a parole che cosa c'è in un messaggio, per confrontarlo con quello che l'app voleva dire. */
namespace racconta {

using namespace minimap;

__attribute__((format(printf, 1, 2))) inline std::string f(const char* format, ...) {
    char b[1024];
    va_list a;
    va_start(a, format);
    vsnprintf(b, sizeof b, format, a);
    va_end(a);
    return b;
}

inline std::string color(Color c) { return f("#%06x/%d", c.rgb, c.alpha); }
inline std::string flags(uint32_t v, std::initializer_list<const char*> names) {
    std::string s;
    int i = 0;
    for (const char* n : names) if (v >> i++ & 1) s += std::string(" ") + n;
    return s;
}

inline std::string tell(const Bytes& m) {
    if (m.empty()) return "vuoto";
    Reader r(m.data() + 1, m.size() - 1);
    const char* const broken = "rotto";
    switch (static_cast<Type>(m[0])) {
        case Type::Hello: {
            Hello x;
            if (!read(r, x)) return broken;
            return f("SALUTO %d.%d sessione %u ritardo %d app '%s'", x.major, x.minor, x.session, x.delayMs, x.app.c_str());
        }
        case Type::Style: {
            Style x;
            if (!read(r, x)) return broken;
            std::string s = f("STILE %016llx pixel/dp %.4f sfondo #%06x auto %g,%g simbolo %d", static_cast<unsigned long long>(x.hash), x.pixelsPerDp / 256.0, x.background, x.carX / 4.0,
                              x.carY / 4.0, x.carSymbol);
            for (const auto& t : x.tables) {
                s += " | tabella";
                for (const uint16_t w : t) s += f(" %g", w / 256.0);
            }
            static const char* const kinds[] = {"riempi", "traccia", "velo", "simboli", "scritte"};
            static const char* const joins[] = {"tondi", "punta", "tagliati", "?"};
            for (const StylePass& p : x.passes) {
                s += f(" | classe %d %s %s da zoom %g", p.cls, kinds[p.kind], color(p.color).c_str(), 8 + p.minZoom / 16.0);
                if (p.kind == StylePass::Line) s += f(" tabella %d angoli %s%s", p.table, joins[p.options >> 1 & 3], p.options & 1 ? " estremi tondi" : "");
                if (p.kind == StylePass::Symbols) s += f(" grande %g", p.size / 256.0);
                if (p.kind == StylePass::Labels) s += f(" alte %g bordo #%06x %g carattere %d", p.size / 16.0, p.halo, p.haloWidth / 16.0, p.face);
                if (p.options & StylePass::Ahead) s += " solo davanti";
                if (p.options & StylePass::Yields) s += " cede";
                if (p.options & StylePass::Dashed) s += " tratteggio";
            }
            return s;
        }
        case Type::Symbol: {
            Symbol x;
            if (!read(r, x)) return broken;
            std::string s = f("SIMBOLO %d lato %g", x.number, x.side / 16.0);
            for (const SymbolPart& p : x.parts) {
                static const char* const kinds[] = {"area", "linea", "lettera"};
                s += f(" | %s %s%s", kinds[p.kind], color(p.color).c_str(), flags(p.options, {"tonda", "tinta"}).c_str());
                if (p.kind != SymbolPart::Area) s += f(" %.3f", p.size / 1024.0);
                if (p.kind == SymbolPart::Letter) s += f(" carattere %d '%s'", p.face, p.text.c_str());
                size_t i = 0;
                for (const uint32_t e : p.ends) {
                    s += " (";
                    for (; i < e; i++) s += f("%.3f,%.3f;", static_cast<double>(p.pts[i].x), static_cast<double>(p.pts[i].y));
                    s += ")";
                }
            }
            return s;
        }
        case Type::Scene: {
            SceneMessage x;
            if (!read(r, x)) return broken;
            std::string s = f("SCENA %d zoom %.3f percorso %d stile %016llx centro %u,%u raggio %.1f", x.number, x.zoom / 2048.0, x.route, static_cast<unsigned long long>(x.style), x.centre.x,
                              x.centre.y, x.radiusDm / 10.0);
            for (const auto& e : x.pieces) s += f(" %016llx%s", static_cast<unsigned long long>(e.hash), e.needed ? "!" : "");
            return s;
        }
        case Type::Piece: {
            Piece x;
            if (!read(r, x, 65535)) return broken;
            World o{};
            std::string s;
            const bool good = eachShape(x.content, o, [&](const PieceShape& p) {
                static const char* const kinds[] = {"linea", "area", "simbolo", "misurata", "nastro", "scritta", "alta"};
                s += f(" | classe %d %s", p.cls, kinds[p.kind]);
                if (p.kind == PieceShape::Point) s += f(" %d angolo %.1f priorità %d", p.symbol, p.angle * 360 / 256.0, p.priority);
                if (p.kind == PieceShape::Label) s += f(" '%s' priorità %d", p.text.c_str(), p.priority);
                if (p.kind == PieceShape::Tall) s += f(" %.1f m", p.heightDm / 10.0);
                size_t i = 0;
                for (const uint32_t e : p.ends) {
                    s += " (";
                    for (; i < e; i++) {
                        s += f("%d,%d", p.pts[i].x, p.pts[i].y);
                        if (p.kind == PieceShape::Measured) s += f("@%.1f", p.along[i] / 10.0);
                        if (p.kind == PieceShape::Ribbon) s += f("<%.1f>%.1f", p.along[2 * i] / 10.0, p.along[2 * i + 1] / 10.0);
                        s += ";";
                    }
                    s += ")";
                }
            });
            if (!good) return broken;
            return f("PEZZO %016llx origine %u,%u", static_cast<unsigned long long>(x.hash), o.x, o.y) + s;
        }
        case Type::Pose: {
            Pose x;
            if (!read(r, x)) return broken;
            return f("POSIZIONE%s t %u in %u,%u direzione %.2f zoom %.3f velocità %.2f percorso %d fatti %.1f colorata %.1f inclinata %d scena %d interfaccia %04x luce %d",
                     flags(x.flags, {"valida", "stimata", "simulata", "ferma"}).c_str(), x.atMs, x.at.x, x.at.y, x.heading * 360 / 65536.0, x.zoom / 2048.0, x.speed / 100.0, x.route,
                     x.doneDm / 10.0, x.colouredDm / 10.0, x.pitch, x.scene, x.groups, x.brightness);
        }
        case Type::Group: {
            Group x;
            if (!read(r, x)) return broken;
            std::string s = f("GRUPPO %d%s durata %.1f fino a %.1f percorso %d", x.number, flags(x.options, {"guida"}).c_str(), x.lifeDs / 10.0, x.untilDm / 10.0, x.route);
            const auto q = [](int v) { return v / 4.0; };
            for (const Element& e : x.elements) switch (e.kind) {
                case Element::Box:
                    s += f(" | riquadro %g,%g %gx%g raggio %g %s bordo %g %s", q(e.x), q(e.y), q(e.w), q(e.h), q(e.size), color(e.color).c_str(), q(e.border), color(e.borderColor).c_str());
                    break;
                case Element::Text:
                    s += f(" | testo %g,%g lato %d carattere %d alto %g largo %g %s bordo %g %s '%s'", q(e.x), q(e.y), e.mode, e.face, q(e.size), q(e.w), color(e.color).c_str(), q(e.border),
                           color(e.borderColor).c_str(), e.text.c_str());
                    break;
                case Element::Symbol:
                    s += f(" | simbolo %d %g,%g grande %g angolo %.2f %s", e.symbol, q(e.x), q(e.y), q(e.size), e.angle * 360 / 65536.0, color(e.color).c_str());
                    break;
                case Element::Line:
                    s += f(" | linea %g%s %s", q(e.size), e.mode & 1 ? " tonda" : "", color(e.color).c_str());
                    for (const Pt& p : e.pts) s += f(" %g,%g", static_cast<double>(p.x), static_cast<double>(p.y));
                    break;
                case Element::Arc:
                    s += f(" | arco %g,%g raggio %g da %g per %g spesso %g%s %s", q(e.x), q(e.y), q(e.w), e.start / 64.0, e.sweep / 64.0, q(e.size), e.mode & 1 ? " tondo" : "",
                           color(e.color).c_str());
                    break;
                case Element::Touch: s += f(" | tasto %g,%g %gx%g azione %d gettone %u", q(e.x), q(e.y), q(e.w), q(e.h), e.mode, e.token); break;
                default: s += f(" | libera %g,%g %gx%g", q(e.x), q(e.y), q(e.w), q(e.h));
            }
            return s;
        }
        case Type::Result: {
            TouchResult x;
            if (!read(r, x)) return broken;
            return f("ESITO %d %d", x.number, x.outcome);
        }
        case Type::Turn:
            return f("VERSO %d", r.u8());
        case Type::UpdateBegin: {
            UpdateBegin x;
            if (!read(r, x)) return broken;
            return f("FIRMWARE INIZIO parte %d lungo %u sha %02x..%02x versione '%s'", x.part, x.size, x.sha256[0], x.sha256[31], x.version.c_str());
        }
        case Type::UpdateBlock: {
            const uint32_t at = r.u32();
            return f("FIRMWARE BLOCCO %u lungo %zu", at, r.left());
        }
        case Type::UpdateEnd: return "FIRMWARE FINE";
        case Type::UpdateCancel: return "FIRMWARE ANNULLA";
        default: return f("sconosciuto %02x", m[0]);
    }
}

}  // namespace racconta
