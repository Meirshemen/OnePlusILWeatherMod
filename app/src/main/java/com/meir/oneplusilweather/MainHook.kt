package com.meir.oneplusilweather

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.regex.Pattern

class MainHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[OnePlusILWeather-IMS]"
        private val TARGET_PACKAGES = setOf(
            "net.oneplus.weather",
            "com.coloros.weather.service"
        )
        private val WEATHER_URL_HINTS = listOf(
            "weather", "forecast", "accuweather", "heytap", "coloros", "oneplus", "twc"
        )
        private val LAT_REGEX = Pattern.compile("(?:lat|latitude)=([0-9.-]+)")
        private val LON_REGEX = Pattern.compile("(?:lon|lng|longitude)=([0-9.-]+)")
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName !in TARGET_PACKAGES) return

        val xsp = Prefs.getXSharedPreferences()
        val enabled = xsp.getBoolean(Prefs.KEY_ENABLED, true)
        val debug = xsp.getBoolean(Prefs.KEY_DEBUG_LOG, true)

        XposedBridge.log("$TAG Loaded in: ${lpparam.packageName} (enabled=$enabled)")
        if (!enabled) return

        Thread {
            val cities = ImsOnlyFetcher.loadAllCities()
            XposedBridge.log("$TAG Loaded ${cities.size} IMS cities")
        }.start()

        hookHttpUrlConnection(debug)
        hookOkHttp(lpparam.classLoader, debug)
    }

    private fun isWeatherRequest(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("ims.gov.il")) return false
        return WEATHER_URL_HINTS.any { lower.contains(it) }
    }

    private fun getImsForecastForUrl(url: String): ImsForecast? {
        val xsp = Prefs.getXSharedPreferences()
        val fixedCityId = xsp.getInt(Prefs.KEY_CITY_ID, -1)
        if (fixedCityId > 0) {
            return ImsOnlyFetcher.fetchForecastByCityId(fixedCityId)
        }

        val latMatcher = LAT_REGEX.matcher(url)
        val lonMatcher = LON_REGEX.matcher(url)
        if (latMatcher.find() && lonMatcher.find()) {
            val lat = latMatcher.group(1)?.toDoubleOrNull()
            val lon = lonMatcher.group(1)?.toDoubleOrNull()
            if (lat != null && lon != null) {
                return ImsOnlyFetcher.fetchForecast(lat, lon)
            }
        }
        // Default to Bnei Brak / Tel Aviv area if URL has no coordinates
        return ImsOnlyFetcher.fetchForecast(32.0834, 34.8344)
    }

    private fun hookHttpUrlConnection(debug: Boolean) {
        try {
            XposedBridge.hookAllMethods(
                HttpURLConnection::class.java,
                "getInputStream",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val conn = param.thisObject as? HttpURLConnection ?: return
                        val url = conn.url?.toString() ?: return
                        if (!isWeatherRequest(url)) return

                        val origStream = param.result as? InputStream ?: return
                        val rawBytes = origStream.readBytes()
                        val rawText = String(rawBytes, Charsets.UTF_8)

                        if (debug) {
                            XposedBridge.log("$TAG [HttpURLConnection] Intercepted: $url (${rawText.length} chars)")
                        }

                        val ims = getImsForecastForUrl(url)
                        val patched = if (ims != null) JsonPatcher.patchWeatherJson(rawText, ims) else null

                        if (patched != null) {
                            XposedBridge.log("$TAG Patched JSON with IMS (${ims?.cityName}, ${ims?.currentTemp}°)")
                            param.result = ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8))
                        } else {
                            param.result = ByteArrayInputStream(rawBytes)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG HttpURLConnection hook error: ${t.message}")
        }
    }

    private fun hookOkHttp(classLoader: ClassLoader, debug: Boolean) {
        val candidateClasses = listOf(
            "okhttp3.RealCall",
            "okhttp3.internal.connection.RealCall"
        )
        for (clsName in candidateClasses) {
            try {
                val realCallCls = XposedHelpers.findClassIfExists(clsName, classLoader) ?: continue
                XposedBridge.hookAllMethods(
                    realCallCls,
                    "execute",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val response = param.result ?: return
                            val request = XposedHelpers.callMethod(response, "request") ?: return
                            val url = XposedHelpers.callMethod(request, "url")?.toString() ?: return
                            if (!isWeatherRequest(url)) return

                            if (debug) {
                                XposedBridge.log("$TAG [OkHttp] Intercepted: $url")
                            }

                            val body = XposedHelpers.callMethod(response, "body") ?: return
                            val contentType = XposedHelpers.callMethod(body, "contentType")
                            val rawText = XposedHelpers.callMethod(body, "string") as? String ?: return

                            val ims = getImsForecastForUrl(url)
                            val patched = if (ims != null) JsonPatcher.patchWeatherJson(rawText, ims) else null
                            val finalText = patched ?: rawText

                            if (patched != null) {
                                XposedBridge.log("$TAG [OkHttp] Patched JSON with IMS (${ims?.cityName}, ${ims?.currentTemp}°)")
                            }

                            val responseBodyCls = XposedHelpers.findClass("okhttp3.ResponseBody", classLoader)
                            val newBody = XposedHelpers.callStaticMethod(
                                responseBodyCls,
                                "create",
                                contentType,
                                finalText
                            )
                            val builder = XposedHelpers.callMethod(response, "newBuilder")
                            XposedHelpers.callMethod(builder, "body", newBody)
                            param.result = XposedHelpers.callMethod(builder, "build")
                        }
                    }
                )
                XposedBridge.log("$TAG Hooked OkHttp class: $clsName")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG OkHttp hook error ($clsName): ${t.message}")
            }
        }
    }
}
