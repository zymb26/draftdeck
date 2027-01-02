package io.github.zymb26.draftdeck

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import io.github.zymb26.draftdeck.ai.GroqSttProvider
import io.github.zymb26.draftdeck.data.SpikeKeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class DraftDeckApplication : Application() {

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val prefsDataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.create(
            scope = appScope,
            produceFile = { applicationContext.preferencesDataStoreFile("app_prefs") },
        )
    }

    val spikeKeyStore: SpikeKeyStore by lazy {
        SpikeKeyStore(prefsDataStore)
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    val groqSttProvider: GroqSttProvider by lazy {
        GroqSttProvider(
            okHttpClient = okHttpClient,
            apiKeyProvider = { spikeKeyStore.getGroqApiKey() },
        )
    }
}
