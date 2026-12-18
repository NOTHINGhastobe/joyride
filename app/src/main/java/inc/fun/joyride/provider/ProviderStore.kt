package inc.`fun`.joyride.provider

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.Base64
import org.json.JSONArray
import java.security.Key
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores provider configurations and AndroidKeyStore-encrypted API keys.
 * API keys are stored in a separate SharedPreferences file and never included
 * in exported configurations or logs.
 */
class ProviderStore(context: Context) {
    private val configPrefs = context.getSharedPreferences("provider_config", Context.MODE_PRIVATE)
    private val secretPrefs = context.getSharedPreferences("provider_secrets", Context.MODE_PRIVATE)
    private val keyAlias = "joyride.provider.keys"

    val authMode: AuthMode
        get() = AuthMode.fromWire(configPrefs.getString("auth_mode", null))

    fun setAuthMode(mode: AuthMode) {
        configPrefs.edit().putString("auth_mode", mode.wire).apply()
    }

    val selectedProviderId: String?
        get() = configPrefs.getString("selected_provider_id", null)

    fun selectProvider(id: String) {
        configPrefs.edit().putString("selected_provider_id", id).apply()
    }

    fun listProviders(): List<ProviderConfig> {
        val raw = configPrefs.getString("providers", null)
        if (raw.isNullOrBlank()) return ProviderPresets.all
        val saved = runCatching { ProviderConfig.listFromJson(JSONArray(raw)) }.getOrDefault(emptyList())
        return if (saved.isEmpty()) ProviderPresets.all else saved
    }

    fun getProvider(id: String): ProviderConfig? =
        listProviders().firstOrNull { it.id == id }

    fun selectedProvider(): ProviderConfig? {
        val id = selectedProviderId ?: return listProviders().firstOrNull()
        return getProvider(id) ?: listProviders().firstOrNull()
    }

    fun saveProvider(config: ProviderConfig, apiKey: String? = null) {
        val current = listProviders().toMutableList()
        val index = current.indexOfFirst { it.id == config.id }
        if (index >= 0) current[index] = config else current.add(config)
        configPrefs.edit()
            .putString("providers", ProviderConfig.listToJson(current).toString())
            .apply()
        if (apiKey != null) {
            if (apiKey.isBlank()) removeApiKey(config.id) else storeApiKey(config.id, apiKey.trim())
        }
    }

    fun deleteProvider(id: String) {
        val updated = listProviders().filterNot { it.id == id }
        configPrefs.edit()
            .putString("providers", ProviderConfig.listToJson(updated).toString())
            .apply()
        if (selectedProviderId == id) {
            configPrefs.edit().remove("selected_provider_id").apply()
        }
        removeApiKey(id)
    }

    fun isReady(): Boolean {
        if (authMode != AuthMode.API_KEY) return false
        val provider = selectedProvider() ?: return false
        return provider.enabled &&
            provider.baseUrl.isNotBlank() &&
            provider.modelId.isNotBlank() &&
            !getApiKey(provider.id).isNullOrBlank()
    }

    fun exportConfigsWithoutSecrets(): String =
        ProviderConfig.listToJson(listProviders()).toString(2)

    fun getApiKey(providerId: String): String? {
        val encoded = secretPrefs.getString("key_$providerId", null) ?: return null
        return runCatching {
            val data = Base64.decode(encoded, Base64.DEFAULT)
            if (data.size <= 12) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, data, 0, 12))
            String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun storeApiKey(providerId: String, apiKey: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.iv + cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        secretPrefs.edit().putString("key_$providerId", encoded).apply()
    }

    private fun removeApiKey(providerId: String) {
        secretPrefs.edit().remove("key_$providerId").apply()
    }

    private fun getOrCreateKey(): Key {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(keyAlias, null) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(keyAlias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                    .setBlockModes(BLOCK_MODE_GCM)
                    .setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }
}
