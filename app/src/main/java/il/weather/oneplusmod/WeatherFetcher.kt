package il.weather.oneplusmod

import de.robv.android.xposed.XposedBridge
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class CurrentData(
    val tempC: Double,
    val feelsLikeC: Double,
    val humidity: Int,
    val pressureHpa: Float,
    val windSpeedKmh: Int,
    val windDegree: Int,
    val windPower: Int,
    val weatherCode: Int,
    val uvIndex: Int,
    val visibilityKm: Int,
    val timeSec: Long
)

data class HourlyItem(
    val timeSec: Long,
    val tempC: Double,
    val humidity: Int,
    val precipProb: Int,
    val rainMm: Float,
    val snowMm: Float,
    val weatherCode: Int,
    val windSpeedKmh: Int,
    val windDegree: Int,
    val uvIndex: Int
)

data class DailyItem(
    val timeSec: Long,
    val tempMaxC: Double,
    val tempMinC: Double,
    val weatherCode: Int,
    val precipProb: Int,
    val windSpeedKmh: Int,
    val windDegree: Int,
    val uvIndex: Int,
    val sunriseSec: Long,
    val sunsetSec: Long
)

data class UnifiedForecast(
    val sourceName: String,
    val fetchedAtMs: Long,
    val current: CurrentData,
    val hourly: List<HourlyItem>,
    val daily: List<DailyItem>
)

object WeatherFetcher {

    private const val CACHE_TTL_MS = 3 * 60 * 1000L // 3 minutes
    private val cache = ConcurrentHashMap<String, UnifiedForecast>()
    private val ioExecutor = Executors.newCachedThreadPool()

    private data class ImsStation(val lid: Int, val name: String, val lat: Double, val lon: Double)

    private val IMS_LOCATIONS = listOf(
        ImsStation(510, "ירושלים", 31.7683, 35.2137),
        ImsStation(402, "תל אביב-יפו", 32.0853, 34.7818),
        ImsStation(115, "חיפה", 32.7940, 34.9896),
        ImsStation(513, "באר שבע", 31.2530, 34.7915),
        ImsStation(520, "אילת", 29.5577, 34.9519),
        ImsStation(114, "אשדוד", 31.8044, 34.6553),
        ImsStation(403, "נתניה", 32.3215, 34.8532),
        ImsStation(404, "ראשון לציון", 31.9730, 34.7925),
        ImsStation(405, "פתח תקווה", 32.0840, 34.8878),
        ImsStation(406, "רחובות", 31.8928, 34.8113),
        ImsStation(514, "אשקלון", 31.6688, 34.5743),
        ImsStation(202, "טבריה", 32.7922, 35.5312),
        ImsStation(507, "צפת", 32.9646, 35.4960),
        ImsStation(203, "נצרת", 32.6996, 35.3035),
        ImsStation(204, "עפולה", 32.6105, 35.2879),
        ImsStation(205, "בית שאן", 32.4973, 35.4974),
        ImsStation(101, "נהריה", 33.0089, 35.0981),
        ImsStation(508, "קצרין", 32.9926, 35.6911),
        ImsStation(509, "מודיעין", 31.8969, 35.0095),
        ImsStation(401, "לוד", 31.9510, 34.8881),
        ImsStation(512, "מצפה רמון", 30.6094, 34.8011),
        ImsStation(515, "עין גדי", 31.4622, 35.3886)
    )

    fun clearCache() {
        cache.clear()
    }

    fun fetch(lat: Double, lon: Double, mode: WeatherSourceMode): UnifiedForecast? {
        val cacheKey = String.format(Locale.US, "%.2f_%.2f_%s", lat, lon, mode.key)
        val cached = cache[cacheKey]
        if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < CACHE_TTL_MS) {
            return cached
        }

        // Always execute network I/O on a dedicated background thread to avoid NetworkOnMainThreadException
        return try {
            val future = ioExecutor.submit<UnifiedForecast?> {
                val baseForecast = fetchOpenMeteo(lat, lon) ?: return@submit null
                val finalForecast = if (mode == WeatherSourceMode.IMS_HYBRID) {
                    overlayImsData(lat, lon, baseForecast)
                } else {
                    baseForecast
                }
                cache[cacheKey] = finalForecast
                finalForecast
            }
            future.get(7, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: fetch() failed/timed out: ${t.message}")
            null
        }
    }

    private fun fetchOpenMeteo(lat: Double, lon: Double): UnifiedForecast? {
        val urlStr = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?" +
                "latitude=%.5f&longitude=%.5f" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,surface_pressure,wind_speed_10m,wind_direction_10m" +
                "&hourly=temperature_2m,relative_humidity_2m,precipitation_probability,precipitation,rain,snowfall,weather_code,visibility,wind_speed_10m,wind_direction_10m,uv_index" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,uv_index_max,precipitation_probability_max,wind_speed_10m_max,wind_direction_10m_dominant" +
                "&timezone=auto&forecast_days=15&timeformat=unixtime",
            lat, lon
        )

        val body = httpGet(urlStr, timeoutMs = 5500) ?: return null
        return try {
            val root = JSONObject(body)
            val cur = root.getJSONObject("current")
            val curTime = cur.optLong("time", System.currentTimeMillis() / 1000L)
            val curTemp = cur.optDouble("temperature_2m", 20.0)
            val curFeels = cur.optDouble("apparent_temperature", curTemp)
            val curHum = cur.optInt("relative_humidity_2m", 50)
            val curPress = cur.optDouble("surface_pressure", 1013.0).toFloat()
            val curWind = cur.optDouble("wind_speed_10m", 0.0)
            val curWindDeg = cur.optInt("wind_direction_10m", 0)
            val curWmo = cur.optInt("weather_code", 0)

            val hourlyObj = root.getJSONObject("hourly")
            val hTimes = hourlyObj.getJSONArray("time")
            val hTemps = hourlyObj.getJSONArray("temperature_2m")
            val hHums = hourlyObj.getJSONArray("relative_humidity_2m")
            val hPProbs = hourlyObj.getJSONArray("precipitation_probability")
            val hRain = hourlyObj.getJSONArray("rain")
            val hSnow = hourlyObj.getJSONArray("snowfall")
            val hCodes = hourlyObj.getJSONArray("weather_code")
            val hVis = hourlyObj.getJSONArray("visibility")
            val hWinds = hourlyObj.getJSONArray("wind_speed_10m")
            val hWindDegs = hourlyObj.getJSONArray("wind_direction_10m")
            val hUvs = hourlyObj.getJSONArray("uv_index")

            val hourlyList = mutableListOf<HourlyItem>()
            var curUv = 0
            var curVisKm = 10
            var matchedNow = false

            for (i in 0 until hTimes.length()) {
                val t = hTimes.optLong(i)
                val uv = hUvs.optDouble(i, 0.0).roundToInt()
                val visMeters = hVis.optDouble(i, 10000.0)
                if (!matchedNow && t >= curTime - 1800L) {
                    curUv = uv
                    curVisKm = (visMeters / 1000.0).roundToInt().coerceAtLeast(1)
                    matchedNow = true
                }
                if (t >= curTime - 3600L && hourlyList.size < 48) {
                    hourlyList.add(
                        HourlyItem(
                            timeSec = t,
                            tempC = hTemps.optDouble(i, curTemp),
                            humidity = hHums.optInt(i, curHum),
                            precipProb = hPProbs.optInt(i, 0),
                            rainMm = hRain.optDouble(i, 0.0).toFloat(),
                            snowMm = hSnow.optDouble(i, 0.0).toFloat(),
                            weatherCode = WeatherCodeMapper.wmoToOplusCode(hCodes.optInt(i, 0)),
                            windSpeedKmh = hWinds.optDouble(i, 0.0).roundToInt(),
                            windDegree = hWindDegs.optInt(i, 0),
                            uvIndex = uv
                        )
                    )
                }
            }

            val dailyObj = root.getJSONObject("daily")
            val dTimes = dailyObj.getJSONArray("time")
            val dCodes = dailyObj.getJSONArray("weather_code")
            val dMax = dailyObj.getJSONArray("temperature_2m_max")
            val dMin = dailyObj.getJSONArray("temperature_2m_min")
            val dSunrise = dailyObj.getJSONArray("sunrise")
            val dSunset = dailyObj.getJSONArray("sunset")
            val dUv = dailyObj.getJSONArray("uv_index_max")
            val dPProb = dailyObj.getJSONArray("precipitation_probability_max")
            val dWind = dailyObj.getJSONArray("wind_speed_10m_max")
            val dWindDeg = dailyObj.getJSONArray("wind_direction_10m_dominant")

            val dailyList = mutableListOf<DailyItem>()
            for (i in 0 until dTimes.length()) {
                dailyList.add(
                    DailyItem(
                        timeSec = dTimes.optLong(i),
                        tempMaxC = dMax.optDouble(i, curTemp),
                        tempMinC = dMin.optDouble(i, curTemp),
                        weatherCode = WeatherCodeMapper.wmoToOplusCode(dCodes.optInt(i, 0)),
                        precipProb = dPProb.optInt(i, 0),
                        windSpeedKmh = dWind.optDouble(i, 0.0).roundToInt(),
                        windDegree = dWindDeg.optInt(i, 0),
                        uvIndex = dUv.optDouble(i, 0.0).roundToInt(),
                        sunriseSec = dSunrise.optLong(i),
                        sunsetSec = dSunset.optLong(i)
                    )
                )
            }

            UnifiedForecast(
                sourceName = "Open-Meteo (ECMWF)",
                fetchedAtMs = System.currentTimeMillis(),
                current = CurrentData(
                    tempC = curTemp,
                    feelsLikeC = curFeels,
                    humidity = curHum,
                    pressureHpa = curPress,
                    windSpeedKmh = curWind.roundToInt(),
                    windDegree = curWindDeg,
                    windPower = WeatherCodeMapper.windKmhToBeaufort(curWind),
                    weatherCode = WeatherCodeMapper.wmoToOplusCode(curWmo),
                    uvIndex = curUv,
                    visibilityKm = curVisKm,
                    timeSec = System.currentTimeMillis() / 1000L
                ),
                hourly = hourlyList,
                daily = dailyList
            )
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: Open-Meteo parse error: ${t.message}")
            null
        }
    }

    private fun overlayImsData(lat: Double, lon: Double, base: UnifiedForecast): UnifiedForecast {
        val nearest = IMS_LOCATIONS.minByOrNull { haversineKm(lat, lon, it.lat, it.lon) } ?: return base
        val distKm = haversineKm(lat, lon, nearest.lat, nearest.lon)
        if (distKm > 35.0) return base

        return try {
            val nowJsonStr = httpGet("https://ims.gov.il/he/now_analysis/${nearest.lid}", timeoutMs = 4000)
            var updatedCurrent = base.current
            var imsApplied = false
            if (nowJsonStr != null) {
                val root = JSONObject(nowJsonStr)
                val data = root.optJSONObject("data") ?: root
                val temp = data.optString("temperature", "").toDoubleOrNull()
                val hum = data.optString("relative_humidity", "").toDoubleOrNull()?.roundToInt()
                val feels = data.optString("feels_like", "").toDoubleOrNull()
                val wind = data.optString("wind_speed", "").toDoubleOrNull()
                val imsCode = data.optString("weather_code", "").toIntOrNull()

                if (temp != null) imsApplied = true
                updatedCurrent = updatedCurrent.copy(
                    tempC = temp ?: updatedCurrent.tempC,
                    feelsLikeC = feels ?: temp ?: updatedCurrent.feelsLikeC,
                    humidity = hum ?: updatedCurrent.humidity,
                    windSpeedKmh = wind?.roundToInt() ?: updatedCurrent.windSpeedKmh,
                    windPower = if (wind != null) WeatherCodeMapper.windKmhToBeaufort(wind) else updatedCurrent.windPower,
                    weatherCode = if (imsCode != null) WeatherCodeMapper.imsCodeToOplusCode(imsCode) else updatedCurrent.weatherCode
                )
            }

            val fcJsonStr = httpGet("https://ims.gov.il/he/forecast_data/${nearest.lid}", timeoutMs = 4000)
            val updatedDaily = base.daily.toMutableList()
            if (fcJsonStr != null) {
                val root = JSONObject(fcJsonStr)
                val data = root.optJSONObject("data") ?: root
                val dayKeys = mutableListOf<String>()
                val iter = data.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    if (k.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) dayKeys.add(k)
                }
                dayKeys.sort()
                for ((idx, dayKey) in dayKeys.withIndex()) {
                    if (idx >= updatedDaily.size) break
                    val dayObj = data.optJSONObject(dayKey)?.optJSONObject("country") ?: continue
                    val maxT = dayObj.optString("maximum_temperature", "").toDoubleOrNull()
                    val minT = dayObj.optString("minimum_temperature", "").toDoubleOrNull()
                    val wc = dayObj.optString("weather_code", "").toIntOrNull()
                    if (maxT != null || minT != null) imsApplied = true
                    val curDay = updatedDaily[idx]
                    updatedDaily[idx] = curDay.copy(
                        tempMaxC = maxT ?: curDay.tempMaxC,
                        tempMinC = minT ?: curDay.tempMinC,
                        weatherCode = if (wc != null) WeatherCodeMapper.imsCodeToOplusCode(wc) else curDay.weatherCode
                    )
                }
            }

            base.copy(
                sourceName = if (imsApplied) "IMS (${nearest.name}) + ECMWF" else "Open-Meteo (ECMWF)",
                current = updatedCurrent,
                daily = updatedDaily
            )
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: IMS overlay fallback to Open-Meteo: ${t.message}")
            base
        }
    }

    private fun httpGet(urlStr: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "OnePlusILWeatherMod/1.1 (Android)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode in 200..299) {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                null
            }
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: HTTP error ($urlStr): ${t.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}
