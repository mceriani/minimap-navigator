#!/bin/bash
# giorni_dal_pianeta.sh CARTELLA QUANTI: l'Italia com'era in più giorni di fila, in CARTELLA/AAAAMMGG.osm.pbf.
#
# Serve per misurare notti normali senza aspettarle: il penultimo pianeta della settimana, ritagliato mentre arriva, più i cambi giorno per giorno.
# Tutto dalla copia ufficiale di OpenStreetMap su AWS (planet.openstreetmap.org ci manda lì da solo).
set -euo pipefail
USCITA=$(mkdir -p "$1" && cd "$1" && pwd); QUANTI=$2
QUI=$(cd "$(dirname "$0")" && pwd)
B=https://osm-planet-eu-central-1.s3.dualstack.eu-central-1.amazonaws.com/planet
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; cd "$T"

PIANETA=$({ curl -sSf --retry 8 --retry-all-errors "$B/../?list-type=2&prefix=planet/pbf/$(date -u -d '-10 day' +%Y)/planet-" || true; } | grep -oE 'pbf/[0-9]{4}/planet-[0-9]{6}\.osm\.pbf<' | tr -d '<' | sort | tail -2 | head -1)
echo "da $PIANETA"
# Un rettangolo più largo dell'Italia: il ritaglio al volo spezza le strade che escono, e così gli strappi restano fuori dal confine.
python3 "$QUI/in_fila.py" "$B/$PIANETA" | osmium extract -s simple -b 5.5,34.5,20,48 -F pbf -o largo.osm.pbf -
ls -la largo.osm.pbf

# state.txt dice il numero dell'ultimo file di cambi e fin dove arriva: gli altri si contano all'indietro, uno al giorno.
curl -sSf --retry 8 --retry-all-errors "$B/replication/day/state.txt" > stato
ULTIMO=$(sed -n 's/sequenceNumber=//p' stato); FINO=$(sed -n 's/timestamp=\(....-..-..\).*/\1/p' stato)
# Il giorno in cui finisce il pianeta: i cambi di quel giorno si applicano tutti, anche se qualcuno c'è già.
G=$(basename "$PIANETA"); G=$(date -u -d "20${G:7:2}-${G:9:2}-${G:11:2}" +%s)
for i in $(seq 1 "$QUANTI"); do
  GIORNO=$(date -u -d "@$((G + i * 86400))" +%Y-%m-%d)
  N=$(printf %09d $((ULTIMO - ($(date -u -d "$FINO" +%s) - G) / 86400 + i)))
  curl -sSf --retry 8 --retry-all-errors -o cambi.osc.gz "$B/replication/day/${N:0:3}/${N:3:3}/${N:6:3}.osc.gz"
  osmium apply-changes largo.osm.pbf cambi.osc.gz -o nuovo.osm.pbf
  # I cambi sono di tutto il mondo: quelli lontani si tolgono subito.
  osmium extract -s simple -b 5.5,34.5,20,48 nuovo.osm.pbf -o largo.osm.pbf --overwrite; rm nuovo.osm.pbf
  osmium extract -p "$QUI/italia.poly" -s smart -S types=boundary,multipolygon,restriction largo.osm.pbf -o "$USCITA/${GIORNO//-/}.osm.pbf" --set-bounds \
    --output-header="osmosis_replication_timestamp=${GIORNO}T00:00:00Z"
  ls -la "$USCITA/${GIORNO//-/}.osm.pbf"
done
