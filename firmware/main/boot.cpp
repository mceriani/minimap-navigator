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

extern "C" bool g_twdt_isr;

namespace {
const char* const TAG = "avvio";
RTC_NOINIT_ATTR Boots boots;
bool poweredNow = false, radioDid = false;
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

/** Il compito che sta usando la radio, se non è uno dei suoi. Uno solo: "schermo", o "main" nel modo minimo. */
volatile TaskHandle_t inRadio = nullptr;

/** Di chi è la colpa, a programma già fermo. [task] può mancare. */
Boots::Blame whose(TaskHandle_t t, const char* task) {
    // Il cane da guardia dei compiti guarda solo "schermo" e "mappa": non arriva più uno di loro, e quello che girava in quel momento non c'entra.
    if (g_twdt_isr) return inRadio != nullptr ? Boots::TheRadio : Boots::Ours;
    if (xPortInIsrContext()) return Boots::Nobody;
    if (t == nullptr || t == inRadio) return Boots::TheRadio;
    const auto is = [task](const char* name) { return strcmp(task, name) == 0; };
    // "main" accende la radio e poi ha finito. Solo nel modo minimo resta lì a fare tutto lui.
    if (is("schermo") || is("strisce") || is("mappa") || (is("main") && boots.minimal() && boots.step != Boots::Radio)) return Boots::Ours;
    return Boots::TheRadio;
}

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
void __real_eh_host_port_restart_host(void);

/** ESP-Hosted ha perso il collegamento con il C6 e sta per fermare tutto con abort(): da qualunque compito passi, è stata la radio. */
int __wrap_eh_host_port_restart_host(void) {
    boots.blame = Boots::TheRadio;
    boots.say("è caduto il collegamento con la radio");
    stopped = true;
    __real_eh_host_port_restart_host();
    return 0;
}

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
    const bool fell = boots.blame == Boots::TheRadio;
    if (xTaskGetSchedulerState() != taskSCHEDULER_NOT_STARTED) {
        const TaskHandle_t t = xTaskGetCurrentTaskHandle();
        if (t != nullptr) Boots::copy(boots.task, sizeof(boots.task), pcTaskGetName(t));
        if (!fell) boots.blame = whose(t, boots.task);
    }
    if (!fell) Boots::copy(boots.what, sizeof(boots.what), g_panic_abort ? g_panic_abort_details : info->reason);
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
    const bool withRadio = boots.radio != 0;
    const bool ended = boots.wake(poweredNow, now, r == ESP_RST_BROWNOUT || r == ESP_RST_PWR_GLITCH);
    // Chi si è fermato resta scritto fino al primo passo di questa partenza. Prima di accendere la radio non può essere stata lei, anche se il compito è quello che poi l'accende.
    radioDid = ended && withRadio && boots.blame == Boots::TheRadio;
    heap_caps_register_failed_alloc_callback(noMemory);
    failedAt = static_cast<Boots::Step>(boots.step < Boots::Steps ? boots.step : 0);
    // Di un riavvio deciso da chi accende la radio o il pannello non c'è altro da dire: l'ha già scritto lui.
    if (ended && (boots.bad != before || boots.what[0] != 0)) {
        describe(r);
        if (boots.bad != before) ESP_LOGE(TAG, "partenza finita male, %u di fila. %s", static_cast<unsigned>(boots.bad), causeText);
        else ESP_LOGE(TAG, "si è fermato tutto per la radio o il pannello, che hanno un conto loro. %s", causeText);
    } else if (boots.bad != 0) {
        describe(r);
    }
    if (boots.minimal()) ESP_LOGE(TAG, "troppe partenze finite male: accendo solo il minimo. Staccando la corrente si riprova");
    memory("all'accensione");
}

bool fresh() { return poweredNow; }
uint32_t program() { return boots.program; }
bool minimal() { return boots.minimal(); }
bool bare() { return boots.bare(); }
bool dark() { return boots.dark != 0; }
Boots::Step failed() { return failedAt; }
const char* cause() { return causeText; }
bool radioFell() { return radioDid; }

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
    if (boots.bad != 0) boots.stable();
}

InRadio::InRadio() { inRadio = xTaskGetCurrentTaskHandle(); }
InRadio::~InRadio() { inRadio = nullptr; }

void fail(const char* what) {
    boots.blame = boots.step == Boots::Radio ? Boots::TheRadio : Boots::Ours;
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
