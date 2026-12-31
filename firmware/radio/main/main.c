#include "esp_app_desc.h"
#include "esp_bt.h"
#include "esp_log.h"
#include "esp_ota_ops.h"
#include "esp_system.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "nvs.h"
#include "nvs_flash.h"

/**
 * Quante accensioni di seguito senza Bluetooth prima di tornare al programma di prima. Il display prova una volta di più prima di arrendersi, così all'ultima trova
 * già quello di prima.
 */
#define TRIES 3

static const char *TAG = "radio";

/**
 * Il programma che carica questo è quello di fabbrica, e non torna indietro da solo: lo facciamo noi. Finché il Bluetooth non si è acceso almeno una volta, ogni
 * accensione conta; alla quarta si torna all'altra copia. Non copre un programma che non arriva nemmeno fin qui.
 */
static void watch(void) {
    nvs_handle_t h;
    if (nvs_open("prova", NVS_READWRITE, &h) != ESP_OK) return;
    // Il conto vale per questo programma: uno nuovo ricomincia da capo.
    uint32_t mine = 0, seen = 0;
    const uint8_t *hash = esp_app_get_description()->app_elf_sha256;
    for (int i = 0; i < 4; i++) mine = mine << 8 | hash[i];
    uint8_t starts = 0;
    nvs_get_u32(h, "programma", &seen);
    if (seen == mine) nvs_get_u8(h, "accensioni", &starts);
    if (starts != UINT8_MAX) {
        const esp_partition_t *other = esp_ota_get_next_update_partition(NULL);
        if (starts >= TRIES && other != NULL && esp_ota_set_boot_partition(other) == ESP_OK) {
            ESP_LOGW(TAG, "il Bluetooth non si è mai acceso: torno al programma di prima");
            esp_restart();
        }
        nvs_set_u32(h, "programma", mine);
        nvs_set_u8(h, "accensioni", starts < TRIES ? starts + 1 : TRIES);
        nvs_commit(h);
        while (esp_bt_controller_get_status() != ESP_BT_CONTROLLER_STATUS_ENABLED) vTaskDelay(pdMS_TO_TICKS(100));
        // Va: non si torna più indietro.
        nvs_set_u8(h, "accensioni", UINT8_MAX);
        nvs_commit(h);
    }
    nvs_close(h);
}

/** ESP-Hosted parte da solo prima di qui. A lui serve solo la memoria degli appunti. */
void app_main(void) {
    esp_err_t e = nvs_flash_init();
    if (e == ESP_ERR_NVS_NO_FREE_PAGES || e == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        e = nvs_flash_init();
    }
    ESP_ERROR_CHECK(e);
    watch();
}
