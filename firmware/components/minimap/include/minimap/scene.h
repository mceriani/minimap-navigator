#pragma once

#include <atomic>
#include <memory>
#include <vector>

#include "minimap/drawing.h"
#include "minimap/session.h"
#include "minimap/sheet.h"

namespace minimap {

/** Una scena pronta da mostrare: quello che sta sotto è già disegnato sul foglio, il resto si disegna sopra a ogni fotogramma. */
struct MapScene {
    std::shared_ptr<const SceneParts> parts;
    /** Il punto della mappa al centro del foglio. Tutte le coordinate qui sotto sono in pixel dello zoom di riferimento, da lì. */
    World centre;
    float pixelsPerUnit;
    float zoom;
    Sheet* sheet;

    /** I passaggi da disegnare sopra il foglio, dal fondo in su. */
    struct Over {
        Pass pass;
        /** Solo il percorso ancora da fare. */
        bool ahead;
        /** Si spegne sotto l'interfaccia. */
        bool yields;
        std::vector<Shape> shapes;
        /** Tratti del percorso, in [MapScene::route]. */
        std::vector<uint16_t> route;
    };
    std::vector<Over> over;

    struct Stretch {
        std::vector<Pt> pts;
        /** Dm dall'inizio del percorso, per ogni punto. */
        std::vector<int32_t> along;
    };
    std::vector<Stretch> route;

    /** Un'icona o un nome, in ordine di precedenza. */
    struct Sign {
        Pt at;
        uint8_t priority;
        /** Riconosce lo stesso segno da una scena all'altra; [what] senza il posto, perché a un altro zoom i semafori si spostano di qualche metro. */
        uint32_t key, what;
        World world;
        /** Icona, se [text] è vuoto. */
        uint16_t symbol;
        float angle;
        std::string text;
        const StylePass* pass;
    };
    std::vector<Sign> signs;

    uint16_t number() const { return parts->scene.number; }
    Pt place(World w) const {
        return {static_cast<float>(static_cast<int32_t>(w.x - centre.x)) * pixelsPerUnit, static_cast<float>(static_cast<int32_t>(w.y - centre.y)) * pixelsPerUnit};
    }
};

/**
 * Prepara una scena sul foglio. Ci mette qualche decimo di secondo: va fatto in sottofondo. Se [stop] diventa vero smette prima e dà nullptr. [raster] è largo
 * quanto una riga intera del foglio, [Sheet::stride].
 */
std::shared_ptr<const MapScene> prepare(std::shared_ptr<const SceneParts> parts, World centre, Sheet& sheet, Raster& raster, int rows, const std::atomic<bool>& stop);

/** La larghezza di una tabella a uno zoom, in dp. */
float widthAt(const std::array<uint16_t, 7>& table, float zoom);

}  // namespace minimap
