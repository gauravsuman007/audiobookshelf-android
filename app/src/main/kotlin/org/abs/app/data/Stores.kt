package org.abs.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import org.abs.model.ServerConnection
import org.abs.model.Settings
import org.abs.network.AbsJson
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface Cipherer { fun encrypt(plain: String): String; fun decrypt(stored: String): String? }

/** AES-GCM with a key that never leaves the Android Keystore. */
class KeystoreCipher(private val alias: String = "abs-secrets") : Cipherer {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as SecretKey?)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    override fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }
    override fun decrypt(stored: String): String? = runCatching {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(c.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val flow: StateFlow<Settings> = state
    val value: Settings get() = state.value

    private fun load(): Settings {
        val stored = prefs.getString("json", null)?.let { runCatching { AbsJson.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings()
        return if (stored.deviceId.isNotEmpty()) stored else stored.copy(deviceId = UUID.randomUUID().toString()).also(::save)
    }
    private fun save(s: Settings) = prefs.edit().putString("json", AbsJson.encodeToString(Settings.serializer(), s)).apply()

    @Synchronized fun update(change: (Settings) -> Settings) {
        val next = change(state.value)
        save(next); state.value = next
    }
}

@Serializable data class Connections(val list: List<ServerConnection> = emptyList(), val activeId: String? = null) {
    val active: ServerConnection? get() = list.firstOrNull { it.id == activeId }
}

/** Server list, encrypted as a whole because it holds tokens and proxy secrets. */
class ConnectionStore(context: Context, private val cipher: Cipherer = KeystoreCipher()) {
    private val prefs = context.getSharedPreferences("servers", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(
        prefs.getString("data", null)?.let(cipher::decrypt)?.let { runCatching { AbsJson.decodeFromString<Connections>(it) }.getOrNull() } ?: Connections(),
    )
    val flow: StateFlow<Connections> = state
    val value: Connections get() = state.value

    @Synchronized private fun update(change: (Connections) -> Connections) {
        val next = change(state.value)
        prefs.edit().putString("data", cipher.encrypt(AbsJson.encodeToString(Connections.serializer(), next))).apply()
        state.value = next
    }

    /** Signing in again with the same server and user replaces the old entry. */
    fun upsert(c: ServerConnection, activate: Boolean = true) = update { all ->
        val rest = all.list.filterNot { it.id == c.id }
        Connections(rest + c, if (activate) c.id else all.activeId)
    }
    fun modify(id: String, change: (ServerConnection) -> ServerConnection) = update { all -> all.copy(list = all.list.map { if (it.id == id) change(it) else it }) }
    fun activate(id: String?) = update { it.copy(activeId = id) }
    fun remove(id: String) = update { all -> Connections(all.list.filterNot { it.id == id }, all.activeId.takeIf { it != id }) }
}
