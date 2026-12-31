/**
 * Il firmware del display: mette insieme la scheda, il Bluetooth e lo schermo di components/minimap.
 *   nucleo 1  "schermo"  legge il Bluetooth e il dito, prepara il fotogramma e ne disegna le strisce
 *   nucleo 0  "strisce"  disegna l'altra metà delle strisce
 *   nucleo 0  "mappa"    prepara il foglio della mappa nel tempo che avanza
 *   la PPA               porta le strisce finite all'immagine del pannello, vedi writer.h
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
#include "esp_cpu.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_random.h"
#include "esp_rom_sys.h"
#include "esp_system.h"
#include "esp_task_wdt.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"
#include "minimap/attempts.h"
#include "minimap/memory.h"
#include "minimap/pixels.h"
#include "minimap/screen.h"
#include "minimap/speed.h"
#include "nvs.h"
#include "nvs_flash.h"
#include "radio.h"
#include "updater.h"
#include "writer.h"

using namespace minimap;

namespace {
const char* const TAG = "minimap";
/** Righe di una striscia: 16 invece di 24 costa lo stesso tempo e lascia 70 KB di memoria del chip alla radio. */
constexpr int kRows = 16;
/** 30 fotogrammi al secondo quando qualcosa si muove, 10 quando cambia solo una scritta. Se è tutto uguale non si ridisegna, tranne una volta al secondo per prudenza. */
constexpr uint32_t kFrameMs = 33, kStillMs = 100, kSameMs = 1000;
/** Di quanto lavora si riposa almeno: una parte su cinque. Serve a chi prepara la mappa, se no ne arriverebbe una nuova in ritardo. */
constexpr uint32_t kRest = 5;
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

uint32_t cycles() { return esp_cpu_get_cycle_count(); }

/** Disegna un fotogramma con tutti e due i nuclei: ognuno prende la prossima striscia libera. */
class Painter {
public:
    Painter() {
        // I due che disegnano toccano questa memoria di continuo: sta nella memoria del chip. Il conto è in LEGGIMI.md.
        for (std::unique_ptr<Worker>& w : workers_) w = std::make_unique<Worker>();
        for (int i = 0; i < 2; i++) pixels_[i] = static_cast<uint32_t*>(takeMemory(Memory::Fast, kStrip));
        // Con una striscia in più nessuno dei due aspetta la PPA. Senza, si aspetta un po' di più.
        if (writer::on()) pixels_[2] = static_cast<uint32_t*>(heap_caps_aligned_alloc(64, kStrip, MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA));
        free_ = xQueueCreate(kStrips, sizeof(uint8_t));
        if (free_ == nullptr) boot::fail("manca la memoria per le strisce");
        spare = free_;
        writer::done = [](void* what) {
            const uintptr_t n = reinterpret_cast<uintptr_t>(what);
            // Una risposta arrivata dopo che ci si è rinunciato non conta: quella striscia è già di qualcun altro.
            if (n >= kStrips || !lent[n].exchange(false)) return false;
            const uint8_t i = static_cast<uint8_t>(n);
            BaseType_t woken = pdFALSE;
            xQueueSendFromISR(spare, &i, &woken);
            return woken == pdTRUE;
        };
        refill();
        if (xTaskCreatePinnedToCore([](void* me) { static_cast<Painter*>(me)->help(); }, "strisce", kStack, this, 5, &helper_, 0) != pdPASS) boot::fail("il compito strisce non parte");
    }
    /** Dà true se l'immagine l'hanno scritta i processori. */
    bool paint(const Screen& screen, uint8_t* image) {
        if (writer::on()) {
            once(screen, image, true);
            if (writer::on()) return false;
            gather();
        }
        // Anche quando la PPA ha smesso a metà: si rifà tutto da capo.
        once(screen, image, false);
        return true;
    }
    TaskHandle_t helper() const { return helper_; }

    /** Quanto ci hanno messo tutti e due insieme, dall'ultima volta, e quanto hanno aspettato la PPA. */
    Phases phases() {
        Phases sum;
        for (const std::unique_ptr<Worker>& w : workers_) {
            sum.map += w->phases.map;
            sum.lines += w->phases.lines;
            sum.signs += w->phases.signs;
            sum.write += w->phases.write;
            w->phases.clear();
        }
        return sum;
    }

private:
    static constexpr size_t kStrip = board::kSide * kRows * sizeof(uint32_t);
    static constexpr int kStrips = 3;
    /** Per una striscia le basta un decimo di millisecondo. */
    static constexpr uint32_t kPpaMs = 500;
    struct Worker {
        Raster raster{board::kSide, kRows, Memory::Fast};
        Phases phases{cycles};
    };
    /** Tutte le strisce tornano libere. */
    void refill() {
        xQueueReset(free_);
        for (uint8_t i = 0; i < kStrips; i++) if (pixels_[i] != nullptr && !lent[i]) xQueueSend(free_, &i, 0);
    }
    /**
     * La PPA ha smesso, ma può avere ancora dei lavori in coda: leggerebbe strisce già riscritte, e le metterebbe nel posto di quelle di prima. Si aspetta che le renda;
     * una che non torna non si usa più. Se non ne tornano almeno due non si può fare altro che riprenderle.
     */
    void gather() {
        const auto out = [this] {
            int n = 0;
            for (int i = 0; i < kStrips; i++) n += pixels_[i] != nullptr && lent[i];
            return n;
        };
        for (uint32_t from = millis(); out() > 0 && millis() - from < kPpaMs;) vTaskDelay(1);
        const int all = pixels_[2] != nullptr ? 3 : 2;
        for (int i = 0; i < all; i++) if (all - out() < 2) lent[i] = false;
        refill();
    }
    void once(const Screen& screen, uint8_t* image, bool ppa) {
        screen_ = &screen;
        image_ = image;
        ppa_ = ppa;
        turned_ = screen.upsideDown();
        next_ = 0;
        caller_ = xTaskGetCurrentTaskHandle();
        xTaskNotifyGive(helper_);
        strips(0);
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
        if (!ppa) return;
        // Il fotogramma è finito quando la PPA ha restituito tutte le strisce.
        uint8_t all[kStrips];
        const int most = pixels_[2] != nullptr ? 3 : 2;
        for (int i = 0; i < most; i++) if (!take(all[i])) return;
        for (int i = 0; i < most; i++) xQueueSend(free_, &all[i], 0);
    }
    bool take(uint8_t& i) {
        // I processori la restituiscono sempre.
        if (xQueueReceive(free_, &i, ppa_ ? pdMS_TO_TICKS(kPpaMs) : portMAX_DELAY) == pdTRUE) return true;
        writer::broken("non risponde più");
        return false;
    }
    void help() {
        while (true) {
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
            strips(1);
            xTaskNotifyGive(caller_);
        }
    }
    void strips(int who) {
        Worker& w = *workers_[who];
        uint32_t since = cycles();
        uint8_t mine = 0;
        while (take(mine)) {
            const int y = next_.fetch_add(kRows);
            if (y >= board::kSide) {
                xQueueSend(free_, &mine, 0);
                break;
            }
            uint32_t* const pixels = pixels_[mine];
            w.phases.add(&Phases::write, since);
            w.raster.strip(y, kRows);
            screen_->draw(w.raster, pixels, &w.phases);
            since = cycles();
            if (ppa_) {
                lent[mine] = true;
                if (writer::send(who, pixels, image_, y, kRows, turned_, reinterpret_cast<void*>(static_cast<uintptr_t>(mine)))) continue;
                lent[mine] = false;
                writer::broken("ha rifiutato una striscia");
                return;
            }
            for (int k = 0; k < kRows; k++) {
                const int row = turned_ ? board::kSide - 1 - (y + k) : y + k;
                packRow(pixels + k * board::kSide, reinterpret_cast<uint32_t*>(image_ + row * board::kSide * board::kPixelBytes), board::kSide, turned_);
            }
            xQueueSend(free_, &mine, 0);
        }
        w.phases.add(&Phases::write, since);
    }

    static_assert(board::kSide % kRows == 0);
    static inline QueueHandle_t spare = nullptr;
    /** Quelle che ha in mano la PPA. */
    static inline std::atomic<bool> lent[kStrips] = {};
    const Screen* screen_ = nullptr;
    std::unique_ptr<Worker> workers_[2];
    uint32_t* pixels_[kStrips] = {};
    QueueHandle_t free_ = nullptr;
    uint8_t* image_ = nullptr;
    bool turned_ = false, ppa_ = false;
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
/** Se il programma si ferma due volte di fila con la PPA accesa si prova senza: vedi writer.h. */
RTC_NOINIT_ATTR Attempts writerTries;
constexpr uint32_t kWriterTries = 2;
/** Una manciata di giri del pannello, che ne fa circa 130 al secondo. */
constexpr uint32_t kCalmMs = 50;
std::atomic<uint8_t> framesPerSecond{0};
std::atomic<uint32_t> slowestMap{0};

/** Come è andata l'accensione, su una riga che la pagina di installazione sa leggere. La causa sta in fondo: può avere degli spazi. */
void tellChecks() {
    ESP_LOGI(TAG, "PROVA tocco=%s radio=%s versione=%s bluetooth=%s pannello=%s avvio=%s causa=%s", board::touches() ? "si" : "no", radioFound == Checks::Good ? "si" : "no",
             radioFound == Checks::Good ? radio::version().c_str() : "", bluetoothOn == Checks::Good ? "si" : "no", board::shows() ? "si" : "no", boot::minimal() ? "minimo" : "completo",
             boot::minimal() || (board::shows() && bluetoothOn == Checks::Bad) ? boot::cause() : board::trouble());
}

/** Perché l'immagine la portano i processori anche se la PPA funziona. Finisce negli appunti: i numeri non si cambiano. */
enum class NoPpa : uint8_t { Fine, Starves, Stops, Silent, ByHand };
const char* const kNoPpa[] = {"", "toglieva dati al pannello", "con lei il programma si fermava, senza no", "aveva smesso di rispondere", "scelto a mano"};
void saveNoPpa(NoPpa why);

/**
 * Quante volte ci si è accorti che il pannello era rimasto senza pixel, guardando dopo ogni fotogramma e dopo ogni pausa: con la PPA che scriveva, con i processori, o
 * mentre nessuno dei due scriveva e all'accensione. Le ultime due vogliono dire che il problema non è la PPA.
 */
struct Starved {
    enum By : uint8_t { Ppa, Hand, Other };
    uint32_t times[3] = {};
    /** Succede anche quando nessuno disegna: allora non vuol dire niente di chi disegna. */
    bool deaf = false;
    uint32_t lastAt = 0;

    bool look(By by) {
        if (!board::starved()) return false;
        lastAt = millis();
        static const char* const kBy[] = {"mentre scriveva la PPA", "mentre scrivevano i processori", "mentre nessuno disegnava"};
        if (times[by]++ == 0) ESP_LOGW(TAG, "il pannello è rimasto senza dati %s", kBy[by]);
        if (by == Ppa && !deaf && writer::on()) {
            writer::broken(writer::kStarves);
            saveNoPpa(NoPpa::Starves);
        }
        return true;
    }
} starved;
/** Questa volta si è partiti senza PPA perché con lei il programma si era fermato: se così va, la colpa era sua. */
bool withoutPpa = false;

/** Dopo un minuto senza guai quello che è successo prima non conta più. Le prove della radio invece solo se è accesa: se si va avanti senza, si va avanti senza. */
bool settled(uint32_t now) {
    static bool forgiven = false, written = false;
    if (bluetoothOn == Checks::Wait || now - readyAt < Boots::kStableMs) return false;
    if (!written && (writer::on() || withoutPpa) && (starved.lastAt == 0 || now - starved.lastAt >= Boots::kStableMs)) {
        written = true;
        if (withoutPpa) saveNoPpa(NoPpa::Stops);
        else writerTries.passed();
    }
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

extern const uint8_t tripFrom[] asm("_binary_viaggio_bin_start"), tripTo[] asm("_binary_viaggio_bin_end");

/** La prova di velocità, dal tasto fino a quando si chiudono i risultati. */
class SpeedTrial {
public:
    void ask() { asked_ = true; }
    /** Un tocco: la ferma, o chiude i risultati. */
    void touched() { stop_ = true; }
    /** Da chiamare a ogni giro, dopo [Screen::plan] dello schermo vero. Lo schermo da disegnare, o nullptr se è quello vero. */
    Screen* tick(uint32_t now) {
        if (asked_ && test_ == nullptr) begin();
        asked_ = false;
        // Un telefono che arriva, un codice da leggere o un guasto contano di più.
        const Screen::View::Notice n = screen->view().notice;
        if (test_ != nullptr && (stop_ || (n != Screen::View::Check && n != Screen::View::Sheet))) end();
        stop_ = false;
        if (test_ == nullptr) return nullptr;
        const bool was = test_->done();
        const bool draw = test_->tick(now);
        if (draw) writer::use(test_->run().dma);
        else writer::use(true);
        if (!draw) screen->sheet(test_->lines());
        if (test_->done() && !was) {
            results_ = test_->report();
            tell();
        }
        return draw ? &test_->screen() : nullptr;
    }
    void painted(int64_t us, bool byHand, bool starving) {
        const uint32_t now = millis();
        test_->painted(static_cast<uint32_t>(us), now, byHand, starving);
        // Leggere la temperatura e contare la memoria porta via tempo: ogni tanto basta.
        if (now - lookedAt_ < 1000) return;
        lookedAt_ = now;
        test_->state(static_cast<int>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024), board::celsius());
    }
    bool running() const { return test_ != nullptr && test_->running(); }
    /** I risultati si ripetono: chi li deve leggere può collegare il cavo dopo. */
    void tell() const {
        for (const std::string& l : results_) ESP_LOGI(TAG, "%s", l.c_str());
    }
    /** Da chi prepara la mappa. */
    bool build() {
        const std::lock_guard<std::mutex> lock(mutex_);
        return test_ != nullptr && test_->build();
    }

private:
    void begin() {
        for (uint32_t*& s : sheets_) s = static_cast<uint32_t*>(heap_caps_aligned_alloc(128, Sheet::pixels(Screen::kSheet) * sizeof(uint32_t), MALLOC_CAP_SPIRAM));
        if (sheets_[0] == nullptr || sheets_[1] == nullptr) {
            ESP_LOGE(TAG, "manca la memoria per la prova di velocità");
            release();
            return;
        }
        ESP_LOGI(TAG, "comincia la prova di velocità");
        // L'ultima ripete la prima nell'altro modo, per sapere quale dei due conviene davvero.
        const bool ppa = writer::on();
        std::vector<Speed::Run> runs = {{0, ppa}, {1, ppa}, {2, ppa}, {3, ppa}};
        if (ppa) runs.push_back({0, false});
        const std::lock_guard<std::mutex> lock(mutex_);
        test_ = std::make_unique<Speed>(tripFrom, static_cast<size_t>(tripTo - tripFrom), sheets_, runs);
    }
    void end() {
        {
            const std::lock_guard<std::mutex> lock(mutex_);
            test_ = nullptr;
        }
        release();
        writer::use(true);
        screen->sheet({});
        ESP_LOGI(TAG, "finita la prova di velocità");
    }
    void release() {
        for (uint32_t*& s : sheets_) {
            heap_caps_free(s);
            s = nullptr;
        }
    }
    std::mutex mutex_;
    std::unique_ptr<Speed> test_;
    uint32_t* sheets_[2] = {};
    std::vector<std::string> results_;
    bool asked_ = false, stop_ = false;
    uint32_t lookedAt_ = 0;
};
SpeedTrial speedTrial;

/** Dove se ne va il tempo: somme in microsecondi, dall'ultima volta che si è scritto. */
struct Spent {
    int64_t ready = 0, waiting = 0, painting = 0, showing = 0;
    int frames = 0;
    uint32_t refreshes = 0;

    void tell(uint32_t ms) {
        const Phases p = painter->phases();
        const uint32_t now = board::refreshes(), n = static_cast<uint32_t>(std::max(frames, 1));
        const auto each = [n](int64_t us) { return static_cast<unsigned>(us / n); };
        const auto both = [n](uint32_t cycles) { return static_cast<unsigned>(cycles / n / static_cast<uint32_t>(esp_rom_get_cpu_ticks_per_us())); };
        // I primi quattro sono tempo che passa; quelli tra parentesi lavoro dei due nuclei insieme, dentro il disegno.
        ESP_LOGI(TAG, "TEMPI us per fotogramma: prepara=%u aspetta-pannello=%u disegna=%u mostra=%u (mappa=%u linee=%u scritte=%u scrive=%u) scrive-con=%s pannello-al-secondo=%u senza-dati: ppa=%u processori=%u altro=%u", each(ready), each(waiting),
                 each(painting), each(showing), both(p.map), both(p.lines), both(p.signs), both(p.write), writer::on() ? "ppa" : "processori", static_cast<unsigned>((now - refreshes) * 1000ull / std::max<uint32_t>(ms, 1)),
                 static_cast<unsigned>(starved.times[Starved::Ppa]), static_cast<unsigned>(starved.times[Starved::Hand]), static_cast<unsigned>(starved.times[Starved::Other]));
        *this = Spent();
        refreshes = now;
    }
};

void screenTask(void*) {
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_task_wdt_add(nullptr));
    // Quanti byte della sua pila un compito non ha mai toccato.
    const auto left = [](TaskHandle_t t) { return static_cast<unsigned>(uxTaskGetStackHighWaterMark(t)); };
    uint32_t drawnAt = millis() - kSameMs, countedAt = drawnAt, doneAt = 0, longest = 0;
    int tells = 0;
    Spent spent;
    while (true) {
        esp_task_wdt_reset();
        const uint32_t now = millis();
        const int64_t from = esp_timer_get_time();
        starved.look(Starved::Other);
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
        c.writes = writer::on() ? "PPA accesa" : "PPA spenta";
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
        Screen* const racing = speedTrial.tick(now);
        Screen& seen = racing != nullptr ? *racing : *screen;
        board::light(screen->brightness());

        const uint32_t since = now - drawnAt;
        const bool again = seen.changed() ? seen.lively() || down || since >= kStillMs : since >= kSameMs;
        if (again) {
            drawnAt = now;
            bool byHand = true, starving = false;
            const int64_t ready = esp_timer_get_time();
            if (board::shows()) {
                uint8_t* const image = board::image();
                const int64_t waited = esp_timer_get_time();
                const bool could = writer::on();
                byHand = painter->paint(seen, image);
                if (could && byHand && !writer::on()) saveNoPpa(NoPpa::Silent);
                const int64_t painted = esp_timer_get_time();
                board::show(byHand);
                starving = starved.look(byHand ? Starved::Hand : Starved::Ppa);
                spent.waiting += waited - ready;
                spent.painting += painted - waited;
                spent.showing += esp_timer_get_time() - painted;
            }
            spent.ready += ready - from;
            seen.shown();
            // L'altro schermo non sa che sul pannello non c'è più la sua immagine.
            if (racing != nullptr) screen->hidden();
            spent.frames++;
            longest = std::max(longest, millis() - now);
            if (racing != nullptr) speedTrial.painted(esp_timer_get_time() - from, byHand, starving);
        }
        if (now - countedAt >= 10'000) {
            framesPerSecond = static_cast<uint8_t>((spent.frames * 1000 + (now - countedAt) / 2) / (now - countedAt));
            ESP_LOGI(TAG, "%d fotogrammi al secondo%s, il più lento %u ms, mappa più lenta %u ms, %d gradi, liberi %u + %u KB, persi %u, pile %u %u %u", framesPerSecond.load(),
                     spent.frames <= 12 ? " (è tutto fermo)" : "", static_cast<unsigned>(longest), static_cast<unsigned>(slowestMap.exchange(0)), board::celsius(),
                     static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024), static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), mailbox.dropped.load(),
                     left(nullptr), left(painter->helper()), left(mapper));
            spent.tell(now - countedAt);
            // Con lo schermo nero questa riga è l'unica cosa che si può leggere: si ripete per chi collega il cavo dopo.
            if (!board::shows() && bluetoothOn != Checks::Wait) tellChecks();
            if (++tells % 6 == 0) speedTrial.tell();
            countedAt = now;
            longest = 0;
        }
        if (updater->done()) {
            // Il telefono deve fare in tempo a ricevere la conferma.
            if (doneAt == 0) doneAt = now;
            else if (now - doneAt >= kRestartAfterMs) boot::restart();
        }
        const uint32_t took = millis() - now;
        vTaskDelay(pdMS_TO_TICKS(std::max({took < kFrameMs ? kFrameMs - took : 0, took / kRest, uint32_t{1}})));
    }
}

void mapTask(void*) {
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_task_wdt_add(nullptr));
    while (true) {
        esp_task_wdt_reset();
        const uint32_t from = millis();
        if (screen->build() || speedTrial.build()) slowestMap = std::max(slowestMap.load(), millis() - from);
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

/** Sta insieme al programma per cui vale: uno nuovo la può riprovare. */
const char* const kNoPpaKey = "senza-ppa";

NoPpa savedNoPpa() {
    nvs_handle_t h;
    uint64_t v = 0;
    if (nvs_open(kChoices, NVS_READONLY, &h) != ESP_OK) return NoPpa::Fine;
    if (nvs_get_u64(h, kNoPpaKey, &v) != ESP_OK || static_cast<uint32_t>(v) != boot::program()) v = 0;
    nvs_close(h);
    const uint32_t why = static_cast<uint32_t>(v >> 32);
    return why < std::size(kNoPpa) ? static_cast<NoPpa>(why) : NoPpa::Fine;
}

void saveNoPpa(NoPpa why) {
    nvs_handle_t h;
    if (nvs_open(kChoices, NVS_READWRITE, &h) != ESP_OK) return;
    if (nvs_set_u64(h, kNoPpaKey, static_cast<uint64_t>(why) << 32 | boot::program()) != ESP_OK || nvs_commit(h) != ESP_OK) ESP_LOGE(TAG, "la scelta sulla PPA non si è potuta salvare");
    nvs_close(h);
}

/** Dalla prova dello schermo, tenendo premuto a lungo: si riparte con l'altro modo. */
void switchPpa() {
    const bool off = writer::on();
    ESP_LOGW(TAG, "scelto a mano: riparto %s la PPA", off ? "senza" : "con");
    saveNoPpa(off ? NoPpa::ByHand : NoPpa::Fine);
    writerTries.passed();
    boot::restart();
}

/** Accende la PPA, se si può. */
void startWriter() {
    const NoPpa why = savedNoPpa();
    if (why != NoPpa::Fine) {
        ESP_LOGW(TAG, "la PPA resta spenta: %s. Si cambia dalla prova dello schermo", kNoPpa[static_cast<size_t>(why)]);
        return;
    }
    if (!writerTries.begin(kWriterTries)) {
        withoutPpa = true;
        ESP_LOGW(TAG, "la PPA non si accende: con lei il programma si è fermato %u volte di fila", static_cast<unsigned>(kWriterTries));
        return;
    }
    // Quello che è successo accendendo il pannello non riguarda la PPA. Poi alcuni giri del pannello senza nessuno che disegna: lì deve avere sempre i suoi dati.
    starved.look(Starved::Other);
    // Una volta sola può essere ancora l'accensione: conta se succede ogni volta che si guarda.
    starved.deaf = true;
    for (int i = 0; i < 3 && starved.deaf; i++) {
        vTaskDelay(pdMS_TO_TICKS(kCalmMs));
        starved.deaf = starved.look(Starved::Other);
    }
    if (starved.deaf) ESP_LOGW(TAG, "il pannello resta senza dati anche quando nessuno disegna: la PPA non c'entra");
    if (writer::start(starved.deaf) == writer::kStarves) {
        starved.times[Starved::Ppa]++;
        starved.lastAt = millis();
        saveNoPpa(NoPpa::Starves);
    }
    // Dopo, nella stessa prova, hanno scritto i processori.
    starved.look(Starved::Hand);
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
    // Contano solo le partenze finite male: chi riavvia per riprovare la radio non c'entra, e nemmeno la radio che cade.
    writerTries.wake(boot::fresh() || boot::cause()[0] == 0 || boot::radioFell(), boot::program());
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
    screen->onSpeed = [] { speedTrial.ask(); };
    screen->onSwitchWriter = switchPpa;
    screen->onSheetTouched = [] { speedTrial.touched(); };
    boot::at(Boots::Strips);
    if (board::shows()) startWriter();
    painter = std::make_unique<Painter>();
    boot::at(Boots::Tasks);
    if (xTaskCreatePinnedToCore(mapTask, "mappa", kStack, nullptr, 2, &mapper, 0) != pdPASS) boot::fail("il compito mappa non parte");
    if (xTaskCreatePinnedToCore(screenTask, "schermo", kStack, nullptr, 5, nullptr, 1) != pdPASS) boot::fail("il compito schermo non parte");
    startRadio();
}
