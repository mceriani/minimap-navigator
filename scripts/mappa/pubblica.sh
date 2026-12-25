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
#
# GitHub accetta al massimo 1.000 file in una release, e una mappa intera sono più di 300. Nell'elenco ne restano due, così chi sta scaricando quella
# di prima ha una settimana per finire; quando arriva la terza, la più vecchia si toglie prima di caricare. E prima di caricare si toglie anche tutto
# quello che l'elenco pubblicato non nomina: sono gli avanzi di una notte fermata a metà.
set -euo pipefail

LIST=indice-1.json
COPY=indice-copia.json
# Oltre questi file non si comincia nemmeno.
LIMIT=950
WHERE=https://github.com/$GH_REPO/releases/download/mappa
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
ERR=$TMP/errore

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

# Un comando che si può rifare senza danni: GitHub ogni tanto risponde male. Quello che scrive conta solo se va bene.
again() {
  local tries
  for tries in 1 2 3 4; do
    if "$@" < /dev/null > "$TMP/risposta"; then cat "$TMP/risposta"; return 0; fi
    [ $tries = 4 ] || sleep $((${ASPETTA:-30} * tries))
  done
  return 1
}

assets() { again gh api --paginate "repos/$GH_REPO/releases/$1/assets?per_page=100" --jq '.[] | "\(.id) \(.state) \(.name)"'; }
names() { assets "$1" | awk '$2 == "uploaded" { print $3 }'; }

# I file che un elenco nomina.
named() { python3 -c 'import json, sys; o = json.load(open(sys.argv[1])); print(*[f["nome"] for f in o["giorni"] + [z for b in o["basi"] for z in b["zone"]]], sep="\n")' "$1"; }

# Carica i file elencati in $1, che nella release $2 non ci sono ancora. A gruppi e con una pausa: GitHub vuole meno di 80 file al minuto. Se un
# gruppo si interrompe, si rifà solo quello che manca.
send() {
  local group left tries
  while mapfile -t -n 20 group && [ ${#group[@]} -gt 0 ]; do
    for tries in 1 2 3 4; do
      if gh release upload mappa "${group[@]}" --clobber < /dev/null; then break; fi
      [ $tries != 4 ] || return 1
      sleep $((${ASPETTA:-30} * tries))
      # Uno con lo stesso nome nell'elenco vecchio non conta: è quello di prima.
      names "$2" | { grep -vxFf "$TMP/tenere" || true; } > "$TMP/arrivati"
      mapfile -t left < <(printf '%s\n' "${group[@]}" | grep -vxFf "$TMP/arrivati")
      group=("${left[@]}")
      [ ${#group[@]} -gt 0 ] || break
    done
    sleep "${ASPETTA:-15}"
  done < "$1"
}

# L'elenco $1: prima la copia.
send_list() {
  mkdir -p "$TMP/elenco"
  cp "$1" "$TMP/elenco/$COPY"; again gh release upload mappa "$TMP/elenco/$COPY" --clobber
  cp "$1" "$TMP/elenco/$LIST"; again gh release upload mappa "$TMP/elenco/$LIST" --clobber
}

# Toglie dalla release $1 tutto quello che non è scritto in $2, e i file caricati a metà. Se GitHub non vuole più, il resto si toglie la notte dopo.
clean() {
  local id state name
  assets "$1" > "$TMP/ci-sono"
  while read -r id state name; do
    if [ "$state" = uploaded ] && grep -qxF -- "$name" "$2"; then continue; fi
    again gh api -X DELETE "repos/$GH_REPO/releases/assets/$id" || { echo "non riesco a togliere $name: riprovo la notte dopo" >&2; return 0; }
  done < "$TMP/ci-sono"
}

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
    again gh release download mappa --pattern "$COPY" --dir "$TMP" --clobber >&2
    send_list "$TMP/$COPY" >&2
  fi
  echo "$WHERE"
  ;;
pubblica)
  cd "$2"
  [ -f $LIST ] || { echo "niente di nuovo"; exit 0; }
  ID=$(release)
  if [ -z "$ID" ]; then
    gh release create mappa --prerelease --title "Mappa per il telefono" \
      --notes "Strade e mappa d'Italia per l'app, aggiornate ogni notte. Dati © OpenStreetMap contributors, licenza ODbL 1.0 (https://www.openstreetmap.org/copyright). Schema © OpenMapTiles."
    ID=$(release)
  fi
  find . -maxdepth 1 -name '*.bin' -printf '%f\n' | sort > "$TMP/nuovi"

  # Quello che c'è già e serve ai telefoni finché non esce l'elenco nuovo.
  FILES=$(names "$ID"); OLD=
  for f in $COPY $LIST; do if grep -qx "$f" <<< "$FILES"; then OLD=$f; fi; done
  [ -z "$OLD" ] || again gh release download mappa --pattern "$OLD" --dir "$TMP" --clobber
  keep() { { printf '%s\n' $LIST $COPY; [ -z "$OLD" ] || named "$TMP/$OLD"; } > "$TMP/tenere"; TOTAL=$(sort -u "$TMP/tenere" "$TMP/nuovi" | wc -l); }
  keep
  if [ "$TOTAL" -gt $LIMIT ]; then
    [ -z "$OLD" ] || python3 -c 'import json, sys; o = json.load(open(sys.argv[1])); o["basi"] = o["basi"][-1:]; json.dump(o, open(sys.argv[1], "w"), separators=(",", ":"))' "$TMP/$OLD"
    keep
    # Qui non è ancora cambiato niente.
    [ "$TOTAL" -le $LIMIT ] || { echo "troppi file per una release: $TOTAL. Servono zone più grandi" >&2; exit 1; }
    echo "tolgo la mappa intera più vecchia"
    send_list "$TMP/$OLD"
  fi
  # Anche quelli con i nomi di oggi, se una prova di oggi si è fermata: potrebbero essere un po' diversi.
  clean "$ID" "$TMP/tenere"
  # Se GitHub non ha voluto toglierli tutti, caricare lo stesso riempirebbe la release, e non se ne uscirebbe più.
  TOTAL=$(($(assets "$ID" | wc -l) + $(wc -l < "$TMP/nuovi")))
  [ $TOTAL -le $LIMIT ] || { echo "ci sono ancora troppi file vecchi, sarebbero $TOTAL: riprovo la notte dopo" >&2; exit 1; }

  # L'elenco per ultimo: chi lo legge deve trovare già tutto il resto. Quello che non nomina più non lo chiederà nessun telefono.
  send "$TMP/nuovi" "$ID"
  send_list $LIST
  { printf '%s\n' $LIST $COPY; named $LIST; } > "$TMP/tenere"
  clean "$ID" "$TMP/tenere"
  echo "pubblicata: $(names "$ID" | wc -l) file"
  ;;
esac
