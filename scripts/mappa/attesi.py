#!/usr/bin/env python3
"""attesi.py MAPPA IMPOSTAZIONI USCITA VERSIONE: per la prova su Android, i percorsi calcolati qui e le impronte dei pezzi della mappa.

IMPOSTAZIONI è app/src/main/assets/valhalla.json: lo stesso file che usa il telefono."""
import hashlib
import json
import os
import sys

import valhalla

import pacchi

# Posti della Liguria: piazze, stazioni, porti.
GENOVA, SAVONA, SPEZIA, SANREMO = (44.4075, 8.9340), (44.3080, 8.4800), (44.1110, 9.8130), (43.8160, 7.7760)
CHIAVARI, SAVIGNONE, NERVI, SESTRI = (44.3170, 9.3220), (44.5640, 8.9870), (44.3830, 9.0390), (44.4230, 8.8480)


def ask(a, b, tolls=True, avoid=None, heading=None):
    """La stessa richiesta di RouteRequest.json()."""
    start = {"lat": a[0], "lon": a[1]}
    if heading is not None:
        start.update(heading=heading, heading_tolerance=60)
    r = {"locations": [start, {"lat": b[0], "lon": b[1]}], "costing": "auto",
         "costing_options": {"auto": {} if tolls else {"use_tolls": 0, "exclude_tolls": True}},
         "format": "osrm", "language": "it-IT", "units": "kilometers"}
    if avoid:
        r["linear_cost_factors"] = [{"shape": avoid, "factor": 1000.0}]
    return json.dumps(r)


def decode(s):
    out, i, at = [], 0, [0, 0]
    while i < len(s):
        for k in 0, 1:
            r = shift = 0
            while True:
                b = ord(s[i]) - 63
                i += 1
                r |= (b & 31) << shift
                shift += 5
                if b < 32:
                    break
            at[k] += ~(r >> 1) if r & 1 else r >> 1
        out.append(tuple(at))
    return out


def encode(points):
    out, last = "", (0, 0)
    for p in points:
        for v, w in zip(p, last):
            d = v - w
            d = ~(d << 1) if d < 0 else d << 1
            while d >= 32:
                out += chr((d & 31 | 32) + 63)
                d >>= 5
            out += chr(d + 63)
        last = p
    return out


def main(tiles, settings, out, version):
    with open(settings) as f:
        config = json.load(f)
    config["mjolnir"]["tile_dir"] = os.path.join(tiles, "strade")
    actor = valhalla.Actor(config)
    done = []

    def go(name, request):
        r = json.loads(actor.route(request))["routes"][0]
        done.append({"nome": name, "richiesta": request, "metri": r["distance"], "secondi": r["duration"], "linea": r["geometry"]})
        print(f"{name}: {r['distance'] / 1000:.1f} km, {r['duration'] / 60:.0f} min")
        return r["geometry"]

    long = go("Genova-Sanremo", ask(GENOVA, SANREMO))
    go("Genova-La Spezia", ask(GENOVA, SPEZIA))
    go("La Spezia-Sanremo", ask(SPEZIA, SANREMO))
    go("Genova-Savona senza pedaggi", ask(GENOVA, SAVONA, tolls=False))
    go("Genova-Chiavari senza pedaggi", ask(GENOVA, CHIAVARI, tolls=False))
    go("Savignone-Nervi", ask(SAVIGNONE, NERVI))
    go("Nervi-Sestri con direzione", ask(NERVI, SESTRI, heading=90))
    # Strada chiusa: un pezzo in mezzo al percorso, dove le alternative ci sono.
    for name, a, b, tolls in ("Nervi-Sestri", NERVI, SESTRI, True), ("Genova-Savona", GENOVA, SAVONA, False):
        line = decode(go(name, ask(a, b, tolls)))
        middle = len(line) // 2
        closed = line[middle:middle + 25]
        other = decode(go(name + ", strada chiusa", ask(a, b, tolls, encode(closed))))
        again = len(set(closed) & set(other))
        print(f"  punti della strada chiusa ancora usati: {again} su {len(closed)}")
        assert again < len(closed) / 3, "la strada chiusa non viene evitata"
    assert long
    with open(os.path.join(out, f"attesi-{version}.json"), "w") as f:
        json.dump(done, f)
    ready = pacchi.Ready(tiles)
    with open(os.path.join(out, f"impronte-{version}.txt"), "w") as f:
        for kind, key in sorted(ready.keys()):
            f.write(f"{kind} {key} {hashlib.sha256(ready.get(kind, key)).hexdigest()[:16]}\n")


main(*sys.argv[1:])
