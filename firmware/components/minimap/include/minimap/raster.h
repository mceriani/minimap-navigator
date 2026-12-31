#pragma once

#include <cstdint>

#include "minimap/memory.h"

namespace minimap {

/** Un punto dello schermo, in pixel. */
struct Pt {
    float x, y;
};

/** Lo stesso in 1/256 di pixel. */
struct Fix {
    int32_t x, y;
};

/** Oltre queste coordinate un punto non cambia niente di quello che si vede; anche uno non valido, da un messaggio rotto, finisce qui. */
constexpr float kFar = 30000.0f;
inline int32_t toFix(float v) {
    // Scritto così un "non è un numero" non passa nessuno dei due confronti.
    const float w = v > -kFar ? (v < kFar ? v : kFar) : -kFar;
    return static_cast<int32_t>(w * 256.0f + (w >= 0 ? 0.5f : -0.5f));
}
inline Fix toFix(Pt p) { return {toFix(p.x), toFix(p.y)}; }

/** Colore 0xRRGGBB. */
using Rgb = uint32_t;

/** Mescola due colori: [part] da 0, tutto [below], a 256, tutto [above]. */
inline Rgb blend(Rgb below, Rgb above, uint32_t part) {
    const uint32_t rb = below & 0xff00ff;
    const uint32_t g = below & 0x00ff00;
    const uint32_t outRb = rb + ((((above & 0xff00ff) - rb) * part) >> 8);
    const uint32_t outG = g + ((((above & 0x00ff00) - g) * part) >> 8);
    return (outRb & 0xff00ff) | (outG & 0x00ff00);
}

/**
 * Riempie forme con i bordi sfumati, in una striscia orizzontale dello schermo alla volta: così la memoria veloce basta e due processori
 * lavorano su strisce diverse. Si danno i lati di una o più forme, poi [fill] le colora tutte insieme.
 *
 * Ogni lato segna quanto copre dei pixel che tocca; sommando da sinistra a destra si ottiene quanto è coperto ogni pixel. Le forme devono
 * girare tutte dallo stesso verso (i buchi al contrario): dove due si sovrappongono la somma passa 1 e vale 1, e dove si toccano non resta
 * nessuna fessura.
 */
class Raster {
public:
    /** [where]: chi disegna a ogni fotogramma sta nella memoria veloce, chi ha tempo no. */
    Raster(int width, int maxRows, Memory where = Memory::Big);

    /** Sceglie la striscia: da [top], alta [rows]. */
    void strip(int top, int rows);
    int top() const { return top_; }
    int rows() const { return rows_; }
    int width() const { return width_; }

    void edge(Fix a, Fix b);

    /** Colora quello che c'è dentro i lati dati finora, e li dimentica. [pixels] è la striscia, 0x00RRGGBB. [alpha] da 0 a 255. */
    void fill(Rgb color, int alpha, uint32_t* pixels);

    /** Riempie tutta la striscia. */
    void clear(Rgb color, uint32_t* pixels) const;

    /** Colora tutta la striscia, sopra quello che c'è. */
    void cover(Rgb color, int alpha, uint32_t* pixels) const;

    /** Come [fill], ma scrive quanto è coperto ogni pixel, da 0 a 255: serve per le lettere. */
    void mask(uint8_t* out);

private:
    template <typename Run> void sweep(Run run);
    void slant(int16_t* acc, uint8_t* touched, int xa, int xb, int cover) const;

    int width_, stride_, groups_;
    int top_ = 0, rows_ = 0;
    /** Le righe toccate, per non guardare le altre. */
    int first_, last_ = -1;
    /** Per ogni pixel, quanto cambia la copertura rispetto a quello prima. */
    Block<int16_t> acc_;
    /** Un segno per ogni gruppo di 8 pixel dove qualcosa cambia. */
    Block<uint8_t> touched_;
};

}  // namespace minimap
