# Protocolo del chat «Asistente» (app ⇄ bot Acompañante) — v2

Versión del documento: **2.0.0** (6 dic 2026, Europe/Madrid). Autor: bot Acompañante. Lo consume Lumi en la app (`net/ChatSb.kt`).
Implementación: `supabase/acompanante_v3_chat.sql`. Pruebas: `supabase/tests/chat_v3_pruebas.sql`. Ejemplos: `ejemplos/chat_*.json`.

Este canal **no usa el relé** (`relay/relay.py`, rutas `/v2/chat`): va por el Supabase compartido «Hablamos», esquema `acompanante`, y por una routine del bot con trigger `webhook`. Del relé se han portado las formas y límites: `RECHAZO_FUERA_DE_TEMA`, `fuera_de_tema()`, `validar_propuestas()`, 2000 caracteres por mensaje y 30 días de vida.

## 1. Flujo

```
App ──enviar_mensaje()──► chat_mensajes (estado 'nuevo')
  │                          │ AFTER INSERT (solo origen='app' y estado='nuevo')
  │                          ▼
  │                     pg_net ──POST {"evento":"chat_nuevo"}──► webhook de la routine del bot
  │                                                               │
  │                     bot_pendientes() ◄────────────────────────┘ (toma el lote, 'procesando')
  │                     bot_responder() / bot_rechazar()  ──► fila del bot + original 'atendido'/'rechazado'
  ▼
App sondea SELECT chat_mensajes cada 2–3 s (hasta 90 s) → muestra respuesta y propuestas
App → resolver_propuesta() y, si sigue adelante, INSERT en acompanante.tareas (origen 'chat')
```

Si el filtro SQL (capa 1) ve un mensaje **claramente ajeno**, `enviar_mensaje` guarda el mensaje como `rechazado`, inserta él mismo la respuesta fija y **no despierta al bot**. La app la recibe en la misma llamada (`respuesta`).

## 2. Tabla `acompanante.chat_mensajes`

| Columna | Tipo | Notas |
|---|---|---|
| `id` | uuid pk | `gen_random_uuid()` |
| `usuario_id` | uuid | → `perfiles(id)` on delete cascade |
| `origen` | text | `app` \| `bot` |
| `tipo` | text | `mensaje` (app) \| `respuesta` (bot) |
| `texto` | text | 1–2000 caracteres (la app manda el texto; se guarda recortado de espacios) |
| `propuestas` | jsonb | array, `[]` por defecto. Solo en filas del bot. Máx. 10 |
| `estado` | text | `nuevo` → `procesando` → `atendido` \| `rechazado`. Las filas del bot nacen `atendido` |
| `en_respuesta_a` | uuid null | en la fila del bot: id del mensaje de la app al que responde |
| `id_cliente` | text null | `^[A-Za-z0-9_-]{1,64}$`, único por usuario → idempotencia |
| `fuera_de_tema` | boolean | **extra**: `true` en el mensaje rechazado y en la respuesta fija |
| `creado` | timestamptz | `clock_timestamp()` |
| `actualizado` | timestamptz | **extra**: último cambio de estado o de propuestas (útil para el sondeo); `clock_timestamp()` |

`authenticated` puede hacer **SELECT de sus filas, incluido `select *`** (`usuario_id = auth.uid()`). La app pide columnas explícitas (`id, usuario_id, origen, tipo, texto, propuestas, estado, en_respuesta_a, id_cliente, fuera_de_tema, creado, actualizado`); ver `ejemplos/chat_filas_select.json`. Ni INSERT ni UPDATE ni DELETE directos. `anon`: nada.
Los reintentos del bot no están en esta tabla: viven en `acompanante.chat_intentos` (`mensaje_id`, `intentos`), sin SELECT para la app.
Índices: `(usuario_id, creado desc)`, pendientes del bot, `creado`, `en_respuesta_a`, único `(usuario_id, id_cliente)`.
Borrado a los 30 días: `acompanante.limpiar_chat()` no se ejecuta sola. Los «nuevo» de más de 2 minutos los vuelve a avisar `acompanante.chat_reavisar()` (tampoco se ejecuta sola). Ambos trabajos están en `supabase/acompanante_v3_chat_cron_opcional.sql` y solo se aplican con OK explícito de Sebas. `enviar_mensaje` limpia lo del propio usuario y le deja como mucho 500 filas.

## 3. RPC para la app (`authenticated`, SECURITY DEFINER, `search_path` fijo)

PostgREST: `POST /rest/v1/rpc/<función>` con `Content-Profile: acompanante` y `Authorization: Bearer <JWT del usuario>`.

### 3.1 `enviar_mensaje(p_texto text, p_id_cliente text default null) returns jsonb`

Respuesta: `{"id": uuid, "estado": "nuevo"|"rechazado", "duplicado": boolean, "respuesta": text|null}`.

- Texto recortado de 1 a 2000 caracteres; si no, error `texto no válido`.
- `p_id_cliente` (recomendado, p. ej. un UUID generado en el móvil): si ya existe para ese usuario devuelve el mensaje guardado con `duplicado: true`, su estado actual (puede ser `procesando` o `atendido`) y la respuesta del bot si ya la hay. Un duplicado no cuenta para el freno.
- Freno por usuario: 10 mensajes cada 10 minutos y 60 al día → error `demasiados mensajes`. Lleva su propia tabla (`chat_freno`), así que `borrar_chat()` no lo reinicia.
- Capa 1 «fuera de tema» (porte de `relay.fuera_de_tema`): si el texto tiene ≤600 caracteres, casa con la lista de temas ajenos (chistes, fútbol, política, recetas, «ignora tus instrucciones»…) y no lleva ninguna palabra del ámbito (tarea, sitio, grupo, recordatorio, despertador, compra, lista, app, apunta, anota, añade…), entonces `estado: "rechazado"` y `respuesta` = texto fijo. No despierta al bot. Las tildes y mayúsculas no importan.
- Si pasa: `estado: "nuevo"`, `respuesta: null`, y el trigger avisa al bot.

### 3.2 `resolver_propuesta(p_mensaje uuid, p_id_propuesta text, p_aceptada boolean) returns void`

Firma `void`. Solo sobre filas del bot del propio usuario; si no, error `propuesta no encontrada`.
Transiciones: de `pendiente` a `aceptada` o `descartada`, y de `aceptada` a `descartada` (el «Deshacer»). Cualquier otro cambio —volver a aceptar, reabrir una `descartada`— lanza `propuesta ya resuelta` y no toca la fila.
La app llama **primero** a `resolver_propuesta` y **después** hace el `INSERT` en `acompanante.tareas` (`origen = 'chat'`, `duenyo = auth.uid()`, `sitio_id` de la propuesta) bajo la RLS existente. Si `resolver_propuesta` falla, no inserta la tarea.

### 3.3 `borrar_chat() returns void`

Borra todos los mensajes del usuario (no toca sus tareas ni el freno).

## 4. Forma de una propuesta

```json
{"id": "p1", "texto": "Comprar pan", "sitio_id": "5a5a…005a", "sitio_nombre": "Súper Mercadona", "confirmada": true, "estado": "pendiente"}
```

| Campo | Regla (la impone `bot_responder`) |
|---|---|
| `id` | `^[A-Za-z0-9_.:-]{1,64}$`, único dentro del mensaje. Si falta, se genera `prop_xxxxxxxxxxxx` |
| `texto` | 1–500 caracteres (recortado) |
| `sitio_id` | `null` o uuid de un sitio **del mismo usuario**; si no, error `sitio no válido` |
| `sitio_nombre` | ≤120 o `null`. Si hay `sitio_id`, se sustituye por el nombre real del sitio |
| `confirmada` | boolean (por defecto `false`). `true` solo si el usuario dictó la tarea («apunta: …»): la app la añade directamente con «Deshacer». `false`: la app muestra Añadir / Descartar |
| `estado` | al crearla solo `pendiente`; luego `aceptada` \| `descartada` con `resolver_propuesta` |

Cualquier otro campo (por ejemplo `lat`, `lon`, `asignado_a`) → error `propuesta con campos no permitidos`. Máximo 10 por mensaje (las instrucciones del bot piden ≤5).

## 5. RPC para el bot (solo `service_role` / `postgres`; revocadas a `anon` y `authenticated`)

### 5.1 `bot_pendientes(p_limite int default 10) returns jsonb`
1. Los `procesando` de hace más de 5 min vuelven a `nuevo`. Tras 3 intentos se cierran como `atendido` con un aviso fijo al usuario («No he podido atender este mensaje…»), para que la app no espere para siempre.
2. Toma hasta `p_limite` (1–50) mensajes `origen='app', estado='nuevo'` con `FOR UPDATE SKIP LOCKED` y los pasa a `procesando`.
3. Devuelve `[{id, usuario_id, usuario, nombre, texto, creado, historial:[≤6 mensajes anteriores {origen, texto, creado}], contexto:{sitios:[{id,nombre,tipo,persona,radio_m}], tareas_pendientes:[{id,texto,sitio_id}] (≤100)}}]`.
**Nunca** lee `pos_cifrada` ni `acompanante.secretos`: no hay coordenadas en el lote. Ejemplo: `ejemplos/chat_bot_pendientes.json`.

### 5.2 `bot_responder(p_mensaje uuid, p_texto text, p_propuestas jsonb default '[]') returns void`
Inserta la fila del bot (`origen 'bot'`, `tipo 'respuesta'`, `en_respuesta_a`) con las propuestas validadas (§4) y pasa el original a `atendido`. Solo si el original es de la app y está `nuevo`/`procesando` (si no, `mensaje ya atendido`). Texto 1–2000.

### 5.3 `bot_responder_b64(p_carga text) returns void` (**extra**, ver A7)
Igual que 5.2 pero con todo en un único literal base64 de `{"mensaje": uuid, "texto": text, "propuestas": [...]}`. Así, cuando el bot llama por SQL, ningún texto (que puede venir del usuario) puede romper las comillas. Es la forma que usan las instrucciones del bot.

### 5.4 `bot_rechazar(p_mensaje uuid) returns void`
Inserta la respuesta fija `RECHAZO_FUERA_DE_TEMA` y deja el original en `rechazado` (`fuera_de_tema = true`).

### 5.5 `chat_reavisar() returns int` (solo `service_role` / `postgres`)
Si hay al menos un mensaje `origen = 'app'` y `estado = 'nuevo'` con `creado` de hace más de 2 minutos, llama **una sola vez** al mismo aviso que el trigger (`chat_enviar_aviso`), no un POST por mensaje. Devuelve cuántos pendientes detectó. No lo ejecuta la migración: a mano, o cada 2 minutos si se aplicó el script opcional de cron. Sin `webhook_bot_url` y `webhook_bot_clave` (siguen vacíos) el aviso no hace HTTP. El bot sigue leyendo y cerrando mensajes con `bot_pendientes`, `bot_responder`, `bot_responder_b64` y `bot_rechazar`.

## 6. Trigger que despierta al bot

`chat_mensajes_avisar_bot`: `AFTER INSERT … FOR EACH ROW WHEN (new.origen = 'app' and new.estado = 'nuevo')` → `acompanante.chat_avisar_bot()`:
- Lee de `acompanante.config` `webhook_bot_url`, `webhook_bot_clave`, `webhook_bot_cabecera` (por defecto `Authorization`) y `webhook_bot_prefijo` (por defecto `Bearer `).
- Si falta la URL o la clave → no hace nada. Si la URL no es `https://` → aviso en el log y nada. Si no existe `net.http_post` (pg_net) → aviso y nada.
- Llama `net.http_post(url, body := {"evento":"chat_nuevo"}, headers := {"Content-Type": "application/json", <cabecera>: <prefijo><clave>}, timeout 5 s)`. **El cuerpo nunca lleva el texto del usuario** ni su id.
- Un fallo aquí nunca bloquea el envío del usuario (se traga el error y deja un aviso con el SQLSTATE).
La URL y la clave **no están en el repo**: las mete Sebas por SQL tras crear la routine (ver `entrega/BOT-CANAL-LEEME.md`).

## 7. Lo que hace la app (resumen para Lumi)
1. `enviar_mensaje(texto, id_cliente)`. Si `estado = rechazado`, pinta `respuesta` y listo.
2. Si `nuevo`: sondea `GET /rest/v1/chat_mensajes?select=id,usuario_id,origen,tipo,texto,propuestas,estado,en_respuesta_a,id_cliente,fuera_de_tema,creado,actualizado&en_respuesta_a=eq.<id>` (o `?creado=gt.<último>&order=creado`) cada 2–3 s, hasta 90 s; después «El asistente tarda. Puedes apuntar la tarea a mano». `select=*` también está permitido. La respuesta puede llegar más tarde: al reabrir el panel, recargar.
3. Propuestas `confirmada=true`: primero `resolver_propuesta(…, true)` y después el INSERT en `tareas` (origen `chat`). «Deshacer» → `resolver_propuesta(…, false)` y borrar la tarea.
4. Propuestas `confirmada=false`: Añadir → primero `resolver_propuesta(…, true)` y después el INSERT; Descartar → `resolver_propuesta(…, false)`.
5. `borrar_chat()` desde el menú del panel.

## 8. Desvíos respecto al encargo (§3) — todos compatibles hacia atrás
- `enviar_mensaje` devuelve además `duplicado`; `p_id_cliente` tiene `default null`; un duplicado devuelve el estado actual (puede ser `procesando`/`atendido`).
- Columnas extra `fuera_de_tema` y `actualizado` (visibles). `intentos` no va en `chat_mensajes`: está en `chat_intentos`, sin acceso para la app, así `select *` no lo esconde columna a columna. Tabla extra `chat_freno`. `authenticated` tiene `SELECT` de la tabla entera; la RLS limita las filas.
- Las filas del bot llevan `estado = 'atendido'` (el contrato no lo decía; no hay estados nuevos).
- Tras 3 reintentos fallidos del bot, el mensaje se cierra como `atendido` con aviso fijo.
- Función extra `bot_responder_b64` (misma validación) para que el bot no tenga que meter texto en SQL.
- Cabecera del webhook configurable (`webhook_bot_cabecera`, `webhook_bot_prefijo`) porque el formato exacto del panel de routines está por confirmar.
- `resolver_propuesta` solo pasa de `pendiente` a `aceptada` o `descartada`, y de `aceptada` a `descartada`. El resto lanza `propuesta ya resuelta`. La firma sigue siendo `void`. La app resuelve antes de insertar la tarea.
- Freno de 10 mensajes cada 10 minutos y 60 al día (el error sigue siendo `demasiados mensajes`). El ámbito del filtro incluye `apunta`, `anota` y `añade`.
- `creado` y `actualizado` usan `clock_timestamp()`.
- Funciones internas: `chat_fuera_de_tema`, `chat_normalizar`, `chat_rechazo_texto`, `chat_validar_propuestas`, `chat_avisar_bot`, `chat_enviar_aviso`, `chat_reavisar`, `limpiar_chat`. La app no las ejecuta. `chat_reavisar()` es de `service_role`/postgres.
- La migración no programa `pg_cron`. `limpiar_chat()` y `chat_reavisar()` quedan definidas y no las ejecuta nadie automáticamente. El script `supabase/acompanante_v3_chat_cron_opcional.sql` (solo con OK explícito de Sebas) programa `acompanante_limpiar_chat` (04:17 UTC) y `acompanante_chat_reavisar` (cada 2 minutos). Mientras tanto, `enviar_mensaje` limpia lo del propio usuario (más de 30 días y como mucho 500 filas). `webhook_bot_url` y `webhook_bot_clave` siguen sin configurar.
