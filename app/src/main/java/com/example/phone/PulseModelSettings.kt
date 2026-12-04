package com.example.phone

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A local selector, not another provider connection. No key is stored here. */
class PulseModelSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("world_pulse_model", Context.MODE_PRIVATE)
    data class Controls(val modelId: String = "", val endpoint: String? = null, val locked: Boolean = false,
                        val maxPosts: Int = 4, val maxTokens: Int = 1600, val temperature: Float = 0.6f) {
        init {
            require(isValidModelId(modelId)) { "Choose a specific provider/model, not Auto." }
            require(endpoint == null || (ENDPOINT.matches(endpoint) && !endpoint.startsWith("sk-or-v1-", ignoreCase = true))) {
                "Enter a valid provider endpoint."
            }
            require(!locked || endpoint != null) { "Choose a provider endpoint before locking routing." }
            require(maxPosts in 1..8 && maxTokens in 256..4096 && temperature in 0f..2f) {
                "Choose 1–8 posts, 256–4096 reply tokens, and temperature 0–2."
            }
        }

        internal fun backupOptions(): JSONObject = JSONObject().put("endpoint", endpoint ?: JSONObject.NULL)
            .put("locked", locked).put("maxPosts", maxPosts).put("maxTokens", maxTokens)
            .put("temperature", temperature.toDouble())
    }
    suspend fun getControls(): Controls = withContext(Dispatchers.IO) {
        val endpoint = prefs.getString("endpoint", null)
        Controls(prefs.getString("model", "").orEmpty(), endpoint, prefs.getBoolean("locked", false) && endpoint != null,
            prefs.getInt("maxPosts", 4), prefs.getInt("maxTokens", 1600), prefs.getFloat("temperature", 0.6f))
    }
    suspend fun saveControls(controls: Controls) = withContext(Dispatchers.IO) {
        com.example.domain.repository.AppDataMaintenanceCoordinator.Global.withMutation {
            replaceBackupControls(controls)
        }
    }

    internal fun replaceBackupControls(controls: Controls) {
        val edit = prefs.edit().putInt("maxPosts", controls.maxPosts).putInt("maxTokens", controls.maxTokens)
            .putFloat("temperature", controls.temperature).putBoolean("locked", controls.locked)
        if (controls.modelId.isBlank()) edit.remove("model") else edit.putString("model", controls.modelId.trim())
        if (controls.endpoint == null) edit.remove("endpoint") else edit.putString("endpoint", controls.endpoint)
        check(edit.commit()) { "Could not save the Pulse controls." }
    }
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
    private fun replaceBackupModel(id: String) {
        require(isValidModelId(id))
        val edit = prefs.edit()
        if (id != prefs.getString("model", null)) edit.remove("endpoint").remove("locked")
        if (id.isEmpty()) edit.remove("model") else edit.putString("model", id)
        check(edit.commit()) { "Could not save the Pulse model." }
    }

    internal companion object {
        private val ENDPOINT = Regex("[A-Za-z0-9][A-Za-z0-9._:/-]{0,119}")
        private val MODEL = Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._:-]+")
        fun readBackupControls(modelId: String?, options: JSONObject?): Controls {
            if (options == null) return Controls(modelId.orEmpty())
            require(options.keys().asSequence().toSet() == setOf("endpoint", "locked", "maxPosts", "maxTokens", "temperature")) {
                "Invalid saved Pulse controls."
            }
            val temperature = options.get("temperature") as? Number ?: error("Invalid Pulse temperature.")
            return Controls(modelId.orEmpty(), if (options.isNull("endpoint")) null else options.get("endpoint") as String,
                options.get("locked") as Boolean, options.get("maxPosts") as Int, options.get("maxTokens") as Int,
                temperature.toFloat())
        }

        fun isValidModelId(id: String): Boolean =
            id.isBlank() || (id.length <= 180 && MODEL.matches(id) && !id.equals("openrouter/auto", true))
    }
}
