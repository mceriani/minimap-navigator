#pragma once

#include <cstdint>
#include <cstring>

namespace minimap {

/**
 * Una riga di [count] pixel, multiplo di 4, da 4 byte l'uno a 3: quattro pixel stanno in tre parole. [turned]: a rovescio, dall'ultimo al primo. Insieme alle righe
 * messe dal basso in alto gira l'immagine di mezzo giro. Il quarto di giro invece lo disegna già [Screen].
 */
inline void packRow(const uint32_t* from, uint32_t* to, int count, bool turned) {
    const int step = turned ? -1 : 1;
    if (turned) from += count - 1;
    for (int i = 0; i < count; i += 4, from += 4 * step, to += 3) {
        const uint32_t a = from[0], b = from[step], c = from[2 * step], d = from[3 * step];
        to[0] = (a & 0xffffff) | b << 24;
        to[1] = (b >> 8 & 0xffff) | c << 16;
        to[2] = (c >> 16 & 0xff) | d << 8;
    }
}

/** Dove va a finire sul pannello, largo e alto [side], il pixel (x, y) di un'immagine girata di [turn] quarti di giro in senso orario. */
inline int panelAt(int x, int y, int side, int turn) {
    const int last = side - 1;
    switch (turn) {
        case 1: return x * side + last - y;
        case 2: return (last - y) * side + last - x;
        case 3: return (last - x) * side + y;
        default: return y * side + x;
    }
}

/** Un disegno già pronto di [rows] righe larghe [side], due bit per pixel, bianco su nero, in mezzo a un pannello nero da 3 byte per pixel. */
inline void showPlain(const uint8_t* from, int rows, uint8_t* image, int side, int turn) {
    std::memset(image, 0, static_cast<size_t>(side) * side * 3);
    const int top = (side - rows) / 2;
    for (int y = 0; y < rows; y++) {
        for (int x = 0; x < side; x++) {
            const int i = y * side + x;
            std::memset(image + panelAt(x, top + y, side, turn) * 3, (from[i / 4] >> (i % 4 * 2) & 3) * 85, 3);
        }
    }
}

}  // namespace minimap
