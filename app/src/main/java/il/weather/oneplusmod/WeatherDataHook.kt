package il.weather.oneplusmod

import android.app.ActivityManager
import android.app.AndroidAppHelper
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object WeatherDataHook {

    private const val CLASS_BASE_DATA_SOURCE = "com.oplus.weather.service.network.datasource.WeatherInfoBaseDataSource"
    private const val CLASS_DATA_SOURCE = "com.oplus.weather.service.network.datasource.WeatherInfoDataSource"
    private const val CLASS_CITY_BEAN = "com.oplus.weather.service.network.CityInfoBean"
    private const val CLASS_ATTEND_CITY = "com.oplus.weather.service.room.entities.IAttendCity"
    private const val CLASS_WEATHER_BEAN = "com.oplus.weather.service.network.WeatherInfoBean"

    private const val CLASS_PREVIEW_DATA_SOURCE = "com.oplus.weather.service.network.datasource.WeatherInfoPreviewDataSource"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeToast: Toast? = null
    private val customIlKeyByInstance = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, String>())

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val dataSourceCls = XposedHelpers.findClassIfExists(CLASS_DATA_SOURCE, lpparam.classLoader)
        if (dataSourceCls == null) {
            XposedBridge.log("${HookEntry.TAG}: Could not find $CLASS_DATA_SOURCE")
            return
        }

        // Bypass HeyTap MD5 delta-cache so pull-to-refresh always returns fresh full data
        XposedBridge.hookAllMethods(dataSourceCls, "addMd5Params", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                param.result = null
            }
        })

        val baseDsCls = XposedHelpers.findClassIfExists(CLASS_BASE_DATA_SOURCE, lpparam.classLoader)
        if (baseDsCls != null) {
            XposedBridge.hookAllMethods(baseDsCls, "startRequestWeatherInfo", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        XposedHelpers.setBooleanField(param.thisObject, "forceUpdate", true)
                        val md5Map = XposedHelpers.getObjectField(param.thisObject, "paramsMd5") as? MutableMap<*, *>
                        md5Map?.clear()
                    } catch (_: Throwable) {
                    }
                }
            })
        }

        val cityBeanCls = XposedHelpers.findClassIfExists(CLASS_CITY_BEAN, lpparam.classLoader)
        val attendCityCls = XposedHelpers.findClassIfExists(CLASS_ATTEND_CITY, lpparam.classLoader)
        val weatherBeanCls = XposedHelpers.findClassIfExists(CLASS_WEATHER_BEAN, lpparam.classLoader)

        XposedBridge.hookAllMethods(dataSourceCls, "processWeatherInfo", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    handleProcessWeatherInfo(param.args, cityBeanCls, attendCityCls, weatherBeanCls)
                } catch (t: Throwable) {
                    XposedBridge.log("${HookEntry.TAG}: processWeatherInfo hook error: ${t.stackTraceToString()}")
                }
            }
        })

        // Crash-guard: if an invalid weather icon ID (-1 / 0xffffffff) was previously cached in Room DB,
        // catch Resources.NotFoundException in DailyTemperatureLineChartView.getWeatherIconHeightPx so app opens cleanly
        val chartCls = XposedHelpers.findClassIfExists(
            "com.oplus.weather.widget.DailyTemperatureLineChartView",
            lpparam.classLoader
        )
        if (chartCls != null) {
            XposedBridge.hookAllMethods(chartCls, "getWeatherIconHeightPx", object : de.robv.android.xposed.XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any {
                    return try {
                        XposedBridge.invokeOriginalMethod(param.method, param.thisObject, param.args)
                    } catch (t: Throwable) {
                        XposedBridge.log("${HookEntry.TAG}: Guarded getWeatherIconHeightPx crash: ${t.message}")
                        64f
                    }
                }
            })
        }

        // Bridge custom "IL_<lat>_<lon>" cities (added via our Hebrew search) through HeyTap
        // by substituting a real cached template locationKey on the outgoing request, then patching
        // with IMS + ECMWF for the exact custom coordinates in both Preview and Main DataSource.
        if (baseDsCls != null) {
            XposedBridge.hookAllMethods(baseDsCls, "handlerLocationKey", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val raw = param.result as? String ?: return
                        if (!raw.contains("IL_")) return
                        val context = AndroidAppHelper.currentApplication() ?: return
                        val templateKey = ModConfig.getTemplateLocationKey(context) ?: return

                        val parts = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        val firstCustom = parts.firstOrNull { it.startsWith("IL_") } ?: return
                        // Only record for resolveAttendCity redirect when templateKey itself wasn't already requested
                        if (!parts.contains(templateKey)) {
                            customIlKeyByInstance[param.thisObject] = firstCustom
                        }

                        val replaced = parts.map { if (it.startsWith("IL_")) templateKey else it }
                            .distinct()
                            .joinToString(",")
                        param.result = replaced
                        XposedBridge.log("${HookEntry.TAG}: Bridged custom key $firstCustom -> $templateKey for request")
                    } catch (_: Throwable) {
                    }
                }
            })
        }

        // Hook Preview DataSource so tapping a searched Israeli city loads real IMS + ECMWF preview
        // AND keeps the searched city's real name & unique IL_ locationKey (so top title is correct & "הוסף" works!)
        val previewCls = XposedHelpers.findClassIfExists(CLASS_PREVIEW_DATA_SOURCE, lpparam.classLoader)
        if (previewCls != null) {
            XposedBridge.hookAllMethods(previewCls, "transformWeatherInfoBeanToAttendFullWeather", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        val customKey = customIlKeyByInstance[param.thisObject] ?: return
                        val coords = parseCustomIlKey(customKey) ?: return
                        val weatherBean = param.args.firstOrNull { it != null && (weatherBeanCls?.isInstance(it) == true || it.javaClass.name == CLASS_WEATHER_BEAN) } ?: return
                        val context = AndroidAppHelper.currentApplication() ?: return
                        val mode = ModConfig.getDefaultMode(context).let {
                            if (it == WeatherSourceMode.ORIGINAL) WeatherSourceMode.IMS_HYBRID else it
                        }
                        val forecast = WeatherFetcher.fetch(coords.first, coords.second, mode) ?: return
                        patchWeatherInfoBean(weatherBean, forecast)
                        XposedBridge.log("${HookEntry.TAG}: Patched Preview weather for $customKey with ${forecast.sourceName}")
                    } catch (t: Throwable) {
                        XposedBridge.log("${HookEntry.TAG}: Preview patch error: ${t.message}")
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val customKey = customIlKeyByInstance[param.thisObject] ?: return
                        val res = param.result ?: return
                        if (res.javaClass.name != "com.oplus.weather.service.room.entities.cross.AttendFullWeather") return
                        val context = AndroidAppHelper.currentApplication() ?: return
                        val meta = resolveCustomCityMeta(param.thisObject, context, customKey) ?: return
                        restoreCustomCityIdentity(res, meta)
                    } catch (t: Throwable) {
                        XposedBridge.log("${HookEntry.TAG}: Preview identity restore error: ${t.message}")
                    }
                }
            })

            XposedBridge.hookAllMethods(previewCls, "parsePreviewItems", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val customKey = customIlKeyByInstance[param.thisObject] ?: return
                        val context = AndroidAppHelper.currentApplication() ?: return
                        val meta = resolveCustomCityMeta(param.thisObject, context, customKey) ?: return
                        val list = param.result as? List<*> ?: return
                        for (item in list) {
                            if (item == null) continue
                            restoreCityBeanIdentity(item, meta)
                            // Also check inside Kotlin Pair or wrapper fields
                            for (getter in arrayOf("getFirst", "getSecond", "getCityInfoBean", "getCityInfo")) {
                                try {
                                    val nested = XposedHelpers.callMethod(item, getter)
                                    if (nested != null) restoreCityBeanIdentity(nested, meta)
                                } catch (_: Throwable) {}
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            })
        }

        // Hook resolveAttendCity so custom IL_ cities bridged via templateKey resolve back to the custom saved city
        XposedBridge.hookAllMethods(dataSourceCls, "resolveAttendCity", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    val customKey = customIlKeyByInstance[param.thisObject] ?: return
                    val found = XposedHelpers.callMethod(param.thisObject, "findAttendCityByRequestLocationKey", customKey)
                    if (found != null) {
                        param.result = found
                    }
                } catch (_: Throwable) {
                }
            }
        })

        // Hook getTimeZone() and getTimezoneId() directly on AttendCity entities so
        // already-saved cities in Israel (like Jerusalem Governorate stored with UTC+3 / Asia/Hebron)
        // ALWAYS display exact Israel time (Asia/Jerusalem, UTC+2 winter / UTC+3 summer) everywhere in UI
        installIsraelTimezoneHooks(lpparam.classLoader)

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_DATA_SOURCE (v2.0.0)")
    }

    private fun handleProcessWeatherInfo(
        args: Array<Any?>,
        cityBeanCls: Class<*>?,
        attendCityCls: Class<*>?,
        weatherBeanCls: Class<*>?
    ) {
        val context = AndroidAppHelper.currentApplication() ?: return

        val cityBean = args.firstOrNull { it != null && (cityBeanCls?.isInstance(it) == true || it.javaClass.name == CLASS_CITY_BEAN) }
        val attendCity = args.firstOrNull { it != null && (attendCityCls?.isInstance(it) == true || it.javaClass.name.contains("AttendCity")) }
        val weatherBean = args.firstOrNull { it != null && (weatherBeanCls?.isInstance(it) == true || it.javaClass.name == CLASS_WEATHER_BEAN) } ?: return

        val cityName = extractNonBlank(attendCity, "cityName")
            ?: extractNonBlank(cityBean, "cityName")
            ?: extractNonBlank(attendCity, "placeName")
            ?: extractNonBlank(cityBean, "placeName")
            ?: extractNonBlank(attendCity, "secondaryName")
            ?: extractNonBlank(cityBean, "secondaryName")
            ?: extractNonBlank(attendCity, "regionName")
            ?: extractNonBlank(cityBean, "regionName")
            ?: extractNonBlank(attendCity, "cityNameEn")
            ?: extractNonBlank(cityBean, "cityNameEn")
            ?: "Unknown"

        val cityNameEn = extractNonBlank(cityBean, "cityNameEn")
            ?: extractNonBlank(attendCity, "cityNameEn")
            ?: extractNonBlank(cityBean, "enName")
            ?: extractNonBlank(attendCity, "cityName")
            ?: cityName

        var countryCode = extractNonBlank(attendCity, "countryCode")
            ?: extractNonBlank(cityBean, "countryID")
        val countryName = extractNonBlank(cityBean, "countryName")
            ?: extractNonBlank(attendCity, "countryName")
            ?: extractNonBlank(cityBean, "countryEnName")

        // 1. Try non-zero latitude/longitude from CityInfoBean, then IAttendCity
        var lat = extractNonZeroDouble(cityBean, "latitude")
            ?: extractNonZeroDouble(attendCity, "latitude")
        var lon = extractNonZeroDouble(cityBean, "longitude")
            ?: extractNonZeroDouble(attendCity, "longitude")

        // 2. Fallback: decode geoHash (often populated for manually added cities)
        if (lat == null || lon == null) {
            val gh = extractNonBlank(cityBean, "geoHash") ?: extractNonBlank(attendCity, "geoHash")
            val decoded = WeatherFetcher.decodeGeoHash(gh)
            if (decoded != null) {
                lat = decoded.first
                lon = decoded.second
            }
        }

        // 3. Fallback: geocode by city name via Open-Meteo Geocoding API (handles Hebrew & "District" names)
        if (lat == null || lon == null) {
            val geo = WeatherFetcher.geocodeCity(cityNameEn) ?: WeatherFetcher.geocodeCity(cityName)
            if (geo != null) {
                lat = geo.first
                lon = geo.second
                if (countryCode == null) countryCode = geo.third
            }
        }

        if (lat == null || lon == null) {
            XposedBridge.log("${HookEntry.TAG}: [$cityName] could not resolve coordinates, skipping")
            return
        }

        val cityKey = extractNonBlank(attendCity, "locationKey")
            ?: extractNonBlank(cityBean, "locationKey")
            ?: String.format(Locale.US, "%.2f_%.2f", lat, lon)
        if (!cityKey.startsWith("IL_") && !cityKey.contains("_")) {
            ModConfig.setTemplateLocationKey(context, cityKey)
        } else {
            extractNonBlank(cityBean, "locationKey")?.let {
                if (!it.startsWith("IL_")) ModConfig.setTemplateLocationKey(context, it)
            }
        }

        val inIsrael = ModConfig.isInIsrael(lat, lon, countryCode, countryName)
        if (inIsrael) {
            fixIsraelTimezone(cityBean, attendCity)
        }
        ModConfig.recordCity(context, KnownCity(cityKey, cityName, lat, lon, inIsrael))

        val mode = ModConfig.resolveEffectiveMode(context, cityKey, lat, lon, countryCode, countryName)
        if (mode == WeatherSourceMode.ORIGINAL) {
            val status = "$cityName: מקור מקורי (OnePlus)"
            ModConfig.setLastStatus(context, status)
            showForegroundToast(context, status)
            XposedBridge.log("${HookEntry.TAG}: [$cityName] using ORIGINAL OnePlus source")
            return
        }

        val forecast = WeatherFetcher.fetch(lat, lon, mode)
        if (forecast == null) {
            val status = "$cityName: שגיאת רשת — נשמר מקור מקורי"
            ModConfig.setLastStatus(context, status)
            XposedBridge.log("${HookEntry.TAG}: [$cityName] fetch failed, keeping original data")
            return
        }

        patchWeatherInfoBean(weatherBean, forecast)
        val status = "$cityName: ${forecast.sourceName} (${forecast.current.tempC.roundToInt()}°)"
        ModConfig.setLastStatus(context, status)
        showForegroundToast(context, status)
        XposedBridge.log("${HookEntry.TAG}: [$cityName] patched with ${forecast.sourceName} (temp=${forecast.current.tempC}C)")
    }

    /**
     * Only shows Toast when OnePlus Weather is in the foreground (never during background widget syncs),
     * and cancels any previous queued Toast so multi-city refresh stays clean.
     */
    private fun showForegroundToast(context: Context, msg: String) {
        if (!ModConfig.isShowToast(context)) return
        if (!isAppInForeground()) return
        mainHandler.post {
            try {
                activeToast?.cancel()
                activeToast = Toast.makeText(context, msg, Toast.LENGTH_SHORT)
                activeToast?.show()
            } catch (_: Throwable) {
            }
        }
    }

    private fun isAppInForeground(): Boolean {
        return try {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        } catch (_: Throwable) {
            false
        }
    }

    private fun patchWeatherInfoBean(weatherBean: Any, forecast: UnifiedForecast) {
        val summary = XposedHelpers.getObjectField(weatherBean, "weatherSummaryResult") ?: return
        val nowSec = System.currentTimeMillis() / 1000L

        // 1. Patch ObserveBean (current conditions)
        val observe = XposedHelpers.getObjectField(summary, "observeBean")
        if (observe != null) {
            val c = forecast.current
            XposedHelpers.setObjectField(observe, "temp", java.lang.Double.valueOf(c.tempC))
            XposedHelpers.setObjectField(observe, "bodyTemp", java.lang.Double.valueOf(c.feelsLikeC))
            XposedHelpers.setObjectField(observe, "humidity", Integer.valueOf(c.humidity))
            XposedHelpers.setObjectField(observe, "pressure", java.lang.Float.valueOf(c.pressureHpa))
            XposedHelpers.setObjectField(observe, "windSpeed", Integer.valueOf(c.windSpeedKmh))
            XposedHelpers.setObjectField(observe, "windDegree", Integer.valueOf(c.windDegree))
            XposedHelpers.setObjectField(observe, "windPower", Integer.valueOf(c.windPower))
            XposedHelpers.setObjectField(observe, "uvIndex", Integer.valueOf(c.uvIndex))
            val origVis = XposedHelpers.getObjectField(observe, "visibility") as? Int
            val visVal = if (origVis == null || origVis >= 100) c.visibilityKm * 1000 else c.visibilityKm
            XposedHelpers.setObjectField(observe, "visibility", Integer.valueOf(visVal))
            // Preserve OnePlus weatherIcon / localWeatherCode to prevent invalid drawable resource IDs (#0xffffffff)
            if (c.weatherCode in 1..18) {
                XposedHelpers.setObjectField(observe, "weatherCode", Integer.valueOf(c.weatherCode))
            }

            val origTs = XposedHelpers.getObjectField(observe, "forecastTimeSeconds") as? Long
            val tsVal = if (origTs != null && origTs > 10_000_000_000L) nowSec * 1000L else nowSec
            XposedHelpers.setObjectField(observe, "forecastTimeSeconds", java.lang.Long.valueOf(tsVal))
        }

        // 2. Patch HourlyForecastInfoBean aligned by timestamp (falls back to index)
        val hourlyInfo = XposedHelpers.getObjectField(summary, "hourlyForecast")
        if (hourlyInfo != null) {
            @Suppress("UNCHECKED_CAST")
            val existingHourly = XposedHelpers.getObjectField(hourlyInfo, "hourlyForecast") as? List<Any?>
            if (!existingHourly.isNullOrEmpty() && forecast.hourly.isNotEmpty()) {
                for (i in existingHourly.indices) {
                    val bean = existingHourly[i] ?: continue
                    val beanTimeRaw = XposedHelpers.getObjectField(bean, "time") as? Long
                    val beanTimeSec = beanTimeRaw?.let { if (it > 10_000_000_000L) it / 1000L else it }
                    val h = if (beanTimeSec != null) {
                        forecast.hourly.minByOrNull { abs(it.timeSec - beanTimeSec) }
                            ?.takeIf { abs(it.timeSec - beanTimeSec) <= 3600L }
                    } else {
                        null
                    } ?: forecast.hourly.getOrNull(i) ?: continue

                    XposedHelpers.setObjectField(bean, "temp", java.lang.Double.valueOf(h.tempC))
                    XposedHelpers.setObjectField(bean, "relativeHumidity", Integer.valueOf(h.humidity))
                    XposedHelpers.setIntField(bean, "precipitationProbability", h.precipProb)
                    XposedHelpers.setObjectField(bean, "rainProbability", Integer.valueOf(h.precipProb))
                    XposedHelpers.setObjectField(bean, "rainPrecipitation", java.lang.Float.valueOf(h.rainMm))
                    XposedHelpers.setObjectField(bean, "snowPrecipitation", java.lang.Float.valueOf(h.snowMm))
                    if (h.weatherCode in 1..18) {
                        XposedHelpers.setObjectField(bean, "weatherCode", Integer.valueOf(h.weatherCode))
                    }
                    XposedHelpers.setObjectField(bean, "windSpeed", Integer.valueOf(h.windSpeedKmh))
                    XposedHelpers.setObjectField(bean, "windDegrees", Integer.valueOf(h.windDegree))
                    XposedHelpers.setObjectField(bean, "uvIndex", Integer.valueOf(h.uvIndex))
                }
            }
        }

        // 3. Patch DailyForecastInfoBean aligned by calendar date (falls back to index)
        val dailyInfo = XposedHelpers.getObjectField(summary, "dailyForecast")
        if (dailyInfo != null) {
            @Suppress("UNCHECKED_CAST")
            val existingDaily = XposedHelpers.getObjectField(dailyInfo, "dailyForecast") as? List<Any?>
            if (!existingDaily.isNullOrEmpty() && forecast.daily.isNotEmpty()) {
                val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                val dailyByDate = forecast.daily.associateBy { dayFmt.format(Date(it.timeSec * 1000L)) }

                for (i in existingDaily.indices) {
                    val bean = existingDaily[i] ?: continue
                    val beanTimeRaw = XposedHelpers.getObjectField(bean, "time") as? Long
                    val beanDateStr = beanTimeRaw?.let {
                        val ms = if (it > 10_000_000_000L) it else it * 1000L
                        dayFmt.format(Date(ms))
                    }
                    val d = (if (beanDateStr != null) dailyByDate[beanDateStr] else null)
                        ?: forecast.daily.getOrNull(i)
                        ?: continue

                    XposedHelpers.setObjectField(bean, "tempMax", java.lang.Double.valueOf(d.tempMaxC))
                    XposedHelpers.setObjectField(bean, "tempMin", java.lang.Double.valueOf(d.tempMinC))
                    // Keep dayIcon / nightIcon / localWeatherCode intact so DailyTemperatureLineChartView never gets resource ID -1
                    if (d.weatherCode in 1..18) {
                        XposedHelpers.setObjectField(bean, "dayCode", Integer.valueOf(d.weatherCode))
                        XposedHelpers.setObjectField(bean, "nightCode", Integer.valueOf(d.weatherCode))
                    }
                    XposedHelpers.setIntField(bean, "precipitationProbability", d.precipProb)
                    XposedHelpers.setObjectField(bean, "dayWindSpeed", Integer.valueOf(d.windSpeedKmh))
                    XposedHelpers.setObjectField(bean, "dayWindDegree", Integer.valueOf(d.windDegree))
                    XposedHelpers.setObjectField(bean, "dayWindPower", Integer.valueOf(WeatherCodeMapper.windKmhToBeaufort(d.windSpeedKmh.toDouble())))
                    XposedHelpers.setObjectField(bean, "uvIndex", Integer.valueOf(d.uvIndex))

                    val origSunrise = XposedHelpers.getObjectField(bean, "sunriseTime") as? Long
                    val factor = if (origSunrise == null || origSunrise > 10_000_000_000L) 1000L else 1L
                    if (d.sunriseSec > 0L) {
                        XposedHelpers.setObjectField(bean, "sunriseTime", java.lang.Long.valueOf(d.sunriseSec * factor))
                    }
                    if (d.sunsetSec > 0L) {
                        XposedHelpers.setObjectField(bean, "sunsetTime", java.lang.Long.valueOf(d.sunsetSec * factor))
                    }
                }
            }
        }
    }

    private fun readProperty(obj: Any?, field: String): Any? {
        if (obj == null) return null
        val getter = "get" + field.replaceFirstChar { it.uppercaseChar() }
        // Call Kotlin getter first (essential for CompositionAttendCity which delegates getters to inner entities)
        try {
            val v = XposedHelpers.callMethod(obj, getter)
            if (v != null) return v
        } catch (_: Throwable) {
        }
        return try {
            XposedHelpers.getObjectField(obj, field)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Fixes wrong timezone/DST offsets returned by HeyTap for certain Israeli cities
     * (e.g., "Jerusalem Governorate" arriving with UTC+3 instead of Asia/Jerusalem UTC+2 in winter).
     */
    private fun installIsraelTimezoneHooks(classLoader: ClassLoader) {
        val targetClasses = listOf(
            "com.oplus.weather.service.room.entities.AssociationAttendCity",
            "com.oplus.weather.service.room.entities.CompositionAttendCity",
            "com.oplus.weather.base.CityInfoLocal"
        )
        for (clsName in targetClasses) {
            val cls = XposedHelpers.findClassIfExists(clsName, classLoader) ?: continue
            val hook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val cur = param.result as? String ?: return
                        // Only override known-wrong Israel-area timezones (Asia/Hebron or Asia/Gaza) -> Asia/Jerusalem.
                        // Works on AssociationAttendCity, CompositionAttendCity, AND CityInfoLocal (which has no lat/lon),
                        // while never touching already-valid timezones like Bnei Brak's!
                        if (cur.contains("Hebron", ignoreCase = true) || cur.contains("Gaza", ignoreCase = true)) {
                            param.result = "Asia/Jerusalem"
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            try { XposedBridge.hookAllMethods(cls, "getTimeZone", hook) } catch (_: Throwable) {}
            try { XposedBridge.hookAllMethods(cls, "getTimezone", hook) } catch (_: Throwable) {}
            try { XposedBridge.hookAllMethods(cls, "getTimezoneId", hook) } catch (_: Throwable) {}
        }
    }

    private fun fixIsraelTimezone(cityBean: Any?, attendCity: Any?) {
        try {
            val ilTz = java.util.TimeZone.getTimeZone("Asia/Jerusalem")
            val offsetHours = ilTz.getOffset(System.currentTimeMillis()) / 3600000
            val offsetColon = String.format(Locale.US, "%+03d:00", offsetHours)
            val offsetCompact = String.format(Locale.US, "%+03d00", offsetHours)

            fun fixField(target: Any?, getter: String, setter: String, preferIana: Boolean) {
                if (target == null) return
                try {
                    val cur = XposedHelpers.callMethod(target, getter) as? String
                    if (cur == null) return
                    val fixed = if (cur.contains("Hebron", ignoreCase = true) || cur.contains("Gaza", ignoreCase = true)) {
                        "Asia/Jerusalem"
                    } else {
                        return
                    }
                    if (fixed != cur) {
                        XposedHelpers.callMethod(target, setter, fixed)
                    }
                } catch (_: Throwable) {
                }
            }

            fixField(cityBean, "getTimezone", "setTimezone", preferIana = false)
            fixField(attendCity, "getTimeZone", "setTimeZone", preferIana = false)
            fixField(attendCity, "getTimezoneId", "setTimezoneId", preferIana = true)
        } catch (_: Throwable) {
        }
    }

    private fun resolveCustomCityMeta(dsInstance: Any, context: Context, customKey: String): KnownCity? {
        // 1. Try attendCityMap on WeatherInfoBaseDataSource
        try {
            val map = XposedHelpers.callMethod(dsInstance, "getAttendCityMap") as? Map<*, *>
            val ac = map?.get(customKey)
            if (ac != null) {
                val n = extractNonBlank(ac, "cityName") ?: extractNonBlank(ac, "placeName")
                val la = extractNonZeroDouble(ac, "latitude")
                val lo = extractNonZeroDouble(ac, "longitude")
                if (n != null && la != null && lo != null) {
                    return KnownCity(customKey, n, la, lo, true)
                }
            }
        } catch (_: Throwable) {}
        // 2. Fallback to persisted SharedPreferences metadata from SearchHook
        ModConfig.getCustomCityMeta(context, customKey)?.let { return it }
        // 3. Fallback to coords only
        val coords = parseCustomIlKey(customKey) ?: return null
        return KnownCity(customKey, customKey, coords.first, coords.second, true)
    }

    private fun restoreCustomCityIdentity(fullWeather: Any, meta: KnownCity) {
        val targets = listOfNotNull(
            try { XposedHelpers.getObjectField(fullWeather, "attendCity") } catch (_: Throwable) { null },
            try { XposedHelpers.getObjectField(fullWeather, "associationAttendCity") } catch (_: Throwable) { null }
        )
        for (t in targets) {
            try { XposedHelpers.callMethod(t, "setCityName", meta.name) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setCityNameEn", meta.name) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setPlaceName", meta.name) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setLocationKey", meta.key) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setLatitude", meta.lat) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setLongitude", meta.lon) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setCountryCode", "IL") } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setCountryName", "ישראל") } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setLocationCity", false) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setAttendCity", false) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setManuallyAdd", true) } catch (_: Throwable) {}
            try { XposedHelpers.callMethod(t, "setTimezoneId", "Asia/Jerusalem") } catch (_: Throwable) {}
        }
    }

    private fun restoreCityBeanIdentity(obj: Any, meta: KnownCity) {
        if (!obj.javaClass.name.contains("CityInfoBean")) return
        try { XposedHelpers.callMethod(obj, "setCityName", meta.name) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setCityNameEn", meta.name) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setPlaceName", meta.name) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setHighlightDisplayName", meta.name) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setLocationKey", meta.key) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setLatitude", meta.lat) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setLongitude", meta.lon) } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setCountryID", "IL") } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setCountryName", "ישראל") } catch (_: Throwable) {}
        try { XposedHelpers.callMethod(obj, "setTimezone", "Asia/Jerusalem") } catch (_: Throwable) {}
    }

    private fun parseCustomIlKey(key: String): Pair<Double, Double>? {
        if (!key.startsWith("IL_")) return null
        val parts = key.removePrefix("IL_").split("_")
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        return Pair(lat, lon)
    }

    private fun extractNonZeroDouble(obj: Any?, field: String): Double? {
        val v = readProperty(obj, field)
        val d = (v as? Number)?.toDouble()
        return if (d != null && d != 0.0 && !d.isNaN()) d else null
    }

    private fun extractNonBlank(obj: Any?, field: String): String? {
        return (readProperty(obj, field) as? String)?.takeIf { it.isNotBlank() }
    }
}
