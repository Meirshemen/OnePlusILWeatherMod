package il.weather.oneplusmod

import de.robv.android.xposed.XposedBridge
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
    private const val IMS_BACKOFF_MS = 2 * 60 * 1000L // 2 minutes cooldown if IMS is unreachable
    private const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"

    private val cache = ConcurrentHashMap<String, UnifiedForecast>()
    private val geocodeCache = ConcurrentHashMap<String, Triple<Double, Double, String?>>()
    private val ioExecutor = Executors.newCachedThreadPool()

    @Volatile
    private var imsBackoffUntilMs: Long = 0L

    private data class ImsStation(val lid: Int, val name: String, val lat: Double, val lon: Double)

    private val FALLBACK_IMS_LOCATIONS = listOf(
        ImsStation(1, "ירושלים", 31.7683, 35.2137),
        ImsStation(2, "תל אביב-יפו", 32.0853, 34.7818),
        ImsStation(3, "חיפה", 32.7940, 34.9896),
        ImsStation(4, "ראשון לציון", 31.9730, 34.7925),
        ImsStation(5, "פתח תקווה", 32.0840, 34.8878),
        ImsStation(6, "אשדוד", 31.8044, 34.6553),
        ImsStation(7, "נתניה", 32.3215, 34.8532),
        ImsStation(8, "באר שבע", 31.2530, 34.7915)
    )

    @Volatile
    private var cachedImsLocations: List<ImsStation>? = null

    fun clearCache() {
        cache.clear()
        imsBackoffUntilMs = 0L
    }

    @Synchronized
    private fun getImsLocations(): List<ImsStation> {
        cachedImsLocations?.let { if (it.isNotEmpty()) return it }
        val raw = httpGet("https://ims.gov.il/he/locations_info", timeoutMs = 4000, referer = "https://ims.gov.il/he/Forecasts")
        if (raw != null) {
            try {
                val root = JSONObject(raw)
                val dataObj = root.optJSONObject("data") ?: root
                val parsed = mutableListOf<ImsStation>()
                val keys = dataObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val item = dataObj.optJSONObject(k) ?: continue
                    val lid = item.optString("lid", k).toIntOrNull() ?: continue
                    val name = item.optString("name", "").ifBlank { k }
                    val lat = item.optString("lat", "").toDoubleOrNull()
                        ?: item.optString("latitude", "").toDoubleOrNull()
                        ?: continue
                    val lon = item.optString("lon", "").toDoubleOrNull()
                        ?: item.optString("lng", "").toDoubleOrNull()
                        ?: item.optString("longitude", "").toDoubleOrNull()
                        ?: continue
                    parsed.add(ImsStation(lid, name, lat, lon))
                }
                if (parsed.isNotEmpty()) {
                    cachedImsLocations = parsed
                    XposedBridge.log("${HookEntry.TAG}: Loaded ${parsed.size} IMS locations dynamically")
                    return parsed
                }
            } catch (t: Throwable) {
                XposedBridge.log("${HookEntry.TAG}: IMS locations_info parse error: ${t.message}")
            }
        }
        return FALLBACK_IMS_LOCATIONS
    }

    fun fetch(lat: Double, lon: Double, mode: WeatherSourceMode): UnifiedForecast? {
        val cacheKey = String.format(Locale.US, "%.2f_%.2f_%s", lat, lon, mode.key)
        val cached = cache[cacheKey]
        if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < CACHE_TTL_MS) {
            return cached
        }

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

        val body = httpGet(urlStr, timeoutMs = 5000) ?: return null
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
                if (t >= curTime - 7200L && hourlyList.size < 72) {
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
        if (System.currentTimeMillis() < imsBackoffUntilMs) return base

        val locations = getImsLocations()
        val nearest = locations.minByOrNull { haversineKm(lat, lon, it.lat, it.lon) } ?: return base
        val distKm = haversineKm(lat, lon, nearest.lat, nearest.lon)
        if (distKm > 40.0) return base

        val lidStr = nearest.lid.toString()
        val referer = "https://ims.gov.il/he/Forecasts"

        return try {
            // Fetch now_analysis and forecast_data in parallel to cut latency in half
            val nowFuture = ioExecutor.submit<String?> {
                httpGet("https://ims.gov.il/he/now_analysis/$lidStr", timeoutMs = 4000, referer = referer)
            }
            val fcFuture = ioExecutor.submit<String?> {
                httpGet("https://ims.gov.il/he/forecast_data/$lidStr", timeoutMs = 4000, referer = referer)
            }

            val nowJsonStr = try { nowFuture.get(4500, TimeUnit.MILLISECONDS) } catch (_: Throwable) { null }
            val fcJsonStr = try { fcFuture.get(4500, TimeUnit.MILLISECONDS) } catch (_: Throwable) { null }

            if (nowJsonStr == null && fcJsonStr == null) {
                imsBackoffUntilMs = System.currentTimeMillis() + IMS_BACKOFF_MS
                return base
            }

            var updatedCurrent = base.current
            var imsApplied = false
            if (nowJsonStr != null) {
                val root = JSONObject(nowJsonStr)
                val dataLevel = root.optJSONObject("data") ?: root
                val node = dataLevel.optJSONObject(lidStr)
                    ?: dataLevel.optJSONObject("now_analysis")
                    ?: dataLevel
                val temp = node.optString("temperature", "").toDoubleOrNull()
                val hum = node.optString("relative_humidity", "").toDoubleOrNull()?.roundToInt()
                val feels = node.optString("feels_like", "").toDoubleOrNull()
                val wind = node.optString("wind_speed", "").toDoubleOrNull()
                val uv = node.optString("u_v_index", "").toDoubleOrNull()?.roundToInt()
                val imsCode = node.optString("weather_code", "").toIntOrNull()

                if (temp != null) imsApplied = true
                updatedCurrent = updatedCurrent.copy(
                    tempC = temp ?: updatedCurrent.tempC,
                    feelsLikeC = feels ?: temp ?: updatedCurrent.feelsLikeC,
                    humidity = hum ?: updatedCurrent.humidity,
                    windSpeedKmh = wind?.roundToInt() ?: updatedCurrent.windSpeedKmh,
                    windPower = if (wind != null) WeatherCodeMapper.windKmhToBeaufort(wind) else updatedCurrent.windPower,
                    uvIndex = uv ?: updatedCurrent.uvIndex,
                    weatherCode = if (imsCode != null) WeatherCodeMapper.imsCodeToOplusCode(imsCode) else updatedCurrent.weatherCode
                )
            }

            val updatedDaily = base.daily.toMutableList()
            if (fcJsonStr != null) {
                val root = JSONObject(fcJsonStr)
                val dataLevel = root.optJSONObject("data") ?: root
                val daysContainer = dataLevel.optJSONObject(lidStr) ?: dataLevel
                val dayKeys = mutableListOf<String>()
                val iter = daysContainer.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    if (k.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) dayKeys.add(k)
                }
                dayKeys.sort()
                for ((idx, dayKey) in dayKeys.withIndex()) {
                    if (idx >= updatedDaily.size) break
                    val dayNode = daysContainer.optJSONObject(dayKey) ?: continue
                    val dayObj = dayNode.optJSONObject("country")
                        ?: dayNode.optJSONObject("daily")
                        ?: dayNode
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

    fun geocodeCity(query: String): Triple<Double, Double, String?>? {
        val raw = query.trim()
        if (raw.isEmpty()) return null
        geocodeCache[raw]?.let { return it }

        // Build candidate queries stripping administrative words like "מחוז " or " District"
        val stripped = raw
            .replace(Regex("^(מחוז|נפת|אזור)\\s+"), "")
            .replace(Regex("\\s+(District|Subdistrict|Region|Governorate|Municipality|City)$", RegexOption.IGNORE_CASE), "")
            .trim()
        val candidates = listOf(raw, stripped).filter { it.isNotEmpty() }.distinct()

        return try {
            val future = ioExecutor.submit<Triple<Double, Double, String?>?> {
                for (cand in candidates) {
                    val lang = if (cand.any { it in '\u0590'..'\u05FF' }) "he" else "en"
                    val encoded = URLEncoder.encode(cand, "UTF-8")
                    val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=$lang&format=json"
                    val body = httpGet(url, timeoutMs = 4000) ?: continue
                    val root = JSONObject(body)
                    val results = root.optJSONArray("results") ?: continue
                    if (results.length() == 0) continue
                    val first = results.getJSONObject(0)
                    val lat = first.optDouble("latitude", 0.0)
                    val lon = first.optDouble("longitude", 0.0)
                    val cc = first.optString("country_code", "").ifBlank { null }
                    if (lat != 0.0 || lon != 0.0) {
                        val res = Triple(lat, lon, cc)
                        geocodeCache[raw] = res
                        return@submit res
                    }
                }
                null
            }
            future.get(5, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: geocodeCity($raw) failed: ${t.message}")
            null
        }
    }

    data class GeoCityResult(
        val nameHe: String,
        val nameEn: String,
        val region: String,
        val countryName: String,
        val countryCode: String,
        val lat: Double,
        val lon: Double,
        val timezone: String
    )

    fun searchIsraeliCities(query: String): List<GeoCityResult> {
        val clean = query.trim()
        if (clean.length < 2) return emptyList()
        return try {
            val future = ioExecutor.submit<List<GeoCityResult>> {
                val encoded = URLEncoder.encode(clean, "UTF-8")
                val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=12&language=he&format=json"
                val body = httpGet(url, timeoutMs = 4000) ?: return@submit emptyList()
                val root = JSONObject(body)
                val arr = root.optJSONArray("results") ?: return@submit emptyList()
                val ilList = mutableListOf<GeoCityResult>()
                val otherList = mutableListOf<GeoCityResult>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "").trim()
                    if (name.isEmpty()) continue
                    val lat = obj.optDouble("latitude", 0.0)
                    val lon = obj.optDouble("longitude", 0.0)
                    if (lat == 0.0 && lon == 0.0) continue
                    val cc = obj.optString("country_code", "")
                    val country = obj.optString("country", if (cc == "IL") "ישראל" else "")
                    val admin1 = obj.optString("admin1", "")
                    val tz = obj.optString("timezone", "Asia/Jerusalem")
                    val item = GeoCityResult(
                        nameHe = name,
                        nameEn = name,
                        region = admin1,
                        countryName = if (cc == "IL") "ישראל" else country,
                        countryCode = cc,
                        lat = lat,
                        lon = lon,
                        timezone = tz
                    )
                    if (cc.equals("IL", ignoreCase = true) || (lat in 29.40..33.40 && lon in 34.20..35.95)) {
                        ilList.add(item)
                    } else if (clean.any { it in '\u0590'..'\u05FF' }) {
                        otherList.add(item)
                    }
                }
                if (ilList.isNotEmpty()) ilList.take(8) else otherList.take(4)
            }
            future.get(4500, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) {
            XposedBridge.log("${HookEntry.TAG}: searchIsraeliCities($clean) error: ${t.message}")
            emptyList()
        }
    }

    fun encodeGeoHash(latitude: Double, longitude: Double, precision: Int = 7): String {
        val base32 = "0123456789bcdefghjkmnpqrstuvwxyz"
        var latMin = -90.0; var latMax = 90.0
        var lonMin = -180.0; var lonMax = 180.0
        var isEven = true
        var bit = 0
        var ch = 0
        val sb = StringBuilder(precision)
        while (sb.length < precision) {
            if (isEven) {
                val mid = (lonMin + lonMax) / 2.0
                if (longitude >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    lonMin = mid
                } else {
                    lonMax = mid
                }
            } else {
                val mid = (latMin + latMax) / 2.0
                if (latitude >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    latMin = mid
                } else {
                    latMax = mid
                }
            }
            isEven = !isEven
            if (bit < 4) {
                bit++
            } else {
                sb.append(base32[ch])
                bit = 0
                ch = 0
            }
        }
        return sb.toString()
    }

    fun decodeGeoHash(geohash: String?): Pair<Double, Double>? {
        if (geohash.isNullOrBlank()) return null
        val base32 = "0123456789bcdefghjkmnpqrstuvwxyz"
        var evenBit = true
        var latMin = -90.0; var latMax = 90.0
        var lonMin = -180.0; var lonMax = 180.0
        for (ch in geohash.lowercase(Locale.US)) {
            val idx = base32.indexOf(ch)
            if (idx < 0) return null
            for (bit in 4 downTo 0) {
                val bitVal = (idx shr bit) and 1
                if (evenBit) {
                    val mid = (lonMin + lonMax) / 2.0
                    if (bitVal == 1) lonMin = mid else lonMax = mid
                } else {
                    val mid = (latMin + latMax) / 2.0
                    if (bitVal == 1) latMin = mid else latMax = mid
                }
                evenBit = !evenBit
            }
        }
        val lat = (latMin + latMax) / 2.0
        val lon = (lonMin + lonMax) / 2.0
        return if (lat == 0.0 && lon == 0.0) null else Pair(lat, lon)
    }

    private fun httpGet(urlStr: String, timeoutMs: Int, referer: String? = null): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", BROWSER_UA)
                setRequestProperty("Accept", "application/json, text/plain, */*")
                setRequestProperty("Accept-Language", "he-IL,he;q=0.9,en;q=0.8")
                if (referer != null) {
                    setRequestProperty("Referer", referer)
                }
            }
            if (conn.responseCode in 200..299) {
                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            } else {
                XposedBridge.log("${HookEntry.TAG}: HTTP ${conn.responseCode} for $urlStr")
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
