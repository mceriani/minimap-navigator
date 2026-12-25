#!/usr/bin/env bash
# Pubblica la mappa nella release "mappa" di GitHub. Vuole GH_REPO e GH_TOKEN. L'unico pezzo che dipende da GitHub sta qui.
#
#   pubblica.sh prima [da-capo]   scrive da dove riprendere: l'indirizzo della mappa già pubblicata, o niente se è la prima volta
#   pubblica.sh pubblica CARTELLA carica i file preparati da prepara.sh, e per ultimo l'elenco
#
# Ricominciare da zero fa riscaricare 2 GB a ogni telefono. Perciò "prima volta" si dice solo se GitHub risponde che la release non c'è, o che è
# vuota: se non risponde, o manca soltanto l'elenco, ci si ferma e resta tutto com'è. "da-capo" lo decide una persona.
#
# L'elenco si carica due volte, prima come copia: GitHub per sostituire un file lo toglie e poi lo rimette, e se ci si ferma lì in mezzo la notte
# dopo si riparte dalla copia, che a quel punto è già giusta.
set -euo pipefail

LIST=indice-1.json
COPY=indice-copia.json
WHERE=https://github.com/$GH_REPO/releases/download/mappa
ERR=$(mktemp); trap 'rm -f "$ERR"' EXIT

# Il numero della release, vuoto se non esiste. Se GitHub non risponde esce con un errore.
release() {
  local tries id
  for tries in 1 2 3 4; do
    # Con un errore gh scrive lo stesso la risposta: vale solo se è andata bene.
    if id=$(gh api "repos/$GH_REPO/releases/tags/mappa" --jq .id 2> "$ERR"); then echo "$id"; return 0; fi
    if grep -q "HTTP 404" "$ERR"; then return 0; fi
    cat "$ERR" >&2
    sleep "${ASPETTA:-30}"
  done
  echo "GitHub non risponde: mi fermo, la mappa pubblicata resta quella di prima" >&2
  return 1
}

names() { gh api --paginate "repos/$GH_REPO/releases/$1/assets?per_page=100" --jq '.[] | select(.state == "uploaded") | .name'; }

case $1 in
prima)
  ID=$(release)
  [ -n "$ID" ] || exit 0
  FILES=$(names "$ID")
  if [ "${2:-}" = da-capo ] || [ -z "$FILES" ]; then exit 0; fi
  if ! grep -qx "$LIST" <<< "$FILES"; then
    if ! grep -qx "$COPY" <<< "$FILES"; then
      echo "nella release ci sono dei file ma non l'elenco: guardare cos'è successo, e se serve rifare tutto con da_capo" >&2
      exit 1
    fi
    echo "l'elenco manca, lo rimetto dalla copia" >&2
    TMP=$(mktemp -d)
    gh release download mappa --pattern "$COPY" --dir "$TMP" >&2
    mv "$TMP/$COPY" "$TMP/$LIST"
    gh release upload mappa "$TMP/$LIST" --clobber >&2
  fi
  echo "$WHERE"
  ;;
pubblica)
  cd "$2"
  [ -f $LIST ] || { echo "niente di nuovo"; exit 0; }
  ID=$(release)
  [ -n "$ID" ] || gh release create mappa --prerelease --title "Mappa per il telefono" \
    --notes "Strade e mappa d'Italia per l'app, aggiornate ogni notte. Dati © OpenStreetMap contributors, licenza ODbL 1.0 (https://www.openstreetmap.org/copyright). Schema © OpenMapTiles."
  # L'elenco per ultimo: chi lo legge deve trovare già tutto il resto. I file vecchi si tolgono solo dopo.
  find . -maxdepth 1 -name '*.bin' -printf '%f\n' | sort | xargs -r -n 20 gh release upload mappa --clobber
  cp $LIST $COPY
  gh release upload mappa $COPY --clobber
  gh release upload mappa $LIST --clobber
  # Quello che l'elenco non nomina più non lo chiederà nessun telefono.
  python3 -c 'import json; o = json.load(open("indice-1.json")); print(*[f["nome"] for f in o["giorni"] + [z for b in o["basi"] for z in b["zone"]]], sep="\n")' > tenere.txt
  printf '%s\n' $LIST $COPY >> tenere.txt
  for f in $(names "$(release)" | grep -vxFf tenere.txt); do gh release delete-asset mappa "$f" --yes || true; done
  ;;
esac
