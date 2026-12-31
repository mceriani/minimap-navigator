#include "radio.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>

#include "boot.h"
#include "eh_host_mcu_transport_init_event.h"
#include "esp_app_format.h"
#include "esp_hosted.h"
#include "esp_hosted_bt_host_stack.h"
#include "esp_hosted_ota.h"
#include "esp_log.h"
#include "esp_partition.h"
#include "esp_random.h"
#include "freertos/semphr.h"
#include "host/ble_gap.h"
#include "host/ble_gatt.h"
#include "host/ble_hs.h"
#include "host/ble_store.h"
#include "host/util/util.h"
#include "mbedtls/sha256.h"
#include "nvs.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

// Sta in NimBLE ma nessuna intestazione la dichiara.
extern "C" void ble_store_config_init(void);

namespace radio {

namespace {
const char* const TAG = "radio";
const char* const kName = "Minimap";
constexpr uint16_t kMtu = 517;
/** Un telefono già abbinato si fa riconoscere subito. Uno nuovo deve lasciare il tempo di scrivere il codice. */
constexpr int kKnownMs = 10'000, kNewMs = 60'000;

// 6102842f-cc7d-465f-ae98-c465915d74ff e i due seguenti, dal byte più basso.
const ble_uuid128_t kService = BLE_UUID128_INIT(0xff, 0x74, 0x5d, 0x91, 0x65, 0xc4, 0x98, 0xae, 0x5f, 0x46, 0x7d, 0xcc, 0x2f, 0x84, 0x02, 0x61);
const ble_uuid128_t kToDisplay = BLE_UUID128_INIT(0xff, 0x74, 0x5d, 0x91, 0x65, 0xc4, 0x98, 0xae, 0x5f, 0x46, 0x7d, 0xcc, 0x30, 0x84, 0x02, 0x61);
const ble_uuid128_t kToPhone = BLE_UUID128_INIT(0xff, 0x74, 0x5d, 0x91, 0x65, 0xc4, 0x98, 0xae, 0x5f, 0x46, 0x7d, 0xcc, 0x31, 0x84, 0x02, 0x61);

Events events;
uint8_t ownAddress = 0;
uint16_t toPhone = 0;
std::atomic<uint16_t> phone{BLE_HS_CONN_HANDLE_NONE};
/** Cifrato con il codice, e in ascolto: solo con tutti e due si parla. */
std::atomic<bool> trusted{false}, listening{false}, open{false};
std::atomic<bool> known{false};
/** [known] sta anche negli appunti: chi accende l'auto non deve rivedere la prova dello schermo mentre la radio parte. */
std::atomic<bool> recalled{false}, counted{false};
const char* const kSpace = "telefono";
const char* const kKnown = "abbinato";
ble_npl_callout timeout;
std::string installed;
uint32_t installedNumber = 0;
/** Il Bluetooth ha risposto e il display si annuncia. */
SemaphoreHandle_t visible = nullptr;
/** Con un C6 di fabbrica l'accensione può essere lenta; oltre questo tempo non parte più. */
constexpr int kStartMs = 12'000;
/** Quanto si aspetta un C6 che non dice la versione, prima di chiedergli di accendere il Bluetooth. Quello di fabbrica risponde subito. */
constexpr int kAskMs = 5'000;

void advertise();

void hangUp() {
    const uint16_t c = phone;
    if (c != BLE_HS_CONN_HANDLE_NONE) ble_gap_terminate(c, BLE_ERR_REM_USER_CONN_TERM);
}

void setKnown(bool now) {
    known = now;
    counted = true;
    if (recalled.exchange(now) == now) return;
    nvs_handle_t h;
    if (nvs_open(kSpace, NVS_READWRITE, &h) != ESP_OK) return;
    if (nvs_set_u8(h, kKnown, now) == ESP_OK) nvs_commit(h);
    nvs_close(h);
}

void lookForPhone() {
    int count = 0;
    setKnown(ble_store_util_count(BLE_STORE_OBJ_TYPE_OUR_SEC, &count) == 0 && count > 0);
}

/** Il telefono può accendere le notifiche prima o dopo la cifratura. */
void check() {
    const bool now = trusted && listening;
    if (now == open) return;
    open = now;
    if (now) {
        ble_npl_callout_stop(&timeout);
        events.connected(ble_att_mtu(phone) - 3);
    } else {
        events.disconnected();
    }
}

int received(uint16_t, uint16_t, ble_gatt_access_ctxt* what, void*) {
    if (what->op != BLE_GATT_ACCESS_OP_WRITE_CHR) return BLE_ATT_ERR_UNLIKELY;
    if (!trusted) return BLE_ATT_ERR_INSUFFICIENT_AUTHEN;
    uint16_t n = OS_MBUF_PKTLEN(what->om);
    minimap::Bytes b(n);
    if (ble_hs_mbuf_to_flat(what->om, b.data(), n, &n) != 0) return BLE_ATT_ERR_UNLIKELY;
    b.resize(n);
    if (open) events.packet(std::move(b));
    return 0;
}

int happened(ble_gap_event* e, void*) {
    switch (e->type) {
        case BLE_GAP_EVENT_CONNECT:
            if (e->connect.status != 0) {
                advertise();
                break;
            }
            phone = e->connect.conn_handle;
            events.arrived();
            // Chi si collega e non dimostra di essere il telefono giusto non deve tenere occupato il posto.
            ble_npl_callout_reset(&timeout, ble_npl_time_ms_to_ticks32(known ? kKnownMs : kNewMs));
            ble_gap_security_initiate(phone);
            break;
        case BLE_GAP_EVENT_DISCONNECT:
            ESP_LOGI(TAG, "scollegato, motivo %d", e->disconnect.reason);
            ble_npl_callout_stop(&timeout);
            phone = BLE_HS_CONN_HANDLE_NONE;
            trusted = listening = false;
            check();
            events.left();
            events.code("");
            lookForPhone();
            advertise();
            break;
        case BLE_GAP_EVENT_ADV_COMPLETE:
            advertise();
            break;
        case BLE_GAP_EVENT_SUBSCRIBE:
            if (e->subscribe.attr_handle == toPhone) listening = e->subscribe.cur_notify;
            check();
            break;
        case BLE_GAP_EVENT_MTU:
            if (open) events.longest(e->mtu.value - 3);
            break;
        case BLE_GAP_EVENT_ENC_CHANGE: {
            ble_gap_conn_desc d;
            const bool good = e->enc_change.status == 0 && ble_gap_conn_find(e->enc_change.conn_handle, &d) == 0 && d.sec_state.encrypted && d.sec_state.authenticated && d.sec_state.bonded;
            ESP_LOGI(TAG, "cifratura: %d", e->enc_change.status);
            events.code("");
            if (!good) {
                hangUp();
                break;
            }
            // Restano gli ultimi passi: trovare il servizio e mettersi in ascolto.
            ble_npl_callout_reset(&timeout, ble_npl_time_ms_to_ticks32(kKnownMs));
            trusted = true;
            lookForPhone();
            check();
            break;
        }
        case BLE_GAP_EVENT_PASSKEY_ACTION: {
            // Un altro telefono: prima bisogna dire al display di dimenticare quello di adesso.
            if (known || e->passkey.params.action != BLE_SM_IOACT_DISP) {
                hangUp();
                break;
            }
            ble_sm_io io = {};
            io.action = BLE_SM_IOACT_DISP;
            // Sotto il multiplo più alto di un milione, se no alcuni codici uscirebbero più spesso.
            uint32_t r = esp_random();
            while (r >= 4'294'000'000u) r = esp_random();
            io.passkey = r % 1'000'000;
            char text[8];
            snprintf(text, sizeof text, "%06u", static_cast<unsigned>(io.passkey));
            if (ble_sm_inject_io(e->passkey.conn_handle, &io) == 0) events.code(text);
            else hangUp();
            break;
        }
        case BLE_GAP_EVENT_REPEAT_PAIRING:
            // Il telefono ha dimenticato l'abbinamento, o qualcuno si spaccia per lui: si decide sul display, non da lontano.
            return BLE_GAP_REPEAT_PAIRING_IGNORE;
        default:
            break;
    }
    return 0;
}

void advertise() {
    ble_hs_adv_fields f = {};
    f.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
    f.uuids128 = &kService;
    f.num_uuids128 = 1;
    f.uuids128_is_complete = 1;
    f.name = reinterpret_cast<const uint8_t*>(kName);
    f.name_len = static_cast<uint8_t>(strlen(kName));
    f.name_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&f);
    if (rc == 0) {
        ble_gap_adv_params p = {};
        p.conn_mode = BLE_GAP_CONN_MODE_UND;
        p.disc_mode = BLE_GAP_DISC_MODE_GEN;
        // 60-90 ms: abbastanza spesso da riprendere subito un collegamento caduto. Il display è sempre alimentato.
        p.itvl_min = BLE_GAP_ADV_ITVL_MS(60);
        p.itvl_max = BLE_GAP_ADV_ITVL_MS(90);
        rc = ble_gap_adv_start(ownAddress, nullptr, BLE_HS_FOREVER, &p, happened, nullptr);
    }
    if (rc == 0 || rc == BLE_HS_EALREADY) xSemaphoreGive(visible);
    else ESP_LOGE(TAG, "annuncio: %d", rc);
}

void ready() {
    if (ble_hs_util_ensure_addr(0) != 0 || ble_hs_id_infer_auto(0, &ownAddress) != 0) {
        ESP_LOGE(TAG, "nessun indirizzo");
        return;
    }
    ble_gap_set_prefered_default_le_phy(BLE_GAP_LE_PHY_2M_MASK | BLE_GAP_LE_PHY_1M_MASK, BLE_GAP_LE_PHY_2M_MASK | BLE_GAP_LE_PHY_1M_MASK);
    ble_gap_write_sugg_def_data_len(251, 2120);
    lookForPhone();
    advertise();
}

bool registerService() {
    static ble_gatt_chr_def characteristics[3] = {};
    characteristics[0].uuid = &kToDisplay.u;
    characteristics[0].access_cb = received;
    characteristics[0].flags = BLE_GATT_CHR_F_WRITE_NO_RSP | BLE_GATT_CHR_F_WRITE_ENC | BLE_GATT_CHR_F_WRITE_AUTHEN;
    characteristics[1].uuid = &kToPhone.u;
    characteristics[1].access_cb = received;
    characteristics[1].val_handle = &toPhone;
    characteristics[1].flags = BLE_GATT_CHR_F_NOTIFY | BLE_GATT_CHR_F_NOTIFY_INDICATE_ENC | BLE_GATT_CHR_F_NOTIFY_INDICATE_AUTHEN;
    static ble_gatt_svc_def services[2] = {};
    services[0].type = BLE_GATT_SVC_TYPE_PRIMARY;
    services[0].uuid = &kService.u;
    services[0].characteristics = characteristics;
    ble_svc_gap_init();
    ble_svc_gatt_init();
    return ble_gatts_count_cfg(services) == 0 && ble_gatts_add_svcs(services) == 0 && ble_svc_gap_device_name_set(kName) == 0;
}
}  // namespace

Found start(Events e) {
    events = std::move(e);
    visible = xSemaphoreCreateBinary();
    if (visible == nullptr) boot::fail("manca la memoria per la radio");
    if (esp_hosted_init() != 0 || esp_hosted_connect_to_slave() != 0) {
        ESP_LOGE(TAG, "il C6 non risponde");
        return Found::Nothing;
    }
    boot::memory("radio, il C6 risponde");
    // Il C6 dice la sua versione già presentandosi. Quello di fabbrica no, e non risponde nemmeno alle domande: ognuna farebbe aspettare 5 secondi per niente, e sulla
    // scheda vera il Bluetooth si accendeva dopo 29.
    const bool answers = eh_host_mcu_transport_get_fw_version() != 0;
    esp_hosted_coprocessor_fwver_t v = {};
    if (answers && esp_hosted_get_coprocessor_fwversion(&v) == 0) installedNumber = v.major1 << 16 | v.minor1 << 8 | v.patch1;
    if (installedNumber != 0) installed = std::to_string(v.major1) + "." + std::to_string(v.minor1) + "." + std::to_string(v.patch1);
    esp_hosted_bt_host_stack_cfg_t config = ESP_HOSTED_BT_HOST_STACK_CONFIG_DEFAULT();
    ESP_LOGI(TAG, "programma del C6: %s", installed.empty() ? "versione sconosciuta" : installed.c_str());
    // Prima della 2.6 il C6 accende il Bluetooth da solo e non conosce questa richiesta. Se non si sa la versione si parte subito come se fosse acceso; glielo si chiede
    // più tardi, solo se non risponde.
    config.bring_up_controller = installedNumber >= 0x020600;
    // ESP-Hosted conta 100 ms a prova, ma un C6 che non risponde ne porta via 5000: con i suoi 5 secondi di serie si aspetterebbero più di quattro minuti.
    config.controller_ready_timeout_ms = 300;
    esp_err_t rc = esp_hosted_bt_host_stack_setup(&config);
    if (rc != ESP_OK && config.bring_up_controller) {
        ESP_LOGW(TAG, "il C6 non accende il Bluetooth a richiesta (0x%x): provo se è già acceso", rc);
        config.bring_up_controller = false;
        rc = esp_hosted_bt_host_stack_setup(&config);
    }
    if (rc != ESP_OK || nimble_port_init() != ESP_OK) {
        ESP_LOGE(TAG, "il Bluetooth non parte");
        return Found::NoBluetooth;
    }
    ble_hs_cfg.sync_cb = ready;
    ble_hs_cfg.reset_cb = [](int reason) { ESP_LOGW(TAG, "Bluetooth ripartito, motivo %d", reason); };
    ble_hs_cfg.store_status_cb = ble_store_util_status_rr;
    // Solo abbinamenti con il codice mostrato qui, e con le chiavi nuove (Secure Connections).
    ble_hs_cfg.sm_io_cap = BLE_SM_IO_CAP_DISP_ONLY;
    ble_hs_cfg.sm_bonding = 1;
    ble_hs_cfg.sm_mitm = 1;
    ble_hs_cfg.sm_sc = 1;
    ble_hs_cfg.sm_sc_only = 1;
    ble_hs_cfg.sm_our_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    ble_hs_cfg.sm_their_key_dist = BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID;
    if (!registerService()) {
        ESP_LOGE(TAG, "il servizio per il telefono non si registra");
        return Found::NoBluetooth;
    }
    ble_store_config_init();
    ble_att_set_preferred_mtu(kMtu);
    ble_npl_callout_init(&timeout, nimble_port_get_dflt_eventq(), [](ble_npl_event*) { hangUp(); }, nullptr);
    nimble_port_freertos_init([](void*) {
        nimble_port_run();
        nimble_port_freertos_deinit();
    });
    boot::memory("radio, Bluetooth avviato");
    // Solo quando la radio ha risposto davvero ai comandi del Bluetooth il telefono può vederci.
    if (installedNumber == 0) {
        if (xSemaphoreTake(visible, pdMS_TO_TICKS(kAskMs)) == pdTRUE) return Found::Everything;
        // NimBLE intanto continua a provare da solo: se adesso il C6 lo accende, parte.
        const esp_err_t asked = esp_hosted_bt_controller_init(), enabled = asked == ESP_OK ? esp_hosted_bt_controller_enable() : asked;
        ESP_LOGW(TAG, "il Bluetooth non si è acceso da solo: l'ho chiesto al C6, risposta 0x%x", enabled);
    }
    if (xSemaphoreTake(visible, pdMS_TO_TICKS(kStartMs)) == pdTRUE) return Found::Everything;
    ESP_LOGE(TAG, "il C6 risponde ma il suo Bluetooth no");
    return Found::NoBluetooth;
}

namespace {
/** Quanto è lungo il programma nella partizione, solo se è intero e per il C6: lo dice l'impronta che ha in fondo. Zero se non va bene. */
size_t wholeImage(const esp_partition_t* p) {
    esp_image_header_t h;
    if (esp_partition_read(p, 0, &h, sizeof h) != ESP_OK || h.magic != ESP_IMAGE_HEADER_MAGIC || h.chip_id != ESP_CHIP_ID_ESP32C6 || h.hash_appended != 1) return 0;
    size_t at = sizeof h;
    for (int i = 0; i < h.segment_count; i++) {
        esp_image_segment_header_t s;
        if (at + sizeof s > p->size || esp_partition_read(p, at, &s, sizeof s) != ESP_OK || s.data_len > p->size) return 0;
        at += sizeof s + s.data_len;
    }
    // Un byte di controllo in fondo a un blocco di 16, poi l'impronta.
    const size_t body = (at + 16) & ~size_t{15};
    if (body + 32 > p->size) return 0;
    mbedtls_sha256_context hash;
    mbedtls_sha256_init(&hash);
    mbedtls_sha256_starts(&hash, 0);
    uint8_t part[512], got[32], wanted[32];
    for (size_t k = 0; k < body; k += sizeof part) {
        const size_t n = std::min(sizeof part, body - k);
        if (esp_partition_read(p, k, part, n) != ESP_OK) return 0;
        mbedtls_sha256_update(&hash, part, n);
    }
    mbedtls_sha256_finish(&hash, got);
    mbedtls_sha256_free(&hash);
    if (esp_partition_read(p, body, wanted, sizeof wanted) != ESP_OK || memcmp(got, wanted, sizeof got) != 0) return 0;
    return body + 32;
}
}  // namespace

bool repair(const std::function<void(int)>& progress) {
    const esp_partition_t* p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "radio");
    const size_t size = p != nullptr ? wholeImage(p) : 0;
    if (size == 0) {
        ESP_LOGE(TAG, "il programma per il C6 non c'è o è rovinato: non si tocca niente");
        return false;
    }
    ESP_LOGW(TAG, "riscrivo il C6, %u byte", static_cast<unsigned>(size));
    esp_err_t rc = esp_hosted_slave_ota_begin();
    uint8_t part[1400];
    for (size_t at = 0; rc == ESP_OK && at < size; at += sizeof part) {
        const size_t n = std::min(sizeof part, size - at);
        rc = esp_partition_read(p, at, part, n);
        if (rc == ESP_OK) rc = esp_hosted_slave_ota_write(part, n);
        progress(static_cast<int>(at * 100 / size));
    }
    if (rc == ESP_OK) rc = esp_hosted_slave_ota_end();
    // Prima della 2.6 cambia copia da solo appena finito, e non conosce questa richiesta.
    if (rc == ESP_OK && installedNumber >= 0x020600) rc = esp_hosted_slave_ota_activate();
    if (rc != ESP_OK) {
        ESP_LOGE(TAG, "il C6 non si è lasciato riscrivere: 0x%x", rc);
        return false;
    }
    progress(100);
    ESP_LOGW(TAG, "il C6 ha il programma nuovo");
    return true;
}

bool send(const minimap::Bytes& packet) {
    if (!open) return false;
    const boot::InRadio inside;
    os_mbuf* m = ble_hs_mbuf_from_flat(packet.data(), static_cast<uint16_t>(packet.size()));
    if (m == nullptr) return false;
    return ble_gatts_notify_custom(phone, toPhone, m) == 0;
}

void recall() {
    nvs_handle_t h;
    uint8_t v = 0;
    if (nvs_open(kSpace, NVS_READONLY, &h) != ESP_OK) return;
    nvs_get_u8(h, kKnown, &v);
    nvs_close(h);
    recalled = v != 0;
}

bool paired() { return known || (recalled && !counted); }

void forget() {
    const boot::InRadio inside;
    ble_addr_t old;
    int count = 0;
    // Chiude anche il collegamento, e toglie il telefono da quelli che la radio riconosce.
    if (ble_store_util_bonded_peers(&old, &count, 1) == 0 && count > 0) ble_gap_unpair(&old);
    hangUp();
    ble_store_clear();
    setKnown(false);
    ESP_LOGI(TAG, "telefono dimenticato");
}

std::string version() { return installed; }

}  // namespace radio
