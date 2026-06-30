package com.kai.esphome.feature.voice

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Effective room reported on every /ambient_speech POST. Process-wide
 * singleton so the pipelines and the HA state importer share one value.
 *
 * Priority (highest wins):
 *   1. Settings override (`DeviceConfig.room`)
 *   2. HA-pushed area (via [[HaAreaStateImporter]])
 *   3. Last-known cached value (SharedPreferences)
 *   4. "" — voice-hub falls back to legacy transcript-keyed coalesce.
 */
object RoomState {

    private const val tag = "RoomState"
    private const val PREF_FILE = "kai_voice"
    private const val KEY_HA_CACHE = "ha_room_cache"

    private var override: String = ""
    private var haPushed: String = ""
    private var cached: String = ""
    private var prefs: android.content.SharedPreferences? = null

    private val _flow = MutableStateFlow("")
    val flow: StateFlow<String> = _flow

    /** Current effective room (override > HA > cache > ""). Read at POST time. */
    val value: String get() = _flow.value

    /** One-time init from EspHomeService. Loads the cached HA value off disk. */
    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        cached = prefs?.getString(KEY_HA_CACHE, "") ?: ""
        recompute("init")
    }

    /** From DeviceConfig.room — explicit Settings override. Empty = clear. */
    fun setOverride(value: String) {
        val trimmed = value.trim()
        if (trimmed == override) return
        override = trimmed
        recompute("override")
    }

    /** From HaAreaStateImporter on a /HomeAssistantStateResponse push. */
    fun setFromHa(value: String) {
        val trimmed = value.trim()
        if (trimmed == haPushed) return
        haPushed = trimmed
        if (trimmed.isNotEmpty()) {
            prefs?.edit()?.putString(KEY_HA_CACHE, trimmed)?.apply()
            cached = trimmed
        }
        recompute("ha")
    }

    private fun recompute(reason: String) {
        val next = when {
            override.isNotEmpty() -> override
            haPushed.isNotEmpty() -> haPushed
            cached.isNotEmpty() -> cached
            else -> ""
        }
        val normalized = normalize(next)
        if (normalized != _flow.value) {
            Log.i(tag, "room → '$normalized' (reason=$reason, override='$override', ha='$haPushed', cache='$cached')")
            _flow.value = normalized
        }
    }

    /** "Master bedroom" → "master_bedroom". `none`/`null` → "" (treated as unknown). */
    private fun normalize(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty() || s.equals("None", true) || s.equals("null", true)) return ""
        return s.lowercase()
            .replace(Regex("[\\s-]+"), "_")
            .replace(Regex("[^a-z0-9_]"), "")
    }
}
