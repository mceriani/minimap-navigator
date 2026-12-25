#pragma once

#include <cstdint>
#include <string>

#include "minimap/outline.h"

namespace minimap {

/** Un carattere come contorni: le lettere sono nitide a ogni grandezza e non serve un'immagine per ognuna. */
struct Font {
    struct Glyph {
        uint16_t code, width;
        uint32_t at;
    };
    const Glyph* glyphs;
    int count;
    const int16_t* data;
};

/** Normale, medio e grassetto. */
enum class Face : uint8_t { Regular, Medium, Bold };
extern const Font kFonts[3];

/** Quanto è largo [text] (UTF-8) scritto alto [size] pixel. Un segno che non c'è vale come lo spazio. */
float textWidth(const std::string& text, Face face, float size);

/** Scrive [text] con l'inizio della base in [at]. [narrow]: quanto stringerlo in orizzontale. [grow]: ingrossa ogni lettera di tanto, per il bordo. */
void addText(Rings& out, const std::string& text, Face face, float size, Pt at, float narrow = 1.0f, float grow = 0.0f);

/** [text] in non più di [room] pixel: prima si stringe fino all'80%, poi si accorcia con i puntini. */
struct Fitted {
    std::string text;
    float narrow, width;
};
Fitted fitText(const std::string& text, Face face, float size, float room);

}  // namespace minimap
