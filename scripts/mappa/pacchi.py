#!/usr/bin/env python3
"""Prepara i file che il telefono scarica per avere mappa e percorsi senza rete (li legge MapPack.kt).

Una mappa pronta è una cartella con dentro:
  strade/       i pezzi di Valhalla, per calcolare i percorsi
  mappa.mbtiles i riquadri da disegnare
  semafori.bin  i semafori (scripts/semafori.py)

  pacchi.py base     CARTELLA USCITA VERSIONE CONFINE.poly   tutta la mappa, divisa in zone
  pacchi.py giorno   VECCHIA NUOVA USCITA DA A CONFINE.poly  solo le differenze tra due giorni
  pacchi.py applica  CARTELLA FILE...                        come fa il telefono; serve a rifare la mappa di ieri e a controllare
  pacchi.py uguali   CARTELLA CARTELLA                       si ferma se le due mappe non sono identiche
  pacchi.py indice   USCITA INDICE_VECCHIO VERSIONE DATI     l'elenco dei file, che il telefono legge per primo
  pacchi.py catena   INDICE                                  l'ultima versione, poi i file con cui rifarla, dalla base in avanti

Formato di un file, numeri little endian: "MMN1", poi un pezzo dopo l'altro.
  u8  cosa      1 strade, 2 riquadro, 3 semafori, 0 fine del file
  u8  come      0 intero, 1 differenza, 2 da togliere
  u8  confine   1 se il riquadro tocca il confine: di là è vuoto, e se c'è la rete è meglio quello di OpenFreeMap
  u8  sempre 0
  u64 quale     strade: livello + numero * 8; riquadro: zoom << 58 | x << 29 | y
  8 + 8 byte    inizio dello SHA-256 del contenuto prima e dopo (zero se non c'è)
  u32 lunghezza dopo, u32 lunghezza dei dati che seguono
Un pezzo intero è compresso con zlib. Una differenza è fatta come in bsdiff: tre parti, ognuna con la sua lunghezza (u32) e compressa
con zlib. La prima ha terne di i32: quanti byte sommare a quelli vecchi (seconda parte), quanti prenderne di nuovi (terza parte), di
quanto spostarsi poi nel vecchio.
"""
import glob
import gzip
import hashlib
import json
import math
import os
import sqlite3
import struct
import sys
import zlib
from collections import defaultdict
from concurrent.futures import ProcessPoolExecutor
from itertools import islice

MAGIC = b"MMN1"
ENTRY = struct.Struct("<BBBBQ8s8sII")
ROADS, TILE, LIGHTS = 1, 2, 3
WHOLE, PATCH, GONE = 0, 1, 2
NONE = bytes(8)
FORMAT = 1
# Le strade grandi, i riquadri fino a questo zoom e i semafori servono ovunque: stanno in una zona sola, da scaricare per prima.
COMMON_ZOOM = 10
ZONE = 0.5
# Sotto questo peso una zona non merita un file suo.
SMALL_ZONE = 100_000
KEEP_DAYS = 90
KEEP_BASES = 2


def mark(data):
    return hashlib.sha256(data).digest()[:8] if data is not None else NONE


# --- La cartella con una mappa pronta ---

def road_path(folder, key):
    level, number = key & 7, key >> 3
    n = f"{number:09d}" if level == 2 else f"{number:06d}"
    parts = [n[i:i + 3] for i in range(0, len(n), 3)]
    return os.path.join(folder, "strade", str(level), *parts) + ".gph"


def road_key(path):
    level, *rest = path.split("/strade/")[1].removesuffix(".gph").split("/")
    return int("".join(rest)) << 3 | int(level)


def plain_road(data):
    """Senza numero e data della costruzione: così un pezzo che non è cambiato resta identico, byte per byte."""
    out = bytearray(data)
    out[32:40] = bytes(8)    # dataset_id
    out[94:96] = bytes(2)    # build_id, i 16 bit alti di checksum
    out[112:116] = bytes(4)  # date_created
    return bytes(out)


def tile_key(z, x, y):
    return z << 58 | x << 29 | y


def tile_parts(key):
    return key >> 58, key >> 29 & (1 << 29) - 1, key & (1 << 29) - 1


class Ready:
    """Una mappa pronta. I riquadri si leggono e si danno sempre non compressi."""

    def __init__(self, folder):
        self.folder = folder
        self.lights = os.path.join(folder, "semafori.bin")
        self.db = sqlite3.connect(os.path.join(folder, "mappa.mbtiles"))

    def keys(self):
        for p in sorted(glob.glob(f"{self.folder}/strade/**/*.gph", recursive=True)):
            yield ROADS, road_key(p)
        for z, x, row in self.db.execute("select zoom_level, tile_column, tile_row from tiles order by 1, 2, 3"):
            yield TILE, tile_key(z, x, (1 << z) - 1 - row)
        if os.path.exists(self.lights):
            yield LIGHTS, 0

    def get(self, kind, key):
        if kind == TILE:
            z, x, y = tile_parts(key)
            row = self.db.execute("select tile_data from tiles where zoom_level=? and tile_column=? and tile_row=?", (z, x, (1 << z) - 1 - y)).fetchone()
            return gzip.decompress(row[0]) if row else None
        path = self.lights if kind == LIGHTS else road_path(self.folder, key)
        if not os.path.exists(path):
            return None
        with open(path, "rb") as f:
            data = f.read()
        return plain_road(data) if kind == ROADS else data

    def put(self, kind, key, data):
        if kind == TILE:
            z, x, y = tile_parts(key)
            at = (z, x, (1 << z) - 1 - y)
            if data is None:
                self.db.execute("delete from tiles where zoom_level=? and tile_column=? and tile_row=?", at)
            else:
                self.db.execute("insert or replace into tiles values (?, ?, ?, ?)", (*at, gzip.compress(data, 6, mtime=0)))
            return
        path = self.lights if kind == LIGHTS else road_path(self.folder, key)
        if data is None:
            os.remove(path)
            return
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(data)


def empty(folder):
    """Una mappa vuota, da riempire con [apply]: tabella semplice, senza le viste di Planetiler."""
    os.makedirs(folder, exist_ok=True)
    db = sqlite3.connect(os.path.join(folder, "mappa.mbtiles"))
    db.execute("create table if not exists tiles (zoom_level integer, tile_column integer, tile_row integer, tile_data blob, primary key (zoom_level, tile_column, tile_row))")
    db.commit()
    db.close()


# --- Il confine ---

def tile_xy(lon, lat, z):
    n = 1 << z
    s = math.sin(math.radians(lat))
    return int((lon + 180) / 360 * n), int((0.5 - math.log((1 + s) / (1 - s)) / (4 * math.pi)) * n)


class Border:
    """I riquadri toccati dal confine, a ogni zoom."""

    def __init__(self, poly, top=14):
        rings, ring = [], None
        with open(poly) as f:
            for line in f:
                p = line.split()
                if len(p) == 2:
                    ring.append((float(p[0]), float(p[1])))
                elif len(p) == 1 and p[0] != "END":
                    ring = []
                    rings.append(ring)
        self.touched = set()
        for r in rings:
            for (x1, y1), (x2, y2) in zip(r, r[1:] + r[:1]):
                # Un riquadro di zoom 14 è largo 0,022 gradi: a passi dieci volte più corti non se ne salta nessuno che conti.
                n = max(1, math.ceil(max(abs(x2 - x1), abs(y2 - y1)) / 0.002))
                for i in range(n + 1):
                    x, y = tile_xy(x1 + (x2 - x1) * i / n, y1 + (y2 - y1) * i / n, top)
                    for z in range(top, -1, -1):
                        self.touched.add((z, x >> top - z, y >> top - z))
        if not self.touched:
            sys.exit(f"{poly}: nessun confine")

    def __contains__(self, item):
        kind, key = item
        return kind == TILE and tile_parts(key) in self.touched


# --- Pezzi ---

def squeeze(data):
    # Sui pezzi grandi il 9 ci mette dieci volte tanto e non toglie niente.
    return zlib.compress(data, 9 if len(data) < 1_000_000 else 6)


def patch(old, new):
    import bsdiff4.core
    control, diff, extra = bsdiff4.core.diff(old, new)
    # I numeri di bsdiff sono di 8 byte con il segno a parte, nel bit più alto. Qui ne bastano 4.
    numbers = [-(v & (1 << 63) - 1) if v >> 63 else v for v, in struct.iter_unpack("<Q", control)]
    parts = [squeeze(x) for x in (struct.pack(f"<{len(numbers)}i", *numbers), diff, extra)]
    return b"".join(struct.pack("<I", len(p)) + p for p in parts)


def unpatch(old, data):
    parts, at = [], 0
    for _ in range(3):
        n, = struct.unpack_from("<I", data, at)
        parts.append(zlib.decompress(data[at + 4:at + 4 + n]))
        at += 4 + n
    control, diff, extra = parts
    out, o, d, e = bytearray(), 0, 0, 0
    for add, copy, seek in struct.iter_unpack("<3i", control):
        a, b = old[o:o + add], diff[d:d + add]
        if len(a) != add or len(b) != add:
            raise ValueError("differenza fuori dal vecchio pezzo")
        # Somma byte per byte, tutta insieme: sui pezzi grandi un ciclo in Python durerebbe minuti.
        out += add_bytes(a, b)
        out += extra[e:e + copy]
        o += add + seek
        d += add
        e += copy
    return bytes(out)


def add_bytes(a, b):
    if not a:
        return b""
    if not any(b):
        return a
    n = len(a)
    low = int.from_bytes(b"\x7f" * n, "little")
    x, y = int.from_bytes(a, "little"), int.from_bytes(b, "little")
    # Somma senza riporto da un byte all'altro.
    return (((x & low) + (y & low)) ^ ((x ^ y) & ~low & (1 << 8 * n) - 1)).to_bytes(n, "little")


def entry(kind, how, border, key, before, after, size, data=b""):
    return ENTRY.pack(kind, how, border, 0, key, before, after, size, len(data)) + data


END = entry(0, 0, 0, 0, NONE, NONE, 0)


def read(path):
    with open(path, "rb") as f:
        if f.read(4) != MAGIC:
            sys.exit(f"{path}: non è un file della mappa")
        while True:
            kind, how, _, _, key, before, after, size, n = ENTRY.unpack(f.read(ENTRY.size))
            if kind == 0:
                return
            yield kind, how, key, before, after, size, f.read(n)


# --- Comandi ---

_open = {}


def ready(folder):
    """Ogni processo apre la mappa una volta sola."""
    if folder not in _open:
        _open[folder] = Ready(folder)
    return _open[folder]


def whole_job(job):
    folder, border, kind, key = job
    data = ready(folder).get(kind, key)
    return entry(kind, WHOLE, border, key, NONE, mark(data), len(data), squeeze(data))


def change_job(job):
    old, new, border, kind, key = job
    a, b = ready(old).get(kind, key), ready(new).get(kind, key)
    if a == b:
        return b""
    if b is None:
        return entry(kind, GONE, border, key, mark(a), NONE, 0)
    full = squeeze(b) if a is None or len(b) < 100_000 else None
    small = patch(a, b) if a is not None else None
    if small is None or full is not None and len(full) <= len(small):
        return entry(kind, WHOLE, border, key, mark(a), mark(b), len(b), full)
    return entry(kind, PATCH, border, key, mark(a), mark(b), len(b), small)


def workers():
    return ProcessPoolExecutor(os.cpu_count())


def zone_of(kind, key):
    """La zona di un pezzo, come (riga, colonna) di mezzo grado, o None per quello che serve ovunque."""
    if kind == ROADS and key & 7 == 2:
        row, col = divmod(key >> 3, 1440)
        lat, lon = (row + 0.5) * 0.25 - 90, (col + 0.5) * 0.25 - 180
    elif kind == TILE and key >> 58 > COMMON_ZOOM:
        z, x, y = tile_parts(key)
        lon = (x + 0.5) / (1 << z) * 360 - 180
        lat = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + 0.5) / (1 << z)))))
    else:
        return None
    return math.floor(lat / ZONE), math.floor(lon / ZONE)


def write(path, entries):
    count = 0
    with open(path, "wb") as f:
        f.write(MAGIC)
        for e in entries:
            f.write(e)
            count += len(e) > 0
        f.write(END)
    return count


def base(folder, out, version, poly):
    border = Border(poly)
    zones = defaultdict(list)
    for kind, key in Ready(folder).keys():
        zones[zone_of(kind, key)].append((folder, int((kind, key) in border), kind, key))
    os.makedirs(out, exist_ok=True)
    total = 0
    with workers() as pool:
        common = zones.pop(None, [])
        count = 1
        for zone, jobs in sorted(zones.items()):
            path = os.path.join(out, f"base-{version}-{zone[0]}_{zone[1]}.bin")
            write(path, pool.map(whole_job, jobs, chunksize=4))
            # Le rotte dei traghetti lasciano tante zone di mare quasi vuote: vanno con la parte comune, un file solo invece di cento.
            if os.path.getsize(path) < SMALL_ZONE:
                os.remove(path)
                common += jobs
                continue
            count += 1
            total += os.path.getsize(path)
        path = os.path.join(out, f"base-{version}-comune.bin")
        write(path, pool.map(whole_job, common, chunksize=4))
        total += os.path.getsize(path)
    print(f"base {version}: {count} zone, {total / 1e6:.0f} MB")


def day(old, new, out, start, end, poly):
    border = Border(poly)
    keys = sorted(set(Ready(old).keys()) | set(Ready(new).keys()))
    # Prima i pezzi grandi: se restassero per ultimi, un processo lavorerebbe da solo mentre gli altri aspettano.
    big = [k for k in keys if k[0] == ROADS and os.path.exists(p := road_path(new, k[1])) and os.path.getsize(p) > 3_000_000]
    rest = sorted(set(keys) - set(big))
    jobs = [(old, new, int(k in border), *k) for k in big + rest]
    os.makedirs(out, exist_ok=True)
    path = os.path.join(out, f"giorno-{start}-{end}.bin")
    with workers() as pool:
        first, others = jobs[:len(big)], iter(jobs[len(big):])

        def results():
            yield from pool.map(change_job, first)
            while block := list(islice(others, 20_000)):
                yield from pool.map(change_job, block, chunksize=64)
        n = write(path, results())
    print(f"differenze {start} - {end}: {n} pezzi cambiati su {len(keys)}, {os.path.getsize(path) / 1e6:.1f} MB")


def apply(folder, files):
    empty(folder)
    r = Ready(folder)
    for path in files:
        for kind, how, key, before, after, size, data in read(path):
            old = r.get(kind, key)
            if mark(old) == after:
                continue
            if how == GONE:
                r.put(kind, key, None)
                continue
            if how == PATCH and mark(old) != before:
                sys.exit(f"{path}: il pezzo {kind}/{key} non è quello previsto")
            new = zlib.decompress(data) if how == WHOLE else unpatch(old, data)
            if len(new) != size or mark(new) != after:
                sys.exit(f"{path}: il pezzo {kind}/{key} è venuto diverso")
            r.put(kind, key, new)
        r.db.commit()


def same_job(job):
    a, b, kind, key = job
    return None if ready(a).get(kind, key) == ready(b).get(kind, key) else (kind, key)


def same(a, b):
    ka, kb = set(Ready(a).keys()), set(Ready(b).keys())
    with workers() as pool:
        wrong = [k for k in pool.map(same_job, [(a, b, *k) for k in sorted(ka | kb)], chunksize=32) if k]
    if wrong:
        sys.exit(f"mappe diverse: {len(wrong)} pezzi, per esempio {wrong[:5]}")
    print(f"mappe identiche: {len(ka)} pezzi")


def room(path):
    """Quanto occupa una zona sul telefono: strade aperte, riquadri ancora compressi."""
    total = 0
    with open(path, "rb") as f:
        f.seek(len(MAGIC))
        while (e := ENTRY.unpack(f.read(ENTRY.size)))[0]:
            total += e[8] if e[0] == TILE else e[7]
            f.seek(e[8], 1)
    return total


def chain(index_file):
    with open(index_file) as f:
        index = json.load(f)
    print(index["versione"])
    start = index["basi"][-1]
    files, at = list(start["zone"]), start["versione"]
    while at != index["versione"]:
        d = next((d for d in index["giorni"] if d["da"] == at), None)
        if d is None:
            sys.exit(f"nell'indice mancano le differenze dopo il {at}")
        files.append(d)
        at = d["a"]
    for f in files:
        print(f["nome"], f["sha256"])


def index(out, old_index, version, data_time):
    """[old_index] è l'elenco pubblicato prima, o "-" la prima volta."""
    old = {"basi": [], "giorni": []}
    if old_index != "-":
        with open(old_index) as f:
            old = json.load(f)

    def about(name):
        path = os.path.join(out, name)
        with open(path, "rb") as f:
            return {"nome": name, "peso": os.path.getsize(path), "sha256": hashlib.file_digest(f, "sha256").hexdigest()}
    bases, days = old["basi"], old["giorni"]
    zones = [about(n) for n in sorted(os.listdir(out)) if n.startswith(f"base-{version}-")]
    if zones:
        for z in zones:
            place = z["nome"].removesuffix(".bin").split("-", 2)[2]
            z["spazio"] = room(os.path.join(out, z["nome"]))
            if place != "comune":
                z["riga"], z["colonna"] = map(int, place.split("_"))
        bases = [b for b in bases if b["versione"] != version] + [{"versione": version, "zone": zones}]
    for n in sorted(os.listdir(out)):
        if n.startswith("giorno-"):
            start, end = n.removesuffix(".bin").split("-")[1:]
            days = [d for d in days if d["a"] != end] + [{"da": start, "a": end, **about(n)}]
    bases, days = bases[-KEEP_BASES:], days[-KEEP_DAYS:]
    result = {"formato": FORMAT, "versione": version, "dati": data_time, "basi": bases, "giorni": days}
    with open(os.path.join(out, f"indice-{FORMAT}.json"), "w") as f:
        json.dump(result, f, separators=(",", ":"))
    keep = {z["nome"] for b in bases for z in b["zone"]} | {d["nome"] for d in days}
    gone = {z["nome"] for b in old["basi"] for z in b["zone"]} | {d["nome"] for d in old["giorni"]}
    # I file che nessun telefono chiederà più.
    with open(os.path.join(out, "da-togliere.txt"), "w") as f:
        f.writelines(n + "\n" for n in sorted(gone - keep))
    print(f"indice {version}: {len(bases)} basi, {len(days)} giorni, {len(gone - keep)} file da togliere")


if __name__ == "__main__":
    command, *args = sys.argv[1:] or ["aiuto"]
    if command == "applica":
        apply(args[0], args[1:])
    else:
        todo = {"base": base, "giorno": day, "uguali": same, "indice": index, "catena": chain}.get(command)
        if todo is None:
            sys.exit(__doc__)
        todo(*args)
