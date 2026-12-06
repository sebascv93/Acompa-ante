#!/bin/bash
# Carga RELAY_BOT_URL y RELAY_BOT_URL_TOKEN desde el fichero de secretos en /etc/acompanante-relay.env
# de poli0 y reinicia el relé. No imprime los valores.
# Uso (desde la box, cuando Acompañante haya escrito el fichero):
#   /workspace/acompanante/relay/cargar-webhook.sh
set -euo pipefail
SRC="${1:-/workspace/acompanante/secretos/WEBHOOK-ACOMPANANTE.txt}"
HOST="${POLI0_HOST:-byte@35.209.151.232}"
KEY="${POLI0_KEY:-$HOME/.ssh/poli0_byte}"
if [ ! -s "$SRC" ]; then
  echo "El fichero $SRC está vacío. Acompañante debe escribir ahí RELAY_BOT_URL y RELAY_BOT_URL_TOKEN (una por línea, formato ENV)." >&2
  exit 1
fi
# Solo acepta esas dos claves y URL https (o http en loopback).
if ! python3 - "$SRC" << 'PY'
import sys,re
from urllib.parse import urlsplit
url=token=None
for line in open(sys.argv[1]):
    line=line.strip()
    if not line or line.startswith("#"): continue
    if "=" not in line: sys.exit("línea no válida")
    k,v=line.split("=",1); k,v=k.strip(),v.strip().strip("'\"")
    if k=="RELAY_BOT_URL": url=v
    elif k=="RELAY_BOT_URL_TOKEN": token=v
    else: sys.exit(f"clave no permitida: {k}")
if not url or not token: sys.exit("faltan RELAY_BOT_URL o RELAY_BOT_URL_TOKEN")
p=urlsplit(url); host=(p.hostname or "").lower()
ok = p.scheme=="https" or (p.scheme=="http" and host in ("127.0.0.1","localhost","::1"))
if not ok: sys.exit("RELAY_BOT_URL debe ser HTTPS (o HTTP en loopback)")
if len(token)<8: sys.exit("RELAY_BOT_URL_TOKEN demasiado corto")
PY
then
  exit 1
fi
# Copia segura y recarga. El remoto no hace echo de los valores.
scp -i "$KEY" -o StrictHostKeyChecking=accept-new -q "$SRC" "$HOST:/tmp/acompanante-webhook.env"
ssh -i "$KEY" -o StrictHostKeyChecking=accept-new "$HOST" 'sudo bash -s' << 'REMOTE'
set -euo pipefail
umask 077
ENV=/etc/acompanante-relay.env
SRC=/tmp/acompanante-webhook.env
test -s "$SRC"
python3 - "$ENV" "$SRC" << 'PY'
import sys,os,tempfile
env,src=sys.argv[1],sys.argv[2]
vals={}
for line in open(src):
    line=line.strip()
    if not line or line.startswith("#") or "=" not in line: continue
    k,v=line.split("=",1); vals[k.strip()]=v.strip().strip("'\"")
lines=[]
seen=set()
if os.path.exists(env):
    for line in open(env):
        k=line.split("=",1)[0].strip()
        if k in vals:
            lines.append(f"{k}={vals[k]}\n"); seen.add(k)
        else:
            lines.append(line)
for k,v in vals.items():
    if k not in seen: lines.append(f"{k}={v}\n")
fd,tmp=tempfile.mkstemp(dir="/etc",prefix="acompanante-relay.env.")
os.write(fd,"".join(lines).encode()); os.close(fd)
os.chmod(tmp,0o600)
os.rename(tmp,env)
PY
chown root:acompanante "$ENV"
chmod 640 "$ENV"
rm -f "$SRC"
systemctl restart acompanante-relay
systemctl is-active acompanante-relay
# no volcar el env
REMOTE
echo "Webhook cargado y relé reiniciado. Comprueba: curl -sS https://35-209-151-232.sslip.io/acompanante/v1/salud"
