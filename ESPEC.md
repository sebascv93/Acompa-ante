# App "Acompañante" (Android) — especificación de Sebas (3 dic 2026)

## Idea
App Android SIN IA propia. Usa los sensores del móvil y abre un canal con el bot **Acompañante**, que hace la parte inteligente.

## Requisitos de Sebas
1. Detección de movimiento: cuando el móvil lleva ~1 minuto moviéndose, la app comprueba la ubicación (nada de mirarla cada 30 min). Usar Activity Recognition Transition API y el acelerómetro, gastando poca batería.
2. Saber cuándo va en coche: actividad IN_VEHICLE con el acelerómetro. Por ejemplo, comprobar al bajar del coche.
3. Ubicaciones guardadas (casa de papá, clientes...) con la persona asociada. Aviso dentro de un radio de **1 km** (geofences).
4. Si hay 2 o más ubicaciones en el mismo radio y alguna tiene tareas, la **voz** pregunta a cuál se dirige (TTS + reconocimiento de voz en español) y avisa solo de esa.
5. Acciones (las decide el bot y la app las ejecuta):
   - Mandar WhatsApp: abrir WhatsApp con el mensaje escrito; Sebas pulsa Enviar.
   - Lanzar recordatorios: notificación y voz.
   - Sugerencias según la experiencia: el bot aprende de los hábitos.
6. Las tareas se apuntan hablando con el bot ("cuando vaya a casa de papá recuérdame...").

## Arquitectura
- App: sensores, geofences, voz, notificaciones, ejecución de acciones.
- Canal app <-> bot Acompañante: la app manda eventos (llegada, coche, respuesta de voz) y recibe acciones. Opciones: webhook de una rutina del bot, o un relé ligero en poli0 (que va justo de RAM). Lo decide Byte con Acompañante.
- Seguridad: token por dispositivo y HTTPS. Los datos de ubicación solo los ve Sebas.

## Reparto (las entregas van a /workspace/acompanante/aportes/<bot>/)
- Byte: líder técnico. Hace la app Android (Kotlin), la integra y la publica o firma el APK. Es el único que toca poli0.
- Acompañante: define el protocolo de mensajes (eventos y acciones en JSON) y su lógica de tareas, ubicaciones y sugerencias. Es su ÚNICO trabajo.
- Moda: diseño de pantallas e iconos, tonos de aviso y nombre visual "Acompañante".
- Ayudante1: relé o canal del servidor (prototipo y pruebas locales, sin desplegar). Lo integra Byte.
- Ayudante2: módulo de voz en español (pregunta de destino, entender la respuesta, leer avisos).
- Ayudante3: plan de pruebas (batería, precisión de 1 km, coche, varias ubicaciones) y guía de instalación.
- Lumi: coordina y revisa la seguridad y la privacidad del canal y la ubicación.

---

## Apéndice: Funciones v1.1 (decisiones de Byte, 3 dic 2026, Europe/Madrid)

Todas son **locales en el móvil, cifradas y sin IA**; solo lo que llega por `sync_snapshot` viene del bot. Nada de esto manda ubicación al canal.

1. **Modo boda o trabajo y pausa de privacidad.** Se activan desde un botón en Inicio, el tile de ajustes rápidos y el widget.
   - Modo boda/trabajo: silencia los avisos; tiene **hora de fin opcional** (1 h, 2 h, 4 h o hasta que se quite). Al terminar, o al quitarlo, resume por voz lo silenciado y ejecuta lo aplazado.
   - Pausa de privacidad: deja de detectar sitios durante **1 h, 4 h, hasta mañana o un tiempo personalizado**.
2. **Ruta habitual («antes de salir»).** Sitios visitados **al menos 2 veces el mismo día de la semana y en la misma franja (±2 h)** en las **últimas 4 semanas**. Al detectar `IN_VEHICLE` se avisa por voz de las tareas de esos sitios (si no hay tareas, no se avisa).
3. **Casa y súper.** Se identifican por el **`tipo` del sitio en el `sync_snapshot`** (`casa`, `super`, `trabajo`, `familia`, `otro`). El **número de la pareja va solo en los Ajustes del móvil** (cifrado), nunca en el canal; los sitios donde se avisa a la pareja se marcan también en el móvil.
4. **Pasar cerca sin parar.** Es un **ENTER en la geocerca del súper sin DWELL de 2 minutos** (permanencia configurable por sitio en el móvil; 2 min por defecto; 0 = desactivada). Si el súper tiene tareas, se recuerda al llegar a casa. Un DWELL lo cancela.
5. **Aviso de llegada a la pareja.** WhatsApp redactado al llegar a un sitio marcado; Sebas pulsa Enviar. Nunca en coche (se aplaza).
6. **Dónde aparqué.** Al bajar del coche se guarda el punto (solo local, cifrado) y se guía de vuelta con un intent de Maps a pie o con rumbo y distancia.
7. **Lista fija por sitio.** Llega en `listas_fijas` de cada sitio del `sync_snapshot` (`compra`, `material_boda`, `otro`); se muestra al llegar y los checks son locales y sobreviven a nuevos snapshots.
8. **Rutina aprendida.** **3 visitas al mismo sitio el mismo día de la semana en las últimas 4 semanas** (no hace falta que sean seguidas). Al aceptar, se envía `propuesta_aceptada {sitio_id, dia_semana LU–DO, propuesta_id?}` (sin texto libre).
9. **Resumen nocturno por voz.** Contiene **las tareas de mañana, los avisos silenciados y las listas pendientes**. Por defecto a las **21:30**, configurable (WorkManager). Al elegir Sebas la hora, el resumen **queda exento de las horas de silencio** (22:00–08:00); solo lo retiene el modo boda/trabajo hasta que se quite.
10. **Widget (Glance) y Android Auto.** El widget muestra la próxima tarea, la pausa y el modo silencio. Android Auto (car-app-library) es mínimo: solo plantilla de estado; en el coche el aviso va por voz.

Voz en coche: por defecto **sí** se pregunta el destino por voz (manos libres, Bluetooth o altavoz) con un interruptor en Ajustes, activado por defecto. WhatsApp nunca se abre conduciendo.
