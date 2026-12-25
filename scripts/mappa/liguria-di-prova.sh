#!/bin/bash
# liguria-di-prova.sh LAVORO USCITA: due versioni di una mappa piccola, la seconda con qualche strada cambiata, più quello che la prova su
# Android deve trovare (attesi.py). Pochi minuti. USCITA si serve così com'è, per esempio con python3 -m http.server.
set -euo pipefail
WORK=$(mkdir -p "$1" && cd "$1" && pwd); OUT=$(mkdir -p "$2" && cd "$2" && pwd)
QUI=$(cd "$(dirname "$0")" && pwd)
export LIMITI=7.4,43.7,10.1,44.7 PERCORSI=nessuno SEMAFORI_MINIMI=100
PRIMA=
for v in 20260101 20260102; do
  if [ -z "$PRIMA" ]; then
    curl -sSfL --retry 8 --retry-delay 20 --retry-all-errors -o "$WORK/liguria.osm.pbf" "${LIGURIA:-https://download.openstreetmap.fr/extracts/europe/italy/liguria-latest.osm.pbf}"
    OSM_PBF=$WORK/liguria.osm.pbf
  else
    # 300 strade residenziali diventano da 20 all'ora: così le differenze non sono vuote.
    osmium tags-filter --no-progress --overwrite -R -o "$WORK/strade.opl" "$WORK/liguria.osm.pbf" w/highway=residential
    awk 'NR % 50 == 1 && n < 300 && !/maxspeed/ { n++; v = substr($2, 2) + 1; $2 = "v" v; for (i = 3; i <= NF; i++) if ($i ~ /^T/) $i = $i ",maxspeed=20"; print }' "$WORK/strade.opl" > "$WORK/cambiate.opl"
    wc -l "$WORK/cambiate.opl"
    osmium cat --no-progress --overwrite -o "$WORK/cambi.osc" "$WORK/cambiate.opl"
    osmium apply-changes --no-progress --overwrite -o "$WORK/liguria2.osm.pbf" "$WORK/liguria.osm.pbf" "$WORK/cambi.osc"
    OSM_PBF=$WORK/liguria2.osm.pbf
  fi
  rm -rf "$WORK/uscita"
  OSM_PBF=$OSM_PBF VERSIONE=$v "$QUI/prepara.sh" "$WORK" "$WORK/uscita" $PRIMA
  (cd "$WORK" && venv/bin/python "$QUI/attesi.py" oggi "$QUI/../../app/src/main/assets/valhalla.json" "$WORK/uscita" $v 2>&1 | grep -v "WARN\|ERROR.*tar")
  rm -f "$WORK/uscita/da-togliere.txt"
  cp "$WORK/uscita/indice-1.json" "$WORK/uscita/indice-$v.json"
  mv "$WORK"/uscita/* "$OUT/"
  PRIMA=$OUT
done
echo '["20260101","20260102"]' > "$OUT/versioni.json"
ls -la "$OUT"
