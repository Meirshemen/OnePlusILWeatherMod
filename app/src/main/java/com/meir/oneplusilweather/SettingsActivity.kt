package com.meir.oneplusilweather

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {

    private var cities: List<ImsCity> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = Prefs.getWritablePrefs(this)
        val dp = resources.displayMetrics.density
        val pad = (20 * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = "OnePlus IL Weather (IMS Only)"
            textSize = 22f
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        root.addView(title)

        val enableSwitch = Switch(this).apply {
            text = "הפעל החלפת תחזית ל-IMS בלבד"
            textSize = 16f
            isChecked = prefs.getBoolean(Prefs.KEY_ENABLED, true)
            setPadding(0, (8 * dp).toInt(), 0, (16 * dp).toInt())
            setOnCheckedChangeListener { _, isChecked ->
                prefs.edit().putBoolean(Prefs.KEY_ENABLED, isChecked).apply()
            }
        }
        root.addView(enableSwitch)

        val cityLabel = TextView(this).apply {
            text = "בחר עיר מ-IMS (או אוטומטי לפי מיקום):"
            textSize = 15f
            setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
        }
        root.addView(cityLabel)

        val citySpinner = Spinner(this)
        root.addView(citySpinner)

        val debugSwitch = Switch(this).apply {
            text = "רישום לוגים מפורט ב-LSPosed"
            textSize = 15f
            isChecked = prefs.getBoolean(Prefs.KEY_DEBUG_LOG, true)
            setPadding(0, (18 * dp).toInt(), 0, (16 * dp).toInt())
            setOnCheckedChangeListener { _, isChecked ->
                prefs.edit().putBoolean(Prefs.KEY_DEBUG_LOG, isChecked).apply()
            }
        }
        root.addView(debugSwitch)

        val statusText = TextView(this).apply {
            text = "טוען רשימת ערים מ-IMS..."
            textSize = 14f
            setPadding(0, (10 * dp).toInt(), 0, (14 * dp).toInt())
        }
        root.addView(statusText)

        val testBtn = Button(this).apply {
            text = "בדיקת חיבור ומשיכת תחזית מ-IMS"
            setOnClickListener {
                statusText.text = "מושך תחזית חיה מ-IMS..."
                val selectedCityId = prefs.getInt(Prefs.KEY_CITY_ID, -1)
                Thread {
                    val forecast = if (selectedCityId > 0) {
                        ImsOnlyFetcher.fetchForecastByCityId(selectedCityId)
                    } else {
                        ImsOnlyFetcher.fetchForecast(32.0834, 34.8344) // Bnei Brak default for test
                    }
                    runOnUiThread {
                        if (forecast != null) {
                            val today = forecast.daily.firstOrNull()
                            val range = if (today != null) "${today.minTemp}°–${today.maxTemp}°" else ""
                            statusText.text = "הצלחה! ${forecast.cityName}: כעת ${forecast.currentTemp}° ($range) | ימים: ${forecast.daily.size}"
                        } else {
                            statusText.text = "שגיאה במשיכת נתונים מ-IMS. בדוק חיבור אינטרנט."
                        }
                    }
                }.start()
            }
        }
        root.addView(testBtn)

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        // Load IMS cities asynchronously for the spinner
        Thread {
            cities = ImsOnlyFetcher.loadAllCities().sortedBy { it.name }
            val labels = mutableListOf("אוטומטי (לפי קואורדינטות)")
            labels.addAll(cities.map { "${it.name} (#${it.id})" })

            val savedId = prefs.getInt(Prefs.KEY_CITY_ID, -1)
            val selectedIndex = if (savedId == -1) 0 else {
                val idx = cities.indexOfFirst { it.id == savedId }
                if (idx >= 0) idx + 1 else 0
            }

            runOnUiThread {
                statusText.text = "נטענו ${cities.size} ערים רשמיות מהשירות המטאורולוגי."
                val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
                citySpinner.adapter = adapter
                citySpinner.setSelection(selectedIndex, false)
                citySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                        val newCityId = if (pos == 0) -1 else cities[pos - 1].id
                        prefs.edit().putInt(Prefs.KEY_CITY_ID, newCityId).apply()
                        Toast.makeText(
                            this@SettingsActivity,
                            "נשמר! בצע עצירה כפויה לאפליקציית מזג האוויר לרענון.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
        }.start()
    }
}
