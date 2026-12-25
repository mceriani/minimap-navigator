#!/usr/bin/env python3
"""Prova pubblica.sh con un GitHub finto: spento, senza release, interrotto a ogni comando. Mai ricominciare da zero per sbaglio.

Il GitHub finto è questo stesso file, chiamato al posto di "gh": la release è una cartella.
"""
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

QUI = pathlib.Path(__file__).resolve()


def gh(args):
    casa = pathlib.Path(os.environ["FINTO"])
    release = casa / "release"
    conta = casa / "comandi"
    n = int(conta.read_text()) if conta.exists() else 0
    conta.write_text(str(n + 1))
    stato = os.environ.get("STATO", "")
    if stato == "spento":
        print('{"message":"Server Error"}')
        sys.exit("gh: Server Error (HTTP 502)")
    # A questo comando la macchina si ferma. "--clobber" toglie e poi rimette: lì ci si ferma in mezzo.
    ferma = n == int(os.environ.get("FERMA", "-1"))
    if args[0] == "api":
        if ferma:
            sys.exit("gh: fermato")
        if not release.exists():
            print('{"message":"Not Found"}')
            sys.exit("gh: Not Found (HTTP 404)")
        print("7" if "tags" in args[-3] else "\n".join(sorted(p.name for p in release.iterdir())))
        return
    comando, files = args[1], [a for a in args[3:] if not a.startswith("--")]
    if comando == "create":
        if ferma:
            sys.exit("fermato")
        release.mkdir()
    elif comando == "upload":
        for f in files:
            (release / pathlib.Path(f).name).unlink(missing_ok=True)
            if ferma:
                sys.exit("fermato")
            shutil.copy(f, release)
    elif comando == "delete-asset":
        if ferma:
            sys.exit("fermato")
        (release / args[3]).unlink()
    elif comando == "download":
        shutil.copy(release / args[4], args[6])


def main():
    with tempfile.TemporaryDirectory() as t:
        t = pathlib.Path(t)
        (t / "bin").mkdir()
        (t / "bin/gh").write_text(f'#!/bin/sh\nexec {sys.executable} {QUI} gh "$@"\n')
        (t / "bin/gh").chmod(0o755)
        release = t / "release"

        def lancia(*args, **altro):
            (t / "comandi").unlink(missing_ok=True)
            env = {**os.environ, "PATH": f"{t}/bin:{os.environ['PATH']}", "GH_REPO": "io/mappa", "GH_TOKEN": "x", "FINTO": str(t), "ASPETTA": "0", **{k: str(v) for k, v in altro.items()}}
            r = subprocess.run([QUI.parent / "pubblica.sh", *map(str, args)], env=env, capture_output=True, text=True)
            return r.returncode, r.stdout.strip()

        def prepara(giorno, primo=False):
            """Quello che lascia prepara.sh: la prima volta una mappa intera, poi le differenze, sopra l'elenco pubblicato."""
            u = t / "uscita"
            shutil.rmtree(u, ignore_errors=True)
            u.mkdir()
            vecchio = {"basi": [], "giorni": []} if primo else json.loads((release / "indice-1.json").read_text())
            if primo:
                vecchio["basi"] = [{"versione": giorno, "zone": [{"nome": f"base-{giorno}-{z}.bin"} for z in range(30)]}]
                for z in range(30):
                    (u / f"base-{giorno}-{z}.bin").write_text("x")
            else:
                vecchio["giorni"] = (vecchio["giorni"] + [{"nome": f"giorno-{giorno}.bin"}])[-2:]
                (u / f"giorno-{giorno}.bin").write_text("x")
            (u / "indice-1.json").write_text(json.dumps({**vecchio, "versione": giorno}))
            return u

        def intera():
            """L'elenco c'è, e tutti i file che nomina anche."""
            o = json.loads((release / "indice-1.json").read_text())
            nomi = {f["nome"] for f in o["giorni"] + [z for b in o["basi"] for z in b["zone"]]}
            assert nomi <= {p.name for p in release.iterdir()}, nomi
            return o["versione"], nomi

        dove = "https://github.com/io/mappa/releases/download/mappa"
        assert lancia("prima") == (0, ""), "senza release è la prima volta"
        assert lancia("prima", STATO="spento") == (1, ""), "GitHub spento: ci si ferma"
        assert lancia("pubblica", prepara("1", True))[0] == 0
        assert lancia("prima") == (0, dove)
        assert lancia("prima", STATO="spento") == (1, "")
        assert lancia("prima", "da-capo") == (0, "")
        for g in "234":
            assert lancia("pubblica", prepara(g))[0] == 0
        versione, nomi = intera()
        assert versione == "4" and {p.name for p in release.iterdir()} == nomi | {"indice-1.json", "indice-copia.json"}, "restano solo i file che servono"

        # Interrotto a ogni comando: la notte dopo si riparte sempre da una mappa pubblicata, mai da zero.
        buona = t / "buona"
        shutil.copytree(release, buona)
        fermate = 0
        while True:
            shutil.rmtree(release)
            shutil.copytree(buona, release)
            codice, _ = lancia("pubblica", prepara("5"), FERMA=fermate)
            finita = int((t / "comandi").read_text()) <= fermate
            assert lancia("prima") == (0, dove), f"dopo la fermata {fermate}"
            assert intera()[0] in "45"
            assert lancia("pubblica", prepara("6"))[0] == 0
            assert intera()[0] == "6"
            if finita:
                assert codice == 0
                break
            fermate += 1

        # Un elenco sparito senza copia lo guarda una persona.
        for f in "indice-1.json", "indice-copia.json":
            (release / f).unlink()
        assert lancia("prima") == (1, "")
        assert lancia("prima", "da-capo") == (0, "")
        assert lancia("pubblica", prepara("7", True))[0] == 0
        assert len(list(release.iterdir())) == 32, "i file di prima sono spariti"
        print(f"pubblica.sh: tutto giusto, fermato in {fermate} punti")


if __name__ == "__main__":
    gh(sys.argv[2:]) if sys.argv[1:2] == ["gh"] else main()
