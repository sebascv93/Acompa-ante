package com.sebas.acompanante.logic

import kotlinx.serialization.json.*
import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime

/** Un usuario con perfil de Acompañante, tal como lo devuelve admin_usuarios (v3.3). */
data class UsuarioAdmin(
    val id: String, val usuario: String, val nombre: String, val activo: Boolean,
    val creado: Instant?, val ultimoAcceso: Instant?, val grupos: List<String>,
)

/** Una función (o campo) que se puede encender o apagar. [clave] es la del servidor (p. ej. «mapa» o «campo.telefono»). */
data class FuncionAdmin(val clave: String, val nombre: String, val descripcion: String, val esCampo: Boolean)

/** Lógica pura del panel de administración general (sin Android, para poder probarla en la JVM). */
object AdminLogica {
    /** Funciones del contrato v3.3 con su texto en español. Lo que el servidor no menciona se considera activo. */
    val FUNCIONES = listOf(
        FuncionAdmin("tareas", "Tareas", "La pestaña de tareas.", false),
        FuncionAdmin("sitios", "Sitios", "Guardar y editar sitios.", false),
        FuncionAdmin("mapa", "Mapa", "El mapa de los sitios.", false),
        FuncionAdmin("grupos", "Grupos", "Familia y amigos.", false),
        FuncionAdmin("despertador", "Súper despertador", "Alarmas con pantalla completa.", false),
        FuncionAdmin("asistente", "Asistente", "El chat que crea tareas.", false),
        FuncionAdmin("ubicacion_compartida", "Ubicación compartida", "Compartir la zona aproximada con un grupo.", false),
        FuncionAdmin("avisos_cercania", "Avisos de cercanía", "Avisar cuando alguien con tareas está cerca.", false),
    )
    /** Campos conocidos; el servidor puede añadir más con el prefijo «campo.». */
    val CAMPOS = listOf(
        FuncionAdmin("campo.telefono", "Campo: teléfono", "El teléfono de la pareja en Ajustes.", true),
        FuncionAdmin("campo.foto", "Campo: foto", "La foto de perfil.", true),
    )

    /** Lista para pintar: las conocidas primero y, después, los campos extra que haya devuelto el servidor. */
    fun catalogo(estado: Map<String, Boolean>): List<FuncionAdmin> {
        val conocidas = (FUNCIONES + CAMPOS)
        val extra = estado.keys.filter { k -> conocidas.none { it.clave == k } }.sorted().map { k ->
            if (k.startsWith("campo.")) FuncionAdmin(k, "Campo: " + k.removePrefix("campo.").replace('_', ' '), "Campo del servidor.", true)
            else FuncionAdmin(k, k.replace('_', ' ').replaceFirstChar { it.uppercase() }, "Función del servidor.", false)
        }
        return conocidas + extra
    }

    /** admin_funciones / mis_funciones: {clave: bool}; también acepta [{clave, activa}]. Lo que falte se toma como activo. */
    fun funciones(el: JsonElement): Map<String, Boolean> = when (el) {
        is JsonObject -> el.mapNotNull { (k, v) -> booleano(v)?.let { k to it } }.toMap()
        is JsonArray -> el.mapNotNull { f -> (f as? JsonObject)?.let { o ->
            val k = (o["clave"] as? JsonPrimitive)?.contentOrNull; val v = o["activa"]?.let(::booleano)
            if (k != null && v != null) k to v else null } }.toMap()
        else -> emptyMap()
    }

    private fun booleano(v: JsonElement): Boolean? = (v as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.lowercase()?.let { s -> if (s == "true") true else if (s == "false") false else null } }

    fun usuarios(el: JsonElement): List<UsuarioAdmin> = (el as? JsonArray).orEmpty().mapNotNull { f ->
        val o = f as? JsonObject ?: return@mapNotNull null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        val id = s("id") ?: return@mapNotNull null
        val usuario = s("usuario") ?: return@mapNotNull null
        UsuarioAdmin(id, usuario, s("nombre").orEmpty(), (o["activo"] as? JsonPrimitive)?.booleanOrNull ?: true,
            instante(s("creado")), instante(s("ultimo_acceso")), (o["grupos"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
    }

    fun instante(t: String?): Instant? = t?.let { x -> runCatching { OffsetDateTime.parse(x).toInstant() }.recoverCatching { Instant.parse(x) }.getOrNull() }

    private fun plano(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase().trim()

    /** Búsqueda sin tildes ni mayúsculas por usuario, nombre y grupos; cada palabra tiene que aparecer. */
    fun filtrar(lista: List<UsuarioAdmin>, consulta: String): List<UsuarioAdmin> {
        val palabras = plano(consulta).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (palabras.isEmpty()) return lista
        return lista.filter { u -> val h = plano(listOf(u.usuario, u.nombre).plus(u.grupos).joinToString(" ")); palabras.all { it in h } }
    }

    /** Admin del servidor (es_superadmin): cualquier cosa que no sea «true» se trata como no. */
    fun esSuperadmin(el: JsonElement) = (el as? JsonPrimitive)?.let { booleano(it) } == true

    /** Texto del código o de la contraseña temporal (RPC que devuelve text). */
    fun textoSecreto(el: JsonElement): String? = (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * user_metadata.debe_cambiar_password. null si el usuario o la clave no vienen
     * (no se puede afirmar ni que sí ni que no). Admite true o «true».
     */
    fun marcaDebeCambiarPassword(user: JsonObject?): Boolean? {
        val meta = user?.get("user_metadata") as? JsonObject ?: return null
        return meta["debe_cambiar_password"]?.let(::booleano)
    }

    /** Como [marcaDebeCambiarPassword], pero lo que no viene se toma como no. */
    fun debeCambiarPassword(user: JsonObject?) = marcaDebeCambiarPassword(user) == true

    /**
     * El código de familia se reutiliza en todas las cuentas nuevas hasta que se genera otro.
     * No es de un solo uso. Rotarlo puede tardar una hora (no «unos minutos»).
     */
    const val CODIGO_SE_REUTILIZA = "Se puede usar para crear varias cuentas, hasta que se genere uno nuevo."
    const val ROTACION_PUEDE_TARDAR = "La rotación puede tardar hasta una hora."
    const val ROTACION_TARDA = "$ROTACION_PUEDE_TARDAR Vuelve a probar más tarde."
    const val AVISO_CODIGO_NUEVO = "El código anterior ya no funciona. $CODIGO_SE_REUTILIZA Cópialo: no se puede volver a consultar."
    const val AVISO_PASSWORD = "Anota esta contraseña: no se puede volver a consultar. Díctasela en persona: tendrá que cambiarla al entrar."
    const val CONFIRMAR_RESET = "Se crea una contraseña temporal. Anótala, porque no se puede volver a consultar. La actual deja de valer y tendrá que cambiarla al entrar."

    /** Texto para compartir el código de familia. */
    fun textoCompartirCodigo(codigo: String) = "Código de familia de Acompañante: $codigo\n$CODIGO_SE_REUTILIZA"
    fun textoCompartirPassword(usuario: String, temporal: String) = "Contraseña temporal de Acompañante para $usuario: $temporal\nTendrás que cambiarla al entrar."

    fun resumenAcceso(u: UsuarioAdmin, ahora: Instant, zona: java.time.ZoneId = java.time.ZoneId.of("Europe/Madrid")): String {
        val a = u.ultimoAcceso ?: return "Nunca ha entrado"
        val dias = java.time.Duration.between(a, ahora).toDays()
        return when {
            dias <= 0 -> "Entró hoy"
            dias == 1L -> "Entró ayer"
            dias < 60 -> "Entró hace $dias días"
            else -> "Entró el " + a.atZone(zona).toLocalDate()
        }
    }
}
