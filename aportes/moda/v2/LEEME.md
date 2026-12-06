# Acompañante — entrega de Moda v2 (diseño)

Nueva identidad visual, a petición de Sebas: colores vivos, moderna, estructurada, minimalista y a la moda. Sustituye en aspecto a la v1 (terracota y crema), que se conserva intacta en `/workspace/acompanante/aportes/moda/`. No es una copia de Sebas IA (violeta-rosa-cian sobre negro): aquí el fondo es claro y fresco, el acento es azul eléctrico y el apoyo es lima.

Todo está en español, con los mismos datos de ejemplo ficticios y las mismas decisiones de producto que la v1. No se ha publicado nada y no se han gastado créditos: SVG, Chrome en headless y Pillow. Esta carpeta es la única que se ha escrito.

## Paleta

Modo claro por defecto (el de casi todos los mockups). Oscuro con `prefers-color-scheme`, `[data-tema=oscuro]` o `:root.oscuro`. El mockup de inicio oscuro y el de la notificación en bloqueo usan el tema oscuro.

| Token | Claro | Oscuro |
|---|---|---|
| `--color-fondo` | `#F4F6FB` | `#0A0E1A` |
| `--color-superficie` | `#FFFFFF` | `#141A2C` |
| `--color-superficie-2` | `#E8EDF7` | `#1C2438` |
| `--color-texto` | `#0C1220` | `#F4F6FB` |
| `--color-texto-suave` | `#3F4B63` | `#B4BDD0` |
| `--color-acento` | `#155EEF` | `#5B8CFF` |
| `--color-acento-texto` | `#FFFFFF` | `#07101F` |
| `--color-ok` | `#157A3A` | `#5EE08A` |
| `--color-aviso` | `#9A6700` | `#F5C84C` |
| `--color-error` | `#C01616` | `#FF7A72` |
| `--color-borde` | `#D5DCEC` | `#2A3348` |
| `--color-tema` | `#155EEF` | `#0A0E1A` |
| `--color-lima` | `#C6FF3D` | `#C8F542` |
| `--color-lima-texto` | `#07101F` | `#07101F` |

Degradados:

- `--degradado-acento` (botones, tramo corto que mantiene AA): claro `#155EEF → #1C66F3`; oscuro `#5B8CFF → #7AA5FF` con texto navy.
- `--degradado-fondo`: lavado suave azul en la cabecera, no un degradado de página entero.
- `--degradado-orbita`: radial para la escucha por voz.

Contraste WCAG 2.2 AA comprobado (texto normal ≥ 4,5:1), también blanco sobre el acento claro (5,41) y sobre todo el degradado de botón (≥ 4,95), y navy sobre el acento oscuro (6,02) y sobre la lima (16,11). No usar texto blanco sobre la lima ni sobre un degradado que se vaya a cian. Valores en los comentarios de `estilo.css`.

Tipografía: **Roboto** variable (`src/Roboto-Variable.ttf`, OFL). Títulos a 32 px, etiquetas de sección en versales con más tracking. Rejilla de 8 dp, radios 8 / 16 / 24, mucho aire, iconos de línea (trazo 1,5) y un FAB lima.

## Icono

Mismo concepto que la v1 (pin y compañía), redibujado: squircle azul eléctrico, pin blanco, disco lima y dos figuras en navy. Se lee a 48 px.

Icono adaptativo: lienzo 108 dp (432×432, ×4). El primer plano está escalado para el círculo seguro de 66 dp (márgenes ~33 px arriba y ~37 px abajo). Fondo sólido `#155EEF` en claro y oscuro. Monocromo: glifo negro sobre transparente.

## Pantallas

Las mismas ocho que en la v1, a **412×915** y `@2x`. Mismo contenido y mismas decisiones (Inicio de producto, listas de consulta, FAB «Hablar», «¿A cuál vas?» en una sola vista, no avisar al llegar sin tareas, una persona por sitio). Navegación: Inicio, Sitios, Tareas, Ajustes.

Datos de ejemplo (ficticios), sin cambios:

- Casa de papá — Papá · Calle del Olivo, 12 (ejemplo) · devolverle el taladro
- Estudio de Marta — Marta Ruiz · Avenida Ficticia, 8 · facturas de noviembre y presupuesto del toldo
- Taller de Luis — Luis Navarro · Polígono Ejemplo, nave 3 · sin tareas

`html.mockup` muestra `.barra-sistema` y `.gesto` solo para las capturas. En producción, ocúltalos (ya van en `display: none` si no hay `html.mockup`).

## Notas para Byte

- Mismos nombres de variable que la v1 y que Sebas IA. Paleta y radios distintos. Añadí `--color-lima`, `--color-lima-texto` y los degradados; no quité ninguno de los tokens base.
- Tokens Android: `android/values/colors.xml` y `android/values-night/colors.xml`. `ic_launcher_background` es `#155EEF`.
- Adaptive icon: `iconos/icon-adaptive-foreground-432.png` (RGBA) + `iconos/icon-adaptive-background-432.png`. Vista compuesta: `iconos/vista-adaptive.png`.
- El tono de los avisos está en `tono-avisos.md` (los 15 ejemplos de la v1, con una nota de que el color vivo no sube el tono de la voz).
- En `/workspace/acompanante/app/`, `Theme.kt` e `ic_launcher.xml` siguen siendo provisionales: si Sebas confirma esta v2, sustituye la paleta índigo de prototipo por estos tokens.
- Siguen valiendo las notas de encaje de la v1: el FAB de las maquetas es «Hablar»; la app ya tiene formularios +; Ajustes de la app incluye URL del canal, token y más permisos de Android de los tres que se maquetan aquí.
- No publiques el APK ni estas maquetas sin que lo diga Sebas.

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
