#include "board.h"

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>

#include "boot.h"
#include "driver/i2c_master.h"
#include "driver/ledc.h"
#include "driver/temperature_sensor.h"
#include "esp_attr.h"
#include "esp_check.h"
#include "esp_chip_info.h"
#include "esp_lcd_jd9365.h"
#include "esp_lcd_mipi_dsi.h"
#include "esp_lcd_panel_io.h"
#include "esp_lcd_panel_ops.h"
#include "esp_lcd_touch_gt911.h"
#include "esp_ldo_regulator.h"
#include "esp_log.h"
#include "esp_system.h"
#include "esp_task_wdt.h"
#include "esp_timer.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "hal/mipi_dsi_brg_ll.h"
#include "minimap/attempts.h"
#include "panel.h"

namespace board {

namespace {
const char* const TAG = "scheda";

// Piedini e tempi del produttore, dallo stesso file di [kPanelCommands].
constexpr gpio_num_t kLight = GPIO_NUM_26, kPanelReset = GPIO_NUM_27, kSda = GPIO_NUM_7, kScl = GPIO_NUM_8;
constexpr int kDsiPower = 3, kDsiMillivolts = 2500, kLanes = 2, kLaneMbps = 1500, kPixelMhz = 80;
constexpr int kImages = 3;

esp_lcd_panel_handle_t panel;
esp_lcd_touch_handle_t touch;
temperature_sensor_handle_t thermometer;
uint8_t* images[kImages];
int current = 0;

/** Quante volte il pannello ha ricominciato dall'alto, e a che punto era quando ogni immagine è stata consegnata. */
std::atomic<uint32_t> turns{0};
uint32_t shownAt[kImages] = {};
TaskHandle_t waiting = nullptr;
/** La notifica con cui il pannello sveglia chi disegna: la 0 è di chi disegna le strisce. FreeRTOS si ferma se nella configurazione ce ne sono di meno. */
constexpr UBaseType_t kTurnNotice = 1;
static_assert(kTurnNotice < configTASK_NOTIFICATION_ARRAY_ENTRIES, "serve CONFIG_FREERTOS_TASK_NOTIFICATION_ARRAY_ENTRIES=2");

IRAM_ATTR bool refreshed(esp_lcd_panel_handle_t, esp_lcd_dpi_panel_event_data_t*, void*) {
    turns.fetch_add(1, std::memory_order_relaxed);
    BaseType_t woken = pdFALSE;
    if (waiting != nullptr) vTaskNotifyGiveIndexedFromISR(waiting, kTurnNotice, &woken);
    return woken == pdTRUE;
}

void startLight() {
    ledc_timer_config_t timer = {};
    timer.speed_mode = LEDC_LOW_SPEED_MODE;
    timer.duty_resolution = LEDC_TIMER_10_BIT;
    timer.timer_num = LEDC_TIMER_1;
    timer.freq_hz = 5000;
    timer.clk_cfg = LEDC_AUTO_CLK;
    ESP_ERROR_CHECK_WITHOUT_ABORT(ledc_timer_config(&timer));
    ledc_channel_config_t channel = {};
    channel.gpio_num = kLight;
    channel.speed_mode = LEDC_LOW_SPEED_MODE;
    channel.channel = LEDC_CHANNEL_1;
    channel.timer_sel = LEDC_TIMER_1;
    // Al contrario: con il piedino basso è accesa.
    channel.flags.output_invert = 1;
    ESP_ERROR_CHECK_WITHOUT_ABORT(ledc_channel_config(&channel));
}

/** I passi dell'accensione, con le parole che si leggono nei messaggi. */
enum Step : uint32_t { Power, Bus, Channel, Memory, Reset, Commands, Images, Notice };
const char* const kSteps[] = {"alimentazione", "collegamento", "canale dei comandi", "memoria delle immagini", "riavvio del pannello", "comandi di accensione", "immagini", "avviso di fine immagine"};
constexpr uint32_t kPanelTries = 3;
RTC_NOINIT_ATTR minimap::Attempts panelTries;
char panelTrouble[96];

#define STEP(step, call) \
    do { \
        panelTries.at(step); \
        ESP_RETURN_ON_ERROR(call, TAG, "pannello, %s", kSteps[step]); \
    } while (0)

esp_err_t startPanel() {
    esp_ldo_channel_handle_t power = nullptr;
    esp_ldo_channel_config_t ldo = {};
    ldo.chan_id = kDsiPower;
    ldo.voltage_mv = kDsiMillivolts;
    STEP(Power, esp_ldo_acquire_channel(&ldo, &power));

    esp_lcd_dsi_bus_handle_t bus = nullptr;
    esp_lcd_dsi_bus_config_t busConfig = {};
    busConfig.num_data_lanes = kLanes;
    busConfig.lane_bit_rate_mbps = kLaneMbps;
    STEP(Bus, esp_lcd_new_dsi_bus(&busConfig, &bus));
    esp_lcd_panel_io_handle_t io = nullptr;
    esp_lcd_dbi_io_config_t dbi = {};
    dbi.lcd_cmd_bits = 8;
    dbi.lcd_param_bits = 8;
    STEP(Channel, esp_lcd_new_panel_io_dbi(bus, &dbi, &io));

    esp_lcd_dpi_panel_config_t dpi = {};
    dpi.dpi_clk_src = MIPI_DSI_DPI_CLK_SRC_DEFAULT;
    dpi.dpi_clock_freq_mhz = kPixelMhz;
    dpi.pixel_format = LCD_COLOR_PIXEL_FORMAT_RGB888;
    dpi.num_fbs = kImages;
    dpi.video_timing.h_size = kSide;
    dpi.video_timing.v_size = kSide;
    dpi.video_timing.hsync_back_porch = 20;
    dpi.video_timing.hsync_pulse_width = 20;
    dpi.video_timing.hsync_front_porch = 40;
    dpi.video_timing.vsync_back_porch = 12;
    dpi.video_timing.vsync_pulse_width = 4;
    dpi.video_timing.vsync_front_porch = 24;

    jd9365_vendor_config_t vendor = {};
    vendor.init_cmds = kPanelCommands;
    vendor.init_cmds_size = kPanelCommandCount;
    vendor.mipi_config.dsi_bus = bus;
    vendor.mipi_config.dpi_config = &dpi;
    vendor.mipi_config.lane_num = kLanes;
    esp_lcd_panel_dev_config_t device = {};
    device.reset_gpio_num = kPanelReset;
    device.rgb_ele_order = LCD_RGB_ELEMENT_ORDER_RGB;
    device.bits_per_pixel = 8 * kPixelBytes;
    device.vendor_config = &vendor;
    STEP(Memory, esp_lcd_new_panel_jd9365(io, &device, &panel));
    STEP(Reset, esp_lcd_panel_reset(panel));
    STEP(Commands, esp_lcd_panel_init(panel));

    STEP(Images, esp_lcd_dpi_panel_get_frame_buffer(panel, kImages, reinterpret_cast<void**>(&images[0]), reinterpret_cast<void**>(&images[1]), reinterpret_cast<void**>(&images[2])));
    for (uint8_t* p : images) memset(p, 0, kSide * kSide * kPixelBytes);
    esp_lcd_dpi_panel_event_callbacks_t callbacks = {};
    callbacks.on_frame_buf_complete = refreshed;
    STEP(Notice, esp_lcd_dpi_panel_register_event_callbacks(panel, &callbacks, nullptr));
    // Quando il pannello resta senza pixel l'interruzione di IDF lo scrive nei messaggi e basta, e cancella il segno. Senza l'interruzione il segno grezzo resta finché
    // lo legge [starved]. È l'ultima volta che IDF tocca quelle abilitazioni.
    mipi_dsi_brg_ll_enable_interrupt(MIPI_DSI_LL_GET_BRG(0), MIPI_DSI_BRG_LL_EVENT_UNDERRUN, false);
    return ESP_OK;
}

/** Il pannello può anche non rispondere mai: allora riavvia il cane da guardia, e il conto è già fatto. */
void tryPanel() {
    panelTries.wake(boot::fresh(), boot::program());
    const bool can = panelTries.begin(kPanelTries);
    boot::at(minimap::Boots::Panel, can ? minimap::Boots::PanelTries : minimap::Boots::Mine);
    if (can) {
        const bool watched = esp_task_wdt_add(nullptr) == ESP_OK;
        const esp_err_t e = startPanel();
        if (watched) esp_task_wdt_delete(nullptr);
        if (e == ESP_OK) {
            panelTries.passed();
            return;
        }
        panelTries.failed(static_cast<uint32_t>(e));
        ESP_LOGE(TAG, "il pannello non parte, tentativo %u di %u: %s, %s", static_cast<unsigned>(panelTries.count), static_cast<unsigned>(kPanelTries), kSteps[panelTries.step], esp_err_to_name(e));
        // Ripartire da capo rimette a posto anche quello che è rimasto acceso a metà.
        esp_restart();
    }
    panel = nullptr;
    snprintf(panelTrouble, sizeof(panelTrouble), "%s: %s", kSteps[std::min<uint32_t>(panelTries.step, Notice)], panelTries.error == 0 ? "bloccato" : esp_err_to_name(static_cast<esp_err_t>(panelTries.error)));
    ESP_LOGE(TAG, "il pannello non parte: vado avanti senza (%s)", panelTrouble);
}

/** Senza tocco il display funziona lo stesso: mancano solo i tasti. */
esp_err_t startTouch() {
    i2c_master_bus_handle_t bus = nullptr;
    i2c_master_bus_config_t config = {};
    config.i2c_port = I2C_NUM_1;
    config.sda_io_num = kSda;
    config.scl_io_num = kScl;
    config.clk_source = I2C_CLK_SRC_DEFAULT;
    config.glitch_ignore_cnt = 7;
    config.flags.enable_internal_pullup = true;
    ESP_RETURN_ON_ERROR(i2c_new_master_bus(&config, &bus), TAG, "i2c");

    esp_lcd_panel_io_i2c_config_t io = {};
    io.dev_addr = ESP_LCD_TOUCH_IO_I2C_GT911_ADDRESS;
    // L'indirizzo dipende da come si è acceso il chip.
    if (i2c_master_probe(bus, io.dev_addr, 100) != ESP_OK) io.dev_addr = ESP_LCD_TOUCH_IO_I2C_GT911_ADDRESS_BACKUP;
    io.control_phase_bytes = 1;
    io.lcd_cmd_bits = 16;
    io.flags.disable_control_phase = 1;
    io.scl_speed_hz = 400000;
    esp_lcd_panel_io_handle_t handle = nullptr;
    ESP_RETURN_ON_ERROR(esp_lcd_new_panel_io_i2c(bus, &io, &handle), TAG, "tocco, collegamento");
    esp_lcd_touch_config_t t = {};
    t.x_max = kSide;
    t.y_max = kSide;
    t.rst_gpio_num = GPIO_NUM_NC;
    t.int_gpio_num = GPIO_NUM_NC;
    return esp_lcd_touch_new_i2c_gt911(handle, &t, &touch);
}
}  // namespace

void start() {
    startLight();
    tryPanel();
}

void startSenses() {
    boot::at(minimap::Boots::Touch);
    if (startTouch() != ESP_OK) {
        touch = nullptr;
        ESP_LOGE(TAG, "il tocco non risponde");
    }
    temperature_sensor_config_t t = TEMPERATURE_SENSOR_CONFIG_DEFAULT(20, 100);
    if (temperature_sensor_install(&t, &thermometer) != ESP_OK || temperature_sensor_enable(thermometer) != ESP_OK) thermometer = nullptr;
}

bool shows() { return panel != nullptr; }
const char* trouble() { return panelTrouble; }

uint8_t* image() {
    // Il pannello può leggere questa finché non ricomincia dall'alto con la successiva, quella consegnata per ultima.
    waiting = xTaskGetCurrentTaskHandle();
    const int last = (current + kImages - 1) % kImages;
    for (int tries = 0; tries < 5 && turns.load(std::memory_order_relaxed) == shownAt[last]; tries++) ulTaskNotifyTakeIndexed(kTurnNotice, pdTRUE, pdMS_TO_TICKS(20));
    return images[current];
}

void show(bool written) {
    // È già una delle immagini del pannello: non si copia niente, dal prossimo giro si legge questa. Le righe dette sono solo quelle da scaricare dalla cache.
    ESP_ERROR_CHECK_WITHOUT_ABORT(esp_lcd_panel_draw_bitmap(panel, 0, 0, kSide, written ? kSide : 1, images[current]));
    shownAt[current] = turns.load(std::memory_order_relaxed);
    current = (current + 1) % kImages;
}

bool starved() {
    if (panel == nullptr) return false;
    dsi_brg_dev_t* const bridge = MIPI_DSI_LL_GET_BRG(0);
    if (bridge->int_raw.underrun_int_raw == 0) return false;
    mipi_dsi_brg_ll_clear_interrupt_status(bridge, MIPI_DSI_BRG_LL_EVENT_UNDERRUN);
    return true;
}

uint32_t refreshes() { return turns.load(std::memory_order_relaxed); }

void light(int percent) {
    static int now = -1;
    percent = std::clamp(percent, 0, 100);
    if (percent == now) return;
    now = percent;
    ledc_set_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_1, 1023 * percent / 100);
    ledc_update_duty(LEDC_LOW_SPEED_MODE, LEDC_CHANNEL_1);
}

bool finger(float& x, float& y) {
    if (touch == nullptr) return false;
    static float lastX = 0, lastY = 0;
    static int64_t seenAt = INT64_MIN / 2;
    const int64_t now = esp_timer_get_time();
    esp_lcd_touch_point_data_t p = {};
    uint8_t count = 0;
    if (esp_lcd_touch_read_data(touch) == ESP_OK && esp_lcd_touch_get_data(touch, &p, &count, 1) == ESP_OK && count > 0) {
        seenAt = now;
        lastX = p.x;
        lastY = p.y;
    }
    // Il chip fa una lettura ogni 10 millisecondi circa: se la si chiede prima risponde "nessun dito", anche se è ancora lì.
    if (now - seenAt > 40'000) return false;
    x = lastX;
    y = lastY;
    return true;
}

bool touches() { return touch != nullptr; }

int celsius() {
    float c = 0;
    return thermometer != nullptr && temperature_sensor_get_celsius(thermometer, &c) == ESP_OK ? static_cast<int>(c) : -128;
}

uint16_t revision() {
    esp_chip_info_t info;
    esp_chip_info(&info);
    return info.revision;
}

}  // namespace board
