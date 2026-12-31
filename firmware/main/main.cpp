/**
 * Il firmware del display: mette insieme la scheda, il Bluetooth e lo schermo di components/minimap.
 *   nucleo 1  "schermo"  legge il Bluetooth e il dito, prepara il fotogramma e ne disegna le strisce
 *   nucleo 0  "strisce"  disegna l'altra metà delle strisce
 *   nucleo 0  "mappa"    prepara il foglio della mappa nel tempo che avanza
 * Se per tre volte non arriva in fondo all'avvio parte in modo minimo, senza niente di tutto questo: vedi [minimalMode].
 */
#include <algorithm>
#include <atomic>
#include <cstring>
#include <deque>
#include <memory>
#include <mutex>

#include "board.h"
#include "boot.h"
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
#include "minimap/memory.h"
#include "minimap/pixels.h"
#include "minimap/screen.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "radio.h"
#include "updater.h"

using namespace minimap;

namespace {
const char* const TAG = "minimap";
/** Righe di una striscia: 16 invece di 24 costa lo stesso tempo e lascia 70 KB di memoria del chip alla radio. */
constexpr int kRows = 16;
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
        // I due che disegnano toccano questa memoria di continuo: sta nella memoria del chip. 69 KB l'uno, il conto è in LEGGIMI.md.
        for (std::unique_ptr<Worker>& w : workers_) w = std::make_unique<Worker>();
        if (xTaskCreatePinnedToCore([](void* me) { static_cast<Painter*>(me)->help(); }, "strisce", kStack, this, 5, &helper_, 0) != pdPASS) boot::fail("il compito strisce non parte");
    }
    void paint(uint8_t* image) {
        image_ = image;
        turned_ = screen_.upsideDown();
        next_ = 0;
        caller_ = xTaskGetCurrentTaskHandle();
        xTaskNotifyGive(helper_);
        strips(*workers_[0]);
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
    }
    TaskHandle_t helper() const { return helper_; }

private:
    struct Worker {
        Raster raster{board::kSide, kRows, Memory::Fast};
        Block<uint32_t> pixels{Memory::Fast, static_cast<size_t>(board::kSide * kRows)};
    };
    void help() {
        while (true) {
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            strips(*workers_[1]);
            xTaskNotifyGive(caller_);
        }
    }
    void strips(Worker& w) {
        for (int y = next_.fetch_add(kRows); y < board::kSide; y = next_.fetch_add(kRows)) {
            const int rows = std::min(kRows, board::kSide - y);
            w.raster.strip(y, rows);
            screen_.draw(w.raster, w.pixels.begin());
            for (int k = 0; k < rows; k++) {
                const int row = turned_ ? board::kSide - 1 - (y + k) : y + k;
                packRow(w.pixels.begin() + k * board::kSide, reinterpret_cast<uint32_t*>(image_ + row * board::kSide * board::kPixelBytes), board::kSide, turned_);
            }
        }
    }
    const Screen& screen_;
    std::unique_ptr<Worker> workers_[2];
    uint8_t* image_ = nullptr;
    bool turned_ = false;
    std::atomic<int> next_{0};
    TaskHandle_t helper_ = nullptr, caller_ = nullptr;
};

Mailbox mailbox;
std::unique_ptr<FlashUpdater> updater;
std::unique_ptr<Screen> screen;
std::unique_ptr<Painter> painter;
TaskHandle_t mapper = nullptr;
/** Quello che si sa della radio: lo scrive chi la accende, lo legge lo schermo. */
std::atomic<Checks::State> radioFound{Checks::Wait}, bluetoothOn{Checks::Wait};
std::atomic<Checks::Repair> repair{Checks::None};
std::atomic<int> repairPercent{0};
std::atomic<bool> repairWanted{false};
/** Da quando si sa com'è andata la radio. Vale solo dopo che [bluetoothOn] non è più Wait. */
std::atomic<uint32_t> readyAt{0};
RTC_NOINIT_ATTR Attempts radioTries;
std::atomic<uint8_t> framesPerSecond{0};
std::atomic<uint32_t> slowestMap{0};

/** Come è andata l'accensione, su una riga che la pagina di installazione sa leggere. La causa sta in fondo: può avere degli spazi. */
void tellChecks() {
    ESP_LOGI(TAG, "PROVA tocco=%s radio=%s versione=%s bluetooth=%s pannello=%s avvio=%s causa=%s", board::touches() ? "si" : "no", radioFound == Checks::Good ? "si" : "no",
             radioFound == Checks::Good ? radio::version().c_str() : "", bluetoothOn == Checks::Good ? "si" : "no", board::shows() ? "si" : "no", boot::minimal() ? "minimo" : "completo",
             boot::minimal() || (board::shows() && bluetoothOn == Checks::Bad) ? boot::cause() : board::trouble());
}

/** Dopo un minuto senza guai quello che è successo prima non conta più. Le prove della radio invece solo se è accesa: se si va avanti senza, si va avanti senza. */
bool settled(uint32_t now) {
    static bool forgiven = false;
    if (bluetoothOn == Checks::Wait || now - readyAt < Boots::kStableMs) return false;
    if (bluetoothOn == Checks::Good && !forgiven) {
        forgiven = true;
        radioTries.passed();
    }
    return true;
}

void readMail(Session& s, uint32_t now) {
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
}

void screenTask(void*) {
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_task_wdt_add(nullptr));
    // Quanti byte della sua pila un compito non ha mai toccato.
    const auto left = [](TaskHandle_t t) { return static_cast<unsigned>(uxTaskGetStackHighWaterMark(t)); };
    uint32_t drawnAt = millis() - kStillMs, countedAt = drawnAt, doneAt = 0, longest = 0;
    int frames = 0;
    while (true) {
        esp_task_wdt_reset();
        const uint32_t now = millis();
        readMail(screen->session(), now);
        if (screen->session().greeted()) trial::passed();
        trial::tick(now);
        if (settled(now)) boot::stable();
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
            ESP_LOGI(TAG, "%d fotogrammi al secondo, il più lento %u ms, mappa più lenta %u ms, %d gradi, liberi %u + %u KB, persi %u, pile %u %u %u", framesPerSecond.load(), static_cast<unsigned>(longest),
                     static_cast<unsigned>(slowestMap.exchange(0)), board::celsius(), static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
                     static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), mailbox.dropped.load(), left(nullptr), left(painter->helper()), left(mapper));
            // Con lo schermo nero questa riga è l'unica cosa che si può leggere: si ripete per chi collega il cavo dopo.
            if (!board::shows() && bluetoothOn != Checks::Wait) tellChecks();
            countedAt = now;
            frames = 0;
            longest = 0;
        }
        if (updater->done()) {
            // Il telefono deve fare in tempo a ricevere la conferma.
            if (doneAt == 0) doneAt = now;
            else if (now - doneAt >= kRestartAfterMs) boot::restart();
        }
        // Si lascia sempre un quarto del tempo libero: serve a chi prepara la mappa, se no ne arriverebbe una nuova in ritardo.
        const uint32_t took = millis() - now;
        vTaskDelay(pdMS_TO_TICKS(std::max({took < kFrameMs ? kFrameMs - took : 0, took / 3, uint32_t{1}})));
    }
}

void mapTask(void*) {
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_task_wdt_add(nullptr));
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
        e = nvs_flash_erase();
        if (e == ESP_OK) e = nvs_flash_init();
    }
    // Senza appunti il telefono andrà abbinato di nuovo a ogni accensione: meglio di uno schermo nero.
    if (e != ESP_OK) ESP_LOGE(TAG, "gli appunti non si aprono: %s", esp_err_to_name(e));
}

const char* const kChoices = "scelte";
/** Come [verse]: chi aveva scelto quando c'erano solo dritta e mezzo giro, 0 e 1, ritrova quello che aveva. */
const char* const kTurned = "girato";
/** Il verso in una memoria che resta riavviando, per quando gli appunti non si aprono: la frase del modo minimo deve essere dritta anche allora. */
RTC_NOINIT_ATTR struct {
    uint32_t turn, check;
} keptTurn;
constexpr uint32_t kKept = 0x7e4505a1;

void keepTurn(uint8_t quarters) { keptTurn = {quarters, quarters ^ kKept}; }

/** Quarti di giro in senso orario. */
uint8_t savedTurn() {
    nvs_handle_t h;
    uint8_t v = 0;
    const esp_err_t e = nvs_open(kChoices, NVS_READONLY, &h);
    // Senza appunti vale l'ultimo verso visto. Se si aprono e non c'è scritto niente nessuno ha ancora scelto.
    if (e != ESP_OK && e != ESP_ERR_NVS_NOT_FOUND) return (keptTurn.turn ^ kKept) == keptTurn.check ? keptTurn.turn & 3 : 0;
    if (e == ESP_OK) {
        nvs_get_u8(h, kTurned, &v);
        nvs_close(h);
    }
    keepTurn(v <= 3 ? verse(v) : 0);
    return keptTurn.turn;
}

void saveTurn(uint8_t quarters) {
    keepTurn(quarters);
    nvs_handle_t h;
    if (nvs_open(kChoices, NVS_READWRITE, &h) != ESP_OK) return;
    if (nvs_set_u8(h, kTurned, verse(quarters)) != ESP_OK || nvs_commit(h) != ESP_OK) ESP_LOGE(TAG, "il verso dell'immagine non si è potuto salvare");
    nvs_close(h);
}

/** Le ultime sono una in più: dopo tre riavvii si prova ancora, e se non va si resta accesi a dirlo. */
constexpr uint32_t kRadioTries = trial::kTries + 1;

/** Quello che succede nella radio finisce nella posta. */
radio::Events postman() {
    return {
        .arrived = [] { mailbox.put({Mailbox::Event::Arrived, 0, {}}); },
        .left = [] { mailbox.put({Mailbox::Event::Left, 0, {}}); },
        .connected = [](size_t most) { mailbox.put({Mailbox::Event::Connected, most, {}}); },
        .disconnected = [] { mailbox.put({Mailbox::Event::Disconnected, 0, {}}); },
        .longest = [](size_t most) { mailbox.put({Mailbox::Event::Longest, most, {}}); },
        .packet = [](Bytes&& b) { mailbox.put({Mailbox::Event::Packet, 0, std::move(b)}); },
        .code = [](const std::string& c) { mailbox.code(c); },
    };
}

void startRadio() {
    // Se il collegamento con il C6 cade, adesso o più tardi, ESP-Hosted riavvia tutto da solo e di qui non si passa più: la prova resta contata finché non passa un minuto
    // buono ([settled]), e finite le prove si parte senza radio.
    const bool can = radioTries.begin(kRadioTries);
    boot::at(Boots::Radio, can ? Boots::RadioTries : Boots::Mine);
    const radio::Found found = can ? radio::start(postman()) : radio::Found::Nothing;
    const bool works = found == radio::Found::Everything;
    // Riavviando si riavvia anche il C6. Un firmware in prova, se non basta, torna a quello di prima.
    if (!works && radioTries.count < kRadioTries) {
        ESP_LOGW(TAG, "la radio non va: riavvio, tentativo %u", static_cast<unsigned>(radioTries.count));
        esp_restart();
    }
    boot::at(Boots::Running);
    readyAt = millis();
    radioFound = found == radio::Found::Nothing ? Checks::Bad : Checks::Good;
    bluetoothOn = works ? Checks::Good : Checks::Bad;
    tellChecks();
    if (found != radio::Found::NoBluetooth) return;

    // Il C6 dal cavo non si recupera: il suo programma si tocca solo se chi guarda lo conferma.
    repairWanted = false;
    repair = Checks::Offered;
    while (!repairWanted) vTaskDelay(pdMS_TO_TICKS(100));
    repair = Checks::Running;
    const bool done = radio::repair([](int percent) { repairPercent = percent; });
    repair = done ? Checks::Done : Checks::Failed;
    if (!done) return;
    // Il C6 deve fare in tempo a riavviarsi da solo: toglierglielo a metà lo farebbe tornare alla copia di prima.
    vTaskDelay(pdMS_TO_TICKS(4000));
    radioTries.passed();
    boot::restart();
}

SessionConfig sessionConfig(std::function<uint8_t()> turn) {
    SessionConfig c;
    c.hello = {esp_random(), kCapabilities, board::kSide, board::kSide, 8192, 4 * 1024 * 1024, 32767, board::revision(), esp_app_get_description()->version, ""};
    c.send = radio::send;
    c.status = [turn] {
        return Status{0,
                      framesPerSecond,
                      static_cast<int8_t>(board::celsius()),
                      static_cast<uint32_t>(heap_caps_get_free_size(MALLOC_CAP_8BIT) / 1024),
                      mailbox.dropped,
                      static_cast<uint32_t>(esp_timer_get_time() / 1'000'000),
                      turn()};
    };
    c.updater = updater.get();
    return c;
}

extern const uint8_t noticeFrom[] asm("_binary_avviso_bin_start"), noticeTo[] asm("_binary_avviso_bin_end");

/**
 * "Il display non è riuscito a partire", già disegnato da prove/avviso.cpp: due bit per pixel, largo come lo schermo. Così per mostrarlo non serve niente di quello che
 * potrebbe essere la causa.
 */
void showNotice(uint8_t turn) {
    static_assert(board::kPixelBytes == 3);
    showPlain(noticeFrom, (noticeTo - noticeFrom) * 4 / board::kSide, board::image(), board::kSide, turn);
    board::show();
    board::light(70);
}

/**
 * Tre partenze finite male: niente mappa, niente disegno e niente compiti. Si accende il pannello con una frase, e la radio: così il telefono può ancora mandare un
 * programma nuovo. Se si ferma anche questo resta la frase, senza radio; e se a fermarlo è il pannello, resta tutto il resto. Sul cavo, ogni dieci secondi, quello che è
 * successo.
 */
[[noreturn]] void minimalMode() {
    if (!boot::dark()) {
        board::start();
        if (board::shows()) showNotice(savedTurn());
    }
    std::unique_ptr<Session> session;
    if (!boot::bare()) {
        updater = std::make_unique<FlashUpdater>(board::revision());
        session = std::make_unique<Session>(sessionConfig(savedTurn));
    }
    tellChecks();
    if (!boot::bare() && radioTries.begin(kRadioTries)) {
        boot::at(Boots::Radio, Boots::RadioTries);
        const radio::Found found = radio::start(postman());
        readyAt = millis();
        radioFound = found == radio::Found::Nothing ? Checks::Bad : Checks::Good;
        bluetoothOn = found == radio::Found::Everything ? Checks::Good : Checks::Bad;
    }
    boot::at(Boots::Running);
    tellChecks();
    uint32_t toldAt = millis(), doneAt = 0;
    while (true) {
        const uint32_t now = millis();
        settled(now);
        if (session != nullptr) {
            readMail(*session, now);
            session->tick(now);
            if (updater->done()) {
                if (doneAt == 0) doneAt = now;
                else if (now - doneAt >= kRestartAfterMs) boot::restart();
            }
        }
        if (now - toldAt >= 10'000) {
            toldAt = now;
            tellChecks();
        }
        vTaskDelay(pdMS_TO_TICKS(20));
    }
}
}  // namespace

extern "C" void app_main() {
    boot::start();
    boot::at(Boots::Notes);
    // Tutti e tre leggono la memoria del programma. Se a fermarsi è stata lei, o se si è fermato anche il modo minimo, non la si tocca più: se no si ripartirebbe per sempre.
    if (!boot::bare() && !(boot::minimal() && boot::failed() == Boots::Notes)) {
        openStorage();
        radio::recall();
        // Un firmware in prova che non parte torna a quello di prima, invece di restare nel modo minimo.
        trial::start();
    }
    radioTries.wake(boot::fresh(), boot::program());
    ESP_LOGI(TAG, "versione %s, chip %u", esp_app_get_description()->version, board::revision());
    if (boot::minimal()) minimalMode();

    board::start();
    board::startSenses();

    boot::at(Boots::Sheets);
    uint32_t* sheets[2];
    for (uint32_t*& s : sheets) {
        s = static_cast<uint32_t*>(heap_caps_aligned_alloc(128, Sheet::pixels(Screen::kSheet) * sizeof(uint32_t), MALLOC_CAP_SPIRAM));
        if (s == nullptr) boot::fail("la memoria esterna non basta");
    }
    boot::at(Boots::Display);
    updater = std::make_unique<FlashUpdater>(board::revision());
    screen = std::make_unique<Screen>(sessionConfig([] { return screen->turn(); }), sheets);
    screen->onForgetPhone = radio::forget;
    screen->turn(savedTurn());
    screen->onTurn = saveTurn;
    screen->onRepairRadio = [] { repairWanted = true; };
    boot::at(Boots::Strips);
    painter = std::make_unique<Painter>(*screen);
    boot::at(Boots::Tasks);
    if (xTaskCreatePinnedToCore(mapTask, "mappa", kStack, nullptr, 2, &mapper, 0) != pdPASS) boot::fail("il compito mappa non parte");
    if (xTaskCreatePinnedToCore(screenTask, "schermo", kStack, nullptr, 5, nullptr, 1) != pdPASS) boot::fail("il compito schermo non parte");
    startRadio();
}
