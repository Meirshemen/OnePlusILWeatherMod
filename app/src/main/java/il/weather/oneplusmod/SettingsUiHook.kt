package il.weather.oneplusmod

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.util.AttributeSet
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Proxy

object SettingsUiHook {

    private const val CLASS_SETTINGS_FRAGMENT = "com.oplus.weather.setting.SettingPreferenceFragment"
    private const val CLASS_COUI_CATEGORY = "com.coui.appcompat.preference.COUIPreferenceCategory"
    private const val CLASS_COUI_JUMP_PREF = "com.coui.appcompat.preference.COUIJumpPreference"
    private const val CLASS_COUI_SWITCH_PREF = "com.coui.appcompat.preference.COUISwitchPreference"
    private const val CLASS_COUI_DIALOG = "com.coui.appcompat.dialog.COUIAlertDialogBuilder"

    private const val PREF_KEY_CATEGORY = "il_weather_mod_category"
    private const val PREF_KEY_SOURCE = "il_weather_mod_source_pref"
    private const val PREF_KEY_CITIES = "il_weather_mod_cities_pref"
    private const val PREF_KEY_IL_ONLY = "il_weather_mod_il_only_pref"
    private const val PREF_KEY_SHOW_TOAST = "il_weather_mod_toast_pref"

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

        // Refresh summaries & city counts whenever Settings resumes
        XposedBridge.hookAllMethods(fragCls, "onResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    refreshPreferenceSummaries(param.thisObject)
                } catch (_: Throwable) {
                }
            }
        })

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_SETTINGS_FRAGMENT (COUI native v1.5.0)")
    }

    private fun injectPreferences(fragment: Any, classLoader: ClassLoader) {
        val screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen") ?: return
        val context = (XposedHelpers.callMethod(fragment, "getContext") as? Context) ?: return

        if (XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_CATEGORY) != null) {
            refreshPreferenceSummaries(fragment)
            return
        }

        val clickListenerIface = XposedHelpers.findClass(
            "androidx.preference.Preference\$OnPreferenceClickListener",
            classLoader
        )
        val changeListenerIface = XposedHelpers.findClass(
            "androidx.preference.Preference\$OnPreferenceChangeListener",
            classLoader
        )

        val category = createCategory(context, classLoader)
        XposedHelpers.callMethod(category, "setKey", PREF_KEY_CATEGORY)
        XposedHelpers.callMethod(category, "setTitle", "מקור תחזית")
        XposedHelpers.callMethod(category, "setOrder", -100)
        XposedHelpers.callMethod(screen, "addPreference", category)

        val sourcePref = createJumpPreference(context, classLoader)
        XposedHelpers.callMethod(sourcePref, "setKey", PREF_KEY_SOURCE)
        XposedHelpers.callMethod(sourcePref, "setTitle", "מקור נתונים ראשי")
        setClickListener(sourcePref, clickListenerIface) {
            showDefaultSourceDialog(context, classLoader) {
                refreshPreferenceSummaries(fragment)
            }
        }
        XposedHelpers.callMethod(category, "addPreference", sourcePref)

        val citiesPref = createJumpPreference(context, classLoader)
        XposedHelpers.callMethod(citiesPref, "setKey", PREF_KEY_CITIES)
        XposedHelpers.callMethod(citiesPref, "setTitle", "בחירת מקור לפי עיר")
        XposedHelpers.callMethod(citiesPref, "setSummary", "התאמה אישית לכל עיר בארץ")
        setClickListener(citiesPref, clickListenerIface) {
            showCitiesDialog(context, classLoader) {
                refreshPreferenceSummaries(fragment)
            }
        }
        XposedHelpers.callMethod(category, "addPreference", citiesPref)

        val ilOnlyPref = createSwitchPreference(context, classLoader)
        XposedHelpers.callMethod(ilOnlyPref, "setKey", PREF_KEY_IL_ONLY)
        XposedHelpers.callMethod(ilOnlyPref, "setTitle", "החל רק על ערים בישראל")
        XposedHelpers.callMethod(ilOnlyPref, "setSummary", "ערים בחו\"ל יישארו על המקור המקורי")
        setChangeListener(ilOnlyPref, changeListenerIface) { newVal ->
            val enabled = (newVal as? Boolean) ?: true
            ModConfig.setIsraelOnly(context, enabled)
            WeatherFetcher.clearCache()
            val msg = if (enabled) "פעיל רק לערים בישראל" else "פעיל לכל הערים"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            true
        }
        XposedHelpers.callMethod(category, "addPreference", ilOnlyPref)

        val toastPref = createSwitchPreference(context, classLoader)
        XposedHelpers.callMethod(toastPref, "setKey", PREF_KEY_SHOW_TOAST)
        XposedHelpers.callMethod(toastPref, "setTitle", "הצג חיווי מקור ברענון")
        XposedHelpers.callMethod(toastPref, "setSummary", "הודעה קופצת קצרה בכל עדכון תחזית")
        setChangeListener(toastPref, changeListenerIface) { newVal ->
            ModConfig.setShowToast(context, (newVal as? Boolean) ?: false)
            true
        }
        XposedHelpers.callMethod(category, "addPreference", toastPref)

        refreshPreferenceSummaries(fragment)
    }

    private fun refreshPreferenceSummaries(fragment: Any) {
        val screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen") ?: return
        val context = (XposedHelpers.callMethod(fragment, "getContext") as? Context) ?: return

        val sourcePref = XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_SOURCE)
        if (sourcePref != null) {
            XposedHelpers.callMethod(sourcePref, "setSummary", ModConfig.getLastStatus(context))
            setAssignmentSafe(sourcePref, ModConfig.getDefaultMode(context).shortHe)
        }

        val citiesPref = XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_CITIES)
        if (citiesPref != null) {
            val count = ModConfig.getKnownCities(context).size
            val label = when (count) {
                0 -> "רענן עיר"
                1 -> "עיר אחת"
                else -> "$count ערים"
            }
            setAssignmentSafe(citiesPref, label)
        }

        val ilOnlyPref = XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_IL_ONLY)
        if (ilOnlyPref != null) {
            XposedHelpers.callMethod(ilOnlyPref, "setChecked", ModConfig.isIsraelOnly(context))
        }

        val toastPref = XposedHelpers.callMethod(screen, "findPreference", PREF_KEY_SHOW_TOAST)
        if (toastPref != null) {
            XposedHelpers.callMethod(toastPref, "setChecked", ModConfig.isShowToast(context))
        }
    }

    private fun createCategory(context: Context, classLoader: ClassLoader): Any {
        val couiCat = XposedHelpers.findClassIfExists(CLASS_COUI_CATEGORY, classLoader)
        if (couiCat != null) {
            return XposedHelpers.newInstance(
                couiCat,
                arrayOf(Context::class.java, AttributeSet::class.java),
                context,
                null
            )
        }
        val fallback = XposedHelpers.findClass("androidx.preference.PreferenceCategory", classLoader)
        return XposedHelpers.newInstance(fallback, arrayOf(Context::class.java), context)
    }

    private fun createJumpPreference(context: Context, classLoader: ClassLoader): Any {
        val couiJump = XposedHelpers.findClassIfExists(CLASS_COUI_JUMP_PREF, classLoader)
        if (couiJump != null) {
            return XposedHelpers.newInstance(couiJump, arrayOf(Context::class.java), context)
        }
        val fallback = XposedHelpers.findClass("androidx.preference.Preference", classLoader)
        return XposedHelpers.newInstance(fallback, arrayOf(Context::class.java), context)
    }

    private fun createSwitchPreference(context: Context, classLoader: ClassLoader): Any {
        val couiSwitch = XposedHelpers.findClassIfExists(CLASS_COUI_SWITCH_PREF, classLoader)
        if (couiSwitch != null) {
            return XposedHelpers.newInstance(couiSwitch, arrayOf(Context::class.java), context)
        }
        val fallback = XposedHelpers.findClass("androidx.preference.SwitchPreference", classLoader)
        return XposedHelpers.newInstance(fallback, arrayOf(Context::class.java), context)
    }

    private fun setAssignmentSafe(pref: Any, text: CharSequence) {
        try {
            XposedHelpers.callMethod(pref, "setAssignment", text)
        } catch (_: Throwable) {
        }
    }

    private fun showDefaultSourceDialog(context: Context, classLoader: ClassLoader, onUpdated: () -> Unit) {
        val modes = WeatherSourceMode.entries.toTypedArray()
        val current = ModConfig.getDefaultMode(context)
        val labels: Array<CharSequence> = modes.map { mode ->
            val mark = if (mode == current) "✓  " else "     "
            "$mark${mode.labelHe}"
        }.toTypedArray()

        showCouiItemsDialog(
            context = context,
            classLoader = classLoader,
            title = "מקור נתונים ראשי",
            items = labels
        ) { which ->
            ModConfig.setDefaultMode(context, modes[which])
            WeatherFetcher.clearCache()
            onUpdated()
            Toast.makeText(context, "נבחר: ${modes[which].shortHe} — בצע רענון", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCitiesDialog(context: Context, classLoader: ClassLoader, onUpdated: () -> Unit) {
        val cities = ModConfig.getKnownCities(context)
        if (cities.isEmpty()) {
            showCouiMessageDialog(
                context = context,
                classLoader = classLoader,
                title = "בחירת מקור לפי עיר",
                message = "עדיין לא נרשמו ערים. חזור למסך הראשי, משוך למטה לרענון בכל עיר, ואז חזור לכאן."
            )
            return
        }

        val items: Array<CharSequence> = cities.map { c ->
            val override = ModConfig.getCityOverride(context, c.key)
            val status = override?.shortHe ?: "ברירת מחדל"
            val flag = if (c.isIsrael) "🇮🇱" else "🌍"
            "$flag  ${c.name}  •  $status"
        }.toTypedArray()

        showCouiItemsDialog(
            context = context,
            classLoader = classLoader,
            title = "בחירת מקור לפי עיר",
            items = items,
            positiveLabel = "נקה רשימה",
            onPositive = {
                ModConfig.clearKnownCities(context)
                WeatherFetcher.clearCache()
                onUpdated()
                Toast.makeText(context, "רשימת הערים אופסה", Toast.LENGTH_SHORT).show()
            }
        ) { index ->
            showSingleCityModeDialog(context, classLoader, cities[index], onUpdated)
        }
    }

    private fun showSingleCityModeDialog(
        context: Context,
        classLoader: ClassLoader,
        city: KnownCity,
        onUpdated: () -> Unit
    ) {
        val current = ModConfig.getCityOverride(context, city.key)
        val defaultShort = ModConfig.getDefaultMode(context).shortHe
        val items: Array<CharSequence> = arrayOf(
            "${if (current == null) "✓  " else "     "}ברירת מחדל ($defaultShort)",
            "${if (current == WeatherSourceMode.IMS_HYBRID) "✓  " else "     "}${WeatherSourceMode.IMS_HYBRID.labelHe}",
            "${if (current == WeatherSourceMode.OPEN_METEO) "✓  " else "     "}${WeatherSourceMode.OPEN_METEO.labelHe}",
            "${if (current == WeatherSourceMode.ORIGINAL) "✓  " else "     "}${WeatherSourceMode.ORIGINAL.labelHe}"
        )

        showCouiItemsDialog(
            context = context,
            classLoader = classLoader,
            title = city.name,
            items = items
        ) { which ->
            val newMode = when (which) {
                1 -> WeatherSourceMode.IMS_HYBRID
                2 -> WeatherSourceMode.OPEN_METEO
                3 -> WeatherSourceMode.ORIGINAL
                else -> null
            }
            ModConfig.setCityOverride(context, city.key, newMode)
            WeatherFetcher.clearCache()
            onUpdated()
            val label = newMode?.shortHe ?: "ברירת מחדל"
            Toast.makeText(context, "${city.name}: $label — בצע רענון", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCouiItemsDialog(
        context: Context,
        classLoader: ClassLoader,
        title: String,
        items: Array<CharSequence>,
        positiveLabel: String? = null,
        onPositive: (() -> Unit)? = null,
        onSelect: (Int) -> Unit
    ) {
        val listener = DialogInterface.OnClickListener { dialog, which ->
            onSelect(which)
            dialog.dismiss()
        }
        val posListener = if (onPositive != null) {
            DialogInterface.OnClickListener { dialog, _ ->
                onPositive()
                dialog.dismiss()
            }
        } else null

        try {
            val builderCls = XposedHelpers.findClassIfExists(CLASS_COUI_DIALOG, classLoader)
            if (builderCls != null) {
                val builder = XposedHelpers.newInstance(builderCls, arrayOf(Context::class.java), context)
                XposedHelpers.callMethod(builder, "setTitle", arrayOf(CharSequence::class.java), title)
                XposedHelpers.callMethod(
                    builder,
                    "setItems",
                    arrayOf(Array<CharSequence>::class.java, DialogInterface.OnClickListener::class.java),
                    items,
                    listener
                )
                if (positiveLabel != null && posListener != null) {
                    XposedHelpers.callMethod(
                        builder,
                        "setPositiveButton",
                        arrayOf(CharSequence::class.java, DialogInterface.OnClickListener::class.java),
                        positiveLabel,
                        posListener
                    )
                }
                XposedHelpers.callMethod(
                    builder,
                    "setNegativeButton",
                    arrayOf(CharSequence::class.java, DialogInterface.OnClickListener::class.java),
                    "ביטול",
                    null
                )
                XposedHelpers.callMethod(builder, "show")
                return
            }
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: COUIAlertDialogBuilder fallback: ${t.message}")
        }

        val fallback = AlertDialog.Builder(context)
            .setTitle(title)
            .setItems(items, listener)
            .setNegativeButton("ביטול", null)
        if (positiveLabel != null && posListener != null) {
            fallback.setPositiveButton(positiveLabel, posListener)
        }
        fallback.show()
    }

    private fun showCouiMessageDialog(
        context: Context,
        classLoader: ClassLoader,
        title: String,
        message: String
    ) {
        try {
            val builderCls = XposedHelpers.findClassIfExists(CLASS_COUI_DIALOG, classLoader)
            if (builderCls != null) {
                val builder = XposedHelpers.newInstance(builderCls, arrayOf(Context::class.java), context)
                XposedHelpers.callMethod(builder, "setTitle", arrayOf(CharSequence::class.java), title)
                XposedHelpers.callMethod(builder, "setMessage", arrayOf(CharSequence::class.java), message)
                XposedHelpers.callMethod(
                    builder,
                    "setPositiveButton",
                    arrayOf(CharSequence::class.java, DialogInterface.OnClickListener::class.java),
                    "הבנתי",
                    null
                )
                XposedHelpers.callMethod(builder, "show")
                return
            }
        } catch (_: Throwable) {
        }

        AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("הבנתי", null)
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

    private fun setChangeListener(pref: Any, listenerIface: Class<*>, onChange: (Any?) -> Boolean) {
        val proxy = Proxy.newProxyInstance(
            listenerIface.classLoader,
            arrayOf(listenerIface)
        ) { _, method, args ->
            if (method.name == "onPreferenceChange") {
                onChange(args?.getOrNull(1))
            } else {
                false
            }
        }
        XposedHelpers.callMethod(pref, "setOnPreferenceChangeListener", proxy)
    }
}
