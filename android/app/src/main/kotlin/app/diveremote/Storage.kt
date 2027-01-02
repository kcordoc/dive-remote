package app.diveremote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** What this phone remembers. None of it is part of a backup. */
class Storage(context: Context) : Saved {
    private val settings = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secret = context.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    override var recent: List<String>
        get() = settings.getString("recent", null)?.let { decode<List<String>>(it) }.orEmpty()
        set(new) = settings.edit { putString("recent", Json.encodeToString(new)) }

    override var history: List<PastTask>
        get() = settings.getString("history", null)?.let { decode<List<PastTask>>(it) }.orEmpty()
        set(new) = settings.edit { putString("history", Json.encodeToString(new)) }

    var route: String?
        get() = settings.getString("route", null)
        set(new) = settings.edit { putString("route", new) }

    /** The model the user picked for new tasks. */
    var brain: String
        get() = settings.getString("brain", null) ?: "main"
        set(new) = settings.edit { putString("brain", new) }

    fun load(): Pairing? = try {
        secret.getString("pairing", null)?.let { decode<Pairing>(open(it)) }
    } catch (error: Exception) {
        // A key that's gone takes the pairing with it, so the user pairs again.
        Log.w("Storage", "Can't read the pairing: ${error.javaClass.simpleName}")
        null
    }

    override fun save(pairing: Pairing): Boolean = try {
        secret.edit().putString("pairing", seal(Json.encodeToString(pairing))).commit()
    } catch (error: Exception) {
        Log.w("Storage", "Can't save the pairing: ${error.javaClass.simpleName}")
        false
    }

    override fun erase() = secret.edit(commit = true) { clear() }

    private inline fun <reified Value> decode(text: String): Value? =
        try { Json.decodeFromString<Value>(text) } catch (_: SerializationException) { null }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    private fun open(sealed: String): String {
        val bytes = Base64.getDecoder().decode(sealed)
        if (bytes.size <= IV_SIZE) throw GeneralSecurityException("Too short")
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE)) }
        return String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE))
    }

    /** Made on first use. It never leaves the Keystore. */
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply { init(spec) }.generateKey()
    }

    private companion object {
        const val STORE = "AndroidKeyStore"
        const val ALIAS = "pairing"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
