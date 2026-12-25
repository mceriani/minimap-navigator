#!/usr/bin/env python3
"""Prova di pacchi.py con una mappa finta e piccola: la base più le differenze di ogni giorno devono ridare la mappa giusta.

  prova_pacchi.py            solo la prova
  prova_pacchi.py CARTELLA   salva anche i file, che sono quelli delle prove dell'app (app/src/test/resources/mappa-prova)

Nella mappa finta ci sono i casi difficili: un pezzo che nasce, uno che sparisce, uno che cambia ogni giorno, uno che torna com'era.
"""
import hashlib
import os
import random
import shutil
import subprocess
import sys
import tempfile

import pacchi

# Una zona a Genova e una a Bari, con un riquadro sul confine finto.
GENOVA, BARI = (44.41, 8.93), (41.12, 16.87)
DAYS = ["20260101", "20260102", "20260103", "20260105"]


def road(level, lat, lon):
    size = (4, 1, 0.25)[level]
    return int((lat + 90) / size) * round(360 / size) + int((lon + 180) / size) << 3 | level


def tile(p, z):
    x, y = pacchi.tile_xy(p[1], p[0], z)
    return pacchi.tile_key(z, x, y)


def edit(data, rng):
    """Come cambia un pezzo vero: qualche byte in mezzo, un tratto nuovo, uno in meno."""
    out = bytearray(data)
    for _ in range(20):
        out[rng.randrange(300, len(out))] = rng.randrange(256)
    at = rng.randrange(300, len(out))
    out[at:at] = rng.randbytes(rng.randrange(1, 90))
    at = rng.randrange(300, len(out) - 200)
    del out[at:at + rng.randrange(1, 90)]
    return bytes(out)


def folders(top):
    """Le cartelle con la mappa di ogni giorno."""
    rng = random.Random(7)
    words = [rng.randbytes(12) for _ in range(40)]
    text = lambda n: b"".join(rng.choice(words) for _ in range(n))
    R, T = pacchi.ROADS, pacchi.TILE
    now = {(R, road(0, *GENOVA)): text(900), (R, road(1, *GENOVA)): text(700), (R, road(2, *GENOVA)): text(16_000),
           (R, road(2, *BARI)): text(500), (T, tile(GENOVA, 8)): text(60), (T, tile(BARI, 8)): text(60),
           (T, tile(GENOVA, 14)): text(80), (T, tile(BARI, 14)): text(80), (pacchi.LIGHTS, 0): b"SEM1" + bytes(4) + b"uno"}
    first = dict(now)
    for i, d in enumerate(DAYS):
        if i:
            now[R, road(2, *GENOVA)] = edit(now[R, road(2, *GENOVA)], rng)
            now[T, tile(GENOVA, 14)] = edit(now[T, tile(GENOVA, 14)], rng)
        if i == 1:
            now[R, road(2, 45.1, 8.93)] = text(400)
            now[T, tile((44.5, 8.93), 14)] = text(50)
            now[R, road(1, *GENOVA)] = edit(now[R, road(1, *GENOVA)], rng)
            now[pacchi.LIGHTS, 0] = b"SEM1" + bytes(4) + b"due"
        if i == 2:
            del now[R, road(2, *BARI)], now[T, tile(BARI, 14)]
            now[R, road(1, *GENOVA)] = first[R, road(1, *GENOVA)]
        if i == 3:
            now[T, tile(BARI, 14)] = text(70)
            now[R, road(2, *BARI)] = text(450)
        folder = os.path.join(top, d)
        pacchi.empty(folder)
        ready = pacchi.Ready(folder)
        for k, data in now.items():
            # Numero e data della costruzione cambiano sempre, e pacchi.py li deve ignorare.
            if k[0] == R:
                data = bytearray(data)
                data[32:40], data[94:96], data[112:116] = rng.randbytes(8), rng.randbytes(2), rng.randbytes(4)
            ready.put(*k, bytes(data))
        ready.db.commit()


def main(save=None):
    # Qui le zone sono tutte piccole, e devono restare divise.
    pacchi.SMALL_ZONE = 0
    top = tempfile.mkdtemp()
    folders(top)
    border = os.path.join(top, "confine.poly")
    with open(border, "w") as f:
        # Il confine passa sul riquadro di Bari.
        f.write("finto\n1\n 16.87 41.12\n 16.88 41.12\n 16.88 41.121\nEND\nEND\n")
    out = os.path.join(top, "pubblicata")
    index = "-"
    for i, d in enumerate(DAYS):
        new = os.path.join(top, "uscita")
        shutil.rmtree(new, ignore_errors=True)
        if i:
            pacchi.day(os.path.join(top, DAYS[i - 1]), os.path.join(top, d), new, DAYS[i - 1], d, border)
        if i in (0, 2):
            pacchi.base(os.path.join(top, d), new, d, border)
        pacchi.index(new, index, d, f"{d[:4]}-{d[4:6]}-{d[6:]}T20:00:00Z")
        os.makedirs(out, exist_ok=True)
        os.remove(os.path.join(new, "da-togliere.txt"))
        shutil.copy(os.path.join(new, "indice-1.json"), os.path.join(out, f"indice-{d}.json"))
        for n in os.listdir(new):
            shutil.move(os.path.join(new, n), os.path.join(out, n))
        index = os.path.join(out, f"indice-{d}.json")
    # Dalla prima base con tutte le differenze, e come fa ogni notte lo script: dall'ultima base.
    base = lambda d: [os.path.join(out, n) for n in sorted(os.listdir(out)) if n.startswith(f"base-{d}-")]
    days = [os.path.join(out, n) for n in sorted(os.listdir(out)) if n.startswith("giorno-")]
    last = os.path.join(top, DAYS[-1])
    for name, files in ("tutte", base(DAYS[0]) + days), ("ultima", base(DAYS[2]) + days[2:]):
        pacchi.apply(os.path.join(top, name), files)
        pacchi.same(os.path.join(top, name), last)
    chain = subprocess.run([sys.executable, pacchi.__file__, "catena", index], capture_output=True, text=True, check=True).stdout.split("\n")
    assert chain[0] == DAYS[-1] and [c.split()[0] for c in chain[1:-1]] == [os.path.basename(f) for f in base(DAYS[2]) + days[2:]], chain
    if save:
        shutil.rmtree(save, ignore_errors=True)
        shutil.copytree(out, save)
        # Le impronte di ogni giorno: quello che l'app deve avere alla fine.
        with open(os.path.join(save, "impronte.txt"), "w") as f:
            for d in DAYS:
                r = pacchi.Ready(os.path.join(top, d))
                for kind, key in sorted(r.keys()):
                    f.write(f"{d} {kind} {key} {hashlib.sha256(r.get(kind, key)).hexdigest()[:16]}\n")
    shutil.rmtree(top)
    print("pacchi.py: tutto torna")


if __name__ == "__main__":
    main(*sys.argv[1:])
