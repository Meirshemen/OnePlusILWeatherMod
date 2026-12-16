package com.meir.oneplusilweather

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class ImsCity(
    val id: Int,
    val name: String,
    val nameEn: String,
    val lat: Double,
    val lon: Double
)

data class ImsHourlyItem(
    val dateTimeKey: String,
    val temp: Int,
    val weatherCode: Int,
    val rainMm: Double
)

data class ImsDailyItem(
    val date: String,
    val minTemp: Int?,
    val maxTemp: Int?,
    val weatherCode: Int
)

data class ImsForecast(
    val cityId: Int,
    val cityName: String,
    val currentTemp: Int,
    val currentWeatherCode: Int,
    val daily: List<ImsDailyItem>,
    val upcomingHourly: List<ImsHourlyItem>
)

object ImsOnlyFetcher {

    private val internalFetchFlag = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    fun isInternalFetch(): Boolean = internalFetchFlag.get() == true

    private inline fun <T> withInternalFetch(block: () -> T): T {
        val prev = internalFetchFlag.get() == true
        internalFetchFlag.set(true)
        return try {
            block()
        } finally {
            internalFetchFlag.set(prev)
        }
    }

    @Volatile
    private var cachedCities: List<ImsCity>? = null

    @Volatile
    private var appliedCacheBustTs: Long = 0L

    private val forecastCache = ConcurrentHashMap<Int, Pair<Long, ImsForecast>>()

    @Volatile
    var lastError: String? = null

    private const val CACHE_TTL_MS = 10 * 60 * 1000L
    private const val MAX_ISRAEL_DISTANCE_KM = 45.0
    private val DATE_REGEX = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$")
    private val HOUR_COLON_REGEX = Regex("([0-9]{1,2}):([0-9]{2})")
    private val HOUR_PLAIN_REGEX = Regex("^([0-9]{1,2})$")
    private val HOUR_COMPACT_REGEX = Regex("^([0-9]{2})([0-9]{2})$")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9א-ת]")

    private val EN_ALIASES = mapOf(
        "telaviv" to "תל אביב",
        "telavivyafo" to "תל אביב",
        "telavivjaffa" to "תל אביב",
        "bneibrak" to "בני ברק",
        "beneberaq" to "בני ברק",
        "benebrak" to "בני ברק",
        "jerusalem" to "ירושלים",
        "haifa" to "חיפה",
        "beersheva" to "באר שבע",
        "beersheba" to "באר שבע",
        "eilat" to "אילת",
        "elat" to "אילת",
        "tiberias" to "טבריה",
        "tverya" to "טבריה",
        "safed" to "צפת",
        "tzfat" to "צפת",
        "zefat" to "צפת",
        "ashdod" to "אשדוד",
        "ashkelon" to "אשקלון",
        "ashqelon" to "אשקלון",
        "netanya" to "נתניה",
        "ramatgan" to "רמת גן",
        "petahtikva" to "פתח תקווה",
        "petahtiqwa" to "פתח תקווה",
        "rishonlezion" to "ראשון לציון",
        "rishonleziyyon" to "ראשון לציון",
        "holon" to "חולון",
        "batyam" to "בת ים",
        "rehovot" to "רחובות",
        "herzliya" to "הרצליה",
        "kfarsaba" to "כפר סבא",
        "raanana" to "רעננה",
        "modiin" to "מודיעין",
        "beitshemesh" to "בית שמש",
        "nazareth" to "נצרת",
        "nahariya" to "נהריה",
        "acre" to "עכו",
        "akko" to "עכו",
        "hadera" to "חדרה",
        "afula" to "עפולה",
        "lod" to "לוד",
        "ramla" to "רמלה",
        "givatayim" to "גבעתיים",
        "yavne" to "יבנה",
        "dimona" to "דימונה",
        "arad" to "ערד",
        "karmiel" to "כרמיאל",
        "kiryatshmona" to "קריית שמונה",
        "qiryatshemona" to "קריית שמונה",
        "sderot" to "שדרות",
        "ariel" to "אריאל",
        "maaleadumim" to "מעלה אדומים"
    )

    fun clearForecastCache() {
        forecastCache.clear()
    }

    /** Synchronizes cross-process cache invalidations triggered from Settings UI */
    fun syncCacheBust(remoteBustTs: Long) {
        if (remoteBustTs > appliedCacheBustTs) {
            appliedCacheBustTs = remoteBustTs
            forecastCache.clear()
        }
    }

    private fun normalizeName(raw: String): String {
        return raw.lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, "")
    }

    fun isInsideIsrael(lat: Double, lon: Double): Boolean {
        return lat in 29.3..33.45 && lon in 34.1..35.95
    }

    private fun fetchEnglishNamesMap(): Map<Int, String> = withInternalFetch {
        val map = mutableMapOf<Int, String>()
        var conn: HttpURLConnection? = null
        try {
            val url = URL("https://ims.gov.il/en/locations_info")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android 15; Mobile)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val data = JSONObject(body).optJSONObject("data") ?: return@withInternalFetch map
                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = data.optJSONObject(key) ?: continue
                    val id = optIntStrict(obj, "lid") ?: key.toIntOrNull() ?: continue
                    val nameEn = obj.optString("name", "").trim()
                    if (nameEn.isNotEmpty()) map[id] = nameEn
                }
            }
        } catch (_: Exception) {
        } finally {
            conn?.disconnect()
        }
        map
    }

    fun loadAllCities(): List<ImsCity> = withInternalFetch {
        cachedCities?.let { if (it.isNotEmpty()) return@withInternalFetch it }

        val enMap = fetchEnglishNamesMap()
        val url = URL("https://ims.gov.il/he/locations_info")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android 15; Mobile)")
            setRequestProperty("Accept", "application/json")
        }

        val list = mutableListOf<ImsCity>()
        try {
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val data = JSONObject(body).optJSONObject("data") ?: return@withInternalFetch fallbackCities()

                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = data.optJSONObject(key) ?: continue
                    val id = optIntStrict(obj, "lid") ?: key.toIntOrNull() ?: continue
                    val name = obj.optString("name", "").trim()
                    if (name.isEmpty()) continue
                    val lat = optDoubleStrict(obj, "lat") ?: continue
                    val lon = optDoubleStrict(obj, "lon") ?: continue
                    val nameEn = enMap[id] ?: obj.optString("eng_name", "").trim()
                    list.add(ImsCity(id, name, nameEn, lat, lon))
                }
            }
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }

        if (list.isNotEmpty()) {
            cachedCities = list
            return@withInternalFetch list
        }
        fallbackCities()
    }

    private fun fallbackCities(): List<ImsCity> = listOf(
        ImsCity(1, "תל אביב - יפו", "Tel Aviv-Yafo", 32.0853, 34.7818),
        ImsCity(2, "ירושלים", "Jerusalem", 31.7683, 35.2137),
        ImsCity(3, "חיפה", "Haifa", 32.7940, 34.9896),
        ImsCity(4, "באר שבע", "Be'er Sheva", 31.2529, 34.7915),
        ImsCity(5, "אילת", "Eilat", 29.5577, 34.9519),
        ImsCity(6, "טבריה", "Tiberias", 32.7922, 35.5312),
        ImsCity(7, "צפת", "Zefat", 32.9646, 35.4960),
        ImsCity(124, "בני ברק", "Bnei Brak", 32.0834, 34.8344)
    )

    fun findNearestIsraeliCity(lat: Double, lon: Double): ImsCity? {
        if (!isInsideIsrael(lat, lon)) return null
        val cities = loadAllCities()
        var best: ImsCity? = null
        var bestDist = Double.MAX_VALUE
        for (c in cities) {
            val d = haversineKm(lat, lon, c.lat, c.lon)
            if (d < bestDist) {
                bestDist = d
                best = c
            }
        }
        return if (best != null && bestDist <= MAX_ISRAEL_DISTANCE_KM) best else null
    }

    fun findCityByName(rawName: String): ImsCity? {
        val norm = normalizeName(rawName)
        if (norm.length < 2) return null
        val cities = loadAllCities()

        for (c in cities) {
            if (normalizeName(c.name) == norm) return c
            if (c.nameEn.isNotEmpty() && normalizeName(c.nameEn) == norm) return c
        }

        val heAlias = EN_ALIASES[norm]
        if (heAlias != null) {
            val aliasNorm = normalizeName(heAlias)
            cities.firstOrNull { normalizeName(it.name).contains(aliasNorm) }?.let { return it }
        }

        return cities
            .filter { c ->
                val nh = normalizeName(c.name)
                val ne = normalizeName(c.nameEn)
                (nh.length >= 3 && (norm.contains(nh) || nh.contains(norm))) ||
                    (ne.length >= 4 && (norm.contains(ne) || ne.contains(norm)))
            }
            .minByOrNull { abs(normalizeName(it.name).length - norm.length) }
    }

    fun fetchForecastByCityId(cityId: Int, forceRefresh: Boolean = false): ImsForecast? {
        if (!forceRefresh) {
            val now = System.currentTimeMillis()
            forecastCache[cityId]?.let { (ts, cached) ->
                if ((now - ts) < CACHE_TTL_MS) return cached
            }
        }
        val city = loadAllCities().firstOrNull { it.id == cityId }
            ?: ImsCity(cityId, "IMS #$cityId", "", 32.0853, 34.7818)
        return fetchForCity(city)
    }

    fun fetchForecastForCity(city: ImsCity, forceRefresh: Boolean = false): ImsForecast? {
        if (!forceRefresh) {
            val now = System.currentTimeMillis()
            forecastCache[city.id]?.let { (ts, cached) ->
                if ((now - ts) < CACHE_TTL_MS) return cached
            }
        }
        return fetchForCity(city)
    }

    fun fetchForecast(lat: Double, lon: Double, forceRefresh: Boolean = false): ImsForecast? {
        val city = findNearestIsraeliCity(lat, lon) ?: return null
        return fetchForecastForCity(city, forceRefresh)
    }

    private fun fetchForCity(city: ImsCity): ImsForecast? = withInternalFetch {
        lastError = null
        val endpoints = listOf(
            "https://ims.gov.il/he/forecast_data/${city.id}",
            "https://ims.gov.il/he/full_forecast_data/${city.id}"
        )

        for (endpoint in endpoints) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL(endpoint)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Android 15; Mobile)")
                    setRequestProperty("Accept", "application/json")
                }
                val code = conn.responseCode
                if (code != 200) {
                    lastError = "HTTP $code ($endpoint)"
                    continue
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val parsed = parseImsJson(city, body)
                if (parsed != null) {
                    forecastCache[city.id] = System.currentTimeMillis() to parsed
                    lastError = null
                    return@withInternalFetch parsed
                } else {
                    lastError = "JSON parse empty ($endpoint): ${body.take(120)}"
                }
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
            } finally {
                conn?.disconnect()
            }
        }
        null
    }

    private fun optDoubleStrict(obj: JSONObject, vararg keys: String): Double? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val raw = obj.opt(k) ?: continue
            when (raw) {
                is Number -> return raw.toDouble()
                is String -> raw.trim().toDoubleOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun optIntStrict(obj: JSONObject, vararg keys: String): Int? {
        return optDoubleStrict(obj, *keys)?.roundToInt()
    }

    private fun normalizeHour(rawHour: String): String? {
        val trimmed = rawHour.trim()
        HOUR_COLON_REGEX.find(trimmed)?.let { m ->
            val hh = m.groupValues[1].padStart(2, '0')
            val mm = m.groupValues[2]
            return "$hh:$mm"
        }
        HOUR_PLAIN_REGEX.find(trimmed)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return null
            if (h in 0..24) return "${h.toString().padStart(2, '0')}:00"
        }
        HOUR_COMPACT_REGEX.find(trimmed)?.let { m ->
            return "${m.groupValues[1]}:${m.groupValues[2]}"
        }
        return null
    }

    private fun currentIsraelDateTimeKey(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Jerusalem")
        return sdf.format(Date())
    }

    private fun currentIsraelDateKey(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("Asia/Jerusalem")
        return sdf.format(Date())
    }

    private fun parseImsJson(city: ImsCity, jsonStr: String): ImsForecast? {
        val root = JSONObject(jsonStr)
        val data = root.optJSONObject("data") ?: return null
        val forecastData = data.optJSONObject("forecast_data") ?: data

        val dailyList = mutableListOf<ImsDailyItem>()
        val allHourly = mutableListOf<ImsHourlyItem>()

        val todayKey = currentIsraelDateKey()
        val dates = forecastData.keys().asSequence()
            .filter { it.matches(DATE_REGEX) }
            .toList()
            .sorted()

        for (date in dates) {
            if (date < todayKey) continue
            val dayObj = forecastData.optJSONObject(date) ?: continue

            dayObj.optJSONObject("daily")?.let { d ->
                val minT = optIntStrict(d, "minimum_temperature", "min_temp")
                val maxT = optIntStrict(d, "maximum_temperature", "max_temp")
                val wCode = optIntStrict(d, "weather_code") ?: 1250
                if (minT != null || maxT != null) {
                    dailyList.add(ImsDailyItem(date, minT, maxT, wCode))
                }
            }

            val hourlyRaw = dayObj.opt("hourly")
            if (hourlyRaw is JSONObject) {
                val hourEntries = hourlyRaw.keys().asSequence()
                    .mapNotNull { rawKey ->
                        val norm = normalizeHour(rawKey) ?: return@mapNotNull null
                        val obj = hourlyRaw.optJSONObject(rawKey) ?: return@mapNotNull null
                        norm to obj
                    }
                    .sortedBy { it.first }
                    .toList()

                for ((hhmm, h) in hourEntries) {
                    val temp = optIntStrict(h, "precise_temperature", "temperature", "temp") ?: continue
                    val wCode = optIntStrict(h, "weather_code") ?: 1250
                    val rain = optDoubleStrict(h, "rain") ?: 0.0
                    allHourly.add(ImsHourlyItem("$date $hhmm", temp, wCode, rain))
                }
            } else if (hourlyRaw is JSONArray) {
                for (i in 0 until hourlyRaw.length()) {
                    val h = hourlyRaw.optJSONObject(i) ?: continue
                    val rawTime = h.optString("hour", h.optString("time", ""))
                    val hhmm = normalizeHour(rawTime) ?: "${i.toString().padStart(2, '0')}:00"
                    val temp = optIntStrict(h, "precise_temperature", "temperature", "temp") ?: continue
                    val wCode = optIntStrict(h, "weather_code") ?: 1250
                    val rain = optDoubleStrict(h, "rain") ?: 0.0
                    allHourly.add(ImsHourlyItem("$date $hhmm", temp, wCode, rain))
                }
            }
        }

        if (dailyList.isEmpty() && allHourly.isEmpty()) return null

        val sortedHourly = allHourly.sortedBy { it.dateTimeKey }
        val nowKey = currentIsraelDateTimeKey()

        val currentIdx = sortedHourly.indexOfLast { it.dateTimeKey <= nowKey }
            .let { idx -> if (idx >= 0) idx else 0 }

        val currentSlot = sortedHourly.getOrNull(currentIdx)
        val upcoming = if (sortedHourly.isNotEmpty()) {
            sortedHourly.subList(currentIdx, sortedHourly.size)
        } else {
            emptyList()
        }

        val today = dailyList.firstOrNull()
        val currentTemp = currentSlot?.temp ?: today?.maxTemp ?: today?.minTemp ?: return null
        val currentCode = currentSlot?.weatherCode ?: today?.weatherCode ?: 1250

        return ImsForecast(
            cityId = city.id,
            cityName = city.name,
            currentTemp = currentTemp,
            currentWeatherCode = currentCode,
            daily = dailyList,
            upcomingHourly = upcoming
        )
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
