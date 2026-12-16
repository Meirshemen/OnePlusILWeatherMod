package com.meir.oneplusilweather

import android.app.AndroidAppHelper
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import de.robv.android.xposed.XSharedPreferences

data class ModuleConfig(
    val enabled: Boolean = true,
    val cityId: Int = -1,
    val cityName: String = Prefs.DEFAULT_CITY_LABEL,
    val debugLog: Boolean = true,
    val cacheBustTs: Long = 0L
)

object Prefs {
    const val PACKAGE_NAME = "com.meir.oneplusilweather"
    const val PREFS_NAME = "ims_weather_prefs"
    const val LOCAL_MIRROR_NAME = "ims_weather_local_mirror"
    const val DEFAULT_CITY_LABEL = "אוטומטי (לפי כל עיר בישראל)"
    private val PROVIDER_URI: Uri = Uri.parse("content://com.meir.oneplusilweather.prefs")

    const val KEY_ENABLED = "ims_enabled"
    const val KEY_CITY_ID = "ims_city_id"
    const val KEY_CITY_NAME = "ims_city_name"
    const val KEY_DEBUG_LOG = "ims_debug_log"
    const val KEY_CACHE_BUST_TS = "ims_cache_bust_ts"

    @Suppress("DEPRECATION")
    fun getWritablePrefs(context: Context): SharedPreferences {
        return try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    fun getXSharedPreferences(): XSharedPreferences {
        val xsp = XSharedPreferences(PACKAGE_NAME, PREFS_NAME)
        xsp.makeWorldReadable()
        xsp.reload()
        return xsp
    }

    fun readConfig(context: Context? = null): ModuleConfig {
        val appCtx = context ?: runCatching { AndroidAppHelper.currentApplication() }.getOrNull()

        if (appCtx != null && appCtx.packageName == PACKAGE_NAME) {
            val sp = getWritablePrefs(appCtx)
            return ModuleConfig(
                enabled = sp.getBoolean(KEY_ENABLED, true),
                cityId = sp.getInt(KEY_CITY_ID, -1),
                cityName = sp.getString(KEY_CITY_NAME, DEFAULT_CITY_LABEL) ?: DEFAULT_CITY_LABEL,
                debugLog = sp.getBoolean(KEY_DEBUG_LOG, true),
                cacheBustTs = sp.getLong(KEY_CACHE_BUST_TS, 0L)
            )
        }

        if (appCtx != null) {
            try {
                val bundle = appCtx.contentResolver.call(PROVIDER_URI, "get", null, null)
                if (bundle != null && bundle.containsKey(KEY_ENABLED)) {
                    return ModuleConfig(
                        enabled = bundle.getBoolean(KEY_ENABLED, true),
                        cityId = bundle.getInt(KEY_CITY_ID, -1),
                        cityName = bundle.getString(KEY_CITY_NAME, DEFAULT_CITY_LABEL) ?: DEFAULT_CITY_LABEL,
                        debugLog = bundle.getBoolean(KEY_DEBUG_LOG, true),
                        cacheBustTs = bundle.getLong(KEY_CACHE_BUST_TS, 0L)
                    )
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val xsp = getXSharedPreferences()
            if (xsp.file.canRead()) {
                return ModuleConfig(
                    enabled = xsp.getBoolean(KEY_ENABLED, true),
                    cityId = xsp.getInt(KEY_CITY_ID, -1),
                    cityName = xsp.getString(KEY_CITY_NAME, DEFAULT_CITY_LABEL) ?: DEFAULT_CITY_LABEL,
                    debugLog = xsp.getBoolean(KEY_DEBUG_LOG, true),
                    cacheBustTs = xsp.getLong(KEY_CACHE_BUST_TS, 0L)
                )
            }
        } catch (_: Throwable) {
        }

        if (appCtx != null) {
            try {
                val local = appCtx.getSharedPreferences(LOCAL_MIRROR_NAME, Context.MODE_PRIVATE)
                return ModuleConfig(
                    enabled = local.getBoolean(KEY_ENABLED, true),
                    cityId = local.getInt(KEY_CITY_ID, -1),
                    cityName = local.getString(KEY_CITY_NAME, DEFAULT_CITY_LABEL) ?: DEFAULT_CITY_LABEL,
                    debugLog = local.getBoolean(KEY_DEBUG_LOG, true),
                    cacheBustTs = local.getLong(KEY_CACHE_BUST_TS, 0L)
                )
            } catch (_: Throwable) {
            }
        }

        return ModuleConfig()
    }

    fun saveConfig(
        context: Context,
        enabled: Boolean? = null,
        cityId: Int? = null,
        cityName: String? = null,
        debugLog: Boolean? = null,
        bustCache: Boolean = false
    ) {
        val bustTs = if (bustCache) System.currentTimeMillis() else null

        if (context.packageName == PACKAGE_NAME) {
            val editor = getWritablePrefs(context).edit()
            if (enabled != null) editor.putBoolean(KEY_ENABLED, enabled)
            if (cityId != null) editor.putInt(KEY_CITY_ID, cityId)
            if (cityName != null) editor.putString(KEY_CITY_NAME, cityName)
            if (debugLog != null) editor.putBoolean(KEY_DEBUG_LOG, debugLog)
            if (bustTs != null) editor.putLong(KEY_CACHE_BUST_TS, bustTs)
            editor.commit()
            return
        }

        try {
            val localEditor = context.getSharedPreferences(LOCAL_MIRROR_NAME, Context.MODE_PRIVATE).edit()
            if (enabled != null) localEditor.putBoolean(KEY_ENABLED, enabled)
            if (cityId != null) localEditor.putInt(KEY_CITY_ID, cityId)
            if (cityName != null) localEditor.putString(KEY_CITY_NAME, cityName)
            if (debugLog != null) localEditor.putBoolean(KEY_DEBUG_LOG, debugLog)
            if (bustTs != null) localEditor.putLong(KEY_CACHE_BUST_TS, bustTs)
            localEditor.apply()
        } catch (_: Throwable) {
        }

        try {
            val extras = Bundle().apply {
                if (enabled != null) putBoolean(KEY_ENABLED, enabled)
                if (cityId != null) putInt(KEY_CITY_ID, cityId)
                if (cityName != null) putString(KEY_CITY_NAME, cityName)
                if (debugLog != null) putBoolean(KEY_DEBUG_LOG, debugLog)
                if (bustTs != null) putLong(KEY_CACHE_BUST_TS, bustTs)
            }
            context.contentResolver.call(PROVIDER_URI, "set", null, extras)
        } catch (_: Throwable) {
        }
    }
}
