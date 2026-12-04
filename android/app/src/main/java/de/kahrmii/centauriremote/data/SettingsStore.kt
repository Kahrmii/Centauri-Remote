package de.kahrmii.centauriremote.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class ServerSettings(val baseUrl: String, val token: String) {
    val isComplete: Boolean get() = baseUrl.isNotBlank() && token.isNotBlank()
}

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private val keyUrl = stringPreferencesKey("server_url")
    private val keyToken = stringPreferencesKey("token")

    val settings: Flow<ServerSettings> = context.dataStore.data.map {
        ServerSettings(it[keyUrl] ?: "", it[keyToken] ?: "")
    }

    suspend fun save(settings: ServerSettings) {
        context.dataStore.edit {
            it[keyUrl] = normalizeUrl(settings.baseUrl)
            it[keyToken] = settings.token.trim()
        }
    }

    companion object {
        /** "100.1.2.3:8790" → "http://100.1.2.3:8790" (ohne abschließenden Schrägstrich). */
        fun normalizeUrl(raw: String): String {
            var url = raw.trim().trimEnd('/')
            if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
            return url
        }
    }
}
