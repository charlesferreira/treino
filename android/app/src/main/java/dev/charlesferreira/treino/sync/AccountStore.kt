package dev.charlesferreira.treino.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The connected account, as the Profile shows it. */
data class Account(val userId: String, val email: String, val displayName: String?, val lastSyncAt: Long?)

/**
 * Who is signed in and the server token. The token is encrypted with an AES key that lives in the
 * Android Keystore and never leaves it; only the ciphertext is in the app's preferences (and the
 * app has no cloud backup).
 */
class AccountStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val _account = MutableStateFlow(read())
    val account: StateFlow<Account?> = _account.asStateFlow()

    val token: String?
        get() = prefs.getString(KEY_TOKEN, null)?.let { runCatching { decrypt(it) }.getOrNull() }

    fun save(signedIn: SignedIn) {
        prefs.edit(commit = true) {
            putString(KEY_TOKEN, encrypt(signedIn.token))
            putString(KEY_ID, signedIn.user.id)
            putString(KEY_EMAIL, signedIn.user.email)
            putString(KEY_NAME, signedIn.user.displayName)
            remove(KEY_LAST_SYNC)
        }
        _account.value = read()
    }

    fun markSynced(at: Long) {
        prefs.edit { putLong(KEY_LAST_SYNC, at) }
        _account.value = read()
    }

    fun clear() {
        prefs.edit(commit = true) { clear() }
        _account.value = null
    }

    private fun read(): Account? {
        val id = prefs.getString(KEY_ID, null) ?: return null
        return Account(
            userId = id,
            email = prefs.getString(KEY_EMAIL, null).orEmpty(),
            displayName = prefs.getString(KEY_NAME, null),
            lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0L).takeIf { it > 0 },
        )
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(cipher.iv + sealed, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        }
        return String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "treino_server_token"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val KEY_TOKEN = "token"
        const val KEY_ID = "user_id"
        const val KEY_EMAIL = "email"
        const val KEY_NAME = "display_name"
        const val KEY_LAST_SYNC = "last_sync_at"
    }
}
