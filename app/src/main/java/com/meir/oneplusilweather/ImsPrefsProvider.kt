package com.meir.oneplusilweather

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

class ImsPrefsProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        val prefs = Prefs.getWritablePrefs(ctx)
        val result = Bundle()

        when (method) {
            "get" -> {
                result.putBoolean(Prefs.KEY_ENABLED, prefs.getBoolean(Prefs.KEY_ENABLED, true))
                result.putInt(Prefs.KEY_CITY_ID, prefs.getInt(Prefs.KEY_CITY_ID, -1))
                result.putString(
                    Prefs.KEY_CITY_NAME,
                    prefs.getString(Prefs.KEY_CITY_NAME, Prefs.DEFAULT_CITY_LABEL) ?: Prefs.DEFAULT_CITY_LABEL
                )
                result.putBoolean(Prefs.KEY_DEBUG_LOG, prefs.getBoolean(Prefs.KEY_DEBUG_LOG, true))
                result.putLong(Prefs.KEY_CACHE_BUST_TS, prefs.getLong(Prefs.KEY_CACHE_BUST_TS, 0L))
            }
            "set" -> {
                if (extras != null) {
                    val editor = prefs.edit()
                    if (extras.containsKey(Prefs.KEY_ENABLED)) {
                        editor.putBoolean(Prefs.KEY_ENABLED, extras.getBoolean(Prefs.KEY_ENABLED))
                    }
                    if (extras.containsKey(Prefs.KEY_CITY_ID)) {
                        editor.putInt(Prefs.KEY_CITY_ID, extras.getInt(Prefs.KEY_CITY_ID))
                    }
                    if (extras.containsKey(Prefs.KEY_CITY_NAME)) {
                        editor.putString(Prefs.KEY_CITY_NAME, extras.getString(Prefs.KEY_CITY_NAME))
                    }
                    if (extras.containsKey(Prefs.KEY_DEBUG_LOG)) {
                        editor.putBoolean(Prefs.KEY_DEBUG_LOG, extras.getBoolean(Prefs.KEY_DEBUG_LOG))
                    }
                    if (extras.containsKey(Prefs.KEY_CACHE_BUST_TS)) {
                        editor.putLong(Prefs.KEY_CACHE_BUST_TS, extras.getLong(Prefs.KEY_CACHE_BUST_TS))
                    }
                    editor.commit()
                    result.putBoolean("ok", true)
                }
            }
        }
        return result
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
