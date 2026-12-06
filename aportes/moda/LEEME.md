# Acompañante — entrega de Moda (diseño)

Identidad visual y maquetas de la app Android **Acompañante**. Estilo propio, distinto de Sebas IA: cálido, cercano, Material 3 (crema, terracota y oliva; sin degradados neón). Todo está en español, con datos de ejemplo claramente ficticios. No se ha publicado nada y no se han gastado créditos: SVG, Chrome en headless y Pillow.

La entrega vive solo en esta carpeta. No se ha tocado el resto de `/workspace/acompanante/`.

## Paleta

Modo claro por defecto (el de los mockups, salvo el de inicio oscuro y la notificación en pantalla de bloqueo). Oscuro con `prefers-color-scheme`, `[data-tema=oscuro]` o `:root.oscuro`.

| Token | Claro | Oscuro |
|---|---|---|
| `--color-fondo` | `#F6F0E8` | `#1A1511` |
| `--color-superficie` | `#FFF9F2` | `#2B231C` |
| `--color-superficie-2` | `#EFE4D6` | `#3A3028` |
| `--color-texto` | `#2A221B` | `#F3EBE2` |
| `--color-texto-suave` | `#61564C` | `#C4B6A8` |
| `--color-acento` | `#B54A2A` | `#E39A72` |
| `--color-acento-texto` | `#FFF8F3` | `#1A1511` |
| `--color-ok` | `#3C6B45` | `#8FCB9A` |
| `--color-aviso` | `#8A5E0C` | `#E8B84A` |
| `--color-error` | `#B42318` | `#E87A72` |
| `--color-borde` | `#D9CBBA` | `#4A3F36` |
| `--color-tema` | `#B54A2A` | `#1A1511` |

Contraste WCAG 2.2 AA comprobado (texto normal ≥ 4,5:1). En botones y pastillas, usar siempre `--color-acento-texto` sobre `--color-acento`. Los valores están comentados en `estilo.css`.

Tipografía del sistema: **Roboto** (variable, en `src/Roboto-Variable.ttf`, OFL). En la app, `sans-serif-medium` / Roboto de Android.

Radios Material: 8 / 16 / 28 px y pastilla.

## Icono

Marca: un pin crema con dos figuras en el hueco, sobre terracota `#B54A2A`. Se lee a 48 px.

Icono adaptativo de Android: lienzo de 108 dp (aquí 432×432, ×4). El primer plano está escalado para caber en el círculo seguro de 66 dp (margen real ~32 px abajo y ~38 px arriba en 432). Fondo sólido terracota, igual en claro y oscuro. Monocromo: glifo negro sobre transparente, para que Android 13 lo tiña.

## Pantallas

Maquetas a **412×915** y `@2x` (824×1830). HTML/CSS de referencia, no código de producción. Navegación inferior: Inicio, Sitios, Tareas, Ajustes (esta última abre los permisos). El botón flotante «Hablar» es la puerta al bot: las tareas y los sitios se apuntan hablando, no con un formulario en la app (la especificación no describe edición en la propia pantalla).

Datos de ejemplo (ficticios):

- Casa de papá — Papá · Calle del Olivo, 12 (ejemplo) · devolverle el taladro
- Estudio de Marta — Marta Ruiz · Avenida Ficticia, 8 · facturas de noviembre y presupuesto del toldo
- Taller de Luis — Luis Navarro · Polígono Ejemplo, nave 3 · sin tareas

La pantalla de inicio (contenido no detallado en la especificación) muestra saludo, estado de movimiento, el sitio más cercano y las tareas del día. «¿A cuál vas?» junta en una sola vista el estado de escucha y las opciones pulsables. El aviso al llegar tiene la notificación (bloqueo) y la pantalla que abre, con el WhatsApp propuesto y el recordatorio de que Sebas pulsa Enviar.

Para capturar los PNG se usa `html.mockup` y se muestran `.barra-sistema` y `.gesto`. En una integración real, ocúltalos: en `pantallas.css` ya van en `display: none` si no hay `html.mockup`.

## Notas para Byte

- Reutiliza los mismos nombres de variable que en Sebas IA (`--color-fondo`, `--color-acento`, ok / aviso / error, etc.). Paleta distinta a propósito.
- Tokens listos para Android: `android/values/colors.xml` y `android/values-night/colors.xml`. `ic_launcher_background` es `#B54A2A`. El mapa JSON está en `tokens.json`.
- Adaptive icon: `iconos/icon-adaptive-foreground-432.png` (RGBA) + `iconos/icon-adaptive-background-432.png`. Hay SVG de origen al lado. Vista compuesta sin guías: `iconos/vista-adaptive.png`.
- Monocromo: `iconos/icon-monochrome-432.png` y `iconos/icon-monochrome.svg`.
- El tono de los avisos (qué sí, qué no, longitud, voz y 15 ejemplos) está en `tono-avisos.md`.
- No hay IA en el dispositivo: la app ejecuta lo que decida el bot. Esta entrega no define el protocolo JSON.
- Seguridad según la especificación: token por dispositivo, HTTPS, la ubicación solo la ve Sebas. Los textos de permisos lo recuerdan en lenguaje claro.
- Huecos de la especificación que he resuelto solo a nivel visual (se pueden cambiar): contenido de Inicio; sitios y tareas como consulta, no como editor; no avisar al llegar a un sitio sin tareas (lo dejo escrito en la guía de tono); una persona por sitio; la sugerencia de hábitos aún no tiene pantalla propia (sí un ejemplo de aviso).
- No publiques el APK ni estas maquetas sin que lo diga Sebas.


## Encaje con la app que ya está en `/workspace/acompanante/app/`

He leído esa carpeta (solo lectura) para no pisar el trabajo de Byte. Coincidimos en las cuatro pestañas (Inicio, Sitios, Tareas, Ajustes) y en el nombre visual. `Theme.kt` e `ic_launcher.xml` están marcados como provisionales, para sustituirlos por esta paleta e icono.

Diferencias a resolver, no las he cambiado yo:

- En mis maquetas el botón flotante es **Hablar** (puerta al bot) y las listas se presentan como consulta, porque la especificación dice que las tareas se apuntan hablando. La app ya tiene formularios para crear y editar sitios y tareas (botón +). Pueden convivir: el bot como camino principal y el formulario como respaldo.
- Mi Inicio es de producto (saludo, cerca de ti, tareas del día). El Inicio actual es más de prototipo (estado del canal, comprobar ubicación, pedir acciones).
- En Ajustes he detallado los tres permisos que pedía el encargo (ubicación en segundo plano, micrófono, notificaciones). La app también necesita ubicación precisa (antes de la de segundo plano), reconocimiento de actividad y, en Android 11+, «Permitir siempre». No he maquetado la URL del canal ni el token: son de configuración técnica, no de la identidad visual.
- En Sitios, la app muestra el radio en metros; la especificación habla de 1 km fijo.

## Lista de archivos

```
estilo.css
tokens.json
tono-avisos.md
LEEME.md
icon.svg
icon-48.png
icon-192.png
icon-512.png
android/values/colors.xml
android/values-night/colors.xml
iconos/icon-adaptive-foreground.svg
iconos/icon-adaptive-background.svg
iconos/icon-adaptive-foreground-432.png
iconos/icon-adaptive-background-432.png
iconos/icon-monochrome.svg
iconos/icon-monochrome-432.png
iconos/icon-monochrome-512.svg
iconos/vista-adaptive.png
src/Roboto-Variable.ttf
pantallas/pantallas.css
pantallas/inicio.html
pantallas/inicio-oscuro.html
pantallas/sitios.html
pantallas/tareas.html
pantallas/permisos.html
pantallas/aviso-notificacion.html
pantallas/aviso-llegar.html
pantallas/voz.html
mockups/mockup-inicio.png
mockups/mockup-inicio@2x.png
mockups/mockup-inicio-oscuro.png
mockups/mockup-inicio-oscuro@2x.png
mockups/mockup-sitios.png
mockups/mockup-sitios@2x.png
mockups/mockup-tareas.png
mockups/mockup-tareas@2x.png
mockups/mockup-permisos.png
mockups/mockup-permisos@2x.png
mockups/mockup-aviso-notificacion.png
mockups/mockup-aviso-notificacion@2x.png
mockups/mockup-aviso-llegar.png
mockups/mockup-aviso-llegar@2x.png
mockups/mockup-voz.png
mockups/mockup-voz@2x.png
```
