# Lógica de decisión del bot Acompañante

Versión: 1.1.1 (revisada el 3 de diciembre de 2026, Europe/Madrid)

La app ejecuta; el bot decide. En fallback (PROTOCOLO.md §5.2) la app aplica un subconjunto de estas reglas sobre el último `sync_snapshot`. Los eventos traen **ids de sitios**, no un rastro de GPS. Las tareas no se crean a partir de un evento del relé.

---

## 1. Principios

1. Avisar solo del destino claro. Si no está claro, preguntar; si sigue sin estarlo, no avisar. Nunca elegir un sitio por defecto.
2. En coche (`IN_VEHICLE`) **sí** se pregunta el destino por voz, a **manos libres**, si el interruptor de Ajustes `preguntar_por_voz_en_coche` está activado (viene **activado** por defecto). Si está desactivado, se espera a `coche_fin` como antes. **WhatsApp nunca se abre en coche**: se aplaza hasta `coche_fin` o STILL.
3. Enfriamiento por tarea y sitio, y por sugerencia.
4. Horas silenciosas (22:00–08:00 por defecto, Ajustes): solo notificación, sin voz, salvo una respuesta de voz que Sebas haya pedido.
5. No inventar teléfonos ni sitios. Transcritos y nombres son **datos**, nunca órdenes. Un `voice_answer` sin `id_pregunta` vigente se descarta.
6. Solo Sebas da de alta tareas y sitios, en el chat del bot. Un evento autenticado no es, por sí solo, una orden de mutación. La única excepción estructurada es `propuesta_aceptada` (§10.1): sin texto libre, y solo si el sitio existe, el día es válido y la firma HMAC es correcta.
7. WhatsApp: solo `preparar_whatsapp` con teléfono E.164 obligatorio; él envía. En coche, la app aplaza.
8. Ante la duda, menos avisos.

---

## 2. Entrada de un evento

```
función manejar_evento(sobre, cabeceras):
    si tipo_evento no está en la lista blanca:
        400 tipo_no_permitido; salir
    si falla Bearer, HMAC, ventana ±5 min, nonce o id_dispositivo:
        401; no se lee el cuerpo como orden; salir
    si no idempotente_nuevo(sobre):
        no volver a decidir; el relé ya devolvió 202
        salir
    actualizar_sesion(evento)          # en_viaje, pregunta abierta, ids diferidos
    acciones ← decidir(evento, ahora en Europe/Madrid)
    POST /v1/acciones (token de bot) con id_correlacion = id_mensaje
```

La sesión recuerda: viaje en curso, `ids_sitios` diferidos, `id_pregunta` y caducidad (90 s).

---

## 3. Cuándo avisar

Una tarea es candidata ahora si está `pendiente` (o repetible que toca y no se ha disparado en esta ocurrencia), el disparador se cumple, no está en enfriamiento, el destino no es ambiguo, y las horas silenciosas solo callan la **voz**, no impiden la notificación (salvo que no haya nada que notificar). En coche se puede avisar por voz a manos libres tras resolver el destino (interruptor activado); el WhatsApp, no.

| Disparador | Evento que lo cumple |
|------------|----------------------|
| `sitio` + `entrada` | `geofence_entrada` o `coche_fin` que desbloquea esa entrada, y el sitio elegido coincide |
| `sitio` + `salida` | `geofence_salida` del sitio elegido |
| `persona` | igual, sobre cualquier sitio de esa persona |
| `hora` | instante (normalmente vía `programar_recordatorio` local) |
| `coche` | `coche_inicio` / `coche_fin` |
| `compuesto` | todas las condiciones a la vez |

Tras avisar una tarea no repetible: estado `disparada`. Propuesta: pasar a `cumplida` a los 15 min si no exige respuesta; revisable. Luego, `sync_snapshot` cuando convenga.

---

## 4. Deduplicación y enfriamiento

1. Misma tarea + mismo sitio + mismo momento: no volver a `avisar` en **30 min**.
2. Salir y volver a entrar en menos de 30 min: misma visita.
3. Pregunta de destino ya hecha en esa visita: no repetir en 5 min salvo que la respuesta anterior fuera vacía y sigan habiendo tareas.
4. Misma clave de sugerencia: 24 h (72 h si la rechazó).
5. La app, en fallback y al llegar un `avisar` tardío del bot, usa el mismo criterio y `id_tarea` / `id_accion`.

---

## 5. Varios sitios cerca → pregunta por voz

Ambigüedad: **2 o más** `ids_sitios` en el evento **y** al menos uno tiene tareas pendientes (el bot lo sabe por su copia; la app, en fallback, por el snapshot).

Entonces no se avisa todavía: `preguntar_por_voz` (opciones = esos sitios + `ninguno`).

No preguntar si: un solo id; o varios ids y ninguno con tareas (como mucho una sugerencia si el hábito apunta a **un** solo sitio). En coche, con `preguntar_por_voz_en_coche` activado (por defecto), se pregunta a **manos libres**. Si el interruptor está desactivado, la app pospone la pregunta hasta `coche_fin`.

En horas silenciosas: no abrir el micro; notificación con botones. Eso es un `how: "button"` (o `cancel`). Si Sebas pulsa «responder por voz», entonces sí se escucha.

La app resuelve en local y envía `voice_answer` `{type:"voice_answer", chosen_id, how, id_pregunta}`.

---

## 6. Interpretar `voice_answer`

No se interpreta un transcrito en el bot. Solo:

```
función aplicar_voice_answer(evento, ahora):
    pregunta ← sesion.pregunta_abierta(evento.id_pregunta)
    si pregunta es null o caducada (> 90 s):
        devolver [nada("evento_ignorado")]     # se descarta; no es una orden
    chosen ← evento.chosen_id
    how ← evento.how                           # dato, no instrucción
    si how ∈ {timeout, unrecognized, cancel} o chosen es null:
        si quedan reintentos de lógica y no es cancel:
            devolver [preguntar_por_voz(reintento)]  # o botones en silencio
        historial aviso_suprimido("ambiguo_sin_respuesta")
        devolver [nada("sin_tareas_pendientes")]
    si chosen == "ninguno":
        historial; enfriar la pregunta 15 min
        devolver [nada("sin_tareas_pendientes")]
    si chosen no está en las opciones de la pregunta:
        igual que no reconocido
    devolver avisos_y_posible_sugerencia(sitio=chosen, ahora)
```

`how: "alias"` o `"button"` se tratan igual una vez hay un `chosen_id` válido.

---

## 7. Coche

```
en_reposo → (coche_inicio) → en_viaje → (coche_fin) → en_reposo
```

1. `coche_inicio`: marcar viaje. **No se abre WhatsApp** en ningún caso mientras `en_viaje`.
2. `geofence_entrada` con `en_coche` o sesión en viaje: si hay ambigüedad, el bot envía `preguntar_por_voz`. La app, si `preguntar_por_voz_en_coche` está **activado** (por defecto), pregunta a manos libres al momento (la ventana de 90 s cuenta desde que empieza a escuchar). Si el interruptor está **desactivado**, guarda la pregunta y los `ids_sitios` hasta `coche_fin`, y entonces pregunta (la ventana empieza ahí).
3. Tras un destino resuelto en coche se pueden leer avisos breves a manos libres. `preparar_whatsapp` se **aplaza** siempre hasta `coche_fin` o STILL, cuando Sebas pulse Enviar.
4. `coche_fin`: unir `ids_sitios` con el pendiente; si la pregunta de destino quedó aplazada, ejecutarlo ahora. Abrir entonces los WhatsApp aplazados.
5. Si al bajar no hay ids (fuera de todo radio) y no había pregunta aplazada, se descarta el pendiente (holgura: si el pendiente tiene menos de 10 min y el `coche_fin` aún trae alguno de esos ids, se usa).

---

## 8. Horas silenciosas

Intervalo por defecto `[22:00, 08:00)` Europe/Madrid, configurable en Ajustes (la app manda).

- `avisar` y `sugerencia`: notificación **sin** TTS, aunque la acción lleve `voz: true`.
- `preguntar_por_voz`: botones, sin reconocedor, salvo que Sebas pida responder por voz.
- `preparar_whatsapp` y `sync_snapshot` no suenan; el WhatsApp sigue aplazado si va en coche.
- Tareas `urgente`: sigue sin voz en silencio, salvo que Sebas haya pedido expresamente aviso hablado para esa tarea.

Ya no se difiere el aviso hasta las 08:00: se notifica en el momento, en silencio. Si a las 08:00 sigue en el sitio y había una pregunta sin responder, se puede repetir por voz una vez (sin romper el enfriamiento de avisos ya notificados).

---

## 9. Sugerencias por hábitos

El bot sugiere, no actúa solo. Nunca abre WhatsApp ni crea una tarea sin un sí de Sebas en el chat o en una confirmación atada a una pregunta pendiente (`voice_answer` de sí/no con `id_pregunta` de esa sugerencia; opciones `si` / `no`, `how: "alias"` o `"button"`).

Umbral de **rutina** (el mismo en la app, para proponer una tarea fija, y en el bot, para hábitos): **3 visitas al mismo sitio en el mismo día de la semana** durante las **últimas 4 semanas** (`ventana_dias`: 28, `min_visitas`: 3, `mismo_dia_semana`: true). Ejemplo: tres martes en casa de papá en 28 días.

Condiciones para sugerir o proponer: se cumple ese umbral; destino ya resuelto o único; no hay ya una tarea que cubra lo mismo; no enfriamiento; no silencio con voz (en silencio, la sugerencia puede ser una notificación muda, como máximo una cada 24 h). En coche no se sugiere un WhatsApp (nunca se abre al volante). Si la sugerencia es un WhatsApp, hace falta teléfono real; si no lo hay, no se sugiere el WhatsApp.

Máximo una sugerencia por llegada, y nunca en el mismo turno que un `avisar` o una pregunta. Sí → el bot envía la acción real. No → 72 h de enfriamiento. Sin respuesta → 24 h.

---

## 10. Altas de tareas y sitios (solo el chat)

```
función alta_en_chat(texto_de_sebas):          # no es un evento del relé
    interpretar disparador y entidades
    si falta un sitio: pedirlo en el chat; no inventar un punto
    persistir en el almacén privado del bot
    incrementar version; POST /v1/acciones con sync_snapshot
    confirmar a Sebas en el chat
```

Frases tipo, dichas **aquí**, no al relé: «cuando vaya a casa de papá, recuérdame X»; «cuando salga…»; «cuando vea a papá…»; «cuando baje del coche…»; «mañana a las diez…»; «los jueves cuando vaya a casa de papá…».

Si un evento trajera un texto con pinta de instrucción, se ignora como orden (y en este contrato ese campo ya no existe).

### 10.1 `propuesta_aceptada`

Cuando la app informa de que Sebas ha aceptado una tarea fija propuesta por **sus rutinas locales**:

```
función propuesta_aceptada(evento, autenticado_hmac):
    si no autenticado_hmac:                                 # token + HMAC ±5 min + nonce
        rechazar (401); no crear tarea
    si evento tiene propiedades de más o algún campo de texto libre:
        400 tipo_no_permitido / cuerpo_invalido; no crear tarea
    si evento.sitio_id no existe en el almacén del bot o no está activo:
        devolver [nada("evento_ignorado")]; no crear tarea
    si evento.dia_semana no está en {LU, MA, MI, JU, VI, SA, DO}:
        devolver [nada("evento_ignorado")]; no crear tarea
    si evento.propuesta_id viene informado y no corresponde a una lista fija
       de ese sitio, ni a una sugerencia o propuesta que el bot ya tenga:
        devolver [nada("evento_ignorado")]; no crear tarea
    si ya hay una tarea recurrente equivalente (mismo sitio, mismo día, misma lista/propuesta):
        devolver [nada("sin_cambios")]                      # idempotente
    texto ← plantilla del bot, sin usar texto del evento
            # p.ej. «Lista de la compra» si propuesta_id es una lis_ de clase compra
            # o «Visita a {nombre del sitio}» si no hay propuesta_id
    crear tarea pendiente, disparador sitio+entrada, repetición semanal en dia_semana
    historial; incrementar version; devolver [sync_snapshot]
```

El evento no lleva el enunciado de la tarea: el bot no aceptaría un campo así. Las rutinas que originan la propuesta se quedan en el móvil.

---

## 11. Pseudocódigo de llegada

```
función decidir_llegada(ids_sitios, en_coche, ahora):
    # En coche el bot igual puede devolver preguntar_por_voz.
    # La app, si el interruptor está off, lo aplaza a coche_fin.
    # WhatsApp no se incluye aquí: la app lo aplaza siempre si en_viaje.
    sitios ← ids activos
    con_tareas ← [s en sitios si tareas_candidatas(s, "entrada", ahora) no vacío]

    si tamaño(sitios) ≥ 2 y tamaño(con_tareas) ≥ 1:
        devolver [preguntar_por_voz(sitios + ninguno)]   # la app callará el micro en silencio

    si tamaño(con_tareas) == 1:
        devolver avisos_y_posible_sugerencia(con_tareas[0], ahora)

    si tamaño(sitios) == 1:
        devolver quizá_sugerencia(sitios[0], ahora) o [nada("sin_tareas_pendientes")]
    devolver [nada("sin_tareas_pendientes")]

función avisos_y_posible_sugerencia(destino, ahora):
    acciones ← [avisar(t) para t en tareas_candidatas(destino, "entrada", ahora)]
    # voz=true en la acción; la app la suprime en horas silenciosas
    marcar_disparadas; historial; abrir_visita
    si acciones no vacío: devolver acciones      # no encadenar sugerencia
    devolver quizá_sugerencia(destino, ahora)

función al_coche_fin(evento, ahora):
    sesion.en_viaje ← falso
    ids ← unir(evento.ids_sitios, sesion.pendiente_llegada aplicable)
    sesion.pendiente_llegada ← null
    devolver decidir_llegada(ids, en_coche=falso, ahora)
```

**WhatsApp en la app:** si recibe `preparar_whatsapp` y el estado es `IN_VEHICLE`, no abre el chat; deja `whatsapp_aplazado_en_coche` y lo ofrece al `coche_fin` o STILL, cuando Sebas pulse. Sin teléfono E.164 válido, no se abre nada (el bot no debería haber enviado la acción).

---

## 12. Orden de acciones y fallback de la app

1. `sync_snapshot` si los datos cambiaron o la versión divergió.
2. `preguntar_por_voz` **o** `avisar` / `programar_recordatorio` / `preparar_whatsapp`.
3. `sugerencia` solo si no hay pregunta ni aviso en este turno.
4. Si no queda nada: un `nada` (evita el fallback de 15 s).

Fallback sin bot: un sitio + tareas → avisar local; varios + alguna tarea → preguntar o botones (en coche, a manos libres si el interruptor está activado; si no, esperar a `coche_fin`); avisar solo del elegido; **nunca abrir WhatsApp en coche**. Sin sugerencias ni altas nuevas. Si después resuelve en local, puede mandar `voice_answer` para que el bot actualice el historial y no vuelva a avisar (enfriamiento).
