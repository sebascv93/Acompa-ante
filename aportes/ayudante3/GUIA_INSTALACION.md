# Cómo instalar Acompañante y dar los permisos

Guía para Sebas. Es corta y va paso a paso. No hace falta ser técnico.

La app no está en Play Store: se instala con un archivo que termina en `.apk`. El teléfono, por seguridad, pregunta antes de dejar instalar apps que no vienen de la tienda. Eso es normal.

Los menús pueden tener un nombre un poco distinto según el teléfono (Samsung, Xiaomi, etc.). Si no ves un texto tal cual, usa el buscador de Ajustes y escribe la palabra que está en **negrita**.

---

## Qué necesitas

- Un teléfono con **Android 8.0 o superior**.
- El archivo de la app, que se llama así: **`Acompanante-…-debug.apk`**. La parte del medio es el número de versión. Por ejemplo: `Acompanante-1.0.0-debug.apk`. Te lo pasará Byte, por WhatsApp, Drive o un enlace.
- Estar conectado a una red, al menos para la primera configuración.
- Unos 10 minutos con calma.

Si tu teléfono es **Xiaomi, Redmi o POCO**, al final hay unos pasos extra. Si es **Samsung**, también. Hazlos: sin ellos la app puede dejar de avisar por la noche.

### Comprueba la versión de Android

1. Abre **Ajustes**.
2. Pulsa **Acerca del teléfono** (a veces **Información del teléfono** o está dentro de **Sistema**).
3. Busca **Versión de Android**.
4. Tiene que ser **8.0** o un número más alto (8.1, 9, 10, 11, 12, 13, 14…).
5. Si es **7** o menor, esta app no se puede instalar en este teléfono.

---

## 1. Descarga el archivo

1. Abre el mensaje o el enlace que te hayan enviado.
2. Pulsa el archivo **`Acompanante-…-debug.apk`** y elige **Descargar**.
3. Espera a que termine.
4. Si el teléfono avisa «este tipo de archivo puede ser peligroso», es el aviso habitual de las apps fuera de Play Store. Sigue solo si el archivo te lo ha pasado Byte o un asistente de confianza.

El archivo suele quedar en la carpeta **Descargas**.

---

## 2. Permite que se instale (fuentes desconocidas)

El teléfono no instala este tipo de archivo hasta que tú se lo autorizas, y solo para la app con la que lo abres (Chrome, Drive, WhatsApp, Archivos, etc.).

1. Pulsa el archivo descargado para abrirlo.
2. Si aparece un mensaje del tipo **«Por seguridad, tu teléfono no puede instalar apps desconocidas de esta fuente»**, pulsa **Ajustes**.
3. Activa la opción **Permitir de esta fuente**.
4. Vuelve atrás y pulsa otra vez el archivo, si no se ha abierto solo.

Si no te ha salido ese aviso:

1. Abre **Ajustes**.
2. Entra en **Aplicaciones** (a veces **Aplicaciones y notificaciones**).
3. Pulsa **Acceso especial** o busca **Instalar apps desconocidas**.
4. Elige la app desde la que vas a abrir el archivo (por ejemplo Chrome o WhatsApp).
5. Activa **Permitir desde esta fuente**.

---

## 3. Instala la app

1. En la pantalla de instalación, pulsa **Instalar**.
2. Si sale un aviso de Play Protect, y el archivo viene de Byte, pulsa **Instalar de todos modos**.
3. Espera a que diga **Aplicación instalada**.
4. Pulsa **Abrir**.

A partir de aquí, deja la app instalada. No hace falta que esté siempre en pantalla, pero sí que tenga los permisos de los apartados siguientes.

---

## 4. Da los permisos la primera vez que la abras

La app te irá pidiendo permisos, de uno en uno. En cada uno, elige la opción más amplia que te ofrezca, y luego revisa lo de abajo (sobre todo la ubicación y el micrófono).

### 4.1 Ubicación: tiene que ser «todo el tiempo»

Sin esto, la app no puede avisarte cuando te acercas a un sitio si no la tienes abierta.

1. Cuando pregunte por la ubicación, **no** elijas «Solo esta vez» ni «No permitir».
2. Elige **Mientras se usa la app**, si es lo único que sale al principio. En muchos teléfonos el permiso completo se da en el paso siguiente.
3. Si la app te lleva a Ajustes, o si no te ha llevado, haz esto a mano:
   1. Abre **Ajustes**.
   2. Pulsa **Ubicación** (o **Aplicaciones** → **Acompañante** → **Permisos** → **Ubicación**).
   3. Entra en **Acompañante**.
   4. Elige **Permitir todo el tiempo**.
   5. Si aparece **Usar ubicación precisa**, déjala activada.

En teléfonos con Android 8 o 9 puede no salir la frase «Permitir todo el tiempo». En ese caso elige **Permitir** o **Aceptar**.

Cómo comprobarlo: **Ajustes** → **Aplicaciones** → **Acompañante** → **Permisos** → **Ubicación** debe decir **Permitir todo el tiempo** (o, en Android 8 o 9, **Permitir**).

### 4.2 Actividad física

Sirve para que sepa si andas, vas en coche o te has bajado del coche, sin gastar mucha batería.

1. Cuando lo pida, pulsa **Permitir**.
2. Si no lo ha pedido: **Ajustes** → **Aplicaciones** → **Acompañante** → **Permisos** → **Actividad física** (a veces se llama **Reconocimiento de actividad**) → **Permitir**.

En Android 8 o 9 este permiso puede no aparecer. No pasa nada; sigue con el resto.

### 4.3 Notificaciones

En teléfonos recientes (Android 13 o posterior) hay que aceptarlas o no verás los recordatorios con la pantalla apagada.

1. Cuando lo pida, pulsa **Permitir**.
2. Si no lo ha pedido: **Ajustes** → **Aplicaciones** → **Acompañante** → **Notificaciones** → actívalas.

### 4.4 Micrófono

Hace falta para que la app te pregunte a qué sitio vas y te oiga, también en el coche, a manos libres.

1. Cuando lo pida, pulsa **Permitir**.
2. Si no lo ha pedido: **Ajustes** → **Aplicaciones** → **Acompañante** → **Permisos** → **Micrófono** → **Permitir**.

Si dices que no, podrás elegir el sitio en la pantalla, con botones. En el coche no podrás responder hablando hasta que des este permiso.

### 4.5 Si has pulsado «No permitir» por error

1. Abre **Ajustes** → **Aplicaciones** → **Acompañante** → **Permisos**.
2. Entra en el permiso que falte y elige **Permitir** (en Ubicación, **Permitir todo el tiempo**, salvo en Android 8 o 9).
3. Vuelve a abrir Acompañante.

---

## 5. Quita el ahorro de batería de esta app

Si no haces esto, el teléfono puede «dormir» la app y se perderán avisos.

Pasos que valen en la mayoría de teléfonos:

1. Abre **Ajustes**.
2. Pulsa **Aplicaciones** → **Acompañante**.
3. Pulsa **Batería**.
4. Elige **Sin restricciones**.
   Si no sale esa frase, busca **Optimización de batería**, lista **Todas las apps**, encuentra **Acompañante** y elige **No optimizar**.

Otra forma, si no encuentras ese menú:

1. En Ajustes, usa el buscador y escribe **optimización de batería** o **no restringidas**.
2. Encuentra **Acompañante** y déjala sin restringir.

En las secciones 6 y 7 hay los clics exactos para Xiaomi y Samsung.

---

## 6. Si tu teléfono es Xiaomi, Redmi o POCO

En estos teléfonos hay que hacer **tres cosas**. Si falta una, la app puede dejar de funcionar cuando no la usas.

Los menús pueden decir MIUI o HyperOS. No pasa nada: los pasos son los mismos.

### 6.1 Permite que arranque sola

1. Abre **Ajustes** → **Aplicaciones** → **Acompañante**.
2. Entra en **Permisos de la aplicación** (o **Permisos**).
3. Activa **Inicio automático en segundo plano** (a veces **Autostart** o **Inicio automático**).

Si no está ahí:

1. Abre la app **Seguridad** del teléfono.
2. Entra en **Permisos** → **Inicio automático**.
3. Activa el interruptor de **Acompañante**.

### 6.2 Pon la batería en «Sin restricciones»

1. Abre **Ajustes** → **Aplicaciones** → **Acompañante**.
2. Entra en **Ahorro de batería** (o **Batería**).
3. Elige **Sin restricciones**.

O bien: app **Seguridad** → **Batería** → **Ahorro de batería de apps** → **Acompañante** → **Sin restricciones**.

### 6.3 Ponle el candado en las apps recientes

Así el teléfono no la cierra cuando «limpia» la memoria.

1. Abre **Acompañante**.
2. Pulsa el botón de **apps recientes** (el cuadrado, o desliza hacia arriba y mantén).
3. Encuentra la tarjeta de Acompañante.
4. **Mantén pulsada** la tarjeta o **arrástrala un poco hacia abajo**, hasta ver un **candado**.
5. Pulsa el candado. Debe quedar cerrado.

Si un día reinicias el teléfono y dejan de llegar avisos, vuelve a mirar estos tres puntos: a veces una actualización los desactiva.

---

## 7. Si tu teléfono es Samsung

### 7.1 Batería sin limitar

1. Abre **Ajustes** → **Aplicaciones** → **Acompañante**.
2. Pulsa **Batería**.
3. Elige **Sin restricciones**.

### 7.2 Que no la ponga «en reposo»

Samsung a veces duerme las apps que no abres durante unos días, y entonces dejan de avisar.

1. Abre **Ajustes**.
2. Pulsa **Batería** (a veces está dentro de **Cuidado del dispositivo** o **Mantenimiento del dispositivo**).
3. Entra en **Límites de uso en segundo plano** (o **Límites de uso de batería en segundo plano**).
4. Mira **Apps en reposo** y **Apps en reposo profundo**. Si Acompañante está en alguna, sácala.
5. Entra en **Apps que nunca se pondrán en reposo** (o **Nunca en reposo**) y **añade Acompañante**.
6. Si ves la opción **Poner en reposo las apps que no se usen**, **apágalo**. Si no, al cabo de unos días el teléfono puede volver a dormir la app.

### 7.3 (Opcional) Fijar la app en recientes

En algunos Samsung, en las apps recientes puedes mantener pulsado el icono de Acompañante y fijarla para que no se cierre. Si te aparece, actívalo.

---

## 8. Si tu teléfono es de otra marca

Haz primero los pasos 4 y 5. Luego, esto de más:

**Huawei u Honor**

1. **Ajustes** → **Batería** → **Inicio de aplicaciones**.
2. Encuentra **Acompañante**.
3. Elige **Gestionar manualmente**.
4. Activa las tres opciones: arranque automático, inicio secundario y actividad en segundo plano.

**Oppo o Realme**

1. **Ajustes** → **Batería** → **Gestión de batería de apps** (a veces está en **Ajustes de ahorro de energía**).
2. Entra en **Acompañante**.
3. Activa **Permitir inicio automático** y **Permitir actividad en segundo plano**.
4. Que no esté en la lista de apps «congeladas».

**OnePlus**

1. En la batería de la app, elige **No optimizar**.
2. En apps recientes, ponle el **candado** a Acompañante (como en el paso 6.3).
3. Si existe **Optimización avanzada** o **Optimización profunda**, revísala: puede cortar avisos por la noche.
4. Después de una actualización del teléfono, vuelve a mirar estos ajustes; en OnePlus a veces se desactivan solos.

Si algo no encaja, abre en el navegador del teléfono la página **dontkillmyapp.com**, elige tu marca y sigue solo los pasos de «dejar que una app funcione en segundo plano».

---

## 9. Comprueba que ha quedado bien

Abre **Ajustes** → **Aplicaciones** → **Acompañante** y revisa esta lista:

- Ubicación: **Permitir todo el tiempo** (o **Permitir**, en Android 8 o 9), con la ubicación precisa activada si aparece.
- Actividad física: **Permitida** (si el teléfono la muestra).
- Notificaciones: **Activadas**.
- Micrófono: **Permitido**.
- Batería: **Sin restricciones** (o «no optimizar»).
- En Xiaomi: inicio automático activado y candado en recientes.
- En Samsung: Acompañante está en **Nunca en reposo**.

Si el micrófono no está permitido, la app no podrá preguntarte por voz en el coche.

Prueba rápida, cuando quieras (no hace falta hacerla conduciendo):

1. Deja la app en segundo plano y apaga la pantalla.
2. Camina un par de minutos con el teléfono encima.
3. Si te quedas más de dos minutos cerca de un sitio guardado (a menos de 1 km), la app debería avisarte.

Si acabas de instalarla y aún no hay sitios o tareas, esta prueba puede no mostrar ningún aviso. En ese caso basta con que los permisos de la lista estén bien.

---

## 10. El coche, el Bluetooth y la pregunta por voz

Por defecto, cuando vas en el coche, la app **te pregunta por voz a qué sitio vas**, a manos libres. Si el teléfono está conectado al coche por Bluetooth, lo oirás por los altavoces del coche. Si no, lo oirás por el altavoz del teléfono.

Si no quieres que pregunte mientras conduces, apágalo en **Ajustes** de la app Acompañante (el interruptor de preguntar el destino por voz en el coche). Entonces la pregunta esperará a que te bajes.

**WhatsApp no se abre nunca mientras vas en el coche.** Cuando te bajes, o cuando pulses el aviso, se abrirá con el mensaje escrito. El **Enviar** lo pulsas tú.

---

## 11. Modo boda o trabajo, pausa y resumen de la noche

Puedes encender el **modo boda**, el **modo trabajo** o la **pausa de privacidad** de tres formas: con el botón de **Inicio** de la app, con el recuadro de **ajustes rápidos** (al bajar la barra del teléfono) o desde el **widget** de Acompañante.

- En el modo boda o trabajo la app no te interrumpe con la voz. Puedes ponerle una hora de fin (1 hora, 2 horas o 4 horas) o dejarlo hasta que lo quites tú. Al terminar, te resume en voz alta lo que se había callado.
- La pausa de privacidad deja de vigilar los sitios durante **1 hora**, **4 horas**, **hasta mañana** o el tiempo que tú elijas.
- Por la noche, hacia las **21:30** (puedes cambiar la hora en la app), oirás un resumen con las tareas de mañana, lo que se silenció y las listas pendientes. Ese resumen se oye aunque sea la hora de silencio. Si tienes el modo boda o trabajo puesto, espera a que lo quites.

El número de la **pareja**, si quieres que te prepare un WhatsApp al llegar a un sitio, se apunta en **Ajustes** de la app, en el teléfono. No hace falta enviarlo a ningún sitio. Si no pones número, no se abre WhatsApp.

---

## 12. Si algo falla

- **No se instala el archivo.** Mira que el teléfono tenga Android 8.0 o más (al principio de esta guía). Repite el paso 2 con la app desde la que abres el archivo (Chrome, Drive, WhatsApp o Archivos). En Ajustes busca **Instalar apps desconocidas**.
- **Pide otra vez los permisos cada vez.** Entra en Ajustes y dalos a mano, como en el apartado 4.5. Evita «Solo esta vez».
- **No llegan avisos con la pantalla apagada.** Revisa ubicación «todo el tiempo», notificaciones y la batería «sin restricciones». Si es Xiaomi o Samsung, repite la sección 6 o 7.
- **Tras reiniciar el teléfono deja de avisar.** En Xiaomi, mira el inicio automático y el candado. Abre la app una vez y vuelve a bloquear la pantalla.
- **No oyes la pregunta o no te escucha.** Revisa el permiso del micrófono y el volumen. En el coche, debe oírse por el Bluetooth o por el altavoz, salvo que hayas apagado esa pregunta en **Ajustes** de la app. Si no te oye, puedes elegir el sitio en la pantalla con los botones cuando esté parado y sea seguro.
- **WhatsApp no se abre.** Si vas en el coche, espera a bajar. Fuera del coche, instala WhatsApp (o WhatsApp Business) y ábrelo al menos una vez. Acompañante prepara el mensaje; el **Enviar** lo pulsas tú. Si no tienes ninguna de las dos, te saldrá el menú de compartir.

Si sigues sin avisos, dile a Byte o a Lumi el modelo exacto del teléfono y la versión de Android (**Ajustes** → **Acerca del teléfono**).

---

## 13. Privacidad, en pocas frases

La app usa tu ubicación y tu movimiento para avisarte a tiempo. Esos datos son para ti.

Al bot solo le llega que has llegado a un sitio guardado, no un rastro de tu GPS. Dónde aparcaste, el número de la pareja y las rutinas se quedan en el teléfono. El texto de un WhatsApp no se enseña en la pantalla de bloqueo. No hace falta que dejes la app abierta en pantalla, pero sí que los permisos de esta guía sigan activos.
