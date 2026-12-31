#pragma once
// Una scheda finta per provare gli aggiornamenti al computer: la memoria flash con due copie, gli appunti che restano a corrente staccata e il programma
// di avvio. Ha solo le funzioni che usa main/updater.cpp, con gli stessi nomi di ESP-IDF; gli altri file di questa cartella rimandano qui.
#include <cstddef>
#include <cstdint>

#define ESP_OK 0
#define ESP_FAIL -1
#define ESP_ERR_NOT_FOUND 0x105
#define CONFIG_IDF_FIRMWARE_CHIP_ID 18
#define ESP_IMAGE_HEADER_MAGIC 0xE9
#define OTA_WITH_SEQUENTIAL_WRITES 0xfffffffe
#define ESP_LOGI(...) ((void)TAG)
#define ESP_LOGW(...) ((void)TAG)
#define ESP_LOGE(...) ((void)TAG)

using esp_err_t = int;
using esp_ota_handle_t = uint32_t;
enum esp_ota_img_states_t { ESP_OTA_IMG_VALID = 2 };

struct esp_partition_t {
    uint32_t address, size;
};

/** Come quella vera: 24 byte all'inizio del firmware. */
struct __attribute__((packed)) esp_image_header_t {
    uint8_t magic, segment_count, spi_mode, spi;
    uint32_t entry_addr;
    uint8_t wp_pin, spi_pin_drv[3];
    uint16_t chip_id;
    uint8_t min_chip_rev;
    uint16_t min_chip_rev_full, max_chip_rev_full;
    uint8_t reserved[4], hash_appended;
};
static_assert(sizeof(esp_image_header_t) == 24);

enum esp_reset_reason_t { ESP_RST_UNKNOWN, ESP_RST_POWERON, ESP_RST_EXT, ESP_RST_SW, ESP_RST_PANIC, ESP_RST_INT_WDT, ESP_RST_TASK_WDT, ESP_RST_WDT, ESP_RST_BROWNOUT, ESP_RST_CPU_LOCKUP };

const esp_partition_t* esp_ota_get_running_partition();
const esp_partition_t* esp_ota_get_next_update_partition(const esp_partition_t*);
esp_err_t esp_ota_begin(const esp_partition_t* p, size_t size, esp_ota_handle_t* out);
esp_err_t esp_ota_write(esp_ota_handle_t h, const void* data, size_t n);
esp_err_t esp_ota_end(esp_ota_handle_t h);
esp_err_t esp_ota_abort(esp_ota_handle_t h);
esp_err_t esp_ota_set_boot_partition(const esp_partition_t* p);
esp_err_t esp_ota_mark_app_valid_cancel_rollback();
esp_err_t esp_ota_get_state_partition(const esp_partition_t* p, esp_ota_img_states_t* state);
esp_reset_reason_t esp_reset_reason();
[[noreturn]] void esp_restart();

using nvs_handle_t = int;
enum nvs_open_mode_t { NVS_READONLY, NVS_READWRITE };
esp_err_t nvs_open(const char* space, nvs_open_mode_t mode, nvs_handle_t* out);
esp_err_t nvs_get_u32(nvs_handle_t h, const char* key, uint32_t* out);
esp_err_t nvs_set_u32(nvs_handle_t h, const char* key, uint32_t v);
esp_err_t nvs_commit(nvs_handle_t h);
void nvs_close(nvs_handle_t h);

/** Non è la SHA-256 vera: per la prova basta che cambi se cambia un byte. */
struct mbedtls_sha256_context {
    uint64_t h[4];
};
void mbedtls_sha256_init(mbedtls_sha256_context* c);
int mbedtls_sha256_starts(mbedtls_sha256_context* c, int);
int mbedtls_sha256_update(mbedtls_sha256_context* c, const uint8_t* p, size_t n);
int mbedtls_sha256_finish(mbedtls_sha256_context* c, uint8_t* out);
void mbedtls_sha256_free(mbedtls_sha256_context* c);
