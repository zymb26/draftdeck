package io.github.zymb26.draftdeck.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Temporary Phase 04 key store backed by app-private Preferences DataStore.
 * Replaced by Tink-encrypted SecretVaultStore in Phase 06 (which also deletes spike_groq_api_key).
 * Never logs stored API keys.
 */
class SpikeKeyStore(
    private val prefsDataStore: DataStore<Preferences>,
) {
    private val groqApiKeyPref = stringPreferencesKey("spike_groq_api_key")

    val groqApiKeyFlow: Flow<String> = prefsDataStore.data.map { prefs ->
        prefs[groqApiKeyPref]?.trim().orEmpty()
    }

    suspend fun getGroqApiKey(): String = groqApiKeyFlow.first()

    suspend fun setGroqApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        prefsDataStore.edit { prefs ->
            if (cleaned.isEmpty()) {
                prefs.remove(groqApiKeyPref)
            } else {
                prefs[groqApiKeyPref] = cleaned
            }
        }
    }

    suspend fun clearGroqApiKey() {
        prefsDataStore.edit { prefs ->
            prefs.remove(groqApiKeyPref)
        }
    }

    companion object {
        fun maskKey(key: String): String {
            val trimmed = key.trim()
            if (trimmed.isEmpty()) return "NOT SET"
            val suffix = if (trimmed.length >= 4) trimmed.takeLast(4) else trimmed
            return "SET (••••$suffix)"
        }
    }
}
