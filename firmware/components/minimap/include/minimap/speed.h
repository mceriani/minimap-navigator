#pragma once

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "minimap/screen.h"

namespace minimap {

/**
 * La prova di velocità: otto secondi dello stesso viaggio, in una città inventata, con la svolta, i riquadri e la mappa che gira, ripetuti nelle quattro posizioni. È lo
 * schermo vero a cui arrivano i pacchetti registrati di un'app: misura quello che succederà in auto. Non tocca niente dello schermo di chi guarda.
 */
class Speed {
public:
    /** Da dove si guarda il viaggio, subito dopo una posizione, e per quanto. Prima della partenza i pacchetti si leggono tutti di fila. */
    static constexpr uint32_t kFromMs = 22'550, kRunMs = 8'000;
    /** Quanto si aspetta al massimo la mappa, e per quanto si legge almeno che cosa sta per partire. */
    static constexpr uint32_t kMostWaitMs = 8'000, kLeastWaitMs = 1'500;

    struct Run {
        /** Quarti di giro, come in [Screen::turn]. [dma]: a portare l'immagine al pannello è la parte del chip fatta per questo, non i due processori. */
        uint8_t turn;
        bool dma;
    };
    struct Row {
        Run run;
        int frames = 0;
        uint32_t ms = 0;
        /** Quanto lavoro c'è stato per ogni fotogramma, in microsecondi: la somma e il più lungo. */
        uint64_t work = 0;
        uint32_t worst = 0;
        /** Quanto è passato al massimo tra un fotogramma e il successivo, in millisecondi. */
        uint32_t gap = 0;
        /** Dopo quanti fotogrammi il pannello è risultato senza dati, e quante mappe nuove si sono preparate intanto. */
        int starved = 0, maps = 0;
        int freeKb = 0, celsius = 0;
        float perSecond() const { return ms > 0 ? static_cast<float>(frames) * 1000 / static_cast<float>(ms) : 0; }
        uint32_t mean() const { return frames > 0 ? static_cast<uint32_t>(work / static_cast<uint64_t>(frames)) : 0; }
    };

    /** [trip]: i pacchetti, fatti da prove/velocita.cpp. [sheets] come in [Screen], e devono restare finché c'è questa. */
    Speed(const uint8_t* trip, size_t size, uint32_t* sheets[2], std::vector<Run> runs);

    /** Da chiamare di continuo. true se c'è un fotogramma da disegnare con [screen]. */
    bool tick(uint32_t now);
    /** Il fotogramma è stato disegnato in [us] microsecondi, tutto compreso. [byHand]: alla fine l'hanno scritto i processori. [starving]: al pannello sono mancati dei dati. */
    void painted(uint32_t us, uint32_t now, bool byHand = false, bool starving = false);
    /** Com'è la scheda alla fine di questa posizione. */
    void state(int freeKb, int celsius);
    bool done() const { return at_ >= rows_.size(); }
    /** Sta scorrendo il viaggio: chi disegna usa [screen] e il verso di [run]. */
    bool running() const { return startedAt_ != 0; }
    const Run& run() const { return rows_[at_].run; }
    Screen& screen() { return *screen_; }
    /** Il foglio della mappa, da un altro compito: come [Screen::build]. */
    bool build();

    const std::vector<Row>& rows() const { return rows_; }
    /** Le righe da mostrare: che cosa sta per partire, o i risultati. */
    std::vector<std::string> lines() const;
    /** I risultati per i messaggi, una riga per posizione. */
    std::vector<std::string> report() const;

private:
    void prepare(uint32_t now);
    /** Consegna i pacchetti fino a [until], sull'orologio del viaggio. */
    void feed(uint32_t until);

    const uint8_t* const trip_;
    const size_t size_;
    uint32_t* sheets_[2];
    std::vector<Row> rows_;
    size_t at_ = 0, next_ = 0;
    uint32_t preparedAt_ = 0, startedAt_ = 0, paintedAt_ = 0;
    /** A metà della misura si rifà la mappa, come succede guidando. */
    bool redone_ = false;
    std::atomic<int> maps_{0};
    std::mutex mutex_;
    std::unique_ptr<Screen> screen_;
};

}  // namespace minimap
