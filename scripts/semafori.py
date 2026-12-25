#!/usr/bin/env python3
"""Scrive il file dei semafori d'Italia che sta dentro l'app (vedi TrafficLights.kt).

Uso: semafori.py punti.geojsonseq semafori.bin [quanti almeno]

La mappa di OpenFreeMap non ha i semafori. Qui si parte dai punti highway=traffic_signals di OpenStreetMap e si scrivono in un
formato piccolo: l'Italia divisa in quadretti di un decimo di grado, e in ogni quadretto i punti come differenze dal precedente.

  "SEM1"  numero dei quadretti (u32)
  per ogni quadretto, in ordine: riga i16 (latitudine per 10), colonna i16 (longitudine per 10), punti u32
  poi i punti di tutti i quadretti, di fila: differenze di longitudine e latitudine in centomillesimi di grado (circa un metro),
  dal punto prima o, per il primo, dall'angolo in basso a sinistra del quadretto. Zigzag, 7 bit per byte.
"""
import json
import math
import struct
import sys

SCALE = 100_000
CELL = 10_000


def varint(n):
    n = (n << 1) ^ (n >> 63)
    out = bytearray()
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)
    return out


def main(source, target, least=20_000):
    cells = {}
    with open(source, encoding="utf-8") as f:
        for line in f:
            line = line.strip("\x1e\n ")
            if not line:
                continue
            lon, lat = json.loads(line)["geometry"]["coordinates"][:2]
            x, y = round(lon * SCALE), round(lat * SCALE)
            cells.setdefault((y // CELL, x // CELL), set()).add((x, y))
    head, body = bytearray(b"SEM1" + struct.pack(">I", len(cells))), bytearray()
    for (row, col), points in sorted(cells.items()):
        head += struct.pack(">hhI", row, col, len(points))
        px, py = col * CELL, row * CELL
        for x, y in sorted(points):
            body += varint(x - px) + varint(y - py)
            px, py = x, y
    total = sum(map(len, cells.values()))
    if total < int(least):
        sys.exit(f"solo {total} semafori: i dati scaricati sono incompleti")
    with open(target, "wb") as f:
        f.write(head + body)
    print(f"{total} semafori, {len(cells)} quadretti, {math.ceil((len(head) + len(body)) / 1000)} KB")


if __name__ == "__main__":
    main(*sys.argv[1:])
