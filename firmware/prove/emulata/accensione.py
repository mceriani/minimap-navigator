#!/usr/bin/env python3
"""
Accende il firmware vero nell'emulatore di Espressif e controlla che arrivi in fondo, con la memoria vera del chip, e che un guasto non lo faccia riavviare per sempre.

    python3 accensione.py <cartella di idf.py build> [prova ...]

Serve l'ambiente di ESP-IDF aperto e, in QEMU, il percorso di qemu-system-riscv32 dalla pagina ufficiale github.com/espressif/qemu/releases: dalla 9.2.2-20261109 ha la
macchina esp32p4. Vale solo per il firmware dei chip dalla 3.0 in su. Quello che l'emulatore non ha, pannello, tocco, PPA e C6, è in pezzi.py. Non dice niente sui tempi.

Ogni prova va male anche se il programma si ferma o riparte una volta sola senza che lei lo abbia provocato, o senza che sia scritto perché. A un difetto noto
dell'emulatore rimedia Board.mend, e quante volte è servito resta scritto nel risultato di ogni prova.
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
faults = {}


def check(ok, what):
    global bad
    print("sì  " if ok else "NO  ", what, flush=True)
    bad += not ok


def unasked(b, name, own=None):
    """Nessuna fermata che la prova non abbia provocato. [own]: le ripartenze decise dal programma, o le fermate che il guasto di questa prova porta con sé."""
    ends = b.ends()
    b.close()
    if b.mended:
        faults[name] = faults.get(name, 0) + b.mended
        print(f"NOTA   difetto noto dell'emulatore (fflags), rimediato {b.mended} volte: sulla scheda non c'è", flush=True)
    for kind, line in ends:
        if kind == "riavvio": print(f"NOTA   durante un riavvio già deciso, senza conseguenze: {line}", flush=True)
    stops = [line for kind, line in ends if kind == "fermo" and not (own and re.search(own, line))]
    odd = [line for kind, line in ends if kind == "?" or kind == "voluto" and not (own and re.search(own, line))]
    check(len(stops) == len(b.provoked) and not odd, f"  {len(stops)} fermate, tutte provocate dalla prova" if len(stops) == len(b.provoked) and not odd else
          f"  FERMATE NON PROVOCATE: {len(stops)} invece di {len(b.provoked)}: {stops + odd}")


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
    # [again]: si riattacca la corrente alla scheda di prima, con quello che ha scritto nella sua memoria.
    memory = os.path.join(work, "copia.bin") if o.get("again") else flash(o.get("trial", False), o.get("notes", ()))
    b = Board(os.environ.get("QEMU", "qemu-system-riscv32"), elf, memory, os.path.join(work, name + ".txt"))
    pezzi.memory(b, o.get("memory", True))
    pezzi.panel(b, o.get("panel", True))
    b.mend()
    pezzi.others(b)
    pezzi.hunger(b)
    pezzi.ppa(b, o.get("ppa", False))
    pezzi.radio(b, o.get("radio", True), o.get("version", (2, 13, 1)), o.get("sleeps", False))
    return b


def starts(m): return len(re.findall(r"app_init: App version", m))
def causes(m): return re.findall(r"PROVA .*causa=(.*?)\r?\n", m)
def tell(m):
    for line in m.splitlines():
        if re.search(r"avvio: |minimap: |PROVA|abort|radio: |Guru|fotogrammi|TEMPI|VELOCITA|velocità|scrive: ", line): print("      ", re.sub(r"\x1b\[[0-9;]*m", "", line))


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
    check(b.asked == [1], "  a un C6 aggiornato si chiede di accendere il Bluetooth")
    unasked(b, "normale")


def factory():
    """Il C6 come esce dalla fabbrica: non dice la versione, non risponde alle domande, e il Bluetooth è già acceso. Non si deve aspettare niente."""
    b = board("c6-di-fabbrica", version=None)
    b.run(60, r"PROVA .*\n")
    m = b.messages()
    tell(m)
    check("bluetooth=si" in m and b.asked == [0], "c6-di-fabbrica: si parte subito con il Bluetooth com'è")
    check("eh_host_sys_get_cp_fw_version" not in b.hits and "eh_host_bt_controller_init" not in b.hits, "  e non gli si fa nessuna domanda: ognuna costerebbe 5 secondi")
    unasked(b, "c6-di-fabbrica")


def asleep():
    """Un C6 che non dice la versione ma tiene il Bluetooth spento: glielo si chiede, più tardi."""
    b = board("c6-spento", version=None, sleeps=True)
    b.run(60, r"PROVA .*\n")
    m = b.messages()
    tell(m)
    check("bluetooth=si" in m and b.hits.get("eh_host_bt_controller_enable") == 1 and starts(m) == 1, "c6-spento: glielo si chiede una volta, e parte")
    unasked(b, "c6-spento")


def turned(p):
    """L'immagine girata di un quarto in senso antiorario."""
    out = bytearray(len(p))
    side = 720
    for y in range(side):
        line = bytearray(side * 3)
        for c in range(3): line[c::3] = p[(side - 1 - y) * 3 + c::side * 3][:side]
        out[y * side * 3:(y + 1) * side * 3] = line
    return bytes(out)


def body(name):
    with open(os.path.join(work, name + ".ppm"), "rb") as f: return f.read()[-720 * 720 * 3:]


def sideways():
    """La scelta salvata è "prese a destra": la prova dello schermo deve uscire girata. Girandola indietro è quella di sempre, tranne dove si dice da che parte sono le prese."""
    b = board("girata-0")
    b.run(60, r"PROVA .*\n")
    b.run(3)
    picture(b, "girata-0")
    unasked(b, "girata")
    b = board("girata-3", notes=[("scelte", "girato", "u8", 3)])
    b.run(60, r"PROVA .*\n")
    b.run(3)
    picture(b, "girata-3")
    # Tre quarti in senso orario: si torna dritti con altri quattro meno tre.
    straight, back = body("girata-0"), body("girata-3")
    for _ in range(3): back = turned(back)
    card = [i for y in range(130, 580, 3) for x in range(80, 620, 3) for i in [(y * 720 + x) * 3]]
    off = sum(max(abs(straight[i + c] - back[i + c]) for c in range(3)) > 24 for i in card)
    check(off == 0 and straight != back, f"girata: al centro è la stessa immagine, girata ({off} punti diversi su {len(card)})")
    unasked(b, "girata")


def noticed():
    """Gli appunti si aprono una volta sola, poi il programma si ferma sempre: la frase del modo minimo deve uscire nel verso che si era scelto."""
    b = board("avviso-girato", notes=[("scelte", "girato", "u8", 3)])

    def stop(b):
        if "nvs_open" not in b.stubbed: b.stubbed.append("nvs_open")
        return die(b)
    b.stubbed = []
    b.fake("minimap::Screen::draw", stop)
    b.fake("nvs_open", lambda b: pezzi.TIMEOUT if b.stubbed else None)
    b.run(120, r"avvio=minimo.*\n", 2)
    tell(b.messages())
    picture(b, "avviso-girato")
    with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../main/avviso.bin"), "rb") as f: plain = f.read()
    rows = len(plain) * 4 // 720
    right = bytearray(720 * 720 * 3)
    for i in range(720 * rows):
        v = (plain[i // 4] >> i % 4 * 2 & 3) * 85
        at = ((720 - rows) // 2 * 720 + i) * 3
        right[at:at + 3] = bytes((v, v, v))
    right = turned(bytes(right))
    check(body("avviso-girato") == bytes(right), "avviso-girato: la frase è girata come si era scelto, anche se gli appunti non si aprono più")
    unasked(b, "avviso-girato")


def imitated():
    """Con una PPA imitata: la prova iniziale, le strisce che vanno e tornano, il mezzo giro. E poi smette di rispondere."""
    b = board("ppa-imitata", ppa=True, notes=[("scelte", "girato", "u8", 1)])
    b.run(200, r"PROVA .*\n")
    b.run(5)
    m = b.messages()
    tell(m)
    check("l'immagine la porta al pannello la PPA" in m, "ppa-imitata: supera la prova iniziale, byte per byte")
    check(b.hits.get("esp_lcd_panel_draw_bitmap", 0) > 0 and "da adesso l'immagine la portano" not in m, f"  disegna {b.hits.get('esp_lcd_panel_draw_bitmap', 0)} fotogrammi con lei")
    picture(b, "ppa-imitata")
    good = body("ppa-imitata")
    b.unfake("ppa_do_scale_rotate_mirror")
    b.fake("ppa_do_scale_rotate_mirror", 0)
    b.run(60, r"da adesso l'immagine la portano i processori")
    b.run(5)
    check("la PPA non risponde più: da adesso l'immagine la portano i processori" in b.messages(), "  poi non risponde più: si va avanti con i processori")
    picture(b, "ppa-persa")
    # Tranne la riga che dice chi la porta. Qui l'immagine è sottosopra.
    last = body("ppa-persa")
    top, bottom = ((720 - y) * 720 * 3 for y in (578, 530))
    check(last[:top] == good[:top] and last[bottom:] == good[bottom:] and last != good, "  e l'immagine è identica, tranne la riga che dice PPA accesa o spenta")
    unasked(b, "ppa-imitata")


def jammed():
    """Il programma si ferma accendendo la PPA: alla terza partenza non la si accende, e il display funziona del tutto."""
    b = board("ppa-ferma")
    b.fake("writer::start", die)
    b.run(120, r"PROVA .*\n")
    m = b.messages()
    tell(m)
    check(starts(m) == 3 and "avvio=completo" in m and "bluetooth=si" in m, f"ppa-ferma: {starts(m)} partenze, poi va senza")
    b.run(75)
    unasked(b, "ppa-ferma")
    b = board("ppa-ferma-dopo", again=True, ppa=True)
    b.run(60, r"PROVA .*\n")
    m = b.messages()
    tell(m)
    check("la PPA resta spenta: con lei il programma si fermava" in m and "ppa_register_client" not in b.hits, "  dopo un minuto buono senza di lei se lo ricorda: tolta la corrente parte subito senza")
    unasked(b, "ppa-ferma-dopo")


def tally(m):
    """L'ultimo conto delle volte che il pannello è rimasto senza dati: con la PPA, con i processori, altro."""
    found = re.findall(r"senza-dati: ppa=(\d+) processori=(\d+) altro=(\d+)", m)
    return tuple(int(v) for v in found[-1]) if found else None


def hungry():
    """Il pannello che resta senza dati: all'accensione, mentre nessuno disegna, con la PPA, con i processori. Poi si toglie la corrente, e si sceglie a mano."""
    told = lambda b: b.run(60, r"TEMPI", len(re.findall("TEMPI", b.messages())) + 1) and b.run(1)
    b = board("senza-dati", ppa=True, notes=[("scelte", "senza-ppa", "u64", 1 << 32 | 0x12345678)])
    b.starve = "all'accensione"
    b.run(200, r"PROVA .*\n")
    b.starve = "da fermo"
    b.run(3)
    b.starve = None
    told(b)
    m = b.messages()
    check("l'immagine la porta al pannello la PPA" in m and "da adesso" not in m and "resta spenta" not in m,
          f"senza-dati: all'accensione e da fermo ({sum(b.starvings.values())} volte) non è colpa della PPA, e un no scritto da un altro programma non vale")
    check(tally(m) is not None and tally(m)[:2] == (0, 0) and tally(m)[2] == sum(b.starvings.values()), f"  contati a parte: {tally(m)}")
    b.starve = "dopo un fotogramma"
    b.run(20, r"la PPA toglie dati al pannello: da adesso l'immagine la portano i processori")
    b.run(3)
    b.starve = None
    told(b)
    m = b.messages()
    tell(m)
    check(m.count("la PPA toglie dati al pannello: da adesso") == 1 and tally(m)[0] == 1, "  con la PPA che scrive: si passa ai processori alla prima volta")
    check(tally(m)[1] > 0 and "il pannello è rimasto senza dati mentre scrivevano i processori" in m, f"  con i processori si conta e si scrive a parte: {tally(m)}")
    unasked(b, "senza-dati")

    b = board("senza-dati-dopo", again=True, ppa=True)
    pezzi.finger(b)
    b.run(60, r"PROVA .*\n")
    b.run(3)
    m = b.messages()
    check("la PPA resta spenta: toglieva dati al pannello" in m and "ppa_register_client" not in b.hits, "  tolta e ridata la corrente se lo ricorda")
    picture(b, "ppa-spenta")
    b.touching = (360, 552)
    b.run(1.5)
    picture(b, "ppa-cambio")
    b.run(40, r"scelto a mano: riparto con la PPA")
    b.touching = None
    b.run(200, r"PROVA .*\n", 2)
    m = b.messages()
    check(starts(m) == 2 and "l'immagine la porta al pannello la PPA" in m, "  tenendo premuta la riga del programma si riparte con la PPA")
    b.run(3)
    picture(b, "ppa-accesa")
    b.touching = (360, 552)
    b.run(60, r"scelto a mano: riparto senza la PPA")
    b.touching = None
    b.run(60, r"PROVA .*\n", 3)
    tell(b.messages())
    unasked(b, "senza-dati-dopo", "scelto a mano: riparto")
    b = board("senza-dati-a-mano", again=True, ppa=True)
    b.run(60, r"PROVA .*\n")
    check("la PPA resta spenta: scelto a mano" in b.messages(), "  e allo stesso modo si torna ai processori, anche dopo aver tolto la corrente")
    unasked(b, "senza-dati-a-mano")


def starving():
    """Il pannello resta senza dati già nella prova iniziale della PPA; e poi una scheda dove succede sempre, anche se nessuno disegna."""
    b = board("senza-dati-in-prova", ppa=True)
    b.starve = "nella prova iniziale"
    b.run(200, r"PROVA .*\n")
    m = b.messages()
    tell(m)
    check("la PPA non si usa (toglie dati al pannello)" in m and b.starvings == {"nella prova iniziale": 1}, "senza-dati-in-prova: la PPA non la si usa nemmeno una volta")
    unasked(b, "senza-dati-in-prova")
    b = board("senza-dati-in-prova-dopo", again=True, ppa=True)
    b.run(60, r"PROVA .*\n")
    check("la PPA resta spenta: toglieva dati al pannello" in b.messages(), "  e tolta la corrente se lo ricorda")
    unasked(b, "senza-dati-in-prova-dopo")
    b = board("senza-dati-sempre", ppa=True)
    b.starve = "sempre"
    b.run(200, r"PROVA .*\n")
    b.run(60, r"TEMPI", 2)
    m = b.messages()
    tell(m)
    check("anche quando nessuno disegna" in m and "l'immagine la porta al pannello la PPA" in m and "da adesso" not in m, "senza-dati-sempre: la PPA non c'entra, e resta")
    unasked(b, "senza-dati-sempre")


def speed():
    """Il tasto della prova di velocità, tenuto premuto da un dito finto, fino ai risultati e oltre. I numeri qui non vogliono dire niente."""
    b = board("velocita")
    pezzi.finger(b)
    b.run(60, r"PROVA .*\n")
    b.run(4)
    b.touching = (464, 620)
    b.run(40, r"comincia la prova di velocità")
    b.touching = None
    b.run(20)
    picture(b, "velocita-mappa")
    b.run(200, r"VELOCITA verso=270.*\n")
    b.run(3)
    picture(b, "velocita")
    m = b.messages()
    tell(m)
    rows = re.findall(r"VELOCITA verso=(\d+) .*fotogrammi=(\d+)", m)
    check([v for v, _ in rows] == ["0", "90", "180", "270"] and all(int(n) > 0 for _, n in rows), f"velocita: una riga per posizione: {rows}")
    b.touching = (300, 300)
    b.run(10, r"finita la prova di velocità")
    b.touching = None
    b.run(5)
    check("finita la prova di velocità" in b.messages() and starts(m) == 1, "  un tocco e si torna alla prova dello schermo: velocita.ppm")
    unasked(b, "velocita")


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
        unasked(b, name, o.get("own"))
    return go


def die(b):
    b.stopped()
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
    unasked(b, "in-prova", "torna la versione di prima")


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
            b.stopped()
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
            tries, boots = (b.symbols[s] for s in ("radioTries", "boots"))
            check(b.word(tries) == 0 and b.word(boots + 4) == 0, "  e i conti sono di nuovo a zero")
        else: check("è caduto il collegamento" in causes(m)[-1] or how == "abort" and "abort()" in causes(m)[-1], f"  e dice perché: {causes(m)[-1]}")
        unasked(b, name)
    return go


TESTS = {
    "normale": normal,
    "c6-di-fabbrica": factory,
    "c6-spento": asleep,
    "girata": sideways,
    "avviso-girato": noticed,
    "ppa-imitata": imitated,
    "ppa-ferma": jammed,
    "senza-dati": hungry,
    "senza-dati-in-prova": starving,
    "velocita": speed,
    "appunti": broken("appunti", r"^appunti: il programma si è fermato", stop=("nvs_flash_init", die)),
    # Non risponde nemmeno la memoria del programma, e con lei né pannello né radio.
    "memoria-guasta": broken("memoria-guasta", r"il programma si è fermato", stop=("esp_ldo_acquire_channel", lambda b: pezzi.TIMEOUT), until=r"avvio=minimo.*\n", times=8, bare=True,
                             own="il pannello non parte, tentativo|assert failed: xQueueTakeMutexRecursive"),
    "disegnatore": broken("disegnatore", r"il programma si è fermato, abort.*compito (strisce|schermo)", stop=("minimap::Screen::draw", die)),
    "compito": broken("compito", r"il compito mappa non parte", stop=("xTaskCreatePinnedToCore", lambda b: 0xffffffff if b.text(b.reg(11)) == "mappa" else None), own="prima di ripartire"),
    "senza-memoria-esterna": broken("senza-memoria-esterna", r"la memoria esterna non basta", memory=False, own="prima di ripartire"),
    "senza-radio": broken("senza-radio", r"^$", radio=False, until=r"fotogrammi al secondo.*\n", times=1, own="riavvio, tentativo"),
    "radio-ferma": broken("radio-ferma", r"^radio: il programma si è fermato", stop=("esp_hosted_bt_host_stack_setup", die), until=r"fotogrammi al secondo.*\n", times=1, seconds=60),
    "anche-il-minimo": broken("anche-il-minimo", r"il programma si è fermato", stop=("esp_lcd_panel_draw_bitmap", die), until=r"avvio=minimo.*\n", times=3, bare=True),
    "in-prova": back,
    "radio-cade": fallen("radio-cade", "collegamento"),
    "radio-cade-senza-dirlo": fallen("radio-cade-senza-dirlo", "abort"),
    "radio-cade-una-volta": fallen("radio-cade-una-volta", "collegamento", times=1),
    "radio-cade-dopo": fallen("radio-cade-dopo", "collegamento", after=120, times=4),
    "senza-pannello": broken("senza-pannello", r"alimentazione", panel=False, times=2, own="il pannello non parte, tentativo"),
}
for name in sys.argv[2:] or TESTS:
    print(name)
    TESTS[name]()
print("messaggi in", work)
print(f"difetto noto dell'emulatore (fflags), rimediato: {', '.join(f'{k} {n}' for k, n in faults.items()) or 'mai'}")
print("tutto bene" if bad == 0 else "PROVE ANDATE MALE")
sys.exit(bad != 0)
