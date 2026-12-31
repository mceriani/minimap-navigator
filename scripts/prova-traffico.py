#!/usr/bin/env python3
"""Il traffico sull'emulatore, con un motore, una ricerca e un Google finti (finto_google.py): lo chiama prova-emulatore.sh alla fine del giro completo.

L'auto resta ferma alla partenza, in Corso Buenos Aires a Milano. Sulla strada di adesso c'è una coda di 15 minuti: a traffico spento non si deve
vedere niente, acceso l'ora diventa rossa e compare la proposta. L'app va compilata con PROVA_PERCORSI, PROVA_RICERCA e PROVA_TRAFFICO.
"""
import importlib.util
import os
import re
import sys
import threading
import time
import traceback

import finto_google

QUI = os.path.dirname(os.path.abspath(__file__))
_dove = importlib.util.spec_from_file_location("navigazione", os.path.join(QUI, "prova-navigazione.py"))
n = importlib.util.module_from_spec(_dove)
_dove.loader.exec_module(n)
errori = []


def serve(ok, testo):
    print(("ok: " if ok else "ERRORE: ") + testo, flush=True)
    if not ok:
        errori.append(testo)
    return ok


def scritto(testo, secondi):
    return n.aspetta(lambda: re.search(testo, n.registro()), secondi)


def tasto(nome):
    """Dove l'app dice che è un tasto della proposta."""
    m = re.findall(rf"proposta: .*{nome} (\d+) (\d+)", n.registro())
    if m:
        n.adb("shell", "input", "tap", *m[-1])
    return bool(m)


def parti(schermo, tonda, *altro):
    """Apre l'app e parte per l'unico posto che la ricerca finta conosce."""
    if not serve(n.apri("--ez", "round", str(tonda).lower(), *altro), "la mappa si vede"):
        return False
    time.sleep(3)
    # Sulla vista tonda i tasti sono altrove: dal menu si parte allo stesso modo.
    if tonda:
        schermo.menu_tonda()
        time.sleep(3)
        schermo.tocca(schermo.w * 0.27, schermo.h - schermo.sotto - 419)
    else:
        schermo.dove_andiamo()
    time.sleep(4)
    n.adb("shell", "input", "text", "piazza")
    time.sleep(6)
    if not n.tocca_testo("Paese di Prova"):
        print("riga della ricerca non letta: tocco la prima")
        schermo.tocca(schermo.w / 2, 160)
    return serve(scritto(r"percorso pronto \(START\)", 30), "arriva il percorso")


def scene():
    schermo = n.Schermo()
    google = lambda: finto_google.viste[finto_google.GOOGLE]

    # Le pagine del menu: il traffico si accende da lì, e la prima volta l'app dice che cosa riceve Google.
    if serve(n.apri("--es", "pagina", "TRIP"), "la mappa si vede dietro le opzioni di viaggio"):
        time.sleep(3)
        n.foto("t0-traffico-spento-menu")
        time.sleep(3)
        schermo.traffico()
        time.sleep(3)
        n.foto("t1-traffico-condizioni")
        time.sleep(3)
        # Senza il sì alle condizioni resta spento: "Annulla" non cambia niente.
        serve(n.tocca_testo("ACCENDI") or n.tocca_testo("Accendi"), "c'è il tasto per accettare le condizioni")
        time.sleep(3)
        n.foto("t2-traffico-acceso-menu")
        time.sleep(3)

    if parti(schermo, False, "--ez", "traffico", "false"):
        time.sleep(15)
        n.foto("t3-viaggio-traffico-spento")
        time.sleep(3)
        serve(google() == 0, f"a traffico spento Google non riceve niente (richieste: {google()})")
    # Senza dire niente da fuori: vale quello scelto prima nel menu.
    if parti(schermo, False):
        if serve(scritto("proposta: ", 90), "acceso dal menu, compare la strada più veloce"):
            time.sleep(1)
            n.foto("t4-proposta")
            time.sleep(3)
            serve(tasto("Cambia") and scritto("strada più veloce scelta", 10), "toccando Cambia si prende")
            time.sleep(12)
            n.foto("t5-dopo-cambia")
            time.sleep(3)
    if parti(schermo, True, "--ez", "traffico", "true"):
        if serve(scritto("proposta: ", 90), "la proposta compare anche sulla vista tonda"):
            time.sleep(1)
            n.foto("t6-proposta-tonda")
            time.sleep(3)
            serve(tasto("No") and scritto("proposta chiusa", 10), "toccando No sparisce")
            time.sleep(3)
            n.foto("t7-coda-tonda")
            time.sleep(3)
            serve("strada più veloce scelta" not in n.registro(), "e si resta sulla strada di prima")
    if parti(schermo, True, "--ez", "traffico", "true", "--ez", "barre", "true"):
        if serve(scritto("proposta: ", 90), "e con le barre"):
            # Chi non risponde resta sulla sua strada.
            serve(scritto("proposta chiusa", 40), "senza rispondere sparisce da sola")
            time.sleep(2)
            n.foto("t8-coda-barre")
            time.sleep(3)
    serve(not finto_google.rifiutate, f"nessuna richiesta fatta male a Google {finto_google.rifiutate[:2]}")
    serve(n.davanti(), "l'app resta davanti")


def main():
    os.makedirs("schermate", exist_ok=True)
    finto_google.accendi()
    n.adb("shell", "pm", "grant", n.APP, "android.permission.POST_NOTIFICATIONS")
    n.adb("logcat", "-G", "16M")
    fermo = threading.Event()

    def resta():
        while not fermo.is_set():
            n.gps(finto_google.DATI["partenza"])
            fermo.wait(1)
    sosta = threading.Thread(target=resta)
    sosta.start()
    try:
        scene()
    except Exception:
        traceback.print_exc()
        errori.append("la prova del traffico si è interrotta")
    finally:
        fermo.set()
        sosta.join()
    errori.extend(n.controlla("t-traffico-logcat.txt"))
    n.adb("shell", "am", "force-stop", n.APP)
    print("richieste ai finti:", finto_google.viste)
    for e in errori:
        print("ERRORE:", e)
    return 1 if errori else 0


if __name__ == "__main__":
    sys.exit(main())
