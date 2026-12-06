package com.sebas.acompanante.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sebas.acompanante.R

/** Diseño v2 de Moda (GUIA-DISENO-v2.md): azul eléctrico + lima, Nunito. Colores desde res/values(-night)/colors.xml. */
object Pal {
    val lima @Composable get() = colorResource(R.color.color_lima)
    val limaTexto @Composable get() = colorResource(R.color.color_lima_texto)
    val ok @Composable get() = colorResource(R.color.color_ok)
    val aviso @Composable get() = colorResource(R.color.color_aviso)
    val suave @Composable get() = colorResource(R.color.color_texto_suave)
    val borde @Composable get() = colorResource(R.color.color_borde)
    val sup2 @Composable get() = colorResource(R.color.color_superficie_2)
}

val Nunito = FontFamily(
    Font(R.font.nunito_regular, FontWeight.Normal),
    Font(R.font.nunito_semibold, FontWeight.SemiBold),
    Font(R.font.nunito_bold, FontWeight.Bold),
    Font(R.font.nunito_extrabold, FontWeight.ExtraBold),
)

private fun TextStyle.n(size: Int, lh: Int, w: FontWeight, tracking: Double = 0.0) =
    copy(fontFamily = Nunito, fontSize = size.sp, lineHeight = lh.sp, fontWeight = w, letterSpacing = tracking.sp)

/** Escala tipográfica de la guía §3.2 (títulos 800, etiquetas 700-800). */
val TipografiaNunito: Typography = Typography().let { t ->
    t.copy(
        displayLarge = t.displayLarge.n(57, 64, FontWeight.ExtraBold, -0.25),
        displayMedium = t.displayMedium.n(45, 52, FontWeight.ExtraBold),
        displaySmall = t.displaySmall.n(36, 44, FontWeight.ExtraBold),
        headlineLarge = t.headlineLarge.n(32, 40, FontWeight.ExtraBold, -0.5),
        headlineMedium = t.headlineMedium.n(28, 36, FontWeight.ExtraBold),
        headlineSmall = t.headlineSmall.n(24, 32, FontWeight.ExtraBold),
        titleLarge = t.titleLarge.n(22, 28, FontWeight.ExtraBold, -0.5),
        titleMedium = t.titleMedium.n(16, 24, FontWeight.Bold),
        titleSmall = t.titleSmall.n(14, 20, FontWeight.Bold, 0.1),
        bodyLarge = t.bodyLarge.n(16, 24, FontWeight.Normal, 0.15),
        bodyMedium = t.bodyMedium.n(14, 20, FontWeight.Normal, 0.25),
        bodySmall = t.bodySmall.n(12, 16, FontWeight.Normal, 0.4),
        labelLarge = t.labelLarge.n(14, 20, FontWeight.Bold, 0.1),
        labelMedium = t.labelMedium.n(12, 16, FontWeight.ExtraBold, 0.5),
        labelSmall = t.labelSmall.n(11, 16, FontWeight.ExtraBold, 0.5),
    )
}

/** Los 8 acentos del selector de color de botones (guía §2) + uno libre (tono elegido, con contraste comprobado). */
enum class Acento(val id: String, val nombre: String) {
    AZUL("azul", "Azul eléctrico"), LIMA("lima", "Lima"), CIAN("cian", "Cian"), VIOLETA("violeta", "Violeta"),
    CORAL("coral", "Coral"), ESMERALDA("esmeralda", "Esmeralda"), AMBAR("ambar", "Ámbar"), FUCSIA("fucsia", "Fucsia"),
    LIBRE("libre", "Personalizado");
    companion object { fun de(id: String) = entries.firstOrNull { it.id == id } ?: AZUL }
}

enum class ModoTema(val id: String, val nombre: String) {
    SISTEMA("sistema", "Según el sistema"), CLARO("claro", "Claro"), OSCURO("oscuro", "Oscuro");
    companion object { fun de(id: String) = entries.firstOrNull { it.id == id } ?: CLARO }   // por defecto: claro (guía §1)
}

/** Preferencias de aspecto (no sensibles) observables por la UI. */
object Aspecto {
    val modo = mutableStateOf(ModoTema.CLARO)
    val acento = mutableStateOf(Acento.AZUL)
    /** Tono (0–360°) del color libre. */
    val tono = mutableFloatStateOf(210f)
    fun cargar(c: android.content.Context) {
        val p = c.getSharedPreferences("ajustes", android.content.Context.MODE_PRIVATE)
        modo.value = ModoTema.de(p.getString("tema", "claro") ?: "claro")
        acento.value = Acento.de(p.getString("acento", "azul") ?: "azul")
        tono.floatValue = p.getFloat("tono", 210f)
    }
    fun guardar(c: android.content.Context, m: ModoTema = modo.value, a: Acento = acento.value, t: Float = tono.floatValue) {
        modo.value = m; acento.value = a; tono.floatValue = t
        c.getSharedPreferences("ajustes", android.content.Context.MODE_PRIVATE).edit()
            .putString("tema", m.id).putString("acento", a.id).putFloat("tono", t).apply()
    }
}

@Composable
fun colorAcento(a: Acento, oscuro: Boolean = esOscuro()): Pair<Color, Color> = when (a) {
    Acento.LIBRE -> com.sebas.acompanante.logic.Colores.acentoLibre(Aspecto.tono.floatValue, oscuro).let { (x, y) -> Color(x) to Color(y) }
    Acento.AZUL -> colorResource(R.color.acento_azul) to colorResource(R.color.acento_azul_on)
    Acento.LIMA -> colorResource(R.color.acento_lima) to colorResource(R.color.acento_lima_on)
    Acento.CIAN -> colorResource(R.color.acento_cian) to colorResource(R.color.acento_cian_on)
    Acento.VIOLETA -> colorResource(R.color.acento_violeta) to colorResource(R.color.acento_violeta_on)
    Acento.CORAL -> colorResource(R.color.acento_coral) to colorResource(R.color.acento_coral_on)
    Acento.ESMERALDA -> colorResource(R.color.acento_esmeralda) to colorResource(R.color.acento_esmeralda_on)
    Acento.AMBAR -> colorResource(R.color.acento_ambar) to colorResource(R.color.acento_ambar_on)
    Acento.FUCSIA -> colorResource(R.color.acento_fucsia) to colorResource(R.color.acento_fucsia_on)
}

@Composable
private fun esquemaBase(oscuro: Boolean): ColorScheme {
    @Composable fun c(id: Int) = colorResource(id)
    return if (oscuro) darkColorScheme(
        primary = c(R.color.md_theme_primary), onPrimary = c(R.color.md_theme_onPrimary),
        primaryContainer = c(R.color.md_theme_primaryContainer), onPrimaryContainer = c(R.color.md_theme_onPrimaryContainer),
        secondary = c(R.color.md_theme_secondary), onSecondary = c(R.color.md_theme_onSecondary),
        secondaryContainer = c(R.color.md_theme_secondaryContainer), onSecondaryContainer = c(R.color.md_theme_onSecondaryContainer),
        tertiary = c(R.color.md_theme_tertiary), onTertiary = c(R.color.md_theme_onTertiary),
        tertiaryContainer = c(R.color.md_theme_tertiaryContainer), onTertiaryContainer = c(R.color.md_theme_onTertiaryContainer),
        error = c(R.color.md_theme_error), onError = c(R.color.md_theme_onError),
        errorContainer = c(R.color.md_theme_errorContainer), onErrorContainer = c(R.color.md_theme_onErrorContainer),
        background = c(R.color.md_theme_background), onBackground = c(R.color.md_theme_onBackground),
        surface = c(R.color.md_theme_surface), onSurface = c(R.color.md_theme_onSurface),
        surfaceVariant = c(R.color.md_theme_surfaceVariant), onSurfaceVariant = c(R.color.md_theme_onSurfaceVariant),
        surfaceDim = c(R.color.md_theme_surfaceDim), surfaceBright = c(R.color.md_theme_surfaceBright),
        surfaceContainerLowest = c(R.color.md_theme_surfaceContainerLowest), surfaceContainerLow = c(R.color.md_theme_surfaceContainerLow),
        surfaceContainer = c(R.color.md_theme_surfaceContainer), surfaceContainerHigh = c(R.color.md_theme_surfaceContainerHigh),
        surfaceContainerHighest = c(R.color.md_theme_surfaceContainerHighest),
        outline = c(R.color.md_theme_outline), outlineVariant = c(R.color.md_theme_outlineVariant),
        inverseSurface = c(R.color.md_theme_inverseSurface), inverseOnSurface = c(R.color.md_theme_inverseOnSurface),
        inversePrimary = c(R.color.md_theme_inversePrimary), surfaceTint = c(R.color.md_theme_surfaceTint),
    ) else lightColorScheme(
        primary = c(R.color.md_theme_primary), onPrimary = c(R.color.md_theme_onPrimary),
        primaryContainer = c(R.color.md_theme_primaryContainer), onPrimaryContainer = c(R.color.md_theme_onPrimaryContainer),
        secondary = c(R.color.md_theme_secondary), onSecondary = c(R.color.md_theme_onSecondary),
        secondaryContainer = c(R.color.md_theme_secondaryContainer), onSecondaryContainer = c(R.color.md_theme_onSecondaryContainer),
        tertiary = c(R.color.md_theme_tertiary), onTertiary = c(R.color.md_theme_onTertiary),
        tertiaryContainer = c(R.color.md_theme_tertiaryContainer), onTertiaryContainer = c(R.color.md_theme_onTertiaryContainer),
        error = c(R.color.md_theme_error), onError = c(R.color.md_theme_onError),
        errorContainer = c(R.color.md_theme_errorContainer), onErrorContainer = c(R.color.md_theme_onErrorContainer),
        background = c(R.color.md_theme_background), onBackground = c(R.color.md_theme_onBackground),
        surface = c(R.color.md_theme_surface), onSurface = c(R.color.md_theme_onSurface),
        surfaceVariant = c(R.color.md_theme_surfaceVariant), onSurfaceVariant = c(R.color.md_theme_onSurfaceVariant),
        surfaceDim = c(R.color.md_theme_surfaceDim), surfaceBright = c(R.color.md_theme_surfaceBright),
        surfaceContainerLowest = c(R.color.md_theme_surfaceContainerLowest), surfaceContainerLow = c(R.color.md_theme_surfaceContainerLow),
        surfaceContainer = c(R.color.md_theme_surfaceContainer), surfaceContainerHigh = c(R.color.md_theme_surfaceContainerHigh),
        surfaceContainerHighest = c(R.color.md_theme_surfaceContainerHighest),
        outline = c(R.color.md_theme_outline), outlineVariant = c(R.color.md_theme_outlineVariant),
        inverseSurface = c(R.color.md_theme_inverseSurface), inverseOnSurface = c(R.color.md_theme_inverseOnSurface),
        inversePrimary = c(R.color.md_theme_inversePrimary), surfaceTint = c(R.color.md_theme_surfaceTint),
    )
}

val FormasV2 = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun esOscuro(): Boolean = when (Aspecto.modo.value) { ModoTema.CLARO -> false; ModoTema.OSCURO -> true; ModoTema.SISTEMA -> isSystemInDarkTheme() }

/** Contexto que solo cambia los recursos (values ↔ values-night) y conserva la cadena hasta la Activity (BiometricPrompt la necesita). */
private class ContextoTema(base: android.content.Context, private val res: android.content.res.Resources) : android.content.ContextWrapper(base) {
    override fun getResources(): android.content.res.Resources = res
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val oscuro = esOscuro()
    // El tema elegido en la app manda sobre el del sistema: los colores de res/values-night se cargan aunque el móvil esté en claro (y al revés).
    val base = androidx.compose.ui.platform.LocalContext.current
    val confBase = androidx.compose.ui.platform.LocalConfiguration.current
    val conf = remember(confBase, oscuro) {
        android.content.res.Configuration(confBase).apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (oscuro) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
        }
    }
    val ctx = remember(base, conf) { ContextoTema(base, base.createConfigurationContext(conf).resources) }
    CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides ctx, androidx.compose.ui.platform.LocalConfiguration provides conf) {
        val (ac, onAc) = colorAcento(Aspecto.acento.value, oscuro)
        // El acento elegido sustituye primary/onPrimary (guía §2). El lima sigue siendo terciario.
        val cs = esquemaBase(oscuro).copy(primary = ac, onPrimary = onAc, surfaceTint = ac)
        MaterialTheme(colorScheme = cs, typography = TipografiaNunito, shapes = FormasV2, content = content)
    }
}
