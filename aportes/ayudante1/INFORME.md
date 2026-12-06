# Informe de entrega — relé Acompañante (Ayudante1)

Fecha: 3 de diciembre de 2026, ~16:06 Europe/Madrid (UTC+1)  
Ruta: `/workspace/acompanante/aportes/ayudante1/`  
**No se ha desplegado nada ni se ha tocado poli0.**

## Qué se ha construido

Un relé HTTPS ligero (Python 3, solo biblioteca estándar + SQLite) que implementa el canal app ↔ bot según el protocolo oficial `acompanante.v1`.

- La app hace `POST /v1/eventos` (token por dispositivo) y recibe el sobre de acciones **en la misma respuesta** (timeouts 8 s / 15 s del §5.1).
- El bot, si no tiene webhook, recoge el evento con long poll `GET /v1/bot/pendientes` y publica `POST /v1/bot/respuestas`.
- Alternativa: `RELAY_BOT_URL` convierte el relé en un reenvío transparente al webhook del bot.
- Alta y revocación de dispositivos; el token se guarda con SHA-256 y se compara en tiempo constante.
- Idempotencia de transporte (24 h): misma clave y cuerpo → misma respuesta; conflicto → 409.
- TLS directo (cert configurable) o HTTP detrás de un proxy inverso; las pruebas usan un certificado autofirmado.
- Los eventos con ubicación no se persisten: solo viven en memoria mientras la petición está en vuelo. Los logs no escriben payloads ni coordenadas.

## Protocolo

Al empezar, `aportes/acompanante/` tenía la estructura de carpetas vacía. En cuanto Acompañante publicó `PROTOCOLO.md`, esquemas y ejemplos, el prototipo se alineó a ese contrato (no se mantiene el formato provisional anterior).

Documentación del relé: `README.md` e `INTERFAZ-RELE.md`.  
Contrato de mensajes: `/workspace/acompanante/aportes/acompanante/PROTOCOLO.md`.

## Pruebas

Comando: `python3 test_relay.py -v` (o `./scripts/run-tests.sh`).

**9/9 OK** en 2,3 s (3 de diciembre de 2026, ~16:05 Europe/Madrid):

- health sin auth
- rechazo de token de bot inválido
- rechazo de petición de evento sin token
- alta de dispositivo, rechazo de token inválido y de token **revocado**
- ida y vuelta evento → acción (ejemplo oficial `geofence_entrada` → `preguntar_por_voz`), más idempotencia y 409
- protocolo desconocido → 422
- `id_dispositivo` ajeno al token → 403
- modo reenvío transparente (`RELAY_BOT_URL`)
- medición de RAM en un proceso aislado

## RAM en reposo

Proceso aislado, HTTPS, sin clientes:

`VmRSS=28544 KiB (27.88 MiB)`

Detalle en `RAM.txt`. La unidad systemd de ejemplo pone `MemoryMax=64M`.

## Notas para Byte

Unidad de ejemplo **sin instalar**: `deploy/acompanante-relay.service`. Variables: `env.example`.

Recomendado en poli0: escuchar en `127.0.0.1` y terminar TLS en el proxy que ya exista. Si el bot no expone HTTP, dejar `RELAY_BOT_URL` vacío y que haga long poll (con uno siempre a la espera, porque la app solo aguarda 8–15 s).

Guardar `RELAY_BOT_TOKEN` y el token de dispositivo en el gestor de contraseñas de Google de Sebas, no en el baúl de Grok Bot ni en este directorio.

## Supuestos y dudas abiertas

1. El aprovisionamiento del token lo deja el protocolo a Byte y Lumi. Este prototipo propone `POST`/`DELETE /v1/dispositivos` autenticados con el token del bot. Se puede cambiar sin tocar el frente `/v1/eventos`.
2. En modo bandeja, el bot debe mantener un long poll casi permanente; si no, las peticiones de la app caducan en 8–15 s (504 reintentable).
3. El relé valida el sobre, no el esquema interno de cada `tipo_evento` / `tipo_accion` (el bot es quien interpreta). Así se admiten campos extra del §11.
4. Idempotencia de transporte compara el hash del JSON crudo recibido, no un canónico: un reintento debe repetir el mismo cuerpo, como indica el protocolo.
5. No se ha coordinado aún con un proceso real del bot Acompañante en poli0 (eso lo integra Byte).

## Ficheros principales

`relay.py`, `test_relay.py`, `README.md`, `INTERFAZ-RELE.md`, `env.example`, `scripts/`, `deploy/acompanante-relay.service`, `RAM.txt`.
