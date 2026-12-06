# Relé Acompañante — prototipo de Ayudante1

Canal HTTPS ligero entre la app Android **Acompañante** y el bot **Acompañante**.

Entrega: `/workspace/acompanante/aportes/ayudante1/`  
**No está desplegado ni se ha tocado poli0.** Eso lo integra Byte.

Protocolo de mensajes: el oficial de Acompañante,
[`/workspace/acompanante/aportes/acompanante/PROTOCOLO.md`](/workspace/acompanante/aportes/acompanante/PROTOCOLO.md)
(`acompanante.v1`). La interfaz propia del relé hacia el bot (bandeja) está en `INTERFAZ-RELE.md`.

## Qué es

Un proceso Python (solo biblioteca estándar + SQLite) que:

1. Recibe `POST /v1/eventos` de la app (token por dispositivo) y **devuelve las acciones en la misma respuesta**, como exige el protocolo (§2: petición-respuesta síncrona, timeouts de 8 s / 15 s).
2. Hace llegar ese evento al bot de dos formas (Byte elige una):
   - **Bandeja** (por defecto, si no hay `RELAY_BOT_URL`): el bot recoge el evento con long poll `GET /v1/bot/pendientes` y publica el sobre de acciones en `POST /v1/bot/respuestas`. Sirve cuando el bot no tiene una URL pública.
   - **Reenvío** (`RELAY_BOT_URL` definido): relé transparente; reenvía cabeceras y cuerpo al webhook del bot (`{RELAY_BOT_URL}/v1/eventos`) y devuelve su respuesta.
3. Autentica un **token por dispositivo** (alta y revocación; hash SHA-256; comparación en tiempo constante) y un **token de bot**.
4. Deduplica a nivel de transporte por `id_idempotencia` (24 h): misma clave y mismo cuerpo → misma respuesta; misma clave y cuerpo distinto → 409.

El relé **no** interpreta tareas ni el interior de `cuerpo` (salvo `tipo_evento` para elegir el timeout y para el log, sin coordenadas).

Pensado para poli0 (1 GB de RAM, justo). Sin frameworks, sin dependencias pip. RAM en reposo medida: ver `RAM.txt`.

## Arranque local (pruebas)

Requisitos: Python 3.10+ y `openssl` (solo para el certificado de prueba).

```bash
cd /workspace/acompanante/aportes/ayudante1
./scripts/gen-cert.sh
export RELAY_BOT_TOKEN="$(python3 relay.py --gen-bot-token)"
export RELAY_TLS=1
export RELAY_TLS_CERT="$PWD/certs/cert.pem"
export RELAY_TLS_KEY="$PWD/certs/key.pem"
export RELAY_HOST=127.0.0.1
export RELAY_PORT=8443
export RELAY_DATA_DIR="$PWD/data"
python3 relay.py
```

Comprobar: `curl -k https://127.0.0.1:8443/health`

Pruebas automatizadas (auth, token inválido/revocado, ida y vuelta con ejemplos oficiales, reenvío, RAM):

```bash
./scripts/run-tests.sh
# o: python3 test_relay.py -v
```

Las pruebas levantan su propio servidor HTTPS con un cert autofirmado temporal; no hace falta arrancar `relay.py` a mano.

## Variables de configuración

| Variable | Por defecto | Significado |
|---|---|---|
| `RELAY_HOST` | `127.0.0.1` | Dirección de escucha. En poli0, dejar loopback si hay proxy inverso. |
| `RELAY_PORT` | `8443` | Puerto. |
| `RELAY_DATA_DIR` | `./data` | Donde se escribe `relay.db` (dispositivos + caché de idempotencia). |
| `RELAY_BOT_TOKEN` | (obligatorio) | Secreto del bot. Generar con `python3 relay.py --gen-bot-token`. |
| `RELAY_BOT_TOKEN_FILE` | — | Alternativa: fichero de una línea con el token. |
| `RELAY_BOT_URL` | (vacío) | Si se define, modo reenvío hacia ese origen (se añade `/v1/eventos`). Vacío = modo bandeja. |
| `RELAY_FORWARD_AUTH` | `1` | En modo reenvío, reenviar también `Authorization` del dispositivo. La URL del bot debe ser de confianza (p. ej. localhost). |
| `RELAY_TLS` | auto | `1`/`0`. Si no se indica, se activa cuando hay cert y clave. |
| `RELAY_TLS_CERT` | — | Certificado PEM (TLS directo). |
| `RELAY_TLS_KEY` | — | Clave PEM. |
| `RELAY_TIMEOUT_INTERACTIVO` | `8` | Segundos que la app espera en eventos interactivos (máx. 12, §5.1). |
| `RELAY_TIMEOUT_NORMAL` | `15` | Segundos para el resto de eventos. |
| `RELAY_LONGPOLL_SEC` | `25` | Timeout por defecto del long poll del bot (máx. 60). |
| `RELAY_MAX_BODY` | `65536` | Tamaño máximo del JSON de entrada, en bytes. |
| `RELAY_LOG_LEVEL` | `INFO` | Nivel de log. Los logs no incluyen payloads ni coordenadas. |

Plantilla: `env.example`.

## Endpoints

Autenticación: cabecera `Authorization: Bearer <token>`.

Cabeceras de la app (protocolo oficial):

- `X-Acompanante-Device-Id: dev_...`
- `X-Acompanante-Protocolo: acompanante.v1`
- `X-Acompanante-Idempotency-Key: <id_idempotencia>` (debe coincidir con el sobre)

### Frente a la app (contrato oficial)

| Método | Ruta | Auth | Descripción |
|---|---|---|---|
| `GET` | `/health` o `/v1/health` | no | Liveness. `{"ok": true, "protocolo": "acompanante.v1", "modo": "bandeja\|reenvio"}`. |
| `POST` | `/v1/eventos` | dispositivo | Publica un sobre `tipo: evento` y espera el sobre `tipo: acciones` (o `error`). 200 / 4xx / 504. |

Alias admitido: `/v1/events` → igual que `/v1/eventos`.

### Alta de dispositivos (propuesta de Ayudante1; el protocolo lo deja a Byte/Lumi)

| Método | Ruta | Auth | Descripción |
|---|---|---|---|
| `POST` | `/v1/dispositivos` | bot | Alta. Cuerpo: `{"id_dispositivo": "dev_...", "etiqueta": "opcional"}`. 201 con `token` **una sola vez**. |
| `GET` | `/v1/dispositivos` | bot | Lista (sin tokens). |
| `DELETE` | `/v1/dispositivos/{id}` | bot | Revoca el token. Las peticiones posteriores de la app reciben 401 (igual que un token inválido). |

### Frente al bot, modo bandeja (ver `INTERFAZ-RELE.md`)

| Método | Ruta | Auth | Descripción |
|---|---|---|---|
| `GET` | `/v1/bot/pendientes?timeout=25` | bot | Long poll. `{"pendiente": {...}}` o `{"pendiente": null}`. |
| `POST` | `/v1/bot/respuestas` | bot | Publica el sobre de acciones para un `id_mensaje` en vuelo. 202. |

## Formato de mensajes

El de Acompañante (`acompanante.v1`). Esquemas y ejemplos en
`/workspace/acompanante/aportes/acompanante/`. El relé valida el **sobre**
(`protocolo`, `tipo`, `id_mensaje`, `id_idempotencia`, `id_dispositivo`, `cuerpo`)
y no exige un esquema concreto del interior, para no adelantarse a campos extra.

Los errores HTTP 4xx/5xx del relé usan un sobre `tipo: "error"` según `schemas/error.schema.json`.

## Notas para Byte (integración en poli0)

- No hay que instalar paquetes Python. Sirve el `python3` del sistema (3.10 o superior).
- Unidad de ejemplo, **sin instalar**: `deploy/acompanante-relay.service`. Copia de configuración: `env.example`.
- Recomendado: dejar el relé en `127.0.0.1` y terminar HTTPS en el proxy inverso que ya haya en poli0 (Caddy/nginx + Let's Encrypt). En ese caso `RELAY_TLS=0`. El relé también puede hacer TLS directo con `RELAY_TLS_CERT` / `RELAY_TLS_KEY`.
- El certificado autofirmado de `scripts/gen-cert.sh` es solo para pruebas locales, no para internet.
- Guardar `RELAY_BOT_TOKEN` y el token de cada dispositivo en el **gestor de contraseñas de Google** de Sebas, y en un fichero `chmod 600` en poli0. No dejar secretos en el baúl de Grok Bot ni en este directorio.
- `MemoryMax=64M` en la unidad es un techo holgado: la RAM en reposo medida está en `RAM.txt` (tras `./scripts/run-tests.sh`).
- Permisos de `/var/lib/acompanante-relay`: solo el usuario del servicio. El SQLite guarda dispositivos (hash del token) y respuestas de idempotencia (24 h), no una cola permanente de eventos con ubicación: esos cuerpos viven en memoria solo mientras la petición está en vuelo (§10 del protocolo).
- **Modo bandeja vs reenvío:** si el bot Acompañante no expone un HTTP en poli0, deja `RELAY_BOT_URL` vacío y que el bot haga long poll. Si más adelante hay un webhook de rutina, pon la URL y el relé pasa a ser transparente.
- En modo reenvío, `RELAY_BOT_URL` debe ser de confianza (idealmente `http://127.0.0.1:...`) porque se puede reenviar el token del dispositivo.
- Timeouts por defecto alineados con el protocolo (8 s interactivos, 15 s el resto). El bot, en modo bandeja, debe tener un long poll siempre a la espera para no gastar esa ventana.

## Ficheros

| Fichero | Uso |
|---|---|
| `relay.py` | Servidor. |
| `test_relay.py` | Pruebas locales automatizadas. |
| `INTERFAZ-RELE.md` | Contrato relé ↔ bot (bandeja) y resumen del frente de la app. |
| `env.example` | Plantilla de variables. |
| `scripts/gen-cert.sh` | Cert autofirmado de prueba. |
| `scripts/run-tests.sh` | Lanza las pruebas. |
| `deploy/acompanante-relay.service` | Unidad systemd de ejemplo (no instalada). |
| `RAM.txt` | Resultado de la medición de RAM (lo escriben las pruebas). |
| `INFORME.md` | Resumen de la entrega. |
