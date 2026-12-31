#include "updater.h"

#include <cstring>

#include "boot.h"
#include "esp_app_format.h"
#include "esp_log.h"
#include "esp_system.h"
#include "nvs.h"

namespace {
const char* const TAG = "aggiornamento";
const char* const kSpace = "prova";

uint32_t get(const char* key) {
    nvs_handle_t h;
    uint32_t v = 0;
    if (nvs_open(kSpace, NVS_READONLY, &h) != ESP_OK) return 0;
    nvs_get_u32(h, key, &v);
    nvs_close(h);
    return v;
}

bool put(std::initializer_list<std::pair<const char*, uint32_t>> values) {
    nvs_handle_t h;
    if (nvs_open(kSpace, NVS_READWRITE, &h) != ESP_OK) return false;
    bool good = true;
    for (const auto& [key, v] : values) good = nvs_set_u32(h, key, v) == ESP_OK && good;
    good = nvs_commit(h) == ESP_OK && good;
    nvs_close(h);
    return good;
}
}  // namespace

// ---------------------------------------------------------------- scrittura

FlashUpdater::Error FlashUpdater::begin(const minimap::UpdateBegin& m, uint32_t& written) {
    if (done_) return NotNow;
    if (open_ && m.sha256 == sha256_ && m.size == size_) {
        written = written_;
        return None;
    }
    cancel();
    target_ = esp_ota_get_next_update_partition(nullptr);
    if (target_ == nullptr || m.size > target_->size) return NoRoom;
    // Si cancella un pezzetto alla volta mentre si scrive: tutta insieme il display resterebbe fermo per molti secondi.
    if (esp_ota_begin(target_, OTA_WITH_SEQUENTIAL_WRITES, &handle_) != ESP_OK) return WriteFailed;
    mbedtls_sha256_init(&hash_);
    mbedtls_sha256_starts(&hash_, 0);
    sha256_ = m.sha256;
    size_ = m.size;
    written_ = written = 0;
    open_ = true;
    ESP_LOGI(TAG, "arriva la versione %s, %u byte", m.version.c_str(), static_cast<unsigned>(m.size));
    return None;
}

FlashUpdater::Error FlashUpdater::write(uint32_t at, const uint8_t* p, size_t n) {
    if (!open_ || at != written_) return WrongPlace;
    if (at == 0) {
        // I chip prima e dopo la revisione 3.0 vogliono firmware diversi: quello sbagliato non partirebbe.
        esp_image_header_t h;
        if (n < sizeof h) return cancel(), WrongPlace;
        memcpy(&h, p, sizeof h);
        if (h.magic != ESP_IMAGE_HEADER_MAGIC || h.chip_id != CONFIG_IDF_FIRMWARE_CHIP_ID || revision_ < h.min_chip_rev_full || revision_ > h.max_chip_rev_full) return cancel(), WrongChip;
    }
    if (esp_ota_write(handle_, p, n) != ESP_OK) return cancel(), WriteFailed;
    mbedtls_sha256_update(&hash_, p, n);
    written_ += n;
    return None;
}

FlashUpdater::Error FlashUpdater::finish() {
    if (!open_ || written_ != size_) return WrongPlace;
    std::array<uint8_t, 32> got;
    mbedtls_sha256_finish(&hash_, got.data());
    if (got != sha256_) return cancel(), BadHash;
    mbedtls_sha256_free(&hash_);
    open_ = false;
    // Rilegge la copia scritta, quindi trova anche gli errori della memoria.
    if (esp_ota_end(handle_) != ESP_OK) return BadHash;
    // Prima la prova, poi il cambio: se la spina si stacca in mezzo parte ancora il firmware di adesso, e la prova non vale per lui.
    if (!put({{"copia", target_->address}, {"nuova", 1}, {"riavvii", 0}, {"collegamenti", 0}})) return WriteFailed;
    if (esp_ota_set_boot_partition(target_) != ESP_OK) return WriteFailed;
    done_ = true;
    return None;
}

void FlashUpdater::cancel() {
    if (!open_) return;
    esp_ota_abort(handle_);
    mbedtls_sha256_free(&hash_);
    open_ = false;
    size_ = written_ = 0;
}

// ---------------------------------------------------------------- prova

namespace trial {

namespace {
bool active = false;
uint32_t connections = 0;

void end() {
    active = false;
    put({{"copia", 0}});
}

void goBack() {
    const esp_partition_t* other = esp_ota_get_next_update_partition(nullptr);
    end();
    // Controlla che ci sia davvero un firmware intero: se no meglio tenersi questo.
    if (other == nullptr || esp_ota_set_boot_partition(other) != ESP_OK) {
        ESP_LOGE(TAG, "la prova è fallita, ma non c'è una versione di prima");
        return;
    }
    ESP_LOGE(TAG, "la prova è fallita: torna la versione di prima");
    // Le partenze finite male erano di questo: quello di prima comincia da zero.
    boot::stable();
    boot::restart();
}
}  // namespace

void start() {
    // Per il programma di avvio basta essere arrivati qui: se no tornerebbe indietro anche solo perché si spegne l'auto.
    esp_ota_mark_app_valid_cancel_rollback();
    active = get("copia") == esp_ota_get_running_partition()->address;
    // Chi installa con il cavo conserva gli appunti ma non la scelta tra le due copie: allora quello in prova non è questo, e non si deve tornare indietro.
    esp_ota_img_states_t state;
    if (active && esp_ota_get_state_partition(esp_ota_get_running_partition(), &state) == ESP_ERR_NOT_FOUND) end();
    if (!active) return;
    connections = get("collegamenti");
    if (get("nuova") != 0) {
        put({{"nuova", 0}});
        return;
    }
    switch (esp_reset_reason()) {
        case ESP_RST_SW:
        case ESP_RST_PANIC:
        case ESP_RST_INT_WDT:
        case ESP_RST_TASK_WDT:
        case ESP_RST_WDT:
        case ESP_RST_CPU_LOCKUP: {
            const uint32_t n = get("riavvii") + 1;
            put({{"riavvii", n}});
            ESP_LOGW(TAG, "firmware in prova, riavvio da solo numero %u", static_cast<unsigned>(n));
            if (n >= kTries) goBack();
            break;
        }
        default:
            break;
    }
}

void phoneConnected() {
    if (active) put({{"collegamenti", ++connections}});
}

void phoneGone() {
    if (active && connections >= kTries) goBack();
}

void tick(uint32_t uptimeMs) {
    if (active && uptimeMs >= kLongestMs) goBack();
}

void passed() {
    if (!active) return;
    end();
    ESP_LOGI(TAG, "firmware nuovo provato: resta");
}

}  // namespace trial
