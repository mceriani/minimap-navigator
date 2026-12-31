idf_component_register(SRCS main.cpp boot.cpp board.cpp panel.c radio.cpp updater.cpp writer.cpp
    REQUIRES minimap bt nvs_flash app_update esp_lcd esp_mm esp_driver_ppa esp_driver_i2c esp_driver_ledc esp_driver_tsens esp_timer esp_hw_support esp_psram mbedtls bootloader_support
    EMBED_FILES avviso.bin viaggio.bin)
# Chi si ferma lascia scritto dove e perché: vedi boot.cpp.
target_link_libraries(${COMPONENT_LIB} INTERFACE "-Wl,--wrap=esp_panic_handler" "-Wl,--wrap=eh_host_port_restart_host")
