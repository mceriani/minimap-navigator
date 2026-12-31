"""
La scheda emulata: fa girare il firmware VERO, quello che si installa, dentro l'emulatore ufficiale di Espressif (qemu-system-riscv32, macchina esp32p4).

L'emulatore ha il chip, la ROM vera, i due nuclei, la memoria interna e quella esterna, ma non i pezzi della scheda: pannello, tocco, C6, e non sa rispondere quando si
chiede quanta memoria esterna c'è. Per quelli si mette un segnaposto all'ingresso della funzione che li usa ("finto"): tutto il resto è il programma vero, un'istruzione
alla volta, con i limiti di memoria veri. Vedi accensione.py.
"""
import os, re, socket, struct, subprocess, time

RA, SP, A0, PC = 1, 2, 10, 32


def symbols(elf):
    out = subprocess.run([os.environ.get("NM", "riscv32-esp-elf-nm"), "-C", elf], capture_output=True, text=True, check=True).stdout
    found = {}
    for line in out.splitlines():
        m = re.match(r"([0-9a-f]{8}) \S (.+)", line)
        if m: found.setdefault(m[2].replace("(anonymous namespace)::", "").split("(")[0].split(" [")[0], int(m[1], 16))
    return found


def lines(elf, addresses):
    r = subprocess.run([os.environ.get("ADDR2LINE", "riscv32-esp-elf-addr2line"), "-pfiaC", "-e", elf] + [hex(a) for a in addresses], capture_output=True, text=True)
    return r.stdout


class Board:
    def __init__(self, qemu, elf, flash, log, port=0, ram="32M"):
        self.symbols = symbols(elf)
        self.elf, self.log = elf, log
        if port == 0:
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                port = s.getsockname()[1]
        open(log, "wb").close()
        self.qemu = subprocess.Popen([qemu, "-M", "esp32p4", "-m", ram, "-drive", f"file={flash},if=mtd,format=raw", "-display", "none", "-monitor", "none",
                                      "-serial", f"file:{log}", "-S", "-gdb", f"tcp:127.0.0.1:{port}"], stdout=subprocess.DEVNULL, stderr=open(log + ".qemu", "wb"))
        for _ in range(100):
            try:
                self.s = socket.create_connection(("127.0.0.1", port))
                break
            except OSError: time.sleep(0.05)
        self.s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.waiting = b""
        self.stubs = {}
        self.hits = {}
        # Le partenze che la prova ha fermato apposta.
        self.provoked = set()
        self.command("qSupported:multiprocess+")
        self.command("?")

    # ------------------------------------------------------------ il protocollo di gdb
    def send(self, text):
        d = text.encode() if isinstance(text, str) else text
        self.s.sendall(b"$" + d + b"#%02x" % (sum(d) & 255))

    def receive(self, timeout=20):
        end = time.time() + timeout
        while True:
            m = re.search(rb"\$([^#]*)#..", self.waiting)
            if m:
                self.waiting = self.waiting[m.end():]
                self.s.sendall(b"+")
                return m[1].decode("latin1")
            left = end - time.time()
            if left <= 0: return None
            self.s.settimeout(left)
            try: more = self.s.recv(65536)
            except socket.timeout: return None
            if not more: raise EOFError("l'emulatore si è chiuso")
            self.waiting += more

    def command(self, text):
        self.send(text)
        return self.receive()

    def reg(self, n, value=None):
        if value is None: return struct.unpack("<I", bytes.fromhex(self.command(f"p{n:x}")[:8]))[0]
        assert self.command(f"P{n:x}={struct.pack('<I', value & 0xffffffff).hex()}") == "OK"

    def read(self, at, n):
        r = self.command(f"m{at:x},{n:x}")
        return bytes.fromhex(r) if r and not r.startswith("E") else b""

    def write(self, at, data): assert self.command(f"M{at:x},{len(data):x}:{data.hex()}") == "OK", hex(at)
    def word(self, at): return struct.unpack("<I", self.read(at, 4))[0]
    def words(self, at, *v): self.write(at, struct.pack(f"<{len(v)}I", *[x & 0xffffffff for x in v]))
    def text(self, at, most=80): return self.read(at, most).split(b"\0")[0].decode("utf8", "replace")

    # ------------------------------------------------------------ i segnaposto
    def fake(self, name, what=0):
        """[what]: il valore da rispondere, o una funzione della scheda che lo calcola. None da una funzione: si continua con il
        programma vero; "salta": la funzione ha già deciso dove si va."""
        if name not in self.symbols: raise KeyError(name)
        at = self.symbols[name]
        self.stubs[at] = (name, what)
        assert self.command(f"Z0,{at:x},2") == "OK"

    def unfake(self, name):
        at = self.symbols[name]
        del self.stubs[at]
        assert self.command(f"z0,{at:x},2") == "OK"

    def run(self, seconds, until=None, times=1):
        """Fa girare per [seconds] secondi veri, o finché nei messaggi [until] compare [times] volte."""
        end = time.time() + seconds
        look = 0
        self.send("vCont;c")
        while time.time() < end:
            r = self.receive(0.25)
            if until and time.time() > look:
                look = time.time() + 0.5
                if len(re.findall(until, self.messages())) >= times: break
            if r is None: continue
            if r[0] not in "TS": continue
            m = re.search(r"thread:([^;]+);", r)
            if m: self.command("Hg" + m[1])
            self.handle(m[1] if m else None)
            self.send("vCont;c")
            r = None
        if r is None: self.stop()
        return bool(until and len(re.findall(until, self.messages())) >= times)

    def handle(self, thread):
        pc = self.reg(PC)
        if pc not in self.stubs: return
        name, what = self.stubs[pc]
        self.hits[name] = self.hits.get(name, 0) + 1
        v = what(self) if callable(what) else what
        if v is None:
            self.command(f"z0,{pc:x},2")
            self.command(f"vCont;s:{thread}" if thread else "s")
            self.command(f"Z0,{pc:x},2")
            return
        if v == "salta": return
        self.reg(A0, v)
        self.reg(PC, self.reg(RA))

    def stop(self):
        self.s.sendall(b"\x03")
        while self.receive(3) is not None: pass

    def mend(self):
        """
        Rimedia a un difetto noto dell'emulatore. Quando un compito usa per la prima volta i numeri con la virgola la prima istruzione fallisce apposta: il sistema gli dà i
        registri e la ripete. Che sia una di quelle lo dice un registro del chip, e se l'istruzione legge o scrive fflags, frm o fcsr l'emulatore non lo riempie: il sistema
        la crede un errore vero e si ferma, "Illegal instruction". Qui, nel punto in cui lo decide, si guarda l'istruzione, e solo se è una di quelle tre si fa la strada
        giusta. Quante volte è servito resta in [mended], e la prova lo scrive.
        """
        self.mended = 0

        def look(b):
            code = b.reg(5)
            if b.reg(8) != 2 or code & 127 != 0x73 or not code >> 12 & 3 or code >> 20 not in (1, 2, 3): return None
            b.mended += 1
            b.reg(PC, b.symbols["rtos_save_fpu_coproc"])
            return "salta"
        self.fake("_panic_handler_not_coproc", look)

    def stopped(self):
        """La prova sta per fermare apposta il programma. Se lo fanno insieme i due processori la fermata è una."""
        self.provoked.add(self.messages().count("ESP-ROM:"))

    def ends(self):
        """
        Com'è finita ogni partenza tranne l'ultima: "fermo" se il programma si è fermato, "voluto" se ha deciso lui di ripartire, e lo ha scritto, "?" se non si sa. La
        seconda parola è la riga da leggere. "riavvio": aveva già deciso di ripartire, e mentre il sistema spegneva l'altro processore quello ha fatto in tempo a sbagliare un
        accesso. Il riavvio non aspetta nemmeno che finisca di scriverlo, e infatti l'indirizzo manca: non cambia niente, ma non si nasconde.
        """
        out = []
        boots = self.messages().split("ESP-ROM:")[1:]
        for k, m in enumerate(boots):
            # A inizio riga: le stesse parole, dopo, sono la causa ripetuta dal display.
            stopped = re.search(r"(?m)^(?:Guru Meditation Error|abort\(\) was called|assert failed)[^\r\n]*", m)
            why = re.findall(r"[^\r\n]*(?:prima di ripartire|scelto a mano: riparto|riavvio, tentativo|il pannello non parte, tentativo|torna la versione di prima)[^\r\n]*", m[:stopped.start()] if stopped else m)
            if stopped and why and "MEPC" not in m: out += [("voluto", why[-1]), ("riavvio", stopped[0].strip())]
            elif stopped: out.append(("fermo", stopped[0].strip()))
            elif k < len(boots) - 1:
                out.append(("voluto", why[-1]) if why else ("?", m[-200:].strip()))
        return out

    def messages(self): return open(self.log, "rb").read().decode("utf8", "replace")

    def close(self):
        self.qemu.kill()
        self.qemu.wait()
        self.s.close()
