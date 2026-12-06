# Guía de diseño — Acompañante v2

Guía de implementación para la app Android Acompañante. Parte del sistema visual ya definido en `aportes/moda/v2/` (estilo.css, tokens.json, colors.xml, mockups) y lo completa: roles Material 3, selector de acentos, tipografía Nunito, medidas, iconos de las cinco pestañas y mockups claro/oscuro.

Esta carpeta es solo diseño. No modifica el código de la app ni `aportes/moda/v2/`.

Datos de las pantallas de ejemplo: ficticios (Casa de papá, Estudio de Marta, Taller de Luis).

---

## 1. Temas claro y oscuro (Material 3)

Tema por defecto: **claro**. El acento maestro es el azul eléctrico (`#155EEF` en claro, `#5B8CFF` en oscuro). El lima (`#C6FF3D` / `#C8F542`) es terciario y se usa en chips de estado, el FAB «Hablar» y acentos puntuales. El degradado de botones es corto y solo azul (`#155EEF → #1C66F3` en claro; `#5B8CFF → #7AA5FF` en oscuro), para que el texto «on» siga cumpliendo AA en todo el degradado (blanco sobre el tope más claro: 4,95:1).

No uses el degradado como relleno de títulos sobre fondo claro: el cian no llega a 4,5:1. Los títulos van en `onBackground` sólido.

### 1.1 Roles en hex

Contraste comprobado con script sRGB (WCAG 2.2). Texto normal: ≥ 4,5:1. Contornos con significado: ≥ 3:1.

| Rol | Claro | Oscuro |
|---|---|---|
| primary | `#155EEF` | `#5B8CFF` |
| onPrimary | `#FFFFFF` (5,41:1) | `#07101F` (6,02:1) |
| primaryContainer | `#DCE6FF` | `#1A326F` |
| onPrimaryContainer | `#0A2A8A` (9,82:1) | `#DCE6FF` (9,72:1) |
| secondary | `#3E4A63` | `#B4BDD0` |
| onSecondary | `#FFFFFF` (8,88:1) | `#0A0E1A` (10,21:1) |
| secondaryContainer | `#D9E0F0` | `#2A3348` |
| onSecondaryContainer | `#0C1220` | `#D9E0F0` |
| tertiary | `#C6FF3D` | `#C8F542` |
| onTertiary | `#07101F` (16,11:1) | `#07101F` (15,05:1) |
| tertiaryContainer | `#E8FFB0` | `#3A4A12` |
| onTertiaryContainer | `#07101F` (17,56:1) | `#C8F542` (7,65:1) |
| error | `#C01616` | `#FF7A72` |
| onError | `#FFFFFF` (6,24:1) | `#07101F` (7,51:1) |
| errorContainer | `#FADCD8` | `#5C0A0A` |
| onErrorContainer | `#6B1010` (9,55:1) | `#FFDAD6` (10,81:1) |
| background | `#F4F6FB` | `#0A0E1A` |
| onBackground | `#0C1220` (17,29:1) | `#F4F6FB` (17,81:1) |
| surface | `#F4F6FB` | `#0A0E1A` |
| onSurface | `#0C1220` | `#F4F6FB` |
| surfaceVariant | `#E8EDF7` | `#1C2438` |
| onSurfaceVariant | `#3F4B63` (7,46:1 sobre variant) | `#B4BDD0` |
| surfaceDim | `#DDE3F0` | `#080B14` |
| surfaceBright | `#FFFFFF` | `#1C2438` |
| surfaceContainerLowest | `#FFFFFF` | `#05070E` |
| surfaceContainerLow | `#F4F6FB` | `#101624` |
| surfaceContainer | `#EEF1F8` | `#141A2C` |
| surfaceContainerHigh | `#E8EDF7` | `#1C2438` |
| surfaceContainerHighest | `#E0E6F2` | `#242C42` |
| outline | `#667085` (4,60:1 sobre fondo) | `#8B95A8` (6,38:1 / 5,74:1 sobre superficie) |
| outlineVariant | `#D5DCEC` | `#2A3348` |
| inverseSurface | `#141A2C` | `#E8EDF7` |
| inverseOnSurface | `#F4F6FB` | `#0C1220` |
| inversePrimary | `#5B8CFF` | `#155EEF` |
| scrim | `#000000` | `#000000` |
| shadow | `#000000` | `#000000` |
| surfaceTint | `#155EEF` | `#5B8CFF` |

**Punto débil:** `outlineVariant` claro (`#D5DCEC` sobre `#F4F6FB`) queda en **1,27:1**. Es solo decorativo (divisores y borde de tarjeta). Cualquier contorno con significado (campo, interruptor apagado, icono de sistema, foco) usa `outline` `#667085`.

En oscuro, `onPrimary` / `onError` / `onTertiary` son **oscuros** (`#07101F`), nunca blanco: el primary y el error claros no sostienen blanco a 4,5:1.

Recursos listos para copiar:

- `guia-v2/values/colors.xml` — tema claro
- `guia-v2/values-night/colors.xml` — tema oscuro (incluye también los 8 acentos del selector)
- `guia-v2/ColorSchemes.kt` — `LightColorScheme` / `DarkColorScheme` para Compose

Snippet (el archivo completo está en `ColorSchemes.kt`):

```kotlin
val LightColorScheme = lightColorScheme(
    primary = Color(0xFF155EEF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF0A2A8A),
    secondary = Color(0xFF3E4A63),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD9E0F0),
    onSecondaryContainer = Color(0xFF0C1220),
    tertiary = Color(0xFFC6FF3D),
    onTertiary = Color(0xFF07101F),
    tertiaryContainer = Color(0xFFE8FFB0),
    onTertiaryContainer = Color(0xFF07101F),
    error = Color(0xFFC01616),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFADCD8),
    onErrorContainer = Color(0xFF6B1010),
    background = Color(0xFFF4F6FB),
    onBackground = Color(0xFF0C1220),
    surface = Color(0xFFF4F6FB),
    onSurface = Color(0xFF0C1220),
    surfaceVariant = Color(0xFFE8EDF7),
    onSurfaceVariant = Color(0xFF3F4B63),
    surfaceDim = Color(0xFFDDE3F0),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F6FB),
    surfaceContainer = Color(0xFFEEF1F8),
    surfaceContainerHigh = Color(0xFFE8EDF7),
    surfaceContainerHighest = Color(0xFFE0E6F2),
    outline = Color(0xFF667085),
    outlineVariant = Color(0xFFD5DCEC),
    inverseSurface = Color(0xFF141A2C),
    inverseOnSurface = Color(0xFFF4F6FB),
    inversePrimary = Color(0xFF5B8CFF),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF155EEF),
)

val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF5B8CFF),
    onPrimary = Color(0xFF07101F),
    primaryContainer = Color(0xFF1A326F),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFB4BDD0),
    onSecondary = Color(0xFF0A0E1A),
    secondaryContainer = Color(0xFF2A3348),
    onSecondaryContainer = Color(0xFFD9E0F0),
    tertiary = Color(0xFFC8F542),
    onTertiary = Color(0xFF07101F),
    tertiaryContainer = Color(0xFF3A4A12),
    onTertiaryContainer = Color(0xFFC8F542),
    error = Color(0xFFFF7A72),
    onError = Color(0xFF07101F),
    errorContainer = Color(0xFF5C0A0A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0A0E1A),
    onBackground = Color(0xFFF4F6FB),
    surface = Color(0xFF0A0E1A),
    onSurface = Color(0xFFF4F6FB),
    surfaceVariant = Color(0xFF1C2438),
    onSurfaceVariant = Color(0xFFB4BDD0),
    surfaceDim = Color(0xFF080B14),
    surfaceBright = Color(0xFF1C2438),
    surfaceContainerLowest = Color(0xFF05070E),
    surfaceContainerLow = Color(0xFF101624),
    surfaceContainer = Color(0xFF141A2C),
    surfaceContainerHigh = Color(0xFF1C2438),
    surfaceContainerHighest = Color(0xFF242C42),
    outline = Color(0xFF8B95A8),
    outlineVariant = Color(0xFF2A3348),
    inverseSurface = Color(0xFFE8EDF7),
    inverseOnSurface = Color(0xFF0C1220),
    inversePrimary = Color(0xFF155EEF),
    scrim = Color(0xFF000000),
    surfaceTint = Color(0xFF5B8CFF),
)
```

Los tokens de `v2/estilo.css` (`--color-acento`, `--color-lima`, `--color-fondo`…) corresponden a estos roles. Si un valor discrepa, manda esta guía (el `outline` de 4,60:1 es el ajuste nuevo respecto al borde decorativo de v2).

---

## 2. Paleta de acentos (selector de color de botones)

Ocho colores. El predeterminado es **Azul eléctrico**. Al elegir uno, sustituye `primary` / `onPrimary` (y, si aplica, el degradado corto del botón y el tinte del ítem activo de la barra). El lima de sistema (FAB, chip «en movimiento») no cambia: sigue siendo terciario.

El texto del botón es siempre el color **on** de esa fila, nunca blanco genérico. Lima, cian, coral, esmeralda y ámbar no sostienen blanco a 4,5:1.

Contraste medido con el mismo script sRGB (WCAG 2.2, texto normal ≥ 4,5:1). Todos los pares de esta tabla cumplen AA.

| Nombre | Claro (relleno / on) | Contraste | Oscuro (relleno / on) | Contraste |
|---|---|---|---|---|
| Azul eléctrico | `#155EEF` / `#FFFFFF` | 5,41:1 | `#5B8CFF` / `#07101F` | 6,02:1 |
| Lima | `#C6FF3D` / `#07101F` | 16,11:1 | `#C8F542` / `#07101F` | 15,05:1 |
| Cian | `#0AA0B8` / `#07101F` | 6,10:1 | `#5CE8F5` / `#07101F` | 12,98:1 |
| Violeta | `#6B4DE8` / `#FFFFFF` | 5,45:1 | `#A78BFF` / `#07101F` | 7,05:1 |
| Coral | `#F05945` / `#07101F` | 5,64:1 | `#FF8A78` / `#07101F` | 8,30:1 |
| Esmeralda | `#12A06A` / `#07101F` | 5,68:1 | `#5EE0A8` / `#07101F` | 11,52:1 |
| Ámbar | `#C48400` / `#07101F` | 6,03:1 | `#F5C84C` / `#07101F` | 12,01:1 |
| Fucsia | `#D11A7B` / `#FFFFFF` | 5,07:1 | `#FF6BB8` / `#07101F` | 7,30:1 |

Recursos: `acento_*` y `acento_*_on` en `guia-v2/values/colors.xml` y `values-night/colors.xml`. En los mockups de Ajustes, la fila de puntos usa estos hex (el anillo marca el seleccionado).

Los puntos del selector miden 32 dp visuales; el área táctil en la app debe ser de **48 × 48 dp** (padding invisible).

---

## 3. Tipografía: Nunito

**Elección: [Nunito](https://fonts.google.com/specimen/Nunito)** (SIL Open Font License 1.1).

Es una palo seco redondeada, amable y actual, adecuada para una app «acompañante»: cercana sin parecer infantil. Cubre bien el español (tildes, eñe, signos de apertura). Familia variable con un eje `wght` de 200 a 1000 (en estático, ocho pesos), así titles, body y labels salen de un solo archivo.

Se consideró Quicksand (más «display», geométrica). Quicksand pierde legibilidad en cuerpo 14–16 sp y en etiquetas de 10–12 sp; Nunito aguanta mejor el texto corrido y los pesos altos que pedían los títulos de v2 (32 px / 800).

La familia se incluye en `fuentes-v2/`:

- `fuentes-v2/Nunito-VariableFont_wght.ttf`
- `fuentes-v2/OFL.txt` (Copyright 2014 The Nunito Project Authors, SIL OFL 1.1)

Copia el OFL junto a la fuente en el repo de la app.

### 3.1 Cómo incluirla

**Opción A — `res/font` (recomendada para no depender de red):**

```
res/font/nunito.ttf          ← el variable, o
res/font/nunito_regular.ttf
res/font/nunito_medium.ttf
res/font/nunito_semibold.ttf
res/font/nunito_bold.ttf
res/font/nunito_extrabold.ttf
```

```kotlin
val Nunito = FontFamily(
    Font(R.font.nunito, FontWeight.Normal), // variable: el peso lo resuelve el sistema
)
// o, si usas estáticos:
val Nunito = FontFamily(
    Font(R.font.nunito_regular, FontWeight.Normal),
    Font(R.font.nunito_medium, FontWeight.Medium),
    Font(R.font.nunito_semibold, FontWeight.SemiBold),
    Font(R.font.nunito_bold, FontWeight.Bold),
    Font(R.font.nunito_extrabold, FontWeight.ExtraBold),
)
```

**Opción B — Downloadable Fonts (Google Fonts / GMS):**

```xml
<!-- res/font/nunito.xml (certificado en Android Studio > Downloadable Font) -->
<font-family xmlns:app="http://schemas.android.com/apk/res-auto">
    <font app:fontProviderAuthority="com.google.android.gms.fonts"
          app:fontProviderPackage="com.google.android.gms"
          app:fontProviderQuery="name=Nunito&amp;weight=400"
          app:fontProviderCerts="@array/com_google_android_gms_fonts_certs"
          app:fontStyle="normal" app:fontWeight="400" />
    <!-- repetir para 500, 600, 700, 800 -->
</font-family>
```

En Compose, asigna `Nunito` a `Typography` de Material 3 (`fontFamily` en todos los estilos). Roboto queda como respaldo del sistema, no como fuente de marca.

### 3.2 Escala tipográfica (Material 3, ajustada)

Nunito redondeada se ve un poco más fina que Roboto al mismo peso: los títulos van en **800** (ExtraBold) y las etiquetas de navegación/chips en **700**, para igualar el peso visual de los mockups v2. El interlineado sigue la escala M3.

| Estilo | Tamaño (sp) | Peso | Interlineado (sp) | Tracking | Uso en Acompañante |
|---|---|---|---|---|---|
| displayLarge | 57 | 800 | 64 | −0,25 | no previsto |
| displayMedium | 45 | 800 | 52 | 0 | no previsto |
| displaySmall | 36 | 800 | 44 | 0 | cifra de alarma hero, si se agranda |
| headlineLarge | 32 | 800 | 40 | −0,5 | título de pantalla (Hola, Sebas / Sitios…) |
| headlineMedium | 28 | 800 | 36 | 0 | hora de alarma en lista (07:30) |
| headlineSmall | 24 | 800 | 32 | 0 | — |
| titleLarge | 22 | 800 | 28 | −0,5 | nombre de sitio o tarea destacada (Casa de papá) |
| titleMedium | 16 | 700 | 24 | 0 | nombre de fila, título de permiso |
| titleSmall | 14 | 700 | 20 | 0,1 | — |
| bodyLarge | 16 | 400 | 24 | 0,15 | cuerpo principal |
| bodyMedium | 14 | 400 | 20 | 0,25 | descripción de tarjeta, ayuda |
| bodySmall | 12 | 400 | 16 | 0,4 | meta, dirección |
| labelLarge | 14 | 700 | 20 | 0,1 | botón |
| labelMedium | 12 | 800 | 16 | 0,5 | eyebrow (CERCA DE TI), chip |
| labelSmall | 11 | 800 | 16 | 0,5 | badge, estado CONCEDIDO |

En la barra de cinco pestañas, la etiqueta cabe a **10–11 sp / 700** (ver §4 y punto débil). No bajes de 10 sp.

---

## 4. Tamaños, radios y espaciados

Rejilla de **4 / 8 dp**. Márgenes de pantalla horizontales: **24 dp**. Padding de tarjeta: **16 dp**. Separación entre tarjetas: **16 dp** (8 dp en pantallas densas como Ajustes). Hueco entre icono y texto en una fila: **16 dp**.

### Radios (shapes M3)

| Token | Radio | Uso |
|---|---|---|
| extraSmall / small | 8 dp | casilla de tarea, badge pequeño |
| medium | 16 dp | tarjeta, FAB, avatar (12 dp si es solo inicial) |
| large | 24 dp | — |
| extraLarge / full | 999 dp (pill) | botones, chips, interruptores, ítem activo de nav (cápsula 16 dp) |

### Alturas y áreas táctiles

| Elemento | Medida |
|---|---|
| Área táctil mínima | **48 × 48 dp** (todos los controles, incluidos switch, FAB, pestaña, swatch de acento, casilla) |
| Botón | altura mínima 48 dp; padding horizontal 24 dp; forma pill |
| Tarjeta | altura al contenido; padding 16 dp; borde 1 dp `outlineVariant` + sombra suave |
| Barra de navegación | cada ítem ≥ 48 dp de alto; padding superior 6 dp + inferior ~22 dp (gesto); fondo semitransparente con blur |
| FAB «Hablar» / «Añadir» | 56 × 56 dp, radio 16 dp, lima + onTertiary; anclado a 24 dp del borde y a 104 dp del fondo (queda sobre la nav) |
| Interruptor | pista visual 52 × 32 dp (M3); en mockups, 48 × 28; el hit target es 48 dp de alto |
| Avatar de sitio | 40 × 40 dp, radio 12 dp |
| Iconos de pestaña | 24 dp, trazo 1,6 dp en contorno |

Padding inferior del contenido con nav: **104 dp**, para que la última tarjeta y el FAB no queden debajo de la barra.

---

## 5. Iconos de las cinco pestañas

Iconos propios (no recortes de un set comercial), viewport **24 × 24 dp**.

| Pestaña | Contorno (inactivo) | Relleno (activo) | Vector Android | Material Symbols |
|---|---|---|---|---|
| Inicio | `iconos-v2/ic_inicio_outline.svg` | `ic_inicio_filled.svg` | `iconos-v2/drawable/ic_inicio_outline.xml` / `_filled.xml` | `home` |
| Sitios | `ic_sitios_outline.svg` | `ic_sitios_filled.svg` | `drawable/ic_sitios_*` | `location_on` |
| Tareas | `ic_tareas_outline.svg` | `ic_tareas_filled.svg` | `drawable/ic_tareas_*` | `checklist` |
| Despertador | `ic_despertador_outline.svg` | `ic_despertador_filled.svg` | `drawable/ic_despertador_*` | `alarm` |
| Ajustes | `ic_ajustes_outline.svg` | `ic_ajustes_filled.svg` | `drawable/ic_ajustes_*` | `settings` |

Criterio:

- **Contorno:** trazo 1,6, caps y joins redondos, `currentColor`. En el vector Android: `android:tint="?attr/colorControlNormal"` y `strokeColor` `#FF000000` (lo tiñe el tint).
- **Relleno:** fill `currentColor` / `#FF000000` + tint. Sitios (agujero del pin) y Ajustes (eje del engranaje) usan `evenOdd`.
- En la barra, el ítem activo envuelve el icono en una cápsula `primaryContainer` y colorea icono + etiqueta con `primary`.
- Si se prefiere Material Symbols en runtime, usar los nombres de la tabla (Outlined / Filled) con el mismo criterio de activo/inactivo. Los SVG propios son la referencia de marca.

---

## 6. Mockups

Generados en local (HTML + Nunito + Chrome headless + Pillow no fue necesario: captura nativa). 0 créditos. Formato 412 × 915 y @2x (824 × 1830) en esta misma carpeta:

| Pantalla | Claro | Oscuro |
|---|---|---|
| Inicio | `mockup-v2-inicio-claro.png` (+ `@2x`) | `mockup-v2-inicio-oscuro.png` (+ `@2x`) |
| Sitios | `mockup-v2-sitios-claro.png` | `mockup-v2-sitios-oscuro.png` |
| Tareas | `mockup-v2-tareas-claro.png` | `mockup-v2-tareas-oscuro.png` |
| Despertador | `mockup-v2-despertador-claro.png` | `mockup-v2-despertador-oscuro.png` |
| Ajustes | `mockup-v2-ajustes-claro.png` | `mockup-v2-ajustes-oscuro.png` |

Fuentes HTML/CSS: `guia-v2/pantallas/` (`inicio.html`, `sitios.html`, `tareas.html`, `despertador.html`, `ajustes.html` y variantes `-oscuro.html`, más `pantallas.css`).

Revisión visual de los diez PNG a 1×: textos enteros, sin cortes; «Despertador» cabe en la quinta pestaña a 10 sp; en Ajustes caben el selector de 8 acentos y las tres tarjetas de permisos (la última, Notificaciones, no queda bajo la nav). El FAB lima no tapa contenido. Coherencia claro/oscuro y con el estilo v2 (azul + lima, listas de consulta, FAB Hablar).

El Despertador es pantalla nueva respecto a v2: lista de alarmas de ejemplo (07:30 entre semana, 09:00 fin de semana apagada, 06:45 salida al taller de Luis) y FAB «Añadir». En Ajustes se añade el selector de color de botones encima de los permisos ya diseñados en v2.

---

## Puntos débiles (para implementación)

1. **`outlineVariant` claro 1,27:1.** Solo divisores. Contornos con significado: `outline` `#667085`.
2. **Etiqueta «Despertador»** en una barra de cinco ítems a 412 dp: entra a 10–11 sp, algo por debajo de `labelMedium` (12 sp). No recortarla; si en algún dispositivo falla, acortar a «Alarma» o permitir dos líneas, no reducir más el tamaño.
3. **Ajustes está justa de altura** a 412 × 915 con tamaño de fuente 100 %. Con escala de accesibilidad del sistema, convertir en scroll; no comprimir más las tarjetas de permiso.
4. **Swatches del selector:** 32 dp de diámetro visual; el hit target tiene que ser 48 dp.
5. **Texto sobre lima, ámbar, cian, coral o esmeralda:** siempre `#07101F`, nunca blanco.
6. **Primary / error en oscuro:** `on` oscuro (`#07101F`), no blanco.
7. **Títulos:** color sólido `onBackground`, no degradado recortado a texto.
8. La app real ya contempla editores de sitios/tareas y permisos extra (ubicación precisa, activity recognition). Esta guía no los redibuja; el tono y los tokens son los mismos.

---

## Inventario de archivos de esta entrega

```
aportes/moda/GUIA-DISENO-v2.md
aportes/moda/mockup-v2-inicio-claro.png
aportes/moda/mockup-v2-inicio-claro@2x.png
aportes/moda/mockup-v2-inicio-oscuro.png
aportes/moda/mockup-v2-inicio-oscuro@2x.png
aportes/moda/mockup-v2-sitios-claro.png
aportes/moda/mockup-v2-sitios-claro@2x.png
aportes/moda/mockup-v2-sitios-oscuro.png
aportes/moda/mockup-v2-sitios-oscuro@2x.png
aportes/moda/mockup-v2-tareas-claro.png
aportes/moda/mockup-v2-tareas-claro@2x.png
aportes/moda/mockup-v2-tareas-oscuro.png
aportes/moda/mockup-v2-tareas-oscuro@2x.png
aportes/moda/mockup-v2-despertador-claro.png
aportes/moda/mockup-v2-despertador-claro@2x.png
aportes/moda/mockup-v2-despertador-oscuro.png
aportes/moda/mockup-v2-despertador-oscuro@2x.png
aportes/moda/mockup-v2-ajustes-claro.png
aportes/moda/mockup-v2-ajustes-claro@2x.png
aportes/moda/mockup-v2-ajustes-oscuro.png
aportes/moda/mockup-v2-ajustes-oscuro@2x.png
aportes/moda/fuentes-v2/Nunito-VariableFont_wght.ttf
aportes/moda/fuentes-v2/OFL.txt
aportes/moda/iconos-v2/ic_{inicio,sitios,tareas,despertador,ajustes}_{outline,filled}.svg
aportes/moda/iconos-v2/drawable/ic_{inicio,sitios,tareas,despertador,ajustes}_{outline,filled}.xml
aportes/moda/guia-v2/ColorSchemes.kt
aportes/moda/guia-v2/values/colors.xml
aportes/moda/guia-v2/values-night/colors.xml
aportes/moda/guia-v2/pantallas/pantallas.css
aportes/moda/guia-v2/pantallas/{inicio,sitios,tareas,despertador,ajustes}.html
aportes/moda/guia-v2/pantallas/{inicio,sitios,tareas,despertador,ajustes}-oscuro.html
```

No se ha tocado `acompanante/app/` ni `aportes/moda/v2/`.
