#!/bin/bash
# dati.sh USCITA.osm.pbf: l'Italia di OpenStreetMap com'era a mezzanotte (UTC) dell'ultimo giorno finito.
#
# Parte dal ritaglio già pronto di Geofabrik o di OpenStreetMap Francia, chi risponde prima. Tutti e due a volte non rispondono, o danno un file di
# giorni prima: quello che manca si aggiunge con i cambi giorno per giorno della copia ufficiale di OpenStreetMap, e se non risponde nessuno dei due
# si ritaglia l'Italia dal pianeta intero (circa 20 minuti in più, e 96 GB da scaricare).
#
# IERI: il file uscito da qui un'altra notte. Se c'è si parte da quello, senza scaricare altro che i cambi. Una volta alla settimana è meglio farne a
# meno: di una strada che entra in Italia mancherebbero i punti che ieri stavano fuori.
set -euo pipefail
OUT=$(realpath -m "$1")
QUI=$(cd "$(dirname "$0")" && pwd)
B=https://osm-planet-eu-central-1.s3.dualstack.eu-central-1.amazonaws.com
FONTI="${IERI:+file://$IERI }${FONTI:-https://download.geofabrik.de/europe/italy-latest.osm.pbf https://download.openstreetmap.fr/extracts/europe/italy-latest.osm.pbf}"
T=$(mktemp -d "$OUT.XXXX"); trap 'rm -rf "$T"' EXIT; cd "$T"
get() { curl -sSfL --retry "${3:-8}" --retry-delay 10 --retry-all-errors --connect-timeout 20 -o "$2" "$1"; }

# Fino a che giorno è aggiornato un file: i cambi ripartono da quella mezzanotte, e rifarne qualcuno già fatto non fa danni.
giorno() { osmium fileinfo -g header.option.osmosis_replication_timestamp "$1" 2>/dev/null | cut -c1-10; }

get "$B/planet/replication/day/state.txt" stato
ULTIMO=$(sed -n 's/sequenceNumber=//p' stato); FINO=$(sed -n 's/timestamp=\(....-..-..\).*/\1/p' stato)
DA=
for f in $FONTI; do
  if get "$f" base.osm.pbf 1 && DA=$(giorno base.osm.pbf) && [ -n "$DA" ]; then
    # Un file troppo vecchio costa più del pianeta.
    if [ "$(date -u -d "$DA" +%s)" -gt $(($(date -u -d "$FINO" +%s) - 21 * 86400)) ]; then echo "$f, del $DA"; break; fi
  fi
  echo "$f: non va bene"; DA=
done
if [ -z "$DA" ]; then
  PIANETA=$(curl -sSf --retry 8 --retry-all-errors "$B/?list-type=2&prefix=planet/pbf/$(date -u -d '-10 day' +%Y)/planet-" | grep -oE 'planet/pbf/[0-9]{4}/planet-[0-9]{6}\.osm\.pbf<' | tr -d '<' | sort | tail -1)
  echo "da $PIANETA"
  # Un rettangolo più largo dell'Italia: il ritaglio al volo spezza le strade che escono, e così gli strappi restano fuori dal confine.
  python3 "$QUI/in_fila.py" "$B/$PIANETA" | osmium extract -s simple -b 5.5,34.5,20,48 -F pbf --overwrite -o base.osm.pbf -
  G=$(basename "$PIANETA"); DA=20${G:7:2}-${G:9:2}-${G:11:2}
fi

GIORNI=$((($(date -u -d "$FINO" +%s) - $(date -u -d "$DA" +%s)) / 86400))
for i in $(seq $((GIORNI > 0 ? GIORNI - 1 : 0)) -1 0); do
  N=$(printf %09d $((ULTIMO - i)))
  get "$B/planet/replication/day/${N:0:3}/${N:3:3}/${N:6:3}.osc.gz" "$N.osc.gz"
done
echo "cambi di $(ls ./*.osc.gz | wc -l) giorni, fino al $FINO"
osmium merge-changes --no-progress -s -o cambi.osc.gz ./0*.osc.gz
osmium apply-changes --no-progress -o nuovo.osm.pbf base.osm.pbf cambi.osc.gz; rm base.osm.pbf
# I cambi sono di tutto il mondo: resta solo quello che tocca l'Italia.
osmium extract --no-progress --overwrite -p "$QUI/italia.poly" -s smart -S types=boundary,multipolygon,restriction --set-bounds \
  --output-header="osmosis_replication_timestamp=${FINO}T00:00:00Z" -o fatto.osm.pbf nuovo.osm.pbf
mv fatto.osm.pbf "$OUT"; ls -la "$OUT"
