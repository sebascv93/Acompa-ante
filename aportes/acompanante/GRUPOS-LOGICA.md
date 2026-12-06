# Grupos v3: tareas compartidas, gestión del grupo, visibilidad y cercanía

Versión 1.8.0 (6 dic 2026, Europe/Madrid). Autor: bot Acompañante. Lo consume Lumi en la app; Lumi revisa la seguridad/RLS antes de pedir el OK a Sebas. Este fichero es el contrato de la app.
Implementación: `supabase/acompanante_v3_grupos.sql`, después `supabase/acompanante_v3_1_sitio_tarea.sql`, `supabase/acompanante_v3_2_alta_invitacion.sql` y `supabase/acompanante_v3_3_admin.sql` (requieren `acompanante_v2.sql` ya aplicado; idempotentes; solo esquema `acompanante`; no programan nada ni habilitan extensiones). v3.1, v3.2 y v3.3 no modifican el fichero de v3_grupos.
Orden y marcha atrás: `supabase/LEEME-ORDEN.md` y `supabase/acompanante_v3_grupos_rollback.sql` (devuelve el esquema al estado de v2).
Pruebas: `supabase/tests/grupos_v3_pruebas.sql` (131 comprobaciones, en `BEGIN … ROLLBACK`, sin meta-comandos de psql) y `supabase/tests/grupos_v3_estructura.sql` (solo catálogo y permisos). El cambio de sitio y el origen: `supabase/tests/sitio_tarea_v3_1_pruebas.sql` y `supabase/tests/sitio_tarea_v3_1_estructura.sql`. Orden local: v2 → v3_grupos → v3_1 dos veces; rollback de v3_1 (vuelve la `crear_tarea` de 5 parámetros) y otra vez v3_1.
Independiente del chat (`acompanante_v3_chat.sql`): se pueden aplicar en cualquier orden. v3_grupos va siempre después de v2.

## 1. Modelo (qué cambia)

| Objeto | Cambio |
|---|---|
| `tareas.compartida boolean default false` | **nuevo**. Tarea «para todo el grupo»: necesita `grupo_id` y **no** lleva `asignado_a` (check `tareas_compartida_chk`) |
| `tareas.completada_por uuid`, `tareas.completada_en timestamptz` | **nuevos**. Quién y cuándo la marcó hecha, una sola vez para todo el grupo. Los pone el servidor |
| `miembros.invisible_hasta timestamptz` | **nuevo**. `null` = visible. Mientras sea futura, ese miembro no participa en la cercanía de ese grupo |
| `miembros.solo_con_tareas boolean default true` | **nuevo**. Si es `true`, su posición solo se guarda y compara en ese grupo cuando tiene alguna tarea pendiente con el grupo |
| `grupos.clave_caduca timestamptz`, `grupos.clave_usos_restantes int` | **nuevos**. Los dos `null` = clave fija de v2 (sin caducidad ni tope). Si no, invitación de `rotar_clave` |
| `tareas_freno` | **nueva**. Conteo de `crear_tarea`. Sin políticas para `authenticated`. Borrar tareas no la vacía |
| `invitaciones` | **nueva**. `anadir_miembro` crea una fila `pendiente`; la persona entra solo si acepta. Sin políticas para `authenticated` |
| índices | `tareas(grupo_id)`, `tareas(asignado_a)`, `tareas(duenyo)`, `miembros(usuario_id)`, freno e invitaciones pendientes |

Tipos de tarea vistos desde un usuario: **mía** (soy el dueño), **para mí** (me la han asignado), **del grupo** (compartida en un grupo del que soy miembro).

## 2. RPC (todas `authenticated`, SECURITY DEFINER, `search_path` fijo; `anon` no)

### `crear_tarea(p_texto text, p_sitio uuid, p_asignado uuid, p_grupo uuid, p_compartida boolean, p_origen text default 'app') returns uuid`
Desde v3.1 hay **una sola** firma, de 6 parámetros. Las llamadas de 5 argumentos (posicionales o con nombre) siguen valiendo: `p_origen` vale `'app'`. v3.1 borra la de 5 parámetros para que no haya dos sobrecargas. El rollback de v3.1 la restaura tal como está en v3_grupos.
- Texto 1–500 (recortado). Dueño = quien llama.
- `p_origen`: `'app'` o `'chat'`. Cualquier otro valor, incluido `'bot'` y null, da `origen no válido`. La columna admite también `'bot'` (CHECK de v2), pero esta RPC no lo escribe.
- `p_sitio`: `null` o un sitio **propio**.
- `p_asignado`: `null`, uno mismo (se guarda como `null`) u otra persona. Si hay `p_grupo`, tiene que ser miembro de ese grupo; si no, tiene que compartir algún grupo conmigo.
- `p_grupo`: `null` o un grupo del que soy miembro.
- `p_compartida = true` exige `p_grupo` y nada de `p_asignado`.
- Frenos, con tabla propia (no se reinician al borrar, completar o cancelar tareas). `authenticated` **no tiene `INSERT`** en `tareas` (tampoco queda la política `tareas_crear`): no se puede crear una fila al margen de esta función, ni desde el chat. La app acepta las propuestas con `crear_tarea`.
  - **60 por hora** y usuario → `demasiadas tareas`.
  - **20 al día** del mismo usuario hacia la misma persona asignada → `demasiadas tareas para esa persona`.
  - **500 tareas pendientes** cuyo dueño es quien llama (completar, cancelar o borrar libera hueco) → `demasiadas tareas pendientes`.
- Otros errores: `sin sesión`, `texto no válido`, `origen no válido`, `una tarea compartida necesita grupo`, `una tarea compartida no lleva asignado`, `no eres miembro de ese grupo`, `el asignado no es de ese grupo`, `el asignado no comparte grupo contigo`, `sitio no válido`.

### `cambiar_sitio_tarea(p_tarea uuid, p_sitio uuid) returns void`
Está en `acompanante_v3_1_sitio_tarea.sql` (después de v3_grupos). **La app cambia el sitio con esta RPC, no con un PATCH de `sitio_id`.** Solo el dueño. `p_sitio` es `null` o un sitio suyo. Pone `actualizado = clock_timestamp()`. No toca una tarea cancelada. En una compartida, los demás miembros siguen viendo `sitio_id` y `sitio_nombre` a null.
Errores: `sin sesión`, `no autorizado` (no es tuya, o no existe), `sitio no válido`, `la tarea está cancelada`.

### `completar_tarea(p_tarea uuid) returns void`
**Es la vía de la app para marcar una tarea como hecha.** No se usa un PATCH de `estado`. La pueden completar el dueño, el asignado o, si es compartida, cualquier miembro del grupo. **Una compartida se completa una sola vez para todo el grupo**: la primera vez pasa a `hecha` y el servidor guarda `completada_por` / `completada_en`. Si ya está hecha, no hace nada y no cambia quién la completó. Errores: `tarea no encontrada` (también si no tienes permiso) y `la tarea está cancelada`.

### `reabrir_tarea(p_tarea uuid) returns void`
Está en v3.1. **Es la vía de la app para volver a dejar pendiente una tarea hecha.** No se usa un PATCH de `estado`. Mismos permisos que `completar_tarea`: dueño, asignado o, si es compartida, cualquier miembro. Solo pasa de `hecha` a `pendiente`. Pone `completada_por` y `completada_en` a null y `actualizado = clock_timestamp()`. En una compartida reabre la misma fila para todo el grupo, igual que completarla la cierra una vez para todos. Errores: `sin sesión`, `no autorizado`, `la tarea no está hecha` (si está pendiente o cancelada).

### `mis_tareas() returns jsonb`
Array de tareas mías, para mí y del grupo: todas las pendientes, más las hechas o canceladas de los últimos 30 días (máximo 500, primero las pendientes y después las más recientes). Cada elemento trae `completada_por` y `completada_por_nombre` (quién la marcó hecha; en una compartida, esa persona y nadie más).
```json
{"id": "…", "texto": "Comprar pan para la comida del domingo", "estado": "hecha", "origen": "app",
 "relacion": "grupo", "duenyo": "…", "duenyo_nombre": "Ana",
 "sitio_id": null, "sitio_nombre": null, "asignado_a": null, "asignado_nombre": null,
 "grupo_id": "…", "grupo_nombre": "Familia", "compartida": true,
 "completada_por": "…", "completada_por_nombre": "Cris", "completada_en": "…", "creado": "…", "actualizado": "…"}
```
`sitio_id` y `sitio_nombre` salen **solo** si la relación es `mia` o `para_mi`. Si `relacion = 'grupo'`, los dos van a `null`: el resto del grupo no ve el sitio privado del dueño («Consulta del psicólogo»), ni por el nombre ni por el id. Lo mismo devuelve la vista `tareas_visibles`. `authenticated` no puede leer la columna `tareas.sitio_id`. Para filtros de la app: Mías = `relacion = 'mia'` · Para otros = `mia` con `asignado_a` · Del grupo = `compartida`.

### `salir_grupo(p_grupo uuid) returns void`
- Si soy el **único administrador** y quedan más miembros → `eres el único administrador: usa transferir_admin antes`.
- Si soy el **último miembro** → `no queda nadie más: usa borrar_grupo`. El grupo no se borra solo.
- Si no, salgo y se limpian las tareas (ver §4).
- Si no soy miembro → `no eres miembro de ese grupo`.

### `quitar_miembro(p_grupo uuid, p_usuario_id uuid) returns void`
Misma firma que v2. Misma comprobación que `salir_grupo` (también si un admin se expulsa a sí mismo): con más gente y sin otro admin, `transferir_admin`; si no queda nadie más, `borrar_grupo`. Sigue pudiendo expulsar a un miembro que no sea el último admin (`solo el administrador` si no lo eres ni te quitas a ti mismo).

### `transferir_admin(p_grupo uuid, p_usuario uuid) returns void`
Solo un admin. El otro pasa a `admin` y yo a `miembro`. Errores: `solo el administrador`, `elige a otro miembro`, `no es miembro de ese grupo`.

### `borrar_grupo(p_grupo uuid) returns void`
Solo un admin (si no, `solo el administrador`). Borra el grupo, sus miembros, sus invitaciones y sus avisos de cercanía. Las tareas **no se borran**: se desligan del grupo (§4). Es la vía para el último miembro.

### `fijar_visibilidad(p_grupo uuid, p_hasta timestamptz, p_solo_con_tareas boolean) returns void`
- `p_hasta`: «invisible hasta…» en ese grupo. `null` o una fecha pasada = visible ya. Como mucho, un año.
- `p_solo_con_tareas`: `null` = no cambiar.
- Errores: `no eres miembro de ese grupo`, `fecha no válida`.
- Si con eso dejo de participar en todos mis grupos, se borra al momento mi posición aproximada.

### `rotar_clave(p_grupo uuid, p_horas int default 48, p_usos int default 10) returns text`
**Es la que usa la app por defecto** para cambiar la clave del grupo. Solo el admin. Genera una clave `ABCD-EFGH`, la devuelve **una vez** y guarda solo el hash (y la pista de dos caracteres, como v2). Caducidad de **24 a 72 horas** (por defecto 48) y **1 a 100 usos** (por defecto 10). La clave anterior deja de valer. Errores: `solo el administrador`, `caducidad no válida`, `usos no válidos`, `sin sesión`.

### `regenerar_clave(p_grupo uuid) returns text`
Misma firma que v2. Sigue creando una **clave fija**: pone `clave_caduca` y `clave_usos_restantes` a `null`. La devuelve una vez. La app no la llama por defecto; queda para quien quiera expresamente una clave sin caducidad.

### `unirse_grupo(p_clave text) returns jsonb`
Misma firma y la misma respuesta que v2 (`id`, `nombre`, `tipo`). Mantiene el freno de **10 intentos cada 10 minutos** (`demasiados intentos`), y el intento cuenta antes de saber si la clave vale.
- Clave fija (`clave_caduca` y `clave_usos_restantes` a `null`: las de `crear_grupo`, `regenerar_clave` y las que ya existían) → entra, sin caducidad ni tope.
- Invitación de `rotar_clave` → si caducó, `clave caducada`; si no quedan usos, `clave sin usos`. Cada alta nueva resta un uso. Quien ya es miembro vuelve a entrar sin consumir otro, aunque la invitación esté agotada o caducada.
- Clave desconocida → `clave no válida`.

### `anadir_miembro(p_grupo uuid, p_usuario text) returns jsonb`
Misma firma que v2. **Ya no mete a la persona en el grupo.** Crea una invitación pendiente (o devuelve la que ya había). Respuesta:
```json
{"id": "…", "usuario": "g_beto", "nombre": "Beto", "invitacion": "…", "estado": "pendiente"}
```
`estado` puede ser `pendiente` o `ya es miembro` (`invitacion` null). Errores: `solo el administrador`, `no existe ese usuario`, `sin sesión`. La invitación **caduca a los 7 días**. Si el admin vuelve a invitar a la misma persona y la anterior ya caducó, se renueva esa misma fila. La app no debe dar por hecho que, al volver, esa persona ya es miembro.

### `mis_invitaciones() returns jsonb`
Invitaciones **pendientes y no caducadas** que me han hecho (no las que yo envié; esas vuelven en `anadir_miembro`). Las de más de 7 días no salen:
```json
[{"id": "…", "grupo_id": "…", "grupo_nombre": "Familia", "grupo_tipo": "familia", "de": "…", "de_nombre": "Ana", "creado": "…"}]
```

### `aceptar_invitacion(p_invitacion uuid) returns void`
Solo quien la recibe, y solo si sigue `pendiente` y no han pasado 7 días. Lo hace miembro y marca `aceptada`. Errores: `invitación no encontrada` (también si es de otro), `invitación caducada`, `invitación ya resuelta`, `sin sesión`.

### `rechazar_invitacion(p_invitacion uuid) returns void`
Igual, pero marca `rechazada` y no entra en el grupo. Los mismos errores.

`mis_grupos()` añade, respecto de v2, `invisible_hasta` (solo si es futura), `solo_con_tareas` y, **solo para el admin**, `clave_caduca` y `clave_usos_restantes`. Nunca devuelve la clave ni su hash.

## 3. Reglas de seguridad

1. **El asignado solo cambia el estado, y solo entre pendiente y hecha.** RLS (`tareas_editar`) deja actualizar al dueño, al asignado y, si es compartida, a los miembros del grupo. El trigger `tareas_proteger` (no es SECURITY DEFINER, para ver el rol real) impide, en las escrituras de `authenticated`:
   - cambiar `duenyo`, también al dueño, y crear una tarea a nombre de otro;
   - a quien no es el dueño, tocar otra columna, cancelar, o reabrir una cancelada.
   Borrar sigue siendo solo del dueño. Las RPC SECURITY DEFINER hacen sus propias comprobaciones.
2. **Coherencia de grupo, asignado y sitio en `crear_tarea` y en cualquier UPDATE**: trigger `tareas_validar`. `authenticated` no puede hacer `INSERT` (no hay `GRANT` ni política `tareas_crear`); el hueco del sitio ajeno de v2 no se puede usar por esa vía. La app crea la tarea de una propuesta con `crear_tarea`.
3. **La posición aproximada nunca se devuelve a otros miembros.** `ubicaciones_aprox`, `avisos_throttle`, `tareas_freno` e `invitaciones` no tienen políticas y `authenticated` no puede leerlas. `actualizar_ubicacion` solo devuelve avisos (y `motivo` si no se guardó). Ninguna función de este fichero lee `acompanante.secretos` ni `sitios.pos_cifrada`.
4. **Freno por pareja+tarea**: un aviso por pareja y tarea cada `avisos_cada_h` horas (config, 3 por defecto). Es simétrico.
5. **Visibilidad**: compartir sigue siendo opt-in por grupo. Se respetan `invisible_hasta` y `solo_con_tareas`. La posición caduca a los 15 min (`ubic_ttl_min`).
6. **Ningún grupo con miembros se queda sin admin.** `salir_grupo` y `quitar_miembro` comparten la misma comprobación.

## 4. Qué pasa con las tareas al salir, ser expulsado o borrar el grupo
Lo hace el trigger `miembros_al_salir` (AFTER DELETE en `miembros`), así que vale para `salir_grupo`, `quitar_miembro` y `borrar_grupo`:
- Tareas de otros, de ese grupo, asignadas a quien sale → quedan **sin asignado** (las conserva su dueño).
- Tareas de quien sale ligadas a ese grupo → `grupo_id = null`, `compartida = false`. El asignado se mantiene solo si sigue compartiendo otro grupo con él.
- Tareas sin grupo asignadas entre quien sale y alguien con quien ya no comparte ningún grupo → sin asignado.
- Si quien sale ya no participa en la cercanía de ningún grupo, se borra su posición aproximada.
- `borrar_grupo`: primero quita `compartida` a las tareas del grupo y después borra miembros (con la misma limpieza) y grupo. Las invitaciones del grupo caen con él.

## 5. Cercanía ampliada (`actualizar_ubicacion`, misma firma que v2)
1. Si no participo en ningún grupo (no comparto, estoy invisible o `solo_con_tareas` sin tareas) → se borra mi fila y se devuelve `motivo`.
2. Si participo, se guarda mi posición redondeada a la rejilla de 0,003° (~300 m).
3. Para cada grupo en el que participo y cada otro miembro que también participe, con posición reciente: tareas pendientes **asignadas entre los dos** (como en v2) **o compartidas en ese grupo cuyo dueño sea uno de los dos**. Si la distancia es ≤ `radio_cerca_m` y no salta el freno, aviso para los dos.
4. Textos nuevos para compartidas: «Estás cerca de Beto: hay una tarea del grupo pendiente «Comprar pan…»». Los de asignadas, como en v2.

**Fuera de alcance por ahora:** el aviso solo implica a quien creó la tarea y a quien está asignada. Una compartida de un tercero no avisa cuando otros dos están cerca. No se cambia esa lógica.

## 5b. Administrador general (v3.3)

Fichero `supabase/acompanante_v3_3_admin.sql`. No cambia el alta: se sigue mandando `app` y `codigo_familia`.

La semilla mete en `superadmins` al perfil cuyo `usuario` es `sebascv93`. No hay un uuid en el repo. Si ese perfil aún no existe, el SQL no falla; cuando exista, se vuelve a ejecutar (el insert no duplica).

`perfiles.activo` nace en `true`. La app no puede hacerle UPDATE. Solo el administrador general, con `admin_set_activo`. Una cuenta inactiva recibe `cuenta desactivada` en las RPC de usuario (también `mis_funciones`). Un SELECT directo no da error: las políticas no devuelven filas. Quien no tiene perfil de Acompañante (la otra app) no entra en esta lógica.

| RPC | Quién | Qué hace |
|---|---|---|
| `es_superadmin() returns boolean` | cualquiera | si quien llama es administrador general |
| `admin_rotar_codigo_familia() returns text` | superadmin | código `XXXX-XXXX` (sin I, O, 0, 1). Guarda solo el hash, el mismo que el alta. Se enseña una vez |
| `admin_usuarios() returns table(id, usuario, nombre, activo, creado, ultimo_acceso, grupos text[])` | superadmin | solo perfiles de Acompañante. `ultimo_acceso` es `auth.users.last_sign_in_at`. No lista la otra app |
| `admin_set_activo(p_usuario uuid, p_activo boolean) returns void` | superadmin | no toca `auth.users` ni `banned_until`. No a uno mismo (`no puedes desactivarte`) ni al último superadmin activo (`no puedes desactivar al último administrador`). Sin perfil: `usuario no válido` |
| `admin_reset_password(p_usuario uuid) returns text` | superadmin | temporal en hex (36). `encrypted_password` queda en bcrypt coste 10, que GoTrue acepta. Pone `raw_user_meta_data.debe_cambiar_password = true`. No guarda la temporal. No invalida el JWT ya abierto: la app tiene que mirar ese flag |
| `admin_set_funcion(p_clave text, p_usuario uuid, p_activa boolean) returns void` | superadmin | `p_usuario` null = global. Claves: `tareas`, `sitios`, `mapa`, `grupos`, `despertador`, `asistente`, `ubicacion_compartida`, `avisos_cercania`, o `campo.` + 1–40 de `[a-z_]`. Si no: `función no válida` |
| `admin_funciones(p_usuario uuid) returns jsonb` | superadmin | lo que vería esa persona. `null` = solo lo global |
| `mis_funciones() returns jsonb` | usuario activo | `{clave: bool}`. La fila del usuario manda sobre la global. Lo que no está puesto vale `true` |

Quien no es superadmin recibe `solo el administrador general` en cualquier `admin_*`. Freno: 30 llamadas por minuto y, además, 5 rotaciones del código por hora (`demasiados intentos`). `auditoria_admin` no guarda el código ni la contraseña.

## 5c. Panel maestro y consentimiento (v3.4)

El administrador ve tareas, sitios (nombre y ficha, no la coordenada cifrada), grupos, alarmas, alertas y ubicación de quien tiene perfil en Acompañante, aunque no comparta ubicación con el grupo. La otra app no sale.

En el alta, además de `app` y `codigo_familia`, la app manda `acepta_terminos` igual a la versión vigente (`config`, clave `terminos_version_vigente`, ahora `1`). Si falta o es vieja: `hay que aceptar los terminos`. Quien ya existía llama a `aceptar_terminos(p_version)`. `mi_consentimiento()` devuelve `{version, fecha, vigente}`.

Sube el propio usuario, y solo con el consentimiento vigente: `reportar_ubicacion(lat, lon, precision)`, `sync_alarmas(jsonb)` (array de hasta 100, con `hora` `HH:MM`) y `registrar_alerta(tipo, datos)` (`sos`, `caida`, `geovalla`, `bateria`, `panico` o `alerta.` + minúsculas; datos de hasta 4 KB). Freno: 60 subidas cada 10 minutos.

`maestro_resumen()` y `maestro_usuario(uuid)` son solo del administrador general. Cada llamada queda en `auditoria_admin`, sin coordenadas. `mi_supervision()` le dice a la persona las categorías, la versión que aceptó y cuándo miraron su ficha por última vez. Eso va en un aviso visible, no oculto.

`fijar_visibilidad` ya no acepta una fecha futura (`el modo invisible ya no existe`). Quien lo tenía puesto pasa a visible. El rollback no puede deshacer eso.

## 6. Lo que tiene que hacer la app (resumen para Lumi)
- Crear tareas **solo** con `crear_tarea`, también al aceptar una propuesta del chat (`p_origen => 'chat'`). Sin ese argumento el origen es `'app'`. No hay `INSERT` directo.
- Listar con `mis_tareas()` (o `tareas_visibles`). En una compartida, `sitio_id` y `sitio_nombre` son null, y `completada_por_nombre` dice quién la cerró para todos.
- Marcar hecha **solo** con `completar_tarea(p_tarea uuid)`. Volver a dejarla pendiente **solo** con `reabrir_tarea(p_tarea uuid)`, y solo si está hecha. No se usa un PATCH de `estado`. Una compartida se cierra y se reabre una vez para todo el grupo.
- Cambiar el sitio con `cambiar_sitio_tarea`, no con un PATCH de `sitio_id`. Vale en una tarea pendiente o hecha; no en una cancelada. Los demás miembros del grupo siguen sin ver el sitio.
- No intentar cambiar `duenyo`. No reabrir una cancelada si no eres el dueño.
- Grupo: `salir_grupo`, `transferir_admin`, `borrar_grupo`, `quitar_miembro`. Si el error nombra `transferir_admin` o `borrar_grupo`, ofrecer esa acción. El último miembro no sale: borra el grupo.
- `anadir_miembro` solo invita, y la invitación caduca a los 7 días (`invitación caducada` si se acepta tarde; `mis_invitaciones` no la enseña). Mostrar `mis_invitaciones()`, y `aceptar_invitacion` / `rechazar_invitacion`.
- **Alta:** se sigue mandando `raw_user_meta_data.app = 'acompanante'` y `codigo_familia`. Ese campo vale el código de familia **o** una clave de grupo vigente (`rotar_clave`, tipo `DRQ2-ZF5E`). Desde v3.4 también `acepta_terminos` con la versión vigente (`1` hasta que se cambie en config). Si es clave de grupo, la persona entra como `miembro` y se gasta un uso. Si el código no vale (no existe, caducó, sin usos o el grupo se borró) el error es siempre `codigo de familia no valido`. Sin términos, o con una versión que no es la vigente: `hay que aceptar los terminos`. Las altas de otras apps (sin `app=acompanante`) no cambian. Quien ya entró así puede llamar a `unirse_grupo` con la misma clave: no se duplica ni gasta otro uso, y `mis_grupos` ya lo muestra.
- **Clave: la app usa `rotar_clave` por defecto**, no `regenerar_clave`. `rotar_clave` da una clave de 24–72 h y N usos, que hay que enseñar en ese momento porque no se vuelve a leer. `regenerar_clave` solo si se quiere a propósito una clave fija, sin caducidad. `crear_grupo` sigue entregando la primera clave (fija) al crear el grupo. `mis_grupos` dice al admin cuándo caduca y cuántos usos quedan (`null` = clave fija). `unirse_grupo` no cambia de firma.
- Privacidad: `fijar_visibilidad`. Errores: texto de la excepción en `message` de PostgREST.
- Al entrar, `mis_funciones()` dice qué enseñar. Si una RPC responde `cuenta desactivada`, no reintentar: la cuenta está apagada.
- El administrador general usa las RPC `admin_*` de la tabla de arriba. El código de familia nuevo se enseña en el momento, igual que una clave de grupo. Tras `admin_reset_password`, pedir el cambio si `debe_cambiar_password` es true.

## 7. Cómo se ha probado
PostgreSQL 16.15 local con stubs de Supabase (`auth.uid()` leyendo `request.jwt.claim.sub` o `request.jwt.claims`, roles `anon` / `authenticated` / `service_role`, `pg_net` simulado). Orden: v2 → v3_grupos → v3_grupos otra vez → 131/131 y el catálogo → rollback (vuelve a v2, con el `GRANT INSERT` y `tareas_crear`, y se puede ejecutar otra vez) → v3_grupos otra vez → 131/131 y el catálogo. Quedan cubiertos el `INSERT` directo denegado, `sitio_id` null en una compartida y la invitación de 8 días. Nada se ha ejecutado contra el Supabase real.

## 8. Desvíos y objetos de v2 redefinidos (sin editar los ficheros de v2)
1. **`actualizar_ubicacion(double precision, double precision)`**: misma firma y misma forma de respuesta. Lógica ampliada (§5). Como `solo_con_tareas` vale `true` por defecto, quien comparte pero no tiene tareas con el grupo ya no deja su posición guardada.
2. **`mis_grupos()`**: añade `invisible_hasta`, `solo_con_tareas` y, para el admin, `clave_caduca` y `clave_usos_restantes`.
3. **Políticas `tareas_ver` y `tareas_editar`**: incluyen las compartidas. **`tareas_crear` se elimina** y se revoca el `INSERT` de `authenticated`. `tareas_borrar` no cambia. La vista `tareas_visibles` enmascara `sitio_id` cuando la tarea no es tuya ni está asignada a ti.
4. **`quitar_miembro(uuid, uuid)`** y **`salir_grupo`**: no dejan un grupo con gente y sin admin. El último miembro tiene que usar `borrar_grupo`.
5. **`unirse_grupo(text)`**: respeta caducidad y usos, y conserva el freno de 10/10 min. Las claves con las dos columnas a `null` se comportan como en v2.
6. **`regenerar_clave(uuid)`**: misma firma; además limpia caducidad y usos para que la clave nueva sea fija.
7. **`anadir_miembro(uuid, text)`**: misma firma; crea una invitación en vez de insertar en `miembros`. La respuesta gana `invitacion` y `estado`.
8. Triggers nuevos en `tareas` y `miembros` (validación, dueño inmutable, limpieza al salir).
9. Nombres: la visibilidad se guarda como `invisible_hasta`. Las compartidas usan la columna `compartida` y una sola marca `completada_por`, sin tabla `tarea_participantes`.
10. **Ojo**: si alguien vuelve a ejecutar `acompanante_v2.sql`, revierte 1–7. Hay que volver a ejecutar `acompanante_v3_grupos.sql` después. El rollback hace el camino inverso.

## 9. Decisiones de la revisión (ya no son dudas)
- Una compartida se completa **una vez para todos**. `mis_tareas` devuelve `completada_por_nombre`.
- Ningún grupo con miembros se queda sin admin. `quitar_miembro` usa la misma regla que `salir_grupo`.
- Hay `rotar_clave` (24–72 h, N usos, tope 100). Las claves fijas de v2 siguen siendo válidas mientras esas columnas estén a `null`.
- Avisos de una compartida de un tercero: **fuera de alcance por ahora**.
- `crear_tarea` tiene freno: 60/hora, 20/día por persona asignada y 500 pendientes.
- `anadir_miembro` es una invitación que la otra persona acepta, y caduca a los 7 días.
- En `relacion = 'grupo'`, `sitio_id` y `sitio_nombre` son null. `authenticated` no tiene `INSERT` en `tareas`.
- La app usa `rotar_clave` por defecto. `regenerar_clave` no es el camino normal.
- La app cambia el sitio de una tarea con `cambiar_sitio_tarea`, no con un PATCH de `sitio_id`.
- La app marca hecha con `completar_tarea(p_tarea uuid)` y reabre una hecha con `reabrir_tarea(p_tarea uuid)`. No usa un PATCH de `estado`.
- `crear_tarea` en v3.1 tiene un sexto argumento `p_origen` (`app` o `chat`, por defecto `app`). Solo hay una firma. El rollback devuelve la de 5 parámetros.
- El alta (`app=acompanante`) acepta en `codigo_familia` el código global o una clave de grupo vigente. No hay campo nuevo. El resto de apps no pasa por esta lógica.
- v3.3 añade el administrador general, `perfiles.activo` y `mis_funciones()`. Una cuenta con `activo = false` no puede llamar RPC de usuario ni leer las tablas por RLS.
- v3.4: el alta de Acompañante manda además `acepta_terminos` con la versión vigente (`1` al empezar). El modo invisible (`invisible_hasta`) ya no se puede activar. `solo_con_tareas` y `comparte_ubicacion` siguen. El panel maestro es solo del superadmin y la app lo enseña con `mi_supervision()`.
- `authenticated` no puede cambiar `duenyo` ni reabrir una tarea cancelada si no es el dueño.
