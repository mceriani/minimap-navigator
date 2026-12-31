#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

#include "minimap/bytes.h"
#include "minimap/font.h"

/** I messaggi tra app e display, come li descrive firmware/PROTOCOLLO.md. Le funzioni [read] danno false se il contenuto non torna. */
namespace minimap {

constexpr uint8_t kMajor = 1, kMinor = 0;

enum class Type : uint8_t {
    Hello = 0x01, Style = 0x02, Symbol = 0x03, Scene = 0x04, Piece = 0x05, Pose = 0x10, Group = 0x11, Result = 0x12, Turn = 0x13,
    UpdateBegin = 0x20, UpdateBlock = 0x21, UpdateEnd = 0x22, UpdateCancel = 0x23,
    DeviceHello = 0x81, Missing = 0x82, Received = 0x83, Touch = 0x84, Shown = 0x85, Lost = 0x86, Status = 0x87, Update = 0xA0,
};

/** Un punto della mappa in unità di Web Mercator, 2^32 per il giro del mondo. */
struct World {
    uint32_t x, y;
};

struct Color {
    uint32_t rgb;
    uint8_t alpha;
};

struct Hello {
    uint8_t major, minor;
    uint32_t session;
    uint16_t delayMs;
    std::string app;
};
bool read(Reader& r, Hello& m);

struct StylePass {
    enum Kind : uint8_t { Fill, Line, Veil, Symbols, Labels };
    enum Option : uint8_t { Caps = 1, Join = 6, Ahead = 8, Yields = 16, Dashed = 32 };
    uint8_t cls, kind, options;
    Color color;
    /** In 1/16, contati da 8. */
    uint8_t minZoom, maxZoom;
    uint8_t table = 0;
    /** Simboli: 1/256 della loro grandezza. Scritte: altezza in 1/16 di dp. */
    uint16_t size = 0;
    uint32_t halo = 0;
    uint8_t haloWidth = 0, face = 0;
};
struct Style {
    uint64_t hash;
    /** In 1/256. */
    uint16_t pixelsPerDp;
    uint32_t background;
    /** Quarti di pixel. */
    int16_t carX, carY;
    uint16_t carSymbol;
    /** In 1/256 di dp, agli zoom da 12 a 18. */
    std::vector<std::array<uint16_t, 7>> tables;
    std::vector<StylePass> passes;
};
bool read(Reader& r, Style& m);

struct SymbolPart {
    enum Kind : uint8_t { Area, Line, Letter };
    enum Option : uint8_t { Caps = 1, Tinted = 2 };
    uint8_t kind, options;
    Color color;
    /** Spessore della linea o altezza della lettera; come i punti, in 1/1024 del lato. */
    uint16_t size = 0;
    uint8_t face = 0;
    std::string text;
    std::vector<Pt> pts;
    std::vector<uint32_t> ends;
};
struct Symbol {
    uint16_t number;
    /** 1/16 di dp. */
    uint16_t side;
    std::vector<SymbolPart> parts;
};
bool read(Reader& r, Symbol& m);

struct SceneMessage {
    struct Entry {
        uint64_t hash;
        bool needed;
    };
    uint16_t number, zoom, route;
    uint64_t style;
    World centre;
    uint32_t radiusDm;
    std::vector<Entry> pieces;
};
bool read(Reader& r, SceneMessage& m);

/** Un pezzo di mappa ancora impacchettato: [content] è già decompresso e ha il nome giusto. */
struct Piece {
    uint64_t hash;
    Bytes content;
};
bool read(Reader& r, Piece& m, size_t longest);

/** Quello che c'è in un pezzo. I punti sono spostamenti da [Piece] origine, in unità del mondo. */
struct PieceShape {
    enum Kind : uint8_t { Line, Area, Point, Measured, Ribbon, Label, Tall };
    uint8_t cls, kind;
    std::vector<Fix> pts;
    std::vector<uint32_t> ends;
    /** Linea misurata: dm dall'inizio del percorso. Nastro: larghezze a sinistra e a destra, alternate, in dm. */
    std::vector<int32_t> along;
    uint16_t symbol = 0;
    uint8_t angle = 0, priority = 0;
    std::string text;
    uint32_t heightDm = 0;
};
/** Chiama [use] per ogni forma. Lo stesso oggetto si riusa: chi lo vuole tenere lo copia. */
template <typename Use> bool eachShape(const Bytes& content, World& origin, Use use);

struct Pose {
    enum Flag : uint8_t { Valid = 1, Estimated = 2, Simulated = 4, Paused = 8 };
    uint8_t flags;
    uint32_t atMs;
    World at;
    uint16_t heading, zoom, speed, route;
    uint32_t doneDm, colouredDm;
    uint8_t pitch;
    uint16_t scene, groups;
    uint8_t brightness;
};
bool read(Reader& r, Pose& m);

struct Element {
    enum Kind : uint8_t { Box, Text, Symbol, Line, Arc, Touch, Free };
    uint8_t kind;
    /** Quarti di pixel. Riquadro e zone: x, y, larghezza, altezza. Testo e simbolo: x, y. Arco: x, y, raggio. */
    int16_t x = 0, y = 0, w = 0, h = 0;
    /** Raggio degli angoli, altezza del testo, lato del simbolo, spessore di linee e archi. */
    int16_t size = 0;
    int16_t start = 0, sweep = 0;
    /** Allineamento del testo, opzioni di linee e archi, azione delle zone. */
    uint8_t mode = 0;
    uint8_t face = 0;
    int16_t border = 0;
    Color color{}, borderColor{};
    uint16_t symbol = 0, angle = 0;
    uint32_t token = 0;
    std::string text;
    std::vector<Pt> pts;
};
struct Group {
    enum Option : uint8_t { Guidance = 1 };
    uint8_t number, options;
    uint16_t lifeDs;
    uint32_t untilDm;
    uint16_t route;
    std::vector<Element> elements;
};
bool read(Reader& r, Group& m);

struct TouchResult {
    enum Outcome : uint8_t { Done, Refused, Expired };
    uint16_t number;
    uint8_t outcome;
};
bool read(Reader& r, TouchResult& m);

struct UpdateBegin {
    uint8_t part;
    uint32_t size;
    std::array<uint8_t, 32> sha256;
    std::string version;
};
bool read(Reader& r, UpdateBegin& m);

// --- Dal display

struct DeviceHello {
    uint32_t boot, capabilities;
    uint16_t width, height, window;
    uint32_t pieceMemory;
    uint16_t longestPiece, chipRevision;
    std::string p4, c6;
};
struct Status {
    uint16_t scene;
    uint8_t framesPerSecond;
    int8_t celsius;
    uint32_t freeKb;
    uint16_t errors;
    uint32_t seconds;
    /** Quarti di giro dell'immagine in senso orario, da 0 a 3. */
    uint8_t turn = 0;
};
/**
 * Il verso dell'immagine come lo dicono i messaggi e gli appunti: 0 dritta, 1 mezzo giro, 2 un quarto in senso orario, 3 un quarto in senso antiorario. I primi due
 * sono quelli che c'erano quando si girava solo di mezzo giro. La stessa funzione va dai quarti di giro al verso e dal verso ai quarti.
 */
constexpr uint8_t verse(uint8_t quarters) { return quarters == 1 ? 2 : quarters == 2 ? 1 : quarters & 3; }
/** Quello che questo firmware sa fare, da dire nel [DeviceHello]: nastri, aggiornamento del P4, quattro versi. */
constexpr uint32_t kCapabilities = 0b101100;
enum class LostReason : uint8_t { Gap = 1, TooLong, Crc, Content, Groups, Scene, Memory, Unknown };

/** I messaggi pronti, con il tipo davanti e senza CRC. */
Bytes write(const DeviceHello& m);
Bytes write(const Status& m);
Bytes writeMissing(uint16_t scene, const std::vector<bool>& missing);
Bytes writeReceived(uint32_t position);
Bytes writeTouch(uint16_t number, uint8_t action, uint32_t token);
Bytes writeShown(uint16_t scene);
Bytes writeLost(uint8_t channel, LostReason reason);
Bytes writeUpdate(uint8_t part, uint8_t state, uint32_t written, uint8_t error);

// --- eachShape

namespace detail {
bool readShape(Reader& r, uint8_t kind, int step, Fix& at, PieceShape& s);
}

template <typename Use>
bool eachShape(const Bytes& content, World& origin, Use use) {
    Reader r(content);
    origin.x = r.u32();
    origin.y = r.u32();
    PieceShape s;
    while (!r.bad() && r.left() > 0) {
        Reader block = r.part(r.varint());
        s.cls = block.u8();
        s.kind = block.u8();
        const int step = block.u8();
        if (block.bad()) return false;
        if (s.kind > PieceShape::Tall) continue;
        if (step > 16) return false;
        Fix at = {0, 0};
        for (uint32_t n = block.count(1); n > 0; n--) {
            if (!detail::readShape(block, s.kind, step, at, s)) return false;
            use(static_cast<const PieceShape&>(s));
        }
        if (block.bad()) return false;
    }
    return !r.bad();
}

}  // namespace minimap
