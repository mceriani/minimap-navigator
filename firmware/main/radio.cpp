#include "radio.h"

#include <atomic>
#include <cstdio>
#include <cstring>

#include "esp_hosted.h"
#include "esp_hosted_bt_host_stack.h"
#include "esp_log.h"
#include "esp_random.h"
#include "host/ble_gap.h"
#include "host/ble_gatt.h"
#include "host/ble_hs.h"
#include "host/ble_store.h"
#include "host/util/util.h"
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
ble_npl_callout timeout;
std::string installed;

void advertise();

void hangUp() {
    const uint16_t c = phone;
    if (c != BLE_HS_CONN_HANDLE_NONE) ble_gap_terminate(c, BLE_ERR_REM_USER_CONN_TERM);
}

void lookForPhone() {
    int count = 0;
    known = ble_store_util_count(BLE_STORE_OBJ_TYPE_OUR_SEC, &count) == 0 && count > 0;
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
    if (rc != 0 && rc != BLE_HS_EALREADY) ESP_LOGE(TAG, "annuncio: %d", rc);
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

void registerService() {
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
    ESP_ERROR_CHECK(ble_gatts_count_cfg(services));
    ESP_ERROR_CHECK(ble_gatts_add_svcs(services));
    ESP_ERROR_CHECK(ble_svc_gap_device_name_set(kName));
}
}  // namespace

bool start(Events e) {
    events = std::move(e);
    if (esp_hosted_init() != 0 || esp_hosted_connect_to_slave() != 0) {
        ESP_LOGE(TAG, "il C6 non risponde");
        return false;
    }
    esp_hosted_coprocessor_fwver_t v = {};
    if (esp_hosted_get_coprocessor_fwversion(&v) == 0) installed = std::to_string(v.major1) + "." + std::to_string(v.minor1) + "." + std::to_string(v.patch1);
    esp_hosted_bt_host_stack_cfg_t config = ESP_HOSTED_BT_HOST_STACK_CONFIG_DEFAULT();
    if (esp_hosted_bt_host_stack_setup(&config) != ESP_OK || nimble_port_init() != ESP_OK) {
        ESP_LOGE(TAG, "il Bluetooth non parte");
        return false;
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
    registerService();
    ble_store_config_init();
    ble_att_set_preferred_mtu(kMtu);
    ble_npl_callout_init(&timeout, nimble_port_get_dflt_eventq(), [](ble_npl_event*) { hangUp(); }, nullptr);
    nimble_port_freertos_init([](void*) {
        nimble_port_run();
        nimble_port_freertos_deinit();
    });
    return true;
}

bool send(const minimap::Bytes& packet) {
    if (!open) return false;
    os_mbuf* m = ble_hs_mbuf_from_flat(packet.data(), static_cast<uint16_t>(packet.size()));
    if (m == nullptr) return false;
    return ble_gatts_notify_custom(phone, toPhone, m) == 0;
}

bool paired() { return known; }

void forget() {
    ble_addr_t old;
    int count = 0;
    // Chiude anche il collegamento, e toglie il telefono da quelli che la radio riconosce.
    if (ble_store_util_bonded_peers(&old, &count, 1) == 0 && count > 0) ble_gap_unpair(&old);
    hangUp();
    ble_store_clear();
    known = false;
    ESP_LOGI(TAG, "telefono dimenticato");
}

std::string version() { return installed; }

}  // namespace radio
