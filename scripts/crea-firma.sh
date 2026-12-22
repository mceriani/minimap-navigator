#!/usr/bin/env bash
# Crea app/firma.p12, chiusa con la password in FIRMA_PASSWORD, e app/firma-sha256.txt con la sua impronta.
set -euo pipefail
cd "$(dirname "$0")/.."
FILE=app/firma.p12
# Cambiare chiave vuol dire disinstallare l'app dal telefono: non deve succedere per sbaglio.
[ ! -e $FILE ] || { echo "La chiave c'è già: non la sostituisco"; exit 1; }
# Il file sarà pubblico: a difenderlo è solo la password.
[[ "${FIRMA_PASSWORD:-}" =~ ^[A-Za-z0-9]{30,}$ ]] || {
  echo "FIRMA_PASSWORD deve avere almeno 30 caratteri, solo lettere e numeri, senza spazi"
  exit 1
}
[ "$(printf '%s' "$FIRMA_PASSWORD" | fold -w1 | sort -u | wc -l)" -ge 15 ] || { echo "FIRMA_PASSWORD è troppo ripetitiva: deve essere a caso"; exit 1; }
# La password passa dall'ambiente, così non compare tra i processi né nei registri. 1.000.000 di giri rallentano chi prova a indovinarla.
keytool -J-Dkeystore.pkcs12.keyPbeIterationCount=1000000 -J-Dkeystore.pkcs12.certPbeIterationCount=1000000 \
  -J-Dkeystore.pkcs12.macIterationCount=1000000 \
  -genkeypair -storetype PKCS12 -keystore $FILE -storepass:env FIRMA_PASSWORD -keypass:env FIRMA_PASSWORD \
  -alias minimap -keyalg RSA -keysize 4096 -sigalg SHA256withRSA -validity 18250 -dname "CN=Minimap Navigator"
# Il file deve riaprirsi con quella password ed essere davvero protetto così: tre volte 1.000.000 di giri (MAC, chiave, certificato).
protezione=$(openssl pkcs12 -in $FILE -info -noout -passin env:FIRMA_PASSWORD 2>&1)
[ "$(grep -c "Iteration 1000000" <<< "$protezione")" = 3 ] && [ "$(grep -c "AES-256-CBC" <<< "$protezione")" = 2 ] || {
  echo "La chiave non è protetta come deve"
  exit 1
}
keytool -exportcert -keystore $FILE -storepass:env FIRMA_PASSWORD -alias minimap | sha256sum | cut -d' ' -f1 > app/firma-sha256.txt
echo "Impronta: $(cat app/firma-sha256.txt)"
