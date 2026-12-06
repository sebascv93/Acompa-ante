package com.sebas.acompanante.logic

/**
 * Términos del registro (consentimiento de supervisión honesta, t53u).
 * La versión vigente la fija el servidor en config.terminos_version_vigente; la app manda ESTA misma versión
 * en el alta (acepta_terminos='1' + consentimiento_terminos{version,fecha}). Mantener sincronizada con el servidor.
 */
object Terminos {
    /** Versión del texto que se muestra y se guarda como consentimiento. */
    const val VERSION = "1"

    /** Resumen de una línea para la casilla obligatoria del registro. */
    const val RESUMEN = "He leído y acepto los Términos: el administrador de la familia puede ver mi ubicación, tareas, alarmas y alertas."

    /** Texto completo (se muestra en un diálogo con scroll). Explica QUÉ ve el administrador. */
    val TEXTO = """
        Términos de uso de Acompañante (versión $VERSION)

        Acompañante es una app familiar con una cuenta de administrador (la cuenta maestra de la familia). Para que la supervisión sea honesta, es importante que sepas esto antes de crear tu cuenta:

        Qué puede ver el administrador de la familia
        El administrador puede ver, en todo momento y aunque cambies tus ajustes de grupo:
        • Tu ubicación: tu última posición y tu recorrido de las últimas 24 horas en un mapa.
        • Tus tareas: todas, incluidas las privadas.
        • Tus sitios guardados (por su nombre).
        • Tus grupos y quiénes los forman.
        • Tus alarmas del despertador.
        • Tus alertas (por ejemplo avisos de cercanía, geovalla o batería baja).

        No hay modo invisible
        En esta app no existe un «modo ausente» ni la opción de ocultarte del administrador. Tus ajustes de grupo solo deciden qué ven los OTROS miembros de tu grupo, no el administrador.

        Tu privacidad frente a otros miembros
        Puedes elegir si compartes o no tu zona aproximada con el resto de tu grupo, y limitarlo a cuando tienes tareas con alguien. Eso no afecta a lo que ve el administrador.

        Transparencia
        En Ajustes puedes consultar en cualquier momento qué categorías ve el administrador y cuándo miró tu ficha por última vez.

        Al marcar la casilla y crear tu cuenta, aceptas estos términos.
    """.trimIndent()
}
