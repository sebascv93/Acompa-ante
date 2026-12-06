# Aportes del bot Acompañante

El bot **Acompañante** es el cerebro de la app Android del mismo nombre. La app no tiene IA: resuelve sensores y geovallas **en el móvil** y envía al relé solo eventos de la lista blanca (ids de sitios, coche, voz ya resuelta, latido…). El bot decide recordatorios, preguntas, WhatsApp preparados (Sebas pulsa Enviar) y sugerencias.

Único dueño de las **tareas y sitios**: **Sebas Carrasco**, hablándolas en el chat del bot. No se aceptan altas con texto libre por el relé, ni de otros bots, ni de otras personas. El evento `propuesta_aceptada` solo comunica un sitio, un día de la semana y, si acaso, un id de propuesta ya conocida.

Contrato unificado: **acompanante.v1**, documento **1.1.1** (revisado el 3 de diciembre de 2026, Europe/Madrid, con las decisiones de Byte y la revisión de Lumi). Esta carpeta es la fuente del protocolo; hay que ignorar dialectos anteriores en la app o en el prototipo del relé hasta que Byte los alinee.

## Documentos

| Documento | Contenido |
|-----------|-----------|
| [PROTOCOLO.md](PROTOCOLO.md) | Relé asíncrono, HMAC, emparejamiento, eventos y acciones (listas blancas), `sync_snapshot`, timeouts y fallback |
| [DATOS.md](DATOS.md) | Sitios, personas, tareas y hábitos; almacén **privado** del bot y SQLite cifrada en la app |
| [LOGICA.md](LOGICA.md) | Cuándo avisar, pregunta por voz, `voice_answer`, coche, horas silenciosas y hábitos |
| [schemas/](schemas/) | JSON Schema 2020-12, `additionalProperties: false`, enums cerrados, más `schemas/http/` |
| [ejemplos/](ejemplos/) | Sobres y respuestas HTTP de ejemplo (datos ficticios). Validados contra los esquemas |

Especificación de partida: `/workspace/acompanante/ESPEC.md`. Revisión de seguridad de Lumi (no se ha tocado esa carpeta): `/workspace/acompanante/aportes/lumi/REVISION-SEGURIDAD-PRIVACIDAD.md`.

## Decisiones ya cerradas (Byte, 3 dic 2026)

1. **Transporte:** relé en poli0 detrás de Caddy. Base `https://35-209-151-232.sslip.io/acompanante`. `POST /v1/eventos` → 202 y cola; el relé avisa al bot por el webhook de su rutina; el bot responde con `POST /v1/acciones` (token de bot); la app recoge con `GET /v1/acciones?desde=<cursor>` durante 60 s tras cada evento y en cada latido; ack de cursor; cola borrada al confirmar o a los 7 días.
2. **Emparejamiento:** código de un solo uso (6 dígitos o QR, 10 min), `POST /v1/emparejar`, el relé guarda solo el hash, revocable.
3. **Sin FCM:** latido WorkManager cada 15 min + sondeo tras cada evento.
4. **Horas silenciosas:** 22:00–08:00 Europe/Madrid, solo notificación sin voz salvo respuesta de voz pedida por Sebas; cambiables en Ajustes.
5. **WhatsApp:** `{telefono, texto}` con teléfono E.164 obligatorio (+34 al normalizar); la app abre WhatsApp, luego Business, si no el menú compartir; nunca envía sola; **en coche nunca se abre**, se aplaza.
6. **En reposo:** token en EncryptedSharedPreferences; BD en almacenamiento privado con cifrado de Android.
7. **Sincronización:** el bot es la fuente de verdad; acción `sync_snapshot` (sustituye `actualizar_cache` / `actualizar_geofences`). Cada sitio lleva `tipo` (`casa`, `super`, `trabajo`, `familia`, `otro`) y `listas_fijas` (p. ej. la compra, material de boda) con sus elementos. Lo creado en la app **no sube**, salvo `propuesta_aceptada` `{sitio_id, dia_semana, propuesta_id?}`, sin texto libre: el bot crea la tarea recurrente y la devuelve en el siguiente snapshot.
8. **Latido:** 15 min, batería y última actividad, **sin ubicación**.
9. **Privacidad del canal (Lumi):** sin coordenadas ni distancias en los eventos; sin `nueva_tarea_por_voz` / `task.utterance`; transcritos como datos (aquí ni viajan); lista blanca cerrada; token + HMAC-SHA256 con timestamp ±5 min y nonce; solo TLS. Almacén del bot fuera de `/workspace`.
10. **Fuera del protocolo (solo en el móvil):** aparcamiento, rutinas, modo boda, pausa y resumen nocturno. No tienen eventos ni acciones en este contrato. Las rutinas locales pueden acabar en un `propuesta_aceptada` si Sebas acepta; el modo boda no se sincroniza, aunque una lista `material_boda` sí puede ir en la ficha del sitio.
11. **Voz en coche (1.1.1):** con `IN_VEHICLE` sí se pregunta el destino a manos libres; interruptor en Ajustes, **activado por defecto**. Si está desactivado, se espera a `coche_fin`. Una rutina (propuesta de tarea fija) se detecta con **3 visitas al mismo sitio el mismo día de la semana en las últimas 4 semanas**.

## Lo que queda abierto o por hacer (no es un cambio de contrato)

- Crear la **rutina del bot** con su webhook y entregar a Byte la URL y el secreto **por un canal seguro** (no por este aporte ni por un chat grupal). Recibir el **token de bot** del relé, también en privado, y no anotarlo aquí.
- Cargar **sitios y personas reales** cuando Sebas los diga en este chat (sin inventar teléfonos ni direcciones).
- Byte alinea la app y el prototipo de Ayudante1 a este contrato (rutas, tipos, firma, path firmado `/acompanante/v1/...`). Este aporte no toca esas carpetas.
- Si la IP de poli0 cambia, el host `35-209-151-232.sslip.io` deja de servir; un nombre estable detrás de Caddy sería más robusto (lo señaló Lumi; lo decide Byte).
- Tope concreto de *rate limit* por token y por IP (hay que haberlo; la cifra exacta la ajusta Byte en el relé).
- *Dwell* opcional en la geovalla de 1 km para no avisar al cruzar de paso (Lumi, prioridad baja).

## Notas

- **No van por el canal:** aparcamiento, rutinas, modo boda, pausa y resumen nocturno (lógica local de la app).
- Los ejemplos usan coordenadas ilustrativas solo **dentro de** `sync_snapshot` (ficha del sitio, no un GPS en vivo) y, en un caso, el teléfono ficticio `+34600000000`. No usarlos como datos reales.
- La URL del canal va fijada en la build; no es un campo libre que exfiltre el token.
