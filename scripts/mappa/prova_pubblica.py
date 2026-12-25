#!/usr/bin/env python3
"""Prova pubblica.sh con un GitHub finto: spento, che singhiozza, interrotto in ogni punto, e poi per quattro mesi di notti di fila.

prova_pubblica.py [NOTTI] [SEME]

Il GitHub finto è questo stesso file, chiamato al posto di "gh": la release è una cartella. Ha i limiti di quello vero: 1.000 file in una release,
1.000 richieste in un'ora (qui: a ogni lancio). Un file caricato a metà resta lì, contato ma non scaricabile.
"""
import json
import os
import pathlib
import shutil
import signal
import sys

QUI = pathlib.Path(__file__).resolve()
FILES, REQUESTS = 1000, 1000
LIST, COPY = "indice-1.json", "indice-copia.json"


def named(path):
    o = json.loads(path.read_text())
    return {f["nome"] for f in o["giorni"] + [z for b in o["basi"] for z in b["zone"]]}


def gh(args):
    home = pathlib.Path(os.environ["FINTO"])
    release, halves, count = home / "release", home / "a-meta", home / "richieste"
    status, stop = os.environ.get("STATO", ""), int(os.environ.get("FERMA", "-1"))

    def request():
        """Una richiesta. A quella numero FERMA la macchina si spegne: muore tutto, anche lo script."""
        n = len(count.read_text()) if count.exists() else 0
        with open(count, "a") as f:
            f.write("x")
        if status == "spento" or status == "singhiozza" and n % 45 == 7:
            print('{"message":"Server Error"}')
            sys.exit("gh: Server Error (HTTP 502)")
        if n >= REQUESTS:
            sys.exit("gh: API rate limit exceeded (HTTP 403)")
        return n == stop

    def die():
        os.killpg(os.getpgid(0), signal.SIGKILL)

    def remove(name):
        if (release / LIST).exists() and name in named(release / LIST):
            (home / "violazioni").write_text(f"tolto {name}, che l'elenco nomina")
        (release / name).unlink(missing_ok=True)
        (halves / name).unlink(missing_ok=True)

    if args[0] == "api":
        if request():
            die()
        if "DELETE" in args:
            # Un GitHub che lascia togliere pochi file per volta.
            if status == "avaro" and len(count.read_text()) > 60:
                sys.exit("gh: Forbidden (HTTP 403)")
            return remove(args[3].rsplit("/", 1)[1])
        if not release.exists():
            print('{"message":"Not Found"}')
            sys.exit("gh: Not Found (HTTP 404)")
        if "tags" in args[-3]:
            return print("7")
        for name in sorted(os.listdir(release)):
            print(name, "uploaded", name)
        for name in sorted(os.listdir(halves)):
            print(name, "starter", name)
        return
    command, files = args[1], [a for a in args[3:] if not a.startswith("--")]
    if request():
        die()
    if command == "create":
        release.mkdir()
        halves.mkdir(exist_ok=True)
    elif command == "upload":
        for f in files:
            name = pathlib.Path(f).name
            for there in (release / name, halves / name):
                if there.exists():
                    if request():
                        die()
                    there.unlink()
            if len(os.listdir(release)) + len(os.listdir(halves)) >= FILES:
                sys.exit("gh: file_count limited to 1000 assets per release (HTTP 422)")
            if request():
                (halves / name).write_text("")
                die()
            shutil.copy(f, release)
            if name == LIST and not (missing := named(release / LIST) - set(os.listdir(release))) == set():
                (home / "violazioni").write_text(f"l'elenco nomina file che non ci sono: {sorted(missing)[:3]}")
    elif command == "download":
        shutil.copy(release / args[4], args[6])
    else:
        sys.exit(f"comando mai visto: {args}")


# Togliere un file succede migliaia di volte: qui senza aprire Python, se non c'è niente di speciale da provare.
FAST = """#!/bin/sh
if [ "$1 $3" = "api DELETE" ] && [ -z "$FERMA$STATO" ] && [ "$(wc -c < "$FINTO/richieste")" -lt %d ]; then
  n=${4##*/}; printf x >> "$FINTO/richieste"
  grep -qF "\\"$n\\"" "$FINTO/release/indice-1.json" 2> /dev/null && echo "tolto $n, che l'elenco nomina" > "$FINTO/violazioni"
  exec rm -f "$FINTO/release/$n" "$FINTO/a-meta/$n"
fi
exec %s -S -E %s gh "$@"
"""


def main(nights="125", seed="1"):
    import datetime
    import random
    import re
    import subprocess
    import tempfile

    import pacchi

    base_days = int(re.search(r"^BASE_DAYS=(\d+)", (QUI.parent / "prepara.sh").read_text(), re.M)[1])
    empty = pacchi.MAGIC + pacchi.END
    here = "https://github.com/io/mappa/releases/download/mappa"
    with tempfile.TemporaryDirectory() as t:
        t = pathlib.Path(t)
        (t / "bin").mkdir()
        (t / "bin/gh").write_text(FAST % (REQUESTS, sys.executable, QUI))
        (t / "bin/gh").chmod(0o755)
        release, halves, out = t / "release", t / "a-meta", t / "uscita"

        def run(*args, **more):
            (t / "richieste").write_text("")
            env = {**os.environ, "PATH": f"{t}/bin:{os.environ['PATH']}", "GH_REPO": "io/mappa", "GH_TOKEN": "x", "FINTO": str(t), "ASPETTA": "0", **{k: str(v) for k, v in more.items()}}
            r = subprocess.run([QUI.parent / "pubblica.sh", *map(str, args)], env=env, capture_output=True, text=True, start_new_session=True)
            assert not (t / "violazioni").exists(), (t / "violazioni").read_text()
            return r.returncode, r.stdout.strip(), r.stderr.strip()

        def first(*args, **more):
            return run("prima", *args, **more)[:2]

        def date(n):
            return (datetime.date(2026, 1, 1) + datetime.timedelta(n)).strftime("%Y%m%d")

        def prepare(n, zones, again=False):
            """Quello che lascia prepara.sh: le differenze dall'ultima versione pubblicata, e quando è ora la mappa intera. L'elenco è quello vero."""
            shutil.rmtree(out, ignore_errors=True)
            out.mkdir()
            old = None if again or not (release / LIST).exists() else json.loads((release / LIST).read_text())
            v = date(n)
            if old:
                (out / f"giorno-{old['versione']}-{v}.bin").write_bytes(empty)
            if not old or (datetime.date.fromisoformat(v) - datetime.date.fromisoformat(old["basi"][-1]["versione"])).days >= base_days:
                for z in range(zones - 1):
                    (out / f"base-{v}-{z}_0.bin").write_bytes(empty)
                (out / f"base-{v}-comune.bin").write_bytes(empty)
            if old:
                shutil.copy(release / LIST, t / "indice-prima.json")
            with open(os.devnull, "w") as quiet:
                sys.stdout, real = quiet, sys.stdout
                try:
                    pacchi.index(str(out), str(t / "indice-prima.json") if old else "-", v, "2026-01-01T00:00:00Z")
                finally:
                    sys.stdout = real
            return out

        def published():
            """L'elenco pubblicato, o la copia se ci si è fermati mentre lo si cambiava. Tutti i file che l'elenco nomina ci sono, e da ogni giorno degli ultimi 90 si arriva in fondo."""
            path = release / LIST if (release / LIST).exists() else release / COPY
            o = json.loads(path.read_text())
            assert named(path) <= set(os.listdir(release))
            for a, b in zip(o["giorni"], o["giorni"][1:]):
                assert a["a"] == b["da"], (a, b)
            assert not o["giorni"] or o["giorni"][-1]["a"] == o["versione"]
            starts = {d["da"] for d in o["giorni"]} | {o["versione"]}
            assert all(b["versione"] in starts for b in o["basi"]), "da una mappa intera non si arriva all'ultima versione"
            return o

        def tidy():
            assert set(os.listdir(release)) == named(release / LIST) | {LIST, COPY} and not os.listdir(halves), "restano solo i file che servono"

        assert first() == (0, ""), "senza release è la prima volta"
        assert first(STATO="spento") == (1, ""), "GitHub spento: ci si ferma"
        assert run("pubblica", prepare(0, 8))[0] == 0
        assert first() == (0, here)
        assert first(STATO="spento") == (1, "")
        assert first("da-capo") == (0, "")
        for n in range(1, 14):
            assert run("pubblica", prepare(n, 8), STATO="singhiozza" if n % 2 else "")[0] == 0, "un errore ogni tanto si supera"
        published()
        tidy()

        # Fermato a ogni richiesta, la notte in cui esce una mappa intera: la notte dopo si riparte sempre da una pubblicata, mai da zero.
        good, stops = t / "buona", 0
        shutil.copytree(release, good)
        while True:
            shutil.rmtree(release)
            shutil.copytree(good, release)
            shutil.rmtree(halves)
            halves.mkdir()
            code = run("pubblica", prepare(14, 8), FERMA=stops)[0]
            done = len((t / "richieste").read_text()) <= stops
            assert first() == (0, here), f"dopo la fermata {stops}"
            assert published()["versione"] in (date(13), date(14))
            assert run("pubblica", prepare(15, 8))[0] == 0
            assert published()["versione"] == date(15)
            tidy()
            if done:
                assert code == 0
                break
            stops += 1

        # Troppe zone: lo dice e non tocca niente.
        before = sorted(os.listdir(release))
        code, _, said = run("pubblica", prepare(30, 960))
        assert code == 1 and "troppi file" in said and sorted(os.listdir(release)) == before
        # Avanzi che GitHub non lascia togliere tutti insieme: finché non c'è posto non si carica, e intanto calano. Poi si riparte da soli.
        for z in range(900):
            (release / f"base-20250101-{z}_0.bin").write_bytes(empty)
        was, waits = published()["versione"], 0
        while run("pubblica", prepare(30, 337), STATO="avaro" if waits < 3 else "")[0]:
            assert published()["versione"] == was and len(os.listdir(release)) < 960 - 40 * min(waits, 3)
            waits += 1
        # Alla quarta li toglie, ma finisce le richieste di quell'ora: ce la fa quella dopo.
        assert waits in (3, 4) and published()["versione"] == date(30)
        tidy()
        # Un elenco sparito senza copia lo guarda una persona.
        for f in LIST, COPY:
            (release / f).unlink()
        assert first() == (1, "")
        assert first("da-capo") == (0, "")
        assert run("pubblica", prepare(31, 8, True))[0] == 0
        tidy()
        print(f"pubblica.sh: giusto, fermato in {stops} punti")

        # Tante notti di fila, con le zone che ha davvero l'Italia: ogni tanto si spegne la macchina, GitHub singhiozza, o qualcuno ricomincia da capo.
        shutil.rmtree(release)
        shutil.rmtree(halves)
        dice, most, busiest, failed, longest, gaps = random.Random(int(seed)), 0, 0, 0, 0, 0
        again_at = {int(nights) * 4 // 5, int(nights) * 4 // 5 + 1}
        for n in range(int(nights)):
            again = n in again_at
            code, where = first("da-capo") if again else first()
            assert code == 0 and (where == here) == (n > 0 and not again), (n, code, where)
            was = published()["versione"] if n else None
            prepare(n, 337, again)
            # Quando esce la mappa intera ci si ferma una volta su due, in un punto qualunque delle sue 700 richieste: è il momento delicato.
            whole, trouble = len(os.listdir(out)) > 300, dice.random()
            more = {} if n == 0 or again else {"FERMA": dice.randrange(1, 750 if whole else 14)} if trouble < (0.5 if whole else 0.15) else {"STATO": "singhiozza"} if trouble < 0.7 else {}
            code, _, said = run("pubblica", out, **more)
            gaps += not (release / LIST).exists()
            o = published()
            busiest = max(busiest, len((t / "richieste").read_text()))
            longest = max(longest, len(o["giorni"]))
            most = max(most, len(os.listdir(release)) + len(os.listdir(halves)))
            if "FERMA" not in more:
                assert code == 0 and o["versione"] == date(n), (n, code, said[-300:])
            else:
                assert o["versione"] in (was, date(n))
                failed += code != 0
        print(f"pubblica.sh: {nights} notti, {failed} fermate a metà ({gaps} mentre si cambiava l'elenco), al massimo {most} file e {busiest} richieste, ultima versione {o['versione']}, al massimo {longest} differenze")


if __name__ == "__main__":
    gh(sys.argv[2:]) if sys.argv[1:2] == ["gh"] else main(*sys.argv[1:])
