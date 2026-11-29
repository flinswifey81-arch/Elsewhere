package com.example.phone

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A local selector, not another provider connection. No key is stored here. */
class PulseModelSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("world_pulse_model", Context.MODE_PRIVATE)
    suspend fun getModel(): String? = withContext(Dispatchers.IO) { prefs.getString("model", null) }
    suspend fun saveModel(value: String) = withContext(Dispatchers.IO) {
        val id = value.trim()
        require(isValidModelId(id)) {
            "Choose a specific model in provider/model format, not Auto."
        }
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global.withMutation {
            replaceBackupModel(id)
        }
    }
    internal fun replaceBackupModel(id: String) {
        require(isValidModelId(id))
        val edit = prefs.edit()
        if (id.isEmpty()) edit.remove("model") else edit.putString("model", id)
        check(edit.commit()) { "Could not save the Pulse model." }
    }

    internal companion object {
        private val MODEL = Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._:-]+")
        fun isValidModelId(id: String): Boolean =
            id.isBlank() || (id.length <= 180 && MODEL.matches(id) && !id.equals("openrouter/auto", true))
    }
}
