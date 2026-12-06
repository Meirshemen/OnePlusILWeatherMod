package il.weather.oneplusmod

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return

        XposedBridge.log("$TAG: Loaded v1.8.0 in ${lpparam.packageName} (process=${lpparam.processName})")

        WeatherDataHook.install(lpparam)
        SettingsUiHook.install(lpparam)
        SearchHook.install(lpparam)
    }

    companion object {
        const val TARGET_PACKAGE = "net.oneplus.weather"
        const val TAG = "ILWeatherMod"
    }
}
