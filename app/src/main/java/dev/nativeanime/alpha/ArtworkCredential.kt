package dev.nativeanime.alpha

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ArtworkCredential(context: Context) {
    private val settings = context.getSharedPreferences("artwork_credentials", Context.MODE_PRIVATE)

    fun read(): String {
        val ciphertext = settings.getString("ciphertext", null) ?: return ""
        val nonce = settings.getString("nonce", null) ?: return ""
        return try {
            val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
            if (key == null) {
                clearStale()
                return ""
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(nonce, Base64.NO_WRAP)))
            cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)).decodeToString()
        } catch (_: GeneralSecurityException) {
            clearStale()
            ""
        } catch (_: IllegalArgumentException) {
            clearStale()
            ""
        }
    }

    fun scope(): String = settings.getString("scope", null)?.takeIf(::isValidScope) ?: "legacy"

    private fun clearStale() {
        settings.edit()
            .remove("ciphertext")
            .remove("nonce")
            .remove("scope")
            .commit()
    }

    fun save(value: String) {
        val editor = settings.edit()
        if (value.isBlank()) {
            check(editor.clear().commit())
            try {
                keyStore().deleteEntry(KEY_ALIAS)
            } catch (_: GeneralSecurityException) {
                // Best-effort keystore cleanup on clear.
            }
            return
        }
        val store = keyStore()
        val key = store.getKey(KEY_ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
                generateKey()
            }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(value.encodeToByteArray())
        check(
            editor.putString("scope", UUID.randomUUID().toString())
                .putString("nonce", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .commit(),
        )
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    internal companion object {
        const val KEY_ALIAS = "native_anime_tmdb"
        const val TRANSFORMATION = "AES/GCM/NoPadding"

        fun isValidScope(scope: String?): Boolean =
            !scope.isNullOrEmpty() &&
                scope.length <= 64 &&
                scope.all { it.isLetterOrDigit() || it == '-' }
    }
}
