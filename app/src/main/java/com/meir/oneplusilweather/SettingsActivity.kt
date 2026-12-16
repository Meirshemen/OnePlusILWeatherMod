package com.meir.oneplusilweather

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    private var cities: List<ImsCity> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cfg = Prefs.readConfig(this)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        fun cardBg(): GradientDrawable = GradientDrawable().apply {
            setColor(Color.parseColor("#1E1E1E"))
            cornerRadius = px(14).toFloat()
        }

        fun buttonBg(): GradientDrawable = GradientDrawable().apply {
            setColor(Color.parseColor("#2962FF"))
            cornerRadius = px(12).toFloat()
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            fitsSystemWindows = true
            setPadding(px(18), px(42), px(18), px(28))
            layoutDirection = LinearLayout.LAYOUT_DIRECTION_RTL
        }

        val title = TextView(this).apply {
            text = "OnePlus IL Weather (IMS)"
            textSize = 24f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, px(4))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "גרסה 2.6-IMS • השירות המטאורולוגי הישראלי בלבד (זמין גם בהגדרות אפליקציית מזג האוויר)"
            textSize = 13f
            setTextColor(Color.parseColor("#AAAAAA"))
            setPadding(0, 0, 0, px(20))
        }
        root.addView(subtitle)

        val toggleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(px(16), px(14), px(16), px(14))
        }

        val enableSwitch = Switch(this).apply {
            text = "הפעל תחזית IMS בלבד"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = cfg.enabled
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, px(6), 0, px(14))
            setOnCheckedChangeListener { _, isChecked ->
                Prefs.saveConfig(this@SettingsActivity, enabled = isChecked, bustCache = true)
            }
        }
        toggleCard.addView(enableSwitch)

        val debugSwitch = Switch(this).apply {
            text = "לוגים מפורטים ב-LSPosed"
            textSize = 15f
            setTextColor(Color.parseColor("#DDDDDD"))
            isChecked = cfg.debugLog
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(0, px(6), 0, px(6))
            setOnCheckedChangeListener { _, isChecked ->
                Prefs.saveConfig(this@SettingsActivity, debugLog = isChecked)
            }
        }
        toggleCard.addView(debugSwitch)
        root.addView(toggleCard)

        val cityCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(px(16), px(14), px(16), px(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(14) }
        }

        val cityHeader = TextView(this).apply {
            text = "מצב עיר ב-IMS"
            textSize = 14f
            setTextColor(Color.parseColor("#AAAAAA"))
        }
        cityCard.addView(cityHeader)

        val selectedCityText = TextView(this).apply {
            text = cfg.cityName
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, px(4), 0, px(12))
        }
        cityCard.addView(selectedCityText)

        val pickCityBtn = Button(this).apply {
            text = "בחר עיר מרשימת IMS..."
            textSize = 15f
            setTextColor(Color.WHITE)
            background = buttonBg()
            isAllCaps = false
            setPadding(px(12), px(10), px(12), px(10))
            setOnClickListener {
                if (cities.isEmpty()) {
                    Toast.makeText(this@SettingsActivity, "רשימת הערים עדיין נטענת...", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val labels = arrayOf(Prefs.DEFAULT_CITY_LABEL) + cities.map { "${it.name} (#${it.id})" }.toTypedArray()
                AlertDialog.Builder(this@SettingsActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("בחר עיר מהשירות המטאורולוגי")
                    .setItems(labels) { _, which ->
                        if (which == 0) {
                            Prefs.saveConfig(this@SettingsActivity, cityId = -1, cityName = Prefs.DEFAULT_CITY_LABEL, bustCache = true)
                            selectedCityText.text = Prefs.DEFAULT_CITY_LABEL
                        } else {
                            val chosen = cities[which - 1]
                            val label = "${chosen.name} (#${chosen.id})"
                            Prefs.saveConfig(this@SettingsActivity, cityId = chosen.id, cityName = label, bustCache = true)
                            selectedCityText.text = label
                        }
                        Toast.makeText(
                            this@SettingsActivity,
                            "נשמר! רענן את אפליקציית מזג האוויר.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    .show()
            }
        }
        cityCard.addView(pickCityBtn)
        root.addView(cityCard)

        val testCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(px(16), px(14), px(16), px(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(14) }
        }

        val statusText = TextView(this).apply {
            text = "טוען רשימת ערים מ-IMS..."
            textSize = 14f
            setTextColor(Color.parseColor("#80D8FF"))
            gravity = Gravity.START
            setPadding(0, 0, 0, px(12))
        }
        testCard.addView(statusText)

        val testBtn = Button(this).apply {
            text = "בדיקת חיבור ומשיכת תחזית חיה"
            textSize = 15f
            setTextColor(Color.WHITE)
            background = buttonBg()
            isAllCaps = false
            setPadding(px(12), px(10), px(12), px(10))
            setOnClickListener {
                statusText.text = "מושך תחזית חיה מ-IMS..."
                val curCfg = Prefs.readConfig(this@SettingsActivity)
                Thread {
                    val forecast = if (curCfg.cityId > 0) {
                        ImsOnlyFetcher.fetchForecastByCityId(curCfg.cityId, forceRefresh = true)
                    } else {
                        ImsOnlyFetcher.fetchForecast(32.0834, 34.8344, forceRefresh = true)
                    }
                    runOnUiThread {
                        if (forecast != null) {
                            val today = forecast.daily.firstOrNull()
                            val minStr = today?.minTemp?.toString() ?: "-"
                            val maxStr = today?.maxTemp?.toString() ?: "-"
                            val range = if (today != null) "${minStr}°–${maxStr}°" else ""
                            statusText.text = "הצלחה! ${forecast.cityName}: כעת ${forecast.currentTemp}° ($range) | ימים: ${forecast.daily.size}"
                        } else {
                            val errMsg = ImsOnlyFetcher.lastError ?: "לא ידוע"
                            statusText.text = "שגיאה מ-IMS: $errMsg"
                        }
                    }
                }.start()
            }
        }
        testCard.addView(testBtn)
        root.addView(testCard)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
            isFillViewport = true
            addView(root)
        }
        setContentView(scroll)

        Thread {
            cities = ImsOnlyFetcher.loadAllCities().sortedBy { it.name }
            runOnUiThread {
                if (statusText.text.startsWith("טוען")) {
                    statusText.text = "נטענו ${cities.size} ערים רשמיות מהשירות המטאורולוגי."
                }
            }
        }.start()
    }
}
