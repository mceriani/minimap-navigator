#include "boot.h"

#include <algorithm>
#include <cstdio>
#include <cstring>

#include "esp_app_desc.h"
#include "esp_attr.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_private/panic_internal.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "riscv/rvruntime-frames.h"

using minimap::Boots;

namespace {
const char* const TAG = "avvio";
RTC_NOINIT_ATTR Boots boots;
bool poweredNow = false;
/** Da quando il programma si è fermato l'altro processore non deve più scrivere sopra quello che è successo. */
volatile bool stopped = false;
Boots::Step failedAt = Boots::Notes;
char causeText[224];

const char* const kSteps[Boots::Steps] = {"appunti", "pannello", "tocco", "fogli della mappa", "schermo", "strisce", "compiti", "radio", "in funzione"};

const char* why(esp_reset_reason_t r) {
    switch (r) {
        case ESP_RST_SW: return "si è riavviato da solo";
        case ESP_RST_PANIC: return "il programma si è fermato";
        case ESP_RST_INT_WDT:
        case ESP_RST_TASK_WDT:
        case ESP_RST_WDT: return "il programma si è bloccato";
        case ESP_RST_BROWNOUT:
        case ESP_RST_PWR_GLITCH: return "la corrente non basta";
        case ESP_RST_CPU_LOCKUP: return "il processore si è bloccato";
        default: return "riavvio di causa sconosciuta";
    }
}

Boots::End ending(esp_reset_reason_t r) {
    switch (r) {
        case ESP_RST_SW: return Boots::Asked;
        case ESP_RST_INT_WDT:
        case ESP_RST_TASK_WDT:
        case ESP_RST_WDT: return Boots::Stuck;
        default: return Boots::Crashed;
    }
}

/** I compiti del disegno: se si ferma uno di loro mentre la radio parte, la colpa non è della radio. */
bool drawing(const char* task) { return strcmp(task, "schermo") == 0 || strcmp(task, "strisce") == 0 || strcmp(task, "mappa") == 0; }

void describe(esp_reset_reason_t r) {
    size_t n = 0;
    const auto add = [&](const char* format, auto... v) {
        if (n < sizeof(causeText)) n += static_cast<size_t>(std::max(0, snprintf(causeText + n, sizeof(causeText) - n, format, v...)));
    };
    add("%s: %s", kSteps[failedAt], why(r));
    if (boots.what[0] != 0) add(", %s", boots.what);
    if (boots.task[0] != 0) add(", compito %s", boots.task);
    if (boots.address != 0) add(", indirizzo 0x%08x da 0x%08x", static_cast<unsigned>(boots.address), static_cast<unsigned>(boots.caller));
    if (boots.wanted != 0) add(", mancavano %u byte di memoria 0x%x", static_cast<unsigned>(boots.wanted), static_cast<unsigned>(boots.caps));
}

/** Può arrivare da un'interruzione: prende solo nota. */
void noMemory(size_t bytes, uint32_t caps, const char*) {
    if (stopped) return;
    boots.wanted = bytes;
    boots.caps = caps;
    boots.seal();
}
}  // namespace

extern "C" {
extern bool g_panic_abort;
extern char* g_panic_abort_details;
void __real_esp_panic_handler(panic_info_t* info);

/** Il programma si è fermato: prima di riavviare IDF passa di qui (vedi CMakeLists.txt). Prima i numeri, poi le parole: se leggerle ferma tutto di nuovo restano quelli. */
void __wrap_esp_panic_handler(panic_info_t* info) {
    const auto* frame = static_cast<const RvExcFrame*>(info->frame);
    boots.address = reinterpret_cast<uint32_t>(info->addr);
    boots.caller = frame != nullptr ? frame->ra : 0;
    stopped = true;
    boots.seal();
    if (xTaskGetSchedulerState() != taskSCHEDULER_NOT_STARTED) {
        const TaskHandle_t t = xTaskGetCurrentTaskHandle();
        if (t != nullptr) Boots::copy(boots.task, sizeof(boots.task), pcTaskGetName(t));
    }
    Boots::copy(boots.what, sizeof(boots.what), g_panic_abort ? g_panic_abort_details : info->reason);
    boots.seal();
    __real_esp_panic_handler(info);
}
}

namespace boot {

void start() {
    const esp_reset_reason_t r = esp_reset_reason();
    poweredNow = r == ESP_RST_POWERON || r == ESP_RST_EXT || r == ESP_RST_USB || r == ESP_RST_JTAG;
    uint32_t now;
    memcpy(&now, esp_app_get_description()->app_elf_sha256, sizeof(now));
    const uint32_t before = boots.bad;
    boots.task[sizeof(boots.task) - 1] = 0;
    boots.wake(poweredNow, now, ending(r), drawing(boots.task));
    heap_caps_register_failed_alloc_callback(noMemory);
    failedAt = static_cast<Boots::Step>(boots.step < Boots::Steps ? boots.step : 0);
    if (boots.bad != 0) {
        describe(r);
        if (boots.bad != before) ESP_LOGE(TAG, "partenza finita male, %u di fila. %s", static_cast<unsigned>(boots.bad), causeText);
    }
    if (boots.minimal()) ESP_LOGE(TAG, "troppe partenze finite male: accendo solo il minimo. Staccando la corrente si riprova");
    memory("all'accensione");
}

bool fresh() { return poweredNow; }
uint32_t program() { return boots.program; }
bool minimal() { return boots.minimal(); }
bool bare() { return boots.bare(); }
Boots::Step failed() { return failedAt; }
const char* cause() { return causeText; }

void at(Boots::Step step, Boots::Care care) {
    if (stopped) return;
    boots.at(step, care);
    memory(kSteps[step]);
}

void memory(const char* when) {
    ESP_LOGI(TAG, "%s: memoria del chip %u KB liberi, il pezzo più grande %u; esterna %u KB", when, static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA) / 1024),
             static_cast<unsigned>(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA) / 1024), static_cast<unsigned>(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024));
}

void stable() {
    if (boots.bad == 0) return;
    boots.stable();
    causeText[0] = 0;
}

void fail(const char* what) {
    boots.say(what);
    ESP_LOGE(TAG, "%s: %s", kSteps[boots.step < Boots::Steps ? boots.step : 0], what);
    memory("prima di ripartire");
    esp_restart();
}

void restart() {
    boots.plan();
    esp_restart();
}

}  // namespace boot
