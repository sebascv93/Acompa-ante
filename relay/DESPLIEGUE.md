# Relé Acompañante: despliegue en poli0 (NO hecho; solo Byte, con el visto bueno de Sebas)

Estado: el relé se despliega en poli0 con el visto bueno de Sebas (3 dic 2026) y la revisión de Lumi sin hallazgos Alta. Pruebas locales actualizadas (M4/M5).
Protocolo: acompanante.v1, documento 1.1.1 (`aportes/acompanante/`). Solo stdlib de Python 3.11+ (probado con 3.13). ~28 MiB en reposo; unidad con MemoryMax=64M.

## Ficheros que van a poli0
| Origen | Destino |
|---|---|
| `relay/relay.py`, `relay/esquemas_v1.json` | `/opt/acompanante-relay/` |
| `relay/deploy/acompanante-relay.service` | `/etc/systemd/system/` |
| `relay/deploy/acompanante-relay.env.example` | `/etc/acompanante-relay.env` (chmod 600, con valores reales) |
| `relay/deploy/Caddyfile.snippet` | dentro del bloque `35-209-151-232.sslip.io` ya existente |

`esquemas_v1.json` se regenera con `python3 gen_esquemas.py` si Acompañante cambia los esquemas (y sube `VERSION_DOC` en `relay.py`).

## Pasos (cuando Sebas lo apruebe)
1. Usuario y datos: `useradd -r acompanante; install -d -o acompanante -m 700 /var/lib/acompanante-relay /opt/acompanante-relay`.
2. Copiar los ficheros; `python3 relay.py --gen-bot-token | sudo tee /etc/acompanante-relay.bot-token` (chmod 600, dueño `acompanante`). **El token de bot se entrega a Acompañante por un canal seguro, nunca por chat.**
3. Rellenar `/etc/acompanante-relay.env` (`RELAY_BOT_URL` y `RELAY_BOT_URL_TOKEN` cuando exista la rutina del bot).
4. Añadir el snippet a Caddy y `caddy reload`. La app firma `/acompanante/v1/...`; el relé acepta la ruta con o sin prefijo y firma siempre con él.
5. `systemctl daemon-reload && systemctl enable --now acompanante-relay`; comprobar `curl https://35-209-151-232.sslip.io/acompanante/v1/salud` → `{"ok": true}`.
6. Emparejar: el bot llama `POST /v1/emparejar/solicitar` (o, de emergencia, `python3 relay.py --nuevo-codigo` en poli0) y Sebas escribe el código de 6 dígitos en Ajustes de la app.
7. Parar el modelo cargado en poli0 si no se usa (`/model/stop`): va justo de RAM.

## Qué hace y qué no
- Rutas: `POST /v1/eventos`(202), `GET /v1/acciones?desde=&timeout=`(≤25 s), `POST /v1/acciones/ack`, `POST /v1/acciones`(bot), `POST /v1/emparejar`, `POST /v1/emparejar/solicitar`(bot), `POST /v1/dispositivos/{id}/revocar`(bot), `GET /v1/salud`, `GET /v1/bot/pendientes`(bot; recuperación si el webhook falló, extra al contrato).
- Firma HMAC-SHA256 (clave = token) sobre `acompanante.v1\nMETHOD\nruta_pública[?query]\nts\nnonce\nsha256(cuerpo)`; ±5 min; nonce 10 min; idempotencia 24 h (409 si cambia el cuerpo).
- Lista blanca por esquemas cerrados; rechaza `lat/lon/ubicacion…` y cualquier propiedad de más. `voice_answer` solo con pregunta abierta (90 s).
- Borrado: evento al entregarlo por webhook (3 reintentos 5 s/30 s/120 s; si falla queda para `/v1/bot/pendientes`), acción al ack o a 7 días. Logs sin cuerpos, tokens ni query.
- Frenos: por token (120/min), por IP (300/min), fallos de auth por IP (30/10 min), emparejar (5/10 min por IP, 20 global). 429 con `Retry-After`.

## Token de bot y webhook (canal seguro)
El token de bot está en `/workspace/acompanante/secretos/TOKEN-BOT-ACOMPANANTE.txt` (dir 700, fichero 600). Se copia a `/etc/acompanante-relay.bot-token` en el despliegue. **Nunca en un chat.**
Cuando Acompañante escriba `RELAY_BOT_URL` y `RELAY_BOT_URL_TOKEN` en `/workspace/acompanante/secretos/WEBHOOK-ACOMPANANTE.txt`, ejecutar:
`/workspace/acompanante/relay/cargar-webhook.sh`
Eso actualiza `/etc/acompanante-relay.env` en poli0 y reinicia el relé (exige HTTPS).

`GET /v1/bot/pendientes` **no borra**. Confirmar con `POST /v1/bot/pendientes/ack` `{ "ids": [...] }`.

HSTS (`max-age=31536000; includeSubDomains`) va en el bloque del sitio de Caddy.
