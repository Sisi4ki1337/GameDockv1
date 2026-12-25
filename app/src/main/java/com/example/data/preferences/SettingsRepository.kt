package com.example.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gameDockDataStore by preferencesDataStore(name = "gamedock_prefs")

data class SavedWifiEndpoint(
    val ip: String = "",
    val port: String = "5555",
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val WIFI_IP = stringPreferencesKey("wifi_ip")
        val WIFI_PORT = stringPreferencesKey("wifi_port")
    }

    val wifiEndpointFlow: Flow<SavedWifiEndpoint> = context.gameDockDataStore.data.map { prefs ->
        SavedWifiEndpoint(
            ip = prefs[Keys.WIFI_IP] ?: "",
            port = prefs[Keys.WIFI_PORT]?.takeIf { it.isNotBlank() } ?: "5555",
        )
    }

    suspend fun saveWifiEndpoint(ip: String, port: String) {
        context.gameDockDataStore.edit { prefs ->
            prefs[Keys.WIFI_IP] = ip.trim()
            prefs[Keys.WIFI_PORT] = port.trim().ifEmpty { "5555" }
        }
    }
}
