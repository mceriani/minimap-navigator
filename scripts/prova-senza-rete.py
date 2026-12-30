#!/usr/bin/env python3
"""L'app senza rete, sull'emulatore: scarica la mappa dal menu, spegne tutto, e deve disegnare e calcolare lo stesso.

prova-senza-rete.py CARTELLA: la cartella preparata da scripts/mappa/liguria-di-prova.sh. L'app va compilata con PROVA_MAPPA, PROVA_PERCORSI e
PROVA_RICERCA verso questo computer: agli ultimi due non risponde nessuno, così un percorso che arriva può averlo fatto solo il telefono.
"""
import functools
import http.server
import importlib.util
import json
import os
import re
import sys
import threading
import time

QUI = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("navigazione", os.path.join(QUI, "prova-navigazione.py"))
n = importlib.util.module_from_spec(spec)
spec.loader.exec_module(n)

# In mezzo alla strada: chi parte da un piazzale, per l'app, non ha ancora cominciato il percorso, e finché non lo tocca non lo può lasciare.
GENOVA = (44.40710, 8.93467)
NERVI = (44.38300, 9.03900)
SAVONA = {"name": "Savona", "where": "Liguria", "lat": 44.3080, "lon": 8.4800}
errori = []


def serve(ok, testo):
    print("ok:" if ok else "ERRORE:", testo, flush=True)
    if not ok:
        errori.append(testo)
    return ok


def fermo(p, volte=4, ms=0.0, gradi=90.0):
    for _ in range(volte):
        n.gps((*p, gradi, ms))
        time.sleep(1)


def finestra():
    n.adb("shell", "uiautomator", "dump", "/sdcard/finestra.xml")
    return n.adb("shell", "cat", "/sdcard/finestra.xml")


def sgombra(f):
    """Sulle macchine lente l'emulatore copre lo schermo con l'avviso che una SUA app non risponde. Se non risponde la nostra, resta lì."""
    avviso = re.search(r'text="([^"]*) isn(?:\'|&apos;|&#39;)t responding"', f)
    if avviso and "Minimap" not in avviso[1]:
        print("chiuso l'avviso dell'emulatore:", avviso[1], flush=True)
        n.tocca_testo('text="Close app"')
        time.sleep(2)


def scritto(testo, secondi):
    def c_e():
        f = finestra()
        sgombra(f)
        return testo in f
    return n.aspetta(c_e, secondi)


def main(cartella):
    os.makedirs("schermate", exist_ok=True)
    server = functools.partial(http.server.SimpleHTTPRequestHandler, directory=cartella)
    threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 8004), server).serve_forever, daemon=True).start()
    n.adb("root")
    time.sleep(3)
    for permesso in "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS":
        n.adb("shell", "pm", "grant", n.APP, "android.permission." + permesso)
    n.adb("logcat", "-G", "16M")
    print("carico prima di partire:", n.aspetta_calma())
    n.adb("shell", "am", "force-stop", "com.google.android.apps.nexuslauncher")
    sgombra(finestra())

    # La mappa si scarica dal menu, come farà chi usa l'app.
    n.adb("logcat", "-c")
    n.adb("shell", "am", "start", "-n", f"{n.APP}/.MainActivity", "--es", "pagina", "PHONE", "--ez", "diag", "true")
    fermo(GENOVA)
    serve(scritto("Scarica la mappa", 60), "il menu offre di scaricare la mappa")
    n.foto("mappa-1-menu-prima")
    time.sleep(3)
    n.tocca_testo('text="Scarica la mappa"')
    # Il Wi-Fi dell'emulatore a volte passa per una rete a consumo: allora il lavoro si fa partire a mano, che per il resto è uguale.
    if not n.aspetta(lambda: re.search(r"mappa (aggiornata|non aggiornata)", n.registro()), 60):
        print(n.adb("shell", "cmd", "jobscheduler", "get-job-state", n.APP, "12"), n.adb("shell", "cmd", "jobscheduler", "run", "-f", n.APP, "12"))
    n.foto("mappa-2-menu-durante")
    serve(n.aspetta(lambda: "mappa aggiornata: 20260102" in n.registro(), 300), "la mappa arriva fino all'ultima versione")
    time.sleep(3)
    n.foto("mappa-3-menu-dopo")
    serve(scritto("Tutta l'Italia", 10), "il menu dice che c'è")
    time.sleep(2)

    # Da qui in poi senza niente: né Wi-Fi né dati, e i riquadri già scaricati dalla rete si buttano.
    n.adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    n.adb("shell", "am", "force-stop", n.APP)
    n.adb("shell", f"rm -rf /data/data/{n.APP}/cache/* /data/data/{n.APP}/files/mbgl-offline.db*")
    prefs = f"/data/data/{n.APP}/shared_prefs/impostazioni.xml"
    recenti = json.dumps([SAVONA], ensure_ascii=False).replace("&", "&amp;").replace('"', "&quot;")
    xml = n.adb("shell", "cat", prefs)
    riga = f'<string name="recents">{recenti}</string>'
    xml = xml.replace("</map>", riga + "\n</map>") if "</map>" in xml else f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>{riga}</map>\n"
    with open("impostazioni.xml", "w") as f:
        f.write(xml)
    chi = n.adb("shell", "stat", "-c", "%u:%g", f"/data/data/{n.APP}").strip()
    n.adb("push", "impostazioni.xml", prefs)
    n.adb("shell", f"chown {chi} {prefs}; restorecon {prefs}")
    time.sleep(3)
    serve("Active default network: none" in n.adb("shell", "dumpsys", "connectivity"), "l'emulatore è senza rete")

    fatto = threading.Event()

    def posizioni():
        while not fatto.is_set():
            (lat, lon), ms = dove
            fermo((lat, lon), 1, ms)
            # Verso est, alla velocità detta, se intanto non è stata spostata.
            if ms and dove[0] == (lat, lon):
                dove[0] = (lat, lon + ms / 79_400)
    dove = [GENOVA, 0.0]
    threading.Thread(target=posizioni, daemon=True).start()
    serve(n.apri("--ei", "style", "0", "--es", "options", n.OPZIONI), "le strade si vedono senza rete")
    time.sleep(10)
    n.foto("senza-rete-1-mappa")
    time.sleep(3)

    schermo = n.Schermo()
    schermo.dove_andiamo()
    serve(scritto("Savona", 20), "la ricerca mostra le ultime destinazioni")
    n.tocca_testo('text="Savona"')
    serve(n.aspetta(lambda: "percorso pronto (START)" in n.registro(), 40), "il percorso arriva senza rete")
    time.sleep(8)
    n.foto("senza-rete-2-viaggio")
    time.sleep(3)
    schermo.strada_chiusa()
    serve(n.aspetta(lambda: "percorso pronto (CLOSED)" in n.registro(), 40), "strada chiusa: un'altra strada senza rete")
    time.sleep(6)
    n.foto("senza-rete-3-strada-chiusa")
    time.sleep(6)
    n.foto("senza-rete-3b-strada-chiusa")
    time.sleep(3)
    # L'auto ricompare da un'altra parte: il percorso va rifatto.
    dove[:] = [NERVI, 8.0]
    # Dopo la strada chiusa il ricalcolo può chiamarsi ancora CLOSED: conta che arrivi un terzo percorso.
    serve(n.aspetta(lambda: n.registro().count("percorso pronto (") >= 3, 60), "il ricalcolo funziona senza rete")
    time.sleep(8)
    n.foto("senza-rete-4-ricalcolo")
    time.sleep(6)
    n.foto("senza-rete-4b-ricalcolo")
    time.sleep(3)
    fatto.set()
    r = n.registro()
    print("\n".join(x for x in r.splitlines() if "percorso pronto" in x or "mappa sul telefono" in x))
    errori.extend(n.controlla("senza-rete-logcat.txt"))
    for e in errori:
        print("ERRORE:", e)
    return 1 if errori else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
