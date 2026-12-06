package il.weather.oneplusmod

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Proxy

/**
 * Injects IL Weather Mod controls directly inside OnePlus Weather's own
 * Settings screen (com.oplus.weather.setting.SettingPreferenceFragment).
 */
object SettingsUiHook {

    private const val CLASS_SETTINGS_FRAGMENT = "com.oplus.weather.setting.SettingPreferenceFragment"
    private const val PREF_KEY_ROOT = "il_weather_mod_root_pref"
    private const val PREF_KEY_CITIES = "il_weather_mod_cities_pref"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val fragCls = XposedHelpers.findClassIfExists(CLASS_SETTINGS_FRAGMENT, lpparam.classLoader)
        if (fragCls == null) {
            XposedBridge.log("${HookEntry.TAG}: Could not find $CLASS_SETTINGS_FRAGMENT")
            return
        }

        XposedBridge.hookAllMethods(fragCls, "onCreatePreferences", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    injectPreferences(param.thisObject, lpparam.classLoader)
                } catch (t: Throwable) {
                    XposedBridge.log("${HookEntry.TAG}: Settings UI inject error: ${t.stackTraceToString()}")
                }
            }
        })

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_SETTINGS_FRAGMENT.onCreatePreferences")
    }

    private fun injectPreferences(fragment: Any, classLoader: ClassLoader) {
        val screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen") ?: return
        val context = (XposedHelpers.callMethod(fragment, "getContext") as? Context) ?: return

        // Avoid duplicating if already added
        if (XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_ROOT) != null) return

        val prefCls = XposedHelpers.findClass("androidx.preference.Preference", classLoader)
        val clickListenerIface = XposedHelpers.findClass(
            "androidx.preference.Preference\$OnPreferenceClickListener",
            classLoader
        )

        // 1. Default weather source preference
        val sourcePref = XposedHelpers.newInstance(prefCls, arrayOf(Context::class.java), context)
        XposedHelpers.callMethod(sourcePref, "setKey", PREF_KEY_ROOT)
        XposedHelpers.callMethod(sourcePref, "setTitle", "מקור תחזית (IL Weather Mod)")
        XposedHelpers.callMethod(sourcePref, "setSummary", buildSourceSummary(context))
        XposedHelpers.callMethod(sourcePref, "setOrder", -20)
        setClickListener(sourcePref, clickListenerIface) {
            showDefaultSourceDialog(context) {
                XposedHelpers.callMethod(sourcePref, "setSummary", buildSourceSummary(context))
            }
        }
        XposedHelpers.callMethod(screen, "addPreference", sourcePref)

        // 2. Per-city Israel configuration preference
        val citiesPref = XposedHelpers.newInstance(prefCls, arrayOf(Context::class.java), context)
        XposedHelpers.callMethod(citiesPref, "setKey", PREF_KEY_CITIES)
        XposedHelpers.callMethod(citiesPref, "setTitle", "בחירת מקור לפי ערים בארץ")
        XposedHelpers.callMethod(citiesPref, "setSummary", "הגדר מקור נפרד לכל עיר (מדויק / מקורי)")
        XposedHelpers.callMethod(citiesPref, "setOrder", -19)
        setClickListener(citiesPref, clickListenerIface) {
            showCitiesDialog(context)
        }
        XposedHelpers.callMethod(screen, "addPreference", citiesPref)
    }

    private fun buildSourceSummary(context: Context): String {
        val mode = ModConfig.getDefaultMode(context).labelHe
        val scope = if (ModConfig.isIsraelOnly(context)) "רק בישראל" else "כל הערים"
        return "$mode • $scope"
    }

    private fun showDefaultSourceDialog(context: Context, onUpdated: () -> Unit) {
        val modes = WeatherSourceMode.entries.toTypedArray()
        val labels = modes.map { it.labelHe }.toTypedArray()
        val currentIdx = modes.indexOf(ModConfig.getDefaultMode(context)).coerceAtLeast(0)

        AlertDialog.Builder(context)
            .setTitle("מקור נתוני מזג אוויר")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                ModConfig.setDefaultMode(context, modes[which])
                WeatherFetcher.clearCache()
                onUpdated()
                Toast.makeText(context, "המקור עודכן — משוך למטה לרענון התחזית", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNeutralButton(
                if (ModConfig.isIsraelOnly(context)) "החל גם בחו"ל" else "החל רק בישראל"
            ) { _, _ ->
                val next = !ModConfig.isIsraelOnly(context)
                ModConfig.setIsraelOnly(context, next)
                WeatherFetcher.clearCache()
                onUpdated()
                val msg = if (next) "המודול פעיל רק לערים בישראל" else "המודול פעיל לכל הערים"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("סגור", null)
            .show()
    }

    private fun showCitiesDialog(context: Context) {
        val cities = ModConfig.getKnownCities(context)
        if (cities.isEmpty()) {
            AlertDialog.Builder(context)
                .setTitle("ערים שזוהו באפליקציה")
                .setMessage("עדיין לא נרשמו ערים. חזור למסך הראשי, בצע רענון (משיכה למטה) לערים שלך, ואז חזור לכאן כדי לכוון כל עיר בנפרד.")
                .setPositiveButton("הבנתי", null)
                .show()
            return
        }

        val items = cities.map { c ->
            val override = ModConfig.getCityOverride(context, c.key)
            val status = override?.labelHe ?: "ברירת מחדל"
            val tag = if (c.isIsrael) "🇮🇱 " else "🌍 "
            "$tag${c.name}
$status"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("בחירת מקור לפי עיר")
            .setItems(items) { _, index ->
                showSingleCityModeDialog(context, cities[index])
            }
            .setNegativeButton("סגור", null)
            .show()
    }

    private fun showSingleCityModeDialog(context: Context, city: KnownCity) {
        val options = arrayOf(
            "לפי ברירת המחדל (${ModConfig.getDefaultMode(context).labelHe})",
            WeatherSourceMode.IMS_HYBRID.labelHe,
            WeatherSourceMode.OPEN_METEO.labelHe,
            WeatherSourceMode.ORIGINAL.labelHe
        )
        val current = ModConfig.getCityOverride(context, city.key)
        val checkedIdx = when (current) {
            null -> 0
            WeatherSourceMode.IMS_HYBRID -> 1
            WeatherSourceMode.OPEN_METEO -> 2
            WeatherSourceMode.ORIGINAL -> 3
        }

        AlertDialog.Builder(context)
            .setTitle(city.name)
            .setSingleChoiceItems(options, checkedIdx) { dialog, which ->
                val newMode = when (which) {
                    1 -> WeatherSourceMode.IMS_HYBRID
                    2 -> WeatherSourceMode.OPEN_METEO
                    3 -> WeatherSourceMode.ORIGINAL
                    else -> null
                }
                ModConfig.setCityOverride(context, city.key, newMode)
                WeatherFetcher.clearCache()
                Toast.makeText(context, "עודכן עבור ${city.name} — בצע רענון באפליקציה", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("ביטול", null)
            .show()
    }

    private fun setClickListener(pref: Any, listenerIface: Class<*>, onClick: () -> Unit) {
        val proxy = Proxy.newProxyInstance(
            listenerIface.classLoader,
            arrayOf(listenerIface)
        ) { _, method, _ ->
            if (method.name == "onPreferenceClick") {
                onClick()
                true
            } else {
                false
            }
        }
        XposedHelpers.callMethod(pref, "setOnPreferenceClickListener", proxy)
    }
}
