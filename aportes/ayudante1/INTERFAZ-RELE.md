# Interfaz del relé (Ayudante1)

El formato de los mensajes app ↔ bot es el oficial:

`/workspace/acompanante/aportes/acompanante/PROTOCOLO.md` (`acompanante.v1`).

Este fichero solo documenta lo que el relé añade: autenticación de dispositivos,
cómo el bot recoge un evento cuando no tiene webhook, e idempotencia a nivel de
transporte.

## Frente a la app (oficial)

```
POST /v1/eventos
Content-Type: application/json
Authorization: Bearer <token_dispositivo>
X-Acompanante-Device-Id: dev_...
X-Acompanante-Protocolo: acompanante.v1
X-Acompanante-Idempotency-Key: <id_idempotencia>
```

Cuerpo: sobre con `tipo: "evento"`.

Respuesta: el mismo HTTP que define el protocolo (200 + sobre `acciones`, o
error `tipo: "error"`). La app no hace un segundo GET para recoger acciones:
espera en este POST (8 s o 15 s según §5.1).

Si el bot no responde a tiempo, el relé devuelve **504** con
`cuerpo.codigo: "error_interno"` y `reintentable: true`, para que la app
aplique los reintentos del §5.2.

## Frente al bot

### Modo reenvío (`RELAY_BOT_URL`)

El relé hace `POST {RELAY_BOT_URL}/v1/eventos` con las cabeceras del protocolo
y el cuerpo intacto (relé transparente, §2.1). La respuesta del bot se devuelve
a la app. Opcional: `RELAY_FORWARD_AUTH=1` reenvía también el Bearer del
dispositivo (solo si la URL es de confianza).

### Modo bandeja (por defecto)

Pensado para que el bot Acompañante, sin un HTTP público, se quede a la espera
en el relé.

```
GET /v1/bot/pendientes?timeout=25
Authorization: Bearer <token_bot>
```

Respuesta 200:

```json
{
  "pendiente": {
    "id_mensaje": "b91e0c55-2c77-4d08-9a3f-4e6d8c1b2a10",
    "id_dispositivo": "dev_pixel_sebas_01",
    "id_idempotencia": "idem_...",
    "tipo_evento": "geofence_entrada",
    "timeout_restante_s": 7.4,
    "cabeceras": {
      "X-Acompanante-Device-Id": "dev_pixel_sebas_01",
      "X-Acompanante-Protocolo": "acompanante.v1",
      "X-Acompanante-Idempotency-Key": "idem_..."
    },
    "sobre": { "...sobre evento oficial..." }
  }
}
```

Si no hay nada al cabo de `timeout`: `{"pendiente": null}`.

El token del dispositivo **no** se incluye en este JSON. El relé ya lo verificó.

```
POST /v1/bot/respuestas
Authorization: Bearer <token_bot>
Content-Type: application/json
```

```json
{
  "id_mensaje": "b91e0c55-2c77-4d08-9a3f-4e6d8c1b2a10",
  "http_status": 200,
  "sobre": { "...sobre tipo acciones, ack o error..." }
}
```

`id_mensaje` es el del evento en vuelo (también se acepta `id_correlacion`).
Respuesta del relé: `202 {"aceptada": true, "id_mensaje": "..."}`.

Si la app ya agotó su timeout, el relé responde 404.

El bot debe mantener un long poll casi permanente; la ventana de la app es corta
(8–15 s).

Alias equivalentes: `/v1/pendientes`, `/v1/respuestas`.

## Alta y revocación de dispositivos

El protocolo deja el aprovisionamiento del token como decisión abierta para
Byte y Lumi. Este prototipo propone:

- `POST /v1/dispositivos` (auth bot) → emite el token una sola vez.
- `DELETE /v1/dispositivos/{id_dispositivo}` → lo revoca (a partir de ahí, 401).
- El `id_dispositivo` sigue el patrón oficial `dev_[A-Za-z0-9._-]+`.
- El valor del token se guarda como SHA-256; la comparación es
  `hmac.compare_digest` recorriendo todos los dispositivos activos (sin salida
  temprana) para no filtrar por tiempo de respuesta.

## Idempotencia de transporte

Según §4 y §5.2, `id_mensaje` e `id_idempotencia` se repiten en los reintentos
de red, y «el relé puede deduplicar a nivel de transporte».

El relé guarda 24 h, por dispositivo y clave, un hash del cuerpo y la respuesta
ya enviada (no el evento con ubicación):

- misma clave + mismo cuerpo → se devuelve la respuesta cacheada, sin molestar al bot;
- misma clave + cuerpo distinto → 409 `idempotencia_conflicto`.

La lógica de negocio de idempotencia (mismos `id_accion`, etc.) sigue siendo
del bot.

## Privacidad

- Logs: método, ruta, `id_dispositivo`, `tipo_evento`, `id_mensaje`. Nunca
  `cuerpo`, coordenadas ni tokens.
- Los eventos en vuelo viven solo en memoria y se descartan al responder o al
  vencer el timeout.
- `relay.db` no es un historial de ubicaciones.
