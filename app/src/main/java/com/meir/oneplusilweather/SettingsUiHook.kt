package com.meir.oneplusilweather

import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

object SettingsUiHook {

    private const val TAG = "[OnePlusILWeather-IMS]"
    private const val CARD_TAG = "oneplus_il_weather_ims_settings_card"
    private const val SUBTITLE_TAG = "oneplus_il_weather_ims_settings_subtitle"
    private val loggedActivities = HashSet<String>()

    fun install() {
        try {
            XposedHelpers.findAndHookMethod(
                Activity::class.java,
                "onResume",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val clsName = activity.javaClass.name
                        if (clsName.startsWith(Prefs.PACKAGE_NAME)) return

                        if (loggedActivities.add(clsName)) {
                            XposedBridge.log("$TAG Activity opened: $clsName")
                        }

                        val lower = clsName.lowercase()
                        val byClassName = lower.contains("setting") || lower.contains("pref") ||
                            lower.contains("more") || lower.contains("option")

                        activity.window?.decorView?.post {
                            if (byClassName || looksLikeSettingsScreen(activity)) {
                                injectCardSafely(activity)
                            }
                        }
                    }
                }
            )
            XposedBridge.log("$TAG SettingsUiHook installed")
        } catch (t: Throwable) {
            XposedBridge.log("$TAG SettingsUiHook error: ${t.message}")
        }
    }

    /** Fallback detection if ColorOS obfuscates the Settings Activity name */
    private fun looksLikeSettingsScreen(activity: Activity): Boolean {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val maxY = (240 * activity.resources.displayMetrics.density).toInt()
        val loc = IntArray(2)

        fun scan(vg: ViewGroup, depth: Int): Boolean {
            if (depth > 8) return false
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i)
                if (child is TextView && child.visibility == View.VISIBLE) {
                    val txt = child.text?.toString()?.trim() ?: ""
                    if (txt.equals("הגדרות", ignoreCase = true) || txt.equals("Settings", ignoreCase = true)) {
                        child.getLocationOnScreen(loc)
                        if (loc[1] in 0..maxY) return true
                    }
                } else if (child is ViewGroup) {
                    if (scan(child, depth + 1)) return true
                }
            }
            return false
        }
        return scan(root, 0)
    }

    private fun getBottomInsetPx(activity: Activity): Int {
        val dp = activity.resources.displayMetrics.density
        val minPad = (24 * dp).toInt()
        return try {
            val insets = activity.window?.decorView?.rootWindowInsets ?: return minPad
            val navBottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            navBottom + (16 * dp).toInt()
        } catch (_: Throwable) {
            minPad
        }
    }

    private fun isDarkMode(activity: Activity): Boolean {
        val mode = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun buildSubtitleText(cfg: ModuleConfig): String {
        return if (cfg.enabled) {
            "פעיל • ${cfg.cityName}"
        } else {
            "כבוי • משתמש במקור המקורי של OnePlus"
        }
    }

    private fun injectCardSafely(activity: Activity) {
        try {
            if (activity.isFinishing || activity.isDestroyed) return
            val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return

            val existing = contentRoot.findViewWithTag<View>(CARD_TAG)
            if (existing != null) {
                val sub = existing.findViewWithTag<TextView>(SUBTITLE_TAG)
                sub?.text = buildSubtitleText(Prefs.readConfig(activity))
                return
            }

            val dp = activity.resources.displayMetrics.density
            fun px(v: Int) = (v * dp).toInt()
            val dark = isDarkMode(activity)
            val cfg = Prefs.readConfig(activity)
            val bottomSafe = getBottomInsetPx(activity)

            val cardBg = GradientDrawable().apply {
                setColor(if (dark) Color.parseColor("#1F2025") else Color.parseColor("#FFFFFF"))
                cornerRadius = px(16).toFloat()
                setStroke(px(1), if (dark) Color.parseColor("#333640") else Color.parseColor("#E2E5EC"))
            }

            val card = LinearLayout(activity).apply {
                tag = CARD_TAG
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cardBg
                elevation = px(6).toFloat()
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(px(16), px(14), px(16), px(14))
                isClickable = true
                isFocusable = true
            }

            val textCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleTv = TextView(activity).apply {
                text = "תחזית ישראלית (IMS בלבד)"
                textSize = 16f
                setTextColor(if (dark) Color.WHITE else Color.parseColor("#111827"))
            }
            textCol.addView(titleTv)

            val subTv = TextView(activity).apply {
                tag = SUBTITLE_TAG
                text = buildSubtitleText(cfg)
                textSize = 13f
                setTextColor(if (dark) Color.parseColor("#9CA3AF") else Color.parseColor("#4B5563"))
                setPadding(0, px(3), 0, 0)
            }
            textCol.addView(subTv)
            card.addView(textCol)

            val badgeBg = GradientDrawable().apply {
                setColor(Color.parseColor("#2962FF"))
                cornerRadius = px(10).toFloat()
            }
            val badge = TextView(activity).apply {
                text = "הגדרות"
                textSize = 13f
                setTextColor(Color.WHITE)
                background = badgeBg
                setPadding(px(12), px(6), px(12), px(6))
            }
            card.addView(badge)

            card.setOnClickListener {
                showInAppSettingsDialog(activity, subTv)
            }

            val scrollLinear = findScrollLinearLayout(contentRoot)
            if (scrollLinear != null) {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(px(16), px(12), px(16), bottomSafe)
                }
                scrollLinear.addView(card, lp)
                XposedBridge.log("$TAG Injected IMS settings card into ScrollView")
            } else {
                padScrollableLists(contentRoot, px(92) + bottomSafe)
                val lp = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM
                ).apply {
                    setMargins(px(16), px(8), px(16), bottomSafe)
                }
                contentRoot.addView(card, lp)
                XposedBridge.log("$TAG Injected IMS settings card docked at bottom")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG injectCardSafely error: ${t.message}")
        }
    }

    private fun findScrollLinearLayout(root: ViewGroup): LinearLayout? {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child is ScrollView && child.childCount > 0) {
                val inner = child.getChildAt(0)
                if (inner is LinearLayout && inner.orientation == LinearLayout.VERTICAL) {
                    return inner
                }
            }
            if (child is ViewGroup) {
                val cls = child.javaClass.name
                if (!cls.contains("RecyclerView") && !cls.contains("ListView")) {
                    findScrollLinearLayout(child)?.let { return it }
                }
            }
        }
        return null
    }

    private fun padScrollableLists(root: ViewGroup, extraBottomPx: Int) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            val cls = child.javaClass.name
            if (cls.contains("RecyclerView") || cls.contains("ListView")) {
                if (child is ViewGroup) {
                    child.clipToPadding = false
                    child.setPadding(
                        child.paddingLeft,
                        child.paddingTop,
                        child.paddingRight,
                        child.paddingBottom + extraBottomPx
                    )
                }
            } else if (child is ViewGroup) {
                padScrollableLists(child, extraBottomPx)
            }
        }
    }

    private fun showInAppSettingsDialog(activity: Activity, subtitleToUpdate: TextView) {
        try {
            val dp = activity.resources.displayMetrics.density
            fun px(v: Int) = (v * dp).toInt()
            val dark = isDarkMode(activity)
            val textColor = if (dark) Color.WHITE else Color.parseColor("#111827")
            val subColor = if (dark) Color.parseColor("#A1A1AA") else Color.parseColor("#4B5563")

            val cfg = Prefs.readConfig(activity)

            val container = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(px(20), px(16), px(20), px(10))
            }

            val enableSwitch = Switch(activity).apply {
                text = "הפעל תחזית IMS בלבד"
                textSize = 16f
                setTextColor(textColor)
                isChecked = cfg.enabled
                setPadding(0, px(6), 0, px(12))
                setOnCheckedChangeListener { _, isChecked ->
                    Prefs.saveConfig(activity, enabled = isChecked, bustCache = true)
                    subtitleToUpdate.text = buildSubtitleText(Prefs.readConfig(activity))
                }
            }
            container.addView(enableSwitch)

            val debugSwitch = Switch(activity).apply {
                text = "לוגים מפורטים ב-LSPosed"
                textSize = 15f
                setTextColor(textColor)
                isChecked = cfg.debugLog
                setPadding(0, px(4), 0, px(14))
                setOnCheckedChangeListener { _, isChecked ->
                    Prefs.saveConfig(activity, debugLog = isChecked)
                }
            }
            container.addView(debugSwitch)

            val cityInfoTv = TextView(activity).apply {
                text = "עיר נבחרת: ${cfg.cityName}"
                textSize = 14f
                setTextColor(subColor)
                setPadding(0, px(4), 0, px(8))
            }
            container.addView(cityInfoTv)

            fun makeBtnBg(hex: String) = GradientDrawable().apply {
                setColor(Color.parseColor(hex))
                cornerRadius = px(10).toFloat()
            }

            val pickCityBtn = Button(activity).apply {
                text = "בחר עיר (אוטומטי לכל עיר / קבועה)"
                textSize = 14f
                setTextColor(Color.WHITE)
                background = makeBtnBg("#2962FF")
                isAllCaps = false
                setPadding(px(12), px(10), px(12), px(10))
                setOnClickListener {
                    openCityPickerDialog(activity, cityInfoTv, subtitleToUpdate)
                }
            }
            container.addView(pickCityBtn)

            val statusTv = TextView(activity).apply {
                text = "מצב אוטומטי מזהה כל עיר בישראל בנפרד ומדלג על ערים מחוץ לישראל."
                textSize = 13f
                setTextColor(subColor)
                setPadding(0, px(12), 0, px(10))
            }
            container.addView(statusTv)

            val testBtn = Button(activity).apply {
                text = "בדיקת חיבור ומשיכת תחזית חיה מ-IMS"
                textSize = 14f
                setTextColor(Color.WHITE)
                background = makeBtnBg("#059669")
                isAllCaps = false
                setPadding(px(12), px(10), px(12), px(10))
                setOnClickListener {
                    statusTv.text = "מושך תחזית חיה מ-IMS..."
                    val curCfg = Prefs.readConfig(activity)
                    Thread {
                        val fc = if (curCfg.cityId > 0) {
                            ImsOnlyFetcher.fetchForecastByCityId(curCfg.cityId, forceRefresh = true)
                        } else {
                            ImsOnlyFetcher.fetchForecast(32.0834, 34.8344, forceRefresh = true)
                        }
                        activity.runOnUiThread {
                            if (fc != null) {
                                val today = fc.daily.firstOrNull()
                                val minS = today?.minTemp?.toString() ?: "-"
                                val maxS = today?.maxTemp?.toString() ?: "-"
                                statusTv.text = "הצלחה! ${fc.cityName}: כעת ${fc.currentTemp}° (${minS}°–${maxS}°) | ימים: ${fc.daily.size}"
                            } else {
                                val err = ImsOnlyFetcher.lastError ?: "לא ידוע"
                                statusTv.text = "שגיאה מ-IMS: $err"
                            }
                        }
                    }.start()
                }
            }
            container.addView(testBtn)

            val clearCacheBtn = Button(activity).apply {
                text = "נקה מטמון IMS (גם לשירות הרקע)"
                textSize = 14f
                setTextColor(Color.WHITE)
                background = makeBtnBg("#4B5563")
                isAllCaps = false
                setPadding(px(12), px(10), px(12), px(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(8) }
                setOnClickListener {
                    ImsOnlyFetcher.clearForecastCache()
                    Prefs.saveConfig(activity, bustCache = true)
                    Toast.makeText(activity, "מטמון IMS נוקה בכל התהליכים! חזור ומשוך לרענון.", Toast.LENGTH_SHORT).show()
                }
            }
            container.addView(clearCacheBtn)

            val scroll = ScrollView(activity).apply { addView(container) }
            val theme = if (dark) {
                android.R.style.Theme_DeviceDefault_Dialog_Alert
            } else {
                android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
            }

            AlertDialog.Builder(activity, theme)
                .setTitle("הגדרות IMS (גרסה 2.6)")
                .setView(scroll)
                .setPositiveButton("סגור", null)
                .show()
        } catch (t: Throwable) {
            XposedBridge.log("$TAG showInAppSettingsDialog error: ${t.message}")
        }
    }

    private fun openCityPickerDialog(
        activity: Activity,
        cityInfoTv: TextView,
        subtitleToUpdate: TextView
    ) {
        Toast.makeText(activity, "טוען ערי IMS...", Toast.LENGTH_SHORT).show()
        Thread {
            val cities = ImsOnlyFetcher.loadAllCities().sortedBy { it.name }
            val labels = arrayOf(Prefs.DEFAULT_CITY_LABEL) + cities.map { "${it.name} (#${it.id})" }.toTypedArray()
            activity.runOnUiThread {
                val theme = if (isDarkMode(activity)) {
                    android.R.style.Theme_DeviceDefault_Dialog_Alert
                } else {
                    android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
                }
                AlertDialog.Builder(activity, theme)
                    .setTitle("בחר עיר מהשירות המטאורולוגי")
                    .setItems(labels) { _, which ->
                        if (which == 0) {
                            Prefs.saveConfig(activity, cityId = -1, cityName = Prefs.DEFAULT_CITY_LABEL, bustCache = true)
                            cityInfoTv.text = "עיר נבחרת: ${Prefs.DEFAULT_CITY_LABEL}"
                        } else {
                            val chosen = cities[which - 1]
                            val label = "${chosen.name} (#${chosen.id})"
                            Prefs.saveConfig(activity, cityId = chosen.id, cityName = label, bustCache = true)
                            cityInfoTv.text = "עיר נבחרת: $label"
                        }
                        ImsOnlyFetcher.clearForecastCache()
                        subtitleToUpdate.text = buildSubtitleText(Prefs.readConfig(activity))
                        Toast.makeText(activity, "נשמר! משוך לרענון במסך הראשי.", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        }.start()
    }
}
