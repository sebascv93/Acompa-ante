# Contrato v3.10 — origen de las funciones remotas (admin)

SQL: `supabase/acompanante_v3_10_funciones_origen.sql` (va después de v3.9). Sin aplicar en producción.
No cambia nada para el cliente actual: `admin_funciones`, `admin_set_funcion` y `mis_funciones` quedan exactamente igual.
El cliente actual (`AdminLogica.funciones`) espera `{clave: bool}`; si `admin_funciones` devolviera objetos, descartaría
todas las claves y el panel pintaría todo como activo. Por eso la forma nueva va en una RPC aparte.

Todas las RPC van por `POST /rest/v1/rpc/<nombre>` con esquema `acompanante` y JWT de un administrador general **activo**.

## admin_funciones_detalle(p_usuario uuid) returns jsonb

`p_usuario` = `null` → valores globales. Si no, el usuario (de Acompañante; si no existe: `usuario no válido`).

Devuelve un objeto `{clave: {valor, origen, global}}`:

| Campo | Tipo | Significado |
| --- | --- | --- |
| `valor` | bool | el valor que ese usuario tiene en efecto (es el mismo que `admin_funciones`) |
| `origen` | `"usuario"` \| `"global"` | `"usuario"` solo si ese usuario tiene excepción propia; si no, `"global"` |
| `global` | bool | el valor global (activo si no hay valor global puesto) |

Las 8 funciones fijas (`tareas, sitios, mapa, grupos, despertador, asistente, ubicacion_compartida, avisos_cercania`) salen
siempre; además salen las `campo.*` que existan globalmente o para ese usuario. Con `p_usuario` nulo, todo sale con
`origen: "global"` y `valor == global`, sin excepciones de nadie.
`origen: "global"` con `global: true` puede ser un valor global puesto o el predeterminado (activo); la app no necesita distinguirlos.

Ejemplo `admin_funciones_detalle('<uuid de Ana>')`:

```json
{
  "asistente":   {"valor": true,  "origen": "global",  "global": true},
  "avisos_cercania": {"valor": true, "origen": "global", "global": true},
  "campo.nota":  {"valor": true,  "origen": "usuario", "global": true},
  "despertador": {"valor": true,  "origen": "global",  "global": true},
  "grupos":      {"valor": true,  "origen": "global",  "global": true},
  "mapa":        {"valor": false, "origen": "usuario", "global": true},
  "sitios":      {"valor": false, "origen": "global",  "global": false},
  "tareas":      {"valor": true,  "origen": "usuario", "global": false},
  "ubicacion_compartida": {"valor": true, "origen": "global", "global": true}
}
```

Lectura: `tareas` está apagada globalmente pero Ana tiene excepción encendida; `mapa` está encendida globalmente pero Ana
tiene excepción apagada; `sitios` está apagada para Ana solo porque lo hereda.

Con `p_usuario: null`: `{"tareas": {"valor": false, "origen": "global", "global": false}, ...}`.

Errores (texto en español en `message`): `solo el administrador general`, `cuenta desactivada`, `sesión cerrada`,
`demasiados intentos`, `usuario no válido`.

## admin_quitar_funcion(p_funcion text, p_usuario uuid) returns void

Borra la excepción de **ese usuario** para esa función; desde entonces hereda el valor global. No toca el valor global
ni las excepciones de otros usuarios ni otras claves. Devuelve `null` (HTTP 204). Es idempotente: si no había excepción,
no falla (la auditoría anota `"quitada": false`).

Cuidado con el nombre del parámetro: es `p_funcion` (no `p_clave` como en `admin_set_funcion`).

```json
POST /rest/v1/rpc/admin_quitar_funcion
{"p_funcion": "tareas", "p_usuario": "a1000000-0000-4000-8000-000000000012"}
```

Errores: `falta la función` (nula o en blanco), `función no válida`, `indica el usuario` (`p_usuario` nulo: lo global no
se quita con esta RPC; se cambia con `admin_set_funcion`), `usuario no válido` (no existe o es de la otra app), más los
comunes (`solo el administrador general`, `cuenta desactivada`, `sesión cerrada`, `demasiados intentos`).

## Protecciones (iguales a admin_set_funcion)

- `exigir_superadmin(...)`: cuenta activa (v3.8), sesión vigente (v3.6), administrador general, 30 por minuto (v3.3).
  Acciones de ritmo/auditoría: `ver_funciones` (detalle; la auditoría lleva `{"detalle": true}`) y `quitar_funcion`.
- Auditoría en `auditoria_admin`: `quitar_funcion`, objetivo = usuario, detalle `{"clave": "...", "quitada": true|false}`.
- SECURITY DEFINER, `search_path = acompanante, pg_temp`, EXECUTE solo para `authenticated`; `anon` y `public` sin acceso.
- La interna `resolver_funciones_detalle(uuid)` no es ejecutable por nadie desde la API.

## Sugerencia para el cliente (cuando quiera usarlo)

1. Llamar a `admin_funciones_detalle`; si responde PGRST202 (aún no aplicada), caer a `admin_funciones` y no enseñar el botón de quitar.
2. Pintar la etiqueta «Excepción» cuando `origen == "usuario"`; ofrecer «Quitar excepción» → `admin_quitar_funcion`; refrescar.
3. `mis_funciones()` sigue devolviendo `{clave: bool}`.

## Orden y vuelta atrás

Requiere v3.3, v3.8 y v3.9 (el propio fichero se niega con `aplica antes v3.8 y v3.9` si faltan; hoy producción está en v3.4).
Idempotente. Vuelta atrás: `acompanante_v3_10_funciones_origen_rollback.sql` (borra las 3 funciones nuevas; las filas de
auditoría ya escritas y las excepciones de usuario se conservan).
