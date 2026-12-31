#pragma once

#include <cstdint>
#include <vector>

#include "minimap/drawing.h"
#include "minimap/memory.h"

namespace minimap {

/**
 * La mappa già disegnata su un foglio quadrato con il nord in alto, più grande dello schermo. Disegnarla da capo a ogni fotogramma sarebbe troppo
 * lento per la scheda: il foglio si prepara con calma, a strisce, e a ogni fotogramma si copia girato e ingrandito quanto serve.
 */
class Sheet {
public:
    /**
     * I pixel in più in fondo a ogni riga, che non si vedono mai. Quando si copia andando in giù nel foglio, cioè guidando verso est o ovest con lo schermo dritto e verso nord o
     * sud con lo schermo girato di lato, ogni pixel sta in una riga diversa: con righe di 4096 byte tondi cadrebbero tutti negli stessi pochi posti della memoria veloce e
     * ognuno andrebbe riletto dalla memoria esterna. In un modello della cache del P4 (256 KB, 8 vie) la direzione peggiore così scende da 345 a 44 mila letture per fotogramma.
     */
    static constexpr int kSpare = 64;
    /** Quanti pixel deve avere la memoria di un foglio di lato [side]. */
    static constexpr size_t pixels(int side) { return static_cast<size_t>(side + kSpare) * side; }

    /** [side] è un multiplo di 32. [pixels], lungo [Sheet::pixels], lo dà chi chiama: sta nella memoria grande della scheda. */
    Sheet(int side, uint32_t* pixels) : side_(side), stride_(side + kSpare), words_(side / 32), pixels_(pixels), plain_(Memory::Big, static_cast<size_t>(side) * (side / 32)) {}

    int side() const { return side_; }
    /** Quanti pixel ci sono da una riga a quella sotto. */
    int stride() const { return stride_; }
    uint32_t* row(int y) { return pixels_ + static_cast<size_t>(y) * stride_; }

    /**
     * Da chiamare quando il foglio è finito: segna i pixel uguali ai loro vicini, che si copiano senza mescolare niente, e quelli con attorno
     * tanto dello stesso colore da poterne copiare più di uno in una volta.
     */
    void finish();

    /** Copia [count] pixel in [out]. (u, v) è il punto del foglio sotto il primo e cambia di (du, dv) a ogni pixel, in 1/65536. */
    void sample(uint32_t* out, int count, int32_t u, int32_t v, int32_t du, int32_t dv, uint32_t outside) const;

private:
    /** Il pixel con quelli a destra e sotto ha un colore solo; lo stesso per tutti quelli fino a 4 e a 8 pixel di distanza. */
    static constexpr uint32_t kPlain = 0x1000000, kWide4 = 0x2000000, kWide8 = 0x4000000, kColor = 0xffffff;
    int side_, stride_, words_;
    uint32_t* pixels_;
    /** Un bit per pixel: quelli con [kPlain]. Lo usa solo [finish], che ha tempo: 128 KB nella memoria del chip non ci starebbero. */
    Block<uint32_t> plain_;
};

}  // namespace minimap
