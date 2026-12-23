#!/usr/bin/env bash
# Prova dell'app sull'emulatore: installa, concede la posizione, simula il GPS e fa schermate.
# Fallisce se l'app si chiude da sola (anche per crash nativi) o se sulla mappa non compare nessuna strada.
set -x
mkdir -p schermate
APP=it.minimapnav
# La stessa variante che si pubblica (cambia solo la firma).
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant $APP android.permission.ACCESS_FINE_LOCATION
adb shell pm grant $APP android.permission.ACCESS_COARSE_LOCATION
adb shell settings put secure location_mode 3
# Niente finestre "l'app non risponde" delle app di sistema dell'emulatore sopra le schermate.
adb shell settings put global hide_error_dialogs 1 || true
adb shell pm disable-user --user 0 com.google.android.googlesdksetup || true
# Simulo il foro della fotocamera e i tre tasti in basso, come sul Pixel usato in auto.
adb shell cmd overlay list | grep -iE "cutout|navbar" || true
adb shell cmd overlay enable com.android.internal.display.cutout.emulation.hole || true
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton || true
# Appena acceso, Android fa partire decine di servizi insieme e per qualche minuto blocca chiunque, anche la nostra app: aspetto
# che il carico scenda, al massimo quattro minuti.
for t in $(seq 1 48); do
  carico=$(adb shell cat /proc/loadavg | cut -d. -f1)
  adb shell am get-started-user-state 0 | grep -q RUNNING_UNLOCKED && [ "${carico:-99}" -lt 5 ] && break
  sleep 5
done
echo "carico prima di cominciare: $carico"

# L'emulatore può restare qualche minuto senza rete, o perderla mentre Android finisce di accendersi: senza strade ogni prova
# fallirebbe. A volte non arriva affatto: spengo e riaccendo il Wi-Fi e i dati. ("VALIDATED" da solo compare anche senza rete.)
rete() { adb shell dumpsys connectivity | grep -q "Active default network: [0-9]"; }
aspetta_rete() {
  for t in $(seq 1 100); do
    rete && return 0
    if [ "$t" = 30 ] || [ "$t" = 65 ]; then
      for c in disable enable; do adb shell svc wifi $c; adb shell svc data $c; sleep 3; done
    fi
    sleep 3
  done
  return 1
}

aspetta_rete

# Salva in $1 solo le righe del registro che servono: quelle dell'app e quelle di Android su crash, blocchi e finestre. Le
# altre app dell'emulatore ci scrivono di tutto, e le schermate finiscono nel repository.
registro() {
  adb logcat -d | grep -E "minimapnav|WATCHDOG|^[0-9-]+ +[0-9:.]+ +[0-9]+ +[0-9]+ [VDIWEF] (MinimapNav|Mbgl[^ :]*|Choreographer|AndroidRuntime|ActivityManager|InputDispatcher|WindowManager|libc|DEBUG) *:" > "$1" || true
}

# Il viaggio demo parte dalla strada più vicina: camminando può essere una o un'altra, a seconda di quando arriva la mappa.
# Con PARTENZA=fissa la posizione è già quella finale, e il viaggio è sempre quello con le due svolte vicine in Via Zambeletti.
# POSTO="longitudine latitudine" la mette altrove.
gps_fermo() {
  for i in 0 1 2 3; do adb emu geo fix ${POSTO:-9.2094 45.4779}; sleep 1; done
}

gps_walk() {
  # Posizione finta: Corso Buenos Aires a Milano, poi qualche passo verso nord-est lungo il corso.
  for i in 0 1 2 3 4 5 6 7; do
    lon=$(echo "9.2080 + $i * 0.0002" | bc -l)
    lat=$(echo "45.4765 + $i * 0.0002" | bc -l)
    adb emu geo fix "$lon" "$lat"
    sleep 1
  done
}

# Come si riconosce nel registro che si è chiusa la nostra app, e non una di sistema dell'emulatore.
CADUTA='Process: it\.minimapnav|Fatal signal.*\(it\.minimapnav\)|>>> it\.minimapnav <<<'
shot() {
  # $1 = nome, $2 = extra per la vista e lo stile
  adb shell am force-stop $APP
  [ -z "${PARTENZA:-}" ] || gps_fermo
  adb logcat -c
  adb shell am start -n $APP/.MainActivity $2 --ez diag true
  if [ -n "${PARTENZA:-}" ]; then gps_fermo; else gps_walk; fi
  # Aspetto fino a 45 secondi che compaiano le strade, poi lascio andare la simulazione per un po'.
  for t in $(seq 1 45); do
    adb logcat -d | grep -q "strade visibili" && break
    sleep 1
  done
  # Poi fino a 30 secondi che parta la simulazione, e la lascio andare per un po'.
  for t in $(seq 1 30); do
    adb logcat -d | grep -q "simulazione avviata" && break
    sleep 1
  done
  # WAIT_FOR: aspetto (fino a WAIT secondi) una riga precisa nel registro; altrimenti WAIT secondi fissi.
  if [ -n "${WAIT_FOR:-}" ]; then
    for t in $(seq 1 "${WAIT:-60}"); do
      adb logcat -d | grep -q "$WAIT_FOR" && break
      # Dopo due minuti senza nemmeno una strada l'attesa non serve più.
      if [ "$t" = 45 ] && ! adb logcat -d | grep -q "strade visibili"; then break; fi
      sleep 1
    done
    sleep "${PAUSA:-2}"
  else
    sleep "${WAIT:-15}"
  fi
  # L'app deve essere davanti: al primo avvio l'emulatore a volte torna da solo alla schermata iniziale.
  if ! adb shell dumpsys activity activities | grep -E "ResumedActivity" | grep -q "$APP"; then
    echo "L'app non era in primo piano ($1): la riporto davanti"
    adb shell am start -n $APP/.MainActivity
    sleep 5
    adb shell dumpsys activity activities | grep -E "ResumedActivity" | grep -q "$APP" || {
      registro "schermate/$1-logcat.txt"
      echo "ERRORE: l'app non resta in primo piano ($1)"
      return 1
    }
  fi
  adb exec-out screencap -p > "schermate/$1.png"
  registro "schermate/$1-logcat.txt"
  # Conta solo i crash della nostra app: a volte cadono app di sistema dell'emulatore, che non c'entrano.
  if grep -qE "$CADUTA" "schermate/$1-logcat.txt"; then
    grep -B 5 -A 40 -E "Process: it\.minimapnav|Fatal signal.*\(it\.minimapnav\)" "schermate/$1-logcat.txt" | head -80
    echo "ERRORE: l'app si è chiusa ($1)"
    return 1
  fi
  if grep -q "ANR in it\.minimapnav" "schermate/$1-logcat.txt"; then
    grep -A 12 "ANR in it\.minimapnav" "schermate/$1-logcat.txt" | head -20
    echo "ERRORE: l'app si è bloccata ($1)"
    return 1
  fi
  if ! grep -q "strade visibili" "schermate/$1-logcat.txt"; then
    echo "ERRORE: nessuna strada sulla mappa ($1)"
    return 1
  fi
  grep "strade visibili" "schermate/$1-logcat.txt" | tail -1
  # SENZA_VIAGGIO=1: la schermata si guarda senza un percorso.
  if [ -z "${SENZA_VIAGGIO:-}" ] && ! grep -q "simulazione avviata" "schermate/$1-logcat.txt"; then
    grep "simulazione non avviata" "schermate/$1-logcat.txt" | tail -3
    echo "ERRORE: la simulazione di viaggio non è partita ($1)"
    return 1
  fi
  if ! adb shell pidof $APP >/dev/null; then
    echo "ERRORE: l'app non è più in esecuzione ($1)"
    return 1
  fi
  grep "tempi:" "schermate/$1-logcat.txt" | tail -3
  # Vista inclinata: inclinazione e distanza vere, tempo di ogni quadrato, scatti mentre si preparano.
  grep -E "inclinazione vera:|quadrato [0-9]+/|fluidità:" "schermate/$1-logcat.txt" | tail -20 || true
  grep "conteggio:" "schermate/$1-logcat.txt" | tail -1
  grep -E "simulazione (allungata|arrivata)|opzion" "schermate/$1-logcat.txt" | tail -4
  # REQUIRE: righe che devono esserci nel registro, separate da "|".
  if [ -n "${REQUIRE:-}" ]; then
    IFS='|' read -ra need <<< "$REQUIRE"
    for r in "${need[@]}"; do
      if ! grep -qE "$r" "schermate/$1-logcat.txt"; then
        echo "ERRORE: nel registro manca \"$r\" ($1)"
        return 1
      fi
    done
  fi
  # L'app si ferma subito dopo i controlli: la mappa disegnata senza scheda grafica affatica l'emulatore.
  # APERTA=1: la prova dopo ha bisogno dell'app ancora davanti.
  [ -n "${APERTA:-}" ] || adb shell am force-stop $APP
  return 0
}

# Quante scene di fila sono finite senza nessuna strada sulla mappa.
senza_strade=0
# Se il sistema dell'emulatore si blocca da solo (succede, non dipende dall'app), aspetto che riparta e riprovo una volta.
shot_retry() {
  # SOLO: solo le schermate con questi nomi (espressione regolare), per rifarne una senza tutto il giro.
  if [ -n "${SOLO:-}" ] && ! echo "$1" | grep -qE "^($SOLO)$"; then return 0; fi
  shot "$@" && { senza_strade=0; return 0; }
  if grep -q "strade visibili" "schermate/$1-logcat.txt" 2>/dev/null; then senza_strade=0; else senza_strade=$((senza_strade + 1)); fi
  if [ "$senza_strade" -ge 2 ]; then
    echo "ERRORE GRAVE: due scene di fila senza strade, mi fermo a $1"
    exit 1
  fi
  # Lo stesso se insieme alla nostra si è bloccata un'app di Android: è l'emulatore in affanno. Se succede ancora, vale come errore.
  if grep -qE "WATCHDOG KILLING|ANR in (com\.google|com\.android|android)\." "schermate/$1-logcat.txt"; then
    echo "Il sistema dell'emulatore si è bloccato durante $1: aspetto che riparta e riprovo"
    adb wait-for-device
    for t in $(seq 1 60); do
      [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ] && break
      sleep 5
    done
    sleep 30
    shot "$@" && return 0
  fi
  # L'app chiusa o bloccata è un errore grave: il resto del giro andrebbe rifatto comunque, e un giro costa più di un'ora.
  if grep -qE "$CADUTA|ANR in it\.minimapnav" "schermate/$1-logcat.txt" 2>/dev/null && ! grep -q "WATCHDOG KILLING" "schermate/$1-logcat.txt"; then
    echo "ERRORE GRAVE: mi fermo a $1"
    exit 1
  fi
  return 1
}

# Un viaggio vero al posto delle schermate: l'app deve essere compilata con il motore finto, vedi emulatore.yml.
if [ -n "${VIAGGIO:-}" ]; then
  adb shell am start -n $APP/.MainActivity
  sleep 40
  python3 scripts/prova-navigazione.py
  exit $?
fi

# Primo avvio di riscaldamento, non controllato: la rete dell'emulatore appena acceso è molto lenta.
adb shell am start -n $APP/.MainActivity
gps_walk
sleep 25
# Senza rete non compare nessuna strada, e ogni scena aspetterebbe minuti per niente: meglio fermarsi subito.
if ! aspetta_rete && ! adb logcat -d | grep -q "Mbgl-ConnectivityReceiver: connected - true"; then
  adb shell dumpsys connectivity | head -40
  echo "ERRORE GRAVE: l'emulatore non ha la rete, mi fermo prima delle scene (non dipende dall'app: basta rilanciare)"
  exit 1
fi

ok=0

# Senza permesso, come alla prima installazione, l'app deve chiederlo UNA volta sola, anche se si risponde di no.
permesso() {
  if [ -n "${SOLO:-}" ] && ! echo "0-permesso" | grep -qE "^($SOLO)$"; then return 0; fi
  adb shell am force-stop $APP
  for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do
    adb shell pm revoke $APP android.permission.$p
    adb shell pm clear-permission-flags $APP android.permission.$p user-set user-fixed
  done
  adb logcat -c
  adb shell am start -n $APP/.MainActivity
  sleep 15
  adb exec-out screencap -p > schermate/0-permesso-domanda.png
  # "Non consentire": il tasto si cerca per nome, perché la sua posizione cambia con la versione di Android.
  adb shell uiautomator dump /sdcard/finestra.xml
  read -r x1 y1 x2 y2 < <(adb shell cat /sdcard/finestra.xml | grep -oE 'permission_deny[a-z_]*button"[^>]*bounds="[^"]*"' | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')
  local trovato=1
  if [ -n "${y2:-}" ]; then adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2)); else trovato=0; fi
  sleep 20
  adb exec-out screencap -p > schermate/0-permesso.png
  registro schermate/0-permesso-logcat.txt
  for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do adb shell pm grant $APP android.permission.$p; done
  local volte
  volte=$(grep -c "chiedo il permesso di posizione" schermate/0-permesso-logcat.txt)
  if [ $trovato = 0 ] || [ "$volte" != 1 ] || ! grep -q "permesso di posizione: negato" schermate/0-permesso-logcat.txt; then
    echo "ERRORE: permesso chiesto $volte volte (tasto trovato: $trovato)"
    return 1
  fi
}

# Concessa solo la posizione approssimativa: l'app deve dirlo, e non chiudersi né richiedere all'infinito.
approssimativa() {
  if [ -n "${SOLO:-}" ] && ! echo "0b-approssimativa" | grep -qE "^($SOLO)$"; then return 0; fi
  adb shell am force-stop $APP
  adb shell pm revoke $APP android.permission.ACCESS_FINE_LOCATION
  adb shell pm clear-permission-flags $APP android.permission.ACCESS_FINE_LOCATION user-set user-fixed
  adb shell pm grant $APP android.permission.ACCESS_COARSE_LOCATION
  adb logcat -c
  adb shell am start -n $APP/.MainActivity
  sleep 15
  # Android propone di passare a quella precisa: si risponde di no.
  adb shell uiautomator dump /sdcard/finestra.xml
  read -r x1 y1 x2 y2 < <(adb shell cat /sdcard/finestra.xml | grep -oE 'permission_(deny|no_upgrade)[a-z_]*button"[^>]*bounds="[^"]*"' | head -1 | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')
  if [ -n "${y2:-}" ]; then adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2)); fi
  sleep 15
  adb exec-out screencap -p > schermate/0b-approssimativa.png
  registro schermate/0b-approssimativa-logcat.txt
  adb shell pm grant $APP android.permission.ACCESS_FINE_LOCATION
  if [ "$(grep -c "chiedo il permesso di posizione" schermate/0b-approssimativa-logcat.txt)" != 1 ] || ! grep -q "permesso di posizione: solo approssimativa" schermate/0b-approssimativa-logcat.txt; then
    echo "ERRORE: con la sola posizione approssimativa l'app non si comporta come deve"
    return 1
  fi
}

in_primo_piano() { adb shell dumpsys activity activities | grep -E "ResumedActivity" | grep -q "$APP"; }

# Dopo 5-menu: tocco "Licenze", l'ultima voce del menu (91 dp sopra il suo bordo, che sta 30 dp sopra i tre tasti alti 48).
# Deve aprirsi il testo, e il tasto indietro deve chiudere solo quello.
licenze() {
  if [ -n "${SOLO:-}" ] && ! echo "5-menu" | grep -qE "^($SOLO)$"; then return 0; fi
  local w h d
  read -r w h < <(adb shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+' | tr 'x' ' ')
  d=$(adb shell wm density | tail -1 | grep -oE '[0-9]+')
  adb logcat -c
  adb shell input tap $((w / 2)) $((h - 169 * d / 160))
  sleep 8
  adb exec-out screencap -p > schermate/5a-licenze.png
  registro schermate/5a-licenze-logcat.txt
  if ! in_primo_piano || ! grep -q "licenze aperte: [0-9]\{6,\}" schermate/5a-licenze-logcat.txt; then
    echo "ERRORE: la voce Licenze non si è aperta"
    return 1
  fi
  adb shell input keyevent BACK
  sleep 3
}

# Poi, con la simulazione in corso: il tasto indietro chiude il menu e non l'app; poi il telefono passa al tema
# scuro e il viaggio deve continuare senza ricominciare.
indietro_e_tema() {
  if [ -n "${SOLO:-}" ] && ! echo "5-menu" | grep -qE "^($SOLO)$"; then return 0; fi
  adb logcat -c
  adb shell input keyevent BACK
  sleep 3
  registro schermate/5b-indietro-logcat.txt
  adb exec-out screencap -p > schermate/5b-indietro.png
  if ! in_primo_piano || ! grep -q "menu chiuso con il tasto indietro" schermate/5b-indietro-logcat.txt; then
    echo "ERRORE: il tasto indietro non ha chiuso solo il menu"
    return 1
  fi
  adb logcat -c
  adb shell cmd uimode night yes
  sleep 25
  registro schermate/5c-tema-scuro-logcat.txt
  adb exec-out screencap -p > schermate/5c-tema-scuro.png
  adb shell cmd uimode night no
  local davanti=1
  in_primo_piano || davanti=0
  adb shell am force-stop $APP
  if [ $davanti = 0 ] || ! grep -q "tempi:" schermate/5c-tema-scuro-logcat.txt || grep -qE "simulazione (avviata|chiesta)" schermate/5c-tema-scuro-logcat.txt; then
    echo "ERRORE: il cambio di tema ha interrotto il viaggio"
    return 1
  fi
}
# Cambio di stile ad auto ferma (Asfalto, poi Neon), poi si esce con il tasto indietro e si riapre: lo stile resta quello scelto, il
# viaggio riparte e nel registro non c'è nessun errore dell'app o della mappa.
stile_e_uscita() {
  if [ -n "${SOLO:-}" ] && ! echo "6a-cambio-stile" | grep -qE "^($SOLO)$"; then return 0; fi
  PARTENZA=fissa APERTA=1 WAIT=260 WAIT_FOR="stile cambiato" REQUIRE="auto ferma a|stile cambiato: Neon" PAUSA=20 \
    shot_retry 6a-cambio-stile "--ez round false --ei style 0 --ei detail 1 --ez demo true --ez style_later true --ef trip 1500 --ef stop 1200" || return 1
  adb shell input keyevent BACK
  sleep 5
  if in_primo_piano; then echo "ERRORE: il tasto indietro non è uscito dall'app"; return 1; fi
  adb shell am start -n $APP/.MainActivity --ez demo true --ez diag true
  for t in $(seq 1 60); do
    [ "$(adb logcat -d | grep -c "simulazione avviata")" -ge 2 ] && break
    sleep 1
  done
  sleep 15
  adb exec-out screencap -p > schermate/6b-riaperta.png
  registro schermate/6b-riaperta-logcat.txt
  local davanti=1
  in_primo_piano || davanti=0
  adb shell am force-stop $APP
  if [ $davanti = 0 ] || ! grep -q "app chiusa" schermate/6b-riaperta-logcat.txt || [ "$(grep -c "simulazione avviata" schermate/6b-riaperta-logcat.txt)" -lt 2 ]; then
    echo "ERRORE: l'app non è uscita e ripartita come deve"
    return 1
  fi
  if grep -E " E (MinimapNav|Mbgl|AndroidRuntime)|it\.minimapnav.*(Fatal|ANR)" schermate/6b-riaperta-logcat.txt; then
    echo "ERRORE: errori nel registro dopo uscita e riapertura"
    return 1
  fi
}

# Senza rete e senza i riquadri letti dall'app: la mappa si vede (la tiene MapLibre), ma per la simulazione mancano le strade.
# Deve comparire l'avviso, e con la rete di nuovo accesa la simulazione deve partire da sola.
attesa_strade() {
  if [ -n "${SOLO:-}" ] && ! echo "6c-attesa-strade" | grep -qE "^($SOLO)$"; then return 0; fi
  adb shell am force-stop $APP
  adb root
  sleep 3
  adb wait-for-device
  adb shell rm -rf /data/data/$APP/cache/riquadri
  adb shell svc wifi disable
  adb shell svc data disable
  sleep 3
  gps_fermo
  adb logcat -c
  adb shell am start -n $APP/.MainActivity --ez round false --ei style 0 --ei detail 1 --ez demo true --ez diag true
  gps_fermo
  for t in $(seq 1 45); do
    adb logcat -d | grep -q "simulazione in attesa delle strade" && break
    sleep 1
  done
  sleep 2
  adb exec-out screencap -p > schermate/6c-attesa-strade.png
  adb shell svc wifi enable
  adb shell svc data enable
  for t in $(seq 1 60); do
    adb logcat -d | grep -q "simulazione avviata" && break
    sleep 1
  done
  registro schermate/6c-attesa-strade-logcat.txt
  adb shell am force-stop $APP
  if ! grep -q "simulazione in attesa delle strade" schermate/6c-attesa-strade-logcat.txt || ! grep -q "simulazione avviata" schermate/6c-attesa-strade-logcat.txt; then
    echo "ERRORE: l'avviso delle strade in arrivo o la partenza dopo l'attesa non ci sono"
    return 1
  fi
}
A="--ei style 0 --ei detail 1 --ez demo true"
ZAMBELETTI="svolta: RIGHT in Via Lodovico Zambeletti"
ARRIVO="bandierina d'arrivo nello spazio libero|auto ferma a"
# Giro breve: una schermata per ogni cosa che può rompersi, quasi tutte dall'alto.
# Auto ferma a 40 m dalla prima svolta: ferma, la linea non deve spuntare dietro la freccia. La pausa lunga dà
# il tempo di calcolare e disegnare le frecce dei sensi unici, che sull'emulatore sono lente.
WAIT=120 WAIT_FOR="auto ferma a" REQUIRE="svolta: [A-Z_]+ in |auto ferma a" PAUSA=35 shot_retry 1-svolta "--ez round false --ef trip 400 --ef stop 360 $A" || ok=1
# Stessa scena con una via dal nome lungo: il riquadro in alto deve contenerla tutta.
WAIT=120 WAIT_FOR="auto ferma a" REQUIRE="svolta: [A-Z_]+ in |auto ferma a" PAUSA=35 shot_retry 1f-via-lunga "--ez round false --ef trip 400 --ef stop 360 --es via Via_Giovanni_Pierluigi_da_Palestrina $A" || ok=1
# Due svolte vicine: deve comparire la riga "Poi". Aspetto che l'auto abbia finito la curva prima.
WAIT=200 WAIT_FOR="seconda svolta" REQUIRE="seconda svolta" PAUSA=12 shot_retry 1b-poi "--ez round false $A" || ok=1
# Frecce dei sensi unici, auto ferma 130 m dopo la partenza: dove una strada corta deve avere una freccia sola, e su strade
# chiare e scure. La pausa, ad auto ferma, lascia il tempo di calcolare e disegnare le ultime frecce.
for v in "1c-frecce 0" "1d-frecce-giorno 2" "1e-frecce-notturna 5"; do
  PARTENZA=fissa WAIT=200 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|frecce: [1-9]|$ZAMBELETTI" PAUSA=30 shot_retry "${v% *}" "--ez round false --ei style ${v#* } --ei detail 1 --ez demo true --ef trip 1500 --ef stop 1367" || ok=1
done
# Se il viaggio demo non parte nemmeno qui, le altre schermate non servono: mi fermo e risparmio mezz'ora di emulatore.
grep -q "simulazione avviata" schermate/1*-logcat.txt || [ -n "${SOLO:-}" ] || { echo "ERRORE: il viaggio demo non parte, mi fermo"; exit 1; }
# Arrivo con l'auto ferma: la bandierina deve stare esattamente in fondo alla linea.
WAIT=240 WAIT_FOR="auto ferma a" REQUIRE="$ARRIVO" PAUSA=6 shot_retry 3-arrivo-fermo "--ez round false --ef trip 400 --ef stop 90 $A" || ok=1
# Vista tonda: stessa scena ferma con lo sfondo trasparente, nero e in stile Giorno, con i numeri
# veri e, sullo sfondo nero, larghissimi (1.204 km, 12 h 40); poi due svolte vicine in movimento.
F="--ez round true --ei detail 1 --ez demo true --ef trip 1500 --ef stop 1367"
for v in "4-tonda 0 false 0 0" "4b-tonda-nero 0 true 1204000 45600" "4c-tonda-giorno 2 false 0 0"; do
  set -- $v
  PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|$ZAMBELETTI" PAUSA=30 shot_retry "$1" "$F --ei style $2 --ez nero $3 --ef resta_m $4 --ef resta_s $5" || ok=1
done
# La stessa con le barre colorate ai lati, da confrontare con 4-tonda.
PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|$ZAMBELETTI|semafori: [0-9]+ sul percorso, [1-9]" PAUSA=30 shot_retry 4h-tonda-barre "$F --ei style 0 --ez barre true" || ok=1
# In movimento, a circa 200 m dalla prima: la mappa si è già adattata e le svolte sono in vista.
WAIT=260 WAIT_FOR="due svolte vicine" REQUIRE="due svolte vicine" PAUSA=1 shot_retry 4d-tonda-poi "--ez round true $A" || ok=1
# Ultimo tratto dritto, a 175 m dalla meta: la bandierina deve già vedersi (prima compariva solo negli ultimi 120 m).
WAIT=240 WAIT_FOR="auto ferma a" REQUIRE="$ARRIVO" PAUSA=12 shot_retry 4g-tonda-arrivo "--ez round true --ef trip 400 --ef stop 175 $A" || ok=1
# Le stesse due svolte con l'auto ferma a circa 250 e 120 m dalla prima: devono vedersi tutte e due.
for v in "4e-tonda-poi-250 1317" "4f-tonda-poi-120 1187"; do
  set -- $v
  PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|$ZAMBELETTI" PAUSA=20 \
    shot_retry "$1" "--ez round true --ei detail 1 --ei style 0 --ez demo true --ef trip 1500 --ef stop $2" || ok=1
done
# Auto ferma a 30 m dalla svolta di Via Zambeletti, telefono e tonda, e sul telefono poco prima del semaforo del percorso.
for v in "1a-zambeletti-ferma false 1097" "4j-zambeletti-ferma-tonda true 1097" "1g-semaforo false 930"; do
  set -- $v
  PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|$ZAMBELETTI" PAUSA=25 \
    shot_retry "$1" "--ez round $2 --ei detail 1 --ei style 0 --ez demo true --ef trip 1500 --ef stop $3" || ok=1
done
# Un paese: strade strette, niente isolati regolari.
for v in "7a-paese false 7" "7b-paese-tonda true 1"; do
  set -- $v
  POSTO="9.8700 45.3995" PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a" PAUSA=25 \
    shot_retry "$1" "--ez round $2 --ei detail 1 --ei style $3 --ez demo true --ef trip 800 --ef stop 500" || ok=1
done
stile_e_uscita || ok=1
attesa_strade || ok=1
APERTA=1 shot_retry 5-menu "--ez round false --ez menu true $A" && licenze && indietro_e_tema || ok=1
# Le prove del permesso stanno qui e non all'inizio: appena acceso, l'emulatore è così carico che la prima mappa può
# metterci 10 secondi e Android chiude l'app mentre la domanda è aperta.
permesso || ok=1
approssimativa || ok=1
# Viaggio completo: deve allungarsi da solo e arrivare in fondo. Il primo percorso trovato può superare i 2 km:
# il viaggio chiesto è più lungo, altrimenti non avrebbe bisogno di allungarsi.
WAIT=700 PAUSA=1 WAIT_FOR="simulazione arrivata" REQUIRE="simulazione allungata|simulazione arrivata" shot_retry 10-viaggio-completo "--ez round false --ef trip 2700 $A" || ok=1
if [ -n "${COMPLETA:-}" ]; then
  # Giro completo, prima di pubblicare: tutte le opzioni e gli altri stili.
  shot_retry 2-tutto-acceso "--ez round false --ei style 0 --ei detail 1 --es options all --ez demo true" || ok=1
  shot_retry 2b-strade-secondarie "--ez round false --ei style 0 --ei detail 1 --es options BUILDINGS,LIGHTS,MINOR_ROADS,GREEN --ez demo true" || ok=1
  shot_retry 2c-senza-verde "--ez round false --ei style 0 --ei detail 1 --es options BUILDINGS,LIGHTS,MINOR_ROADS --ez demo true" || ok=1
  shot_retry 3-pannello-opzioni "--ez round false --ei style 0 --ei detail 1 --ez panel true --ez demo true" || ok=1
  REQUIRE="conteggio:.*cartelli=[1-9]" shot_retry 6-prova-cartelli "--ez round false --ei style 0 --ei detail 1 --es options SHIELDS --ef radius 6000 --ez demo true" || ok=1
  # 450 metri: con la mappa più larga i parcheggi sono spenti apposta (MapStyle.PARKING_MIN_ZOOM).
  REQUIRE="conteggio:.*scritte-vie=[1-9]|conteggio:.*poi-parking=[1-9]" shot_retry 7-prova-nomi-icone "--ez round false --ei style 0 --ei detail 1 --es options BUILDINGS,ONEWAY,FUEL,PARKING,NAMES --ef radius 450 --ez demo true" || ok=1
  WAIT=40 WAIT_FOR="opzioni confermate" REQUIRE="opzione cambiata: NAMES|opzioni confermate" shot_retry 9-cambio-opzione "--ez round false --ei style 1 --ei detail 1 --es toggle_later NAMES --ez demo true" || ok=1
  # Palazzi spenti, altezza dei palazzi e percorso in risalto, tutti nello stesso punto di 1c per poterli confrontare.
  # Nome, stile, tonda, opzioni.
  for v in "8a-palazzi-spenti 0 false ONEWAY,BRIDGES" "8b-altezze 0 false BUILDINGS,HEIGHTS,ONEWAY,BRIDGES" \
    "8c-altezze-giorno 2 false BUILDINGS,HEIGHTS,ONEWAY,BRIDGES" "8d-altezze-tonda 0 true BUILDINGS,HEIGHTS,ONEWAY,BRIDGES" \
    "8e-risalto 0 false FOCUS,BUILDINGS,ONEWAY,BRIDGES" "8f-risalto-giorno 2 false FOCUS,BUILDINGS,ONEWAY,BRIDGES" \
    "8g-risalto-tonda 0 true FOCUS,BUILDINGS,ONEWAY,BRIDGES" "8h-risalto-tonda-giorno 2 true FOCUS,BUILDINGS,ONEWAY,BRIDGES" \
    "8i-risalto-icone 0 false FOCUS,BUILDINGS,ONEWAY,BRIDGES,FUEL,PARKING"; do
    set -- $v
    risalto=; case "$4" in *FOCUS*) risalto="|percorso in risalto: acceso";; esac
    PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" REQUIRE="auto ferma a|$ZAMBELETTI$risalto" PAUSA=20 shot_retry "$1" \
      "--ez round $3 --ei style $2 --ei detail 1 --es options $4 --ez demo true --ef trip 1500 --ef stop 1367" || ok=1
  done
  # Il pannello dice quando un interruttore acceso per ora non cambia niente: risalto senza percorso, palazzi con "Minimo".
  SENZA_VIAGGIO=1 WAIT=5 shot_retry 8m-pannello-avvisi "--ez round false --ei style 0 --ei detail 0 --es options FOCUS,BUILDINGS,ONEWAY,BRIDGES --ez panel true" || ok=1
fi
# Vista inclinata, non ancora nel menu: solo se chiesta per nome in SOLO, così gli altri giri non la pagano. Per averle
# tutte: "i.*|vulkan" (senza la parola "vulkan" il giro non compila l'altra APK e le ultime due scene falliscono).
# Via Vittor Pisani, auto ferma dove un palazzo copre un pezzo di percorso. Con "-vulkan" nel nome si usa l'altra APK: lì l'emulatore disegna
# giusti anche semafori e nomi. Dieci secondi dopo la fermata si spegne il verde: semafori e strade devono restare.
# Le opzioni sono scritte qui perché la prima scena ne spegne una, e l'app se lo ricorda.
OPZIONI=BUILDINGS,LIGHTS,MINOR_ROADS,GREEN,ONEWAY,BRIDGES
inclinata() {
  local nome="$1" extra="$2"
  if [ -z "${SOLO:-}" ] || ! echo "$nome" | grep -qE "^($SOLO)$"; then return 0; fi
  case "$nome" in *-vulkan) adb install -r app-vulkan.apk || return 1;; esac
  POSTO="${POSTO:-9.2020 45.4815}" PARTENZA=fissa WAIT=260 WAIT_FOR="auto ferma a" PAUSA=${PAUSA:-35} \
    REQUIRE="auto ferma a|vista: inclinata|inclinazione vera: 60|forme: [1-9]${CERCA:-}" shot_retry "$nome" "--ei detail 1 --es options $OPZIONI --ez demo true --ef trip 1500 --ef stop 1260 $extra" || return 1
  if grep -E "(forme|foschia|segni|quadrato) saltat|giro saltato|Mbgl.*(line string|ERROR)" "schermate/$nome-logcat.txt"; then
    echo "ERRORE: errori nel disegno della vista inclinata ($nome)"
    return 1
  fi
  grep "forme:" "schermate/$nome-logcat.txt" | tail -1
}
CERCA="|opzione cambiata: GREEN" inclinata i1-telefono-notte "--ez round false --ei inclinata 1 --es toggle_later GREEN" || ok=1
inclinata i2-tonda-giorno "--ez round true --ei inclinata 2" || ok=1
# Un paese, poi si esce e si riapre: deve tornare la vista inclinata, in movimento.
POSTO="9.8700 45.3995" APERTA=1 inclinata i3-paese-tonda-notte "--ez round true --ei inclinata 1" || ok=1
if echo "i3-paese-tonda-notte" | grep -qE "^(${SOLO:-nessuna})$"; then
  adb shell input keyevent BACK
  sleep 5
  adb logcat -c
  adb shell am start -n $APP/.MainActivity --ez demo true --ez diag true --ez round false --es options $OPZIONI --ei inclinata 2
  for t in $(seq 1 90); do adb logcat -d | grep -q "vista: inclinata" && break; sleep 1; done
  sleep 25
  adb exec-out screencap -p > schermate/i4-riaperta-giorno.png
  registro schermate/i4-riaperta-giorno-logcat.txt
  adb shell am force-stop $APP
  grep "tempi:" schermate/i4-riaperta-giorno-logcat.txt | tail -3
  if ! grep -q "vista: inclinata" schermate/i4-riaperta-giorno-logcat.txt || grep -qE "$CADUTA| E (MinimapNav|Mbgl|AndroidRuntime)" schermate/i4-riaperta-giorno-logcat.txt; then
    echo "ERRORE: la vista inclinata non è tornata come deve dopo la riapertura"
    ok=1
  fi
fi
inclinata i5-telefono-giorno-vulkan "--ez round false --ei inclinata 2" || ok=1
inclinata i6-tonda-notte-vulkan "--ez round true --ei inclinata 1" || ok=1
# Un errore nel disegno delle strade non chiude l'app e resta solo nel registro: qui la prova deve diventare rossa lo stesso.
if grep -l "disegno strade saltato" schermate/*-logcat.txt; then echo "ERRORE: disegno delle strade saltato"; ok=1; fi
exit $ok
