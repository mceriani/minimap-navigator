#pragma once

#include <cstdint>
#include <vector>

#include "minimap/outline.h"

namespace minimap {

/** Una forma della mappa, con i punti in pixel dello zoom di riferimento, attorno a un punto fermo della scena. */
struct Shape {
    /** Un nastro è un'area che si colora quando si tracciano le linee: ha già la sua larghezza. */
    enum Kind : uint8_t { Line, Area, Ribbon };
    uint8_t cls;
    Kind kind;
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
 * Un disegno già ridotto a contorni colorati, dal fondo in su. Prepararlo costa, ma si fa solo quando cambia; a ogni fotogramma si spostano i punti.
 */
class Drawing {
public:
    void clear(Rgb background = 0);

    /** Qui si aggiungono i contorni; poi [paint] colora quelli aggiunti dall'ultima volta. */
    Rings& rings() { return rings_; }
    const Rings& outlines() const { return rings_; }
    void paint(Rgb color, uint8_t alpha);
    /** Copre tutto quello che c'è sotto. */
    void veil(Rgb color, uint8_t alpha);

    void build(Rgb background, const std::vector<Pass>& passes, const std::vector<Shape>& shapes);
    /** Aggiunge i contorni di [s] disegnata con [p], senza colorarli. */
    void add(const Pass& p, const Shape& s);

    /** Gira tutto di un quarto di giro in senso orario attorno all'angolo in alto a sinistra, e lo riporta dentro uno schermo alto [height]: 0 per lasciarlo lì. */
    void quarter(int height);

    size_t points() const { return rings_.pts.size(); }
    bool empty() const { return ops_.empty(); }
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
    /** Disegna sopra quello che c'è già. Lo sfondo lo mette chi chiama, vedi [Raster::clear]. */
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
