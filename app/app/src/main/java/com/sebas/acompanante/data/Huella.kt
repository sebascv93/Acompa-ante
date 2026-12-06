package com.sebas.acompanante.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Acceso con huella (BiometricPrompt, solo biometría de clase fuerte) atado a una clave del Android Keystore que exige
 * autenticación en cada uso y se invalida si se añade otra huella. Si alguien registra una huella nueva en el móvil,
 * la clave deja de valer y hay que entrar con contraseña y volver a activar la huella.
 */
object Huella {
    private const val ALIAS = "acompanante_huella_v1"

    fun disponible(c: Context): Boolean =
        BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** Hay hardware pero no hay ninguna huella registrada. */
    fun sinHuellas(c: Context): Boolean =
        BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED

    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun clave(): SecretKey {
        (ks().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(b.build()) }.generateKey()
    }

    fun borrarClave() { runCatching { ks().deleteEntry(ALIAS) } }

    private fun cifrador(): Cipher? {
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        return try { ci.init(Cipher.ENCRYPT_MODE, clave()); ci }
        catch (e: KeyPermanentlyInvalidatedException) { borrarClave(); null }
    }

    sealed class Resultado { object Ok : Resultado(); object Cancelado : Resultado(); object UsarContrasena : Resultado(); data class Error(val msg: String) : Resultado() }

    /** Pide la huella. Solo da Ok si el Keystore aceptó la autenticación (la operación criptográfica funciona). */
    fun pedir(a: FragmentActivity, titulo: String, subtitulo: String, fin: (Resultado) -> Unit) {
        val ci = runCatching { cifrador() }.getOrNull()
        if (ci == null) { fin(Resultado.Error("La huella ha cambiado en este móvil. Entra con tu contraseña y vuelve a activarla.")); return }
        val p = BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                val ok = runCatching { r.cryptoObject?.cipher?.doFinal(ByteArray(16)) != null }.getOrDefault(false)
                fin(if (ok) Resultado.Ok else Resultado.Error("No se ha podido comprobar la huella."))
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                fin(when (code) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> Resultado.UsarContrasena
                    BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> Resultado.Cancelado
                    else -> Resultado.Error(msg.toString())
                })
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(titulo).setSubtitle(subtitulo)
            .setNegativeButtonText("Usar contraseña").setAllowedAuthenticators(BIOMETRIC_STRONG).setConfirmationRequired(false).build()
        p.authenticate(info, BiometricPrompt.CryptoObject(ci))
    }
}
