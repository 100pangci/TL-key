package com.ywpc.tlkey.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import java.security.MessageDigest

private fun vehicleKey(id: String): String = MessageDigest.getInstance("SHA-256")
    .digest(id.toByteArray()).joinToString("") { "%02x".format(it) }

data class LastResult(private val target: String, val action: String, val summary: String) {
    fun forVehicle(id: String?): LastResult? = takeIf { id != null && target == vehicleKey(id) }
}

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/** 非敏感设置与诊断摘要。 */
class AppPreferences(private val context: Context) {

    private object Keys {
        val LAST_TARGET = stringPreferencesKey("last_target")
        val LAST_ACTION = stringPreferencesKey("last_action")
        val LAST_TRACE = stringPreferencesKey("last_trace")
    }

    suspend fun saveLastResult(vehicleId: String, action: String, traceSummary: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.LAST_TARGET] = vehicleKey(vehicleId)
            prefs[Keys.LAST_ACTION] = action
            prefs[Keys.LAST_TRACE] = traceSummary
        }
    }

    val lastResult = context.settingsDataStore.data.map { prefs ->
        val target = prefs[Keys.LAST_TARGET] ?: return@map null
        val action = prefs[Keys.LAST_ACTION] ?: return@map null
        val trace = prefs[Keys.LAST_TRACE] ?: return@map null
        LastResult(target, action, trace)
    }
}
