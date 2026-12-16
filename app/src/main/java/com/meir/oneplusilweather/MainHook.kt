package com.meir.oneplusilweather

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.lang.reflect.Modifier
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
            "weather", "forecast", "accuweather", "heytap", "coloros", "oneplus", "twc", "allawnos"
        )
        private val SKIP_URL_HINTS = listOf(
            "ims.gov.il", "/app/config", "/location/for-app", "analytics", "log"
        )
        private val LAT_REGEX = Pattern.compile("(?:lat|latitude)=([0-9.-]+)")
        private val LON_REGEX = Pattern.compile("(?:lon|lng|longitude)=([0-9.-]+)")
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName !in TARGET_PACKAGES) return

        val xsp = Prefs.getXSharedPreferences()
        val enabled = xsp.getBoolean(Prefs.KEY_ENABLED, true)
        val debug = xsp.getBoolean(Prefs.KEY_DEBUG_LOG, true)

        XposedBridge.log("$TAG Loaded v2.1 in: ${lpparam.packageName} (enabled=$enabled)")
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
        if (SKIP_URL_HINTS.any { lower.contains(it) }) return false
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
        return ImsOnlyFetcher.fetchForecast(32.0834, 34.8344)
    }

    /** Creates an OkHttp ResponseBody across OkHttp 3, OkHttp 4 Kotlin Companion, and R8-shrunk builds */
    private fun createOkHttpResponseBody(
        classLoader: ClassLoader,
        contentType: Any?,
        text: String
    ): Any? {
        val responseBodyCls = XposedHelpers.findClassIfExists("okhttp3.ResponseBody", classLoader) ?: return null
        val bytes = text.toByteArray(Charsets.UTF_8)

        fun tryInvokeOn(targetCls: Class<*>, instance: Any?): Any? {
            for (m in targetCls.declaredMethods) {
                if (instance == null && !Modifier.isStatic(m.modifiers)) continue
                if (!responseBodyCls.isAssignableFrom(m.returnType)) continue
                val p = m.parameterTypes
                if (p.size == 2) {
                    val p0 = p[0]
                    val p1 = p[1]
                    try {
                        m.isAccessible = true
                        when {
                            p0 == String::class.java -> return m.invoke(instance, text, contentType)
                            p1 == String::class.java -> return m.invoke(instance, contentType, text)
                            p0 == ByteArray::class.java -> return m.invoke(instance, bytes, contentType)
                            p1 == ByteArray::class.java -> return m.invoke(instance, contentType, bytes)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            return null
        }

        // 1. Try static methods on ResponseBody directly
        tryInvokeOn(responseBodyCls, null)?.let { return it }

        // 2. Try ResponseBody.Companion (OkHttp 4 Kotlin)
        try {
            val companionField = responseBodyCls.getDeclaredField("Companion")
            companionField.isAccessible = true
            val companionObj = companionField.get(null)
            if (companionObj != null) {
                tryInvokeOn(companionObj.javaClass, companionObj)?.let { return it }
            }
        } catch (_: Throwable) {
        }

        // 3. Fallback: okio.Buffer + create(MediaType, long, BufferedSource) or (BufferedSource, MediaType, long)
        try {
            val bufferCls = XposedHelpers.findClassIfExists("okio.Buffer", classLoader) ?: return null
            val buffer = bufferCls.getDeclaredConstructor().newInstance()
            XposedHelpers.callMethod(buffer, "write", bytes)

            val candidates = mutableListOf<Pair<Class<*>, Any?>>(responseBodyCls to null)
            try {
                val companionField = responseBodyCls.getDeclaredField("Companion")
                companionField.isAccessible = true
                companionField.get(null)?.let { candidates.add(it.javaClass to it) }
            } catch (_: Throwable) {
            }

            for ((cls, inst) in candidates) {
                for (m in cls.declaredMethods) {
                    if (inst == null && !Modifier.isStatic(m.modifiers)) continue
                    if (!responseBodyCls.isAssignableFrom(m.returnType)) continue
                    val p = m.parameterTypes
                    if (p.size == 3) {
                        try {
                            m.isAccessible = true
                            when {
                                p[1] == java.lang.Long.TYPE && p[2].isInstance(buffer) ->
                                    return m.invoke(inst, contentType, bytes.size.toLong(), buffer)
                                p[0].isInstance(buffer) && p[2] == java.lang.Long.TYPE ->
                                    return m.invoke(inst, buffer, contentType, bytes.size.toLong())
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        return null
    }

    private fun hookHttpUrlConnection(debug: Boolean) {
        try {
            XposedBridge.hookAllMethods(
                HttpURLConnection::class.java,
                "getInputStream",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val conn = param.thisObject as? HttpURLConnection ?: return
                            val url = conn.url?.toString() ?: return
                            if (!isWeatherRequest(url)) return

                            val origStream = param.result as? InputStream ?: return
                            val rawBytes = origStream.readBytes()
                            val rawText = String(rawBytes, Charsets.UTF_8)

                            if (debug) {
                                XposedBridge.log("$TAG [HttpURLConnection] $url -> ${rawText.take(220)}")
                            }

                            val ims = getImsForecastForUrl(url)
                            val patched = if (ims != null) JsonPatcher.patchWeatherJson(rawText, ims) else null

                            if (patched != null) {
                                XposedBridge.log("$TAG Patched JSON with IMS (${ims?.cityName}, ${ims?.currentTemp}°)")
                                param.result = ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8))
                            } else {
                                param.result = ByteArrayInputStream(rawBytes)
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG HttpURLConnection safe-catch: ${t.message}")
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
                            try {
                                val response = param.result ?: return
                                val request = XposedHelpers.callMethod(response, "request") ?: return
                                val url = XposedHelpers.callMethod(request, "url")?.toString() ?: return
                                if (!isWeatherRequest(url)) return

                                val body = XposedHelpers.callMethod(response, "body") ?: return
                                val contentType = XposedHelpers.callMethod(body, "contentType")
                                val rawText = XposedHelpers.callMethod(body, "string") as? String ?: return

                                if (debug) {
                                    XposedBridge.log("$TAG [OkHttp] $url -> ${rawText.take(220)}")
                                }

                                val ims = getImsForecastForUrl(url)
                                val patched = if (ims != null) JsonPatcher.patchWeatherJson(rawText, ims) else null
                                val finalText = patched ?: rawText

                                if (patched != null) {
                                    XposedBridge.log("$TAG [OkHttp] Patched JSON with IMS (${ims?.cityName}, ${ims?.currentTemp}°)")
                                }

                                val newBody = createOkHttpResponseBody(classLoader, contentType, finalText)
                                if (newBody != null) {
                                    val builder = XposedHelpers.callMethod(response, "newBuilder")
                                    XposedHelpers.callMethod(builder, "body", newBody)
                                    param.result = XposedHelpers.callMethod(builder, "build")
                                } else {
                                    XposedBridge.log("$TAG [OkHttp] Failed to rebuild ResponseBody")
                                }
                            } catch (t: Throwable) {
                                XposedBridge.log("$TAG [OkHttp] safe-catch: ${t.message}")
                            }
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
