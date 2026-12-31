/**
 * Gli aggiornamenti del firmware su una scheda finta (finti/scheda.h): il codice provato è quello vero, main/updater.cpp.
 * La domanda è una sola: qualunque cosa succeda, il display parte ancora e si può ancora aggiornare?
 */
#include <cstring>
#include <iostream>
#include <map>
#include <random>
#include <string>
#include <vector>

#include "../main/boot.h"
#include "../main/updater.h"

using minimap::Bytes;
using minimap::UpdateBegin;
using minimap::Updater;

namespace {

struct Restart {};
struct PowerCut {};

constexpr uint32_t kSize = 64 * 1024;
const esp_partition_t kCopies[2] = {{0x20000, kSize}, {0x420000, kSize}};

struct Flash {
    std::vector<uint8_t> copy[2];
    enum State { Unknown, New, Pending, Valid, Aborted } state[2] = {Valid, Unknown};
    int boot = 0;
    /** La scelta tra le due copie è vuota: si è installato con il cavo. */
    bool noChoice = false;
    std::map<std::string, uint32_t> notes;
} flash;
int running = 0;
esp_reset_reason_t reason = ESP_RST_POWERON;
size_t writing = 0;
bool badFlash = false;
/** Dopo quante scritture si stacca la corrente; -1 mai. */
int cutAfter = -1;

void touchFlash() {
    if (cutAfter == 0) throw PowerCut();
    if (cutAfter > 0) cutAfter--;
}

/** Un firmware finto: intestazione, un numero di versione, il contenuto e alla fine un controllo. */
Bytes image(uint8_t version, uint16_t revMin = 300, uint16_t revMax = 399, uint16_t chip = 18, size_t size = 5000) {
    Bytes b(size, version);
    esp_image_header_t h = {};
    h.magic = ESP_IMAGE_HEADER_MAGIC;
    h.chip_id = chip;
    h.min_chip_rev_full = revMin;
    h.max_chip_rev_full = revMax;
    memcpy(b.data(), &h, sizeof h);
    uint8_t sum = 0;
    for (size_t i = 0; i + 1 < size; i++) sum = static_cast<uint8_t>(sum * 31 + b[i]);
    b.back() = sum;
    return b;
}
bool whole(const std::vector<uint8_t>& b) {
    if (b.size() < 100) return false;
    uint8_t sum = 0;
    for (size_t i = 0; i + 1 < b.size(); i++) sum = static_cast<uint8_t>(sum * 31 + b[i]);
    return b.back() == sum;
}
int version() { return flash.copy[running][50]; }

UpdateBegin announce(const Bytes& b) {
    UpdateBegin m{0, static_cast<uint32_t>(b.size()), {}, "prova"};
    mbedtls_sha256_context c;
    mbedtls_sha256_starts(&c, 0);
    mbedtls_sha256_update(&c, b.data(), b.size());
    mbedtls_sha256_finish(&c, m.sha256.data());
    return m;
}

/** Come il programma di avvio di ESP-IDF con il ritorno alla versione di prima: chi non si dichiara buono alla prima accensione non ha una seconda possibilità. */
void bootloader(esp_reset_reason_t why) {
    reason = why;
    int b = flash.boot;
    if (flash.state[b] == Flash::Pending) flash.state[b] = Flash::Aborted;
    if (flash.state[b] == Flash::Aborted || !whole(flash.copy[b])) b = 1 - b;
    if (!whole(flash.copy[b])) throw std::runtime_error("nessun firmware intero: display da buttare");
    flash.boot = b;
    if (flash.state[b] == Flash::New) flash.state[b] = Flash::Pending;
    running = b;
}

/** Accensione: finché il firmware chiede di riavviarsi, si riavvia. */
void powerOn(esp_reset_reason_t why = ESP_RST_POWERON) {
    for (int i = 0; i < 10; i++) {
        bootloader(why);
        try {
            trial::start();
            return;
        } catch (const Restart&) {
            why = ESP_RST_SW;
        }
    }
    throw std::runtime_error("si riavvia all'infinito");
}

Updater::Error send(FlashUpdater& u, const Bytes& b, size_t upTo = SIZE_MAX, size_t block = 500) {
    uint32_t at = 0;
    if (const auto e = u.begin(announce(b), at)) return e;
    while (at < std::min(b.size(), upTo)) {
        const size_t n = std::min({block, b.size() - at, upTo - at});
        if (const auto e = u.write(at, &b[at], n)) return e;
        at += static_cast<uint32_t>(n);
    }
    return at < b.size() ? Updater::None : u.finish();
}

void fresh() {
    flash = {};
    flash.copy[0] = image(1);
    cutAfter = -1;
    badFlash = false;
    powerOn();
}
/** Installa la versione 2 e riavvia, come fa il display. */
void update() {
    fresh();
    FlashUpdater u(301);
    if (send(u, image(2)) != Updater::None || !u.done()) throw std::runtime_error("aggiornamento non riuscito");
    powerOn(ESP_RST_SW);
}
/** Il telefono si collega; il saluto riesce o no. */
void phone(bool greets) {
    try {
        trial::phoneConnected();
        if (greets) trial::passed();
        trial::phoneGone();
    } catch (const Restart&) {
        powerOn(ESP_RST_SW);
    }
}

int bad = 0;
void check(const char* what, bool good) {
    std::cout << (good ? "sì  " : "NO  ") << what << "\n";
    bad += !good;
}
}  // namespace

// ---------------------------------------------------------------- la scheda finta

const esp_partition_t* esp_ota_get_running_partition() { return &kCopies[running]; }
const esp_partition_t* esp_ota_get_next_update_partition(const esp_partition_t*) { return &kCopies[1 - running]; }
esp_err_t esp_ota_begin(const esp_partition_t*, size_t, esp_ota_handle_t* out) {
    touchFlash();
    flash.copy[1 - running].clear();
    flash.state[1 - running] = Flash::Unknown;
    writing = 0;
    *out = 1;
    return ESP_OK;
}
esp_err_t esp_ota_write(esp_ota_handle_t, const void* data, size_t n) {
    touchFlash();
    const auto* p = static_cast<const uint8_t*>(data);
    auto& c = flash.copy[1 - running];
    c.insert(c.end(), p, p + n);
    if (badFlash && c.size() == 3000) c[2500] ^= 4;
    return ESP_OK;
}
esp_err_t esp_ota_end(esp_ota_handle_t) { return whole(flash.copy[1 - running]) ? ESP_OK : ESP_FAIL; }
esp_err_t esp_ota_abort(esp_ota_handle_t) { return ESP_OK; }
esp_err_t esp_ota_set_boot_partition(const esp_partition_t* p) {
    touchFlash();
    const int i = p == &kCopies[1];
    if (!whole(flash.copy[i])) return ESP_FAIL;
    flash.boot = i;
    flash.noChoice = false;
    flash.state[i] = Flash::New;
    return ESP_OK;
}
esp_err_t esp_ota_mark_app_valid_cancel_rollback() {
    touchFlash();
    flash.state[running] = Flash::Valid;
    return ESP_OK;
}
esp_err_t esp_ota_get_state_partition(const esp_partition_t*, esp_ota_img_states_t* state) {
    if (flash.noChoice) return ESP_ERR_NOT_FOUND;
    *state = ESP_OTA_IMG_VALID;
    return ESP_OK;
}
esp_reset_reason_t esp_reset_reason() { return reason; }
void esp_restart() { throw Restart(); }
// Il conto delle partenze ha le sue prove in tentativi.cpp.
namespace boot {
void stable() {}
void restart() { esp_restart(); }
}  // namespace boot

esp_err_t nvs_open(const char*, nvs_open_mode_t, nvs_handle_t* out) { return *out = 1, ESP_OK; }
esp_err_t nvs_get_u32(nvs_handle_t, const char* key, uint32_t* out) {
    const auto i = flash.notes.find(key);
    if (i == flash.notes.end()) return ESP_FAIL;
    *out = i->second;
    return ESP_OK;
}
esp_err_t nvs_set_u32(nvs_handle_t, const char* key, uint32_t v) {
    // Ognuno si scrive da solo: la corrente può mancare anche tra uno e l'altro.
    touchFlash();
    flash.notes[key] = v;
    return ESP_OK;
}
esp_err_t nvs_commit(nvs_handle_t) { return ESP_OK; }
void nvs_close(nvs_handle_t) {}

void mbedtls_sha256_init(mbedtls_sha256_context*) {}
int mbedtls_sha256_starts(mbedtls_sha256_context* c, int) {
    for (uint64_t i = 0; i < 4; i++) c->h[i] = 14695981039346656037ull + i;
    return 0;
}
int mbedtls_sha256_update(mbedtls_sha256_context* c, const uint8_t* p, size_t n) {
    for (size_t i = 0; i < n; i++) {
        for (uint64_t& h : c->h) h = (h ^ p[i]) * 1099511628211ull;
    }
    return 0;
}
int mbedtls_sha256_finish(mbedtls_sha256_context* c, uint8_t* out) { return memcpy(out, c->h, 32), 0; }
void mbedtls_sha256_free(mbedtls_sha256_context*) {}

// ---------------------------------------------------------------- le prove

int main() {
    update();
    phone(true);
    for (int i = 0; i < 10; i++) powerOn(ESP_RST_PANIC);
    for (int i = 0; i < 10; i++) phone(false);
    check("aggiornato e salutato: resta la versione nuova, qualunque cosa succeda dopo", version() == 2);

    update();
    for (int i = 0; i < 100; i++) powerOn(i % 3 == 0 ? ESP_RST_BROWNOUT : ESP_RST_POWERON);
    check("cento accensioni senza telefono non contano", version() == 2);
    phone(true);
    check("e poi il saluto lo conferma", version() == 2);

    update();
    powerOn(ESP_RST_PANIC);
    powerOn(ESP_RST_TASK_WDT);
    const bool still = version() == 2;
    powerOn(ESP_RST_SW);
    check("al terzo riavvio da solo torna quella di prima, non prima del terzo", still && version() == 1);
    for (int i = 0; i < 20; i++) powerOn(ESP_RST_PANIC);
    check("quella di prima non è in prova: non si torna a quella difettosa", version() == 1);
    FlashUpdater again(301);
    check("e si può aggiornare di nuovo", send(again, image(3)) == Updater::None && (powerOn(ESP_RST_SW), version() == 3));

    // Due aggiornamenti: quello in prova sta nella prima copia, dove poi scrive anche il cavo. Gli appunti restano.
    update();
    phone(true);
    FlashUpdater third(301);
    const bool sent = send(third, image(3)) == Updater::None;
    powerOn(ESP_RST_SW);
    const bool first = running == 0 && version() == 3;
    flash.copy[0] = image(4);
    flash.noChoice = true;
    powerOn();
    for (int i = 0; i < 5; i++) powerOn(ESP_RST_PANIC);
    for (int i = 0; i < 5; i++) phone(false);
    check("installato con il cavo sopra un aggiornamento in prova, tenendo gli appunti: resta quello del cavo", sent && first && version() == 4);

    update();
    phone(false);
    phone(false);
    const bool yet = version() == 2;
    phone(false);
    check("al terzo collegamento senza saluto torna quella di prima, non prima del terzo", yet && version() == 1);

    update();
    trial::tick(trial::kLongestMs - 1);
    const bool waits = version() == 2;
    try {
        trial::tick(trial::kLongestMs);
    } catch (const Restart&) {
        powerOn(ESP_RST_SW);
    }
    check("mezz'ora acceso senza nessun saluto: torna quella di prima, non un attimo prima", waits && version() == 1);
    update();
    phone(true);
    trial::tick(trial::kLongestMs * 5);
    check("dopo il saluto può restare acceso quanto vuole", version() == 2);

    update();
    powerOn(ESP_RST_PANIC);
    bootloader(ESP_RST_PANIC);
    check("dopo la prima accensione riuscita la prova la decide il display", version() == 2);
    fresh();
    FlashUpdater dead(301);
    send(dead, image(2));
    bootloader(ESP_RST_SW);
    powerOn(ESP_RST_PANIC);
    check("se si blocca prima ancora di cominciare torna indietro il programma di avvio", version() == 1);

    fresh();
    FlashUpdater u(301);
    check("firmware per i chip prima della 3.0: rifiutato", send(u, image(2, 100, 199)) == Updater::WrongChip);
    check("firmware per un altro chip: rifiutato", send(u, image(2, 0, 399, 13)) == Updater::WrongChip);
    check("una fotografia al posto del firmware: rifiutata", send(u, Bytes(4000, 0xff)) == Updater::WrongChip);
    check("troppo grande: rifiutato", send(u, image(2, 300, 399, 18, kSize + 1)) == Updater::NoRoom);
    uint32_t at = 0;
    const Bytes two = image(2), three = image(3);
    u.begin(announce(two), at);
    check("blocco fuori posto: rifiutato", u.write(500, &two[500], 500) == Updater::WrongPlace);
    check("FINE prima della fine: rifiutata", u.finish() == Updater::WrongPlace);
    u.write(0, two.data(), 2000);
    Bytes changed = two;
    changed[3000] ^= 1;
    u.write(2000, &changed[2000], 3000);
    check("un byte cambiato per strada: la SHA-256 non torna", u.finish() == Updater::BadHash);
    badFlash = true;
    check("memoria flash difettosa: trovata rileggendo", send(u, two) == Updater::BadHash);
    badFlash = false;
    check("dopo tutti questi errori la versione buona è ancora lì", (powerOn(), version() == 1));

    FlashUpdater r(301);
    send(r, two, 2300);
    r.begin(announce(two), at);
    check("collegamento caduto: riprende da dove era", at == 2300);
    r.begin(announce(three), at);
    check("un'altra versione: ricomincia da capo", at == 0);
    r.write(0, three.data(), three.size());
    check("e finisce", r.finish() == Updater::None && r.done());
    check("mentre sta per riavviarsi non ne accetta un'altra", r.begin(announce(two), at) == Updater::NotNow);

    // La corrente si stacca a ogni scrittura possibile, durante l'invio e nelle prime accensioni dopo.
    int cuts = 0, broken = 0;
    for (int n = 0; n < 200; n++) {
        fresh();
        cutAfter = n;
        bool cut = false;
        try {
            FlashUpdater x(301);
            send(x, two);
            powerOn(ESP_RST_SW);
            powerOn(ESP_RST_PANIC);
            phone(false);
            phone(false);
            phone(false);
        } catch (const PowerCut&) {
            cut = true;
        }
        cutAfter = -1;
        if (!cut) break;
        cuts++;
        try {
            powerOn();
            phone(false);
            FlashUpdater x(301);
            const uint8_t before = static_cast<uint8_t>(version());
            const bool fine = (before == 1 || before == 2) && send(x, three) == Updater::None && (powerOn(ESP_RST_SW), phone(true), powerOn(), version() == 3);
            broken += !fine;
        } catch (const std::exception& e) {
            std::cout << "    corrente staccata alla scrittura " << n << ": " << e.what() << "\n";
            broken++;
        }
    }
    check(("corrente staccata in " + std::to_string(cuts) + " momenti diversi: riparte sempre e si aggiorna ancora").c_str(), cuts > 20 && broken == 0);

    std::cout << (bad == 0 ? "tutto bene\n" : "ci sono difetti\n");
    return bad != 0;
}
