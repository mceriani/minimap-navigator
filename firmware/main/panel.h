#pragma once

#include "esp_lcd_jd9365.h"

#ifdef __cplusplus
extern "C" {
#endif

/** I comandi che accendono il pannello, del produttore della scheda: vedi panel.c. */
extern const jd9365_lcd_init_cmd_t kPanelCommands[];
extern const uint16_t kPanelCommandCount;

#ifdef __cplusplus
}
#endif
