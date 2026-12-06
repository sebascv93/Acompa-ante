# Súper despertador (PR4): notas para Samsung / Android 17

Probado en Robolectric y pruebas unitarias; **pendiente de probar en el Galaxy Z Fold8 Ultra (One UI 9, Android 17)**.

## Cómo suena
1. `AlarmManager.setAlarmClock` (la alarma más fiable; sale en la barra de estado). `USE_EXACT_ALARM` porque es una app de despertador.
2. Al sonar arranca `AlarmaService` en primer plano (tipo `mediaPlayback`) y publica una notificación de categoría ALARM con
   **full-screen intent** → `AlarmaPantalla` (también con el móvil bloqueado). No se abre ninguna actividad desde segundo plano.
3. Android 14+ permite quitar el permiso de pantalla completa: la pantalla Despertador lo comprueba con
   `NotificationManager.canUseFullScreenIntent()` y lleva a `ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT`.

## Regla «no se ha despertado» (`logic/Despertar.kt`, con pruebas)
- Escala si a los **3 min** (configurable 1–10) nadie la ha apagado.
- Si se apaga: escala si a los **5 min** de empezar no ha habido **ni** movimiento (acelerómetro, solo cuenta después de apagar),
  **ni** desbloqueo (`ACTION_USER_PRESENT`), **ni** «Estoy despierto». Si se apaga muy tarde, hay al menos 60 s de margen.

## Salida y volumen
- Altavoz Bluetooth elegido de antemano entre los vinculados (permiso `BLUETOOTH_CONNECT`). Si no está conectado o el BT está
  apagado (Android no deja encenderlo sin el usuario), suena por el altavoz del móvil y se avisa.
- Volumen al escalar: 80 % del volumen de alarma; **máximo solo tras aceptar el aviso**; con auriculares, tope del 50 %.
  El volumen anterior se restaura al apagar.

## Samsung (One UI)
- Poner Acompañante en **Batería > Apps que nunca se suspenden** y quitarla de «suspendidas» / «en suspensión profunda».
- Ajustes > Apps > Acompañante > Batería: **Sin restricciones**.
- Desactivar «Poner apps sin usar en suspensión» si la app lleva días sin abrirse.
- La guía de la app (pantalla Despertador y Ajustes > Batería) abre estos ajustes directamente.
