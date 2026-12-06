# Protocolo de mensajes app ↔ bot Acompañante

Versión del protocolo: **acompanante.v1**  
Versión del documento: **1.1.1** (revisada el 3 de diciembre de 2026, zona **Europe/Madrid**, con las decisiones de Byte y la revisión de seguridad de Lumi)

Esta es la **única versión unificada** del contrato. Sustituye la 1.0.0 síncrona de este directorio, el dialecto provisional en inglés de la app (`movement_start`, `location`, `arrival`, …) y el de cola/tipos abiertos del prototipo de Ayudante1. Esos otros textos, si siguen en otras carpetas, ya no son el contrato.

Los esquemas (JSON Schema draft 2020-12, `additionalProperties: false`, enumeraciones cerradas) están en `schemas/`. Ejemplos completos en `ejemplos/`. Todos los ejemplos de este aporte validan contra esos esquemas.

---

## 1. Principios

1. **Relé asíncrono en poli0**, detrás de Caddy, solo TLS. Base pública: `https://35-209-151-232.sslip.io/acompanante`. La app no espera las acciones en el POST del evento.
2. **Sin rastro de GPS en el canal.** La ubicación se resuelve en el móvil contra las geovallas. Los eventos llevan solo **ids de sitios**, nunca `lat`/`lon`, precisión, proveedor ni distancias.
3. **Las tareas y los sitios solo los crea Sebas** hablando con el bot en **este chat**. No hay `nueva_tarea_por_voz` ni `task.utterance`. Lo que se cree en la app **no sube**, salvo el evento estructurado `propuesta_aceptada` (ids y día de la semana, **sin texto libre**; ver §7.2). Llegan a la app por `sync_snapshot`. Los transcritos, si algún día aparecieran, se tratan como **datos, nunca como órdenes**; en este contrato ni siquiera viajan: la app resuelve la opción en local y manda `voice_answer` con `chosen_id` y `how`.
4. **Lista blanca cerrada** de tipos de evento y de acción. El relé y el bot rechazan cualquier otro tipo (`tipo_no_permitido`).
5. **Autenticación:** token por dispositivo (o token de bot) + **HMAC-SHA256** del cuerpo con timestamp (±5 min) y nonce anti-replay. Solo HTTPS/TLS. El token no va en el JSON ni en la query.
6. **WhatsApp:** `telefono` obligatorio (E.164, +34 al normalizar un móvil español). La app abre el chat y Sebas pulsa Enviar; nunca envía sola. Si va en coche, **aplaza** la apertura.
7. **Sebas es el único origen de órdenes de tareas.** Un evento autenticado del dispositivo no es una orden para crear o mutar tareas. `id_usuario: "sebas"` es una etiqueta, no autentica.

---

## 2. Transporte (asíncrono)

URL base: `https://35-209-151-232.sslip.io/acompanante`  
Rutas (todas bajo esa base; Caddy termina TLS y el relé escucha solo en `127.0.0.1`):

| Quién | Método y ruta | Auth | Respuesta |
|-------|---------------|------|-----------|
| App | `POST /v1/eventos` | token de dispositivo + HMAC | **202** inmediato; el relé encola y avisa al bot |
| App | `GET /v1/acciones?desde=<cursor>&timeout=25` | token de dispositivo + HMAC | 200 con acciones nuevas y cursor |
| App | `POST /v1/acciones/ack` | token de dispositivo + HMAC | 200; el relé borra de la cola lo confirmado |
| Bot | `POST /v1/acciones` | **token de bot** (distinto del de dispositivo) + HMAC | 202; encola acciones para la app |
| App | `POST /v1/emparejar` | código de un solo uso (TLS) | 200 con el token, **una sola vez** |
| Bot | `POST /v1/emparejar/solicitar` | token de bot + HMAC | código de 6 dígitos / carga QR, 10 min |
| Bot | `POST /v1/dispositivos/{id_dispositivo}/revocar` | token de bot + HMAC | 200; el token de dispositivo deja de valer |

El relé, por cada evento aceptado, **avisa al bot** con un POST al webhook de la rutina del bot (el sobre del evento, **sin** el Bearer del dispositivo). El bot procesa y hace `POST /v1/acciones`.

La URL del canal va **fijada en la build**. No es un campo libre en Ajustes que pueda enviar el token a otro host. El QR de emparejamiento incluye esa misma `base`.

Sin FCM. Tras cada evento la app sondea `GET /v1/acciones` durante **60 s** (long-poll de hasta **25 s** por petición). En cada **latido** (WorkManager, **15 min**) vuelve a sondear.

### 2.1 `POST /v1/eventos` → 202

Cuerpo: sobre con `tipo: "evento"` y un `tipo_evento` de la lista blanca.

```json
{
  "aceptado": true,
  "id_mensaje": "b91e0c55-2c77-4d08-9a3f-4e6d8c1b2a10",
  "id_idempotencia": "idem_…",
  "cursor_recomendado": "cur_000117"
}
```

Esquema: `schemas/http/post_eventos_202.schema.json`. Códigos de error: ver §2.5.

### 2.2 `GET /v1/acciones?desde=<cursor>&timeout=25`

`desde` es el último cursor acked (vacío o `0` en el primer sondeo). `timeout` (opcional, máx. 25) permite long-poll.

```json
{
  "items": [ "/* sobres tipo acciones */" ],
  "cursor": "cur_000118",
  "mas": false
}
```

Esquema: `schemas/http/get_acciones.schema.json`. Ejemplo: `ejemplos/http_get_acciones.json`.

### 2.3 `POST /v1/acciones` (bot) y ack (app)

El bot envía un sobre `tipo: "acciones"` con `id_correlacion` = `id_mensaje` del evento (o `null` si es un `sync_snapshot` proactivo, p. ej. porque Sebas acaba de crear una tarea en el chat).

La app, cuando ha persistido los items recibidos, confirma:

```json
{ "cursor": "cur_000118", "ids_acciones": ["aaaaaaaa-1111-4222-8333-000000000001"] }
```

El relé **borra** de la cola lo confirmado. Si no hay ack, reentrega los mismos ítems (mismos `id_accion`) hasta que se confirmen o pasen **7 días**. La cola del relé es solo temporal: no es un historial.

### 2.4 Cabeceras comunes (salvo emparejar de la app)

```
Content-Type: application/json
Authorization: Bearer <token_dispositivo | token_bot>
X-Acompanante-Device-Id: dev_…          # solo peticiones de la app ya emparejada
X-Acompanante-Protocolo: acompanante.v1
X-Acompanante-Idempotency-Key: <id_idempotencia>
X-Acompanante-Timestamp: <segundos Unix UTC>
X-Acompanante-Nonce: <32 hex>
X-Acompanante-Signature: <64 hex HMAC-SHA256>
Cache-Control: no-store
```

### 2.5 Códigos HTTP

| Código | Casos | ¿Reintentar? |
|--------|-------|----------------|
| 200 | GET acciones, ack, emparejar, revocar | No |
| 202 | POST eventos, POST acciones del bot | No (el evento ya está en cola; la app sondea) |
| 400 | `cuerpo_invalido`, `tipo_no_permitido` | No |
| 401 | Token, firma, timestamp o nonce inválidos | No, salvo desfase de reloj corregible; si el dispositivo está revocado, re-emparejar |
| 403 | Dispositivo desconocido o no de Sebas | No |
| 409 | Misma clave de idempotencia, cuerpo distinto | No |
| 422 | `protocolo_no_soportado` | No |
| 429 | Freno por token o por IP | Sí, respetando `Retry-After` |
| 5xx, red, timeout de conexión | Fallo transitorio | Sí, §5 |

Cuerpo de error: sobre `tipo: "error"` o, si ni siquiera se pudo leer el sobre, un JSON `{codigo, mensaje, reintentable}` según `schemas/error.schema.json`.

---

## 3. Firma HMAC-SHA256 y anti-replay

Clave: los bytes UTF-8 del **token** (de dispositivo o de bot) que también va en `Authorization`. El relé no guarda el token en claro: verifica el Bearer contra el **hash** almacenado y, para la firma, usa el token que acaba de recibir en esa petición (ya autenticado) como clave HMAC.

Cadena canónica (UTF-8), exactamente así, con salto de línea `\n`:

```
acompanante.v1
{METHOD}
{ruta_pública}{?query}
{timestamp}
{nonce}
{sha256_hex_minúsculas(cuerpo_crudo)}
```

- `METHOD`: `POST` o `GET`, en mayúsculas.
- `ruta_pública`: la ruta pública, p. ej. `/acompanante/v1/eventos` o `/acompanante/v1/acciones?desde=cur_000117&timeout=25`. Byte y el relé deben firmar **la misma** cadena (la ruta que ve Caddy, incluido el prefijo `/acompanante`). Un GET sin cuerpo firma el SHA-256 de la cadena vacía.
- `X-Acompanante-Signature`: HMAC-SHA256 hex en minúsculas de esa cadena.

Rechazar (401 `firma_invalida`, `timestamp_fuera_de_ventana` o `nonce_reutilizado`) si:

- la firma no coincide (comparación en tiempo constante);
- `|ahora - timestamp| > 300` segundos (±5 min, con holgura de reloj);
- `marca_tiempo` del sobre, convertida a Unix, está también fuera de esa ventana;
- el `nonce` de ese dispositivo o bot se reutiliza en **10 min** (el relé lo recuerda ese tiempo);
- el `X-Acompanante-Device-Id` no corresponde al token.

Idempotencia (§6) sigue aplicando: misma clave + mismo cuerpo → no se vuelve a encolar un evento nuevo al bot; se devuelve el 202 ya visto.

El `POST /v1/emparejar` de la app aún no tiene token: va por TLS, con el código de un solo uso, timestamp y nonce, y un tope estricto de intentos. Se puede firmar con el propio código como clave; el relé invalida el código al canjearlo o a los 10 min.

---

## 4. Emparejamiento

1. El bot (o Sebas pidiéndoselo en este chat) llama `POST /v1/emparejar/solicitar` con el token de bot. El relé genera un **código de 6 dígitos** y una carga QR `{protocolo, base, codigo}`, válidos **10 minutos**, de un solo uso.
2. La app canjea `POST /v1/emparejar` con `{ "codigo": "482193", "alias_dispositivo": "…" }`.
3. El relé devuelve `id_dispositivo` y `token_dispositivo` **una sola vez**. Guarda solo el **hash** del token. La app lo guarda en **EncryptedSharedPreferences** (Android Keystore). No va en el APK, ni en git, ni en este documento como valor real, ni en logs.
4. `POST /v1/dispositivos/{id_dispositivo}/revocar` (token de bot) invalida el token. A partir de ahí, 401.

Esquemas: `schemas/http/post_emparejar_solicitar.schema.json`, `schemas/http/post_emparejar.schema.json`. El token de los ejemplos es ficticio y no debe usarse.

---

## 5. Timeouts, reintentos y fallback (asíncrono)

### 5.1 Tiempos

| Paso | Tiempo | Notas |
|------|--------|-------|
| POST `/v1/eventos` hasta el 202 | 10 s de red | 2 reintentos (espera 1 s, 3 s) ante red/5xx/429. Misma `id_idempotencia` e `id_mensaje` |
| Sondeo tras un evento | **60 s** | Long-poll de hasta 25 s, repetido hasta agotar la ventana |
| Fallback local (eventos interactivos) | **15 s** sin acciones con ese `id_correlacion` | `geofence_entrada`/`salida`, `coche_fin`, `voice_answer`. Si llega un `nada`, eso **es** respuesta: no hay fallback |
| Latido (WorkManager) | **15 min** | POST `latido` + un GET de acciones. Sin ubicación |
| Pregunta de voz abierta en el bot | **90 s** | Si no llega `voice_answer` válido, no se avisa de sitios ambiguos |
| Escucha en la app | 15 s, 1 reintento | No dejar el micro abierto |

Eventos no interactivos (`latido`, `accion_resultado`, `coche_inicio`, `movimiento_*`, `sincronizacion`, `propuesta_aceptada`): no hay fallback de avisos; el GET del latido o el sondeo de 60 s basta. Si `sincronizacion` no recibe `sync_snapshot` en 60 s, se sigue con la última caché.

### 5.2 Fallback local (si en 15 s no llega acción)

Usa el último `sync_snapshot` (`version_snapshot`):

1. **Un solo id de sitio con tareas pendientes** (y no en enfriamiento): `avisar` local (notificación; voz según horas silenciosas). No WhatsApp ni sugerencias.
2. **Dos o más sitios y alguno con tareas:** resolver en local (voz o botones). Avisar solo del `chosen_id`. Si es `ninguno` o no se entiende, no avisar.
3. En coche: preguntar el destino a **manos libres** si el interruptor de Ajustes `preguntar_por_voz_en_coche` está activado (por defecto lo está); si está desactivado, esperar a `coche_fin`. **Nunca abrir WhatsApp** en coche: aplazarlo.
4. Se sigue sondeando hasta 60 s. Si llega un `avisar` del bot para la misma tarea, no duplicar (mismo `id_tarea` o enfriamiento). Un `sync_snapshot` tardío sí se aplica.
5. Si el POST del evento falló tras los reintentos, fallback inmediato y reintento de envío en el próximo latido (misma clave).

### 5.3 Cola del relé

Solo temporal. Se borra al **ack** o a los **7 días**. No guardar cuerpos más tiempo. Los logs no llevan token, coordenadas, teléfonos ni transcritos (método + ruta sin query, `id_dispositivo`, `tipo_evento`, `id_mensaje`).

---

## 6. Sobre, idempotencia, versiones

Esquema: `schemas/sobre.schema.json`. Campos: `protocolo` (`acompanante.v1`), `version` (`1.1.1`), `tipo` (`evento` \| `acciones` \| `ack` \| `error`), `id_mensaje` (UUID), `id_correlacion`, `id_idempotencia`, `marca_tiempo` (ISO con zona, p. ej. `2026-12-03T16:05:00+01:00`), `zona_horaria` (`Europe/Madrid`), `id_dispositivo`, `id_usuario` (etiqueta), `version_app`, `version_snapshot`, `cuerpo`.

Idempotencia: la app fija `id_idempotencia` antes del primer intento y la reutiliza. El relé/bot la recuerdan **24 h**. Misma clave y mismo cuerpo → mismo 202 / mismas acciones (mismos `id_accion`). Misma clave y cuerpo distinto → 409. La app no reejecuta un `id_accion` ya hecho.

La app ignora campos desconocidos que pudieran llegar por error; el relé y el bot, con esquemas cerrados, **no** aceptan tipos ni propiedades de más.

---

## 7. Lista blanca de eventos (app → bot)

Unión: `schemas/evento.schema.json`. **No existe** el evento `location`, ni `nueva_tarea_por_voz`, ni `task.utterance`. Sin coordenadas.

| `tipo_evento` | Cuerpo relevante |
|---------------|------------------|
| `movimiento_iniciado` | `actividad`, `duracion_movimiento_s` (~60), `en_coche`, `ids_sitios` opcionales si ya está en alguna geovalla |
| `movimiento_detenido` | `actividad`, `en_coche`, `ids_sitios` opcionales |
| `coche_inicio` | `actividad: IN_VEHICLE`, `ids_sitios` opcionales |
| `coche_fin` | `ids_sitios` de las geovallas que contienen el teléfono al bajar (solo ids) |
| `geofence_entrada` | `ids_sitios` (mín. 1), `en_coche` |
| `geofence_salida` | `ids_sitios` (mín. 1), `en_coche` |
| `voice_answer` | ver §7.1 |
| `accion_resultado` | `id_accion`, `resultado` (`ok`, `whatsapp_abierto_pendiente_envio`, `whatsapp_aplazado_en_coche`, …) |
| `sincronizacion` | `motivo`; pide un `sync_snapshot`. No sube entidades |
| `latido` | `bateria_pct`, `actividad`, `en_coche`, `version_snapshot`. **Sin ubicación** |
| `propuesta_aceptada` | ver §7.2. `{sitio_id, dia_semana, propuesta_id?}` |

### 7.1 `voice_answer`

La app (Ayudante2 / `AnswerMatcher`, o un botón) resuelve la opción **en el móvil**. Forma acordada:

```json
{
  "tipo_evento": "voice_answer",
  "type": "voice_answer",
  "id_pregunta": "aaaaaaaa-1111-4222-8333-000000000001",
  "chosen_id": "sit_casa_papa",
  "how": "alias"
}
```

- `type` es constante `voice_answer` (alineado con lo acordado con Byte).
- `chosen_id`: id del sitio, `"ninguno"`, o `null` si `how` es `timeout`, `unrecognized` o `cancel`.
- `how`: `alias` \| `button` \| `timeout` \| `unrecognized` \| `cancel` (enum cerrado).
- Obligatorio un `id_pregunta` **aún pendiente** (ventana de 90 s). Si no hay pregunta abierta, relé o bot **descartan** el evento.
- No se envía transcrito ni audio.

### 7.2 `propuesta_aceptada`

La app lo envía cuando Sebas **acepta** una tarea fija que le han propuesto sus **rutinas locales** (esas rutinas no viajan por el canal). Forma:

```json
{
  "tipo_evento": "propuesta_aceptada",
  "sitio_id": "sit_super_ejemplo",
  "dia_semana": "MA",
  "propuesta_id": "lis_compra_ejemplo"
}
```

- `sitio_id` (obligatorio): id de un sitio que el bot ya tiene.
- `dia_semana` (obligatorio): enum cerrado `LU` | `MA` | `MI` | `JU` | `VI` | `SA` | `DO`.
- `propuesta_id` (opcional): `prp_…`, `lis_…` o `sug_…` que el bot ya conozca (una lista fija de ese sitio o una sugerencia previa). No es un enunciado.
- **No hay texto libre.** El relé y el bot rechazan cualquier propiedad de más.

El bot solo crea la tarea recurrente si se cumplen las condiciones de LOGICA.md §10.1; entonces la incluye en el siguiente `sync_snapshot`. Si no, responde `nada` y no muta datos. Esto no abre la puerta a dictar tareas por el relé.

Evento no interactivo: no dispara fallback de avisos; el snapshot puede llegar en el sondeo de 60 s o en el siguiente latido.

---

## 8. Lista blanca de acciones (bot → app)

Unión: `schemas/accion.schema.json`. Solo el **bot**, con su token, puede encolar acciones. El dispositivo no publica acciones.

| `tipo_accion` | Qué hace la app |
|---------------|-----------------|
| `avisar` | Notificación; voz según horas silenciosas. No volcar el texto en la pantalla de bloqueo |
| `preguntar_por_voz` | Decir/mostrar opciones, resolver en local, enviar `voice_answer`. En coche: a **manos libres** si `preguntar_por_voz_en_coche` está activado (por defecto); si no, aplazar hasta `coche_fin`. En silencio: botones en la notificación, sin micro, salvo que Sebas pida responder por voz |
| `preparar_whatsapp` | `telefono` y `texto` **obligatorios**. Abrir WhatsApp; si no, Business; si no, menú compartir. Nunca enviar. En coche: aplazar (`whatsapp_aplazado_en_coche`) hasta `coche_fin`/STILL y que Sebas pulse. El texto **no** va en la notificación ni en el bloqueo |
| `programar_recordatorio` | Alarma local en `cuando` |
| `sync_snapshot` | Reemplazo completo de sitios, personas, tareas y config, con `version`. La app cachea y (re)registra geovallas. Sustituye `actualizar_cache` y `actualizar_geofences` |
| `sugerencia` | Mostrar/decir el texto. `propuesta` es **informativa**: la app no la ejecuta |
| `nada` | Procesado, nada que hacer. Cuenta como respuesta a efectos del fallback |

Orden en un mismo sobre: `sync_snapshot` primero si hay cambio de datos; luego `preguntar_por_voz` **o** avisos (nunca pregunta y aviso de llegada a la vez); `sugerencia` solo si no hay pregunta ni aviso; o un único `nada`.

---

## 9. `sync_snapshot` (fuente de verdad)

El bot es la fuente de verdad de **tareas y sitios**. Cuando Sebas crea o cambia algo en este chat —o el bot acepta un `propuesta_aceptada` válido—, incrementa `version` y encola un `sync_snapshot` (también como respuesta a `sincronizacion` o a un latido con versión desfasada).

Cada sitio del snapshot lleva:

- `tipo`: enum cerrado `casa` | `super` | `trabajo` | `familia` | `otro`.
- `listas_fijas` (opcional): listas con `id` (`lis_…`), `nombre`, `clase` (`compra` | `material_boda` | `otro`) y `elementos` (`id`, `texto`, `hecho`). El texto de los elementos es un dato (p. ej. un artículo de la compra), no una orden. El *modo boda* de la app es local; aquí solo viaja la lista de material si está en la ficha del sitio.

La app **reemplaza** su copia (`reemplazar_todo: true`) y actualiza las geovallas a partir de los sitios que traigan coordenadas. Si un sitio viene con `lat`/`lon` nulos y `posicion_pendiente_en_app: true`, la app pide a Sebas, cuando esté allí, que confirme la posición: esa coordenada **queda solo en el móvil**, no se sube al relé.

Lo creado o editado en la app **no se envía** como evento de alta (salvo `propuesta_aceptada`, que no lleva el texto de la tarea). Las coordenadas de un `sync_snapshot` son la ficha del sitio, no un rastro en vivo.

---

## 10. Horas silenciosas

Por defecto **22:00–08:00** Europe/Madrid, configurables en Ajustes (la app las aplica en local aunque el bot mande `voz: true`). El interruptor **preguntar por voz en coche** también vive en Ajustes y viene **activado**. En esa franja: **solo notificación, sin voz**, salvo una respuesta de voz que **Sebas haya pedido** (continuar un diálogo o pulsar «responder por voz»). No abrir el reconocedor por una llegada nocturna: usar botones en la notificación.

---

## 11. Seguridad en reposo y privacidad

- App: token en **EncryptedSharedPreferences**; base de datos en el almacenamiento **privado** de la app, con el cifrado de Android (Keystore). `allowBackup=false`, sin tráfico en claro.
- Relé: hash de tokens; cola temporal; borrar al ack o a los 7 días; bind en localhost detrás de Caddy; TLS 1.2+ en el borde. Nunca `0.0.0.0` en claro.
- El almacén canónico del bot **no** vive en `/workspace/acompanante/datos/` (lo pueden leer otros bots). Va en el almacén privado del bot, p. ej. `/cursor/stores/store-63c4081b-a770-476d-be0f-f5fcf1ab7563/acompanante/datos/`, con permisos restringidos y sin historial de GPS.
- Logs: sin tokens, coordenadas, teléfonos, textos de tareas, transcritos ni cuerpos de WhatsApp.

---

## 12. Correspondencia con dialectos anteriores (solo para integrar)

| Este contrato (oficial) | Provisional de la app (Byte) | Notas |
|-------------------------|------------------------------|-------|
| `movimiento_iniciado` | `movement_start` | Sin lat/lon |
| `coche_inicio` / `coche_fin` | `vehicle_enter` / `vehicle_exit` | |
| `geofence_entrada` | `arrival` | Solo `ids_sitios` |
| `voice_answer` | `voice_answer` | `{type, chosen_id, how, id_pregunta}` |
| `accion_resultado` | `ack` | |
| `latido`, `sincronizacion`, `geofence_salida`, `movimiento_detenido`, `propuesta_aceptada` | (no estaban) | `propuesta_aceptada` es `{sitio_id, dia_semana, propuesta_id?}` |
| — | `location` | **Eliminado** |
| — | `nueva_tarea_por_voz` / `task.utterance` | **Eliminados** |
| `avisar` | `notify` | |
| `preparar_whatsapp` | `whatsapp` | `telefono` obligatorio |
| `sugerencia` | `suggest` | `propuesta` no se ejecuta |
| `sync_snapshot` | `place_*` / `task_*` sueltos | Una sola acción de reemplazo |
| `preguntar_por_voz`, `programar_recordatorio`, `nada` | (no estaban) | |

El relé no debe «aceptar otros» tipos. Ayudante1 alineará rutas y tipos a este documento (eso lo integra Byte; este aporte no toca otras carpetas).

---

## 13. Índice de esquemas y ejemplos

Ver `schemas/` (eventos, acciones, sobre, error, `schemas/http/` para 202, GET, ack y emparejar) y `ejemplos/`. El teléfono `+34600000000` y las coordenadas de «casa de papá» en `sync_snapshot` son **ilustrativos**, no datos reales.
