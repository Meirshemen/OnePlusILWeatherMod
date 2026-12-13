package com.meir.oneplusilweather

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class MainHook : IXposedHookLoadPackage {

    companion object {
        private val TARGET_PACKAGES = setOf(
            "net.oneplus.weather",
            "com.coloros.weather.service"
        )
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName !in TARGET_PACKAGES) return

        XposedBridge.log("[OnePlusILWeather-IMS] Loaded in: ${lpparam.packageName}")

        // Preload IMS city list on background thread so lookups are instant
        Thread {
            val cities = ImsOnlyFetcher.loadAllCities()
            XposedBridge.log("[OnePlusILWeather-IMS] Loaded ${cities.size} IMS cities")
        }.start()
    }
}
