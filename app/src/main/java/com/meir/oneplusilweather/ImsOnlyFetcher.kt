package com.meir.oneplusilweather

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class ImsCity(val id: Int, val name: String, val lat: Double, val lon: Double)

data class ImsHourlyItem(
    val hour: String,
    val temp: Int,
    val weatherCode: Int,
    val rainMm: Double
)

data class ImsDailyItem(
    val date: String,
    val minTemp: Int,
    val maxTemp: Int,
    val weatherCode: Int
)

data class ImsForecast(
    val cityId: Int,
    val cityName: String,
    val currentTemp: Int,
    val currentWeatherCode: Int,
    val daily: List<ImsDailyItem>,
    val hourly: List<ImsHourlyItem>
)

object ImsOnlyFetcher {

    @Volatile
    private var cachedCities: List<ImsCity>? = null

    @Volatile
    private var lastForecast: Pair<Long, ImsForecast>? = null

    private const val CACHE_TTL_MS = 10 * 60 * 1000L // 10 minutes

    fun loadAllCities(): List<ImsCity> {
        cachedCities?.let { if (it.isNotEmpty()) return it }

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
                val data = JSONObject(body).optJSONObject("data") ?: return fallbackCities()

                val keys = data.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = data.optJSONObject(key) ?: continue
                    val id = obj.optString("lid", key).toIntOrNull() ?: continue
                    val name = obj.optString("name", "")
                    val lat = obj.optString("lat", "").toDoubleOrNull() ?: continue
                    val lon = obj.optString("lon", "").toDoubleOrNull() ?: continue
                    list.add(ImsCity(id, name, lat, lon))
                }
            }
        } catch (_: Exception) {
        } finally {
            conn.disconnect()
        }

        if (list.isNotEmpty()) {
            cachedCities = list
            return list
        }
        return fallbackCities()
    }

    private fun fallbackCities(): List<ImsCity> = listOf(
        ImsCity(1, "תל אביב - יפו", 32.0853, 34.7818),
        ImsCity(2, "ירושלים", 31.7683, 35.2137),
        ImsCity(3, "חיפה", 32.7940, 34.9896),
        ImsCity(4, "באר שבע", 31.2529, 34.7915),
        ImsCity(5, "אילת", 29.5577, 34.9519),
        ImsCity(6, "טבריה", 32.7922, 35.5312),
        ImsCity(7, "צפת", 32.9646, 35.4960),
        ImsCity(124, "בני ברק", 32.0834, 34.8344)
    )

    fun findNearestCity(lat: Double, lon: Double): ImsCity {
        val cities = loadAllCities()
        return cities.minByOrNull { haversineKm(lat, lon, it.lat, it.lon) } ?: cities.first()
    }

    fun fetchForecastByCityId(cityId: Int): ImsForecast? {
        val now = System.currentTimeMillis()
        lastForecast?.let { (ts, cached) ->
            if (cached.cityId == cityId && (now - ts) < CACHE_TTL_MS) return cached
        }
        val city = loadAllCities().firstOrNull { it.id == cityId }
            ?: ImsCity(cityId, "IMS #$cityId", 32.0853, 34.7818)
        return fetchForCity(city)
    }

    fun fetchForecast(lat: Double, lon: Double): ImsForecast? {
        val city = findNearestCity(lat, lon)
        val now = System.currentTimeMillis()
        lastForecast?.let { (ts, cached) ->
            if (cached.cityId == city.id && (now - ts) < CACHE_TTL_MS) return cached
        }
        return fetchForCity(city)
    }

    private fun fetchForCity(city: ImsCity): ImsForecast? {
        val url = URL("https://ims.gov.il/he/full_forecast_data/${city.id}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android 15; Mobile)")
            setRequestProperty("Accept", "application/json")
        }

        return try {
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val parsed = parseImsJson(city, body)
            if (parsed != null) {
                lastForecast = System.currentTimeMillis() to parsed
            }
            parsed
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun parseImsJson(city: ImsCity, jsonStr: String): ImsForecast? {
        val root = JSONObject(jsonStr)
        val data = root.optJSONObject("data") ?: return null
        val forecastData = data.optJSONObject("forecast_data") ?: return null

        val dailyList = mutableListOf<ImsDailyItem>()
        val hourlyList = mutableListOf<ImsHourlyItem>()

        val dates = forecastData.keys().asSequence().toList().sorted()
        for (date in dates) {
            val dayObj = forecastData.optJSONObject(date) ?: continue

            dayObj.optJSONObject("daily")?.let { d ->
                dailyList.add(
                    ImsDailyItem(
                        date = date,
                        minTemp = d.optString("minimum_temperature", "0").toDoubleOrNull()?.toInt() ?: 0,
                        maxTemp = d.optString("maximum_temperature", "0").toDoubleOrNull()?.toInt() ?: 0,
                        weatherCode = d.optString("weather_code", "1250").toIntOrNull() ?: 1250
                    )
                )
            }

            dayObj.optJSONObject("hourly")?.let { hMap ->
                val hours = hMap.keys().asSequence().toList().sorted()
                for (hour in hours) {
                    val h = hMap.optJSONObject(hour) ?: continue
                    hourlyList.add(
                        ImsHourlyItem(
                            hour = "$date $hour",
                            temp = h.optString("temperature", "0").toDoubleOrNull()?.toInt() ?: 0,
                            weatherCode = h.optString("weather_code", "1250").toIntOrNull() ?: 1250,
                            rainMm = h.optString("rain", "0").toDoubleOrNull() ?: 0.0
                        )
                    )
                }
            }
        }

        val current = hourlyList.firstOrNull()
        val today = dailyList.firstOrNull()

        return ImsForecast(
            cityId = city.id,
            cityName = city.name,
            currentTemp = current?.temp ?: today?.maxTemp ?: 0,
            currentWeatherCode = current?.weatherCode ?: today?.weatherCode ?: 1250,
            daily = dailyList,
            hourly = hourlyList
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
