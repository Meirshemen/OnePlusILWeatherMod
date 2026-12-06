package il.weather.oneplusmod

import android.app.AndroidAppHelper
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import kotlin.math.roundToInt

object WeatherDataHook {

    private const val CLASS_BASE_DATA_SOURCE = "com.oplus.weather.service.network.datasource.WeatherInfoBaseDataSource"
    private const val CLASS_DATA_SOURCE = "com.oplus.weather.service.network.datasource.WeatherInfoDataSource"
    private const val CLASS_CITY_BEAN = "com.oplus.weather.service.network.CityInfoBean"
    private const val CLASS_ATTEND_CITY = "com.oplus.weather.service.room.entities.IAttendCity"
    private const val CLASS_WEATHER_BEAN = "com.oplus.weather.service.network.WeatherInfoBean"

    private val mainHandler = Handler(Looper.getMainLooper())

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
                    } catch (_: Throwable) {
                    }
                }
            })
        }

        XposedBridge.hookAllMethods(dataSourceCls, "processWeatherInfo", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    handleProcessWeatherInfo(param.args)
                } catch (t: Throwable) {
                    XposedBridge.log("${HookEntry.TAG}: processWeatherInfo hook error: ${t.stackTraceToString()}")
                }
            }
        })

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_DATA_SOURCE (processWeatherInfo + MD5 bypass)")
    }

    private fun handleProcessWeatherInfo(args: Array<Any?>) {
        val context = AndroidAppHelper.currentApplication() ?: return

        val cityBean = args.firstOrNull { it?.javaClass?.name == CLASS_CITY_BEAN }
        val attendCity = args.firstOrNull { it?.javaClass?.name == CLASS_ATTEND_CITY }
        val weatherBean = args.firstOrNull { it?.javaClass?.name == CLASS_WEATHER_BEAN } ?: return

        val lat = extractDouble(cityBean, "latitude")
            ?: extractDouble(attendCity, "latitude")
            ?: return
        val lon = extractDouble(cityBean, "longitude")
            ?: extractDouble(attendCity, "longitude")
            ?: return
        if (lat == 0.0 && lon == 0.0) return

        val cityName = extractString(cityBean, "cityName")
            ?: extractString(attendCity, "cityName")
            ?: extractString(cityBean, "cityNameEn")
            ?: extractString(attendCity, "cityNameEn")
            ?: "Unknown"

        val countryCode = extractString(attendCity, "countryCode")
            ?: extractString(cityBean, "countryID")
        val countryName = extractString(cityBean, "countryName")
            ?: extractString(attendCity, "countryName")
            ?: extractString(cityBean, "countryEnName")

        val cityKey = extractString(cityBean, "locationKey")
            ?: extractString(attendCity, "locationKey")
            ?: "${lat}_${lon}"

        val inIsrael = ModConfig.isInIsrael(lat, lon, countryCode, countryName)
        ModConfig.recordCity(context, KnownCity(cityKey, cityName, lat, lon, inIsrael))

        val mode = ModConfig.resolveEffectiveMode(context, cityKey, lat, lon, countryCode, countryName)
        if (mode == WeatherSourceMode.ORIGINAL) {
            val status = "$cityName: מקור מקורי (OnePlus)"
            ModConfig.setLastStatus(context, status)
            showToast(context, status)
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
        showToast(context, status)
        XposedBridge.log("${HookEntry.TAG}: [$cityName] patched with ${forecast.sourceName} (temp=${forecast.current.tempC}C)")
    }

    private fun showToast(context: android.content.Context, msg: String) {
        mainHandler.post {
            try {
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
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
            XposedHelpers.setObjectField(observe, "visibility", Integer.valueOf(c.visibilityKm))
            XposedHelpers.setObjectField(observe, "weatherCode", Integer.valueOf(c.weatherCode))
            XposedHelpers.setObjectField(observe, "weatherIcon", Integer.valueOf(c.weatherCode))
            XposedHelpers.setObjectField(observe, "localWeatherCode", c.weatherCode.toString())

            // Match OnePlus's timestamp unit (seconds vs millis) so "updated X mins ago" shows fresh time
            val origTs = XposedHelpers.getObjectField(observe, "forecastTimeSeconds") as? Long
            val tsVal = if (origTs != null && origTs > 10_000_000_000L) nowSec * 1000L else nowSec
            XposedHelpers.setObjectField(observe, "forecastTimeSeconds", java.lang.Long.valueOf(tsVal))
        }

        // 2. Patch HourlyForecastInfoBean (list of HourlyForecastBean)
        val hourlyInfo = XposedHelpers.getObjectField(summary, "hourlyForecast")
        if (hourlyInfo != null) {
            @Suppress("UNCHECKED_CAST")
            val existingHourly = XposedHelpers.getObjectField(hourlyInfo, "hourlyForecast") as? List<Any?>
            if (!existingHourly.isNullOrEmpty() && forecast.hourly.isNotEmpty()) {
                val count = minOf(existingHourly.size, forecast.hourly.size)
                for (i in 0 until count) {
                    val bean = existingHourly[i] ?: continue
                    val h = forecast.hourly[i]
                    XposedHelpers.setObjectField(bean, "temp", java.lang.Double.valueOf(h.tempC))
                    XposedHelpers.setObjectField(bean, "relativeHumidity", Integer.valueOf(h.humidity))
                    XposedHelpers.setIntField(bean, "precipitationProbability", h.precipProb)
                    XposedHelpers.setObjectField(bean, "rainProbability", Integer.valueOf(h.precipProb))
                    XposedHelpers.setObjectField(bean, "rainPrecipitation", java.lang.Float.valueOf(h.rainMm))
                    XposedHelpers.setObjectField(bean, "snowPrecipitation", java.lang.Float.valueOf(h.snowMm))
                    XposedHelpers.setObjectField(bean, "weatherCode", Integer.valueOf(h.weatherCode))
                    XposedHelpers.setObjectField(bean, "weatherIcon", Integer.valueOf(h.weatherCode))
                    XposedHelpers.setObjectField(bean, "localWeatherCode", Integer.valueOf(h.weatherCode))
                    XposedHelpers.setObjectField(bean, "windSpeed", Integer.valueOf(h.windSpeedKmh))
                    XposedHelpers.setObjectField(bean, "windDegrees", Integer.valueOf(h.windDegree))
                    XposedHelpers.setObjectField(bean, "uvIndex", Integer.valueOf(h.uvIndex))
                }
            }
        }

        // 3. Patch DailyForecastInfoBean (list of DailyForecastBean)
        val dailyInfo = XposedHelpers.getObjectField(summary, "dailyForecast")
        if (dailyInfo != null) {
            @Suppress("UNCHECKED_CAST")
            val existingDaily = XposedHelpers.getObjectField(dailyInfo, "dailyForecast") as? List<Any?>
            if (!existingDaily.isNullOrEmpty() && forecast.daily.isNotEmpty()) {
                val count = minOf(existingDaily.size, forecast.daily.size)
                for (i in 0 until count) {
                    val bean = existingDaily[i] ?: continue
                    val d = forecast.daily[i]
                    XposedHelpers.setObjectField(bean, "tempMax", java.lang.Double.valueOf(d.tempMaxC))
                    XposedHelpers.setObjectField(bean, "tempMin", java.lang.Double.valueOf(d.tempMinC))
                    XposedHelpers.setObjectField(bean, "dayCode", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setObjectField(bean, "dayIcon", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setObjectField(bean, "dayLocalWeatherCode", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setObjectField(bean, "nightCode", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setObjectField(bean, "nightIcon", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setObjectField(bean, "nightLocalWeatherCode", Integer.valueOf(d.weatherCode))
                    XposedHelpers.setIntField(bean, "precipitationProbability", d.precipProb)
                    XposedHelpers.setObjectField(bean, "dayWindSpeed", Integer.valueOf(d.windSpeedKmh))
                    XposedHelpers.setObjectField(bean, "dayWindDegree", Integer.valueOf(d.windDegree))
                    XposedHelpers.setObjectField(bean, "dayWindPower", Integer.valueOf(WeatherCodeMapper.windKmhToBeaufort(d.windSpeedKmh.toDouble())))
                    XposedHelpers.setObjectField(bean, "uvIndex", Integer.valueOf(d.uvIndex))

                    // Auto-detect milliseconds vs seconds for sunriseTime / sunsetTime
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

    private fun extractDouble(obj: Any?, field: String): Double? {
        if (obj == null) return null
        return try {
            val v = XposedHelpers.getObjectField(obj, field)
            (v as? Number)?.toDouble()
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractString(obj: Any?, field: String): String? {
        if (obj == null) return null
        return try {
            XposedHelpers.getObjectField(obj, field) as? String
        } catch (_: Throwable) {
            null
        }
    }
}
