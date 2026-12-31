#include "writer.h"

#include <algorithm>
#include <atomic>
#include <cstring>

#include "board.h"
#include "driver/ppa.h"
#include "esp_attr.h"
#include "esp_cache.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "minimap/pixels.h"

namespace writer {

bool (*done)(void* what) = nullptr;
const char* const kStarves = "toglie dati al pannello";

namespace {
const char* const TAG = "scrive";
constexpr int kSide = board::kSide;
/** Una striscia di prova con una uguale sopra e una sotto, che non deve cambiare. */
constexpr int kRows = 16, kTall = 3 * kRows;
/** Quante immagini intere porta nella prova: abbastanza perché il pannello intanto ne legga alcune. */
constexpr int kImages = 3;
constexpr size_t kLine = kSide * board::kPixelBytes;
/** Il driver vuole che l'immagine cominci e finisca con una riga intera della cache. */
constexpr size_t kAlign = 128;
static_assert(kRows * kLine % kAlign == 0 && kSide * kLine % kAlign == 0);
/** Più lenta di così farebbe aspettare chi disegna: a 30 immagini al secondo ce ne sono 33 ms in tutto. */
constexpr int64_t kSlowestUs = 20'000;

ppa_client_handle_t clients[kWho] = {};
std::atomic<bool> works{false}, wanted{true};

IRAM_ATTR bool finished(ppa_client_handle_t, ppa_event_data_t*, void* what) { return done != nullptr && done(what); }

bool open() {
    for (ppa_client_handle_t& c : clients) {
        ppa_client_config_t config = {};
        config.oper_type = PPA_OPERATION_SRM;
        config.max_pending_trans_num = 3;
        // Non il massimo, 128: il pannello legge dalla stessa memoria di continuo, e se resta senza pixel l'immagine salta.
        config.data_burst_length = PPA_DATA_BURST_LENGTH_64;
        if (ppa_register_client(&config, &c) != ESP_OK) return false;
        ppa_event_callbacks_t events = {};
        events.on_trans_done = finished;
        if (ppa_client_register_event_callbacks(c, &events) != ESP_OK) return false;
    }
    return true;
}

bool carry(int who, const uint32_t* strip, uint8_t* image, int tall, int top, int rows, bool turned, void* what) {
    ppa_srm_oper_config_t c = {};
    c.in.buffer = strip;
    c.in.pic_w = c.in.block_w = kSide;
    c.in.pic_h = c.in.block_h = static_cast<uint32_t>(rows);
    c.in.srm_cm = PPA_SRM_COLOR_MODE_ARGB8888;
    c.out.buffer = image;
    c.out.buffer_size = static_cast<uint32_t>(tall * kLine);
    c.out.pic_w = kSide;
    c.out.pic_h = static_cast<uint32_t>(tall);
    c.out.block_offset_y = static_cast<uint32_t>(turned ? tall - top - rows : top);
    c.out.srm_cm = PPA_SRM_COLOR_MODE_RGB888;
    c.rotation_angle = turned ? PPA_SRM_ROTATION_ANGLE_180 : PPA_SRM_ROTATION_ANGLE_0;
    c.scale_x = c.scale_y = 1;
    c.mode = PPA_TRANS_MODE_NON_BLOCKING;
    c.user_data = what;
    return ppa_do_scale_rotate_mirror(clients[who], &c) == ESP_OK;
}

/** Quello che farebbero i processori, per confrontare i byte e il tempo. */
void byHand(const uint32_t* strip, uint8_t* image, int tall, int top, bool turned) {
    for (int k = 0; k < kRows; k++) {
        const int row = turned ? tall - 1 - top - k : top + k;
        minimap::packRow(strip + k * kSide, reinterpret_cast<uint32_t*>(image + static_cast<size_t>(row) * kLine), kSide, turned);
    }
    esp_cache_msync(image + static_cast<size_t>(turned ? tall - top - kRows : top) * kLine, kRows * kLine, ESP_CACHE_MSYNC_FLAG_DIR_C2M | ESP_CACHE_MSYNC_FLAG_UNALIGNED);
}

const char* check(const uint32_t* strip, uint8_t* got, uint8_t* right, SemaphoreHandle_t over, bool deaf) {
    const auto wait = [over] { return xSemaphoreTake(over, pdMS_TO_TICKS(200)) == pdTRUE; };
    for (const bool turned : {false, true}) {
        for (uint8_t* p : {got, right}) {
            memset(p, 0x5a, kTall * kLine);
            esp_cache_msync(p, kTall * kLine, ESP_CACHE_MSYNC_FLAG_DIR_C2M | ESP_CACHE_MSYNC_FLAG_UNALIGNED);
        }
        byHand(strip, right, kTall, kRows, turned);
        if (!carry(turned, strip, got, kTall, kRows, kRows, turned, over)) return "non accetta il lavoro";
        if (!wait()) return "non risponde";
        // Quello che è già nella cache è di prima.
        esp_cache_msync(got, kTall * kLine, ESP_CACHE_MSYNC_FLAG_DIR_M2C);
        if (memcmp(got, right, kTall * kLine) != 0) return turned ? "girando di mezzo giro cambia i colori o i posti" : "cambia i colori o i posti";
    }
    // Quanto ci vuole per un'immagine intera: 45 strisce. Quello che è successo al pannello prima non dipende da lei.
    board::starved();
    int64_t from = esp_timer_get_time();
    for (int k = 0; k < kImages * kSide / kRows; k++) {
        if (!carry(0, strip, got, kTall, kRows * (k % 3), kRows, false, over)) return "non accetta il lavoro";
        if (!wait()) return "non risponde";
    }
    const int64_t ppa = (esp_timer_get_time() - from) / kImages;
    if (board::starved() && !deaf) return kStarves;
    from = esp_timer_get_time();
    for (int k = 0; k < kSide / kRows; k++) byHand(strip, right, kTall, kRows * (k % 3), false);
    const int64_t hand = esp_timer_get_time() - from;
    ESP_LOGI(TAG, "SCRITTURA per immagine: ppa %d us, un processore %d us", static_cast<int>(ppa), static_cast<int>(hand));
    return ppa <= kSlowestUs ? nullptr : "è troppo lenta";
}
}  // namespace

const char* start(bool deaf) {
    const SemaphoreHandle_t over = xSemaphoreCreateBinary();
    auto* strip = static_cast<uint32_t*>(heap_caps_aligned_alloc(64, kSide * kRows * sizeof(uint32_t), MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA));
    auto* got = static_cast<uint8_t*>(heap_caps_aligned_alloc(kAlign, 2 * kTall * kLine, MALLOC_CAP_SPIRAM));
    done = [](void* what) {
        BaseType_t woken = pdFALSE;
        xSemaphoreGiveFromISR(static_cast<SemaphoreHandle_t>(what), &woken);
        return woken == pdTRUE;
    };
    const char* trouble = "manca la memoria per provarla";
    if (over != nullptr && strip != nullptr && got != nullptr) {
        // Tutti i valori di tutti e tre i colori, e sempre diversi da un pixel all'altro.
        for (uint32_t i = 0, v = 1; i < static_cast<uint32_t>(kSide * kRows); i++, v = v * 1664525 + 1013904223) strip[i] = v ^ v >> 11;
        trouble = open() ? check(strip, got, got + kTall * kLine, over, deaf) : "non si accende";
    }
    works = trouble == nullptr;
    if (works) {
        done = nullptr;
        heap_caps_free(strip);
        heap_caps_free(got);
        vSemaphoreDelete(over);
        ESP_LOGI(TAG, "l'immagine la porta al pannello la PPA");
    } else {
        // Se ha cominciato e non ha finito potrebbe ancora scrivere: quella memoria non si riusa.
        ESP_LOGW(TAG, "la PPA non si usa (%s): l'immagine la portano i processori", trouble);
        if (strncmp(trouble, "non risp", 8) != 0) {
            heap_caps_free(strip);
            heap_caps_free(got);
        }
    }
    return trouble;
}

bool on() { return works && wanted; }
void use(bool w) { wanted = w; }
void broken(const char* why) {
    if (works.exchange(false)) ESP_LOGE(TAG, "la PPA %s: da adesso l'immagine la portano i processori", why);
}

bool send(int who, const uint32_t* strip, uint8_t* image, int top, int rows, bool turned, void* what) { return carry(who, strip, image, kSide, top, rows, turned, what); }

}  // namespace writer
