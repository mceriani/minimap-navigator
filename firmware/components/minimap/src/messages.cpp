#include "minimap/messages.h"

#include <algorithm>

namespace minimap {

namespace {

Color color(Reader& r) {
    const uint32_t rgb = r.rgb();
    return {rgb, r.u8()};
}

/** Un punto, come differenza da quello prima. La somma gira come tutti i numeri del protocollo: un messaggio rotto non deve far danni. */
Fix point(Reader& r, int step, Fix& at) {
    at.x = static_cast<int32_t>(static_cast<uint32_t>(at.x) + (static_cast<uint32_t>(r.svarint()) << step));
    at.y = static_cast<int32_t>(static_cast<uint32_t>(at.y) + (static_cast<uint32_t>(r.svarint()) << step));
    return at;
}

void points(Reader& r, int step, Fix& at, std::vector<Fix>& out) {
    for (uint32_t n = r.count(2); n > 0; n--) out.push_back(point(r, step, at));
}

void rings(Reader& r, int step, Fix& at, PieceShape& s) {
    for (uint32_t n = r.count(1); n > 0; n--) {
        points(r, step, at, s.pts);
        s.ends.push_back(static_cast<uint32_t>(s.pts.size()));
    }
}

}  // namespace

bool read(Reader& r, Hello& m) {
    m.major = r.u8();
    m.minor = r.u8();
    m.session = r.u32();
    m.delayMs = r.u16();
    m.app = r.text();
    return !r.bad();
}

bool read(Reader& r, Style& m) {
    m.hash = r.u64();
    m.pixelsPerDp = r.u16();
    m.background = r.rgb();
    m.carX = r.i16();
    m.carY = r.i16();
    m.carSymbol = r.u16();
    m.tables.clear();
    m.passes.clear();
    const int tables = r.u8();
    const size_t length = r.u8();
    if (length < 14 && tables > 0) return false;
    for (int i = 0; i < tables && !r.bad(); i++) {
        Reader t = r.part(length);
        std::array<uint16_t, 7> w;
        for (uint16_t& v : w) v = t.u16();
        m.tables.push_back(w);
    }
    for (int n = r.u16(); n > 0 && !r.bad(); n--) {
        Reader e = r.part(r.u8());
        StylePass p;
        p.cls = e.u8();
        p.kind = e.u8();
        p.options = e.u8();
        p.color = color(e);
        p.minZoom = e.u8();
        p.maxZoom = e.u8();
        if (p.kind == StylePass::Line) {
            p.table = e.u8();
            if (p.table >= m.tables.size()) return false;
        } else if (p.kind == StylePass::Symbols) {
            p.size = e.u16();
        } else if (p.kind == StylePass::Labels) {
            p.size = e.u16();
            p.halo = e.rgb();
            p.haloWidth = e.u8();
            p.face = std::min<uint8_t>(e.u8(), 2);
        } else if (p.kind > StylePass::Labels) {
            continue;
        }
        if (e.bad()) return false;
        m.passes.push_back(p);
    }
    return !r.bad() && m.pixelsPerDp > 0;
}

bool read(Reader& r, Symbol& m) {
    m.number = r.u16();
    m.side = r.u16();
    m.parts.clear();
    for (int n = r.u8(); n > 0 && !r.bad(); n--) {
        Reader e = r.part(r.varint());
        SymbolPart p;
        p.kind = e.u8();
        p.color = color(e);
        p.options = e.u8();
        if (p.kind > SymbolPart::Letter) continue;
        Fix at = {0, 0};
        std::vector<Fix> pts;
        if (p.kind == SymbolPart::Area) {
            for (uint32_t k = e.count(1); k > 0; k--) {
                points(e, 0, at, pts);
                p.ends.push_back(static_cast<uint32_t>(pts.size()));
            }
        } else {
            p.size = e.u16();
            if (p.kind == SymbolPart::Line) {
                points(e, 0, at, pts);
            } else {
                at.x = e.i16();
                at.y = e.i16();
                pts.push_back(at);
                p.face = std::min<uint8_t>(e.u8(), 2);
                p.text = e.text();
            }
            p.ends.push_back(static_cast<uint32_t>(pts.size()));
        }
        if (e.bad()) return false;
        for (const Fix& q : pts) p.pts.push_back({static_cast<float>(q.x) / 1024, static_cast<float>(q.y) / 1024});
        m.parts.push_back(std::move(p));
    }
    return !r.bad();
}

bool read(Reader& r, SceneMessage& m) {
    m.number = r.u16();
    m.zoom = r.u16();
    m.route = r.u16();
    m.style = r.u64();
    m.centre.x = r.u32();
    m.centre.y = r.u32();
    m.radiusDm = r.u32();
    m.pieces.clear();
    const uint32_t n = r.u16();
    const size_t length = r.u8();
    if (m.number == 0 || length < 9 || !r.fits(n, length)) return false;
    for (uint32_t i = 0; i < n; i++) {
        Reader e = r.part(length);
        const uint64_t hash = e.u64();
        m.pieces.push_back({hash, e.u8() == 0});
    }
    return !r.bad();
}

bool read(Reader& r, Piece& m, size_t longest) {
    m.hash = r.u64();
    const int packed = r.u8();
    const size_t size = r.u16();
    if (r.bad() || packed > 1 || size > longest) return false;
    const size_t left = r.left();
    const uint8_t* p = r.take(left);
    if (packed == 1) {
        if (!inflate(p, left, size, m.content)) return false;
    } else {
        if (left != size) return false;
        m.content.assign(p, p + left);
    }
    return fnv64(m.content.data(), m.content.size()) == m.hash;
}

namespace detail {

bool readShape(Reader& r, uint8_t kind, int step, Fix& at, PieceShape& s) {
    s.pts.clear();
    s.ends.clear();
    s.along.clear();
    s.text.clear();
    switch (kind) {
        case PieceShape::Line:
            points(r, step, at, s.pts);
            break;
        case PieceShape::Tall:
            s.heightDm = r.varint();
            [[fallthrough]];
        case PieceShape::Area:
            rings(r, step, at, s);
            return !r.bad();
        case PieceShape::Point:
            s.pts.push_back(point(r, step, at));
            s.symbol = r.u16();
            s.angle = r.u8();
            s.priority = r.u8();
            break;
        case PieceShape::Measured: {
            uint32_t dm = 0;
            for (uint32_t n = r.count(3); n > 0; n--) {
                s.pts.push_back(point(r, step, at));
                dm += static_cast<uint32_t>(r.svarint());
                s.along.push_back(static_cast<int32_t>(dm));
            }
            break;
        }
        case PieceShape::Ribbon:
            for (uint32_t n = r.count(4); n > 0; n--) {
                s.pts.push_back(point(r, step, at));
                s.along.push_back(static_cast<int32_t>(std::min<uint32_t>(r.varint(), 10000)));
                s.along.push_back(static_cast<int32_t>(std::min<uint32_t>(r.varint(), 10000)));
            }
            break;
        case PieceShape::Label:
            s.pts.push_back(point(r, step, at));
            s.priority = r.u8();
            s.text = r.text();
            break;
        default:
            return false;
    }
    s.ends.push_back(static_cast<uint32_t>(s.pts.size()));
    return !r.bad();
}

}  // namespace detail

bool read(Reader& r, Pose& m) {
    m.flags = r.u8();
    m.atMs = r.u32();
    m.at.x = r.u32();
    m.at.y = r.u32();
    m.heading = r.u16();
    m.zoom = r.u16();
    m.speed = r.u16();
    m.route = r.u16();
    m.doneDm = r.u32();
    m.colouredDm = r.u32();
    m.pitch = r.u8();
    m.scene = r.u16();
    m.groups = r.u16();
    m.brightness = r.u8();
    return !r.bad();
}

bool read(Reader& r, Group& m) {
    m.number = r.u8();
    m.options = r.u8();
    m.lifeDs = r.u16();
    m.untilDm = r.u32();
    m.route = r.u16();
    m.elements.clear();
    for (int n = r.u8(); n > 0 && !r.bad(); n--) {
        Reader e = r.part(r.varint());
        Element q;
        q.kind = e.u8();
        if (q.kind > Element::Free) continue;
        if (q.kind == Element::Symbol) q.symbol = e.u16();
        if (q.kind != Element::Line) {
            q.x = e.i16();
            q.y = e.i16();
        }
        switch (q.kind) {
            case Element::Box:
                q.w = e.i16();
                q.h = e.i16();
                q.size = e.i16();
                q.color = color(e);
                q.border = e.i16();
                q.borderColor = color(e);
                break;
            case Element::Text:
                q.mode = e.u8();
                q.face = std::min<uint8_t>(e.u8(), 2);
                q.size = e.i16();
                q.w = e.i16();
                q.color = color(e);
                q.border = e.i16();
                q.borderColor = color(e);
                q.text = e.text();
                break;
            case Element::Symbol:
                q.size = e.i16();
                q.angle = e.u16();
                q.color = color(e);
                break;
            case Element::Line:
                q.size = e.i16();
                q.mode = e.u8();
                q.color = color(e);
                for (int k = e.u8(); k > 0 && !e.bad(); k--) {
                    const float x = e.i16();
                    q.pts.push_back({x / 4, static_cast<float>(e.i16()) / 4});
                }
                break;
            case Element::Arc:
                q.w = e.i16();
                q.start = e.i16();
                q.sweep = e.i16();
                q.size = e.i16();
                q.mode = e.u8();
                q.color = color(e);
                break;
            default:
                q.w = e.i16();
                q.h = e.i16();
                if (q.kind == Element::Touch) {
                    q.mode = e.u8();
                    q.token = e.u32();
                }
        }
        if (e.bad()) return false;
        m.elements.push_back(std::move(q));
    }
    return !r.bad();
}

bool read(Reader& r, TouchResult& m) {
    m.number = r.u16();
    m.outcome = r.u8();
    return !r.bad();
}

bool read(Reader& r, UpdateBegin& m) {
    m.part = r.u8();
    m.size = r.u32();
    for (uint8_t& b : m.sha256) b = r.u8();
    m.version = r.text();
    return !r.bad();
}

namespace {
Writer start(Type t) {
    Writer w;
    w.u8(static_cast<uint8_t>(t));
    return w;
}
}  // namespace

Bytes write(const DeviceHello& m) {
    return start(Type::DeviceHello).u8(kMajor).u8(kMinor).u32(m.boot).u32(m.capabilities).u16(m.width).u16(m.height).u16(m.window).u32(m.pieceMemory)
        .u16(m.longestPiece).u16(m.chipRevision).text(m.p4).text(m.c6).out;
}

Bytes write(const Status& m) {
    return start(Type::Status).u16(m.scene).u8(m.framesPerSecond).u8(static_cast<uint8_t>(m.celsius)).u32(m.freeKb).u16(m.errors).u32(m.seconds).u8(verse(m.turn)).out;
}

Bytes writeMissing(uint16_t scene, const std::vector<bool>& missing) {
    Writer w = start(Type::Missing);
    w.u16(scene).u16(static_cast<uint32_t>(missing.size()));
    for (size_t i = 0; i < missing.size(); i += 8) {
        uint32_t b = 0;
        for (size_t k = 0; k < 8 && i + k < missing.size(); k++) b |= static_cast<uint32_t>(missing[i + k]) << k;
        w.u8(b);
    }
    return w.out;
}

Bytes writeReceived(uint32_t position) { return start(Type::Received).u32(position).out; }
Bytes writeTouch(uint16_t number, uint8_t action, uint32_t token) { return start(Type::Touch).u16(number).u8(action).u32(token).out; }
Bytes writeShown(uint16_t scene) { return start(Type::Shown).u16(scene).out; }
Bytes writeLost(uint8_t channel, LostReason reason) { return start(Type::Lost).u8(channel).u8(static_cast<uint8_t>(reason)).out; }
Bytes writeUpdate(uint8_t part, uint8_t state, uint32_t written, uint8_t error) {
    return start(Type::Update).u8(part).u8(state).u32(written).u8(error).out;
}

}  // namespace minimap
