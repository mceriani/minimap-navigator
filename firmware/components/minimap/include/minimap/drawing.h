#pragma once

#include <cstdint>
#include <vector>

#include "minimap/outline.h"

namespace minimap {

/** Una forma della mappa, con i punti in pixel dello zoom di riferimento, attorno a un punto fermo della scena. */
struct Shape {
    uint8_t cls;
    bool area;
    std::vector<Pt> pts;
    std::vector<uint32_t> ends;
};

/** Un passaggio dello stile: tutte le forme di una classe, disegnate così. */
struct Pass {
    enum Kind : uint8_t { Fill, Line, Veil };
    uint8_t cls;
    Kind kind;
    Rgb color;
    uint8_t alpha;
    /** Larghezza in pixel allo zoom di riferimento. */
    float width;
    bool caps;
    Join join;
};

/** Dove si guarda: il punto [at] della scena va in [car] sullo schermo, la mappa è girata di [turn] radianti e ingrandita di [scale]. */
struct Camera {
    Pt at;
    Pt car;
    float turn;
    float scale;
};

/**
 * Una scena già ridotta a contorni colorati, dal fondo in su. Prepararla costa, ma si fa una volta per scena; a ogni fotogramma si girano solo i
 * punti.
 */
class Drawing {
public:
    void build(Rgb background, const std::vector<Pass>& passes, const std::vector<Shape>& shapes);

    size_t points() const { return rings_.pts.size(); }
    Rgb background() const { return background_; }

private:
    friend class Frame;
    struct Op {
        Rgb color;
        uint8_t alpha;
        /** Copre tutto lo schermo: è il velo. */
        bool veil;
        uint32_t end;
    };

    Rgb background_ = 0;
    Rings rings_;
    std::vector<Op> ops_;
};

/** Un fotogramma: i punti della scena portati sullo schermo. Poi le strisce si possono disegnare in qualsiasi ordine, anche due alla volta. */
class Frame {
public:
    void place(const Drawing& d, const Camera& c, int width, int height);
    void draw(Raster& r, uint32_t* pixels) const;

private:
    struct Box {
        int32_t top, bottom;
    };
    const Drawing* drawing_ = nullptr;
    std::vector<Fix> pts_;
    std::vector<Box> boxes_;
};

}  // namespace minimap
