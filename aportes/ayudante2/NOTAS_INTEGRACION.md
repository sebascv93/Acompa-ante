# Módulo de voz en español — Notas de integración (Ayudante2)

Paquete: `com.acompanante.voz` (**suposición**: no existía código ni `aportes/` de otros cuando lo escribí; renombrar al paquete real de Byte). Suposiciones: Kotlin, minSdk 26, targetSdk 34/35, corrutinas. Sin UI: todo es manos libres.

## Archivos
| Archivo | Qué hace |
|---|---|
| `AnswerMatcher.kt` | **Lógica pura** (sin Android): normalización, Levenshtein, Jaro-Winkler, fonética española, solapamiento de tokens, ordinales, ninguno/otro/ambos/repite/cancela, sí/no. También `TextoHablado` (km→kilómetros). |
| `TtsSpeaker.kt` | TextToSpeech es-ES (cae a es-US/es-MX/es), cola, `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, foco `GAIN_TRANSIENT_MAY_DUCK`, detecta datos de voz que faltan, prefiere voz offline. |
| `SpeechListener.kt` | Un `SpeechRecognizer` por escucha. API 31+: `createOnDeviceSpeechRecognizer`; si no, normal con `EXTRA_PREFER_OFFLINE`. Fallback a online si falta el idioma offline (configurable). `EXTRA_BIASING_STRINGS` en API 33+. |
| `SafetyGate.kt` | No habla/escucha en llamada (`AudioManager.mode`), con No molestar, sin permiso de micro o si otra app graba. |
| `DisambiguationDialog.kt` | Flujo `Flow<DialogEvent>`: pregunta → escucha → interpreta → confirma si dudoso → `DisambiguationResult`. |
| `VoiceManager.kt` | **Fachada**. `VoiceManager.get(ctx)`. |
| `VoiceConfig.kt` | Ajustes + persistencia (SharedPreferences). |
| `VoiceForegroundService.kt` | Servicio en primer plano `location|microphone` (opcional, ver abajo). |
| `AndroidManifest.snippet.xml`, `gradle.snippet.kts` | Para fusionar. |
| `src/test/.../AnswerMatcherTest.kt` | 23 tests JUnit. |

## Uso
```kotlin
val voz = VoiceManager.get(context)
voz.init()                                   // una vez; devuelve TtsStatus (Ready / MissingLanguageData / EngineUnavailable)

// 1) Leer un aviso (false si no se pudo/debió hablar)
voz.announce("Tienes una tarea en casa de papá: comprar pan")
voz.announceAsync("…", urgent = true)        // desde BroadcastReceiver/servicio

// 2) Varios sitios a < 1 km con tareas (ordenar ANTES por prioridad/nº de tareas; la 1.ª es la "por defecto")
val r = voz.askDestination(listOf(
    VoiceOption(id = "loc1", name = "Casa de papá", aliases = listOf("papá", "mi padre")),
    VoiceOption(id = "loc2", name = "Cliente Pérez", aliases = listOf("Pérez")),
))
when (r) {
    is DisambiguationResult.Selected -> avisarSolo(r.option.id)      // r.how = NAME/ORDINAL/CONFIRMED/DEFAULT
    is DisambiguationResult.All -> avisarDeTodas()
    DisambiguationResult.None, DisambiguationResult.Cancelled -> {}  // no avisar
    is DisambiguationResult.Failed, is DisambiguationResult.Unavailable -> { /* silencio; opcional: notificación normal */ }
}
// Variante observable (para mandar eventos "respuesta de voz" al bot): voz.disambiguate(options).collect { … }
```
Prompts: 2 opciones → «¿Vas a Casa de papá o a Cliente Pérez?»; 3 → «¿Vas a A, B o a C?»; >3 → solo las `maxOptionsSpoken` (3) + «¿U otro?». Reintento: «No te entendí. Di el primero o el segundo.» Si la coincidencia es dudosa (<0,95) pregunta «¿Casa de papá?» y espera sí/no. Se entiende: nombre completo o parcial, alias, «a casa de papá», «el primero/la segunda/el último/dos», «ninguno/otro sitio», «los dos», «repite», «cancela».

**Cada `VoiceOption.name/aliases` debe ser lo que el usuario diría** (con la persona asociada: alias «papá»). Evitar dos ubicaciones con el mismo nombre.

## Conducción segura (comportamiento por defecto)
- Sin interacción con pantalla; frases cortas; máx. 2 intentos (`maxAttempts`), luego `FailPolicy.SILENT` (configurable: `FIRST_OPTION`, `ALL`).
- No habla ni escucha en llamada/timbre/VoIP, con No molestar (`respectDnd`), ni si otra app está grabando. Si otra app pide foco de audio (pérdida), se calla.
- El reconocimiento arranca 350 ms después de que acabe el TTS (evita oírse a sí mismo).
- Todo es configurable con `voz.updateConfig(...)`: `enabled`, intentos, timeout, confirmar, offline/online, DND, política de fallo, velocidad. Falta `speakOnlyWhenDriving` conectarlo: **lo debe aplicar quien llama** (Byte sabe si IN_VEHICLE), el módulo no lo comprueba.
- Privacidad: con `allowOnlineFallback=true` el audio puede ir a los servidores del motor de reconocimiento (Google) si no hay modelo offline. Ponerlo en `false` para nunca enviar audio (puede dejar de funcionar sin paquete offline). Los nombres de ubicaciones se pasan solo como sesgo (`BIASING_STRINGS`) al reconocedor; **no se registra ni se envía nada al bot desde este módulo** (eso lo decide Byte con los `DialogEvent`/`DisambiguationResult`). Revisión de Lumi.

## Micrófono con pantalla apagada: restricciones Android 14+ (importante)
1. Reconocer voz es acceso al micrófono: necesita permiso `RECORD_AUDIO` (en tiempo de ejecución, pedido con la app visible, no conduciendo).
2. Android 14 (targetSdk 34) obliga a declarar `foregroundServiceType` y el permiso `FOREGROUND_SERVICE_<TIPO>`. Tipos: `location` (geofences/ubicación) y `microphone` (escucha).
3. **Un servicio en primer plano de tipo `microphone` (y también `camera`) solo puede iniciarse cuando la app está en primer plano/visible** (o alguna excepción concreta: p. ej. pulsar una acción de notificación, servicio iniciado por PendingIntent del sistema, etc.). Arrancarlo desde un `BroadcastReceiver` de geofence o desde segundo plano lanza `SecurityException`/`ForegroundServiceStartNotAllowedException`. No te salva tener `ACCESS_BACKGROUND_LOCATION`.
4. Si el servicio YA está en marcha con tipo `microphone` (iniciado con la app visible), conserva el acceso con la pantalla apagada y en segundo plano. **Estrategia recomendada:** al activar el modo coche / abrir la app / pulsar «Empezar a moverme» → `VoiceForegroundService.start(ctx, withMic = true)` (o añadir `microphone` al tipo del servicio de ubicación de Byte) y mantenerlo mientras dure el trayecto.
5. **Degradación:** si el aviso por geofence ocurre sin ese servicio con micrófono (`VoiceForegroundService.micActive == false`), NO se puede escuchar: solo se puede hablar (TTS no necesita micro). Opciones: (a) leer el aviso de la ubicación con mayor prioridad por defecto o ambas; (b) notificación con acción «Responder» (el toque da la excepción para abrir el micro) — **no** es manos libres, inapropiado conduciendo; (c) botón de auriculares/Android Auto, fuera de alcance. `askDestination` ya devuelve `Unavailable`/`Failed` y el llamador aplica su política.
6. Android 15: el tipo `microphone` no puede iniciarse desde `BOOT_COMPLETED`; no hay timeout para `location`/`microphone` (sí para `dataSync`/`mediaProcessing`). Android 12+ restringe arrancar cualquier servicio en primer plano desde segundo plano (hay excepciones, p. ej. geofences/transición de actividad con permiso de ubicación en segundo plano para tipo `location` — **verificar con Ayudante3 en dispositivo**).
7. Ahorro de batería: con el micro abierto el indicador de privacidad de Android 12+ se muestra (punto verde) — es normal y solo durante la escucha (~10 s).
8. Google Play: declarar el uso de `microphone`/`location` FGS en el formulario de "Foreground service permissions" si se publica.

*Estas reglas son de memoria de la documentación de Android; no las he podido probar en dispositivo. Verificar en un Android 14/15 real.*

## Puntos abiertos para Byte
1. Paquete real, minSdk y versión de Kotlin/corrutinas. ¿Ya hay servicio en primer plano de ubicación? (entonces no usar `VoiceForegroundService`, solo añadir `microphone`).
2. ¿Quién arranca la pregunta: receptor de geofence → `VoiceManager.askDestination`? Debe correr en un hilo con corrutina viva (servicio en primer plano), no en `goAsync` de 10 s del receptor.
3. Datos de voz/idioma: si `init()` da `MissingLanguageData`, mostrar aviso en la app (parado) con `installTtsDataIntent()`. Necesario también paquete offline de reconocimiento es-ES (Ajustes → Idioma → Voz → Reconocimiento sin conexión). Se puede comprobar ya en dispositivo: `SpeechRecognizer.isOnDeviceRecognitionAvailable` (API 31+).
4. Cómo reportar al bot la respuesta de voz (evento del protocolo de Acompañante): propuesta `{ "type":"voice_answer", "chosen_id":"loc1", "how":"NAME|ORDINAL|CONFIRMED|DEFAULT|NONE|FAILED" }`, sin audio ni texto reconocido.
5. Con varios sitios y tareas, ordenar las opciones por prioridad: la primera es la usada por `FIRST_OPTION`.
6. Altavoz/Bluetooth: el uso NAVIGATION_GUIDANCE sale por el altavoz del móvil o el Bluetooth del coche; no he probado ruteo A2DP/SCO. Con el micrófono Bluetooth SCO (manos libres) podría hacer falta `setCommunicationDevice`.

## Qué se ha probado y qué NO
- **Compilado y probado (JVM):** `AnswerMatcher.kt` + `AnswerMatcherTest.kt` con Kotlin 1.9.24 / JDK 17 / JUnit 4.13.2 → 23 tests OK. Comando en `COMO_PROBAR.md`.
- **NO compilado, NO probado:** `TtsSpeaker`, `SpeechListener`, `SafetyGate`, `DisambiguationDialog`, `VoiceManager`, `VoiceForegroundService`, `VoiceConfig` (no hay Android SDK en la caja). Pueden tener errores de compilación menores. No probado en dispositivo: foco/duck, reconocimiento offline, es-ES, pantalla apagada, DND, llamadas, Bluetooth, restricciones Android 14/15, calidad de reconocimiento real (los tests usan texto, no audio; los umbrales 0,80/0,95/margen 0,05 son estimaciones por ajustar con voz real).
- Limitaciones conocidas del matcher: «el otro» → desconocido (repregunta); b/p, d/t confundidos no se corrigen; nombres extranjeros dependen del ASR; `ñ` se compara como `n`.
