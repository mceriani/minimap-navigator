/**
 * Il firmware del display: mette insieme la scheda, il Bluetooth e lo schermo di components/minimap.
 *   nucleo 1  "schermo"  legge il Bluetooth e il dito, prepara il fotogramma e ne disegna le strisce
 *   nucleo 0  "strisce"  disegna l'altra metà delle strisce
 *   nucleo 0  "mappa"    prepara il foglio della mappa nel tempo che avanza
 */
#include <algorithm>
#include <atomic>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>

#include "board.h"
#include "esp_app_desc.h"
#include "esp_attr.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_system.h"
#include "esp_task_wdt.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "minimap/attempts.h"
#include "minimap/pixels.h"
#include "minimap/screen.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "radio.h"
#include "updater.h"

using namespace minimap;

namespace {
const char* const TAG = "minimap";
constexpr int kRows = 24;
/** 30 fotogrammi al secondo quando qualcosa si muove, 10 quando è tutto fermo. */
constexpr uint32_t kFrameMs = 33, kStillMs = 100;
/** Quanti byte arrivati dal telefono possono aspettare un fotogramma. Il telefono ne manda al massimo una finestra, 8 KB, senza risposta. */
constexpr size_t kMostWaiting = 64 * 1024;
constexpr uint32_t kRestartAfterMs = 500;
constexpr int kStack = 12 * 1024;

uint32_t millis() { return static_cast<uint32_t>(esp_timer_get_time() / 1000); }

/** Quello che succede nel Bluetooth, in ordine, da leggere tra un fotogramma e l'altro. */
class Mailbox {
public:
    struct Event {
        enum Kind : uint8_t { Arrived, Left, Connected, Disconnected, Longest, Packet } kind;
        size_t most = 0;
        Bytes packet;
    };
    void put(Event&& e) {
        const std::lock_guard<std::mutex> lock(mutex_);
        // Meglio perdere un pacchetto che la memoria: il display si accorge del buco e lo richiede.
        if (e.kind == Event::Packet && waiting_ + e.packet.size() > kMostWaiting) {
            dropped++;
            return;
        }
        waiting_ += e.packet.size();
        events_.push_back(std::move(e));
    }
    bool take(Event& e) {
        const std::lock_guard<std::mutex> lock(mutex_);
        if (events_.empty()) return false;
        e = std::move(events_.front());
        events_.pop_front();
        waiting_ -= e.packet.size();
        return true;
    }
    void code(const std::string& c) {
        const std::lock_guard<std::mutex> lock(mutex_);
        code_ = c;
    }
    std::string code() {
        const std::lock_guard<std::mutex> lock(mutex_);
        return code_;
    }
    std::atomic<uint16_t> dropped{0};

private:
    std::mutex mutex_;
    std::deque<Event> events_;
    size_t waiting_ = 0;
    std::string code_;
};

/** Disegna un fotogramma con tutti e due i nuclei: ognuno prende la prossima striscia libera. */
class Painter {
public:
    explicit Painter(const Screen& screen) : screen_(screen) {
        for (Worker& w : workers_) {
            w.raster = std::make_unique<Raster>(board::kSide, kRows);
            w.pixels = static_cast<uint32_t*>(heap_caps_aligned_alloc(64, board::kSide * kRows * sizeof(uint32_t), MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT));
            if (w.pixels == nullptr) abort();
        }
        xTaskCreatePinnedToCore([](void* me) { static_cast<Painter*>(me)->help(); }, "strisce", kStack, this, 5, &helper_, 0);
    }
    void paint(uint8_t* image) {
        image_ = image;
        turned_ = screen_.turned();
        next_ = 0;
        caller_ = xTaskGetCurrentTaskHandle();
        xTaskNotifyGive(helper_);
        strips(workers_[0]);
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    }

private:
    struct Worker {
        std::unique_ptr<Raster> raster;
        uint32_t* pixels;
    };
    void help() {
        while (true) {
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            strips(workers_[1]);
            xTaskNotifyGive(caller_);
        }
    }
    void strips(Worker& w) {
        for (int y = next_.fetch_add(kRows); y < board::kSide; y = next_.fetch_add(kRows)) {
            const int rows = std::min(kRows, board::kSide - y);
            w.raster->strip(y, rows);
            screen_.draw(*w.raster, w.pixels);
            for (int k = 0; k < rows; k++) {
                const int row = turned_ ? board::kSide - 1 - (y + k) : y + k;
                packRow(w.pixels + k * board::kSide, reinterpret_cast<uint32_t*>(image_ + row * board::kSide * board::kPixelBytes), board::kSide, turned_);
            }
        }
    }
    const Screen& screen_;
    Worker workers_[2];
    uint8_t* image_ = nullptr;
    bool turned_ = false;
    std::atomic<int> next_{0};
    TaskHandle_t helper_ = nullptr, caller_ = nullptr;
};

Mailbox mailbox;
std::unique_ptr<FlashUpdater> updater;
std::unique_ptr<Screen> screen;
std::unique_ptr<Painter> painter;
/** Quello che si sa della radio: lo scrive chi la accende, lo legge lo schermo. */
std::atomic<Checks::State> radioFound{Checks::Wait}, bluetoothOn{Checks::Wait};
std::atomic<Checks::Repair> repair{Checks::None};
std::atomic<int> repairPercent{0};
std::atomic<bool> repairWanted{false};
std::atomic<uint8_t> framesPerSecond{0};
std::atomic<uint32_t> slowestMap{0};

/** Come è andata l'accensione, su una riga che la pagina di installazione sa leggere. La causa sta in fondo: può avere degli spazi. */
void tellChecks() {
    ESP_LOGI(TAG, "PROVA tocco=%s radio=%s versione=%s bluetooth=%s pannello=%s causa=%s", board::touches() ? "si" : "no", radioFound == Checks::Good ? "si" : "no",
             radioFound == Checks::Good ? radio::version().c_str() : "", bluetoothOn == Checks::Good ? "si" : "no", board::shows() ? "si" : "no", board::trouble());
}

void readMail(uint32_t now) {
    Session& s = screen->session();
    Mailbox::Event e;
    while (mailbox.take(e)) {
        switch (e.kind) {
            case Mailbox::Event::Arrived:
                trial::phoneConnected();
                break;
            case Mailbox::Event::Left:
                trial::phoneGone();
                break;
            case Mailbox::Event::Connected:
                s.radioVersion(radio::version());
                s.connect(e.most, now);
                break;
            case Mailbox::Event::Disconnected:
                s.disconnect();
                break;
            case Mailbox::Event::Longest:
                s.packetSize(e.most);
                break;
            case Mailbox::Event::Packet:
                s.packet(e.packet.data(), e.packet.size(), now);
                break;
        }
    }
    if (s.greeted()) trial::passed();
    trial::tick(now);
}

void screenTask(void*) {
    ESP_ERROR_CHECK(esp_task_wdt_add(nullptr));
    uint32_t drawnAt = millis() - kStillMs, countedAt = drawnAt, doneAt = 0, longest = 0;
    int frames = 0;
    while (true) {
        esp_task_wdt_reset();
        const uint32_t now = millis();
        readMail(now);
        screen->pairing(mailbox.code());
        screen->paired = radio::paired();
        screen->fault(bluetoothOn != Checks::Bad ? "" : "Il Bluetooth non risponde. Stacca e riattacca la corrente.");
        Checks c;
        c.version = esp_app_get_description()->version;
        c.chip = board::revision();
        c.touch = board::touches();
        c.radio = radioFound;
        if (c.radio == Checks::Good) c.radioVersion = radio::version();
        c.bluetooth = bluetoothOn;
        c.repair = repair;
        c.repairPercent = repairPercent;
        screen->checks(c);
        float x = 0, y = 0;
        const bool down = board::finger(x, y);
        screen->finger(down, x, y, now);
        screen->session().tick(now);
        screen->plan(now);
        board::light(screen->brightness());

        if (screen->lively() || down || now - drawnAt >= kStillMs) {
            drawnAt = now;
            if (board::shows()) {
                painter->paint(board::image());
                board::show();
            }
            frames++;
            longest = std::max(longest, millis() - now);
        }
        if (now - countedAt >= 10'000) {
            framesPerSecond = static_cast<uint8_t>(frames * 1000 / (now - countedAt));
            ESP_LOGI(TAG, "%d fotogrammi al secondo, il più lento %u ms, mappa più lenta %u ms, %d gradi, liberi %u + %u KB, persi %u", framesPerSecond.load(), static_cast<unsigned>(longest),
                     static_cast<unsigned>(slowestMap.exchange(0)), board::celsius(), static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
                     static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), mailbox.dropped.load());
            // Con lo schermo nero questa riga è l'unica cosa che si può leggere: si ripete per chi collega il cavo dopo.
            if (!board::shows() && bluetoothOn != Checks::Wait) tellChecks();
            countedAt = now;
            frames = 0;
            longest = 0;
        }
        if (updater->done()) {
            // Il telefono deve fare in tempo a ricevere la conferma.
            if (doneAt == 0) doneAt = now;
            else if (now - doneAt >= kRestartAfterMs) esp_restart();
        }
        // Si lascia sempre un quarto del tempo libero: serve a chi prepara la mappa, se no ne arriverebbe una nuova in ritardo.
        const uint32_t took = millis() - now;
        vTaskDelay(pdMS_TO_TICKS(std::max({took < kFrameMs ? kFrameMs - took : 0, took / 3, uint32_t{1}})));
    }
}

void mapTask(void*) {
    ESP_ERROR_CHECK(esp_task_wdt_add(nullptr));
    while (true) {
        esp_task_wdt_reset();
        const uint32_t from = millis();
        if (screen->build()) slowestMap = std::max(slowestMap.load(), millis() - from);
        else vTaskDelay(pdMS_TO_TICKS(10));
    }
}

void openStorage() {
    esp_err_t e = nvs_flash_init();
    if (e == ESP_ERR_NVS_NO_FREE_PAGES || e == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        // Si perde l'abbinamento con il telefono, ma il display parte.
        ESP_ERROR_CHECK(nvs_flash_erase());
        e = nvs_flash_init();
    }
    ESP_ERROR_CHECK(e);
}

const char* const kChoices = "scelte";
const char* const kTurned = "girato";

bool savedTurn() {
    nvs_handle_t h;
    uint8_t v = 0;
    if (nvs_open(kChoices, NVS_READONLY, &h) != ESP_OK) return false;
    nvs_get_u8(h, kTurned, &v);
    nvs_close(h);
    return v != 0;
}

void saveTurn(bool turned) {
    nvs_handle_t h;
    if (nvs_open(kChoices, NVS_READWRITE, &h) != ESP_OK) return;
    if (nvs_set_u8(h, kTurned, turned) != ESP_OK || nvs_commit(h) != ESP_OK) ESP_LOGE(TAG, "il verso dell'immagine non si è potuto salvare");
    nvs_close(h);
}

RTC_NOINIT_ATTR Attempts radioTries;
/** Le ultime sono una in più: dopo tre riavvii si prova ancora, e se non va si resta accesi a dirlo. */
constexpr uint32_t kRadioTries = trial::kTries + 1;

void startRadio() {
    // Se il collegamento con il C6 cade a metà, ESP-Hosted riavvia tutto da solo e di qui non si passa più.
    const radio::Found found = !radioTries.begin(kRadioTries) ? radio::Found::Nothing : radio::start({
        .arrived = [] { mailbox.put({Mailbox::Event::Arrived, 0, {}}); },
        .left = [] { mailbox.put({Mailbox::Event::Left, 0, {}}); },
        .connected = [](size_t most) { mailbox.put({Mailbox::Event::Connected, most, {}}); },
        .disconnected = [] { mailbox.put({Mailbox::Event::Disconnected, 0, {}}); },
        .longest = [](size_t most) { mailbox.put({Mailbox::Event::Longest, most, {}}); },
        .packet = [](Bytes&& b) { mailbox.put({Mailbox::Event::Packet, 0, std::move(b)}); },
        .code = [](const std::string& c) { mailbox.code(c); },
    });
    const bool works = found == radio::Found::Everything;
    if (works) radioTries.passed();
    // Riavviando si riavvia anche il C6. Un firmware in prova, se non basta, torna a quello di prima.
    if (!works && radioTries.count < kRadioTries) {
        ESP_LOGW(TAG, "la radio non va: riavvio, tentativo %u", static_cast<unsigned>(radioTries.count));
        esp_restart();
    }
    radioFound = found == radio::Found::Nothing ? Checks::Bad : Checks::Good;
    bluetoothOn = works ? Checks::Good : Checks::Bad;
    tellChecks();
    if (found != radio::Found::NoBluetooth) return;

    // Il C6 dal cavo non si recupera: il suo programma si tocca solo se chi guarda lo conferma.
    repair = Checks::Offered;
    while (!repairWanted) vTaskDelay(pdMS_TO_TICKS(100));
    repair = Checks::Running;
    const bool done = radio::repair([](int percent) { repairPercent = percent; });
    repair = done ? Checks::Done : Checks::Failed;
    if (!done) return;
    // Il C6 deve fare in tempo a riavviarsi da solo: toglierglielo a metà lo farebbe tornare alla copia di prima.
    vTaskDelay(pdMS_TO_TICKS(4000));
    radioTries.passed();
    esp_restart();
}
}  // namespace

extern "C" void app_main() {
    openStorage();
    radio::recall();
    trial::start();
    const bool powered = esp_reset_reason() == ESP_RST_POWERON;
    uint32_t program;
    memcpy(&program, esp_app_get_description()->app_elf_sha256, sizeof(program));
    // Prima del pannello: se è lui a riavviare, il conto della radio di un'altra accensione resterebbe lì.
    radioTries.wake(powered, program);
    board::start(powered, program);
    ESP_LOGI(TAG, "versione %s, chip %u", esp_app_get_description()->version, board::revision());

    // Quello che il disegno tocca di continuo sta nella memoria veloce del chip, i fogli e i pezzi di mappa in quella grande.
    heap_caps_malloc_extmem_enable(SIZE_MAX);
    uint32_t* sheets[2];
    for (uint32_t*& s : sheets) {
        s = static_cast<uint32_t*>(heap_caps_aligned_alloc(128, Screen::kSheet * Screen::kSheet * sizeof(uint32_t), MALLOC_CAP_SPIRAM));
        if (s == nullptr) abort();
    }
    updater = std::make_unique<FlashUpdater>(board::revision());
    SessionConfig c;
    c.hello = {esp_random(), 0b1100, board::kSide, board::kSide, 8192, 4 * 1024 * 1024, 32767, board::revision(), esp_app_get_description()->version, ""};
    c.send = radio::send;
    c.status = [] {
        return Status{0,
                      framesPerSecond,
                      static_cast<int8_t>(board::celsius()),
                      static_cast<uint32_t>(heap_caps_get_free_size(MALLOC_CAP_8BIT) / 1024),
                      mailbox.dropped,
                      static_cast<uint32_t>(esp_timer_get_time() / 1'000'000),
                      screen->turned()};
    };
    c.updater = updater.get();
    screen = std::make_unique<Screen>(std::move(c), sheets);
    screen->onForgetPhone = radio::forget;
    screen->turned(savedTurn());
    screen->onTurn = saveTurn;
    screen->onRepairRadio = [] { repairWanted = true; };
    painter = std::make_unique<Painter>(*screen);
    heap_caps_malloc_extmem_enable(CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL);

    xTaskCreatePinnedToCore(screenTask, "schermo", kStack, nullptr, 5, nullptr, 1);
    xTaskCreatePinnedToCore(mapTask, "mappa", kStack, nullptr, 2, nullptr, 0);
    startRadio();
}
