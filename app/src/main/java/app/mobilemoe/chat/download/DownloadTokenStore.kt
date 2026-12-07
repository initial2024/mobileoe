package app.mobilemoe.chat.download

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Optional, device-bound storage for a user-provided Hugging Face read token. */
internal class DownloadTokenStore(context: Context) {
    private val prefs = context.getSharedPreferences("download_auth", Context.MODE_PRIVATE)

    fun load(): String? {
        val saved = prefs.getString(PREF, null) ?: return null
        val sealed = Base64.decode(saved, Base64.NO_WRAP)
        require(sealed.size > IV_BYTES + TAG_BYTES)
        val store = keyStore()
        val key = store.getKey(ALIAS, null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES).decodeToString()
    }

    fun save(token: String): Boolean {
        val store = keyStore()
        val key = store.getKey(ALIAS, null) as? SecretKey ?: newKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == IV_BYTES)
        val sealed = cipher.iv + cipher.doFinal(token.encodeToByteArray())
        return prefs.edit().putString(PREF, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    fun clear(): Boolean = prefs.edit().remove(PREF).commit()

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun newKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
        const val ALIAS = "mobilemoe_huggingface_token_v1"
        const val PREF = "sealed_token_v1"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}
