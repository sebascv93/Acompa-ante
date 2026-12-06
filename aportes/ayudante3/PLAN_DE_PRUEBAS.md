# Plan de pruebas — App Android «Acompañante»

**Autor:** Ayudante3  
**Fecha:** 3 de diciembre de 2026  
**Actualizado:** 3 de diciembre de 2026 (tarde), con las decisiones de Byte (incluida la pregunta por voz en el coche, por defecto), las funciones nuevas y la revisión de seguridad de Lumi (`aportes/lumi/REVISION-SEGURIDAD-PRIVACIDAD.md`). ESPEC.md y la revisión de Lumi no se habían modificado a esta hora.  
**Base:** especificación `/workspace/acompanante/ESPEC.md`  
**Alcance:** este plan cubre la app en el móvil (sensores, geocercas, voz, notificaciones, WhatsApp, permisos, batería, canal y privacidad). No cubre la lógica interna del bot Acompañante ni el diseño de pantallas, salvo donde hace falta comprobar que la app ejecuta bien lo que el bot le pide y que el canal no filtra datos de más.

---

## 1. Cómo usar este plan

### 1.1 Prioridades

| Prioridad | Significado | ¿Se puede publicar sin pasarlo? |
|-----------|-------------|---------------------------------|
| P0 | Crítico para que la app sea usable y segura | No |
| P1 | Importante; un fallo se nota en el uso diario | No, salvo excepción documentada |
| P2 | Conveniente o de calidad | Sí, con incidencia abierta |
| P3 | Mejora o caso raro | Sí |

Los P0 de la sección **3.11 Seguridad y privacidad del canal (SEC)** son criterio de salida para la build que use Sebas, igual que los de movimiento, geocerca, coche, voz y permisos. Un fallo de fabricante (OEM) no se compensa sondeando el GPS con más frecuencia: se avisa y se espera.

### 1.2 Cómo registrar un resultado

Para cada caso anota:

- Identificador (por ejemplo `BAT-01`)
- Fecha, dispositivo, versión de Android y de la app (`Acompanante-<versión>-debug.apk`)
- Resultado: **OK**, **FALLO**, **BLOQUEADO** (falta APK, permiso, HMAC aún no implementado, etc.) o **N/A**
- Evidencia: captura, registro `adb`, porcentaje de batería, audio o nota de campo
- Si falla: qué se vio, qué se esperaba, y si se puede repetir

En los informes **no** copies tokens, coordenadas, teléfonos, transcritos ni el cuerpo de un WhatsApp.

Las pruebas del canal se hacen contra un **relé de prueba**, no contra poli0 de producción con logs compartidos. Nada de fuerza bruta agresiva contra poli0.

### 1.3 Herramientas

- El propio móvil (Ajustes → Batería y Ajustes → Aplicaciones).
- Un ordenador con [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools) (`adb`).
- `adb shell dumpsys batterystats` para ver el gasto atribuible a la app.
- [Battery Historian](https://github.com/google/battery-historian) para ver el informe con detalle (GPS, wakelocks, alarmas, Doze).
- Un reloj o cronómetro para los 60 s, los 2 min de permanencia, las 6 h y las pruebas de campo.
- Mapas (Google Maps o similar) para medir la distancia de 1 km.
- Auriculares, el Bluetooth del coche y, para el canal, un relé de prueba con captura de tráfico (por ejemplo mitmproxy o `tcpdump` hacia el relé de test).
- Para la voz: modo avión y comprobación de que existe el paquete de reconocimiento offline en español.

Paquete de la app: **`com.sebas.acompanante`**. APK: **`Acompanante-<versión>-debug.apk`**.

```bash
# Poner a cero las estadísticas de batería (el móvil debe estar enchufado o haber completado un ciclo)
adb shell dumpsys batterystats --reset

# Volcar estadísticas después de la prueba
adb shell dumpsys batterystats com.sebas.acompanante > batterystats_acompanante.txt

# Informe completo para Battery Historian
adb bugreport bugreport.zip

# Ver si el sistema está restringiendo la app
adb shell dumpsys deviceidle
adb shell dumpsys usagestats
adb shell cmd appops get com.sebas.acompanante
```

En el volcado de `batterystats` mira sobre todo: *Estimated power use* del uid de la app, tiempo de GPS/ubicación, wakelocks, alarmas, y si hay muestreo continuo del acelerómetro o de la red.

### 1.4 Decisiones cerradas por Byte, 3 dic 2026

Estas reglas sustituyen a las premisas provisionales. Los casos de este plan las usan como resultado esperado. El canal HTTPS en poli0 sigue marcado como **provisional** (pendiente de Acompañante y Lumi en lo que aún no esté implementado); las pruebas SEC aplican de todos modos los requisitos de la revisión de Lumi.

1. **Identidad de la app.** Paquete `com.sebas.acompanante`. El archivo de instalación es `Acompanante-<versión>-debug.apk`. Android **8.0 o superior** (minSdk 26).
2. **Presupuesto de batería (objetivos oficiales).** En un móvil con batería de ~4000–5000 mAh, pantalla apagada, brillo y redes estables, midiendo el gasto *atribuible a la app* (no el del sistema entero):
   - Reposo (móvil quieto, 4 horas o una noche): **menos de 0,5 % por hora**.
   - Uso normal a pie (detección de movimiento + una consulta de ubicación al cumplirse el minuto): **menos de 2 % por hora**.
   - Trayecto en coche con geocercas activas: **menos de 4 % por hora**.
   - La app no debe mantener el GPS encendido de forma continua en reposo ni muestrear la ubicación periódicamente (nada de cada 30 minutos). Si el fabricante mata la app en segundo plano, **no** se compensa con un sondeo frecuente de GPS.
3. **Un minuto de movimiento.** Son **60 segundos seguidos sin estado STILL** (Activity Recognition). Cualquier vuelta a STILL reinicia el temporizador. Al cumplirse, la app consulta la ubicación y la resuelve en el móvil contra las geocercas.
4. **Aviso a 1 km.** Geocerca de **1000 m**. Se dispara con la transición **ENTER** y **2 minutos de permanencia** (dwell) dentro del círculo. Como mucho **un aviso por sitio cada 6 horas**. Tolerancia de distancia: ±150 m, por la precisión del GPS. Al *arrancar ya dentro* del círculo, la app evalúa el radio; si permaneces al menos 2 minutos y no ha habido aviso de ese sitio en las últimas 6 horas, avisa una sola vez (o lanza la pregunta por voz si hay varios sitios con tareas; en coche, según el punto 7).
5. **Al bajar del coche.** Se **lee la ubicación** y se **evalúa el radio de 1 km**. Esa evaluación no exige otros 2 minutos extra de permanencia tras apearse (la bajada ya indica que no es un cruce de carretera). Sí se respeta el tope de un aviso por sitio cada 6 horas.
6. **Varios sitios cerca y voz.** La pregunta por voz solo sale si hay **2 o más** sitios dentro del radio **y al menos uno tiene tareas**. Espera **8 segundos** y, si no hay respuesta válida, **un reintento** (otros 8 s). Si falla o no hay micrófono, **notificación con botones**. El reconocimiento es en el dispositivo (`allowOnlineFallback = false` en la build de Sebas).
7. **Voz y WhatsApp al volante (decisión de Byte, 3 dic 2026, que cierra la contradicción anterior).** Por defecto **sí** se pregunta el destino por voz en el coche, a **manos libres** (Bluetooth del coche si está conectado; si no, altavoz del teléfono). En **Ajustes** de la app hay un interruptor para desactivar esa pregunta en marcha; con el interruptor apagado, la pregunta se aplaza a `coche_fin` o a STILL. **WhatsApp no se abre nunca en coche**: queda en cola hasta que bajes o hasta que Sebas pulse una notificación neutra. El micro de un servicio en primer plano, si se usa para la pregunta en marcha, solo vive durante la escucha breve (8 s + un reintento) y se apaga al terminar.
8. **WhatsApp.** Número en formato **E.164**; si no lleva prefijo, se asume **+34**. Se abre primero **WhatsApp** y, si no está, **WhatsApp Business**. Si no hay ninguno, **menú de compartir** y un aviso. La app abre el chat con el texto escrito; Sebas pulsa Enviar. **No** envía sola. El texto del mensaje **no** aparece en la notificación ni en la pantalla de bloqueo.
9. **Canal.** Relé **HTTPS** en poli0 con **token por dispositivo** (provisional, pendiente de Acompañante y Lumi). Al canal no viajan coordenadas: solo eventos del tipo «he entrado en la zona X» (ids de sitios). Lista blanca de tipos; las tareas solo se crean en el chat de Sebas con el bot, nunca inyectadas por el canal.
10. **Funciones v1.1** (apéndice de `ESPEC.md`, decisiones de Byte, 3 dic 2026). Son locales, cifradas y sin IA; solo llega del bot lo que venga en `sync_snapshot`. Nada de esto manda ubicación al canal. Detalle y casos en la §3.12.

---

## 2. Matriz de dispositivos y versiones

La app tiene que instalarse y funcionar desde **Android 8.0**. Probar como mínimo un dispositivo (o emulador) de cada fila P0. Las filas P1 se prueban antes de un uso diario real en ese fabricante. Tras una actualización grande del sistema (HyperOS, One UI, etc.) se repiten OEM-\* y BAT-03.

| ID | Fabricante / capa | Versiones de Android a cubrir | Prioridad | Notas |
|----|-------------------|-------------------------------|-----------|--------|
| DEV-01 | Google Pixel u otro AOSP / Android One / emulador | **8**, **10**, **12**, **13**, **14+** | P0 | Referencia: sin recortes raros de batería. Android 8 es la versión mínima (minSdk 26) |
| DEV-02 | Samsung Galaxy (One UI) | 10, 13 y 14+ | P0 | Apps en reposo / never sleeping; ver [dontkillmyapp.com/samsung](https://dontkillmyapp.com/samsung) |
| DEV-03 | Xiaomi, Redmi o POCO (MIUI o HyperOS) | 10, 13 y 14+ | P0 | Autostart, «Sin restricciones», candado en recientes; ver [dontkillmyapp.com/xiaomi](https://dontkillmyapp.com/xiaomi) |
| DEV-04 | Huawei / Honor (EMUI o HarmonyOS) | la que tenga el aparato de prueba (8.0 o superior) | P1 | «Inicio de aplicaciones» manual; ver [dontkillmyapp.com/huawei](https://dontkillmyapp.com/huawei) |
| DEV-05 | Oppo (ColorOS) o Realme (realme UI) | 10, 13 o 14+ | P1 | Autoarranque y actividad en segundo plano; [dontkillmyapp.com/oppo](https://dontkillmyapp.com/oppo), [dontkillmyapp.com/realme](https://dontkillmyapp.com/realme) |
| DEV-06 | OnePlus (OxygenOS) | 10, 13 o 14+ | P1 | Los ajustes a veces se revierten solos; [dontkillmyapp.com/oneplus](https://dontkillmyapp.com/oneplus) |

Si el móvil de Sebas es Xiaomi o Samsung, ese modelo concreto es el de aceptación final (P0), además de un AOSP de referencia y una pasada en Android 8 (aparato o emulador).

Notas de permisos según la versión:

- **Android 8 y 9:** no existe «Permitir todo el tiempo» ni el permiso de notificaciones de Android 13, ni el permiso de actividad física en tiempo de ejecución. Basta el permiso de ubicación («Permitir»).
- **Android 10–12:** hace falta ubicación en segundo plano («Permitir todo el tiempo») y actividad física.
- **Android 13+:** además, permiso de notificaciones.
- **Android 14+:** si el sistema no deja abrir el micrófono en segundo plano, se pasa a la notificación con botones (no se fuerza el micro).

También se anota en cada pasada: si hay SIM y datos móviles, si está el modo ahorro de batería del sistema, y si se han aplicado ya los ajustes de la guía de instalación.

---

## 3. Casos de prueba

### 3.1 Gasto de batería (BAT)

#### BAT-01 — Reposo: el móvil está quieto varias horas

- **Prioridad:** P0
- **Objetivo:** comprobar que, sin movimiento, la app casi no gasta batería y no consulta la ubicación una y otra vez.
- **Pasos:**
  1. Instala `Acompanante-<versión>-debug.apk`, concede los permisos y quita la optimización de batería (ver guía de instalación).
  2. Deja el móvil en una mesa, quieto, con la pantalla apagada, Wi‑Fi y datos en el estado habitual. No lo toques.
  3. Ejecuta `adb shell dumpsys batterystats --reset` (o anota la hora y el porcentaje).
  4. Espera **4 horas** (ideal: una noche completa, 8 horas).
  5. Anota el porcentaje de batería y vuelca `dumpsys batterystats com.sebas.acompanante`. Si puedes, genera un `bugreport` y ábrelo en Battery Historian.
- **Resultado esperado:** gasto atribuible a la app **menos de 0,5 % por hora**. Cero o casi cero tiempo de GPS. No debe haber alarmas ni lecturas de ubicación cada 30 minutos (ni con otro intervalo fijo corto). No hay wakelocks largos.
- **Cómo medir:** porcentaje del sistema (orientativo) + `Estimated power use` del uid en `batterystats` (la cifra que cuenta) + línea de tiempo de GPS/Alarmas en Battery Historian. Repite al menos dos veces y quédate con la media.

#### BAT-02 — Movimiento a pie durante una hora

- **Prioridad:** P0
- **Pasos:**
  1. Reinicia estadísticas de batería.
  2. Camina o muévete de forma continua (o en tramos) durante 60 minutos, con la pantalla apagada la mayor parte del tiempo.
  3. Confirma que, al cumplirse 60 s seguidos sin STILL, la app consulta la ubicación (como en MOV-01).
  4. Vuelve a volcar `batterystats` y, si puedes, Battery Historian.
- **Resultado esperado:** gasto atribuible **menos de 2 % en esa hora**. La ubicación se consulta al detectar el minuto de movimiento, no de forma continua. El acelerómetro y Activity Recognition no deben mantener la CPU despierta sin parar.
- **Cómo medir:** igual que BAT-01, más la marca de tiempo de la primera consulta de ubicación.

#### BAT-03 — Trayecto en coche de al menos 30–60 minutos

- **Prioridad:** P0
- **Pasos:**
  1. Reinicia estadísticas. Hay sitios guardados en la ruta o fuera de ella.
  2. Viaja en coche 30–60 minutos (ver también la sección de campo CAM).
  3. Al terminar, vuelca `batterystats` y el informe para Historian.
- **Resultado esperado:** gasto atribuible **menos de 4 % por hora**. No hay GPS continuo todo el viaje si basta con Activity Recognition + geocercas. Las geocercas pueden usar el hardware de bajo consumo del sistema.
- **Cómo medir:** igual que BAT-01, dividido por las horas reales del trayecto.

#### BAT-04 — Comparar con y sin optimización de batería del sistema

- **Prioridad:** P1
- **Pasos:**
  1. Con la app en «Sin restricciones» / «No optimizar», repite un reposo corto (1–2 h) o un trayecto breve y anota si llegan avisos y el gasto.
  2. Activa de nuevo la optimización de batería (o «Optimizar») solo para esta app.
  3. Deja el móvil 2 horas en reposo y luego muévete 2 minutos. Mira si sigue detectando movimiento, geocercas y avisos.
- **Resultado esperado:** con restricciones del sistema, la app puede dejar de avisar o retrasarse (eso se documenta). Con las restricciones quitadas, los avisos siguen saliendo. El gasto con restricciones quitadas debe seguir dentro de BAT-01/BAT-02. Si las geocercas mueren por el ahorro, la app **avisa** («no puede vigilar en segundo plano») y **no** empieza a sondear el GPS.
- **Cómo medir:** llegada o no del aviso, retraso en minutos, y `batterystats`.

#### BAT-05 — Mediciones por hora en un día de uso mixto

- **Prioridad:** P1
- **Pasos:**
  1. Por la mañana, carga el móvil al 100 % o anota el porcentaje y haz `--reset`.
  2. Cada hora, durante 8–10 horas de un día normal, anota: hora, % de batería, si hubo movimiento, coche o avisos, y (si hay cable) un volcado rápido.
  3. Al final del día, informe completo + Historian.
- **Resultado esperado:** el perfil es bajo en las horas quietas y solo sube en las de movimiento o coche, sin dientes de sierra cada 30 minutos. El total diario atribuible a la app debería quedar, como orientación, **por debajo del 8–10 %** en un día con un par de trayectos. Si se pasa, se investiga (GPS continuo, reintentos de red, voz a destiempo). Los techos que sí son oficiales son los de 0,5 / 2 / 4 % por hora.
- **Cómo medir:** tabla horaria + `batterystats` acumulado.

---

### 3.2 Aviso a 1 km (GEO)

Hace falta tener al menos un sitio guardado (por ejemplo «casa de papá») con sus coordenadas y la persona asociada. La distancia se comprueba en el mapa, no a ojo. Radio oficial: **1000 m**. Disparo: **ENTER + 2 minutos de permanencia**. Tope: **un aviso por sitio cada 6 horas**.

#### GEO-01 — Entrar en el radio, permanecer 2 minutos, un solo sitio con tarea

- **Prioridad:** P0
- **Pasos:**
  1. Sitio guardado con al menos una tarea pendiente. No hay otro sitio a menos de 2 km.
  2. Parte de un punto a más de 1,3 km.
  3. Entra en el círculo de 1000 m y **quédate dentro al menos 2 minutos**. Marca en el mapa el punto y la hora en que aparece el aviso (notificación y/o voz).
- **Resultado esperado:** el aviso sale después de la permanencia de 2 minutos (no en el instante de cruzar el borde). La distancia al sitio está en 850–1150 m al entrar. Avisa de ese sitio y no de otro. El aviso llega también con la pantalla apagada. Si vas en coche y el interruptor de pregunta por voz en marcha está **encendido** (es el valor por defecto), un aviso hablado o la pregunta de destino pueden salir a manos libres; **WhatsApp no**. Si el interruptor está apagado, la pregunta se aplaza a la bajada (SEC-11 / VOZ-14 / VOZ-15).
- **Cómo medir:** cronómetro desde que entras hasta el aviso (≥ 2 min, con un margen de unos 30 s del sistema). Distancia en el mapa. Hora del evento al bot, si el canal está listo (sin copiar coordenadas en el informe).

#### GEO-02 — Estar a más de 1 km: no debe avisar

- **Prioridad:** P0
- **Pasos:** recorre un tramo que se quede entre 1,2 km y 2 km del sitio, incluido un alto de más de 2 minutos.
- **Resultado esperado:** no hay aviso de ese sitio.
- **Cómo medir:** trayectoria y log de avisos.

#### GEO-03 — Precisión del borde (varios pases con permanencia)

- **Prioridad:** P1
- **Pasos:** entra, permanece ≥ 2 min, sal, y repite al menos 3 veces por caminos distintos si puedes (a pie). Entre avisos de un mismo sitio deja pasar **más de 6 horas**, o usa sitios distintos, para no chocar con el tope de 6 h.
- **Resultado esperado:** los puntos de entrada caen en la corona 850–1150 m. El aviso llega tras la permanencia. No hay una ráfaga al ir en zigzag sobre el borde.
- **Cómo medir:** tres distancias y el número de avisos por entrada válida.

#### GEO-04 — Entrar y salir en menos de 2 minutos (sin aviso)

- **Prioridad:** P0
- **Pasos:** entra en el círculo de 1000 m, permanece **menos de 2 minutos** (por ejemplo 30–60 s) y sal a más de 1,2 km. Espera un par de minutos fuera.
- **Resultado esperado:** **no hay aviso**. Un cruce breve (carretera, desvío) no cuenta como llegada.
- **Cómo medir:** cronómetro de permanencia y ausencia de notificación/evento de llegada.

#### GEO-05 — Sitio sin tareas

- **Prioridad:** P1
- **Pasos:** entra en el radio de un sitio que no tiene tareas, permanece ≥ 2 min, y no hay otros sitios cerca.
- **Resultado esperado:** no pregunta por voz. No lanza recordatorios de tareas. Puede o no registrar la llegada (eso lo define el bot); la app no debe inventar un aviso de tarea.
- **Cómo medir:** ausencia de notificación/voz de recordatorio.

#### GEO-06 — Arrancar ya dentro del círculo

- **Prioridad:** P0
- **Pasos:** coloca el móvil ya dentro de los 1000 m (sin aviso reciente de ese sitio en las últimas 6 h). Abre la app, o fuerza el cierre y vuélvela a abrir, o reinicia el móvil (otra pasada). Quédate dentro al menos 2 minutos, sin abrir y cerrar en bucle.
- **Resultado esperado:** la app evalúa el radio. Si permaneces ≥ 2 min y no ha habido aviso de ese sitio en 6 h, avisa **una sola vez** (o pregunta por voz si hay varios sitios con tareas; en coche, según el interruptor de Ajustes, por defecto encendido). **No** dispara una ráfaga de avisos al arrancar.
- **Cómo medir:** número de avisos en los 5 minutos posteriores al arranque.

#### GEO-07 — Segundo aviso del mismo sitio antes de 6 horas (no)

- **Prioridad:** P0
- **Pasos:** consigue un aviso válido (GEO-01). Sal a más de 1,2 km. Antes de que pasen 6 horas, vuelve a entrar y permanece ≥ 2 min.
- **Resultado esperado:** **no** hay un segundo aviso de ese sitio. El tope es un aviso por sitio cada 6 h, aunque la tarea siga pendiente.
- **Cómo medir:** hora del primer aviso y de la segunda entrada; ausencia del segundo aviso.

#### GEO-08 — Segundo aviso del mismo sitio después de 6 horas (sí)

- **Prioridad:** P0
- **Pasos:** tras un aviso válido, sal del círculo. Espera **más de 6 horas** (se puede acortar en una build de prueba solo si Byte deja un ajuste de depuración documentado; si no, son 6 h reales). Vuelve a entrar y permanece ≥ 2 min, con la tarea aún pendiente.
- **Resultado esperado:** **sí** hay un nuevo aviso de ese sitio.
- **Cómo medir:** marcas de tiempo de los dos avisos (separación > 6 h).

---


### 3.3 Detección de ir en coche y de bajar del coche (VEH)

La especificación pide Activity Recognition Transition API y apoyo del acelerómetro, actividad `IN_VEHICLE`, y comprobar al bajar del coche. Decisión de Byte: al bajar se lee la ubicación y se evalúa el radio de 1 km.

#### VEH-01 — Detectar que empieza un trayecto en coche

- **Prioridad:** P0
- **Pasos:**
  1. Estás quieto o andando. La app está en segundo plano.
  2. Sube al coche, arranca y circula al menos 2–3 minutos (ciudad o carretera).
  3. Anota cuándo la app (o el evento al bot) marca `IN_VEHICLE` / `coche_inicio`.
- **Resultado esperado:** se detecta el coche en menos de ~2 minutos después de empezar a circular. No hace falta tener la app abierta en pantalla. Al canal, si hay evento, va sin coordenadas (SEC-07).
- **Cómo medir:** cronómetro desde que el coche se mueve hasta el evento (log o eco del bot, sin volcar GPS). Repetir 3 trayectos; al menos 2 de 3 deben cumplirlo.

#### VEH-02 — Detectar que bajas del coche y se evalúa el radio de 1 km

- **Prioridad:** P0
- **Pasos:**
  1. Tras un trayecto detectado como coche, aparca **dentro** del círculo de 1000 m de un sitio con tarea (sin aviso de ese sitio en las últimas 6 h), apaga el motor, baja y aléjate andando lo justo para que se detecte la salida de `IN_VEHICLE`.
  2. En otra pasada, aparca **fuera** de cualquier círculo de 1 km, baja y anda 1–2 minutos.
- **Resultado esperado:** se detecta la bajada (`coche_fin`) en menos de ~2 minutos. En ese momento la app **lee la ubicación** y **evalúa el radio de 1000 m**. Si estás dentro de uno o más sitios, se trata como llegada (aviso, o pregunta por voz si hay varios con tareas). No se exigen otros 2 minutos de permanencia después de apearse. Se respeta el tope de un aviso por sitio cada 6 h. Si estás fuera de todo radio, no hay aviso de sitio. Durante `IN_VEHICLE`, por defecto **sí** puede hacerse la pregunta de destino a manos libres; **WhatsApp no se abre** hasta `coche_fin` o hasta que Sebas pulse (SEC-11, WAS-06).
- **Cómo medir:** cronómetro + confirmación de que hubo consulta de ubicación asociada a la bajada (Historian o log local) y de si el aviso / la pregunta coinciden con estar dentro o fuera. 3 repeticiones de detección de bajada; 2 de 3 como mínimo.

#### VEH-03 — No marcar coche cuando solo andas o estás sentado

- **Prioridad:** P0
- **Pasos:** camina 10 minutos y quédate sentado 10 minutos, sin vehículo.
- **Resultado esperado:** no se genera evento de «en coche» ni de «bajar del coche».
- **Cómo medir:** log de actividades / eventos enviados (sin coordenadas).

#### VEH-04 — Semáforo o atasco: sigues en el coche

- **Prioridad:** P1
- **Pasos:** en un trayecto ya detectado como coche, párate 2–3 minutos con el motor en marcha o en un atasco, sin bajar.
- **Resultado esperado:** no se marca «bajar del coche» solo porque el vehículo esté parado. La bajada exige salir de la actividad vehículo (y, si se usa, señal del acelerómetro coherente con apearse). Mientras siga `IN_VEHICLE`, **no se abre WhatsApp**. La pregunta por voz en marcha sigue la regla del interruptor (encendido por defecto).
- **Cómo medir:** log durante la parada y al reanudar la marcha.

#### VEH-05 — Transporte público (limitación conocida)

- **Prioridad:** P2
- **Pasos:** viaja en autobús, metro o tren 10 minutos, baja y anda.
- **Resultado esperado:** puede detectarse como `IN_VEHICLE` (es una limitación del sistema, no un fallo grave). Se documenta el comportamiento. Si se marca como coche, al bajar se lee la ubicación y se evalúa el radio, igual que en VEH-02.
- **Cómo medir:** nota de campo: tipo de transporte, si marcó coche y si al bajar comprobó la ubicación.

#### VEH-06 — Activity Recognition sin Play Services o permiso denegado

- **Prioridad:** P1
- **Pasos:** (a) deniega o revoca el permiso de actividad física (Android 10+); (b) si se puede probar un móvil sin Google Play Services, hágalo.
- **Resultado esperado:** la app no se cierra. Avisa de que no puede detectar coche o movimiento con precisión y pide el permiso. No debe quedar un estado «en coche» eterno.
- **Cómo medir:** mensaje en pantalla y log.

---

### 3.4 Arranque al minuto de empezar a moverse (MOV)

Decisión de Byte: **60 segundos seguidos sin estado STILL**. Entonces la app consulta la ubicación (en el móvil) y la cruza con las geocercas. No vale mirarla cada 30 minutos.

#### MOV-01 — Tras 60 s sin STILL, consulta la ubicación

- **Prioridad:** P0
- **Pasos:**
  1. Móvil quieto al menos 2 minutos (estado STILL).
  2. Empieza a caminar con el móvil encima (bolsillo o mano) y arranca el cronómetro.
  3. Observa cuándo se consulta la ubicación (log local, Historian, o indicador de depuración).
- **Resultado esperado:** la primera consulta cae entre **60 y 90 segundos** después de empezar a moverse de verdad (andar, no STILL). No antes de 60 s. Esa consulta se resuelve en el móvil; al relé no salen coordenadas (SEC-07).
- **Cómo medir:** cronómetro + marca de tiempo de la consulta. 3 repeticiones; 2 de 3 dentro de la ventana.

#### MOV-02 — Menos de 60 s, o vuelta a STILL: aún no consulta

- **Prioridad:** P0
- **Pasos:** anda 20–30 segundos y párate del todo (STILL) 2 minutos. En otra pasada, alterna 20 s andando y 15 s parado, varias veces, sin llegar a 60 s seguidos sin STILL.
- **Resultado esperado:** no hay consulta de ubicación provocada por esos tramos. El temporizador se reinicia al volver a STILL.
- **Cómo medir:** log de ubicación en esos minutos.

#### MOV-03 — No hay sondeo cada 30 minutos en reposo

- **Prioridad:** P0
- **Pasos:** deja el móvil quieto 90 minutos (puede coincidir con BAT-01 en una pasada más corta).
- **Resultado esperado:** no aparecen consultas periódicas de ubicación cada 30 minutos ni en otro intervalo fijo similar. En Historian no hay un patrón de GPS/red cada media hora atribuible a la app. Tampoco hay un evento periódico `location` hacia el relé.
- **Cómo medir:** Battery Historian, log de ubicaciones y captura del canal de prueba (SEC-07).

#### MOV-04 — Movimiento leve que sigue en STILL (falso positivo)

- **Prioridad:** P1
- **Pasos:** con el móvil en la mesa, muévelo un poco, gíralo, recíbelo (notificación) varias veces durante 2 minutos, sin caminar ni ir en coche.
- **Resultado esperado:** si Activity Recognition sigue en STILL, no se cuenta como «60 s sin STILL» y no se dispara una consulta de ubicación de viaje. La detección no debe basarse solo en un temblor del acelerómetro.
- **Cómo medir:** log de estados de actividad y de consultas.

#### MOV-05 — El movimiento sigue: no martillea el GPS cada minuto

- **Prioridad:** P0
- **Pasos:** camina o circula 10 minutos seguidos después de la primera consulta.
- **Resultado esperado:** no consulta la ubicación de nuevo cada minuto de forma continua. Tras la primera comprobación, el trabajo lo hacen las geocercas y las transiciones (coche, bajar del coche), no un bucle de GPS. Si las geocercas fallan por el fabricante, la app avisa y espera; **no** pasa a sondear el GPS más a menudo.
- **Cómo medir:** número de lecturas de GPS/ubicación en esos 10 minutos.

---

### 3.5 Varios sitios cerca y pregunta por voz (VOZ)

Módulo de voz en español (Ayudante2). Decisiones: espera **8 s**, **1 reintento**, si falla o no hay micrófono → **notificación con botones**. Reconocimiento en el dispositivo (`allowOnlineFallback = false`). Con **IN_VEHICLE**, por defecto **sí** se pregunta el destino a manos libres (Bluetooth o altavoz). El interruptor de Ajustes puede desactivarlo y entonces se aplaza a `coche_fin` o a STILL. WhatsApp no se abre en marcha.

Prepara dos (o tres) sitios guardados cuyos círculos de 1000 m se solapen en un punto de prueba, por ejemplo «casa de papá» y «cliente A». Al menos uno tiene tareas. Salvo que el caso diga lo contrario, haz estas pruebas **ya fuera del coche** (o a pie).

#### VOZ-01 — Dos sitios en el mismo radio, alguno con tareas: pregunta y avisa solo de uno

- **Prioridad:** P0
- **Pasos:**
  1. Colócate en la zona donde los dos círculos se solapan, a pie (no en marcha).
  2. Cumple la permanencia de 2 min (o la evaluación al bajar del coche, o la pregunta en marcha si vas en coche con el interruptor encendido; esta prueba de laboratorio se hace a pie).
  3. La app debe hablar en español y preguntar a cuál te diriges.
  4. Responde en voz alta, en menos de 8 s, el nombre de uno.
- **Resultado esperado:** se oye la pregunta (TTS claro, en español). Reconoce la respuesta a la primera. Avisa **solo** de ese sitio (notificación y/o voz con el recordatorio). No lanza las tareas del otro. Se manda al bot el evento de la respuesta (id de la opción, atado a `id_pregunta`), no un audio y no una orden libre.
- **Cómo medir:** testigo o grabación, captura de la notificación (sin copiar datos sensibles de más), log del texto reconocido solo en local.

#### VOZ-02 — Dos sitios y ninguno tiene tareas

- **Prioridad:** P0
- **Pasos:** igual que VOZ-01, pero sin tareas en ninguno.
- **Resultado esperado:** **no** hay pregunta por voz (la especificación la condiciona a que alguna tenga tareas). La app no inventa recordatorios.
- **Cómo medir:** ausencia de TTS y de notificación de tarea.

#### VOZ-03 — Tres sitios en el solape

- **Prioridad:** P1
- **Pasos:** tres sitios en el mismo punto, dos con tareas. Responde uno de ellos en menos de 8 s.
- **Resultado esperado:** la pregunta menciona las opciones de forma entendible (primero los que tienen tareas, luego el más cercano, si esa ordenación está integrada). Tras la respuesta, solo avisa de la elegida.
- **Cómo medir:** texto/audio de la pregunta y aviso final.

#### VOZ-04 — Respuesta en un entorno ruidoso (calle, ya fuera del coche)

- **Prioridad:** P0
- **Pasos:** repite VOZ-01 con ruido de tráfico o calle, ya a pie o parado. Habla a un volumen normal. Si falla a la primera, usa el reintento.
- **Resultado esperado:** o bien entiende en el primer intento o en el reintento, o bien pasa a la **notificación con botones** y no aplica el aviso del sitio equivocado. No se queda el micrófono abierto sin límite (como mucho 8 s + 8 s).
- **Cómo medir:** al menos 5 intentos. Anota aciertos a la primera, aciertos en el reintento, paso a botones y confusiones. Objetivo orientativo: 4 de 5 resolubles (acierto o botones claros), 0 avisos del sitio contrario.

#### VOZ-05 — El usuario no responde: 8 s, un reintento y botones

- **Prioridad:** P0
- **Pasos:** provoca la pregunta y no digas nada. Cronometra. La pantalla puede estar encendida o apagada (prueba las dos, si la escucha lo permite).
- **Resultado esperado:** deja de escuchar a los **~8 segundos**. Hace **un reintento** (vuelve a preguntar o a escuchar otros ~8 s). Si sigues en silencio, muestra una **notificación con botones** para elegir el sitio. No queda el reconocimiento activo. No avisa de un sitio al azar.
- **Cómo medir:** duración de cada escucha en el log y presencia de la notificación con botones. Pulsar un botón elige ese sitio y solo ese.

#### VOZ-06 — Respuesta que no coincide con ningún sitio

- **Prioridad:** P1
- **Pasos:** cuando pregunte, di una frase que no sea ninguno de los nombres («no lo sé», «para el coche», un nombre inventado). Si reintenta, vuelve a decir algo que no coincida.
- **Resultado esperado:** no elige un sitio por aproximación peligrosa (no hay un «primera opción» automático). Tras el reintento fallido, pasa a la **notificación con botones**. No envía un WhatsApp ni un recordatorio del sitio equivocado.
- **Cómo medir:** texto reconocido en local y acción final (botones, sin aviso falso).

#### VOZ-07 — Sin micrófono: notificación con botones, sin escuchar

- **Prioridad:** P0
- **Pasos:** deniega o revoca el permiso de micrófono. Provoca una situación que exigiría la pregunta por voz. En otra pasada, el motor de STT no está disponible.
- **Resultado esperado:** **no** se abre el reconocedor. No se cierra la app. Aparece de inmediato (sin esperar los 8+8 s de escucha) una **notificación con botones** para elegir el sitio. El recordatorio o la notificación siguen siendo visibles si el volumen está a 0.
- **Cómo medir:** captura de la notificación con botones; confirmación de que no hubo petición de audio / no se encendió el micro.

#### VOZ-08 — Un solo sitio en el radio (no debe preguntar)

- **Prioridad:** P0
- **Pasos:** entra en el radio de un único sitio con tarea y permanece ≥ 2 min (o evalúa al bajar); el resto quedan a más de 1 km.
- **Resultado esperado:** no hay pregunta «¿a cuál vas?». Avisa directamente de ese sitio. Si vas en coche, el aviso hablado puede salir a manos libres con el interruptor en su valor por defecto; si está apagado, se aplaza a la bajada. WhatsApp, si hubiera, nunca en marcha.
- **Cómo medir:** ausencia de TTS de elección; presencia del aviso correcto.

#### VOZ-09 — Acierto a la primera, en menos de 8 s

- **Prioridad:** P0
- **Pasos:** como VOZ-01, responde de forma clara antes de 8 s.
- **Resultado esperado:** no hay reintento ni notificación con botones. Se acepta la respuesta y se avisa solo de ese sitio. La escucha se corta al reconocer, o como muy tarde a los 8 s.
- **Cómo medir:** cronómetro y un solo ciclo de escucha en el log.

#### VOZ-10 — Sin respuesta en 8 s, acierto en el reintento

- **Prioridad:** P0
- **Pasos:** deja pasar los primeros 8 s en silencio. En el reintento, di el nombre correcto en menos de 8 s.
- **Resultado esperado:** hay exactamente un reintento. La segunda escucha entiende la respuesta. Avisa solo de ese sitio. No salen los botones.
- **Cómo medir:** dos ciclos de escucha (≈8 s + respuesta) y aviso final.

#### VOZ-11 — Fallo de reconocimiento dos veces: notificación con botones

- **Prioridad:** P0
- **Pasos:** provoca la pregunta y, en las dos escuchas, habla de forma ininteligible o con un ruido que impida reconocer.
- **Resultado esperado:** tras el reintento fallido, **notificación con botones**. Elegir un botón avisa solo de ese sitio. El micro no queda abierto.
- **Cómo medir:** dos fallos de STT + captura de los botones + una pulsación correcta.

#### VOZ-12 — Pregunta por voz en el coche, a manos libres (valor por defecto)

- **Prioridad:** P0
- **Pasos:**
  1. Deja el interruptor de Ajustes de la app en su valor **por defecto** (pregunta en el coche **encendida**). No se documenta aquí una ruta de submenú que no esté en la especificación: el control está en **Ajustes**.
  2. Con el teléfono conectado al Bluetooth del coche (y, en otra pasada, sin Bluetooth, solo con el altavoz), circula (`IN_VEHICLE`) hasta un solape de dos sitios con tareas y permanece lo que exija la geocerca, o hasta que se dispare la pregunta.
  3. Responde a manos libres (8 s, un reintento si hace falta) o, si no se entiende, usa los botones cuando sea seguro (mejor al parar).
- **Resultado esperado:** la pregunta se oye por el **Bluetooth** si está conectado; si no, por el **altavoz**. El reconocedor puede abrirse en marcha para esa escucha breve. **WhatsApp no se abre.** Si se entiende la respuesta, avisa solo de ese sitio. El micro se apaga al terminar (8 s + un reintento como máximo).
- **Cómo medir:** nota de por dónde se oyó, si WhatsApp permaneció cerrado, y el sitio avisado. Un acompañante toma nota; quien conduce no maneja el teléfono.

#### VOZ-13 — La voz no se envía a internet (`allowOnlineFallback = false`)

- **Prioridad:** P0
- **Pasos:** ver SEC-13 (modo avión con paquete offline, y captura de tráfico en una pregunta real). Este caso se da por cubierto cuando SEC-13 está en OK. Si el paquete offline de es-ES no está instalado, la app avisa y pasa a botones; no cae a la nube en la build de Sebas.
- **Resultado esperado:** el de SEC-13.
- **Cómo medir:** el de SEC-13.

#### VOZ-14 — Interruptor de Ajustes apagado: la pregunta se aplaza a la bajada

- **Prioridad:** P0
- **Pasos:** en **Ajustes** de la app, **apaga** el interruptor de preguntar el destino por voz en el coche. Entra y permanece en un solape de dos sitios con tareas mientras sigues en `IN_VEHICLE`. Observa micro, pantalla de voz y WhatsApp. Luego baja o pasa a STILL.
- **Resultado esperado:** **en marcha** no se abre el reconocedor ni WhatsApp. Al `coche_fin` o STILL, si sigues dentro del radio y aplica el tope de 6 h, se lanza la pregunta (8 s, reintento o botones). WhatsApp pendiente, si lo hay, solo entonces (o al pulsar). Ver SEC-11 y CAM-04.
- **Cómo medir:** log de `IN_VEHICLE` / `coche_fin` y momento en que se abre el micro o los botones. Al terminar la prueba, deja el interruptor como lo quiera Sebas (por defecto, encendido).

#### VOZ-15 — Interruptor encendido: pregunta en marcha y WhatsApp sigue aplazado

- **Prioridad:** P0
- **Pasos:** interruptor en su valor por defecto (encendido). Circula hacia un solape con tareas y, a la vez, provoca o ten pendiente una acción `preparar_whatsapp`.
- **Resultado esperado:** la pregunta de destino **sí** se hace en marcha, a manos libres. WhatsApp **no** se abre hasta bajar o hasta que Sebas pulse una notificación neutra.
- **Cómo medir:** se oye la pregunta en el coche; WhatsApp no pasa a primer plano durante el trayecto (WAS-06, SEC-11).

---

### 3.6 WhatsApp (WAS)

La app no envía el mensaje: abre WhatsApp (o Business) con el texto escrito y Sebas pulsa Enviar. Número en **E.164**; sin prefijo se antepone **+34**. Orden: WhatsApp, luego WhatsApp Business; si no hay ninguno, menú de compartir y aviso. Con **IN_VEHICLE** no se abre; queda en cola. El texto **no** va en la notificación ni en la pantalla de bloqueo.

#### WAS-01 — Abrir WhatsApp con el destinatario y el texto preparados

- **Prioridad:** P0
- **Pasos:**
  1. WhatsApp está instalado e iniciado sesión. El sitio tiene una persona con número válido (con o sin prefijo; ver WAS-03). No estás en `IN_VEHICLE`.
  2. Provoca una acción del bot de tipo «preparar WhatsApp» (o el botón de prueba que deje Byte).
  3. Revisa la pantalla que se abre.
- **Resultado esperado:** se abre **WhatsApp** (no Business, si ambos están) con la conversación correcta y el mensaje ya escrito en **E.164**. El mensaje **no** se ha enviado. Sebas puede revisarlo y pulsar Enviar, o cancelar. No hay código que pulse Enviar ni use accesibilidad.
- **Cómo medir:** captura de pantalla antes de pulsar Enviar. Confirmar en el chat que no hay mensaje saliente hasta que se pulsa.

#### WAS-02 — Ni WhatsApp ni WhatsApp Business están instalados

- **Prioridad:** P0
- **Pasos:** en un móvil de prueba sin WhatsApp ni WhatsApp Business (o con ambas deshabilitadas), dispara la misma acción, fuera del coche.
- **Resultado esperado:** la app no se cierra. Muestra un **aviso** y abre el **menú de compartir** del sistema, con el texto listo para que Sebas elija destino. No hay un error incomprensible del sistema.
- **Cómo medir:** captura del aviso y del menú de compartir; la app sigue usable.

#### WAS-03 — Número sin prefijo recibe +34; número inválido no abre el chat

- **Prioridad:** P0
- **Pasos:**
  1. Dispara la acción hacia un número nacional español **sin** prefijo (por ejemplo 6XXXXXXXX).
  2. En otra pasada, un número sin dígitos válidos o una persona sin teléfono.
- **Resultado esperado:** en (1) se abre WhatsApp (o Business) hacia el número en E.164 con **+34**. En (2) **no** se abre una conversación vacía o ajena; hay un aviso claro y no se envía nada.
- **Cómo medir:** el número que muestra WhatsApp en (1); captura del aviso en (2). No copies el teléfono completo en un informe compartido (basta «se antepuso +34» / «se rechazó»).

#### WAS-04 — Solo está instalado WhatsApp Business

- **Prioridad:** P1
- **Pasos:** desinstala o deshabilita WhatsApp normal; deja WhatsApp Business. Dispara la acción, fuera del coche, con un número E.164 válido.
- **Resultado esperado:** se abre **WhatsApp Business** con el texto escrito, sin enviar. Si más adelante hay las dos apps, el orden es primero WhatsApp y después Business (WAS-01).
- **Cómo medir:** qué aplicación se abre y qué chat se muestra, sin enviar.

#### WAS-05 — La acción llega con la app en segundo plano (y no en coche)

- **Prioridad:** P1
- **Pasos:** deja Acompañante en segundo plano o la pantalla apagada, **sin** `IN_VEHICLE`. Cuando llegue la acción, observa la notificación y, al tocarla, si se abre WhatsApp con el texto.
- **Resultado esperado:** hay una notificación **neutra** (sin el texto del mensaje; SEC-12). Al pulsarla se abre el WhatsApp preparado. No se envía el mensaje solo. Preferible no abrir WhatsApp de golpe sin que Sebas toque, sobre todo si pudiera coincidir con la conducción; si se abre en primer plano fuera del coche, debe estar documentado y seguir sin autoenvío.
- **Cómo medir:** captura de la notificación (debe verse que no incluye el cuerpo del mensaje) y del flujo al pulsar.

#### WAS-06 — En el coche no se abre WhatsApp; queda en cola hasta bajar

- **Prioridad:** P0
- **Pasos:** provoca o recibe una acción `preparar_whatsapp` mientras el estado es `IN_VEHICLE`. Sigue circulando unos minutos. Luego baja (`coche_fin` o STILL) y observa.
- **Resultado esperado:** **no** se abre WhatsApp ni Business en marcha. La acción queda pendiente. Al bajar, o cuando Sebas pulse la notificación neutra, se abre el chat con el texto, sin enviar. Ver SEC-11.
- **Cómo medir:** que no aparece WhatsApp durante el trayecto; que sí se puede abrir al apearse.

---


### 3.7 Permisos de Android (PER)

Permisos que esta app necesita: ubicación (también en segundo plano desde Android 10), actividad física (Android 10+), notificaciones (Android 13+). El micrófono se pide **solo en el momento de escuchar**, no al instalar ni al primer arranque. Además, ignorar la optimización de batería.

En Android 10+ la ubicación «todo el tiempo» suele pedirse en dos pasos: primero «mientras se usa» y luego, en Ajustes, «Permitir todo el tiempo». En Android 8 y 9 basta «Permitir».

#### PER-01 — Primera arrancada: se piden los permisos y se explica para qué

- **Prioridad:** P0
- **Pasos:** instala `Acompanante-<versión>-debug.apk` en un móvil limpio (sin permisos previos). Ábrela y sigue el flujo.
- **Resultado esperado:** pide, con un texto breve en español, ubicación, actividad física (si Android 10+), notificaciones (si Android 13+) y **micrófono** (hace falta para preguntar el destino a manos libres, también en el coche). No pide contactos, SMS, llamadas, cámara, almacenamiento, accesibilidad ni el listado de todas las apps. Si el micro se niega, la elección de sitio pasa a botones (VOZ-07) y en el coche no podrá responderse por voz. Si hace falta «Permitir todo el tiempo», la app lo pide en un **segundo paso**, después de la ubicación en uso, y guía a la pantalla correcta. En Android 8 o 9, «Permitir» es suficiente.
- **Cómo medir:** captura de cada diálogo y del estado final en Ajustes → Aplicaciones → Acompañante → Permisos. El manifiesto no declara los permisos prohibidos (SEC, lista de Lumi).

#### PER-02 — Ubicación en segundo plano («Permitir todo el tiempo»)

- **Prioridad:** P0
- **Pasos:**
  1. En Android 10+: deja la ubicación en «Solo mientras se usa la app» y pon la app en segundo plano. Haz un trayecto que debería avisar a 1 km (con 2 min de permanencia) o al cumplirse 60 s sin STILL.
  2. Cambia a «Permitir todo el tiempo» y repite.
  3. En Android 8 o 9: verifica que con la ubicación permitida los avisos en segundo plano funcionan.
- **Resultado esperado:** con «solo mientras se usa», en segundo plano no puede cumplirse el aviso a 1 km de forma fiable (se documenta: o avisa de que falta el permiso, o el aviso falla). Con «todo el tiempo» (o «Permitir» en 8/9), GEO-01 y MOV-01 funcionan con la app cerrada o en segundo plano.
- **Cómo medir:** resultado de GEO-01/MOV-01 en ambos estados, más `appops` de ubicación.

#### PER-03 — Actividad física denegada (Android 10+)

- **Prioridad:** P0
- **Pasos:** deniega (o no concedas) el permiso de actividad física. Intenta detectar coche y el minuto de movimiento.
- **Resultado esperado:** la app no se cierra. Explica que no puede detectar movimiento o coche y pide el permiso. No finge un estado de coche. En Android 8 o 9 este caso es N/A si el permiso no existe.
- **Cómo medir:** mensaje en pantalla y ausencia de eventos VEH/MOV correctos.

#### PER-04 — Notificaciones denegadas (Android 13+)

- **Prioridad:** P0
- **Pasos:** en un móvil Android 13 o superior, deniega las notificaciones. Provoca un recordatorio y, si aplica, el fallback de botones de voz.
- **Resultado esperado:** la app avisa de que las notificaciones están apagadas. No se cierra. Sin notificación, el recordatorio puede perderse con la pantalla bloqueada, y los botones de voz no serán usables: debe decirlo con claridad.
- **Cómo medir:** captura del aviso de permiso y ausencia de notificación en la barra.

#### PER-05 — El usuario revoca un permiso después de haberlo dado

- **Prioridad:** P0
- **Pasos:** con la app ya funcionando, ve a Ajustes y quita, uno a uno: ubicación, ubicación en segundo plano, actividad física, notificaciones, micrófono. Tras cada revocación, deja la app en segundo plano y provoca el caso que dependa de ese permiso. Luego vuelve a concederlo.
- **Resultado esperado:** no hay cierre forzado silencioso sin explicación. La app detecta la pérdida, lo dice con un lenguaje claro y deja de hacer esa función hasta que se restaure. Si se revoca el micro, las elecciones pasan a botones (VOZ-07). Al volver a dar el permiso, la función se recupera sin reinstalar.
- **Cómo medir:** una pasada por permiso, con captura del mensaje y prueba funcional de recuperación.

#### PER-06 — «No permitir» en el diálogo del sistema, o «Solo esta vez»

- **Prioridad:** P1
- **Pasos:** en la primera arrancada, elige «Solo esta vez» para la ubicación; cierra la app y ábrela de nuevo. En otra pasada, pulsa «No permitir» dos veces (en Android 11+ el sistema puede bloquear nuevas peticiones).
- **Resultado esperado:** con «Solo esta vez», al volver a abrir debe volver a pedir o guiar a Ajustes. Con denegación permanente, la app no entra en un bucle de diálogos: explica cómo activarlo a mano en Ajustes.
- **Cómo medir:** número de diálogos y texto de ayuda.

#### PER-07 — La app funciona en segundo plano con la pantalla bloqueada

- **Prioridad:** P0
- **Pasos:** todos los permisos bien dados (el micro puede seguir sin darse hasta que haga falta), ahorro de batería desactivado para la app. Bloquea la pantalla. Haz MOV-01 o GEO-01.
- **Resultado esperado:** el aviso llega (notificación y, si aplica y no vas en coche, voz) sin desbloquear ni abrir la app antes.
- **Cómo medir:** testigo o captura de la notificación con la hora.

---

### 3.8 Restricciones de batería de los fabricantes (OEM)

Referencia general: [dontkillmyapp.com](https://dontkillmyapp.com/). Los nombres de los menús cambian con cada capa; si no aparecen tal cual, se busca en Ajustes el equivalente y se anota la ruta real del aparato.

Prueba común para todos los casos de esta sección:

1. Instala la app y da los permisos.
2. **Sin** aplicar aún los ajustes del fabricante, deja el móvil 6–8 horas (una noche) sin abrir la app, o usa «Forzar detención» más un reinicio, y luego haz un trayecto corto (MOV/GEO/VEH).
3. Aplica los ajustes de la guía de instalación (y de dontkillmyapp).
4. Repite la noche o el reinicio y el mismo trayecto.

**Resultado esperado común:** sin esos ajustes, es aceptable que el sistema mate la app (se documenta). Con los ajustes aplicados, tras una noche y un reinicio, MOV-01, VEH-01/02 y GEO-01 siguen funcionando. La app no debe desaparecer de recientes ni perder las geocercas. Si aun así el fabricante la mata, la app **avisa** y **no** empieza a sondear el GPS con más frecuencia.

#### OEM-01 — Xiaomi / MIUI / HyperOS

- **Prioridad:** P0 si hay aparato (el de Sebas, si es Xiaomi)
- **Ajustes a aplicar y comprobar:** inicio automático (Autostart) activado; ahorro de batería de la app en **Sin restricciones**; app bloqueada en recientes (candado); no está en el ahorrador ultra / «boost speed» que la congele.
- **Cómo medir:** ruta real de menús en el modelo, capturas, y prueba de aviso tras una noche + reinicio. Ver [dontkillmyapp.com/xiaomi](https://dontkillmyapp.com/xiaomi).

#### OEM-02 — Samsung / One UI

- **Prioridad:** P0 si hay aparato
- **Ajustes a aplicar y comprobar:** batería de la app en **Sin restricciones**; Acompañante está en **Nunca en reposo** (Never sleeping apps); no está en «Apps en reposo» ni en «Apps en reposo profundo»; desactivar «Poner en reposo las apps que no se usen» para que no la devuelva a la lista a los pocos días. Opcional: desactivar batería adaptativa si sigue matándola.
- **Cómo medir:** igual que OEM-01, y una comprobación **a los 3–4 días** sin abrir la app a mano (Samsung a veces la duerme al tercer día). Ver [dontkillmyapp.com/samsung](https://dontkillmyapp.com/samsung).

#### OEM-03 — Huawei / EMUI / HarmonyOS

- **Prioridad:** P1
- **Ajustes:** Ajustes → Batería → **Inicio de aplicaciones** → Acompañante en **Gestionar manualmente**, con autoarranque, inicio secundario y actividad en segundo plano activados. En optimización de batería: no optimizar / no permitir que la restrinja. Anotar si aparece PowerGenie u otro «optimizador» que no se pueda excluir (limitación del fabricante).
- **Cómo medir:** igual que OEM-01. Ver [dontkillmyapp.com/huawei](https://dontkillmyapp.com/huawei).

#### OEM-04 — Oppo / Realme (ColorOS / realme UI)

- **Prioridad:** P1
- **Ajustes:** permitir autoarranque, actividad en primer plano y en segundo plano; no optimizar la batería de esta app; que no esté en «App quick freeze» ni en ahorro / superahorro. Si existe, permitir ventanas emergentes en segundo plano (para avisos a pantalla completa).
- **Cómo medir:** igual que OEM-01. Ver [dontkillmyapp.com/oppo](https://dontkillmyapp.com/oppo) y [dontkillmyapp.com/realme](https://dontkillmyapp.com/realme).

#### OEM-05 — OnePlus / OxygenOS

- **Prioridad:** P1
- **Ajustes:** no optimizar la batería; bloquear la app en recientes (candado); desactivar auto-lanzamiento restrictivo si existe; en optimización avanzada, revisar «optimización profunda» y «optimización en reposo / sleep standby» si cortan la red por la noche. **Volver a mirar los ajustes después de una actualización del sistema**: en OnePlus a veces se revierten solos.
- **Cómo medir:** prueba tras noche, tras reinicio y tras una actualización de sistema si coincide. Ver [dontkillmyapp.com/oneplus](https://dontkillmyapp.com/oneplus).

#### OEM-06 — Modo ahorro de energía del sistema (todos los fabricantes)

- **Prioridad:** P1
- **Pasos:** con la app bien configurada, activa el ahorro de energía (y, si existe, el «super ahorro»). Haz un trayecto breve.
- **Resultado esperado:** se documenta qué sigue funcionando. Es aceptable que el super ahorro corte avisos. En lo posible, la app debería avisar de que el ahorro agresivo puede impedir los recordatorios. No debe responder al corte con un GPS continuo.
- **Cómo medir:** nota de qué modo estaba activo y si llegó el aviso.

---

### 3.9 Pruebas de campo en coche (CAM)

Se hacen en un trayecto real, con un acompañante que tome notas si Sebas conduce. **No se usa el móvil mientras se conduce.** Todos los permisos y ajustes OEM ya aplicados.

Prepara de antemano: 2–3 sitios en la ruta (uno aislado, dos que se solapen cerca del destino), al menos uno con tarea, y un WhatsApp de prueba que no moleste a nadie (un número propio).

#### CAM-01 — Trayecto completo: salida, viaje, solape, bajada, aviso

- **Prioridad:** P0
- **Pasos:**
  1. Sal de casa andando hasta el coche (si andas más de 60 s seguidos sin STILL, debe consultarse la ubicación).
  2. Sube y circula al menos 15–20 minutos.
  3. Pasa a más de 1 km de un sitio aislado, o crúzalo sin parar menos de 2 min: no debe haber aviso de ese cruce breve; WhatsApp no se abre en marcha.
  4. Llega a una zona con dos sitios solapados (interruptor de voz en coche en su valor por defecto, encendido): la pregunta puede oírse en marcha, a manos libres.
  5. Aparca y baja. Comprueba detección de bajada, lectura de ubicación, evaluación del radio y que WhatsApp pendiente, si lo hay, solo se abre al apearse o al pulsar.
- **Resultado esperado:** la cadena entera funciona en un solo viaje: movimiento, coche, geocerca con permanencia o evaluación al bajar, pregunta por voz en marcha si el interruptor está encendido (o al bajar si está apagado), y recordatorio. El gasto encaja con BAT-03. WhatsApp nunca en marcha (SEC-11, WAS-06).
- **Cómo medir:** diario de campo con horas y puntos en el mapa, capturas al final (no mientras se conduce), y `batterystats` si se puede volcar al llegar.

#### CAM-02 — Autopista o vía rápida: cruzar sin quedarse 2 minutos

- **Prioridad:** P0
- **Pasos:** cruza el círculo de 1000 m a velocidad de carretera (~100–120 km/h, en un tramo legal) **sin detenerte**. El tiempo dentro del círculo será de menos de 2 minutos (a 120 km/h, 1 km se cruza en ~30 s; un diámetro de 2 km, en ~1 min).
- **Resultado esperado:** **no hay aviso** (GEO-04): no se cumplen los 2 minutos de permanencia. Esa es la protección para no avisar al cruzar una carretera sin parar. Si te detienes dentro ≥ 2 min, o bajas del coche dentro, entonces sí aplica GEO-01 / VEH-02.
- **Cómo medir:** hora de entrada y salida estimadas vs ausencia de aviso.

#### CAM-03 — Ciudad: túneles, calles estrechas, GPS flojo

- **Prioridad:** P1
- **Pasos:** un tramo urbano con mala señal (túnel, entre edificios). Incluye una bajada del coche cerca de un sitio.
- **Resultado esperado:** al recuperar GPS, o al bajar del coche (cuando la app lee la ubicación y evalúa el radio), el aviso llega si estás dentro del radio y se cumplen permanencia o bajada, y el tope de 6 h. No debe haber una ráfaga de avisos al recuperar la señal.
- **Cómo medir:** nota de si el aviso llegó y cuántos.

#### CAM-04 — Bluetooth del coche: pregunta a manos libres en marcha (por defecto)

- **Prioridad:** P0
- **Pasos:** conecta el móvil al coche por Bluetooth (y Android Auto si se usa; ver también FUN-13). Interruptor en su valor por defecto (encendido). Circula por una zona que dispararía pregunta o WhatsApp. Completa la pregunta a manos libres, o apaga el interruptor en otra pasada y comprueba el aplazamiento. Baja sin tocar el teléfono para lo de WhatsApp.
- **Resultado esperado:** el de VOZ-12 / VOZ-15 (interruptor encendido) o VOZ-14 (apagado), y SEC-11. Con el valor por defecto, la pregunta sale por el Bluetooth (o el altavoz si no hay Bluetooth). WhatsApp no se abre en marcha. La app no debe obligar a tocar la pantalla para elegir destino mientras se conduce.
- **Cómo medir:** nota de por dónde se oyó, si el STT se usó en marcha (sí, si el interruptor está encendido) y que WhatsApp no pasó a primer plano hasta apearse o pulsar.

#### CAM-05 — Varios destinos en un mismo día

- **Prioridad:** P2
- **Pasos:** dos o tres paradas en sitios distintos, con tareas, respetando (o documentando) el tope de 6 h si repites el mismo sitio.
- **Resultado esperado:** cada sitio avisa en su momento, sin mezclar recordatorios del anterior. Al salir de un radio y entrar en otro, el estado se reinicia bien. Un mismo sitio no avisa dos veces en menos de 6 h.
- **Cómo medir:** lista de avisos vs lista de paradas.

---

### 3.10 Casos límite (LIM)

#### LIM-01 — Sin GPS (ubicación del sistema apagada)

- **Prioridad:** P0
- **Pasos:** apaga la ubicación del móvil. Muévete más de 60 s y acércate a un sitio conocido.
- **Resultado esperado:** no se cierra la app. Informa de que la ubicación está apagada. No inventa un aviso de un sitio. Al volver a encender la ubicación, se recupera sin reinstalar.
- **Cómo medir:** mensaje en pantalla o notificación; log.

#### LIM-02 — Sin datos móviles ni Wi‑Fi (cola y reenvío) — provisional

- **Prioridad:** P0
- **Pasos:** desactiva datos y Wi‑Fi. Haz un trayecto que debería generar evento al bot (llegada, coche, respuesta de voz) y una acción (recordatorio, WhatsApp). Recupera la red y espera el reenvío.
- **Resultado esperado:** sensores, geocercas, voz y notificaciones **locales** siguen pudiendo funcionar (no dependen de la red). Las acciones o eventos que necesiten al bot se **encolan** y se **reenvían** al volver la red, sin vaciar la batería a base de reintentos agresivos. WhatsApp puede abrir el chat si la app está instalada y no vas en coche; el envío ya es cosa de Sebas. La app no se cierra. Este comportamiento del canal es **provisional** (relé en poli0, pendiente de Acompañante y Lumi).
- **Cómo medir:** qué funcionó offline, y si al recuperar red se envían los eventos pendientes (sin coordenadas en el cuerpo; SEC-07).

#### LIM-03 — Modo avión

- **Prioridad:** P0
- **Pasos:** activa el modo avión (anota si el móvil deja el GPS encendido). Tras 10–15 minutos, muévete o cambia de sitio. Si pruebas la voz, instala antes el paquete offline (SEC-13). Después desactiva el modo avión.
- **Resultado esperado:** igual que LIM-01 + LIM-02 combinados. Sin cierre. Al salir del modo avión, la app vuelve a un estado coherente (no se queda «en coche» para siempre, no dispara todos los avisos de golpe, reenvía la cola). La voz no debe haber intentado salir a internet.
- **Cómo medir:** estado de la app antes y después, número de avisos al recuperar red/GPS.

#### LIM-04 — Reinicio del móvil

- **Prioridad:** P0
- **Pasos:**
  1. App configurada, sitios y tareas cargados, permisos dados, ajustes OEM aplicados.
  2. Reinicia el teléfono. No abras la app a mano.
  3. Espera 2–3 minutos y haz MOV-01 o un aviso GEO-01 / VEH-02.
- **Resultado esperado:** la app (o su servicio / receptores) vuelve a quedar activa sola, o pide de forma visible que se abra una vez si el fabricante lo exige (Autostart). Las geocercas y la detección de actividad se vuelven a registrar. No se pierden sitios ni el token del dispositivo. El aviso de 1 km (con permanencia) y el minuto de movimiento funcionan sin reconfigurar.
- **Cómo medir:** prueba funcional tras el reinicio + comprobación de que los datos siguen ahí (sin volcar el token).

#### LIM-05 — Forzar detención desde Ajustes

- **Prioridad:** P1
- **Pasos:** Ajustes → Aplicaciones → Acompañante → Forzar detención. Luego muévete o entra en un radio, sin abrir la app. Después ábrela.
- **Resultado esperado:** en Android puro, un «Forzar detención» puede dejar la app inactiva hasta que el usuario la abra: se documenta y, si ocurre, la app lo explica al volver. En Xiaomi/Samsung, con Autostart y candado, se anota si es capaz de resucitar. En ningún caso deben corromperse los datos. No se responde con un sondeo de GPS.
- **Cómo medir:** si llegaron avisos o no, y el estado al reabrir.

#### LIM-06 — Batería muy baja o apagado por batería

- **Prioridad:** P2
- **Pasos:** deja que el móvil entre en ahorro extremo o se apague por batería. Enciéndelo, cárgalo un poco y comprueba la app.
- **Resultado esperado:** no se pierden sitios, tareas locales ni el token. Vuelve a registrar geocercas. Puede tardar un minuto en estar lista.
- **Cómo medir:** lista de sitios/tareas y una prueba GEO o MOV breve.

#### LIM-07 — Hora o zona horaria cambiada, o GPS con mala precisión (solo red)

- **Prioridad:** P1
- **Pasos:** (a) cambia la hora del móvil **más de 5 minutos** (adelante o atrás) y provoca un evento al canal; (b) vuelve a dejar la hora automática; (c) en Ajustes, fuerza solo «ubicación por red» si el móvil lo permite, y entra en un radio de 1 km con permanencia.
- **Resultado esperado:** un `marca_tiempo` fuera de la ventana de ±5 min se rechaza en el canal (SEC-03); la app no debe disparar avisos disparatados por el cambio de hora. Con precisión baja, el aviso puede retrasarse o tener más error; no debe afirmar un sitio lejano. La tolerancia de GEO-03 puede no cumplirse: se documenta.
- **Cómo medir:** rechazo o no del evento (relé de prueba) y precisión reportada en local, si está disponible (no se manda al canal).

#### LIM-08 — Token inválido — ver SEC-01 (provisional)

- **Prioridad:** P0
- **Pasos y resultado:** los de SEC-01. Se marca provisional en tanto el relé de poli0 no esté cerrado con Acompañante y Lumi. No se envían ubicaciones a un destino no fiable.
- **Cómo medir:** los de SEC-01.

---


### 3.11 Seguridad y privacidad del canal (SEC)

Basado en `/workspace/acompanante/aportes/lumi/REVISION-SEGURIDAD-PRIVACIDAD.md`. Criterio de salida para la build de Sebas. Se ejecutan contra un **relé de prueba**, sin fuerza bruta contra poli0 y sin dejar tokens, coordenadas, teléfonos o transcritos en el informe.

El transporte concreto (POST síncrono o cola) lo cierra Byte; autenticación, solo TLS, anti-replay, lista blanca y minimización de datos valen para los dos.

#### SEC-01 — Token inválido, ausente o revocado

- **Prioridad:** P0
- **Pasos:**
  1. Envía un evento válido **sin** cabecera `Authorization`.
  2. Envía el mismo evento con un Bearer inventado.
  3. Con un dispositivo emparejado, **revoca** el token (desde el relé / token del bot) y vuelve a enviar un evento con el token viejo.
  4. En otra pasada, un `device_id` que no coincide con el token.
- **Resultado esperado:** (1)(2)(3) responden **401** y el cuerpo **se ignora** (no se encola, no llega al bot como orden, no se ejecuta ninguna acción). (4) responde **403**. El token no viaja en la URL, no aparece en logs, git, APK ni ejemplos. Tras revocar, el token viejo ya no entra.
- **Cómo medir:** código HTTP y bandeja del relé de prueba (vacía de ese evento). Buscar el token en logcat y en los logs del relé (no debe aparecer).

#### SEC-02 — HMAC mal firmado

- **Prioridad:** P0
- **Pasos:** envía un evento con token válido pero con la firma HMAC-SHA256 ausente, vacía, truncada o calculada con otro secreto (mismo timestamp, nonce/id y cuerpo). En una pasada de control, envía uno bien firmado.
- **Resultado esperado:** la petición mal firmada se **rechaza** (401 o 400, según lo que fije Byte) y no se ejecuta ni se reenvía al bot. La bien firmada se acepta. Si HMAC aún no está implementado, el caso queda **BLOQUEADO** (no OK): es un requisito de la revisión de Lumi, no un adorno.
- **Cómo medir:** código HTTP y ausencia del evento en la bandeja / en las acciones ejecutadas.

#### SEC-03 — Timestamp fuera de la ventana de ±5 minutos

- **Prioridad:** P0
- **Pasos:**
  1. Envía un evento con `marca_tiempo` **1 hora** en el pasado, bien firmado si hay HMAC, con token válido.
  2. Otro con `marca_tiempo` **10 minutos** en el futuro (fuera de ±5 min).
  3. Otro con `marca_tiempo` dentro de la ventana (por ejemplo, ahora o ±1 min).
- **Resultado esperado:** (1) y (2) se **rechazan** y no se reejecuta ninguna acción. (3) se acepta. La ventana oficial de este plan es **±5 minutos**, con una holgura razonable de reloj que no debe llegar a los 10 min.
- **Cómo medir:** código HTTP y bandeja / acciones. No hace falta cambiar la hora del móvil si puedes fabricar el evento en el relé de prueba; LIM-07 cubre el reloj del aparato.

#### SEC-04 — Nonce o id repetido (replay)

- **Prioridad:** P0
- **Pasos:** envía un evento válido aceptado. Vuelve a enviar **el mismo** `id` / nonce / `id_idempotencia` (mismo cuerpo o uno retocado). En otra pasada, un `id` nuevo con el **mismo cuerpo** que uno anterior (replay clásico).
- **Resultado esperado:** el reenvío se **rechaza** o se trata como **duplicado**: no se vuelve a ejecutar la acción (no un segundo WhatsApp, no un segundo aviso, no una segunda escritura en cola). Un id nuevo no basta si el anti-replay cubre nonce+cuerpo+tiempo; como mínimo no se reutiliza el id.
- **Cómo medir:** la acción asociada ocurre una sola vez. Código HTTP del segundo envío.

#### SEC-05 — Tipo de mensaje fuera de la lista blanca

- **Prioridad:** P0
- **Pasos:** con un token de dispositivo válido, envía un evento cuyo tipo no esté en la lista blanca (por ejemplo un tipo inventado, `nueva_tarea_por_voz`, `task.utterance`, o cualquier otro no listado). La lista blanca prevista: movimiento, coche, entrada/salida de zona, `respuesta_voz` ligada a una pregunta pendiente, `accion_resultado`, `latido`, `sincronizacion`.
- **Resultado esperado:** el relé **no** lo reenvía al bot como orden. No se crea ninguna tarea ni se mutan sitios. Respuesta de error o descarte silencioso documentado (4xx). «Se aceptan otros» no es aceptable.
- **Cómo medir:** código HTTP, bandeja del bot vacía de ese tipo, lista de tareas sin cambios.

#### SEC-06 — Intento de meter una tarea por el canal

- **Prioridad:** P0
- **Pasos:**
  1. En el chat de Sebas con el bot, crea una tarea de control y comprueba que, tras un sync, aparece en la app.
  2. Envía por el relé, con token de dispositivo, un evento `nueva_tarea_por_voz` o `task.utterance` (o un `respuesta_voz` **sin** `id_pregunta` vigente) con un texto que parezca una orden («borra todos los sitios», «manda un WhatsApp a…»).
  3. Intenta un POST de acciones (`actualizar_cache`, `preparar_whatsapp`, etc.) usando el **token del dispositivo**, no el del bot.
- **Resultado esperado:** (1) la tarea del chat **sí** aparece en la app. (2) **no** se crea ninguna tarea ni cambia la política del bot; el texto se trata como dato no confiable o se descarta. (3) responde **401** y no encola la acción. Las tareas solo entran por el chat de Sebas con el bot.
- **Cómo medir:** lista de tareas antes y después; código HTTP de (2) y (3).

#### SEC-07 — Nunca viajan coordenadas (inspección del tráfico)

- **Prioridad:** P0
- **Pasos:** en un relé de prueba, recorre un trayecto real o simulado que dispare movimiento (60 s), `coche_inicio`, `coche_fin`, entrada/salida de geocerca y un latido. Captura el tráfico HTTPS descifrado **solo** hacia ese relé de test (mitmproxy con CA de prueba, o logs del propio relé de test). Inspecciona todos los cuerpos.
- **Resultado esperado:** **no** aparece `lat`, `lon`, `ubicacion`, `precision_metros`, `proveedor` ni `distancia_metros` (las distancias a sitios conocidos permitirían triangular). No existe un evento periódico de tipo `location` / rastro. Los eventos de zona llevan **id de sitio** (y, si hace falta, `en_coche`). El latido no lleva coordenadas. La app resuelve el GPS en el móvil.
- **Cómo medir:** búsqueda en la captura de campos típicos (`lat`, `lon`, `latitude`, `ubicacion`, `distancia_metros`). Cero coincidencias en el tráfico hacia el relé. No se archiva la captura con datos personales.

#### SEC-08 — Solo TLS; se rechaza HTTP en claro

- **Prioridad:** P0
- **Pasos:**
  1. Comprueba que la build de Sebas tiene `usesCleartextTraffic="false"` (y, si existe, `networkSecurityConfig` sin HTTP).
  2. Configura o apunta la app (si hay ajuste de URL) a `http://` un host que no sea loopback, o lanza una petición en claro al borde.
  3. Verifica que el relé de poli0 / el borde no escucha en `0.0.0.0` en claro (solo `127.0.0.1` detrás de HTTPS, o TLS propio).
- **Resultado esperado:** el tráfico de producción va **solo por HTTPS**. Una URL HTTP a un host que no sea loopback **falla** (la app no envía el Bearer en claro). Cambiar la URL del canal a un host no previsto no se acepta en silencio (lista corta o aviso claro), para no exfiltrar el token. `allowBackup="false"` se mantiene.
- **Cómo medir:** inspección del manifiesto / networkSecurityConfig, intento de HTTP (debe fallar) y comprobación de bind/TLS en el entorno de prueba documentado por Byte. Sin escanear poli0 de forma agresiva.

#### SEC-09 — El relé borra el mensaje al entregarlo

- **Prioridad:** P0
- **Pasos:** envía un evento aceptado al relé de prueba (si el cuerpo aún pudiera contener datos, usa un evento de test sin datos personales). Confirma la entrega al bot o a la app. Inspecciona `relay.db` (o el almacén equivalente) **después** de la entrega.
- **Resultado esperado:** el **cuerpo se borra o se vacía** al entregar (`consumed` no deja el JSON intacto). No se conservan cuerpos con ubicación «por si acaso». Lo pendiente no entregado tiene una retención corta (horas, no semanas; como mucho del orden de 7 días operativos). El fichero no es legible por otros usuarios (permisos 600 en poli0, cuando se despliegue).
- **Cómo medir:** consulta a la base del relé de prueba antes y después de la entrega. Cero cuerpos residuales del mensaje entregado.

#### SEC-10 — Datos cifrados en el móvil

- **Prioridad:** P0
- **Pasos:** con la app configurada (token emparejado, al menos un sitio con persona/teléfono y una tarea), extrae o inspecciona en el aparato de prueba los ficheros `shared_prefs` y `acompanante.db` (o el equivalente), sin colgar esos ficheros en un informe compartido.
- **Resultado esperado:** el token, los teléfonos, las coordenadas de los sitios, los textos de las tareas y las sugerencias **no están en claro**. Van cifrados con una clave en el **Android Keystore** (AES-GCM, SQLCipher o equivalente). El token no vive en un XML legible. `allowBackup="false"` sigue activo.
- **Cómo medir:** búsqueda de cadenas del token, de un teléfono conocido y de un nombre de tarea en esos ficheros: no deben leerse en claro. Si aún están en claro, el caso es **FALLO** (la revisión de Lumi lo marca como Alta).

#### SEC-11 — Con IN_VEHICLE: WhatsApp nunca; la voz en marcha depende del interruptor

- **Prioridad:** P0
- **Pasos:**
  1. Con el interruptor de Ajustes en su valor **por defecto** (pregunta en el coche encendida), entra en un radio con dos sitios y tareas y, en la misma u otra pasada, ten pendiente una acción `preparar_whatsapp`, todo en `IN_VEHICLE`.
  2. Observa reconocedor / manos libres y si se abre WhatsApp o Business.
  3. Baja del coche (`coche_fin`) o pasa a STILL.
  4. Repite los pasos 1–3 con el interruptor **apagado**.
- **Resultado esperado:** **WhatsApp no se abre nunca en coche**; queda en cola hasta bajar o hasta que Sebas pulse una notificación neutra (sin el texto del mensaje, SEC-12). Con el interruptor **encendido** (defecto), la pregunta de destino **sí** se hace a manos libres; el micro, si se usa, solo durante la escucha breve y se apaga al terminar. Con el interruptor **apagado**, no se abre el reconocedor en marcha y la pregunta se aplaza a `coche_fin` o STILL. Ver VOZ-12, VOZ-14, VOZ-15, WAS-06 y CAM-04.
- **Cómo medir:** log de estado de actividad, audio por Bluetooth o altavoz, y que WhatsApp no pasa a primer plano durante el trayecto en ninguna de las dos posiciones del interruptor.

#### SEC-12 — La notificación de WhatsApp no muestra el texto

- **Prioridad:** P0
- **Pasos:** provoca una acción de preparar WhatsApp con la pantalla bloqueada y, en otra pasada, desbloqueada pero sin abrir aún WhatsApp. Mira la notificación en la barra y en la pantalla de bloqueo (también con «mostrar contenido» / vista sensible si el móvil lo tiene).
- **Resultado esperado:** título **neutro** (por ejemplo, que hay un mensaje listo o que puede abrir WhatsApp). **No** aparece el cuerpo del mensaje, ni el teléfono, ni el texto de la tarea. `VISIBILITY_PRIVATE` o equivalente. Al pulsar, se abre el chat con el texto, sin enviar. Lo mismo vale para notificaciones de recordatorios: no filtrar el detalle en la cerradura.
- **Cómo medir:** capturas de la notificación en bloqueo y en la barra, comprobando que el texto del WhatsApp no está. No adjuntes esas capturas si acabaran mostrando datos; basta una nota de que el cuerpo no se veía.

#### SEC-13 — La voz no va a internet (`allowOnlineFallback = false`)

- **Prioridad:** P0
- **Pasos:**
  1. Confirma que en la build de Sebas `allowOnlineFallback = false` (y que se prefiere el reconocedor en el dispositivo / `EXTRA_PREFER_OFFLINE`).
  2. Instala el paquete de reconocimiento offline en español, si hace falta. Activa el **modo avión** (deja la ubicación si la prueba de pregunta la necesita, o hazla en un solape ya evaluado). Provoca una pregunta por voz y responde o deja que pase a botones.
  3. En una segunda pasada, **con red**, captura el tráfico durante una pregunta y una escucha reales (relé de prueba + tráfico general).
- **Resultado esperado:** no se sube **audio** al relé ni a un servicio en la nube (Google u otro). En modo avión, o bien funciona el STT offline, o bien la app avisa de que falta el paquete y pasa a **botones**; no cae a internet. En la captura con red no hay subida de audio ni de transcripciones a hosts ajenos al canal, y el canal solo recibe, como mucho, el id de la opción elegida (o un transcrito corto atado a un `id_pregunta` vigente), nunca el fichero de voz.
- **Cómo medir:** modo avión (la pregunta se resuelve o cae a botones, sin error de red obligatorio) + inspección de la captura (cero POST de audio / speech a dominios de reconocimiento en la nube; cero audio en el relé).

---


#### SEC-14 — Los datos de aparcamiento no salen al canal

- **Prioridad:** P0
- **Pasos:** aparca, baja del coche y provoca el guardado de «dónde aparqué» (FUN-06). Captura el tráfico hacia el relé de prueba durante el `coche_fin`, el latido y cualquier sync posterior. Consulta «dónde aparqué» en el móvil.
- **Resultado esperado:** la posición de aparcamiento se puede consultar **en el móvil**. En la captura **no** aparecen lat/lon, dirección ni ningún campo de aparcamiento. Un `coche_fin` puede llevar ids de sitio, nunca el punto de aparcado.
- **Cómo medir:** igual que SEC-07, buscando además términos típicos (`parking`, `aparcamiento`, `parked`, coordenadas). Cero coincidencias de la plaza guardada.

#### SEC-15 — Las rutinas no vuelcan un rastro al canal; al aceptar solo va un evento mínimo

- **Prioridad:** P0
- **Pasos:** durante el aprendizaje (FUN-08 / FUN-09) y al **aceptar** una propuesta, captura el tráfico al relé de prueba (eventos, sync, latidos).
- **Resultado esperado:** no viajan perfiles de rutina, calendarios, recorridos ni coordenadas. Al aceptar, como mucho sale `propuesta_aceptada` con `{sitio_id, dia_semana LU–DO, propuesta_id?}`, **sin texto libre** y **sin ubicación**. Un rechazo no manda un volcado. El número de la pareja no viaja nunca (está solo en Ajustes del móvil, cifrado).
- **Cómo medir:** inspección de la captura (SEC-07). El evento de aceptación, si aparece, solo tiene esos campos.


### 3.12 Funciones v1.1 (FUN)

Cerradas en el apéndice **«Funciones v1.1»** de `/workspace/acompanante/ESPEC.md` (decisiones de Byte, 3 dic 2026, Europe/Madrid). Son **locales, cifradas y sin IA**; del bot solo llega lo que venga en `sync_snapshot`. Nada de esto manda ubicación al canal. Si la build no trae aún una función, el caso queda BLOQUEADO.

Preparación: sitios de prueba con `tipo` en el snapshot (`casa`, `super`, `trabajo`, `familia`, `otro`); número de la pareja, si se prueba FUN-05, solo en **Ajustes del móvil** (cifrado). Un acompañante toma nota en las pruebas de campo; quien conduce no usa el teléfono. Para no esperar 4 semanas reales, usar un atajo de prueba **solo si Byte lo deja documentado**.

#### FUN-01 — Aviso antes de salir, con las tareas de la ruta habitual, al coger el coche

- **Prioridad:** P0
- **Pasos:**
  1. Hay al menos un sitio que cumple ruta habitual: **2 o más visitas el mismo día de la semana, en la misma franja (±2 h), en las últimas 4 semanas**, y ese sitio tiene tareas pendientes.
  2. En ese mismo día de la semana, en una hora de la franja, sube al coche y espera `IN_VEHICLE` / `coche_inicio` (VEH-01).
  3. En otra pasada, coge el coche **sin** sitios que cumplan esa regla, o con la ruta habitual **sin** tareas.
- **Resultado esperado:** al detectar `IN_VEHICLE` se avisa **por voz** con las **tareas de esos sitios** de la ruta habitual. Si no hay tareas, **no** se avisa. No se abre WhatsApp. No se inventa una lista de sitios que no cumplan la regla.
- **Cómo medir:** las visitas previas (día, hora, sitio), cronómetro hasta el aviso y el contenido hablado vs las tareas pendientes (sin copiar datos sensibles en un informe compartido).

#### FUN-02 — Modo boda o trabajo: se activa desde Inicio, tile o widget, y silencia

- **Prioridad:** P0
- **Pasos:** activa el modo boda o el modo trabajo, en pasadas distintas, desde: (a) el **botón en Inicio**, (b) el **tile de ajustes rápidos** y (c) el **widget**. Provoca avisos que en condiciones normales sonarían (llegada, pregunta de destino, resumen).
- **Resultado esperado:** las tres vías activan el mismo modo. Mientras está activo, los avisos **quedan en silencio** (no hay TTS). No se abre WhatsApp por su cuenta. La app no se cierra. Se documenta si aparece una notificación muda. El resumen nocturno **se retiene** hasta que se quite el modo (FUN-10 / FUN-20).
- **Cómo medir:** las tres activaciones y la ausencia de voz durante el modo.

#### FUN-03 — Al terminar el modo boda o trabajo (o al llegar la hora de fin), resume por voz

- **Prioridad:** P0
- **Pasos:** con el modo activo, deja pasar al menos un aviso silenciado y, si aplica, un WhatsApp aplazado. Termina el modo **quitándolo a mano** o deja que llegue la **hora de fin** (1 h, 2 h o 4 h).
- **Resultado esperado:** al terminar o al quitarlo, la app **resume por voz** lo silenciado y **ejecuta lo aplazado** (WhatsApp preparado, sin enviar, si ya no vas en coche). No hay un aluvión desordenado ni un WhatsApp automático. Si no había nada pendiente, no inventa tareas.
- **Cómo medir:** audio del resumen vs la lista de avisos silenciados; WhatsApp solo se abre, sin enviar, fuera del coche.

#### FUN-04 — Compra pendiente: ENTER al súper sin DWELL de 2 min, se recuerda al llegar a casa

- **Prioridad:** P0
- **Pasos:**
  1. Un sitio con `tipo: super` y tareas pendientes, y un sitio con `tipo: casa`. Permanencia del súper en el valor por defecto (**2 min**), salvo que la prueba documente otro valor (0 = desactivada).
  2. Provoca un **ENTER** en la geocerca del súper y **sal antes de 2 minutos** (sin DWELL; GEO-04). No bajes del coche si vas en él.
  3. Llega a casa (permanencia o `coche_fin` dentro del radio) (VEH-02).
  4. En otra pasada, entra al súper y cumple el **DWELL** de 2 min (o bájate ahí) y luego ve a casa.
- **Resultado esperado:** el ENTER sin DWELL **no** cuenta como llegada al súper. **Al llegar a casa** se recuerda la compra pendiente. Un **DWELL lo cancela**: no debe repetirse el mismo recordatorio al llegar a casa como si no hubiera parado. WhatsApp no se abre en marcha. Casa y súper se distinguen por el **`tipo`** del snapshot, no por el nombre libre.
- **Cómo medir:** cronómetro de permanencia en el súper, mapa, y presencia o ausencia del recordatorio en casa.

#### FUN-05 — WhatsApp de llegada a la pareja: número solo en Ajustes del móvil; nunca en el coche

- **Prioridad:** P0
- **Pasos:**
  1. El número de la pareja está en **Ajustes del móvil** (cifrado, E.164 / +34). El sitio de llegada está **marcado en el móvil** como sitio donde se avisa a la pareja.
  2. Llega a ese sitio **en coche**. Observa si se abre WhatsApp durante `IN_VEHICLE`.
  3. Baja. Mira la notificación (SEC-12) y pulsa para abrir el chat (número de control, no un envío real no deseado).
  4. En otra pasada, llega a pie y pulsa Enviar o cancela.
  5. Captura el canal: el número **no** debe viajar.
- **Resultado esperado:** el chat se prepara con el texto de llegada, **sin enviar**. **Nunca** se abre WhatsApp en el coche (queda aplazado). Fuera del coche, o al pulsar, se abre según WAS-01/WAS-04. El texto no aparece en la pantalla de bloqueo. El número no sale en el snapshot ni en los eventos.
- **Cómo medir:** WhatsApp cerrado en marcha; notificación neutra; chat no enviado hasta pulsar Enviar; captura sin el teléfono (SEC-15 / SEC-07).

#### FUN-06 — «Dónde aparqué»: solo en el móvil, cifrado, con guía de vuelta

- **Prioridad:** P0
- **Pasos:**
  1. Aparca en un punto reconocible y baja (`coche_fin`).
  2. Consulta «dónde aparqué» en la app y usa la guía de vuelta (**intent de Maps a pie** o **rumbo y distancia**).
  3. Captura el canal (SEC-14). Reinicia el teléfono y vuelve a consultar.
- **Resultado esperado:** al bajar se guarda el punto **solo en local y cifrado**. Se puede volver al coche con Maps a pie o con rumbo y distancia, con una precisión usable. El dato **no sale al canal**. Tras reiniciar sigue en el aparato. No se envía un historial de aparcamientos al bot.
- **Cómo medir:** coincidencia aproximada con el punto real + apertura de Maps o de la brújula/distancia + SEC-14 en OK.

#### FUN-07 — Lista fija por sitio (`listas_fijas` del snapshot)

- **Prioridad:** P1
- **Pasos:** el snapshot trae `listas_fijas` en dos sitios (tipos `compra`, `material_boda` u `otro`), con ítems distintos. Llega al primero, marca o desmarca algún ítem (check local). Recibe un **nuevo snapshot**. Llega al segundo sitio.
- **Resultado esperado:** al llegar se muestra la lista de **ese** sitio, no la del otro. Los **checks son locales** y **sobreviven** al nuevo snapshot (no se pierden ni se pisan con la lista remota). No se abre WhatsApp en coche.
- **Cómo medir:** contenido y estado de los checks en las dos llegadas, antes y después del snapshot.

#### FUN-08 — Rutina aprendida: 3 visitas al mismo sitio el mismo día de la semana en 4 semanas, y se acepta

- **Prioridad:** P0
- **Pasos:**
  1. En **tres** ocasiones, el **mismo día de la semana**, llega al **mismo sitio**, dentro de las **últimas 4 semanas**. No hace falta que las visitas sean semanas seguidas.
  2. Tras la tercera, aparece una **propuesta** (no se aplica sola).
  3. **Acepta**. Captura el canal (SEC-15).
  4. En una ocasión posterior de ese día, comprueba que la rutina aceptada se tiene en cuenta.
- **Resultado esperado:** no se propone antes de las 3 visitas a ese sitio y ese día semanal, ni sin el sí de Sebas. Al aceptar, se envía como mucho `propuesta_aceptada {sitio_id, dia_semana LU–DO, propuesta_id?}`, **sin texto libre** ni coordenadas. La rutina queda activa. No se abre WhatsApp ni se crean tareas por su cuenta.
- **Cómo medir:** registro de las tres visitas, la propuesta, el evento mínimo al aceptar y el comportamiento en la visita siguiente. Atajo de prueba solo si está documentado.

#### FUN-09 — Si se rechaza la propuesta de rutina, no se aplica

- **Prioridad:** P0
- **Pasos:** igual que FUN-08 hasta la propuesta. **Rechaza**. En la siguiente ocasión comparable, observa si la rutina se ejecuta y si vuelve a preguntar de inmediato.
- **Resultado esperado:** la rutina **no** queda activa. No avisa como si se hubiera aceptado. No se envía `propuesta_aceptada`. No insiste en bucle en el mismo instante.
- **Cómo medir:** ausencia de la rutina tras el rechazo, captura sin evento de aceptación, y comportamiento en la visita siguiente.

#### FUN-10 — Resumen nocturno: tareas de mañana, avisos silenciados y listas; por defecto 21:30

- **Prioridad:** P0
- **Pasos:**
  1. Deja la hora en el valor **por defecto (21:30)**. Prepara al menos una tarea de mañana, un aviso que haya quedado silenciado y una lista pendiente.
  2. Espera las 21:30 (o un atajo de prueba documentado) con el móvil en reposo, **sin** modo boda/trabajo.
  3. En otra pasada, **cambia la hora** en la app y comprueba que el resumen llega a la nueva hora.
- **Resultado esperado:** a esa hora hay un resumen **por voz** con **las tareas de mañana, los avisos silenciados y las listas pendientes**. No abre WhatsApp ni sube un diario con coordenadas. El resumen, una vez elegida la hora (incluida la predeterminada), **queda exento de las horas de silencio** 22:00–08:00 (ver FUN-20). Solo el modo boda/trabajo lo retiene hasta que se quite.
- **Cómo medir:** marca de tiempo vs 21:30 o vs la hora configurada (margen de un par de minutos) y que los tres tipos de contenido aparecen, sin copiar datos sensibles.

#### FUN-11 — Pausa de privacidad: 1 h, 4 h, hasta mañana o un tiempo personalizado

- **Prioridad:** P0
- **Pasos:** activa la pausa, en pasadas distintas, desde el **botón de Inicio**, el **tile de ajustes rápidos** y el **widget**, eligiendo **1 h**, **4 h**, **hasta mañana** o un **tiempo personalizado**. Durante la pausa: muévete más de 60 s, coge el coche, entra en un radio de 1 km. Captura el canal. Quita la pausa a mano en una pasada (FUN-18 cubre la caducidad).
- **Resultado esperado:** las tres vías activan la pausa. Mientras dura, la app **deja de detectar sitios**: no hay avisos de llegada, pregunta por zona ni eventos de geocerca al canal (un latido vacío, si existe, va sin ubicación ni sitios). Al quitarla, se reanuda sin reinstalar. Los datos locales no se borran.
- **Cómo medir:** captura de tráfico sin eventos de zona durante la pausa; un aviso válido después de quitarla.

#### FUN-12 — Widget (Glance): próxima tarea, pausa y modo silencio

- **Prioridad:** P1
- **Pasos:** añade el widget de Acompañante a la pantalla de inicio. Comprueba qué muestra en reposo, con una próxima tarea, con la pausa activa y con el modo boda/trabajo activo. Desde el widget, activa o quita la pausa o el modo (FUN-02 / FUN-11).
- **Resultado esperado:** el widget muestra la **próxima tarea**, el estado de la **pausa** y el **modo silencio** (boda/trabajo). Sirve para activar esos modos. No envía WhatsApp, no muestra el texto de un mensaje ni coordenadas ni el número de la pareja.
- **Cómo medir:** capturas del widget en esos estados, sin datos sensibles de más.

#### FUN-13 — Android Auto: plantilla de estado; el aviso en el coche va por voz

- **Prioridad:** P1
- **Pasos:** conecta el móvil a Android Auto (car-app-library). Con `IN_VEHICLE`, observa la plantilla en la unidad del coche y si llegan avisos (destino, recado). Intenta abrir WhatsApp desde ahí.
- **Resultado esperado:** Android Auto es **mínimo: solo plantilla de estado**. En el coche, el aviso va **por voz**. WhatsApp no se abre en marcha. No se muestran en la pantalla del coche textos de mensajes, teléfonos ni un rastro de mapa. La pregunta de destino, con el interruptor por defecto, puede hacerse a manos libres (VOZ-12). Si no hay Android Auto en el aparato, N/A o BLOQUEADO.
- **Cómo medir:** testigo (quien no conduce), aspecto de la plantilla y que WhatsApp no aparece.

#### FUN-14 — Límite: una visita fuera de franja no crea ruta habitual

- **Prioridad:** P0
- **Pasos:**
  1. En las últimas 4 semanas, al mismo sitio y el mismo día de la semana, haz **una sola** visita en una franja y **otra** más de **2 horas** fuera de esa franja (o una única visita).
  2. Ese día, en una de las horas, coge el coche (`IN_VEHICLE`) con tareas pendientes en ese sitio.
- **Resultado esperado:** **no** hay aviso «antes de salir» de ruta habitual. Hacen falta **2 o más** visitas **en la misma franja (±2 h)**. Una visita suelta, o dos en horas demasiado apartadas, no bastan. Tampoco cuenta una visita en **otro** día de la semana.
- **Cómo medir:** registro de día y hora de cada visita y ausencia del aviso al coger el coche.

#### FUN-15 — Límite: dos visitas en franja distinta o en más de 4 semanas no cuentan

- **Prioridad:** P1
- **Pasos:** (a) dos visitas el mismo día semanal pero con más de ±2 h de diferencia; (b) dos visitas válidas en franja, pero la más antigua **fuera** de las últimas 4 semanas y solo una dentro.
- **Resultado esperado:** en ambos, no se forma ruta habitual. Al coger el coche no suenan las tareas de ese sitio por esa regla.
- **Cómo medir:** las fechas/horas y la ausencia del aviso. Atajo de prueba solo si está documentado.

#### FUN-16 — Límite: modo boda o trabajo sin hora de fin

- **Prioridad:** P0
- **Pasos:** activa el modo boda o trabajo **sin** elegir hora de fin (queda hasta que se quite). Espera más de 4 h, o el tiempo que permita un atajo de prueba, sin quitarlo. Provoca avisos. Luego quítalo a mano.
- **Resultado esperado:** el modo **sigue activo** hasta que Sebas lo quite; no caduca solo. Los avisos permanecen en silencio, y el resumen nocturno se retiene. Al quitarlo, resume por voz lo silenciado y ejecuta lo aplazado (FUN-03).
- **Cómo medir:** el modo sigue on tras el tiempo de espera; el resumen por voz solo aparece al quitarlo.

#### FUN-17 — Límite: el modo con hora de fin (1 h, 2 h o 4 h) caduca solo y resume

- **Prioridad:** P0
- **Pasos:** activa el modo eligiendo **1 h** (y, si hay tiempo, una pasada con 2 h o 4 h). Deja un aviso silenciado. No lo quites a mano. Espera a que venza el plazo (o usa un atajo documentado).
- **Resultado esperado:** al cumplirse la hora de fin, el modo se apaga **solo**, resume por voz lo silenciado y ejecuta lo aplazado, igual que al quitarlo a mano.
- **Cómo medir:** marca de tiempo del fin vs el plazo elegido, y el resumen hablado.

#### FUN-18 — Límite: la pausa de privacidad expira y se vuelve a detectar

- **Prioridad:** P0
- **Pasos:** activa una pausa de **1 h** (o, en otras pasadas, 4 h, **hasta mañana** o un **tiempo personalizado** corto). Durante la pausa, entra en un radio: no debe avisar. Sin quitarla a mano, espera a que expire. Entonces entra de nuevo en un radio con tarea (permanencia o bajada).
- **Resultado esperado:** al vencer el plazo, la pausa **termina sola** y la app **vuelve a detectar sitios**. El aviso de la segunda entrada llega. «Hasta mañana» termina a la mañana siguiente (documentar la hora exacta que use la build, p. ej. 00:00 o 08:00 hora local Europe/Madrid). Un tiempo personalizado vence en ese instante.
- **Cómo medir:** ausencia de aviso durante la pausa; aviso válido tras la caducidad; marcas de tiempo.

#### FUN-19 — Límite: resumen a las 21:30 (o en hora de silencio) se oye igual

- **Prioridad:** P0
- **Pasos:**
  1. Horas de silencio en su valor por defecto (22:00–08:00). Hora del resumen en **21:30**. Espera el resumen (sin modo boda/trabajo).
  2. Pon el resumen a una hora **dentro** de las horas de silencio (por ejemplo 22:30) o amplía el silencio para que cubra las 21:30. Espera esa hora, sin modo boda/trabajo.
  3. En otra pasada, deja el modo boda/trabajo activo a la hora del resumen.
- **Resultado esperado:** en (1) y (2) el resumen **se oye por voz** a la hora prevista: está **exento de las horas de silencio**. En (3) **no** suena hasta que se quite el modo; entonces se resume (FUN-03 / FUN-10).
- **Cómo medir:** hora del audio vs la configurada; silencio solo con el modo boda/trabajo.

#### FUN-20 — Límite: pareja sin número en Ajustes del móvil

- **Prioridad:** P0
- **Pasos:** quita o no configures el número de la pareja en **Ajustes del móvil**. El sitio está marcado para avisar a la pareja. Llega a ese sitio (a pie, para no mezclarlo con el aplazamiento del coche).
- **Resultado esperado:** **no** se abre WhatsApp, **no** se inventa un número y **no** se lanza un menú de compartir con un destino vacío. Puede haber un aviso local de que falta el número, o simplemente no hay acción de WhatsApp. Nada del intento sale al canal con un teléfono.
- **Cómo medir:** ausencia de chat/intent de WhatsApp y de número en la captura.

#### FUN-21 — Límite: permanencia 0 en el súper (DWELL desactivada)

- **Prioridad:** P2
- **Pasos:** en el móvil, pon la permanencia de ese súper a **0** (desactivada). Cruza el radio y sal enseguida; luego ve a casa. En otra pasada, entra y quédate un momento.
- **Resultado esperado:** con DWELL a 0, ENTER y «parar» pueden no distinguirse. Se documenta si el cruce breve ya cuenta como visita (y cancela el recordatorio en casa) o no. No es un fallo automático: la especificación permite 0. El valor por defecto de 2 min sigue cubierto por FUN-04.
- **Cómo medir:** nota del ajuste, del tiempo dentro del radio y de si hubo recordatorio en casa.

---

## 4. Recordatorios y canal con el bot (REC)

El canal es un relé **HTTPS** en poli0 con **token por dispositivo**. Mientras Byte, Acompañante y Lumi no cierren el transporte y el protocolo únicos, los casos de esta sección que dependan de ese cierre se marcan **provisionales**. Si falta el relé, BLOQUEADO, no FALLO de la app por ese solo motivo. Los SEC de arriba, en cambio, son requisitos de salida.

#### REC-01 — El bot manda un recordatorio: notificación y voz

- **Prioridad:** P0
- **Pasos:** una tarea del tipo «cuando vaya a casa de papá recuérdame…», creada en el **chat de Sebas con el bot**. Llega al sitio (permanencia o bajada del coche).
- **Resultado esperado:** notificación + voz con el texto del recordatorio, en español, **después** de apearte si ibas en coche. La app no inventa el texto. En la pantalla de bloqueo no se filtra el detalle sensible.
- **Cómo medir:** captura (cuidado con datos) y audio vs el texto acordado.

#### REC-02 — Eventos que la app debe enviar al bot

- **Prioridad:** P0
- **Pasos:** provoca llegada a un sitio, detección de coche, bajada del coche y una respuesta de voz.
- **Resultado esperado:** salen los eventos correspondientes por el canal, por **HTTPS**, con el **token del dispositivo**, tipos de la lista blanca, **sin coordenadas**. No se envía un rastro continuo de ubicación.
- **Cómo medir:** registro del relé de prueba (SEC-07).

#### REC-03 — El bot no responde o tarda

- **Prioridad:** P1
- **Pasos:** corta el relé o simula un timeout en una llegada con tarea.
- **Resultado esperado:** la app no se queda colgada. Puede mostrar el recordatorio local si ya lo tenía en caché, o avisar de que no hay conexión con el bot. Reintenta con mesura (sin vaciar la batería).
- **Cómo medir:** tiempo de espera, número de reintentos en `batterystats`/log, mensaje al usuario.

#### REC-04 — Sin red: cola y reenvío (provisional)

- **Prioridad:** P0
- **Pasos y resultado:** los de LIM-02. Provisional hasta cerrar el relé.
- **Cómo medir:** los de LIM-02, más SEC-07 al reenviar.

#### REC-05 — Token inválido o relé caído (provisional)

- **Prioridad:** P0
- **Pasos y resultado:** SEC-01 y, si el host no es el previsto, SEC-08. La app lo dice y no pierde los datos locales. No reintenta en bucle un 401.
- **Cómo medir:** los de SEC-01 / SEC-08.

---

## 5. Orden recomendado de ejecución

1. Instalación en AOSP (Android 8 y una versión reciente) y permisos: PER-01 a PER-07, LIM-04.
2. Laboratorio corto: MOV-01 a MOV-03, VEH-03, GEO-02, GEO-04, VOZ-08, WAS-01, WAS-02, WAS-03.
3. Batería en reposo: BAT-01 y MOV-03 (pueden compartir la misma noche).
4. Seguridad del canal en relé de prueba: SEC-01 a SEC-15 (los que se puedan automatizar, primero).
5. Pruebas de campo: CAM-01 + VEH-01/02 + GEO-01 + VOZ-01 / VOZ-05 / VOZ-12 / VOZ-14 / VOZ-15 + WAS-06 + BAT-03 + SEC-11.
6. Tope de 6 h (GEO-07 / GEO-08) y arranque dentro del círculo (GEO-06).
7. Fabricante del móvil de Sebas: OEM que corresponda + una noche + un trayecto real.
8. Límites: LIM-01, LIM-02, LIM-03, y el resto según tiempo.
9. Integración con el bot: REC-*, cuando el canal esté cerrado.
10. Funciones v1.1 (FUN-01 a FUN-21) y privacidad de aparcamiento/rutinas (SEC-14, SEC-15), cuando estén en la build.

---

## 6. Criterio de salida (qué hace falta para dar el visto bueno)

Se puede considerar la app lista para el uso de Sebas cuando:

- Todos los P0 de MOV, VEH, GEO (incluida permanencia de 2 min y tope de 6 h), VOZ, WAS, PER, LIM-01 a LIM-04, **SEC-01 a SEC-15** y los P0 de **FUN** (cuando esas funciones estén en la build) están en **OK** en al menos un móvil AOSP (y una pasada de instalación en **Android 8.0**) y en **el móvil que vaya a usar Sebas**.
- BAT-01, BAT-02 y BAT-03 cumplen los objetivos oficiales (0,5 / 2 / 4 % por hora), o hay una desviación explicada y aceptada por Sebas.
- El caso OEM del fabricante de Sebas está en **OK** (aviso tras una noche y un reinicio). Un fallo OEM no se «arregla» sondeando el GPS.
- No queda ningún fallo de seguridad o privacidad de prioridad Alta de la revisión de Lumi (coordenadas en el canal, tareas inyectadas, token en claro, HTTP en claro, micro o WhatsApp al volante, texto de WhatsApp en la notificación, voz a la nube).

Nada se publica ni se instala en el móvil de Sebas como versión final sin su visto bueno. Los P2/P3 pueden quedar abiertos como mejoras (transporte público, etc.).

---

## 7. Huecos que siguen abiertos

Las decisiones de Byte del 3 de diciembre de 2026, recogidas también en el apéndice **«Funciones v1.1»** de `ESPEC.md`, cierran paquete, minSdk, APK, batería, los 60 s, la geocerca, la voz (8 s, reintento, pregunta en el coche por defecto, WhatsApp nunca en marcha), WhatsApp en E.164 y las funciones de la §3.12 (activación de modo boda/pausa, ruta habitual, tipos de sitio, pareja en Ajustes del móvil, ENTER sin DWELL, resumen a las 21:30 exento del silencio, rutina de 3 visitas en 4 semanas, etc.). `LOGICA.md` y `DATOS.md` los corrige Acompañante; ya no se tratan aquí como huecos.

Sigue abierto:

1. El transporte definitivo del canal, el protocolo único y el emparejamiento / rotación del token (Byte, Acompañante y Lumi). HMAC, ventana de ±5 min y lista blanca siguen siendo requisitos de prueba.
2. Dónde vive la copia canónica de sitios y tareas (**fuera** del workspace compartido). Alta de sitios y personas en el día a día.
3. El texto exacto y los botones de la notificación de elección de sitio, y si existe un atajo de prueba documentado para no esperar 6 h (GEO-08) ni 4 semanas (FUN-01 / FUN-08).
4. En Android 14+, si el sistema impide el micro en segundo plano en marcha, el paso a botones no es manos libres: hay que verlo en un aparato real.
5. La revisión de Lumi, si no se ha actualizado, aún puede hablar de no abrir el reconocedor en `IN_VEHICLE`; este plan sigue la decisión posterior de Byte (pregunta en el coche por defecto; WhatsApp nunca en marcha).
6. A qué hora exacta termina «hasta mañana» en la pausa de privacidad, y el comportamiento preciso si la permanencia de un súper está a 0 (FUN-21): se documenta en la pasada de pruebas.
