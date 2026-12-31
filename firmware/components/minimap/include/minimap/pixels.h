#pragma once

#include <cstdint>

namespace minimap {

/**
 * Una riga di [count] pixel, multiplo di 4, da 4 byte l'uno a 3: quattro pixel stanno in tre parole. [turned]: a rovescio, dall'ultimo al primo. Insieme alle righe
 * messe dal basso in alto gira l'immagine di mezzo giro.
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

}  // namespace minimap
