package com.sebas.acompanante.logic

/** Validación local del alta y del acceso (la misma regla que acompanante.perfiles en Supabase). Devuelve el error o null. */
object Credenciales {
    private val USUARIO = Regex("^[a-z0-9][a-z0-9._-]{2,31}$")
    const val MIN_PASSWORD = 8

    fun normalizarUsuario(u: String) = u.trim().lowercase()

    fun errorUsuario(u: String): String? = when {
        u.isBlank() -> "Escribe tu usuario."
        !USUARIO.matches(normalizarUsuario(u)) -> "De 3 a 32 caracteres: letras sin tilde, números, punto, guion o guion bajo."
        else -> null
    }

    fun errorPasswordNueva(p: String, repetida: String): String? = when {
        p.length < MIN_PASSWORD -> "La contraseña debe tener al menos $MIN_PASSWORD caracteres."
        p.isBlank() -> "La contraseña no puede ser solo espacios."
        p != repetida -> "Las contraseñas no coinciden."
        else -> null
    }

    fun errorNombre(n: String): String? = if (n.trim().length !in 1..60) "Escribe tu nombre (máx. 60 caracteres)." else null

    /** Código de familia o invitación de grupo (v3.2): sin espacios, en mayúsculas y conservando el guion (p. ej. ABCD-1234). */
    fun normalizarCodigo(c: String) = c.trim().uppercase().replace(Regex("\\s+"), "")

    fun errorCodigoFamilia(c: String): String? = if (normalizarCodigo(c).length < 4)
        "Escribe el código de familia o la invitación de un grupo (mínimo 4 caracteres)." else null

    /** Las invitaciones de rotar_clave tienen la forma XXXX-XXXX. */
    fun pareceInvitacion(c: String) = Regex("^[A-Z0-9]{4}-[A-Z0-9]{4}$").matches(normalizarCodigo(c))
}
