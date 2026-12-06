# Acompañante

App Android (sin IA propia) que usa los sensores del móvil y un canal con el bot Acompañante. Especificación en `ESPEC.md`.

## Contenido

- `app/` — proyecto Gradle (Kotlin, Jetpack Compose). Paquete `com.sebas.acompanante`, versión del código `2.0.0-debug` (`versionCode` 200).
- `relay/` — relé Python (v2.1, con copia de v1 en `relay/backup-v1/`). En poli0 corre en `/opt/acompanante-relay`.
- `supabase/` — esquema SQL `acompanante` (proyecto compartido «Hablamos»).
- `aportes/` — protocolo, diseño de Moda, módulos de voz y revisiones del equipo.
- `entrega/` — notas de entrega. Los APK no se suben al repositorio.

## Secretos

No hay keystores ni `.env` reales en este repo. La configuración del relé está en `relay/deploy/acompanante-relay.env.example`. Los valores reales (`RELAY_BOT_TOKEN`, `RELAY_SUPABASE_KEY` de service role, certificados, keystore de firma) van en Bitwarden y en ficheros protegidos en poli0.

La clave de Supabase que lleva la app en `app/app/build.gradle.kts` es la clave publicable (anon), no la de `service_role`.
