#!/bin/sh
# Certificado autofirmado para pruebas locales (no usar en internet).
set -eu
DIR="${1:-$(cd "$(dirname "$0")/.." && pwd)/certs}"
mkdir -p "$DIR"
openssl req -x509 -newkey rsa:2048   -keyout "$DIR/key.pem"   -out "$DIR/cert.pem"   -days 30 -nodes   -subj "/CN=localhost"
chmod 600 "$DIR/key.pem"
echo "Certificado: $DIR/cert.pem"
echo "Clave:       $DIR/key.pem"
