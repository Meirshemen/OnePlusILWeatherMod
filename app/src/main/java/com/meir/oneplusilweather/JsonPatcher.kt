package com.meir.oneplusilweather

import org.json.JSONArray
import org.json.JSONObject

object JsonPatcher {

    private val CURRENT_TEMP_KEYS = setOf(
        "temp", "temperature", "currentTemp", "curTemp", "nowTemp", "tmp", "feelsLike", "realFeel"
    )
    private val MAX_TEMP_KEYS = setOf(
        "high", "maxTemp", "tempMax", "temperatureMax", "highTemp", "maxTemperature", "dayTemp"
    )
    private val MIN_TEMP_KEYS = setOf(
        "low", "minTemp", "tempMin", "temperatureMin", "lowTemp", "minTemperature", "nightTemp"
    )

    /** Patches weather JSON responses in-place with IMS values while keeping original schema intact */
    fun patchWeatherJson(originalJson: String, ims: ImsForecast): String? {
        val trimmed = originalJson.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null

        return try {
            if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val changed = patchObject(obj, ims, 0)
                if (changed) obj.toString() else null
            } else {
                val arr = JSONArray(trimmed)
                val changed = patchArray(arr, ims, 0)
                if (changed) arr.toString() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun patchObject(obj: JSONObject, ims: ImsForecast, dayIndex: Int): Boolean {
        var changed = false
        val today = ims.daily.getOrNull(dayIndex) ?: ims.daily.firstOrNull()
        val keys = obj.keys().asSequence().toList()

        for (key in keys) {
            val value = obj.opt(key) ?: continue
            when (value) {
                is JSONObject -> {
                    if (patchObject(value, ims, dayIndex)) changed = true
                }
                is JSONArray -> {
                    if (patchArray(value, ims, dayIndex)) changed = true
                }
                is Number, is String -> {
                    val isNumeric = value is Number || (value is String && value.toDoubleOrNull() != null)
                    if (!isNumeric) continue

                    val replacement: Int? = when {
                        key in CURRENT_TEMP_KEYS -> ims.currentTemp
                        key in MAX_TEMP_KEYS -> today?.maxTemp
                        key in MIN_TEMP_KEYS -> today?.minTemp
                        else -> null
                    }

                    if (replacement != null) {
                        if (value is String) {
                            obj.put(key, replacement.toString())
                        } else {
                            obj.put(key, replacement)
                        }
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun patchArray(arr: JSONArray, ims: ImsForecast, startDayIndex: Int): Boolean {
        var changed = false
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            if (item is JSONObject) {
                val idx = if (i < ims.daily.size) i else startDayIndex
                if (patchObject(item, ims, idx)) changed = true
            }
        }
        return changed
    }
}
