#pragma once

#include <cstdint>
#include <vector>

#include "minimap/raster.h"

namespace minimap {

/** Contorni chiusi, uno dopo l'altro. Girano in senso orario sullo schermo, i buchi al contrario: è quello che vuole [Raster]. */
struct Rings {
    std::vector<Pt> pts;
    /** Dove finisce ogni contorno in [pts]. */
    std::vector<uint32_t> ends;

    uint32_t open() const { return ends.empty() ? 0 : ends.back(); }
    void close();
    void clear() {
        pts.clear();
        ends.clear();
    }
};

/** Come si fa un angolo tra due tratti: tondo, a punta (finché non è troppo lunga) o tagliato. */
enum class Join : uint8_t { Round, Miter, Bevel };

/** Aggiunge un'area. Il verso dei contorni deve essere già quello giusto: orario per il pieno, al contrario per i buchi. */
void addArea(Rings& out, const Pt* p, const uint32_t* ends, int rings);

/** Una linea larga 2 x [half]. [caps]: estremità tonde, altrimenti dritte. */
void addLine(Rings& out, const Pt* p, int n, float half, bool caps, Join join = Join::Round);

/** Il contorno di un'area chiusa, largo 2 x [half]. */
void addBorder(Rings& out, const Pt* p, int n, float half, Join join = Join::Round);

/** Come [addLine] con le estremità dritte, ma con una larghezza diversa per ogni punto e per ogni lato. */
void addRibbon(Rings& out, const Pt* p, const float* left, const float* right, int n);

void addCircle(Rings& out, Pt c, float radius);
void addRoundRect(Rings& out, float x, float y, float w, float h, float radius);

/** Un arco largo 2 x [half], da [start] per [sweep] gradi (0 = destra, poi in basso). */
void addArc(Rings& out, Pt c, float radius, float start, float sweep, float half, bool caps);

}  // namespace minimap
