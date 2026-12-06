# Revisión final de seguridad y privacidad — Acompañante (versión integrada)

Para **Byte** y **Sebas**. Fecha: 3 de diciembre de 2026, 16:32 Europe/Madrid. No he desplegado nada ni he escrito a otros bots. No hay tokens ni contraseñas en este documento.

Alcance: app en `/workspace/acompanante/app` (APK debug ya compilado), relé en `/workspace/acompanante/relay` (incl. `DESPLIEGUE.md`), protocolo `acompanante.v1` documento 1.1.1 y apéndice «Funciones v1.1» de `ESPEC.md`. Contraste con la revisión anterior: `REVISION-SEGURIDAD-PRIVACIDAD.md`.

Pruebas: he pasado `python3 -m unittest test_relay` en el relé → **36 OK, 3 omitidas** (las que necesitan `jsonschema`). No he recompilado la app.

## Veredicto

- **Relé en poli0: apto**, si se sigue `DESPLIEGUE.md` al pie (usuario `acompanante`, directorios `700`, env y token de bot `chmod 600`, el proceso solo en `127.0.0.1:8790`, TLS en Caddy). No hay hallazgos **Alta** que lo bloqueen.
- **APK en el móvil: apto para una prueba privada** del APK *debug* que ya está compilado, con las reservas de abajo. **No es apto como APK de release ni para Play** hasta corregir el validador de Android Auto (hallazgo M1). Todavía no se ha probado en un móvil de verdad.

Nada de lo listado más abajo impide instalar el relé en poli0 ni, con esas reservas, cargar el APK debug en el teléfono de Sebas para probar. Lo que sí hay que corregir antes de una build de release o de dejar la app como uso diario largo es M1 y, conviene, M2 y M3.

## Lo que ya está bien (revisión anterior)

| Requisito | Estado |
|---|---|
| Sin lat/lon ni distancias en el canal; solo ids de zona | Cumple. Lista `PROHIBIDAS` en la app (`Proto.kt`) y en el relé; los constructores de `Eventos` no ponen coordenadas. El relé rechaza esas claves y tipos como `location`. |
| Sin tareas por el canal (`nueva_tarea_por_voz`, `utterance`) y lista blanca en el relé | Cumple. Tipos de evento cerrados en esquemas; tests del relé y de `ProtoTest` lo comprueban. Las tareas solo entran por `sync_snapshot`. |
| HMAC + timestamp ±5 min + nonce, URL fija, TLS | Cumple. Firma sobre ruta pública (con prefijo). URL del canal fija en `BuildConfig` (`https://35-209-151-232.sslip.io/acompanante`); no es editable en Ajustes. Debug y release llevan `usesCleartextTraffic=false`. El relé solo acepta HTTP en loopback (salvo `RELAY_ALLOW_PLAIN=1`). |
| Cifrado en el móvil (SQLCipher, token, preferencias sensibles) | Cumple. `EncryptedSharedPreferences` + Keystore para token, clave de firma, WhatsApp aplazado, teléfono de la pareja y punto de aparcamiento. Base `acompanante_enc.db` con SQLCipher. |
| El relé borra los eventos al entregarlos y las acciones al ack (o a 7 días) | Cumple para el webhook y el ack. `PRAGMA secure_delete=ON`. Ver M4 para la ruta extra `GET /v1/bot/pendientes`. |
| WhatsApp: nunca conduciendo; notificación sin el texto del mensaje; teléfono E.164 obligatorio | Cumple. `Policy.whatsappAhora`, `textoNotificacionWhatsApp`, validación del teléfono. Se aplaza hasta bajar del coche. |
| SafetyGate mira `IN_VEHICLE`, con excepción solo para la pregunta manos libres | Cumple. La excepción está en `App.kt`: `drivingProvider = { inVehicle && !handsFree }`. El interruptor en Ajustes está encendido por defecto. WhatsApp no usa esa excepción. |
| Reconocimiento offline y `allowOnlineFallback=false` | Parcial: el valor por defecto es correcto y no hay interruptor en la UI, pero ver M2. |
| Sin GPS continuo | Cumple. Solo `getCurrentLocation` / `lastLocation` al moverse ~1 min, al bajar del coche o al entrar en una geocerca. Si el fabricante mata la app, no se pasa a sondeo continuo. |
| Aparcamiento y rutinas aprendidas solo en el móvil, cifrados | Cumple. El punto va a preferencias cifradas; las visitas, a SQLCipher. Al canal, si se acepta una rutina, solo sale `{sitio_id, dia_semana}`. |

También está bien: `allowBackup="false"`; receptores de actividad, geocerca y elección con `exported="false"`; logs del relé sin cuerpos, tokens ni query (hay test); el token del dispositivo se guarda hasheado; emparejamiento con código de un uso, 10 min, y freno por IP; `GET /v1/salud` solo devuelve `{"ok": true}`.

## Hallazgos

### Alta

Ninguno que bloquee el despliegue del relé o una prueba privada del APK debug.

### Media

**M1. `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` no está limitado a debug.**
`CarApp.kt`, línea 16. El comentario dice «solo desarrollo», pero la función lo devuelve siempre, también en un build `release`. `CarService` está exportado (`AndroidManifest.xml`, líneas 44-49). En release (o en Play) hace falta una lista de hosts permitidos, o condicionar el `ALLOW_ALL` a `BuildConfig.DEBUG` / `FLAG_DEBUGGABLE`. Un host malicioso podría hacerse pasar por Android Auto; la plantilla actual solo muestra el estado (pausa / silencio / frase genérica), así que la exposición de datos es baja, pero el fallo es de diseño y **bloquea un APK de release**. No bloquea el relé. Para el APK debug de prueba en el teléfono es un riesgo residual: conviene corregirlo en la siguiente build (es un cambio de pocas líneas).

**M2. El reconocimiento de voz puede caer al motor por defecto aunque `allowOnlineFallback=false`.**
`SpeechListener.kt`, método `create()`, líneas 81-86. Si no hay reconocedor on-device (API < 31, o el fabricante no lo ofrece), se llama a `SpeechRecognizer.createSpeechRecognizer()` igual. `EXTRA_PREFER_OFFLINE` va a `true`, pero no todos los motores lo respetan: el audio podría salir del teléfono. El valor por defecto es el correcto y no hay interruptor en Ajustes. **No bloquea el despliegue.** Hay que devolver `NoRecognizer` cuando no hay motor on-device y el fallback está desactivado. En el móvil, si el reconocimiento on-device de español no está instalado, la pregunta por voz puede fallar (es lo deseable) o, peor, ir a la nube.

**M3. `relay.db` sigue en claro en poli0.**
`relay.py`, `Store.__init__` (aprox. líneas 172-188) y `entregar_bot` / cola de acciones. Los tokens van hasheados, pero los cuerpos de eventos y, sobre todo, de acciones (`preparar_whatsapp` lleva teléfono y texto) se guardan en SQLite sin cifrar hasta entregarlos o hasta 7 días. Lo mitigan el directorio `700`, el usuario `acompanante` y el borrado al entregar. Si se sigue `DESPLIEGUE.md`, **no bloquea el relé**. Sigue siendo un riesgo si alguien con root u otro proceso privilegiado lee el disco. Recomendación: `UMask=0077` en la unidad systemd y, cuando se pueda, cifrar la base o el volumen de datos.

**M4. `GET /v1/bot/pendientes`: la autenticación es correcta, pero la ruta no tiene pruebas y un GET borra datos.**
`relay.py`, líneas 491-493 y `eventos_pendientes()` (261-266).

- Autenticación: token de **bot** + HMAC + ventana de ±5 min + nonce. El token de un dispositivo no sirve (el `autenticar(..., "bot")` lo impide).
- No se leen «pendientes ajenos» en un sentido multi-inquilino: hay un solo usuario y un solo token de bot; la ruta devuelve los eventos de todos los dispositivos de esa instancia (aceptable aquí).
- Anti-repetición: el nonce se consume; un reenvío idéntico da 401.
- Límite: entran el freno por IP (300/min) y el del token de bot (120/min).
- Exposición: solo sobres de evento (ids de zona, sin GPS). Tras leerlos, se borran (`borrar=True`).
- Problemas: (1) un GET no debería borrar; si se pierde la respuesta, esos eventos no se pueden recuperar (un reintento con nonce nuevo devuelve lista vacía). Mejor un POST o un ack explícito. (2) **No hay ningún test** de esta ruta en `test_relay.py` (auth, replay, que el token de dispositivo no lea, borrado). **No bloquea el relé**, pero hay que añadir esas pruebas antes de fiarse de ella en producción y no usarla como camino normal (el normal es el webhook).

**M5. El webhook del bot no exige HTTPS.**
`relay.py`, `entregar_bot` (aprox. 321-335) y `cargar_cfg` (640). Si `RELAY_BOT_URL` es `http://...`, los eventos viajan en claro. **Condición de despliegue, no un fallo del código del relé en loopback:** la URL de la rutina del bot tiene que ser HTTPS (o loopback). Conviene rechazarlo en código.

### Baja

**B1.** En `DESPLIEGUE.md` sigue pendiente HSTS y cabeceras en Caddy. Recomendado al activar el snippet.

**B2.** La unidad systemd no pone `UMask=0077`. `os.makedirs(..., 0o700, exist_ok=True)` no corrige un directorio que ya exista con permisos más abiertos. Seguir el `install -d -m 700` del despliegue es obligatorio.

**B3.** `BootReceiver` está `exported="true"` (`AndroidManifest.xml`, líneas 52-54) sin `android:permission="android.permission.RECEIVE_BOOT_COMPLETED"`. En APIs recientes el sistema es quien envía ese broadcast; es defensa en profundidad.

**B4.** El APK entregado es *debug* (`versionName = "0.1.0-debug"`, `debuggable` por defecto). Con la depuración USB activa, otra sesión de adb puede inspeccionar el proceso. Vale para una prueba; no debe quedarse como app diaria. El `release` actual además tiene `isMinifyEnabled = false`.

**B5.** No hay *certificate pinning*; se confía en la CA de Let’s Encrypt vía Caddy. Aceptable en una IP propia; un MITM con un certificado confiado por el sistema pasaría.

**B6.** Los textos de recordatorios programados van en la base de WorkManager, que no usa SQLCipher. Riesgo bajo (datos locales, no el token).

**B7.** El widget de la pantalla de inicio muestra el texto de la próxima tarea (`Widget.kt`, líneas 25 y 30). Es el comportamiento pedido; quien añada el widget lo verá también en capturas o en un launcher.

**B8.** El servicio en primer plano declara tipo `location|microphone` mientras está activo (`AcompananteService.kt`, líneas 28-32), no solo mientras escucha. No graba en continuo, pero en algunos Android puede mostrarse el indicador de micrófono.

## Despliegue en poli0 (comprobado sobre el papel)

Lo previsto es sólido: usuario `acompanante` sin privilegios, `NoNewPrivileges`, `ProtectSystem=strict`, `ProtectHome`, `CapabilityBoundingSet=` vacío, techo de 64 M, escucha en `127.0.0.1:8790`, Caddy termina TLS en `35-209-151-232.sslip.io` y hace `reverse_proxy` al loopback. El relé se niega a escuchar fuera de loopback sin `RELAY_ALLOW_PLAIN`. `RELAY_TRUST_PROXY` solo mira `X-Forwarded-For` si el par es loopback.

Condiciones (ninguna es un «no despliegues», pero hay que cumplirlas):

1. Usuario, `700` en `/var/lib/acompanante-relay` y `/opt/acompanante-relay`, `600` en el env y en el fichero del token de bot.
2. No abrir el puerto 8790 al exterior.
3. TLS solo en Caddy; añadir HSTS cuando se pueda (B1).
4. `RELAY_BOT_URL` solo HTTPS (M5). Entregar el token de bot por un canal seguro, nunca por el chat.
5. Recomendable `UMask=0077` (M3, B2).

## Qué bloquea y qué no

| Qué | ¿Bloquea? |
|---|---|
| Instalar el relé en poli0 con el visto bueno de Sebas, siguiendo `DESPLIEGUE.md` y las condiciones de arriba | No |
| Instalar el APK **debug** en el móvil de Sebas para una prueba | No, con reservas (M1, M2, B4). Aún no hay prueba en un teléfono real. |
| Firmar un APK **release** o publicarlo (Play u otro) | **Sí: M1** (y conviene M2 y un build no `debuggable`, con minificado). |
| Usar `GET /v1/bot/pendientes` como camino habitual (en lugar del webhook) | No recomendable hasta tener pruebas y, mejor, un POST/ack (M4). |

