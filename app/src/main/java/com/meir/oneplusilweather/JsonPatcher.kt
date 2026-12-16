package com.meir.oneplusilweather

import org.json.JSONArray
import org.json.JSONObject

data class JsonLocationInfo(
    val lat: Double? = null,
    val lon: Double? = null,
    val cityNames: List<String> = emptyList(),
    val countryCode: String? = null,
    val locationIds: List<String> = emptyList()
)

object JsonPatcher {

    private enum class Section { ROOT, CURRENT, HOURLY, DAILY, DAY_PART, NIGHT_PART }

    private val CURRENT_TEMP_KEYS = setOf(
        "temp", "temperature", "currentTemp", "curTemp", "nowTemp", "tmp",
        "feelsLike", "realFeel", "currentTemperature", "tem", "currTemp",
        "realtimeTemp", "tempC", "temperatureC", "current_temp", "real_feel",
        "feelTemp", "bodyTemp", "sensoryTemp"
    )
    private val MAX_TEMP_KEYS = setOf(
        "high", "maxTemp", "tempMax", "temperatureMax", "highTemp",
        "maxTemperature", "dayTemp", "temMax", "maxTem", "highestTemp",
        "tempHigh", "dayTemperature", "max_temp", "high_temp", "temp_max",
        "highTemperature"
    )
    private val MIN_TEMP_KEYS = setOf(
        "low", "minTemp", "tempMin", "temperatureMin", "lowTemp",
        "minTemperature", "nightTemp", "temMin", "minTem", "lowestTemp",
        "tempLow", "nightTemperature", "min_temp", "low_temp", "temp_min",
        "lowTemperature"
    )

    private val LAT_KEYS = setOf("lat", "latitude", "locationlat", "citylat")
    private val LON_KEYS = setOf("lon", "lng", "longitude", "locationlon", "locationlng", "citylon")
    private val CITY_NAME_KEYS = setOf(
        "cityname", "city", "citynameen", "citylocalname", "localizedname",
        "englishname", "locationname", "areaname", "districtname", "town", "name"
    )
    private val COUNTRY_KEYS = setOf("countrycode", "country", "iso2", "countryid", "countryname")
    private val LOCATION_ID_KEYS = setOf(
        "cityid", "locationkey", "locationid", "areaid", "areacode", "citycode", "citykey", "locid"
    )

    fun extractLocationInfo(jsonStr: String): JsonLocationInfo {
        val trimmed = jsonStr.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return JsonLocationInfo()
        return try {
            var foundLat: Double? = null
            var foundLon: Double? = null
            var foundCountry: String? = null
            val names = LinkedHashSet<String>()
            val ids = LinkedHashSet<String>()

            fun scanObj(obj: JSONObject, depth: Int) {
                if (depth > 5) return
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.opt(k) ?: continue
                    val lower = k.lowercase()
                    when (v) {
                        is JSONObject -> scanObj(v, depth + 1)
                        is JSONArray -> {
                            val limit = if (v.length() > 3) 3 else v.length()
                            for (i in 0 until limit) {
                                val item = v.opt(i)
                                if (item is JSONObject) scanObj(item, depth + 1)
                            }
                        }
                        is Number -> {
                            val num = v.toDouble()
                            if (foundLat == null && lower in LAT_KEYS && num in -90.0..90.0 && num != 0.0) {
                                foundLat = num
                            } else if (foundLon == null && lower in LON_KEYS && num in -180.0..180.0 && num != 0.0) {
                                foundLon = num
                            } else if (lower in LOCATION_ID_KEYS) {
                                val idStr = v.toString()
                                if (idStr.length in 3..40) ids.add(idStr)
                            }
                        }
                        is String -> {
                            val s = v.trim()
                            if (s.isEmpty()) continue
                            if (depth <= 2 && ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]")))) {
                                runCatching {
                                    if (s.startsWith("{")) scanObj(JSONObject(s), depth + 1)
                                }
                                continue
                            }
                            val num = s.toDoubleOrNull()
                            if (num != null && (lower in LAT_KEYS || lower in LON_KEYS)) {
                                if (foundLat == null && lower in LAT_KEYS && num in -90.0..90.0 && num != 0.0) {
                                    foundLat = num
                                } else if (foundLon == null && lower in LON_KEYS && num in -180.0..180.0 && num != 0.0) {
                                    foundLon = num
                                }
                            } else if (lower in LOCATION_ID_KEYS && s.length in 3..48) {
                                ids.add(s)
                            } else if (lower in CITY_NAME_KEYS && s.length in 2..40 && num == null) {
                                names.add(s)
                            } else if (foundCountry == null && lower in COUNTRY_KEYS && s.length in 2..20 && num == null) {
                                foundCountry = s
                            }
                        }
                    }
                }
            }

            if (trimmed.startsWith("{")) {
                scanObj(JSONObject(trimmed), 0)
            } else {
                val arr = JSONArray(trimmed)
                if (arr.length() > 0 && arr.opt(0) is JSONObject) {
                    scanObj(arr.getJSONObject(0), 0)
                }
            }
            JsonLocationInfo(foundLat, foundLon, names.toList(), foundCountry, ids.toList())
        } catch (_: Exception) {
            JsonLocationInfo()
        }
    }

    /** Extracts multiple city entries from /location/ search or lookup JSON responses */
    fun extractAllLocationEntries(jsonStr: String): List<JsonLocationInfo> {
        val trimmed = jsonStr.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return emptyList()
        val results = mutableListOf<JsonLocationInfo>()

        fun collect(node: Any?, depth: Int) {
            if (depth > 4 || node == null) return
            when (node) {
                is JSONObject -> {
                    val info = extractLocationInfo(node.toString())
                    if (info.locationIds.isNotEmpty() && (info.lat != null || info.cityNames.isNotEmpty())) {
                        results.add(info)
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = node.opt(k)
                        if (v is JSONArray || v is JSONObject) collect(v, depth + 1)
                    }
                }
                is JSONArray -> {
                    val limit = if (node.length() > 30) 30 else node.length()
                    for (i in 0 until limit) {
                        val item = node.opt(i)
                        if (item is JSONObject) {
                            val info = extractLocationInfo(item.toString())
                            if (info.locationIds.isNotEmpty() && (info.lat != null || info.cityNames.isNotEmpty())) {
                                results.add(info)
                            }
                        }
                    }
                }
            }
        }

        return try {
            if (trimmed.startsWith("{")) collect(JSONObject(trimmed), 0)
            else collect(JSONArray(trimmed), 0)
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun patchWeatherJson(originalJson: String, ims: ImsForecast): String? {
        val trimmed = originalJson.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null

        return try {
            if (trimmed.startsWith("{")) {
                val obj = JSONObject(trimmed)
                val changed = patchObject(obj, ims, Section.ROOT, 0)
                if (changed) obj.toString() else null
            } else {
                val arr = JSONArray(trimmed)
                val changed = patchArray(arr, ims, Section.DAILY)
                if (changed) arr.toString() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun detectSection(parentKey: String, current: Section, isArray: Boolean): Section {
        val lower = parentKey.lowercase()
        return when {
            lower.contains("current") || lower == "now" || lower.contains("realtime") ||
                lower.contains("observe") || lower.contains("condition") -> Section.CURRENT
            lower.contains("hour") || lower.contains("24h") -> Section.HOURLY
            current == Section.DAILY && (lower == "night" || lower.contains("nighttime")) -> Section.NIGHT_PART
            current == Section.DAILY && (lower == "day" || lower.contains("daytime")) -> Section.DAY_PART
            lower.contains("daily") || lower.contains("daylist") || lower.contains("days") ||
                lower.contains("week") || lower.contains("15d") || lower.contains("7d") -> Section.DAILY
            isArray && lower.contains("forecast") -> Section.DAILY
            else -> current
        }
    }

    private fun patchObject(obj: JSONObject, ims: ImsForecast, section: Section, index: Int): Boolean {
        var changed = false
        val dayItem = when (section) {
            Section.DAILY, Section.DAY_PART, Section.NIGHT_PART -> ims.daily.getOrNull(index)
            else -> ims.daily.firstOrNull()
        }
        val hourItem = if (section == Section.HOURLY) ims.upcomingHourly.getOrNull(index) else null

        val keys = obj.keys().asSequence().toList()
        for (key in keys) {
            val value = obj.opt(key) ?: continue
            when (value) {
                is JSONObject -> {
                    val childSection = detectSection(key, section, isArray = false)
                    if (patchObject(value, ims, childSection, index)) changed = true
                }
                is JSONArray -> {
                    val childSection = detectSection(key, section, isArray = true)
                    if (patchArray(value, ims, childSection)) changed = true
                }
                is String -> {
                    val trimmed = value.trim()
                    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
                        (trimmed.startsWith("[") && trimmed.endsWith("]"))
                    ) {
                        val nested = patchWeatherJson(trimmed, ims)
                        if (nested != null) {
                            obj.put(key, nested)
                            changed = true
                        }
                        continue
                    }
                    if (trimmed.toDoubleOrNull() == null) continue
                    val replacement = computeReplacement(key, section, ims, dayItem, hourItem)
                    if (replacement != null) {
                        obj.put(key, replacement.toString())
                        changed = true
                    }
                }
                is Number -> {
                    val replacement = computeReplacement(key, section, ims, dayItem, hourItem)
                    if (replacement != null) {
                        obj.put(key, replacement)
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun computeReplacement(
        key: String,
        section: Section,
        ims: ImsForecast,
        dayItem: ImsDailyItem?,
        hourItem: ImsHourlyItem?
    ): Int? {
        return when (section) {
            Section.HOURLY -> {
                if (key in CURRENT_TEMP_KEYS) hourItem?.temp else null
            }
            Section.DAY_PART -> {
                when {
                    key in CURRENT_TEMP_KEYS || key in MAX_TEMP_KEYS -> dayItem?.maxTemp
                    else -> null
                }
            }
            Section.NIGHT_PART -> {
                when {
                    key in CURRENT_TEMP_KEYS || key in MIN_TEMP_KEYS -> dayItem?.minTemp
                    else -> null
                }
            }
            Section.DAILY -> {
                when {
                    key in MAX_TEMP_KEYS -> dayItem?.maxTemp
                    key in MIN_TEMP_KEYS -> dayItem?.minTemp
                    else -> null
                }
            }
            Section.ROOT, Section.CURRENT -> {
                when {
                    key in CURRENT_TEMP_KEYS -> ims.currentTemp
                    key in MAX_TEMP_KEYS -> dayItem?.maxTemp
                    key in MIN_TEMP_KEYS -> dayItem?.minTemp
                    else -> null
                }
            }
        }
    }

    private fun patchArray(arr: JSONArray, ims: ImsForecast, section: Section): Boolean {
        var changed = false
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) ?: continue
            if (item is JSONObject) {
                if (patchObject(item, ims, section, i)) changed = true
            }
        }
        return changed
    }
}
