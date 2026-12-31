#!/usr/bin/env python3
"""
Accende il firmware vero nell'emulatore di Espressif e controlla che arrivi in fondo, con la memoria vera del chip, e che un guasto non lo faccia riavviare per sempre.

    python3 accensione.py <cartella di idf.py build> [prova ...]

Serve l'ambiente di ESP-IDF aperto e, in QEMU, il percorso di qemu-system-riscv32 dalla pagina ufficiale github.com/espressif/qemu/releases: dalla 9.2.2-20261109 ha la
macchina esp32p4. Vale solo per il firmware dei chip dalla 3.0 in su. Quello che l'emulatore non ha, pannello, tocco e C6, è in pezzi.py. Non dice niente sui tempi.
"""
import binascii, os, re, struct, subprocess, sys, tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import pezzi
from scheda import Board

build = sys.argv[1]
work = tempfile.mkdtemp(prefix="accensione-")
elf = os.path.join(build, "minimap-display.elf")
bad = 0


def check(ok, what):
    global bad
    print("sì  " if ok else "NO  ", what, flush=True)
    bad += not ok


def flash(trial=False, notes=()):
    """Le parti come le scrive la pagina di installazione. L'emulatore arriva a 16 MB: bastano, il resto della memoria della scheda è vuoto."""
    out = os.path.join(work, "flash.bin")
    if not os.path.exists(out):
        r = subprocess.run([sys.executable, "-m", "esptool", "--chip", "esp32p4", "merge_bin", "-o", out, "--flash_size", "16MB", "--fill-flash-size", "16MB",
                            "0x2000", f"{build}/bootloader/bootloader.bin", "0xf000", f"{build}/partition_table/partition-table.bin", "0x18000", f"{build}/ota_data_initial.bin",
                            "0x20000", f"{build}/minimap-display.bin"], capture_output=True, text=True)
        assert r.returncode == 0, r.stdout + r.stderr
    copy = os.path.join(work, "copia.bin")
    with open(out, "rb") as a, open(copy, "wb") as b: b.write(a.read())
    # Gli appunti del display: (spazio, nome, tipo, valore).
    if trial: notes = [("prova", "copia", "u32", 0x420000), ("prova", "nuova", "u32", 1), ("prova", "riavvii", "u32", 0), ("prova", "collegamenti", "u32", 0)]
    if notes:
        table, image = os.path.join(work, "appunti.csv"), os.path.join(work, "appunti.bin")
        with open(table, "w") as f:
            f.write(f"key,type,encoding,value\n{notes[0][0]},namespace,,\n" + "".join(f"{key},data,{kind},{value}\n" for _, key, kind, value in notes))
        r = subprocess.run([sys.executable, "-m", "esp_idf_nvs_partition_gen", "generate", table, image, "0x8000"], capture_output=True, text=True)
        assert r.returncode == 0, r.stdout + r.stderr
        with open(copy, "r+b") as f, open(image, "rb") as n:
            f.seek(0x10000)
            f.write(n.read())
    if trial:
        # Come dopo un aggiornamento dal telefono: il programma nuovo nell'altra metà, scelto e mai partito, e gli appunti di updater.cpp.
        with open(copy, "r+b") as f, open(f"{build}/minimap-display.bin", "rb") as new:
            f.seek(0x420000)
            f.write(new.read())
            for at, seq, state in ((0x18000, 1, 2), (0x19000, 2, 0)):
                f.seek(at)
                f.write(struct.pack("<I20xII", seq, state, binascii.crc32(struct.pack("<I", seq), 0xffffffff)))
    return copy


def board(name, **o):
    b = Board(os.environ.get("QEMU", "qemu-system-riscv32"), elf, flash(o.get("trial", False), o.get("notes", ())), os.path.join(work, name + ".txt"))
    pezzi.memory(b, o.get("memory", True))
    pezzi.panel(b, o.get("panel", True))
    pezzi.others(b)
    pezzi.radio(b, o.get("radio", True))
    return b


def starts(m): return len(re.findall(r"app_init: App version", m))
def causes(m): return re.findall(r"PROVA .*causa=(.*?)\r?\n", m)
def tell(m):
    for line in m.splitlines():
        if re.search(r"avvio: |minimap: |PROVA|abort|radio: |Guru|fotogrammi", line): print("      ", re.sub(r"\x1b\[[0-9;]*m", "", line))


def picture(b, name):
    """Quello che si vede adesso, in un file. False se non c'è niente."""
    at = getattr(b, "shown", 0) or b.images[0]
    p = b"".join(b.read(at + k, 1440) for k in range(0, 720 * 720 * 3, 1440))
    with open(os.path.join(work, name + ".ppm"), "wb") as f: f.write(b"P6 720 720 255\n" + bytes(p[i + 2 - 2 * (i % 3)] for i in range(len(p))))
    return len(p) == 720 * 720 * 3 and len(set(p)) > 8


def normal():
    b = board("normale")
    b.run(60, r"fotogrammi al secondo.*\n", 2)
    m = b.messages()
    tell(m)
    check(starts(m) == 1, "parte una volta sola")
    check("Bluetooth avviato" in m, "arriva in fondo: schermo, disegno, compiti, ESP-Hosted e NimBLE hanno la loro memoria")
    check(b.hits.get("esp_lcd_panel_draw_bitmap", 0) > 5, f"disegna: {b.hits.get('esp_lcd_panel_draw_bitmap', 0)} fotogrammi")
    check(picture(b, "normale"), "  e l'ultimo si legge: normale.ppm")
    b.close()


def broken(name, expect, **o):
    """Un guasto che torna a ogni partenza: deve smettere di riavviarsi e dirlo."""
    def go():
        b = board(name, **o)
        if "stop" in o: b.fake(o["stop"][0], lambda b: o["stop"][1](b))
        if "after" in o: o["after"](b)
        b.run(o.get("seconds", 120), o.get("until", r"PROVA .*\n"), o.get("times", 4))
        n = starts(b.messages())
        b.run(15)
        m = b.messages()
        tell(m)
        check(starts(m) == n and n <= 9, f"{name}: smette dopo {n} partenze")
        check(any(re.search(expect, c) for c in causes(m)), f"  e dice perché: {(causes(m) or ['niente'])[-1]}")
        if o.get("panel", True) and o.get("memory", True) and "bare" not in o: check(b.hits.get("esp_lcd_panel_draw_bitmap", 0) > 0, "  con la frase sullo schermo")
        b.close()
    return go


def die(b):
    b.reg(32, b.symbols["abort"])
    return "salta"


def back():
    """Un programma arrivato dal telefono che si ferma sempre: torna quello di prima, non il modo minimo."""
    b = board("in-prova", trial=True)
    offsets = lambda: re.findall(r"Loaded app from partition at offset (0x[0-9a-f]+)", b.messages())
    b.fake("minimap::Screen::draw", lambda b: die(b) if offsets()[-1] == "0x420000" else None)
    b.run(120, r"fotogrammi al secondo.*\n", 1)
    m, o = b.messages(), offsets()
    tell(m)
    check(o[-1] == "0x20000" and set(o[:-1]) == {"0x420000"} and len(o) <= 5, f"in-prova: {len(o) - 1} partenze di quello nuovo, poi quello di prima")
    check("avvio=completo" in m and "avvio=minimo" not in m, "  che parte del tutto")
    b.close()


def fallen(name, how, after=0, times=1000, most=5):
    """
    La radio cade quando tutto è già in funzione, [after] secondi dopo. "abort": si ferma un compito qualunque, senza dire perché. "collegamento": ESP-Hosted si accorge
    che il C6 non c'è più. Non deve mai portare al modo minimo né allo schermo nero.
    """
    def go():
        b = board(name, notes=[("telefono", "abbinato", "u8", 1)])
        last = lambda: b.messages().split("ESP-ROM:")[-1]
        to = b.symbols["abort"] if how == "abort" else b.symbols.get("__wrap_eh_host_port_restart_host") or b.symbols["eh_host_port_restart_host"]

        def drop(b):
            b.unfake("esp_vApplicationIdleHook")
            b.reg(32, to)
            return "salta"
        falls = 0
        while falls < times and falls < 9:
            for _ in range(40):
                b.run(1)
                if "PROVA" in last(): break
            if "bluetooth=si" not in last(): break
            if after: b.run(after)
            n = starts(b.messages())
            b.fake("esp_vApplicationIdleHook", drop)
            b.run(40, r"app_init: App version", n + 1)
            falls += 1
        # Più di un minuto: se è andata bene non deve restare niente.
        b.run(75 if times < 1000 or after else 15)
        m, n = b.messages(), starts(b.messages())
        tell(m)
        check(falls > 0 and n == falls + 1 and n <= most, f"{name}: {falls} cadute, {n} partenze")
        check("avvio=minimo" not in m and "troppe partenze" not in m, "  mai il modo minimo")
        drawn = b.hits.get("esp_lcd_panel_draw_bitmap", 0)
        b.run(3)
        check(b.hits.get("esp_lcd_panel_draw_bitmap", 0) > drawn and picture(b, name), f"  sta disegnando: {name}.ppm")
        works = "bluetooth=si" in last()
        check(works == (times < 1000 or after > 60), "  con la radio" if works else "  senza radio")
        if works:
            tries, boots = (b.symbols["(anonymous namespace)::" + s] for s in ("radioTries", "boots"))
            check(b.word(tries) == 0 and b.word(boots + 4) == 0, "  e i conti sono di nuovo a zero")
        else: check("è caduto il collegamento" in causes(m)[-1] or how == "abort" and "abort()" in causes(m)[-1], f"  e dice perché: {causes(m)[-1]}")
        b.close()
    return go


TESTS = {
    "normale": normal,
    "appunti": broken("appunti", r"^appunti: il programma si è fermato", stop=("nvs_flash_init", die)),
    # Non risponde nemmeno la memoria del programma, e con lei né pannello né radio.
    "memoria-guasta": broken("memoria-guasta", r"il programma si è fermato", stop=("esp_ldo_acquire_channel", lambda b: pezzi.TIMEOUT), until=r"avvio=minimo.*\n", times=8, bare=True),
    "disegnatore": broken("disegnatore", r"il programma si è fermato, abort.*compito (strisce|schermo)", stop=("minimap::Screen::draw", die)),
    "compito": broken("compito", r"il compito mappa non parte", stop=("xTaskCreatePinnedToCore", lambda b: 0xffffffff if b.text(b.reg(11)) == "mappa" else None)),
    "senza-memoria-esterna": broken("senza-memoria-esterna", r"la memoria esterna non basta", memory=False),
    "senza-radio": broken("senza-radio", r"^$", radio=False, until=r"fotogrammi al secondo.*\n", times=1),
    "radio-ferma": broken("radio-ferma", r"^radio: il programma si è fermato", stop=("esp_hosted_bt_host_stack_setup", die), until=r"fotogrammi al secondo.*\n", times=1, seconds=60),
    "anche-il-minimo": broken("anche-il-minimo", r"il programma si è fermato", stop=("esp_lcd_panel_draw_bitmap", die), until=r"avvio=minimo.*\n", times=3, bare=True),
    "in-prova": back,
    "radio-cade": fallen("radio-cade", "collegamento"),
    "radio-cade-senza-dirlo": fallen("radio-cade-senza-dirlo", "abort"),
    "radio-cade-una-volta": fallen("radio-cade-una-volta", "collegamento", times=1),
    "radio-cade-dopo": fallen("radio-cade-dopo", "collegamento", after=120, times=4),
    "senza-pannello": broken("senza-pannello", r"alimentazione", panel=False, times=2),
}
for name in sys.argv[2:] or TESTS:
    print(name)
    TESTS[name]()
print("messaggi in", work)
print("tutto bene" if bad == 0 else "PROVE ANDATE MALE")
sys.exit(bad != 0)
