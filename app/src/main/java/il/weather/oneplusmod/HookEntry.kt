package il.weather.oneplusmod

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage

class HookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return

        XposedBridge.log("$TAG: Loaded v2.0.1 in ${lpparam.packageName} (process=${lpparam.processName})")

        runCatching { WeatherDataHook.install(lpparam) }
            .onFailure { XposedBridge.log("$TAG: WeatherDataHook install failed: ${it.message}") }
        runCatching { SettingsUiHook.install(lpparam) }
            .onFailure { XposedBridge.log("$TAG: SettingsUiHook install failed: ${it.message}") }
        runCatching { SearchHook.install(lpparam) }
            .onFailure { XposedBridge.log("$TAG: SearchHook install failed: ${it.message}") }
    }

    companion object {
        const val TARGET_PACKAGE = "net.oneplus.weather"
        const val TAG = "ILWeatherMod"
    }
}
