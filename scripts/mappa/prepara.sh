#!/usr/bin/env bash
# Prepara la mappa d'Italia di oggi per il telefono: disegno, percorsi, semafori, e le differenze da quella pubblicata prima.
#
#   scripts/mappa/prepara.sh LAVORO USCITA [PRIMA]
#
# LAVORO  cartella per i file di passaggio (servono circa 25 GB liberi)
# USCITA  i file da pubblicare. Quelli che indice-1.json non nomina più si possono togliere. Se è vuota non c'è niente di nuovo.
# PRIMA   indirizzo o cartella dove sta la mappa pubblicata l'ultima volta. Senza, si prepara tutta la mappa da capo.
#
# Gira su qualunque Linux con Java 25, Python 3.11 o più recente, curl e osmium-tool: non dipende da dove viene pubblicata.
# Per provare con meno dati: OSM_PBF (un file già scaricato), VERSIONE, LIMITI (ovest,sud,est,nord), PERCORSI (quale provare),
# SEMAFORI_MINIMI, REGIONI (quante devono avere il confine, 0 per non controllare), MEMORIA (di Java).
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$1" "$2"
WORK=$(cd "$1" && pwd)
OUT=$(cd "$2" && pwd)
BEFORE=${3:-}
# Ogni quanti giorni rifare la mappa intera. In mezzo bastano le differenze, ma chi la scarica la prima volta deve poi metterci sopra tutte
# quelle uscite dopo.
BASE_DAYS=7
PLANETILER=0.11.2

step() { echo; echo "== $* ($(date -u +%H:%M:%S), liberi $(df -h --output=avail "$WORK" | tail -1 | tr -d ' '))"; }
get() { curl -sSfL --retry 5 --retry-delay 20 --retry-all-errors --connect-timeout 20 -o "$2.parte" "$1" && mv "$2.parte" "$2"; }

step "Strumenti"
cd "$WORK"
[ -d venv ] || { python3 -m venv venv; venv/bin/pip install -q --require-hashes -r "$HERE/requisiti.txt"; }
PY=$WORK/venv/bin/python
VALHALLA=$("$PY" -c "import valhalla; print(valhalla.PYVALHALLA_DIR)")/bin
[ -f planetiler.jar ] || get "https://github.com/onthegomap/planetiler/releases/download/v$PLANETILER/planetiler.jar" planetiler.jar
sha256sum -c "$HERE/planetiler.sha256"

step "Dati di OpenStreetMap"
PBF=${OSM_PBF:-}
if [ -z "$PBF" ]; then
  PBF=$WORK/italia.osm.pbf
  "$HERE/dati.sh" "$PBF"
fi
cp "$HERE/italia.poly" confine.poly
# Le velocità medie misurate: le stesse del server pubblico, così i minuti di viaggio tornano.
[ -f velocita.json ] || get https://raw.githubusercontent.com/OpenStreetMapSpeeds/schema/master/default_speeds.json velocita.json
DATA=$(osmium fileinfo -g header.option.osmosis_replication_timestamp "$PBF")
[ -n "$DATA" ] || DATA=$(osmium fileinfo -e -g data.timestamp.last "$PBF")
VERSION=${VERSIONE:-$(date -u -d "$DATA" +%Y%m%d)}
echo "dati del $DATA, versione $VERSION, $(stat -c %s "$PBF") byte"

if [ -n "$BEFORE" ]; then
  case $BEFORE in
    http*) grab() { get "$BEFORE/$1" "$2"; } ;;
    *) grab() { cp "$BEFORE/$1" "$2"; } ;;
  esac
  grab indice-1.json indice-prima.json
  # "ieri" è la versione pubblicata, poi la base e le differenze per rifarla: le stesse che ha il telefono.
  "$PY" "$HERE/pacchi.py" catena indice-prima.json > catena.txt
  LAST=$(head -1 catena.txt)
  if [ "$LAST" \> "$VERSION" ] || [ "$LAST" = "$VERSION" ]; then echo "già pubblicata: $LAST"; exit 0; fi
fi

NEW=$WORK/oggi
rm -rf "$NEW"; mkdir -p "$NEW/strade"

roads() {
  "$WORK/venv/bin/valhalla_build_config" --mjolnir-tile-dir "$NEW/strade" --mjolnir-timezone "" --mjolnir-admin "$WORK/confini.sqlite" \
    --mjolnir-default-speeds-config "$WORK/velocita.json" --mjolnir-concurrency 1 > valhalla.json
  # Un processo solo: con più processi i pezzi vengono ogni volta un po' diversi, e le differenze da scaricare diventano grandi.
  "$VALHALLA/valhalla_build_admins" -c valhalla.json "$PBF"
  # Le velocità medie sono diverse per regione: se nei dati manca un confine, i minuti di viaggio vengono sbagliati senza nessun errore.
  "$PY" - confini.sqlite "${REGIONI:-si}" <<'FINE'
import sqlite3, sys
# I codici ISO 3166-2 delle venti regioni. Il conto non basta: vicino al confine ci sono anche Tirolo, Ticino e gli altri.
REGIONS = {"21", "23", "25", "32", "34", "36", "42", "45", "52", "55", "57", "62", "65", "67", "72", "75", "77", "78", "82", "88"}
rows = sqlite3.connect(sys.argv[1]).execute("select admin_level, iso_code, name from admins").fetchall()
italy = any(r[0] == 2 and r[1] == "IT" for r in rows)
missing = REGIONS - {r[1] for r in rows if r[0] == 4}
print(f"confini: Italia {'intera' if italy else 'MANCA'}, {len(REGIONS) - len(missing)} regioni su {len(REGIONS)}")
if sys.argv[2] != "0" and (missing or not italy):
    sys.exit(f"mancano dei confini: {sorted(missing)}; ci sono {sorted(rows)}")
FINE
  "$VALHALLA/valhalla_build_tiles" -c valhalla.json "$PBF"
}
map() {
  # Solo quello che l'app disegna o legge (MapStyle.kt, RoadTile.kt).
  java -Xmx"${MEMORIA:-6g}" -jar planetiler.jar --osm-path="$PBF" --output="$NEW/mappa.mbtiles" --force --download \
    --only-layers=transportation,transportation_name,poi,landcover,park,water,waterway,building \
    --languages=it --transliterate=false --exclude-ids ${LIMITI:+--bounds=$LIMITI}
}
step "Strade e disegno, insieme"
(time roads) > strade.log 2>&1 & ROADS=$!
(time map) > disegno.log 2>&1 || { tail -40 disegno.log; exit 1; }
grep -E "^real|Wrote" disegno.log
wait $ROADS || { tail -40 strade.log; exit 1; }
grep -E "^real|^confini" strade.log
du -sm "$NEW"/*

step "Semafori"
osmium tags-filter --no-progress --overwrite -R -o semafori.pbf "$PBF" n/highway=traffic_signals
osmium export --no-progress --overwrite --geometry-types=point -f geojsonseq -o semafori.jsonl semafori.pbf
python3 "$HERE/../semafori.py" semafori.jsonl "$NEW/semafori.bin" ${SEMAFORI_MINIMI:+"$SEMAFORI_MINIMI"}

step "Percorsi di prova"
"$PY" "$HERE/percorsi.py" valhalla.json ${PERCORSI:+"$PERCORSI"}

BASE=si
if [ -n "$BEFORE" ]; then
  step "La mappa pubblicata prima, rifatta come fa il telefono"
  rm -rf ieri scaricati; mkdir scaricati
  while read -r name sum; do
    grab "$name" "scaricati/$name"
    echo "$sum  scaricati/$name" | sha256sum -c --quiet -
    echo "scaricati/$name" >> scaricati/elenco
  done < <(tail -n +2 catena.txt)
  xargs "$PY" "$HERE/pacchi.py" applica ieri < scaricati/elenco
  step "Differenze"
  "$PY" "$HERE/pacchi.py" giorno ieri "$NEW" "$OUT" "$LAST" "$VERSION" confine.poly
  step "Controllo: la mappa di prima più le differenze deve dare quella di oggi"
  "$PY" "$HERE/pacchi.py" applica ieri "$OUT/giorno-$LAST-$VERSION.bin"
  "$PY" "$HERE/pacchi.py" uguali ieri "$NEW"
  LAST_BASE=$("$PY" -c 'import json,sys; print(json.load(open(sys.argv[1]))["basi"][-1]["versione"])' indice-prima.json)
  [ $(( ($(date -u -d "$VERSION" +%s) - $(date -u -d "$LAST_BASE" +%s)) / 86400 )) -ge $BASE_DAYS ] || BASE=no
fi
if [ $BASE = si ]; then
  step "Mappa intera, a zone"
  "$PY" "$HERE/pacchi.py" base "$NEW" "$OUT" "$VERSION" confine.poly
fi

step "Indice"
"$PY" "$HERE/pacchi.py" indice "$OUT" "$([ -n "$BEFORE" ] && echo indice-prima.json || echo -)" "$VERSION" "$DATA"
du -sm "$OUT"
step "Fatto"
