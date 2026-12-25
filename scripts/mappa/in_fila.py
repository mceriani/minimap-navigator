#!/usr/bin/env python3
"""in_fila.py INDIRIZZO: scarica un file enorme a pezzi, più pezzi insieme, e lo scrive in ordine sull'uscita senza tenerlo sul disco."""
import concurrent.futures
import sys
import time
import urllib.request

PIECE = 32 << 20
TOGETHER = 12


def piece(url, at, end):
    for wait in 1, 5, 20, 60, None:
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"Range": f"bytes={at}-{end}"}), timeout=60) as r:
                data = r.read()
            if len(data) == end - at + 1:
                return data
            raise OSError("pezzo corto")
        except OSError as e:
            if wait is None:
                raise
            print(f"{at}: {e}, riprovo", file=sys.stderr)
            time.sleep(wait)


def main(url):
    with urllib.request.urlopen(urllib.request.Request(url, method="HEAD"), timeout=60) as r:
        size = int(r.headers["Content-Length"])
    start = told = time.time()
    with concurrent.futures.ThreadPoolExecutor(TOGETHER) as pool:
        waiting = []
        at = done = 0
        while at < size or waiting:
            while at < size and len(waiting) < TOGETHER + 4:
                waiting.append(pool.submit(piece, url, at, min(at + PIECE, size) - 1))
                at += PIECE
            data = waiting.pop(0).result()
            sys.stdout.buffer.write(data)
            done += len(data)
            if time.time() - told > 60:
                told = time.time()
                print(f"{done / 1e9:.1f} GB su {size / 1e9:.1f}, {done / 1e6 / (told - start):.0f} MB al secondo", file=sys.stderr)


main(sys.argv[1])
