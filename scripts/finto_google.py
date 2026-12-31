"""Motore, ricerca e Google finti per provare il traffico: rispondono sempre le stesse cose e non disturbano nessun server vero.

Due strade già calcolate dal motore tra gli stessi due posti (prova-traffico.json.gz, dati di OpenStreetMap, licenza ODbL): su quella di adesso c'è
una coda di 15 minuti, l'altra è libera e senza coda sarebbe più lunga di 4. Google finto cronometra la strada che gli si chiede, pezzo per pezzo,
come quello vero, e rifiuta le richieste fatte male.
    python3 scripts/finto_google.py     resta acceso, per provare dal computer
"""
import gzip
import http.server
import json
import math
import os
import threading
import time

DATI = json.load(gzip.open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "prova-traffico.json.gz")))
PERCORSI, RICERCA, GOOGLE = map(int, os.environ.get("PORTE", "8002 8003 8005").split())
CODA_S = 900
CAMPI = {"routes.legs.duration", "routes.legs.staticDuration", "routes.legs.polyline.encodedPolyline"}
"""Quante richieste sono arrivate, per porta, e quelle rifiutate."""
viste = {PERCORSI: 0, RICERCA: 0, GOOGLE: 0}
rifiutate = []


def metri(a, b):
    return math.hypot((a[0] - b[0]) * 111195, (a[1] - b[1]) * 111195 * math.cos(math.radians(a[0])))


def leggi(s):
    punti, i, dove = [], 0, [0, 0]
    while i < len(s):
        for k in (0, 1):
            v = giro = 0
            while True:
                c = ord(s[i]) - 63
                i += 1
                v |= (c & 31) << giro
                giro += 5
                if c < 32:
                    break
            dove[k] += ~(v >> 1) if v & 1 else v >> 1
        punti.append((dove[0] / 1e6, dove[1] / 1e6))
    return punti


def scrivi(punti):
    """Come le scrive Google: a cinque cifre, il motore a sei."""
    s, prima = "", (0, 0)
    for p in punti:
        ora = (round(p[0] * 1e5), round(p[1] * 1e5))
        for v in (ora[0] - prima[0], ora[1] - prima[1]):
            v = ~(v << 1) if v < 0 else v << 1
            while v >= 32:
                s += chr((v & 31 | 32) + 63)
                v >>= 5
            s += chr(v + 63)
        prima = ora
    return s


class Strada:
    def __init__(self, risposta, coda):
        r = risposta["routes"][0]
        self.punti = leggi(r["geometry"])
        self.a = [0.0]
        for p, q in zip(self.punti, self.punti[1:]):
            self.a.append(self.a[-1] + metri(p, q))
        self.lunga = self.a[-1]
        self.veloce = self.lunga / r["duration"]
        # La coda sta a metà strada, lontano dal bivio.
        self.coda = (self.lunga * 0.45, self.lunga * 0.55) if coda else None

    def trova(self, p, da):
        """Il punto della linea più vicino a [p], da [da] metri in poi: (scarto, metri dall'inizio)."""
        meglio = (1e9, da)
        for i in range(len(self.punti) - 1):
            if self.a[i + 1] < da:
                continue
            q, r = self.punti[i], self.punti[i + 1]
            c = math.cos(math.radians(q[0]))
            dx, dy = (r[1] - q[1]) * c, r[0] - q[0]
            t = ((p[1] - q[1]) * c * dx + (p[0] - q[0]) * dy) / (dx * dx + dy * dy) if dx or dy else 0
            t = max(0.0, min(1.0, t))
            scarto = metri(p, (q[0] + dy * t, q[1] + (r[1] - q[1]) * t))
            m = self.a[i] + (self.a[i + 1] - self.a[i]) * t
            if scarto < meglio[0] - 0.5 and m >= da - 1:
                meglio = (scarto, max(m, da))
        return meglio

    def punto(self, m):
        i = next((k for k in range(1, len(self.a)) if self.a[k] >= m), len(self.a) - 1)
        lungo = self.a[i] - self.a[i - 1]
        t = (m - self.a[i - 1]) / lungo if lungo else 0
        p, q = self.punti[i - 1], self.punti[i]
        return (p[0] + (q[0] - p[0]) * t, p[1] + (q[1] - p[1]) * t)

    def pezzo(self, da, a):
        libera = (a - da) / self.veloce
        ferma = 0.0
        if self.coda:
            ferma = CODA_S * max(0.0, min(a, self.coda[1]) - max(da, self.coda[0])) / (self.coda[1] - self.coda[0])
        linea = [self.punto(da)] + [p for p, m in zip(self.punti, self.a) if da < m < a] + [self.punto(a)]
        return {"duration": f"{round(libera + ferma)}s", "staticDuration": f"{round(libera)}s", "polyline": {"encodedPolyline": scrivi(linea)}}


ADESSO, ALTRA = Strada(DATI["adesso"], True), Strada(DATI["altra"], False)


def google(corpo, testata):
    """La risposta, o None se la richiesta è fatta male."""
    r = json.loads(corpo)
    if testata["X-Goog-Api-Key"] != "PROVA" or testata["X-Android-Package"] != "it.minimapnav" or set(testata["X-Goog-FieldMask"].split(",")) != CAMPI:
        return None
    tappe = [r["origin"], *r["intermediates"], r["destination"]]
    if len(tappe) > 27 or r["routingPreference"] != "TRAFFIC_AWARE_OPTIMAL":
        return None
    punti = [(t["location"]["latLng"]["latitude"], t["location"]["latLng"]["longitude"]) for t in tappe]

    def lungo(s):
        dove, peggio, m = [], 0.0, 0.0
        for p in punti:
            scarto, m = s.trova(p, m)
            dove.append(m)
            peggio = max(peggio, scarto)
        return peggio, dove
    # Con due punti soli la strada la sceglie Google: quella libera. Se no è quella che passa da tutti i punti.
    (peggio, dove), s = min(((lungo(s), s) for s in (ALTRA, ADESSO)), key=lambda x: round(x[0][0]))
    if len(punti) == 2 and dove[0] < 3000:
        dove, s = lungo(ALTRA)[1], ALTRA
    # Quelli in mezzo segnati "via" non chiudono un pezzo.
    fermate = [m for m, t in zip(dove, tappe) if not t.get("via")]
    return {"routes": [{"legs": [s.pezzo(a, b) for a, b in zip(fermate, fermate[1:])]}]}


class Server(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def manda(self, dati, codice=200):
        b = json.dumps(dati).encode()
        self.send_response(codice)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        try:
            self.wfile.write(b)
        except BrokenPipeError:
            pass

    def do_POST(self):
        porta = self.server.server_address[1]
        viste[porta] += 1
        corpo = self.rfile.read(int(self.headers["Content-Length"]))
        if porta == GOOGLE:
            time.sleep(0.3)
            r = google(corpo, self.headers)
            if r is None:
                rifiutate.append(corpo[:300])
                return self.manda({"error": {"code": 403}}, 403)
            return self.manda(r)
        # Il viaggio chiede senza niente da evitare; chi cerca un'altra strada chiede sempre di evitare un pezzo di questa.
        self.manda(DATI["altra" if "linear_cost_factors" in json.loads(corpo) else "adesso"])

    def do_GET(self):
        viste[self.server.server_address[1]] += 1
        self.manda(DATI["ricerca"])


def accendi():
    for porta in viste:
        threading.Thread(target=http.server.ThreadingHTTPServer(("127.0.0.1", porta), Server).serve_forever, daemon=True).start()


if __name__ == "__main__":
    accendi()
    while True:
        time.sleep(60)
        print(viste, rifiutate, flush=True)
