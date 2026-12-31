#include "minimap/speed.h"

#include <algorithm>
#include <cstdio>
#include <cstring>

namespace minimap {

namespace {
const char* const kSides[] = {"Prese in alto", "Prese a sinistra", "Prese in basso", "Prese a destra"};
/** Un pacchetto registrato: l'ora in millisecondi, quanti byte, i byte. */
constexpr size_t kHead = 5;

uint32_t word(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, sizeof v);
    return v;
}
}  // namespace

Speed::Speed(const uint8_t* trip, size_t size, uint32_t* sheets[2], std::vector<Run> runs) : trip_(trip), size_(size), sheets_{sheets[0], sheets[1]} {
    for (const Run& r : runs) rows_.push_back({r});
}

void Speed::feed(uint32_t until) {
    while (next_ + kHead <= size_ && word(trip_ + next_) <= until) {
        const size_t n = trip_[next_ + 4];
        if (next_ + kHead + n > size_) break;
        if (n == 0) screen_->session().connect(244, word(trip_ + next_));
        else screen_->session().packet(trip_ + next_ + kHead, n, word(trip_ + next_));
        next_ += kHead + n;
    }
}

void Speed::prepare(uint32_t now) {
    SessionConfig c;
    c.hello = {1, kCapabilities, Screen::kSide, Screen::kSide, 8192, 4 * 1024 * 1024, 32767, 301, "", ""};
    c.send = [](const Bytes&) { return true; };
    c.status = [] { return Status{}; };
    // Finché un altro compito prepara un foglio, quello schermo non si può togliere.
    const std::lock_guard<std::mutex> lock(mutex_);
    screen_ = std::make_unique<Screen>(std::move(c), sheets_);
    screen_->turn(rows_[at_].run.turn);
    next_ = 0;
    feed(kFromMs);
    preparedAt_ = now;
}

bool Speed::tick(uint32_t now) {
    if (done()) return false;
    if (startedAt_ == 0) {
        if (preparedAt_ == 0) {
            prepare(now == 0 ? 1 : now);
            return false;
        }
        // Il tempo del viaggio è fermo: si aspetta la mappa, e che siano pronti tutti i nomi, che arrivano due alla volta.
        screen_->session().tick(kFromMs);
        screen_->plan(kFromMs);
        const uint32_t waited = now - preparedAt_;
        if (waited < kLeastWaitMs || (!screen_->view().map && waited < kMostWaitMs)) return false;
        startedAt_ = paintedAt_ = now == 0 ? 1 : now;
        redone_ = false;
        maps_ = 0;
    }
    Row& r = rows_[at_];
    r.ms = now - startedAt_;
    r.maps = maps_;
    if (r.ms >= kRunMs) {
        at_++;
        startedAt_ = preparedAt_ = 0;
        const std::lock_guard<std::mutex> lock(mutex_);
        screen_ = nullptr;
        return false;
    }
    if (!redone_ && r.ms >= kRunMs / 2) {
        redone_ = true;
        screen_->redo();
    }
    const uint32_t then = kFromMs + r.ms;
    feed(then);
    screen_->session().tick(then);
    screen_->plan(then);
    return true;
}

void Speed::painted(uint32_t us, uint32_t now, bool byHand, bool starving) {
    if (startedAt_ == 0) return;
    Row& r = rows_[at_];
    r.frames++;
    if (byHand) r.run.dma = false;
    if (starving) r.starved++;
    r.work += us;
    r.worst = std::max(r.worst, us);
    r.gap = std::max(r.gap, now - paintedAt_);
    paintedAt_ = now;
}

void Speed::state(int freeKb, int celsius) {
    if (at_ >= rows_.size()) return;
    rows_[at_].freeKb = freeKb;
    rows_[at_].celsius = celsius;
}

bool Speed::build() {
    const std::lock_guard<std::mutex> lock(mutex_);
    if (screen_ == nullptr || !screen_->build()) return false;
    maps_++;
    return true;
}

std::vector<std::string> Speed::lines() const {
    char text[96];
    if (!done()) {
        snprintf(text, sizeof text, "Parte %u di %u", static_cast<unsigned>(at_ + 1), static_cast<unsigned>(rows_.size()));
        return {"Prova di velocità", text, kSides[rows_[at_].run.turn], "L'immagine si gira da sola: è normale", "Un tocco la ferma"};
    }
    std::vector<std::string> out = {"Immagini al secondo"};
    for (const Row& r : rows_) {
        snprintf(text, sizeof text, "%s%s: %.0f, media %u ms, peggiore %u", kSides[r.run.turn], &r != &rows_.front() && r.run.dma != rows_.front().run.dma ? " (altro modo)" : "",
                 static_cast<double>(r.perSecond()), static_cast<unsigned>((r.mean() + 500) / 1000), static_cast<unsigned>((r.worst + 500) / 1000));
        out.push_back(text);
    }
    snprintf(text, sizeof text, "Memoria %d KB, %d gradi", rows_.back().freeKb, rows_.back().celsius);
    out.push_back(text);
    int starved = 0;
    for (const Row& r : rows_) starved += r.starved;
    if (starved > 0) {
        snprintf(text, sizeof text, "Pannello senza dati %d volte", starved);
        out.push_back(text);
    }
    out.push_back("Copia i messaggi dalla pagina");
    out.push_back("Tocca per chiudere");
    return out;
}

std::vector<std::string> Speed::report() const {
    std::vector<std::string> out;
    for (const Row& r : rows_) {
        char text[240];
        snprintf(text, sizeof text, "VELOCITA verso=%d scrive=%s al-secondo=%.1f media-us=%u peggiore-us=%u pausa-ms=%u fotogrammi=%d mappe-nuove=%d senza-dati=%d memoria-kb=%d gradi=%d", r.run.turn * 90, r.run.dma ? "ppa" : "processori",
                 static_cast<double>(r.perSecond()), static_cast<unsigned>(r.mean()), static_cast<unsigned>(r.worst), static_cast<unsigned>(r.gap), r.frames, r.maps, r.starved, r.freeKb, r.celsius);
        out.push_back(text);
    }
    return out;
}

}  // namespace minimap
