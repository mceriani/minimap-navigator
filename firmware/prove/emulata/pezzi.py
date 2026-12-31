"""I pezzi della scheda che l'emulatore non ha, e come rispondono. Ogni funzione prende la scheda e mette i segnaposto."""
A0, A1, A2, A3, A4 = 10, 11, 12, 13, 14
OK, FAIL, TIMEOUT = 0, 0xffffffff, 0x107
PSRAM = 32 << 20


def memory(b, there=True):
    """L'emulatore ha la memoria esterna ma non risponde quando il programma chiede quanta ce n'è."""
    def size(b):
        b.words(b.reg(A0), PSRAM)
        return OK
    b.fake("esp_psram_impl_enable", OK if there else FAIL)
    if there:
        b.fake("esp_psram_impl_get_available_size", size)
        b.fake("esp_psram_impl_get_physical_size", size)


def panel(b, works=True):
    """Il pannello: le tre immagini stanno negli ultimi megabyte della memoria esterna, presi come li prende il programma vero."""
    def handle(at):
        def give(b):
            b.words(b.reg(at), 0x4ff00004)
            return OK
        return give
    # Gli altri canali non sono del pannello: danno corrente alla memoria del programma.
    b.fake("esp_ldo_acquire_channel", lambda b: TIMEOUT if not works and b.word(b.reg(A0)) == 3 else handle(A1)(b))
    if not works: return
    b.fake("esp_lcd_new_dsi_bus", handle(A1))
    b.fake("esp_lcd_new_panel_io_dbi", handle(A2))
    b.fake("esp_lcd_new_panel_jd9365", handle(A2))
    b.fake("esp_lcd_panel_reset")
    b.fake("esp_lcd_panel_init")
    top = 0x48000000 + PSRAM
    images = [top - (k + 1) * (2 << 20) for k in range(3)]
    b.images = images

    def frames(b):
        for k in range(b.reg(A1)): b.words(b.reg(A2 + k), images[k])
        return OK
    b.fake("esp_lcd_dpi_panel_get_frame_buffer", frames)
    b.fake("esp_lcd_dpi_panel_register_event_callbacks")

    def drawn(b):
        b.shown = b.reg(15)
        return OK
    b.fake("esp_lcd_panel_draw_bitmap", drawn)


def others(b):
    """Tocco, luce e termometro: non ci sono, e il display deve andare avanti lo stesso."""
    for name in ("i2c_new_master_bus", "temperature_sensor_install"): b.fake(name, FAIL)
    for name in ("ledc_timer_config", "ledc_channel_config", "ledc_set_duty", "ledc_update_duty"): b.fake(name)


def radio(b, answers=True):
    """
    Il C6. Quello che sta in questo chip gira davvero: i compiti di ESP-Hosted, le sue code, il suo blocco di memoria, NimBLE. Non c'è chi risponde, quindi si finge
    che il collegamento riesca e che i comandi siano accettati.
    """
    if answers:
        b.fake("eh_host_connect_to_slave")
        b.fake("eh_host_sys_get_cp_fw_version", OK)
        b.fake("esp_hosted_bt_host_stack_setup")
        # I comandi del Bluetooth: tutti accettati. NimBLE si sente pronto e il display si annuncia.
        for name in ("ble_hs_startup_go", "ble_hs_hci_cmd_tx", "ble_hs_util_ensure_addr", "ble_hs_id_infer_auto", "ble_gap_adv_start"): b.fake(name)
    else: b.fake("eh_host_connect_to_slave", FAIL)
