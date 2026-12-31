#!/usr/bin/env python3
"""Un viaggio vero sull'emulatore, dalla ricerca all'arrivo, e poi uno simulato: lo chiama prova-emulatore.sh quando VIAGGIO non è vuoto.

L'auto fa sempre la stessa strada, secondo per secondo. Ricerca e percorsi rispondono con quello che il motore ha già detto una volta
(prova-navigazione.json.gz): così la prova è sempre uguale e non disturba i server pubblici. L'app va compilata con PROVA_PERCORSI e
PROVA_RICERCA che puntano qui. Dati di OpenStreetMap, licenza ODbL.
"""
import gzip
import http.server
import json
import math
import os
import re
import subprocess
import sys
import threading
import time
import traceback

QUI = os.path.dirname(os.path.abspath(__file__))
APP = "it.minimapnav"
# Quelle di base più altezza dei palazzi e percorso in risalto, le due più pesanti: i tempi del disegno restano nel registro.
OPZIONI = "FOCUS,BUILDINGS,HEIGHTS,GREEN,MINOR_ROADS,ONEWAY,BRIDGES,LIGHTS,FUEL,PARKING,NAMES"
DATI = json.load(gzip.open(os.path.join(QUI, "prova-navigazione.json.gz")))
CADUTA = re.compile(r"Process: it\.minimapnav|Fatal signal.*\(it\.minimapnav\)|>>> it\.minimapnav <<<|ANR in it\.minimapnav")
# Quanto ci mette a rispondere un server vero: prima dell'altra strada si deve vedere che l'app la sta cercando.
ATTESA_S = 2.5


def metri(a, b):
    return math.hypot((a[0] - b[0]) * 110540, (a[1] - b[1]) * 111320 * math.cos(math.radians(a[0])))


def risposta(corpo):
    """La risposta registrata più vicino a dove si trova l'auto, con o senza una strada chiusa."""
    r = json.loads(corpo)
    qui = r["locations"][0]
    chiusa = "linear_cost_factors" in r or "exclude_locations" in r
    adatte = [x for x in DATI["risposte"] if x["chiusa"] == chiusa] or DATI["risposte"]
    x = min(adatte, key=lambda x: metri((x["lat"], x["lon"]), (qui["lat"], qui["lon"])))
    print(f"percorso chiesto, chiusa={chiusa}, risposta registrata a {metri((x['lat'], x['lon']), (qui['lat'], qui['lon'])):.0f} m", flush=True)
    return x["risposta"]


class Server(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def manda(self, dati):
        b = json.dumps(dati).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_POST(self):
        corpo = self.rfile.read(int(self.headers["Content-Length"]))
        time.sleep(ATTESA_S)
        try:
            self.manda(risposta(corpo))
        except BrokenPipeError:
            pass

    def do_GET(self):
        self.manda(DATI["ricerca"])


def adb(*a, **k):
    """Quello che risponde adb. Se l'emulatore è così lento da non rispondere, niente: il viaggio va avanti lo stesso."""
    try:
        return subprocess.run(["adb", *a], capture_output=True, text=True, timeout=60, **k).stdout
    except subprocess.TimeoutExpired:
        print("adb non risponde:", *a[:4], flush=True)
        return ""


def nmea(lat, lon, gradi, ms):
    """Le due frasi con cui un GPS dice dov'è: solo la seconda porta velocità e direzione."""
    def angolo(v, cifre):
        v = abs(v)
        return f"{int(v):0{cifre}d}{(v - int(v)) * 60:08.5f}"
    ora = time.strftime("%H%M%S", time.gmtime())
    dove = f"{angolo(lat, 2)},{'N' if lat >= 0 else 'S'},{angolo(lon, 3)},{'E' if lon >= 0 else 'W'}"
    return [f"$GPGGA,{ora},{dove},1,08,,120.0,M,0.,M,,,*47",
            f"$GPRMC,{ora},A,{dove},{ms / 0.514444:.2f},{gradi:.2f},{time.strftime('%d%m%y', time.gmtime())},0.0,W*47"]


def gps(p):
    for frase in nmea(*p):
        adb("emu", "geo", "nmea", frase)


class Schermo:
    """Misure dello schermo e punti da toccare, con le stesse formule di HudView (in dp)."""

    def __init__(self):
        w, h = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size"))[-1]
        self.dp = int(re.findall(r"(\d+)", adb("shell", "wm", "density"))[-1]) / 160
        self.w, self.h = int(w) / self.dp, int(h) / self.dp
        # I tre tasti di Android in basso, e in alto la barra con l'ora.
        self.sotto, self.sopra = 48, 52

    def tocca(self, x, y):
        adb("shell", "input", "tap", str(round(x * self.dp)), str(round(y * self.dp)))

    def dove_andiamo(self):
        self.tocca(self.w / 2 + 12, self.h - self.sotto - 66)

    def strada_chiusa(self):
        self.tocca(self.w - 44, self.h - self.sotto - 184)

    def secondo_posto(self):
        """La seconda riga della ricerca: Via Mancini."""
        self.tocca(self.w / 2, 225)

    def menu(self):
        self.tocca(self.w - 50, self.h - self.sotto - 66)

    def menu_tonda(self):
        """Sulla vista tonda il menu è il secondo dei due tasti sotto il cerchio."""
        cerchio = self.sopra + (self.h - self.sopra - self.sotto) * 0.46 + self.w / 2 - 14
        self.tocca(self.w / 2 + 42, min(cerchio + 48, self.h - self.sotto - 70))

    # Dentro il menu: le distanze dai tasti di Android sono quelle di MenuPanel e LookPages, con le scritte di grandezza normale.
    def simula(self):
        """"Simula un viaggio", il tasto grande a destra."""
        self.tocca(self.w * 0.73, self.h - self.sotto - 419)

    def aspetto(self):
        """La voce "Aspetto della mappa"."""
        self.tocca(self.w / 2, self.h - self.sotto - 273)

    def traffico(self):
        """In "Opzioni di viaggio": l'interruttore "Traffico"."""
        self.tocca(self.w / 2, self.h - self.sotto - 138)

    def rotonda(self):
        """In "Aspetto della mappa", partendo dalla vista intera."""
        self.tocca(self.w * 0.71, self.h - self.sotto - 466)

    def intera(self):
        """In "Aspetto della mappa", partendo dalla vista rotonda: lì sotto "Vista" ci sono due interruttori in più."""
        self.tocca(self.w * 0.29, self.h - self.sotto - 562)

    def neon(self):
        """In "Aspetto della mappa": il secondo stile."""
        self.tocca(self.w / 2, self.h - self.sotto - 370)

    def fuori(self):
        """Un tocco sopra la scheda chiude il menu, a qualunque pagina."""
        self.tocca(self.w / 2, 120)

    def pausa(self):
        self.tocca(44, self.h - self.sotto - 184)

    def veloce(self):
        """Accanto alla pausa: 1x, 2x, 4x."""
        self.tocca(116, self.h - self.sotto - 184)


def tocca_testo(testo):
    """Tocca la riga che contiene [testo]: vale per la ricerca, che è fatta di scritte vere."""
    adb("shell", "uiautomator", "dump", "/sdcard/finestra.xml")
    for nodo in re.findall(r"<node [^>]*>", adb("shell", "cat", "/sdcard/finestra.xml")):
        if testo in nodo and "EditText" not in nodo:
            x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', nodo).groups())
            adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
            return True
    return False


def foto(nome):
    """In un altro processo: una schermata prende un paio di secondi, e intanto l'auto deve andare avanti."""
    subprocess.Popen(f"adb exec-out screencap -p > schermate/{nome}.png", shell=True)


def registro():
    return adb("logcat", "-d", "-v", "time")


def davanti():
    return any("ResumedActivity" in r and APP in r for r in adb("shell", "dumpsys", "activity", "activities").splitlines())


def aspetta(cosa, secondi):
    fine = time.time() + secondi
    while time.time() < fine:
        if cosa():
            return True
        time.sleep(1)
    return False


def carico():
    """Quanti processi vogliono il processore, nell'ultimo minuto."""
    try:
        return float(adb("shell", "cat", "/proc/loadavg").split()[0])
    except (IndexError, ValueError):
        return 99.0


def aspetta_calma():
    """L'emulatore appena acceso lavora per conto suo per qualche minuto, e chiude le app che non rispondono entro 5 secondi."""
    aspetta(lambda: carico() < 6, 150)
    return carico()


def apri(*altro):
    """Apre l'app e aspetta le strade. Se Android la chiude perché l'emulatore era ancora troppo lento, riprova."""
    for prova in range(3):
        adb("shell", "am", "force-stop", APP)
        adb("logcat", "-c")
        adb("shell", "am", "start", "-n", f"{APP}/.MainActivity", "--ez", "round", "false", "--ei", "style", "0", "--ez", "diag", "true", *altro)
        time.sleep(5)
        aspetta(lambda: "strade visibili" in registro() or not adb("shell", "pidof", APP).strip(), 120)
        r = registro()
        if "strade visibili" in r and not CADUTA.search(r):
            return True
        # Una chiusura per un errore dell'app non si riprova: è un difetto. Il registro lo salva main().
        if "ANR in " + APP not in r:
            return False
        print(f"avvio {prova + 1}: l'app non rispondeva, carico {carico()}, riprovo", flush=True)
        print("\n".join(x for x in r.splitlines() if "ANR in" in x or "Reason:" in x or "Load:" in x), flush=True)
        aspetta_calma()
    return False


def dopo_i_ricalcoli(r):
    """Cosa dice il registro tra ogni percorso ricalcolato e la sua linea. La linea arriva sempre, e intanto il risalto non si spegne."""
    pezzi = re.split(r"percorso pronto \((?:CLOSED|OFF_ROUTE)\)", r)[1:]
    attese = [re.search(r"linea nuova dopo (\d+) ms", p) for p in pezzi]
    print("linea nuova dopo un ricalcolo, ms:", [int(m.group(1)) if m else None for m in attese], flush=True)
    return bool(pezzi) and all(m and "percorso in risalto: spento" not in p[:m.end()] for m, p in zip(attese, pezzi))


def viaggio():
    errori = []

    def serve(ok, testo):
        print(("ok: " if ok else "ERRORE: ") + testo, flush=True)
        if not ok:
            errori.append(testo)
        return ok

    traccia, segni = DATI["traccia"], DATI["segni"]
    partenza = traccia[0][:3] + [0.0]
    fermo = threading.Event()

    def resta():
        while not fermo.is_set():
            gps(partenza)
            fermo.wait(1)
    sosta = threading.Thread(target=resta)
    sosta.start()
    schermo = Schermo()
    try:
        if not serve(apri("--es", "options", OPZIONI), "la mappa si vede"):
            return errori
        # Se l'emulatore ripete da solo una posizione vecchia, l'auto salterebbe avanti e indietro: meglio saperlo subito.
        visti = set()
        for _ in range(8):
            visti |= {(float(x), float(y)) for x, y in re.findall(r"\[gps (-?\d+\.\d+),(-?\d+\.\d+)", adb("shell", "dumpsys", "location"))}
            time.sleep(0.4)
        print("posizioni viste:", visti)
        serve(all(metri(x, partenza) < 50 for x in visti), "nessuna posizione vecchia in mezzo a quelle nuove")
        foto("n0-ferma")
        time.sleep(3)
        schermo.dove_andiamo()
        time.sleep(4)
        adb("shell", "input", "text", "esselunga")
        time.sleep(6)
        foto("n1-ricerca")
        time.sleep(3)
        # Le scritte si leggono solo se Android vede lo schermo fermo, e con la mappa sotto non è detto: allora si va a misura.
        if not tocca_testo("Mancini"):
            print("righe della ricerca non lette: tocco la seconda")
            schermo.secondo_posto()
        if not serve(aspetta(lambda: "percorso pronto (START)" in registro(), 30), "arriva il primo percorso"):
            foto("n2-errore")
            return errori
    finally:
        fermo.set()
        sosta.join()

    fare = {}

    def a(segno, dopo, cosa):
        fare.setdefault(segni[segno] + dopo, []).append(cosa)

    a("partenza", 6, lambda: foto("n2-partenza"))
    a("svolta", -8, lambda: foto("n3-prima-della-svolta"))
    a("svolta", 0, lambda: foto("n3b-alla-svolta"))
    a("rotonda", 0, lambda: foto("n4-rotonda"))
    a("chiusa", 0, schermo.strada_chiusa)
    a("chiusa", 2, lambda: foto("n5-strada-chiusa"))
    a("chiusa", 8, lambda: foto("n5b-altra-strada"))
    # La svolta sbagliata si guarda sulla vista tonda: lì "strada chiusa" compare da solo, e dopo il ricalcolo resta 12 secondi.
    a("chiusa-percorso", 20, schermo.menu)
    a("chiusa-percorso", 23, schermo.aspetto)
    a("chiusa-percorso", 26, schermo.rotonda)
    a("chiusa-percorso", 29, schermo.fuori)
    a("chiusa-percorso", 34, lambda: foto("n5c-tonda"))
    for s in (6, 9, 12, 16):
        a("uno-sbagliata", s, lambda s=s: foto(f"n6-svolta-sbagliata-{s}s"))
    a("schermo-spento", 0, lambda: adb("shell", "input", "keyevent", "KEYCODE_SLEEP"))
    a("schermo-acceso", 0, lambda: adb("shell", "input", "keyevent", "KEYCODE_WAKEUP"))
    a("schermo-acceso", 1, lambda: adb("shell", "wm", "dismiss-keyguard"))
    a("schermo-acceso", 6, lambda: foto("n7-schermo-riacceso"))
    a("schermo-acceso", 9, schermo.menu_tonda)
    a("schermo-acceso", 11, lambda: foto("n8-menu"))
    a("schermo-acceso", 14, schermo.aspetto)
    a("schermo-acceso", 16, lambda: foto("n8b-aspetto-tonda"))
    a("schermo-acceso", 19, schermo.intera)
    a("schermo-acceso", 22, schermo.fuori)
    a("schermo-acceso", 27, lambda: foto("n9-telefono"))
    a("arrivo", -6, lambda: foto("n10-quasi-arrivati"))
    a("arrivati", 2, lambda: foto("n11-arrivo"))

    inizio = time.time()
    ritardo = 0.0
    for i, p in enumerate(traccia):
        time.sleep(max(0.0, inizio + i - time.time()))
        ritardo = max(ritardo, time.time() - inizio - i)
        gps(p)
        for cosa in fare.get(i, []):
            threading.Thread(target=cosa).start()
    print(f"viaggio di {len(traccia)} s, ritardo massimo {ritardo:.1f} s")
    time.sleep(10)
    foto("n12-dopo")
    time.sleep(4)

    r = registro()
    serve("percorso pronto (CLOSED)" in r, "\"strada chiusa\" dà un'altra strada")
    serve(r.count("percorso pronto (OFF_ROUTE)") == 2, f"due ricalcoli, uno a schermo spento (visti {r.count('percorso pronto (OFF_ROUTE)')})")
    ore = re.findall(r"^\S+ (\S+?)\.\d+ .*percorso pronto \((\w+)\)", r, re.M)
    print("percorsi:", ore)
    serve(dopo_i_ricalcoli(r), "dopo ogni ricalcolo arriva la linea nuova, e il risalto resta acceso")
    serve("arrivati" in r, "arriva a destinazione")
    serve("viaggio finito" in r, "alla fine il viaggio si chiude da solo")
    serve(davanti(), "l'app resta davanti")
    serve(APP + "/.JourneyService" not in adb("shell", "dumpsys", "activity", "services", APP), "il servizio del viaggio si ferma")
    return errori


def simulazione():
    """Un viaggio simulato verso un posto cercato, con la pausa: l'auto deve fermarsi, lasciar cambiare stile e ripartire."""
    errori = []

    def serve(ok, testo):
        print(("ok: " if ok else "ERRORE: ") + testo, flush=True)
        if not ok:
            errori.append(testo)
        return ok

    def scritto(testo, secondi=20):
        return aspetta(lambda: testo in registro(), secondi)

    partenza = DATI["traccia"][0][:3] + [0.0]
    fermo = threading.Event()

    def resta():
        while not fermo.is_set():
            gps(partenza)
            fermo.wait(1)
    sosta = threading.Thread(target=resta)
    sosta.start()
    schermo = Schermo()
    try:
        if not serve(apri("--es", "options", OPZIONI), "la mappa si vede prima della simulazione"):
            return errori
        time.sleep(3)
        schermo.menu()
        time.sleep(3)
        foto("s0-menu")
        time.sleep(3)
        schermo.simula()
        time.sleep(4)
        foto("s1-simula-verso-dove")
        time.sleep(3)
        adb("shell", "input", "text", "esselunga")
        time.sleep(6)
        if not tocca_testo("Mancini"):
            schermo.secondo_posto()
        if not serve(scritto("viaggio simulato iniziato") and scritto("percorso pronto (START)", 30), "la simulazione parte su un percorso vero"):
            foto("s2-errore")
            return errori
        time.sleep(30)
        foto("s2-in-viaggio")
        time.sleep(3)
        schermo.pausa()
        serve(scritto("simulazione in pausa"), "il tasto pausa la ferma")
        time.sleep(4)
        foto("s3-in-pausa")
        time.sleep(3)
        schermo.menu()
        time.sleep(3)
        schermo.aspetto()
        time.sleep(3)
        schermo.neon()
        serve(scritto("stile cambiato"), "in pausa si cambia stile")
        time.sleep(3)
        foto("s4-in-pausa-altro-stile")
        time.sleep(3)
        schermo.fuori()
        time.sleep(8)
        foto("s4b-menu-chiuso")
        time.sleep(3)
        schermo.pausa()
        serve(scritto("simulazione ripresa"), "il tasto la fa ripartire")
        time.sleep(15)
        foto("s5-ripartita")
        time.sleep(3)
        schermo.veloce()
        time.sleep(2)
        schermo.veloce()
        time.sleep(3)
        foto("s6-quattro-volte")
        time.sleep(8)
        foto("s6b-quattro-volte-dopo")
        time.sleep(3)
        serve(davanti(), "l'app resta davanti anche nella simulazione")
    finally:
        fermo.set()
        sosta.join()
    return errori


def main():
    os.makedirs("schermate", exist_ok=True)
    for porta in (8002, 8003):
        threading.Thread(target=http.server.ThreadingHTTPServer(("127.0.0.1", porta), Server).serve_forever, daemon=True).start()
    # La domanda sugli avvisi si prova a parte: qui coprirebbe la partenza.
    adb("shell", "pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
    adb("shell", "am", "force-stop", APP)
    # I controlli finali leggono tutto il viaggio: con il registro normale le prime righe a quel punto sarebbero già uscite.
    adb("logcat", "-G", "16M")
    print("carico dell'emulatore prima di partire:", aspetta_calma())

    errori = []
    # Con SOLO=simulazione si salta il viaggio vero.
    if os.environ.get("SOLO") != "simulazione":
        try:
            errori += viaggio()
        except Exception:
            # Il registro si salva lo stesso: è l'unico modo per capire cos'è successo.
            traceback.print_exc()
            errori.append("il viaggio di prova si è interrotto")
        errori += controlla("n-viaggio-logcat.txt")
    try:
        errori += simulazione()
    except Exception:
        traceback.print_exc()
        errori.append("la simulazione di prova si è interrotta")
    errori += controlla("s-simulazione-logcat.txt")
    adb("shell", "am", "force-stop", APP)
    for e in errori:
        print("ERRORE:", e)
    return 1 if errori else 0


def controlla(file):
    """Salva il registro e ci cerca chiusure ed errori: apri() lo svuota."""
    errori = []
    r = registro()
    tenere = re.compile(r"minimapnav|WATCHDOG|/(MinimapNav|Mbgl[^ (:]*|AndroidRuntime|ActivityManager|libc|DEBUG) *\(")
    with open("schermate/" + file, "w") as f:
        f.writelines(x + "\n" for x in r.splitlines() if tenere.search(x))
    if CADUTA.search(r):
        errori.append("l'app si è chiusa o bloccata")
    if re.search(r"disegno strade saltato|percorso illeggibile", r):
        errori.append("errori nel registro")
    return errori


if __name__ == "__main__":
    sys.exit(main())
