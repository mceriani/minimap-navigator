#pragma once

#include <array>
#include <cstdint>

#include "esp_ota_ops.h"
#include "mbedtls/sha256.h"
#include "minimap/session.h"

/** Scrive un firmware nuovo nella copia che non si sta usando. Se la spina si stacca a metà quella buona è ancora intera. */
class FlashUpdater : public minimap::Updater {
public:
    explicit FlashUpdater(uint16_t revision) : revision_(revision) {}
    Error begin(const minimap::UpdateBegin& m, uint32_t& written) override;
    Error write(uint32_t at, const uint8_t* p, size_t n) override;
    Error finish() override;
    void cancel() override;
    /** Il firmware nuovo è pronto: manca solo il riavvio. */
    bool done() const { return done_; }

private:
    uint16_t revision_;
    const esp_partition_t* target_ = nullptr;
    esp_ota_handle_t handle_ = 0;
    mbedtls_sha256_context hash_{};
    std::array<uint8_t, 32> sha256_{};
    uint32_t size_ = 0, written_ = 0;
    bool open_ = false, done_ = false;
};

/**
 * Un firmware appena arrivato è in prova finché un telefono non riesce a salutarlo: se non ci riesce, da lontano non lo si potrebbe più cambiare.
 * Torna quello di prima dopo [kTries] riavvii da solo, dopo [kTries] collegamenti senza saluto o se resta acceso [kLongestMs] senza nessun saluto: potrebbe
 * non riuscire nemmeno a farsi trovare.
 */
namespace trial {

constexpr int kTries = 3;
constexpr uint32_t kLongestMs = 30 * 60 * 1000;

/** Da chiamare per prima cosa all'accensione. Se la prova è fallita riavvia con il firmware di prima e non torna. */
void start();
/** Un telefono si è collegato, anche se poi non riesce a cifrare o ad abbinarsi: anche quello può essere un difetto del firmware nuovo. */
void phoneConnected();
/** Il telefono se n'è andato: se era l'ultimo tentativo riavvia con il firmware di prima. */
void phoneGone();
/** Di continuo, con i millisecondi dall'accensione. */
void tick(uint32_t uptimeMs);
/** Il saluto è riuscito: questo firmware resta. */
void passed();

}  // namespace trial
