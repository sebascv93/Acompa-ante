package com.sebas.acompanante.voz

import java.text.Normalizer
import java.util.Locale

/**
 * Lógica PURA (sin dependencias de Android) para entender la respuesta hablada.
 * Se puede probar con JUnit en JVM.
 */

/** Opción presentada al usuario (ubicación guardada, persona...). */
data class VoiceOption(
    val id: String,
    /** Nombre mostrado y comparado. Ej.: "Casa de papá", "Cliente Pérez". */
    val name: String,
    /** Alias que también se aceptan: "papá", "mi padre", "Pérez". */
    val aliases: List<String> = emptyList(),
    /** Texto que lee el TTS si debe ser distinto de [name]. */
    val spoken: String = name,
)

sealed interface Answer {
    enum class Via { NAME, ORDINAL }

    data class Choice(val index: Int, val score: Double, val via: Via) : Answer
    /** Varias opciones empatan: conviene repreguntar solo entre [indices]. */
    data class Ambiguous(val indices: List<Int>) : Answer
    object None : Answer      // "ninguno", "otro sitio"
    object All : Answer       // "los dos", "ambos"
    object Repeat : Answer    // "repite", "¿cómo?"
    object Cancel : Answer    // "cancela", "déjalo", "silencio"
    object Unknown : Answer
}

enum class Confirm { YES, NO, UNKNOWN }

object Texto {
    private val es = Locale("es", "ES")

    /** minúsculas, sin acentos (ñ→n), sin puntuación, espacios colapsados. */
    fun normalizar(s: String): String {
        val d = Normalizer.normalize(s.lowercase(es), Normalizer.Form.NFD)
        val sb = StringBuilder(d.length)
        for (ch in d) {
            val t = Character.getType(ch)
            if (t == Character.NON_SPACING_MARK.toInt()) continue
            sb.append(if (ch.isLetterOrDigit()) ch else ' ')
        }
        return sb.toString().trim().replace(Regex("\\s+"), " ")
    }

    fun tokens(s: String): List<String> =
        normalizar(s).split(' ').filter { it.isNotEmpty() }

    /** Aproximación fonética del español para tolerar errores típicos del ASR (b/v, h, ll/y, c/z/s, qu). */
    fun fonetica(t: String): String {
        var x = t
        x = x.replace("qu", "k").replace("ll", "y").replace("ce", "se").replace("ci", "si")
        x = x.replace("ge", "je").replace("gi", "ji")
        x = x.replace('z', 's').replace('c', 'k').replace('v', 'b').replace('w', 'u')
        x = x.replace("h", "")
        // dígrafos dobles (rr se conserva)
        x = x.replace(Regex("([^r])\\1"), "$1")
        return x
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val c = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + c)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[b.length]
    }

    fun levenshteinRatio(a: String, b: String): Double {
        val m = maxOf(a.length, b.length)
        return if (m == 0) 1.0 else 1.0 - levenshtein(a, b).toDouble() / m
    }

    fun jaroWinkler(s1: String, s2: String): Double {
        if (s1 == s2) return 1.0
        if (s1.isEmpty() || s2.isEmpty()) return 0.0
        val range = maxOf(0, maxOf(s1.length, s2.length) / 2 - 1)
        val m1 = BooleanArray(s1.length)
        val m2 = BooleanArray(s2.length)
        var matches = 0
        for (i in s1.indices) {
            val lo = maxOf(0, i - range)
            val hi = minOf(s2.length - 1, i + range)
            for (j in lo..hi) {
                if (!m2[j] && s1[i] == s2[j]) { m1[i] = true; m2[j] = true; matches++; break }
            }
        }
        if (matches == 0) return 0.0
        var k = 0
        var trans = 0
        for (i in s1.indices) {
            if (!m1[i]) continue
            while (!m2[k]) k++
            if (s1[i] != s2[k]) trans++
            k++
        }
        val m = matches.toDouble()
        val jaro = (m / s1.length + m / s2.length + (m - trans / 2.0) / m) / 3.0
        var prefix = 0
        while (prefix < minOf(4, s1.length, s2.length) && s1[prefix] == s2[prefix]) prefix++
        return jaro + prefix * 0.1 * (1 - jaro)
    }
}

class AnswerMatcher(
    /** Puntuación mínima para aceptar una opción por nombre. */
    private val umbralAceptar: Double = 0.80,
    /** A partir de esta puntuación no hace falta confirmar. */
    val umbralSinConfirmar: Double = 0.95,
    /** Diferencia mínima entre 1.º y 2.º para no considerarlo ambiguo. */
    private val margen: Double = 0.05,
) {
    companion object {
        private val STOP = setOf(
            "a", "al", "la", "el", "lo", "los", "las", "de", "del", "voy", "vamos", "vaya", "quiero",
            "ir", "ire", "pues", "eh", "em", "y", "o", "u", "que", "es", "creo", "mejor", "hacia",
            "en", "un", "una", "me", "dirijo", "pero", "gracias", "por", "favor", "con", "para", "hoy",
        )
        private val ORDINALES = mapOf(
            "primero" to 0, "primera" to 0, "primer" to 0, "uno" to 0, "una" to 0, "1" to 0,
            "segundo" to 1, "segunda" to 1, "dos" to 1, "2" to 1,
            "tercero" to 2, "tercera" to 2, "tercer" to 2, "tres" to 2, "3" to 2,
            "cuarto" to 3, "cuarta" to 3, "cuatro" to 3, "4" to 3,
            "quinto" to 4, "quinta" to 4, "cinco" to 4, "5" to 4,
        )
        private val ULTIMO = setOf("ultimo", "ultima")
        private val REPETIR = setOf("repite", "repiteme", "repitelo", "repetir", "repitela")
        private val CANCELAR = setOf(
            "cancela", "cancelar", "olvidalo", "olvida", "dejalo", "callate", "silencio", "basta", "nada",
        )
        private val NINGUNO = setOf("ninguno", "ninguna", "ningun")
        private val NINGUNO_FRASE = Regex("\\botr[oa] (sitio|lugar|destino|parte|cosa)\\b")
        private val NINGUNO_EXACTO = setOf("otro", "otra", "a otro", "a otra")
        private val TODOS = setOf("ambos", "ambas", "todos", "todas", "los dos", "las dos")
        private val SI = setOf(
            "si", "vale", "claro", "correcto", "exacto", "afirmativo", "ok", "okey", "venga", "dale",
            "perfecto", "efectivamente", "seguro",
        )
        private val SI_FRASE = listOf("eso es", "de acuerdo", "por supuesto", "asi es")
        private val NO = setOf("no", "negativo", "nunca", "tampoco", "incorrecto", "falso", "nope")
    }

    /** Respuesta a "¿vas a X o a Y?". [hipotesis] = candidatos del reconocedor, mejor primero. */
    fun matchChoice(hipotesis: List<String>, opciones: List<VoiceOption>): Answer {
        var mejor: Answer = Answer.Unknown
        var mejorScore = -1.0
        for (h in hipotesis) {
            val a = matchOne(h, opciones)
            when (a) {
                is Answer.Unknown -> {}
                is Answer.Choice -> {
                    if (a.score >= umbralSinConfirmar || a.via == Answer.Via.ORDINAL) return a
                    if (a.score > mejorScore) { mejor = a; mejorScore = a.score }
                }
                is Answer.Ambiguous -> if (mejorScore < 0) { mejor = a; mejorScore = 0.0 }
                else -> return a
            }
        }
        return mejor
    }

    fun matchChoice(texto: String, opciones: List<VoiceOption>) = matchChoice(listOf(texto), opciones)

    /** Respuesta sí/no a una confirmación. */
    fun matchConfirm(hipotesis: List<String>): Confirm {
        for (h in hipotesis) {
            val n = Texto.normalizar(h)
            val toks = n.split(' ').filter { it.isNotEmpty() }.toSet()
            val si = toks.any { it in SI } || SI_FRASE.any { n.contains(it) }
            val no = toks.any { it in NO }
            if (si && !no) return Confirm.YES
            if (no && !si) return Confirm.NO
        }
        return Confirm.UNKNOWN
    }

    fun matchConfirm(texto: String) = matchConfirm(listOf(texto))

    private fun matchOne(texto: String, opciones: List<VoiceOption>): Answer {
        val n = Texto.normalizar(texto)
        if (n.isEmpty() || opciones.isEmpty()) return Answer.Unknown
        val raw = n.split(' ').toSet()

        if (raw.any { it in REPETIR } || n.contains("otra vez") || n.contains("de nuevo") ||
            n.contains("que has dicho") || n.contains("que dices") || n == "como" || n == "que"
        ) return Answer.Repeat
        if (raw.any { it in CANCELAR }) return Answer.Cancel
        if (raw.any { it in NINGUNO } || n.contains("ni uno ni") || NINGUNO_FRASE.containsMatchIn(n) ||
            n in NINGUNO_EXACTO
        ) return Answer.None
        if (raw.any { it in setOf("ambos", "ambas", "todos", "todas") } || n.contains("los dos") || n.contains("las dos"))
            return Answer.All

        val nombre = matchNombre(n, opciones)
        if (nombre is Answer.Choice && nombre.score >= umbralSinConfirmar) return nombre

        // Ordinales
        val toks = n.split(' ')
        for (t in toks) {
            val idx = if (t in ULTIMO) opciones.size - 1 else ORDINALES[t]
            if (idx != null) {
                // "una"/"un" solo cuentan como ordinal si no hay otra cosa
                if (t == "una" && toks.size > 1) continue
                return if (idx in opciones.indices) Answer.Choice(idx, 1.0, Answer.Via.ORDINAL) else Answer.Unknown
            }
        }
        return nombre
    }

    private fun matchNombre(n: String, opciones: List<VoiceOption>): Answer {
        val nameToks = opciones.map { Texto.tokens(it.name).filter { t -> t !in STOP } }
        val comunes: Set<String> =
            if (opciones.size >= 2) nameToks.map { it.toSet() }.reduce { a, b -> a intersect b } else emptySet()

        var ans = n.split(' ').filter { it !in STOP }
        val ansSin = ans.filter { it !in comunes }
        if (ansSin.isNotEmpty()) ans = ansSin
        if (ans.isEmpty()) return Answer.Unknown

        val scores = opciones.map { op ->
            val candidatos = listOf(op.name) + op.aliases
            candidatos.maxOf { c -> scoreCandidato(ans, n, c, comunes) }
        }
        val orden = scores.indices.sortedByDescending { scores[it] }
        val top = orden[0]
        if (scores[top] < umbralAceptar) return Answer.Unknown
        val empatados = orden.filter { scores[top] - scores[it] < margen }
        if (empatados.size > 1) return Answer.Ambiguous(empatados.sorted())
        return Answer.Choice(top, scores[top], Answer.Via.NAME)
    }

    private fun scoreCandidato(ans: List<String>, ansNorm: String, cand: String, comunes: Set<String>): Double {
        var ct = Texto.tokens(cand).filter { it !in STOP }
        val sin = ct.filter { it !in comunes }
        if (sin.isNotEmpty()) ct = sin
        if (ct.isEmpty()) return 0.0

        val cf = ct.map(Texto::fonetica)
        fun sim(a: String, c: String): Double {
            if (a == c) return 1.0
            if (a.length < 4 || c.length < 4) return 0.0
            val s = Texto.jaroWinkler(a, c)
            return if (s >= 0.88) s else 0.0
        }
        val af = ans.map(Texto::fonetica)
        val ansCov = af.map { a -> cf.maxOf { c -> sim(a, c) } }.average()
        val optCov = cf.map { c -> af.maxOf { a -> sim(a, c) } }.average()
        val porTokens = ansCov * (0.75 + 0.25 * optCov)

        val a = af.joinToString(" ")
        val c = cf.joinToString(" ")
        val r = Texto.levenshteinRatio(a, c)
        val porCadena = if (r >= 0.85) r else 0.0
        return maxOf(porTokens, porCadena)
    }
}

/** Preparación de texto para TTS (pura). */
object TextoHablado {
    fun preparar(s: String): String = s
        .replace(Regex("(\\d+)\\s?km\\b"), "$1 kilómetros")
        .replace(Regex("(\\d+)\\s?m\\b"), "$1 metros")
        .replace("€", " euros")
        .replace(Regex("\\s+"), " ")
        .trim()
}
