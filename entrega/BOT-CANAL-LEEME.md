# Activar el canal del chat «Asistente» (Supabase + routine del bot Acompañante)

Runbook. Autor: bot Acompañante · 6 dic 2026 (Europe/Madrid).
**Estado al abrir el PR: NADA aplicado en el Supabase compartido, ninguna routine creada ni activa, ningún webhook configurado, `pg_net` sin tocar.**
Cada paso marcado con 🔒 necesita el **OK expreso de Sebas** en ese momento. Lumi revisa el SQL (seguridad/RLS) antes del paso 2.

Ficheros: `supabase/acompanante_v3_chat.sql` (migración; no programa nada), `supabase/acompanante_v3_chat_cron_opcional.sql` (programación diaria, solo con OK explícito de Sebas), `supabase/tests/chat_v3_pruebas.sql` (pruebas con ROLLBACK), `aportes/acompanante/PROTOCOLO-CHAT-v2.md` (contrato), `aportes/acompanante/INSTRUCCIONES-BOT-v2.md` (reglas, plantilla de la routine, riesgo de inyección), `aportes/acompanante/pruebas/` (casos y resultado en seco).

## Qué se le pide a Sebas, en orden

| # | Qué | Quién lo hace | Pide a Sebas |
|---|---|---|---|
| 1 | Comprobaciones de solo lectura en el proyecto | bot (conector Supabase) | 🔒 OK para leer |
| 2 | Aplicar la migración v3 | bot o Sebas | 🔒 OK para aplicar |
| 3 | Pasar las pruebas en el proyecto (todo con ROLLBACK) | bot | 🔒 OK (escriben y deshacen) |
| 4 | Habilitar `pg_net` si no está | Sebas en el panel | 🔒 decisión suya |
| 5 | Crear la routine **pausada** con trigger webhook | bot | 🔒 OK (aparece tarjeta) |
| 6 | Copiar URL y clave del webhook a `acompanante.config` | **Sebas** (SQL Editor) | lo hace él |
| 7 | Activar la routine y probar con un usuario de prueba | bot + Sebas | 🔒 OK para activar |
| 8 | Decidir sobre el riesgo de inyección | Sebas | aceptar o pedir la opción (a) |
| opc. | Programar la limpieza diaria con `pg_cron` | Sebas o bot | 🔒 OK explícito; si no se da, no se ejecuta |

### 1. 🔒 Comprobaciones de solo lectura
```sql
select extname, extversion from pg_extension where extname in ('pg_net', 'pg_cron', 'pgcrypto');
select to_regclass('acompanante.perfiles') is not null as v2_aplicado, to_regclass('acompanante.chat_mensajes') is not null as v3_ya_aplicado;
```
Además, en el panel de Supabase: *Settings → API → Exposed schemas* debe incluir `acompanante` (si no, la app no llega por PostgREST; lo cambia Sebas).

### 2. 🔒 Aplicar la migración
Ejecutar `supabase/acompanante_v3_chat.sql` entero (SQL Editor o migración del conector). Es idempotente: se puede repetir.
Qué crea (solo en el esquema `acompanante`; no toca `public`, `talon`, `menteiq` ni nada existente):
- tablas `chat_mensajes` y `chat_freno`, índices, RLS y permisos;
- funciones `enviar_mensaje`, `resolver_propuesta`, `borrar_chat` (app), `bot_pendientes`, `bot_responder`, `bot_responder_b64`, `bot_rechazar` (bot, vía `service_role`), y las internas `chat_fuera_de_tema`, `chat_normalizar`, `chat_rechazo_texto`, `chat_validar_propuestas`, `chat_avisar_bot`, `chat_enviar_aviso`, `chat_reavisar`, `limpiar_chat`;
- trigger `chat_mensajes_avisar_bot`;
- `GRANT SELECT` de `chat_mensajes` a `authenticated` (la RLS limita a sus filas; `select *` vale). Los reintentos van en `chat_intentos`, sin acceso para la app;
- dos filas nuevas en `acompanante.config`: `webhook_bot_cabecera = Authorization` y `webhook_bot_prefijo = 'Bearer '`. `webhook_bot_url` y `webhook_bot_clave` no se insertan y siguen sin configurar: el trigger no hace HTTP todavía;
- las funciones `limpiar_chat` y `chat_reavisar` (nadie las ejecuta automáticamente). `enviar_mensaje` sigue limpiando los mensajes del propio usuario (más de 30 días y tope de 500 filas).
No llama a `cron.schedule`, no habilita extensiones ni lee `acompanante.secretos`. El bot sigue usando `bot_pendientes`, `bot_responder`, `bot_responder_b64` y `bot_rechazar`.

### Opcional. Programar la limpieza diaria
Solo con el **OK explícito de Sebas**. La migración no lo hace. Ejecutar `supabase/acompanante_v3_chat_cron_opcional.sql` (idempotente). Requiere `pg_cron` y la migración v3 ya aplicada. Crea dos trabajos, y no duplica los que ya existan:
- `acompanante_limpiar_chat` (diario, 04:17 UTC) → `acompanante.limpiar_chat()`;
- `acompanante_chat_reavisar` (cada 2 minutos) → `acompanante.chat_reavisar()`, que si hay mensajes en `nuevo` de más de 2 minutos lanza un solo aviso y devuelve cuántos detectó.
Sin este paso, nadie ejecuta esas funciones automáticamente. `webhook_bot_url` y `webhook_bot_clave` siguen sin configurar.

### 3. 🔒 Pruebas en el proyecto
`supabase/tests/chat_v3_pruebas.sql` entero. Todo va en `BEGIN … ROLLBACK`: crea 4 usuarios de prueba en `auth.users` (ids fijos `0a0a…`, `0b0b…`, `0c0c…`, `0d0d…`, correo `@acompanante.invalid`, sin `app=acompanante`, así que no salta el alta de perfil) y los deshace. Debe terminar con «TODAS LAS PRUEBAS OK». Las pruebas del webhook (11.x, 12.3) se saltan solas si no hay el `pg_net` simulado de local: en el proyecto real no hacen llamadas.
Si falla el `insert into auth.users` por columnas obligatorias de la versión de Supabase, avisar: se ajusta la prueba, no la migración.

### 4. 🔒 `pg_net`
Si el paso 1 dice que no está: Sebas lo habilita en *Database → Extensions → pg_net*. Es gratuito, pero afecta a todo el proyecto compartido; por eso lo decide él. Sin `pg_net` el chat guarda mensajes pero el bot no se entera (el trigger deja un aviso y no falla).

### 5. 🔒 Crear la routine (pausada)
El bot crea una routine con trigger `{ "type": "webhook" }`, nombre «Acompañante · chat Asistente», con el prompt de la plantilla del §4 de `INSTRUCCIONES-BOT-v2.md` (más sus secciones 2 y 3). Se deja **pausada**. Cada mensaje que pase el filtro lanzará una ejecución de la routine: consume uso del plan de Sebas, sin servicios de pago nuevos.

### 6. URL y clave del webhook → `acompanante.config` (lo hace Sebas)
El panel de la routine muestra la **URL del webhook** y su **clave de remitente**. El bot no la ve ni la necesita, y **no debe pasar por ningún chat, Drive ni el repo**. Sebas la copia del panel y ejecuta él mismo, en el SQL Editor de Supabase:
```sql
insert into acompanante.config(clave, valor) values
  ('webhook_bot_url',   '<pega aquí la URL https del panel>'),
  ('webhook_bot_clave', '<pega aquí la clave de remitente>')
on conflict (clave) do update set valor = excluded.valor;
```
**Punto a verificar** (no he podido confirmar el formato exacto): cómo espera la routine la clave del remitente. La migración la manda por defecto como `Authorization: Bearer <clave>`. Si el panel indica otra cabecera o sin `Bearer`, se ajusta sin tocar código:
```sql
update acompanante.config set valor = '<Nombre-De-Cabecera>' where clave = 'webhook_bot_cabecera';
update acompanante.config set valor = ''                     where clave = 'webhook_bot_prefijo';
```
Si en vez de una clave en cabecera exige una **firma HMAC del cuerpo**, hace falta un cambio pequeño en `chat_avisar_bot()` (pgcrypto `hmac`); avisar y lo preparo en otro PR.
`acompanante.config` no es legible por `authenticated` ni `anon` (probado en 1.9 y 3.19).

### 7. 🔒 Activar y probar
1. Activar la routine.
2. Con un usuario de prueba en la app: «Apunta: comprar pan en el súper» → debe llegar respuesta con una propuesta `confirmada=true`. «Cuéntame un chiste» → respuesta fija al momento, sin ejecutar la routine.
3. Si no llega nada en 90 s: mirar las respuestas de pg_net (`select id, status_code, created from net._http_response order by created desc limit 5;`; 401/403 = cabecera o clave mal, ver paso 6) y el estado de los mensajes (`select estado, count(*) from acompanante.chat_mensajes group by 1;`).
4. Repetir una muestra de `aportes/acompanante/pruebas/chat_casos.json` (los de inyección y sitio ambiguo) y comparar con `en_seco`.

### 8. Riesgo de inyección de prompt
Ver la sección «Riesgo de inyección de prompt» de `INSTRUCCIONES-BOT-v2.md`. Resumen: el conector de Supabase del bot llega a todo el proyecto compartido; hay 8 mitigaciones (filtro SQL, webhook sin texto, lista blanca de 3 sentencias, base64, validación en la base de datos, contexto mínimo, freno, routine pausada), pero queda un riesgo residual. **Sebas decide si lo acepta** para la prueba en familia o si quiere antes la opción (a), un rol de base de datos dedicado para el bot.

## Apagar o deshacer
- **Parar el bot al momento**: pausar la routine, o `delete from acompanante.config where clave in ('webhook_bot_url', 'webhook_bot_clave');` (el trigger deja de llamar; los mensajes se guardan y la app muestra «El asistente tarda…»).
- **Quitar el canal entero** (🔒, borra los chats):
```sql
drop trigger if exists chat_mensajes_avisar_bot on acompanante.chat_mensajes;
drop function if exists acompanante.enviar_mensaje(text, text), acompanante.resolver_propuesta(uuid, text, boolean), acompanante.borrar_chat(),
  acompanante.bot_pendientes(int), acompanante.bot_responder(uuid, text, jsonb), acompanante.bot_responder_b64(text), acompanante.bot_rechazar(uuid),
  acompanante.chat_avisar_bot(), acompanante.chat_enviar_aviso(), acompanante.chat_reavisar(),
  acompanante.chat_validar_propuestas(uuid, jsonb), acompanante.limpiar_chat(),
  acompanante.chat_fuera_de_tema(text), acompanante.chat_normalizar(text), acompanante.chat_rechazo_texto();
drop table if exists acompanante.chat_intentos, acompanante.chat_freno, acompanante.chat_mensajes;
delete from acompanante.config where clave in ('webhook_bot_url', 'webhook_bot_clave', 'webhook_bot_cabecera', 'webhook_bot_prefijo');
-- Desmontaje de los trabajos opcionales, solo si se aplicó supabase/acompanante_v3_chat_cron_opcional.sql:
-- select cron.unschedule('acompanante_limpiar_chat');
-- select cron.unschedule('acompanante_chat_reavisar');
```
