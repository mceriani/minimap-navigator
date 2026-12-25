#!/usr/bin/env python3
"""Prima di pubblicare una mappa nuova: qualche percorso lungo deve esistere e avere una lunghezza sensata.

Uso: percorsi.py valhalla.json

Con dati scaricati a metà o una costruzione andata male mancano regioni intere, e il telefono lo scoprirebbe in viaggio.
"""
import json
import sys

import valhalla

# Partenza, arrivo, chilometri minimi e massimi. Piazze e stazioni, una coppia per ogni parte d'Italia.
TRIPS = [
    ("Milano - Genova", (45.4846, 9.2040), (44.4070, 8.9340), 130, 170),
    ("Torino - Trieste", (45.0620, 7.6785), (45.6495, 13.7680), 500, 580),
    ("Roma - Napoli", (41.9010, 12.5020), (40.8530, 14.2720), 205, 250),
    ("Firenze - Bari", (43.7765, 11.2480), (41.1180, 16.8700), 620, 760),
    ("Palermo - Catania", (38.1100, 13.3670), (37.5070, 15.0990), 190, 230),
    ("Cagliari - Sassari", (39.2155, 9.1090), (40.7270, 8.5600), 195, 235),
]


def main(config, only=None):
    with open(config) as f:
        settings = json.load(f)
    settings["loki"]["use_connectivity"] = False
    settings["mjolnir"]["logging"] = settings["logging"] = {"type": ""}
    actor = valhalla.Actor(settings)
    bad = 0
    for name, a, b, low, high in TRIPS:
        if only and only not in name:
            continue
        ask = {"locations": [{"lat": p[0], "lon": p[1]} for p in (a, b)], "costing": "auto", "units": "kilometers", "directions_type": "none"}
        try:
            summary = json.loads(actor.route(json.dumps(ask)))["trip"]["summary"]
            km, minutes = summary["length"], summary["time"] / 60
            ok = low <= km <= high
            print(f"{name}: {km:.1f} km, {minutes:.0f} min{'' if ok else f'  FUORI MISURA, attesi {low}-{high} km'}")
        except RuntimeError as e:
            ok = False
            print(f"{name}: NESSUN PERCORSO, {e}")
        bad += not ok
    if bad:
        sys.exit(f"{bad} percorsi sbagliati: la mappa non va pubblicata")


if __name__ == "__main__":
    main(*sys.argv[1:])
