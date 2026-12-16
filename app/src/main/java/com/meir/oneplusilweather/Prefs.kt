package com.meir.oneplusilweather

import android.content.Context
import android.content.SharedPreferences
import de.robv.android.xposed.XSharedPreferences

object Prefs {
    const val PACKAGE_NAME = "com.meir.oneplusilweather"
    const val PREFS_NAME = "ims_weather_prefs"

    const val KEY_ENABLED = "ims_enabled"
    const val KEY_CITY_ID = "ims_city_id" // -1 = Auto by coordinates
    const val KEY_CITY_NAME = "ims_city_name"
    const val KEY_DEBUG_LOG = "ims_debug_log"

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
}
