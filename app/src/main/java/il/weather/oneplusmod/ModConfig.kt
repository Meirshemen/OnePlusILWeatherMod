package il.weather.oneplusmod

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

enum class WeatherSourceMode(val key: String, val labelHe: String, val shortHe: String) {
    IMS_HYBRID("ims_hybrid", "השירות המטאורולוגי (IMS) + ECMWF", "IMS + ECMWF"),
    OPEN_METEO("open_meteo", "Open-Meteo (ECMWF / ICON)", "Open-Meteo"),
    ORIGINAL("original", "מקור מקורי (OnePlus)", "OnePlus");

    companion object {
        fun fromKey(key: String?): WeatherSourceMode =
            entries.firstOrNull { it.key == key } ?: IMS_HYBRID
    }
}

data class KnownCity(
    val key: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val isIsrael: Boolean
)

object ModConfig {
    private const val PREF_NAME = "il_weather_mod_prefs"
    private const val KEY_DEFAULT_MODE = "default_mode"
    private const val KEY_ISRAEL_ONLY = "israel_only"
    private const val KEY_CITY_OVERRIDES = "city_overrides_json"
    private const val KEY_KNOWN_CITIES = "known_cities_json"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_SHOW_TOAST = "show_refresh_toast"
    private const val KEY_TEMPLATE_LOC_KEY = "template_location_key"
    private const val KEY_CUSTOM_CITIES = "custom_il_cities_meta"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getDefaultMode(context: Context): WeatherSourceMode =
        WeatherSourceMode.fromKey(prefs(context).getString(KEY_DEFAULT_MODE, WeatherSourceMode.IMS_HYBRID.key))

    fun setDefaultMode(context: Context, mode: WeatherSourceMode) {
        prefs(context).edit().putString(KEY_DEFAULT_MODE, mode.key).apply()
    }

    fun isIsraelOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ISRAEL_ONLY, true)

    fun isShowToast(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_TOAST, false)

    fun setShowToast(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_TOAST, enabled).apply()
    }

    fun getTemplateLocationKey(context: Context): String? =
        prefs(context).getString(KEY_TEMPLATE_LOC_KEY, null)?.takeIf { it.isNotBlank() && !it.startsWith("IL_") }

    fun setTemplateLocationKey(context: Context, key: String) {
        if (key.isNotBlank() && !key.startsWith("IL_")) {
            prefs(context).edit().putString(KEY_TEMPLATE_LOC_KEY, key).apply()
        }
    }

    fun saveCustomCityMeta(context: Context, locKey: String, name: String, region: String, lat: Double, lon: Double) {
        val p = prefs(context)
        val raw = p.getString(KEY_CUSTOM_CITIES, "{}") ?: "{}"
        val json = try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
        val obj = JSONObject().apply {
            put("name", name)
            put("region", region)
            put("lat", lat)
            put("lon", lon)
        }
        json.put(locKey, obj)
        p.edit().putString(KEY_CUSTOM_CITIES, json.toString()).apply()
    }

    fun getCustomCityMeta(context: Context, locKey: String): KnownCity? {
        val raw = prefs(context).getString(KEY_CUSTOM_CITIES, "{}") ?: "{}"
        return try {
            val obj = JSONObject(raw).optJSONObject(locKey) ?: return null
            KnownCity(
                key = locKey,
                name = obj.optString("name", ""),
                lat = obj.optDouble("lat", 0.0),
                lon = obj.optDouble("lon", 0.0),
                isIsrael = true
            ).takeIf { it.name.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
    }

    fun setIsraelOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ISRAEL_ONLY, enabled).apply()
    }

    fun getLastStatus(context: Context): String =
        prefs(context).getString(KEY_LAST_STATUS, "טרם בוצע רענון") ?: "טרם בוצע רענון"

    fun setLastStatus(context: Context, status: String) {
        prefs(context).edit().putString(KEY_LAST_STATUS, status).apply()
    }

    fun isInIsrael(lat: Double, lon: Double, countryCode: String?, countryName: String?): Boolean {
        if (countryCode.equals("IL", ignoreCase = true)) return true
        if (countryName != null && (countryName.contains("Israel", true) || countryName.contains("ישראל"))) {
            return true
        }
        return lat in 29.40..33.40 && lon in 34.20..35.95
    }

    fun getCityOverride(context: Context, cityKey: String): WeatherSourceMode? {
        val raw = prefs(context).getString(KEY_CITY_OVERRIDES, "{}") ?: "{}"
        return try {
            val json = JSONObject(raw)
            if (json.has(cityKey) && !json.isNull(cityKey)) {
                WeatherSourceMode.fromKey(json.optString(cityKey))
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun setCityOverride(context: Context, cityKey: String, mode: WeatherSourceMode?) {
        val p = prefs(context)
        val raw = p.getString(KEY_CITY_OVERRIDES, "{}") ?: "{}"
        val json = try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
        if (mode == null) {
            json.remove(cityKey)
        } else {
            json.put(cityKey, mode.key)
        }
        p.edit().putString(KEY_CITY_OVERRIDES, json.toString()).apply()
    }

    fun resolveEffectiveMode(
        context: Context,
        cityKey: String,
        lat: Double,
        lon: Double,
        countryCode: String?,
        countryName: String?
    ): WeatherSourceMode {
        val override = getCityOverride(context, cityKey)
        if (override != null) return override
        val inIsrael = isInIsrael(lat, lon, countryCode, countryName)
        if (isIsraelOnly(context) && !inIsrael) {
            return WeatherSourceMode.ORIGINAL
        }
        return getDefaultMode(context)
    }

    fun recordCity(context: Context, city: KnownCity) {
        if (city.key.isBlank() || city.name.isBlank() || city.name == "Unknown") return
        val p = prefs(context)
        val raw = p.getString(KEY_KNOWN_CITIES, "{}") ?: "{}"
        val json = try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
        val entry = JSONObject().apply {
            put("name", city.name)
            put("lat", city.lat)
            put("lon", city.lon)
            put("isIsrael", city.isIsrael)
        }
        json.put(city.key, entry)
        p.edit().putString(KEY_KNOWN_CITIES, json.toString()).apply()
    }

    fun clearKnownCities(context: Context) {
        prefs(context).edit()
            .remove(KEY_KNOWN_CITIES)
            .remove(KEY_CITY_OVERRIDES)
            .apply()
    }

    fun getKnownCities(context: Context): List<KnownCity> {
        val raw = prefs(context).getString(KEY_KNOWN_CITIES, "{}") ?: "{}"
        val list = mutableListOf<KnownCity>()
        try {
            val json = JSONObject(raw)
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = json.optJSONObject(k) ?: continue
                list.add(
                    KnownCity(
                        key = k,
                        name = obj.optString("name", k),
                        lat = obj.optDouble("lat", 0.0),
                        lon = obj.optDouble("lon", 0.0),
                        isIsrael = obj.optBoolean("isIsrael", false)
                    )
                )
            }
        } catch (_: Throwable) {
        }
        return list.sortedWith(compareByDescending<KnownCity> { it.isIsrael }.thenBy { it.name })
    }
}
