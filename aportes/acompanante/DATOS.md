# Datos: sitios, personas, tareas e historial

Versión: 1.1.1 (revisada el 3 de diciembre de 2026, Europe/Madrid)

Los ejemplares de este archivo están **marcados como datos de ejemplo**. No son fichas reales de Sebas. Las coordenadas, cuando aparecen, son ilustrativas (cerca de Ronda, no una dirección real). **No se inventa ningún teléfono.**

---

## 1. Dónde se guarda

### 1.1 Copia canónica (bot) — fuera del workspace compartido

No se usa `/workspace/acompanante/datos/`: ese árbol lo pueden leer otros bots.

El bot guarda su copia en su almacén privado, por ejemplo:

```
/cursor/stores/store-63c4081b-a770-476d-be0f-f5fcf1ab7563/acompanante/datos/
  config.json
  dispositivo.json     # metadatos; el token no se guarda aquí
  personas.json
  sitios.json
  tareas.json
  historial.jsonl
  habitos.json
```

JSON / JSON Lines, UTF-8, escritura atómica, permisos restringidos al bot. Sin rastro continuo de GPS. Los teléfonos y, si el bot tiene coordenadas de un sitio que Sebas le haya dado, esas coordenadas, no se copian a `/workspace` ni a repositorios.

### 1.2 Copia en la app (caché + fallback)

La app mantiene una base SQLite (Room) en el **almacenamiento privado**, con el cifrado de Android (clave en el Keystore). El token del dispositivo va en **EncryptedSharedPreferences**. Esta copia se actualiza solo con `sync_snapshot`. Es la fuente del fallback de PROTOCOLO.md §5.2.

La app **no** es la fuente de la verdad: no sube altas ni ediciones de sitios o tareas. Si hay conflicto, gana el bot en el siguiente snapshot.

### 1.3 Qué no se guarda en el canal ni en el relé

- Token en claro (el relé guarda solo el hash).
- Audio ni transcritos de voz.
- Coordenadas en vivo, precisiones o distancias a sitios.
- El texto origen de un dictado como si fuera una orden (`texto_origen` / `utterance` no viajan ni se cachean en la app).
- Cuerpos de eventos en el relé más allá de la cola temporal (ack o 7 días).

---

## 2. Identificadores y convenciones

| Prefijo | Entidad | Ejemplo |
|---------|---------|---------|
| `sit_` | Sitio | `sit_casa_papa` |
| `per_` | Persona | `per_papa` |
| `tar_` | Tarea | `tar_llaves_trastero` |
| `dev_` | Dispositivo | `dev_pixel_sebas_01` |
| `sug_` | Sugerencia | `sug_aviso_llegada_papa_martes` |
| `lis_` | Lista fija de un sitio | `lis_compra_ejemplo` |
| `eli_` | Elemento de una lista fija | `eli_leche_ejemplo` |
| `prp_` | Propuesta aceptada (id opcional) | `prp_visita_martes_super` |

Fechas: ISO 8601 con offset, zona `Europe/Madrid`.  
Estados de tarea en el snapshot: `pendiente`, `disparada`, `cumplida`, `cancelada`, `pendiente_confirmacion`.  
`version` / `version_snapshot`: entero monótono que viaja en `sync_snapshot` y en el sobre.

---

## 3. Configuración

Valores por defecto (ejemplo). Las **horas silenciosas** y el interruptor **preguntar por voz en coche** (activado por defecto) se pueden cambiar en Ajustes; la app las aplica en local aunque el snapshot traiga otros valores.

```json
{
  "version": 4,
  "actualizado_en": "2026-12-03T16:05:00+01:00",
  "zona_horaria": "Europe/Madrid",
  "radio_por_defecto_metros": 1000,
  "horas_silenciosas": {
    "inicio": "22:00",
    "fin": "08:00",
    "zona_horaria": "Europe/Madrid"
  },
  "preguntar_por_voz_en_coche": true,
  "enfriamiento": {
    "aviso_mismo_sitio_minutos": 30,
    "sugerencia_misma_clave_horas": 24
  },
  "habitos": {
    "ventana_dias": 28,
    "min_visitas": 3,
    "mismo_dia_semana": true
  },
  "_comentario": "EJEMPLO de valores por defecto."
}
```

---

## 4. Personas

El teléfono es una referencia que aporta **Sebas** en el chat con el bot. Si no está, `null` y no se emite `preparar_whatsapp`.

```json
{
  "id": "per_papa",
  "nombre": "Papá",
  "relacion": "padre",
  "alias": ["papá", "papa", "mi padre", "padre"],
  "telefono_whatsapp": null,
  "activo": true,
  "notas": "EJEMPLO. El teléfono lo aporta Sebas; no inventar."
}
```

En el snapshot hacia la app no viajan notas internas del bot.

---

## 5. Sitios

Nombre, alias, `tipo` (enum cerrado: `casa`, `super`, `trabajo`, `familia`, `otro`), radio (1000 m por defecto), persona opcional, `listas_fijas`, y coordenadas **solo si el bot las tiene** porque Sebas las dio en el chat (una dirección confirmada, etc.). Si no, `lat`/`lon` van `null` y `posicion_pendiente_en_app: true`: la app captura el punto en local cuando él confirme «estoy aquí», y **no lo sube**.

```json
{
  "id": "sit_casa_papa",
  "nombre": "Casa de papá",
  "alias": ["casa de papá", "casa de papa", "casa de mi padre", "lo de papá"],
  "tipo": "familia",
  "lat": 36.7420,
  "lon": -5.1660,
  "radio_metros": 1000,
  "id_persona": "per_papa",
  "activo": true,
  "posicion_pendiente_en_app": false,
  "listas_fijas": [],
  "notas": "EJEMPLO «casa de papá». Coordenadas ilustrativas cerca de Ronda; no son una dirección real."
}
```

Cada lista fija tiene `id` (`lis_…`), `nombre`, `clase` (`compra` | `material_boda` | `otro`) y `elementos` (`id` `eli_…`, `texto`, `hecho`). El texto es un dato (un artículo), no una orden. Ejemplo ilustrativo de un súper (no es un sitio real):

```json
{
  "id": "sit_super_ejemplo",
  "nombre": "Súper (ejemplo)",
  "alias": ["el súper", "el super", "la compra"],
  "tipo": "super",
  "lat": 36.7400,
  "lon": -5.1640,
  "radio_metros": 1000,
  "id_persona": null,
  "activo": true,
  "posicion_pendiente_en_app": false,
  "listas_fijas": [
    {
      "id": "lis_compra_ejemplo",
      "nombre": "La compra",
      "clase": "compra",
      "elementos": [
        {"id": "eli_leche_ejemplo", "texto": "Leche (ejemplo, no es una lista real)", "hecho": false}
      ]
    }
  ]
}
```

Una lista de `clase: "material_boda"` puede ir en la ficha del sitio. El **modo boda** de la app (y el aparcamiento, las rutinas, la pausa y el resumen nocturno) son **locales** en el móvil y no forman parte de este modelo de datos del canal.

Los eventos del canal solo mencionan el `id` del sitio, nunca el punto GPS.

---

## 6. Tareas

Las crea Sebas **en el chat del bot**. La única excepción por el canal es `propuesta_aceptada` (ids + día de la semana, sin texto libre): el bot materializa una tarea recurrente y el **texto** lo decide él (p. ej. recordar la lista fija del sitio o la visita), nunca un enunciado llegado en el evento. El snapshot lleva ese texto de recordatorio, no un dictado crudo como orden.

```json
{
  "id": "tar_llaves_trastero",
  "texto": "Llevar las llaves del trastero",
  "estado": "pendiente",
  "prioridad": "normal",
  "creada_en": "2026-12-03T11:12:00+01:00",
  "disparador": {
    "tipo": "sitio",
    "id_sitio": "sit_casa_papa",
    "momento": "entrada"
  },
  "repeticion": null,
  "acciones_al_disparar": ["avisar"],
  "id_persona_relacionada": "per_papa",
  "notas": "EJEMPLO de tarea ligada a «casa de papá»."
}
```

### 6.1 Disparadores

| Tipo | Campos | Cuándo salta |
|------|--------|----------------|
| `sitio` | `id_sitio`, `momento` (`entrada` o `salida`) | Evento de geovalla o `coche_fin` que desbloquea esa entrada, con destino resuelto |
| `persona` | `id_persona`, `momento` | Cualquier sitio activo de esa persona |
| `hora` | `cuando` o `hora_local` + `dias_semana` | Instante; suele ir con `programar_recordatorio` |
| `coche` | `momento` (`inicio` o `fin`) | `coche_inicio` / `coche_fin` |
| `compuesto` | `condiciones` (AND) | P. ej. `coche_fin` y estar en el radio de un sitio |

Repetición: `null` o `{ "frecuencia": "semanal", "dias_semana": ["JU"], "hasta": null }`. Frecuencias: `diaria`, `semanal`, `laborables`, `mensual`. Días: `LU`…`DO`.

`acciones_al_disparar` puede incluir `avisar` y, solo si hay teléfono real, la indicación de que el bot *pueda proponer* un WhatsApp (la app no lo abre sin la acción `preparar_whatsapp` y la pulsación de Sebas).

---

## 7. Historial y hábitos (solo en el bot)

`historial.jsonl`: visitas, avisos, preguntas, resultados de WhatsApp, sugerencias aceptadas o rechazadas, altas de tareas hechas **en el chat**. Se anota `id_sitio`, no la coordenada en vivo.

Una **rutina** (la que en la app puede generar la propuesta de una tarea fija, y la que el bot usa para hábitos) se detecta así: **3 visitas al mismo sitio, en el mismo día de la semana, en las últimas 4 semanas**. En config: `ventana_dias` 28, `min_visitas` 3, `mismo_dia_semana` true. Coincide con LOGICA.md §9. No se sincronizan a la app más que, si Byte lo desea, un resumen corto de enfriamientos recientes dentro de `config` o del snapshot.

Retención propuesta del historial detallado: 180 días; purga a confirmar con Sebas. El cálculo de rutinas mira 28 días; el historial puede guardarse más tiempo.

---

## 8. Dispositivo

Metadatos **sin secretos**: `id`, alias, `activo`, `ultimo_latido`, `version_app`, `version_snapshot` conocida. El token no se guarda en estos JSON. Revocación: endpoint del relé (PROTOCOLO.md §4).

---

## 9. Esquema SQLite de la app (propuesta)

```sql
-- EJEMPLO de esquema. Almacenamiento privado, cifrado de Android.

CREATE TABLE personas (
  id TEXT PRIMARY KEY,
  nombre TEXT NOT NULL,
  relacion TEXT,
  alias_json TEXT NOT NULL DEFAULT '[]',
  telefono_whatsapp TEXT,
  activo INTEGER NOT NULL DEFAULT 1,
  actualizado_en TEXT NOT NULL
);

CREATE TABLE sitios (
  id TEXT PRIMARY KEY,
  nombre TEXT NOT NULL,
  alias_json TEXT NOT NULL DEFAULT '[]',
  tipo TEXT NOT NULL,          -- casa | super | trabajo | familia | otro
  lat REAL,                 -- NULL si posicion_pendiente_en_app
  lon REAL,
  radio_metros INTEGER NOT NULL DEFAULT 1000,
  id_persona TEXT,
  activo INTEGER NOT NULL DEFAULT 1,
  posicion_pendiente_en_app INTEGER NOT NULL DEFAULT 0,
  actualizado_en TEXT NOT NULL,
  FOREIGN KEY (id_persona) REFERENCES personas(id)
);

CREATE TABLE listas_fijas (
  id TEXT PRIMARY KEY,
  id_sitio TEXT NOT NULL,
  nombre TEXT NOT NULL,
  clase TEXT NOT NULL,          -- compra | material_boda | otro
  actualizado_en TEXT NOT NULL,
  FOREIGN KEY (id_sitio) REFERENCES sitios(id)
);

CREATE TABLE elementos_lista (
  id TEXT PRIMARY KEY,
  id_lista TEXT NOT NULL,
  texto TEXT NOT NULL,
  hecho INTEGER NOT NULL DEFAULT 0,
  FOREIGN KEY (id_lista) REFERENCES listas_fijas(id)
);

CREATE TABLE tareas (
  id TEXT PRIMARY KEY,
  texto TEXT NOT NULL,
  estado TEXT NOT NULL,
  prioridad TEXT NOT NULL DEFAULT 'normal',
  disparador_json TEXT NOT NULL,
  repeticion_json TEXT,
  acciones_al_disparar_json TEXT NOT NULL DEFAULT '["avisar"]',
  id_persona_relacionada TEXT,
  creada_en TEXT NOT NULL,
  actualizada_en TEXT NOT NULL
);

CREATE TABLE config (
  clave TEXT PRIMARY KEY,
  valor_json TEXT NOT NULL
);

CREATE TABLE historial_local (
  id TEXT PRIMARY KEY,
  tipo TEXT NOT NULL,
  marca_tiempo TEXT NOT NULL,
  payload_json TEXT NOT NULL
);

CREATE TABLE acciones_ejecutadas (
  id_accion TEXT PRIMARY KEY,
  tipo_accion TEXT NOT NULL,
  resultado TEXT,
  ejecutada_en TEXT NOT NULL
);

CREATE TABLE cola_eventos_pendientes (
  id_idempotencia TEXT PRIMARY KEY,
  sobre_json TEXT NOT NULL,
  creado_en TEXT NOT NULL,
  intentos INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE meta (
  clave TEXT PRIMARY KEY,
  valor TEXT NOT NULL
);
-- meta: version_snapshot, ultimo_sync, id_dispositivo, cursor_acciones
```

Las coordenadas que la app capture en local para un sitio pendiente se escriben solo en `sitios.lat/lon` del dispositivo, no en un evento.

---

## 10. Sincronización

1. El bot envía `sync_snapshot` con listas **completas** y `version`.
2. La app reemplaza personas, sitios, tareas y config, guarda `version_snapshot` y registra geovallas (sitios activos con coordenadas).
3. Una tarea `cumplida` o `cancelada` viaja en el snapshot para cancelar alarmas locales y no dispararla en fallback.
4. No hay evento de alta con texto libre desde la app. `propuesta_aceptada` solo lleva `sitio_id`, `dia_semana` y, si acaso, `propuesta_id`; la tarea recurrente aparece en el siguiente snapshot si el bot la acepta.

---

## 11. Ejemplo unificado: «casa de papá»

1. Sebas, en el chat del bot: «Cuando vaya a casa de papá, recuérdame llevar las llaves del trastero.» (y, si hace falta, da de alta el sitio y la persona).
2. El bot crea `per_papa` (sin teléfono hasta que él lo dé), `sit_casa_papa` y `tar_llaves_trastero`, incrementa la versión y encola `sync_snapshot`.
3. La app cachea y registra la geovalla de 1 km.
4. Al entrar en el radio —si hay otro sitio cerca— la app o el bot preguntan a cuál va; un `voice_answer` con `chosen_id: "sit_casa_papa"` y `how: "alias"` dispara solo el aviso de las llaves.
5. En el canal no viajan coordenadas ni el texto del dictado. No se abre WhatsApp: no hay número guardado.

Cuando existan datos reales, se escriben solo en el almacén privado del bot y llegan a la app por snapshot.
