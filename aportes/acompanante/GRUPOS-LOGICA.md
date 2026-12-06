# Grupos v3: tareas compartidas, gestión del grupo, visibilidad y cercanía

Versión 1.0.0 (6 dic 2026, Europe/Madrid). Autor: bot Acompañante. Lo consume Lumi en la app; Lumi revisa la seguridad/RLS antes de pedir el OK a Sebas.
Implementación: `supabase/acompanante_v3_grupos.sql` (requiere `acompanante_v2.sql`; idempotente; solo esquema `acompanante`; no programa nada ni habilita extensiones).
Pruebas: `supabase/tests/grupos_v3_pruebas.sql` (78 comprobaciones, todo en `BEGIN … ROLLBACK`).
Independiente del chat (`acompanante_v3_chat.sql`): se pueden aplicar en cualquier orden.

## 1. Modelo (qué cambia)

| Objeto | Cambio |
|---|---|
| `tareas.compartida boolean default false` | **nuevo**. Tarea «para todo el grupo»: necesita `grupo_id` y **no** lleva `asignado_a` (check `tareas_compartida_chk`) |
| `tareas.completada_por uuid`, `tareas.completada_en timestamptz` | **nuevos**. Quién y cuándo la marcó hecha. Los pone el servidor; el cliente no puede falsearlos |
| `miembros.invisible_hasta timestamptz` | **nuevo**. `null` = visible. Mientras sea futura, ese miembro no participa en la cercanía de ese grupo (ni como quien se mueve ni como «el otro») |
| `miembros.solo_con_tareas boolean default true` | **nuevo**. Si es `true`, su posición solo se guarda y compara en ese grupo cuando tiene alguna tarea pendiente con el grupo |
| índices | `tareas(grupo_id)`, `tareas(asignado_a)`, `tareas(duenyo)`, `miembros(usuario_id)` |

Tipos de tarea vistos desde un usuario: **mía** (soy el dueño), **para mí** (me la han asignado), **del grupo** (compartida en un grupo del que soy miembro).

## 2. RPC (todas `authenticated`, SECURITY DEFINER, `search_path` fijo; `anon` no)

### `crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean) returns uuid`
- Texto 1–500 (recortado). `origen = 'app'`, dueño = quien llama.
- `p_sitio`: `null` o un sitio **propio**.
- `p_asignado`: `null`, uno mismo (se guarda como `null`) u otra persona. Si hay `p_grupo`, tiene que ser miembro de ese grupo; si no, tiene que compartir algún grupo conmigo.
- `p_grupo`: `null` o un grupo del que soy miembro.
- `p_compartida = true` exige `p_grupo` y nada de `p_asignado`.
- Errores: `sin sesión`, `texto no válido`, `una tarea compartida necesita grupo`, `una tarea compartida no lleva asignado`, `no eres miembro de ese grupo`, `el asignado no es de ese grupo`, `el asignado no comparte grupo contigo`, `sitio no válido` (en INSERT/UPDATE directos, el trigger puede dar además `una tarea compartida necesita grupo y no lleva asignado`). Al editar como no dueño: `solo puedes cambiar el estado de esta tarea` y `solo el dueño puede cancelar la tarea`.

### `completar_tarea(p_tarea uuid) returns void`
La pueden completar el dueño, el asignado o, si es compartida, cualquier miembro del grupo. Es idempotente (si ya está hecha, no hace nada). Rellena `completada_por`/`completada_en`. Errores: `tarea no encontrada` (también si no tienes permiso: no revela que existe) y `la tarea está cancelada`.

### `mis_tareas() returns jsonb`
Array de tareas mías, para mí y del grupo: todas las pendientes, más las hechas o canceladas de los últimos 30 días (máximo 500, primero las pendientes y después las más recientes). Cada elemento:
```json
{"id": "…", "texto": "Comprar pan para la comida del domingo", "estado": "pendiente", "origen": "app",
 "relacion": "mia|para_mi|grupo", "duenyo": "…", "duenyo_nombre": "Ana",
 "sitio_id": "…", "sitio_nombre": "Ferretería", "asignado_a": null, "asignado_nombre": null,
 "grupo_id": "…", "grupo_nombre": "Familia", "compartida": true,
 "completada_por": null, "completada_por_nombre": null, "completada_en": null, "creado": "…", "actualizado": "…"}
```
`sitio_nombre` es el nombre del sitio **del dueño** (nunca coordenadas). Para filtros de la app: Mías = `relacion = 'mia'` · Para otros = `mia` con `asignado_a` · Del grupo = `compartida`.

### `salir_grupo(p_grupo uuid) returns void`
- Si soy el **único administrador** y quedan más miembros → error `eres el único administrador: transfiere la administración antes de salir`.
- Si soy el **último miembro** → el grupo se borra.
- Al salir se limpian las tareas (ver §4).

### `transferir_admin(p_grupo uuid, p_usuario uuid) returns void`
Solo un admin. El otro pasa a `admin` y yo a `miembro` . Errores: `solo el administrador`, `elige a otro miembro`, `no es miembro de ese grupo`.

### `borrar_grupo(p_grupo uuid) returns void`
Solo un admin (si no, `solo el administrador`). Borra el grupo, sus miembros y sus avisos de cercanía. Las tareas **no se borran**: se desligan del grupo (§4).

### `fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void`
- `p_hasta`: «invisible hasta…» en ese grupo. `null` o una fecha pasada = visible ya. Como mucho, un año.
- `p_solo_con_tareas`: `null` = no cambiar.
- Errores: `no eres miembro de ese grupo`, `fecha no válida`.
- Si con eso dejo de participar en todos mis grupos, se borra al momento mi posición aproximada.

## 3. Reglas de seguridad

1. **El asignado solo cambia el estado.** RLS (`tareas_editar`) deja actualizar al dueño, al asignado y, si es compartida, a los miembros del grupo. Encima, el trigger `tareas_proteger` impide a quien no es el dueño, en las escrituras directas de la app, cambiar cualquier columna salvo `estado` (y solo entre `pendiente` y `hecha`; cancelar es cosa del dueño). Borrar sigue siendo solo del dueño. El trigger no es SECURITY DEFINER a propósito: necesita ver el rol real (`authenticated`). Las RPC SECURITY DEFINER hacen sus propias comprobaciones.
2. **Coherencia de grupo, asignado y sitio en cualquier vía** (RPC o INSERT/UPDATE directo): trigger `tareas_validar`. Corrige un hueco de v2: un usuario podía poner en su tarea el `grupo_id` de un grupo ajeno, o el `sitio_id` de otra persona.
3. **La posición aproximada nunca se devuelve a otros miembros.** `ubicaciones_aprox` y `avisos_throttle` siguen sin acceso para `authenticated`. `actualizar_ubicacion` solo devuelve `{"avisos":[{"otro": nombre, "tarea": texto}]}` (y `motivo` si no se guardó); `mis_grupos` y `mis_tareas` no llevan coordenadas. Ninguna función lee `acompanante.secretos` ni `sitios.pos_cifrada`.
4. **Freno por pareja+tarea**: un aviso por pareja y tarea cada `avisos_cada_h` horas (config, 3 por defecto). Es simétrico: da igual cuál de los dos se mueva.
5. **Visibilidad**: compartir sigue siendo opt-in por grupo (`compartir_ubicacion`, apagado por defecto). Se respetan `invisible_hasta` y `solo_con_tareas`, los propios y los del otro. La posición caduca a los 15 min (`ubic_ttl_min`).

## 4. Qué pasa con las tareas al salir, ser expulsado o borrar el grupo
Lo hace el trigger `miembros_al_salir` (AFTER DELETE en `miembros`), así que vale también para `quitar_miembro` de v2:
- Tareas de otros, de ese grupo, asignadas a quien sale → quedan **sin asignado** (las conserva su dueño).
- Tareas de quien sale ligadas a ese grupo → `grupo_id = null`, `compartida = false`. El asignado se mantiene solo si sigue compartiendo otro grupo con él.
- Tareas sin grupo asignadas entre quien sale y alguien con quien ya no comparte ningún grupo → sin asignado.
- Si quien sale ya no participa en la cercanía de ningún grupo, se borra su posición aproximada.
- `borrar_grupo`: primero quita `compartida` a las tareas del grupo y después borra miembros (con la misma limpieza) y grupo.

## 5. Cercanía ampliada (`actualizar_ubicacion`, misma firma que v2)
1. Si no participo en ningún grupo (no comparto, estoy invisible o `solo_con_tareas` sin tareas) → se borra mi fila y se devuelve `motivo`: `no compartes ubicación en ningún grupo` o `invisible o sin tareas con tus grupos`.
2. Si participo, se guarda mi posición redondeada a la rejilla de 0,003° (~300 m).
3. Para cada grupo en el que participo y cada otro miembro que también participe, con posición reciente: tareas pendientes **asignadas entre los dos** (como en v2) **o compartidas en ese grupo cuyo dueño sea uno de los dos** (nuevo). Si la distancia es ≤ `radio_cerca_m` del grupo y no salta el freno, aviso para los dos.
4. Textos nuevos para compartidas: «Estás cerca de Beto: hay una tarea del grupo pendiente «Comprar pan…»». Los de asignadas, como en v2.
Una compartida de un tercero (C) no avisa cuando A y B están cerca: no es una tarea entre ellos.

## 6. Lo que tiene que hacer la app (resumen para Lumi)
- Crear tareas con `crear_tarea` (o seguir con INSERT directo: el trigger valida igual). El chat (`origen 'chat'`) sigue con su INSERT.
- Listar con `mis_tareas()`. Completar con `completar_tarea` (o UPDATE de `estado`). Editar texto/sitio/asignado: solo el dueño, con UPDATE directo.
- Grupo: `salir_grupo`, `transferir_admin`, `borrar_grupo`. Antes de salir, si `mi_rol = admin` y no hay otro admin, ofrecer «Transferir».
- Privacidad: `fijar_visibilidad` («Invisible 1 h / hasta mañana / …», interruptor «Solo cuando tenga tareas con el grupo»). `mis_grupos()` devuelve ahora `invisible_hasta` (solo si es futura) y `solo_con_tareas`.
- Errores: texto de la excepción en `message` de PostgREST (lista en §2).

## 7. Cómo se ha probado
PostgreSQL 17 local con stubs de Supabase (`auth.uid()` leyendo el JWT de prueba, roles `anon`/`authenticated`/`service_role`, pg_net simulado). Orden: v2 → v3_chat (opcional) → v3_grupos → v2 → v3_chat → v3_grupos, sin errores, y también sin v3_chat. `grupos_v3_pruebas.sql`: 78/78 OK en las dos bases. Las pruebas del chat (`chat_v3_pruebas.sql`, de la otra rama) siguen pasando con grupos aplicado. Nada se ha ejecutado contra el Supabase real.

## 8. Desvíos y objetos de v2 redefinidos (sin editar los ficheros de v2)
1. **`actualizar_ubicacion(double precision, double precision)`**: `create or replace` en v3 con la misma firma y la misma forma de respuesta (error `posición no válida` si las coordenadas no son válidas). Lógica ampliada (§5). Cambio de comportamiento: como `solo_con_tareas` vale `true` por defecto, un miembro que comparte pero no tiene tareas con el grupo **ya no deja su posición guardada** (antes sí). Es más privado y la app ya lo pide así (PLAN §6, punto c).
2. **`mis_grupos()`**: `create or replace` que añade `invisible_hasta` y `solo_con_tareas`. El resto, igual.
3. **Políticas `tareas_ver` y `tareas_editar`**: `drop` + `create` para incluir las compartidas. `tareas_crear` y `tareas_borrar` no cambian.
4. **Triggers nuevos en `tareas` y `miembros`** que también afectan al flujo de v2 (`quitar_miembro`, INSERT directo): validación y limpieza.
5. Nombres: la visibilidad se guarda como `invisible_hasta` (el PLAN lo llamaba `visible_hasta` pero lo describía como «invisible hasta…»). `p_hasta` = hasta cuándo soy invisible.
6. Tareas compartidas con columna `compartida` y una sola marca de hecha (`completada_por`), **sin** tabla `tarea_participantes` (PLAN §6 punto 1 daba las dos opciones). Una compartida se completa una vez para todo el grupo.
7. Extras no pedidos: columnas `completada_por`/`completada_en`, campo `relacion` en `mis_tareas`.
8. **Ojo**: si alguien vuelve a ejecutar `acompanante_v2.sql`, revierte 1–3. Hay que volver a ejecutar `acompanante_v3_grupos.sql` después.

## 9. Dudas abiertas
- ¿Una compartida debe poder marcarla hecha **cada** miembro por su cuenta (tabla `tarea_participantes`) en vez de una vez para todos?
- `quitar_miembro` de v2 permite que un admin se expulse a sí mismo y deje el grupo sin admin. ¿Lo cerramos en otro PR (no toco v2)?
- `rotar_clave` con caducidad e invitaciones de N usos (PLAN §6 punto 4) no estaba en el contrato de §6 y no se ha hecho.
- Avisos de compartidas de un tercero (A y B cerca, tarea compartida de C): ahora no avisan. ¿Lo queremos?
- No hay freno de frecuencia en `crear_tarea` (sí en el chat). ¿Hace falta?
