package com.example.scanner.data.source

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How the app talks to the ERP.
 *
 * - [DIRECT_DB]: legacy path, JDBC straight to the SQL Server (credentials from BuildConfig).
 * - [API]: the online ERP (`api/scanner`), authenticated with a per-tenant device key.
 */
enum class ConnectionMode { DIRECT_DB, API }

data class ConnectionConfig(
    val mode: ConnectionMode = ConnectionMode.DIRECT_DB,
    val apiBaseUrl: String = "",
    val deviceKey: String = ""
) {
    val isApiConfigured: Boolean get() = apiBaseUrl.isNotBlank() && deviceKey.isNotBlank()
}

/**
 * Persists the connection choice on the device, so a scanner can be switched
 * between the legacy database path and the ERP API without a new APK.
 * Defaults to [ConnectionMode.DIRECT_DB] - nothing changes until someone switches.
 */
@Singleton
class ConnectionSettings @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("erp_connection", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(load())
    val config: StateFlow<ConnectionConfig> = _config.asStateFlow()

    val current: ConnectionConfig get() = _config.value

    fun save(config: ConnectionConfig) {
        val cleaned = config.copy(
            apiBaseUrl = config.apiBaseUrl.trim().trimEnd('/'),
            deviceKey = config.deviceKey.trim()
        )
        prefs.edit {
            putString(KEY_MODE, cleaned.mode.name)
            putString(KEY_URL, cleaned.apiBaseUrl)
            putString(KEY_DEVICE_KEY, cleaned.deviceKey)
        }
        _config.value = cleaned
    }

    private fun load(): ConnectionConfig = ConnectionConfig(
        mode = prefs.getString(KEY_MODE, null)
            ?.let { runCatching { ConnectionMode.valueOf(it) }.getOrNull() }
            ?: ConnectionMode.DIRECT_DB,
        apiBaseUrl = prefs.getString(KEY_URL, "") ?: "",
        deviceKey = prefs.getString(KEY_DEVICE_KEY, "") ?: ""
    )

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_URL = "api_base_url"
        const val KEY_DEVICE_KEY = "device_key"
    }
}
