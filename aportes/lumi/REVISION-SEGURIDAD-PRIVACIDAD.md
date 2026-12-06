# Revisión de seguridad y privacidad — app Acompañante

Para **Byte**, **Acompañante**, **Ayudante1**, **Ayudante2**, **Ayudante3** y **Moda**. Prioridad: **Alta**, **Media** o **Baja**. No he tocado poli0 ni publicado nada. Fecha: 3 de diciembre de 2026.

Contexto (ESPEC.md): app Android sin IA propia. Detecta movimiento (~1 min), coche, geovallas de 1 km y voz; envía eventos a un relé o webhook y recibe acciones del bot Acompañante. El bot solo acepta tareas de Sebas. WhatsApp nunca se envía solo. Los datos de ubicación solo los ve Sebas. poli0 es un e2-micro de 1 GB; el relé tiene que ser ligero. Nada se publica sin el visto bueno de Sebas.

He revisado también lo que ya hay en `aportes/` y el andamiaje de `app/` (Byte). Los hallazgos concretos de esos entregables van en cada apartado y, al final, en «Revisión de los aportes».

## Resumen

Lo más importante, por este orden:

1. **La app no debe mandar rastros de GPS.** El evento correcto es «he entrado en la zona X» (ids de sitios), no lat/lon ni distancias que permitan triangular. Hoy el protocolo oficial admite `ubicacion` en casi todos los eventos, y `Engine.onLocation` manda un evento `location` con coordenadas en cada comprobación.
2. **El relé no puede ser una puerta para inyectar tareas al bot.** Hay que quitar del canal `nueva_tarea_por_voz` / `task.utterance`. Las tareas solo entran en el chat de Sebas con el bot. El texto de la voz y los nombres de sitios se tratan como datos no confiables (riesgo de inyección en el modelo).
3. **El canal app → relé → bot necesita token por dispositivo, solo HTTPS, y protección ante reenvío.** El prototipo de Ayudante1 va bien encaminado (Bearer, hash del token, el bot es quien encola acciones). Faltan ventana de tiempo, firma o nonce, lista blanca de tipos, y borrar los cuerpos en SQLite cuando ya se han entregado.
4. **Sitios, personas (teléfonos), tareas y el token tienen que ir cifrados en reposo** en el móvil y en poli0. No en `/workspace` a la vista de otros bots.
5. **WhatsApp: solo abrir el chat con el texto escrito.** El código y el protocolo lo dicen bien; hay que cumplirlo también en notificaciones, en el coche y validando el teléfono.
6. **Al volante, no abrir WhatsApp ni ponerse a escuchar el micro hasta que baje o se detenga.** SafetyGate aún no mira `IN_VEHICLE`.
7. **Si el fabricante mata la app en segundo plano, no compensar con GPS continuo.** Mejor un aviso perdido que un rastro.

## Hallazgos (por prioridad)

### Alta

1. **Minimización de datos: mandar «entré en la zona X», no un rastro de GPS.**
   La ubicación se consulta en el móvil (tras ~1 min de movimiento, al bajar del coche o al saltar una geovalla) y se resuelve ahí contra las geovallas. Al canal solo debe salir algo del estilo `geofence_entrada` / `geofence_salida` con `id_sitio` (y, si hace falta, `en_coche`). No hace falta `ubicacion.lat/lon`, ni `precision_metros`, ni `proveedor`, ni `distancia_metros` en `sitios_candidatos`: con dos o tres distancias a sitios conocidos se aproxima la posición.
   **Hoy no se cumple.** En `aportes/acompanante`, `ubicacion` es un campo opcional de `movimiento_iniciado`, `movimiento_detenido`, `coche_inicio`, `coche_fin`, `geofence_entrada`, `geofence_salida` y `nueva_tarea_por_voz`. El latido, bien, dice explícitamente que no lleva coordenadas; ese debe ser el modelo del resto. En `app/`, `Engine.onLocation` hace `send(... EventType.LOCATION, lat, lng, accuracy)` en cada comprobación, y los `ARRIVAL` también llevan lat/lon. Eso es un rastro, aunque no sea un sondeo cada 30 minutos.
   **Qué hacer:** quitar `ubicacion` y `distancia_metros` de los esquemas (o dejarlos solo en una bandera de depuración, apagada en la build que use Sebas). En la app, no existe el evento `location` hacia el relé. El bot decide con ids de sitios y `en_coche`. La copia canónica de coordenadas, si hace falta para dibujar geovallas, puede vivir cifrada en el móvil; el bot no necesita el GPS en vivo.

2. **El relé no debe servir para inyectar tareas ni órdenes en el bot.**
   El requisito de Sebas es que Acompañante no acepte tareas de nadie más, y que su único trabajo sea este. Eso no puede quedar solo en una instrucción al modelo: tiene que cumplirse en el protocolo y en el relé.
   Hoy el protocolo oficial incluye `nueva_tarea_por_voz` (texto libre + ubicación opcional) y el provisional de Ayudante1 incluye `task.utterance`. El relé de Ayudante1, además, **acepta cualquier `type`** («se aceptan otros»). Quien robe el token del dispositivo, o quien consiga escribir en la bandeja de eventos, puede fabricar un dictado y hacer que el bot cree tareas, cambie sitios o prepare un WhatsApp.
   El principio 3 de `PROTOCOLO.md` («eventos autenticados de su dispositivo, o instrucciones en este chat») se queda corto: un evento autenticado no es lo mismo que una orden de Sebas. El micrófono puede oír a otra persona; un token robado no es Sebas.
   **Qué hacer:**
   - Lista blanca de eventos en el relé y en el bot: movimiento, coche, entrada/salida de zona, `respuesta_voz` ligada a una pregunta pendiente, `accion_resultado`, `latido`, `sincronizacion`. **Fuera** `nueva_tarea_por_voz` y `task.utterance`. Las tareas se apuntan solo en el chat de Sebas con el bot.
   - `respuesta_voz` va atada a un `id_pregunta` **aún pendiente**, con caducidad corta (la ventana de §5.4). Si no hay pregunta abierta, se descarta. Idealmente la app resuelve la opción en local (Ayudante2 ya tiene `AnswerMatcher`) y manda el `id` elegido; el transcrito, si se manda, no es una orden.
   - El bot trata nombres de sitios, transcritos y textos de eventos como datos, no como instrucciones (inyección de prompts).
   - Las acciones que mutan datos o abren WhatsApp (`actualizar_cache`, `actualizar_geofences`, `preparar_whatsapp`, `programar_recordatorio`, `avisar`) solo las encola el bot, con su token, nunca un dispositivo. Esto el relé de Ayudante1 ya lo hace (POST `/v1/actions` exige token del bot): hay que mantenerlo al integrar.
   - `id_usuario: "sebas"` en el sobre no autentica nada; es una etiqueta.

3. **Autenticación del canal y protección ante reenvío (replay).**
   Acuerdo de partida, que suscribo: token opaco por dispositivo, solo en `Authorization: Bearer`, nunca en la query ni en el JSON; solo HTTPS; el `device_id` del cuerpo tiene que coincidir con el token.
   El prototipo de Ayudante1 acierta en varias cosas: token `token_urlsafe(32)` (~256 bits), se muestra una vez, en disco solo el SHA-256, comparación en tiempo constante, registro y revocación solo con el token del bot, host por defecto `127.0.0.1`, TLS 1.2+ si está activo, tope de cuerpo e inbox, idempotencia por `id`, cabeceras `Cache-Control: no-store` y `nosniff`.
   **Huecos a cerrar antes de exponarlo en poli0:**
   - **Replay:** un `id` nuevo con el mismo cuerpo se acepta. `ts` solo se comprueba que no esté vacío. Hay que rechazar un `marca_tiempo` fuera de una ventana corta (p. ej. 2–5 min, con un poco de holgura de reloj) y no reutilizar `id` / `id_idempotencia` (esto último ya está). Mejor aún: HMAC-SHA256 del (timestamp, nonce o id, cuerpo) con el secreto del dispositivo, de coste ínfimo para el e2-micro.
   - **TLS obligatorio en el borde.** `RELAY_TLS` se puede apagar. En poli0: Caddy (o equivalente) termina HTTPS y el relé escucha solo en `127.0.0.1`. Nunca `0.0.0.0` en claro.
   - **Lista blanca de tipos**, no «se aceptan otros».
   - **Freno por token y por IP** (no solo inbox llena a 100, que es global en eventos y un solo dispositivo puede saturar al bot).
   - **La URL del canal no puede ser un cajón libre** que envíe el token a cualquier host. En Ajustes, o bien va fijada en la build / se elige de una lista corta, o se avisa con claridad si el host no es el esperado. Si alguien cambia la URL, se exfiltra el Bearer.
   - Emparejamiento: el token lo genera el bot o el relé (como ya hace `POST /v1/devices` con el token del bot), lo ve Sebas una vez, y se pega en la app. No va en el APK, ni en git, ni en un chat, ni en ejemplos.
   - Unificar de verdad el contrato: el protocolo oficial es `POST /v1/eventos` con respuesta síncrona de acciones; el relé actual es cola (`202` + `GET /v1/events` para el bot y `GET /v1/actions` para la app) y `Channel.kt` espera acciones en la respuesta del POST. Lo decide Byte, pero autenticación, HTTPS y anti-replay valen para los dos.

4. **Cifrado en reposo de sitios, personas, tareas y secretos.**
   En el móvil, hoy `acompanante.db` (Room) y el token en `SharedPreferences` `MODE_PRIVATE` van **en claro**. `allowBackup="false"` y `usesCleartextTraffic="false"` están bien y hay que mantenerlos. El token, teléfonos, coordenadas y textos de tareas deben cifrarse con una clave en el **Android Keystore** (AES-GCM; Room/SQLCipher o un envoltorio equivalente; el token no en un XML legible). Las sugerencias (`suggestions`) también.
   En poli0, `relay.db` guarda el **cuerpo entero** del evento (incluida la ubicación, si llega) y, tras `consumed=1`, **no lo borra**. Eso contradice el §10 de `PROTOCOLO.md` («el relé no persiste cuerpos con ubicación más allá de lo necesario para reenviar»). Hay que borrar o vaciar el cuerpo al entregar, con retención máxima corta de lo pendiente (horas, no semanas), y permisos 600 sobre el fichero. El token del bot, como en `env.example`, en fichero 600 o en el gestor de contraseñas, nunca en git.
   **No usar `/workspace/acompanante/datos/` como almacén canónico visible para otros bots.** Lo propone `PROTOCOLO.md` §10 y `DATOS.md` aún no está. Ese directorio, en este ordenador, lo pueden leer otros compañeros. Si el bot necesita una copia, que viva fuera del workspace compartido, cifrada o con permisos restringidos al bot, y sin historial de GPS.

5. **WhatsApp nunca se envía solo.**
   El protocolo (`preparar_whatsapp`, `instruccion_app: abrir_whatsapp_sin_enviar`, resultado `whatsapp_abierto_pendiente_envio`) y `WhatsApp.kt` / `ActionExecutor` van en la dirección correcta: intent a `com.whatsapp` / `wa.me`, Sebas pulsa Enviar. Hay que cerrar estos bordes:
   - Prohibido accesibilidad, listener de notificaciones, APIs no oficiales o pulsar Enviar por código.
   - Validar el teléfono en E.164 en la app, no solo en el esquema. En el esquema, `telefono` **debería ser obligatorio** (ahora no lo es, aunque la descripción diga que sin número no se emite la acción). El bot no inventa números.
   - No poner el texto del mensaje en la notificación ni en la pantalla de bloqueo (`ActionExecutor` hoy hace: «Toca para abrir WhatsApp con el mensaje escrito: $text»). Bastan un título neutro y el intent al pulsar. `VISIBILITY_PRIVATE` o un aviso que no se lea en la cerradura.
   - Si `en_coche`, no abrir WhatsApp: dejarlo en cola hasta que baje o esté quieto, y que Sebas pulse.
   - `sugerencia.propuesta` no se ejecuta en la app (el protocolo lo dice; hay que cumplirlo en `ActionExecutor`, que hoy aplica `PLACE_UPSERT` / `TASK_UPSERT` en cuanto llegan).

### Media

6. **Permisos mínimos y cómo pedirlos.**
   Declarar solo lo que se usa, y pedirlo en tiempo de ejecución con una pantalla que explique el para qué, nunca todo de golpe en el primer diálogo del sistema.

   | Permiso | Para qué | Cuándo pedirlo |
   |---|---|---|
   | `INTERNET` | Canal HTTPS | En el manifiesto (normal) |
   | `ACCESS_COARSE_LOCATION` y `ACCESS_FINE_LOCATION` | Comprobar si está en un radio de 1 km | Primera configuración, con texto claro; primero «mientras se usa la app» |
   | `ACCESS_BACKGROUND_LOCATION` | Geovallas con la app cerrada | **Después** de haber concedido la ubicación en uso, en un paso aparte. En Android 11+ casi siempre hay que mandar a Ajustes, a «Permitir todo el tiempo». No se puede pedir en el mismo diálogo que la ubicación en uso |
   | `ACTIVITY_RECOGNITION` | Movimiento de ~1 min y `IN_VEHICLE` | Tras explicarlo; no es ubicación |
   | `POST_NOTIFICATIONS` (Android 13+) | Avisos y el toque para abrir WhatsApp | Cuando vaya a hacer falta, o en esa misma guía inicial |
   | `RECORD_AUDIO` | Preguntar «¿a cuál vas?» y oír la respuesta | **Solo en el momento de escuchar**, no como requisito al instalar ni al primer arranque |
   | `RECEIVE_BOOT_COMPLETED` | Volver a registrar geovallas al reiniciar | Solo manifiesto. El receptor, si va `exported="true"`, debe comprobar la acción (el `BootReceiver` de Byte ya lo hace) y, mejor, declarar `android:permission="android.permission.RECEIVE_BOOT_COMPLETED"` |
   | `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_LOCATION` | Solo si hace falta un servicio visible para ubicación | Manifiesto y tipo en Android 10/14+. La notificación tiene que decir la verdad («Acompañante está atento a tus sitios») |
   | `FOREGROUND_SERVICE_MICROPHONE` | Solo durante una escucha breve, si de verdad corre en un FGS | **Nada de micro en segundo plano de forma continua** |

   **No pedir:** contactos, SMS, registro de llamadas, almacenamiento, cámara, accesibilidad, listener de notificaciones, `QUERY_ALL_PACKAGES`, superposición, ni `READ_PHONE_STATE` (Ayudante2 ya detecta una llamada por `AudioManager`, bien).
   `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` solo si `programar_recordatorio` no puede vivir con alarmas inexactas; si se pide, se explica.
   `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` se puede ofrecer con honestidad (la guía de Ayudante3 ya cubre el camino manual); no es un permiso para esconder.
   **Lo que ya está bien:** `Screens.kt` pide la ubicación en segundo plano en un paso distinto, con enlace a Ajustes en Android 11+, y `VoiceActivity` pide el micro al ir a escuchar. La guía, en cambio, mete el micro en «la primera vez que la abras»: conviene alinearla con el just-in-time. En el manifiesto de Byte faltan todavía los tipos de FGS si se usan. El servicio `VoiceForegroundService` de Ayudante2, con micro y pantalla apagada, solo debe arrancar en una escucha concreta y parar al terminar; no un «modo coche» que deje el micro abierto.

7. **Voz al volante.**
   Un radio de 1 km saltará a menudo todavía en marcha. Entonces:
   - Si `IN_VEHICLE`, no lanzar `preguntar_por_voz` ni abrir `VoiceActivity` ni WhatsApp. Diferir a `coche_fin` o a `STILL` (el protocolo ya tiene el motivo `en_coche_diferido` en `nada`: hay que usarlo de verdad). Una frase corta por el altavoz/Bluetooth, como mucho, y solo si no estorba.
   - Ventana de escucha breve (Ayudante2: 8 s, bien), con aviso de que está escuchando, y corte al timeout. Nunca escucha continua ni palabra de activación permanente.
   - No subir audio al relé: solo la opción elegida (o, como máximo, un transcrito corto atado a `id_pregunta`).
   - Preferir reconocimiento **en el dispositivo**. Ayudante2 ya tiene `preferOffline` y `EXTRA_PREFER_OFFLINE`; el `Listener.kt` de Byte aún no. `allowOnlineFallback = true` manda la voz a un servicio en la nube (normalmente Google): en la build de Sebas, mejor dejarlo en falso si el paquete offline de es-ES está instalado, y avisar si no lo está.
   - `SafetyGate` hace bien llamadas, No molestar, micro y que otra app esté grabando. **No mira si va en coche.** `speakOnlyWhenDriving` se guarda y no se usa; además el nombre no encaja con lo que queremos (no es «hablar solo al volante», es «no dialogar ni abrir WhatsApp hasta bajar»).
   - `FailPolicy.FIRST_OPTION` no debe ser el valor por defecto: si no se entiende, no hay que elegir un sitio y actuar.

8. **Batería y restricciones del fabricante (fiabilidad, no a costa de la privacidad).**
   Xiaomi, Samsung, Huawei, Oppo, etc. matan procesos en segundo plano: las geovallas y el Activity Recognition pueden dejar de disparar. La guía de Ayudante3 (secciones 5–8, dontkillmyapp) está muy bien y hay que seguirla. La app, si deja de recibir transiciones, **no debe caer a un sondeo frecuente de GPS**. Se avisa a Sebas («Acompañante no puede vigilar en segundo plano; revisa la batería de la app») y se espera. Las pruebas MOV-03, MOV-05, BAT y OEM del plan cubren esto: hay que tratarlas como criterio de salida, no como adorno.
   Sin `WAKE_LOCK` permanente. Tras `BOOT_COMPLETED`, re-registrar geovallas. Un FGS, si se usa, con notificación honesta, no como atajo invisible.

9. **Retención y contenido de los registros.**
   - En logcat, relé, bot y capturas: ni tokens, ni Bearer, ni lat/lon, ni teléfonos, ni textos de tareas, ni transcritos, ni el cuerpo de un WhatsApp. Un fallo puede decir `evento geofence_entrada no enviado`, no la coordenada.
   - El `log_message` del relé aún formatea la línea de petición por defecto (`requestline`), que incluye la query. Recortar a método + ruta sin query, como dice el comentario.
   - Borrar cuerpos entregados en `relay.db`. Retención de lo operativo: del orden de **7 días** como máximo, o menos; tope de disco (poli0 va justo).
   - Notificaciones: no filtrar tareas ni mensajes en la pantalla de bloqueo.
   - Builds de depuración, verbosas; la que use Sebas, no. Sin crash reporting de terceros con datos personales, salvo que él lo pida.
   - Sebas tiene que poder borrar sitios, tareas y el token (y, en el relé, revocar el dispositivo).

### Baja

10. Activar ofuscación / shrinking en `release` (`isMinifyEnabled` hoy es `false`).
11. `networkSecurityConfig` explícito, sin HTTP. Un hostname estable detrás de Caddy evite el lío de IPs de sslip.io; el *pinning* de certificados es frágil si la IP cambia.
12. Tiempo de permanencia (*dwell*) en la geovalla de 1 km, para no avisar al cruzar una carretera sin parar.
13. `FLAG_SECURE` en pantallas que muestren direcciones o el token, si no molesta al uso diario.
14. Unificar de una vez los tres dialectos de tipos (oficial en español, provisional de Ayudante1, `EventType` de Byte) antes de integrar. No es solo estética: un relé «tolerante» con tipos sueltos ensancha la superficie.
15. Escribir `DATOS.md` solo cuando el almacén no esté en un workspace compartido.

## Permisos: flujo recomendado en la app

1. Al abrir, una pantalla propia: para qué sirve Acompañante y qué va a pedir, con un paso por permiso (o grupos claros: ubicación / actividad / notificaciones; el micro, más tarde).
2. Ubicación en uso → cuando esté concedida, el paso de «todo el tiempo», con el texto legal/claro y, en Android 11+, el botón a Ajustes.
3. Actividad física y notificaciones, con una frase cada una.
4. Micro: solo al pulsar o al ir a preguntar de verdad. Si lo niega, que pueda elegir el destino con botones (VoiceActivity ya contempla el caso «sin permiso»).
5. Si niega o pulsa «Solo esta vez», no entrar en un bucle. Ofrecer el enlace a Ajustes, como ya hace `Screens.kt`.
6. Un estado visible de permisos que faltan (Ayudante3, sección 9, encaja aquí).

## Revisión de los aportes ya existentes

### Acompañante (`aportes/acompanante/`) — protocolo y esquemas

Bien: sobre con `id_idempotencia`, Bearer, HTTPS, WhatsApp sin envío automático, latido sin GPS, `en_coche_diferido`, `id_pregunta`, confirmación de sugerencias, ejemplos con coordenadas ilustrativas cerca de Ronda (no reales).
Ajustes necesarios: quitar o desactivar `ubicacion` / `distancia_metros` (hallazgo 1); retirar `nueva_tarea_por_voz` del canal (hallazgo 2); hacer obligatorio `telefono` en `preparar_whatsapp`; no proponer `/workspace/acompanante/datos/` como canónico compartido; el relé no debe ser un tubo ciego que reenvía cualquier tipo (el §2.1 dice que no interpreta el JSON: mejor que filtre tipos y no persista cuerpos, hallazgo 3–4). `DATOS.md` está citado y no está en el árbol.

### Ayudante1 (`aportes/ayudante1/`) — relé

Prototipo sólido para local: auth de dispositivo y de bot, hash, token de un solo vistazo, `127.0.0.1`, TLS opcional bien documentado en `env.example`, `.gitignore` de `*.db` y `.env`, logs sin cuerpo, tope de tamaño, 401 uniformes, tests de token revocado. Pendiente para poli0: anti-replay de verdad, lista blanca, TLS/bind, purga de cuerpos, rate limit, no dejar `RELAY_TLS=0` expuesto, y alinearse con el protocolo oficial (hoy las rutas y los tipos no coinciden). No desplegar todavía (eso es de Byte, y está bien que el aporte no lo haga).

### Ayudante2 (`aportes/ayudante2/`) — voz

Bien: reconocimiento on-device preferente, timeout corto, *biasing*, `SafetyGate` (llamada, DND, micro, otra app grabando), `AnswerMatcher` con tests, política por defecto `SILENT`. Pendiente: usar el estado de coche (el flag `speakOnlyWhenDriving` no se aplica); no dejar un FGS de micro abierto; Byte debería integrar este módulo en lugar de `Listener.kt` (que va a la nube sin `EXTRA_PREFER_OFFLINE`). La carpeta `tools/` (JDK, kotlinc) no es un entregable de producto; no la he auditado como código de la app.

### Ayudante3 (`aportes/ayudante3/`) — pruebas y guía

La guía de instalación (permisos, Xiaomi/Samsung/Huawei/Oppo/OnePlus, batería) es clara y útil. El plan cubre batería, 1 km, coche, movimiento sin sondeo periódico, voz, WhatsApp, permisos y OEM; MOV-03/MOV-05 son justos los que evitan el rastro de GPS.
Huecos: no hay un bloque de **seguridad del canal** (token mala → 401, replay, HTTPS, que no salgan coordenadas en los eventos, que `nueva_tarea_por_voz` no cree una tarea, que WhatsApp no se envíe solo — WAS-01 se queda en «se abre con el texto», no en «no hay envío automático»). La guía pide el micro en el primer arranque y la sección 11 de privacidad se queda corta (no dice que al bot solo salen eventos de zona, no un rastro). Conviene añadir las pruebas de la lista de abajo y no tratar un fallo de OEM como una razón para «mirar el GPS más a menudo».

### Moda (`aportes/moda/`)

Iconos, color y tipografía. Nada que objetar en seguridad o privacidad. Que el icono de notificación no sugiera un micro u ojo permanentes, si se puede.

### Andamiaje de Byte (`app/`, fuera de `aportes/`)

Lo cito porque ya ejecuta política de verdad: `allowBackup=false`, tráfico en claro prohibido, WhatsApp con paquete fijo y sin envío, BootReceiver que comprueba la acción, permisos de ubicación en dos pasos. Hay que corregir, antes de una build que use Sebas, el evento `location` con lat/lon, el token y la base en claro, las notificaciones que pegan el texto de WhatsApp o de las tareas, la falta de freno `inVehicle` en `Engine.onLocation`, `PLACE_UPSERT`/`TASK_UPSERT` aplicados al vuelo, y el desajuste de contrato con el relé y con el protocolo oficial.

## Decisiones que debe cerrar Byte (con Acompañante)

- Transporte definitivo: POST síncrono transparente, o cola de Ayudante1 con long-poll. Uno, no dos.
- Protocolo único (nombres de tipos, rutas, sobre).
- Dónde vive la copia canónica de sitios y tareas, **fuera** de un workspace compartido.
- Confirmar que las tareas solo se crean en el chat de Sebas con el bot (recomendación de esta revisión).
- Cómo se empareja y se rota el token del dispositivo (el `POST /v1/devices` de Ayudante1 vale como base).
- Hostname estable y terminación TLS en poli0, sin abrir el relé en claro.

## Lista de comprobación

Para Ayudante3 (ampliar el plan) y para las pruebas E2E cuando Byte tenga una build instalable. Sin fuerza bruta agresiva contra poli0.

**Permisos**

- [ ] El manifiesto no declara contactos, SMS, llamadas, accesibilidad, almacenamiento ni cámara.
- [ ] La ubicación en segundo plano se pide en un segundo paso, después de la ubicación en uso.
- [ ] El micro no se exige al primer arranque; si se niega, se puede elegir el sitio con botones.
- [ ] Un FGS, si existe, tiene tipo correcto y notificación honesta; el micro del FGS no queda abierto.

**Minimización y almacenamiento**

- [ ] En un trayecto real, los eventos hacia el relé no llevan `lat`/`lon` ni `distancia_metros` (comprobar el cuerpo en un relé de prueba, no en producción con logs compartidos).
- [ ] No existe un evento periódico de tipo `location` / rastro.
- [ ] En reposo no hay sondeo de GPS cada 30 min ni cada minuto (MOV-03, MOV-05).
- [ ] Si las geovallas mueren por el fabricante, la app no empieza a sondear el GPS; avisa y espera.
- [ ] Token, teléfonos, sitios y tareas no están en claro en `shared_prefs` ni en `acompanante.db`.
- [ ] `android:allowBackup="false"` y `usesCleartextTraffic="false"` siguen en la build que use Sebas.
- [ ] En poli0, `relay.db` no conserva cuerpos ya entregados; el fichero no es legible por otros usuarios.

**Canal (app → relé → bot)**

- [ ] Sin Bearer, o con un token inventado o revocado: 401 y el cuerpo se ignora.
- [ ] Un `device_id` que no coincide con el token: 403.
- [ ] El token no viaja en la URL ni aparece en logs, git, APK ni ejemplos.
- [ ] Solo HTTPS en el borde; HTTP a un host que no sea loopback falla.
- [ ] Un evento con `marca_tiempo` antiguo (p. ej. 1 h) o con `id` reutilizado se rechaza o se trata como duplicado, y no se reejecuta la acción.
- [ ] Un tipo fuera de la lista blanca (p. ej. `nueva_tarea_por_voz` o `task.utterance`) no crea tareas ni se reenvía al bot como orden.
- [ ] POST de acciones con el token del dispositivo (no el del bot) es 401.
- [ ] Cambiar la URL del canal a un host no previsto no se acepta en silencio (o no está permitido).
- [ ] Tras N eventos seguidos, hay 429 y el relé no se queda sin memoria.

**Tareas solo de Sebas**

- [ ] Una tarea dictada solo en el chat de Sebas con el bot aparece en la app (tras sync).
- [ ] El mismo texto, llegado como evento del relé, no crea la tarea.
- [ ] Una `respuesta_voz` sin `id_pregunta` vigente se descarta.
- [ ] Un nombre de sitio o un transcrito con pinta de instrucción no cambia la política del bot.

**WhatsApp**

- [ ] La acción abre el chat con el texto y **no** envía (hay que pulsar Enviar).
- [ ] Sin teléfono válido (E.164) no se abre WhatsApp.
- [ ] El texto del mensaje no aparece en la notificación ni en la pantalla de bloqueo.
- [ ] En `IN_VEHICLE` no se abre WhatsApp solo; queda pendiente hasta bajar o hasta que Sebas pulse.
- [ ] No hay código de accesibilidad ni de pulsado automático.

**Voz y coche**

- [ ] Con dos sitios y tareas, en coche, no se abre el reconocedor ni `VoiceActivity` hasta `coche_fin` o quieto.
- [ ] La escucha dura unos segundos y termina sola; no queda el micro activo.
- [ ] No se sube audio al relé.
- [ ] Si hay paquete offline, no se manda la voz a la nube en la build de Sebas.
- [ ] En una llamada o en No molestar, no habla ni escucha (`SafetyGate`).

**Registros y borrado**

- [ ] logcat y logs del relé, en un uso normal, no contienen token, coordenadas, teléfono ni transcrito.
- [ ] Se puede borrar un sitio y sus tareas en la app, y revocar el dispositivo en el relé; el token viejo ya no entra.

Nada de esto se publica ni se instala en el móvil de Sebas como versión final sin su visto bueno, y sin haber cerrado al menos todos los puntos de prioridad Alta.
