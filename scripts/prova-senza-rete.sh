#!/usr/bin/env bash
# La mappa sul telefono, sull'emulatore: prima il motore vero e gli aggiornamenti (app/src/androidTest), poi l'app intera senza rete.
# $1 = la cartella preparata da scripts/mappa/liguria-di-prova.sh.
set -x
mkdir -p schermate
adb shell settings put secure location_mode 3
adb shell settings put global hide_error_dialogs 1 || true
adb logcat -G 16M
python3 -m http.server 8004 --directory "$1" > /dev/null 2>&1 & SERVER=$!
./gradlew --no-daemon connectedDebugAndroidTest; ok=$?
adb logcat -d -v time | grep -E " I/Prova|valhalla|AndroidRuntime|DEBUG" | tail -300 | tee schermate/motore.txt
kill $SERVER; sleep 1
adb install -r app/build/outputs/apk/release/app-release.apk
python3 scripts/prova-senza-rete.py "$1" || ok=1
exit $ok
