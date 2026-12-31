"""I pezzi della scheda che l'emulatore non ha, e come rispondono. Ogni funzione prende la scheda e mette i segnaposto."""
import struct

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


def ppa(b, works=False):
    """
    La parte del chip che sposta le immagini: l'emulatore non ce l'ha, e il programma ci si bloccherebbe. Di solito si finge che non si accenda, e l'immagine la portano i
    processori. Con [works] la si imita, dalla descrizione di Espressif e non dal programma: da 4 byte per pixel a 3, e se richiesto dall'ultimo pixel al primo.
    """
    if not works:
        b.fake("ppa_register_client", FAIL)
        return

    def register(b):
        b.words(b.reg(A1), 0x4ff00004)
        # Il tempo della prova iniziale, tre letture dell'orologio: qui conterebbe quello che ci mette Python.
        clock = []

        def tick(b):
            clock.append(0)
            if len(clock) == 3: b.unfake("esp_timer_get_time")
            b.reg(A1, 0)
            return len(clock) * 1000
        if b.hits["ppa_register_client"] == 1: b.fake("esp_timer_get_time", tick)
        return OK

    def told(b):
        b.over = b.word(b.reg(A1))
        return OK

    def big(at, n): return b"".join(b.read(at + k, min(1024, n - k)) for k in range(0, n, 1024))

    def carry(b):
        c = b.reg(A1)
        # in: memoria, larga, alta, pezzo largo e alto, da x e y, colori, due per il video. out: memoria, quanta, larga, alta, x, y, colori, due. Poi giro, scala x e y, specchi.
        f = [b.word(c + 4 * k) for k in range(24)]
        assert f[1] == f[3] == f[12] == 720 and f[2] == f[4] and f[5] == f[6] == f[14] == 0 and f[20] == f[21] == 0x3f800000 and f[19] in (0, 2), f
        assert f[10] % 128 == 0 and f[11] % 128 == 0 and f[15] * 2160 % 128 == 0 and f[11] == f[13] * 2160, f
        p = big(f[0], 720 * f[2] * 4)
        q = bytearray(720 * f[2] * 3)
        for k in range(3): q[k::3] = p[k::4]
        if f[19] == 2:
            q = q[::-1]
            q[0::3], q[2::3] = q[2::3], q[0::3]
        for k in range(0, len(q), 1024): b.write(f[10] + f[15] * 2160 + k, bytes(q[k:k + 1024]))
        # L'avviso che ha finito, come dall'interruzione: quando torna, torna a chi aveva chiesto il lavoro.
        b.reg(A2, b.word(c + 4 * 26))
        b.reg(32, b.over)
        return "salta"
    b.fake("ppa_register_client", register)
    b.fake("ppa_client_register_event_callbacks", told)
    b.fake("ppa_do_scale_rotate_mirror", carry)


def hunger(b):
    """
    Il pannello che resta senza dati quando lo decide la prova. [b.starve] è una delle parole qui sotto, o None: mai. Il programma guarda dopo aver mostrato un fotogramma,
    e all'inizio di ogni giro: si riconosce da quello che è successo dall'ultima volta che ha guardato.
    """
    b.starve = None
    seen = {}
    b.starvings = {}

    def starved(b):
        new = {k: b.hits.get(name, 0) - seen.get(k, 0) for k, name in (("mostrato", "esp_lcd_panel_draw_bitmap"), ("ppa", "ppa_do_scale_rotate_mirror"))}
        for k, n in new.items(): seen[k] = seen.get(k, 0) + n
        now = {"sempre": True, "dopo un fotogramma": new["mostrato"] > 0, "da fermo": new["mostrato"] == new["ppa"] == 0, "nella prova iniziale": new["ppa"] > 100,
               "all'accensione": b.hits["board::starved"] <= 2}.get(b.starve, False)
        if now: b.starvings[b.starve] = b.starvings.get(b.starve, 0) + 1
        return int(now)
    b.fake("board::starved", starved)


def finger(b):
    """Un dito finto: [b.touching] è None o il punto del pannello. Va chiamata quando il display ha già il tocco."""
    b.touching = None

    def read(b):
        if b.touching is None: return 0
        b.write(b.reg(A0), struct.pack("<f", b.touching[0]))
        b.write(b.reg(A1), struct.pack("<f", b.touching[1]))
        return 1
    b.fake("board::finger", read)
    b.fake("board::touches", 1)


def radio(b, answers=True, version=(2, 13, 1), sleeps=False):
    """
    [version]: quella che il C6 dice presentandosi, e poi a domanda. None: quello di fabbrica, che non la dice e a domande non risponde. [sleeps]: il suo Bluetooth è spento
    finché non gli si chiede di accenderlo.

    Il C6. Quello che sta in questo chip gira davvero: i compiti di ESP-Hosted, le sue code, il suo blocco di memoria, NimBLE. Non c'è chi risponde, quindi si finge
    che il collegamento riesca e che i comandi siano accettati.
    """
    if answers:
        b.fake("eh_host_connect_to_slave")
        b.fake("eh_host_mcu_transport_get_fw_version", version[0] << 16 | version[1] << 8 | version[2] if version else 0)

        def told(b):
            if version is None: return FAIL
            b.words(b.reg(A0), *version)
            return OK
        b.fake("eh_host_sys_get_cp_fw_version", told)
        b.asked = []

        def setup(b):
            b.asked.append(b.word(b.reg(A0) + 8) & 255)
            return OK
        b.fake("esp_hosted_bt_host_stack_setup", setup)
        b.fake("eh_host_bt_controller_init")
        b.fake("eh_host_bt_controller_enable")
        # I comandi del Bluetooth: tutti accettati. NimBLE si sente pronto e il display si annuncia.
        b.fake("ble_hs_startup_go", lambda b: 0 if not sleeps or "eh_host_bt_controller_enable" in b.hits else 13)
        for name in ("ble_hs_hci_cmd_tx", "ble_hs_util_ensure_addr", "ble_hs_id_infer_auto", "ble_gap_adv_start"): b.fake(name)
    else: b.fake("eh_host_connect_to_slave", FAIL)
