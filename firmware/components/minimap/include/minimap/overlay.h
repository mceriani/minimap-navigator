#pragma once

#include <cstdint>
#include <vector>

#include "minimap/drawing.h"
#include "minimap/messages.h"

namespace minimap {

/** Una striscia di schermo da disegnare. I pixel sono 0x00RRGGBB. */
struct Strip {
    uint32_t* pixels;
    int width, top, rows;
};

/**
 * Un disegno che sta fermo sullo schermo, preparato una volta e poi solo copiato: numeri, indicazioni, tasti. Si tengono solo i pixel che ci sono, riga per
 * riga, così anche un arco lungo tutto il bordo pesa poco.
 */
class Overlay {
public:
    Overlay() = default;
    /** [d] è in pixel dello schermo, largo [width] e alto [height]. */
    Overlay(const Drawing& d, int width, int height);

    /** [alpha] da 0 a 255. */
    void draw(const Strip& s, int alpha) const;
    bool empty() const { return runs_.empty(); }

private:
    struct Run {
        uint16_t x, n;
        uint32_t at;
    };
    int top_ = 0;
    /** Dove cominciano i tratti di ogni riga, da [top_] in giù. */
    std::vector<uint32_t> rows_;
    std::vector<Run> runs_;
    /** Colori già moltiplicati per la loro opacità, 0xAARRGGBB. */
    std::vector<uint32_t> pixels_;
};

/** Un'icona o una scritta che si muove con la mappa: si può mettere anche a metà tra due pixel. */
class Sprite {
public:
    Sprite() = default;
    /** Lo zero di [d] è il punto da mettere sulla mappa. */
    explicit Sprite(const Drawing& d);

    /** [at] è dove va lo zero del disegno. */
    void draw(const Strip& s, Pt at, int alpha) const;
    /** L'ingombro attorno allo zero. */
    float left() const { return static_cast<float>(left_); }
    float top() const { return static_cast<float>(top_); }
    float right() const { return static_cast<float>(left_ + width_); }
    float bottom() const { return static_cast<float>(top_ + height_); }

private:
    int left_ = 0, top_ = 0, width_ = 0, height_ = 0;
    /** Con un bordo vuoto di un pixel, che serve per sfumare. */
    std::vector<uint32_t> pixels_;
};

/** Aggiunge un simbolo con il centro in [at], di lato [side] pixel, girato di [angle] radianti. [tint] è il colore delle parti che lo lasciano scegliere. */
void addSymbol(Drawing& d, const Symbol& s, Pt at, float side, float angle, Color tint);

/** Aggiunge una scritta con il suo bordo, già accorciata se serve. [align]: 0 comincia in [at], 1 è centrata, 2 ci finisce. */
void addLabel(Drawing& d, const std::string& text, Face face, float size, Pt at, int align, float room, Color color, float border, Color borderColor);

}  // namespace minimap
