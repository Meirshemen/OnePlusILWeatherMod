package il.weather.oneplusmod

/**
 * Maps WMO weather codes (Open-Meteo) and IMS weather codes to
 * OnePlus / ColorOS Weather integer codes (CMA/Oplus standard).
 *
 * Common Oplus Weather codes:
 *  0 = Sunny / Clear
 *  1 = Partly Cloudy
 *  2 = Overcast
 *  3 = Shower
 *  4 = Thunderstorm
 *  7 = Light Rain
 *  8 = Moderate Rain
 *  9 = Heavy Rain
 * 10 = Storm / Very Heavy Rain
 * 14 = Light Snow
 * 15 = Moderate Snow
 * 16 = Heavy Snow
 * 18 = Fog
 * 53 = Haze / Dust
 */
object WeatherCodeMapper {

    fun wmoToOplusCode(wmo: Int): Int = when (wmo) {
        0, 1 -> 0       // Clear / Mainly clear
        2 -> 1          // Partly cloudy
        3 -> 2          // Overcast
        45, 48 -> 18    // Fog / Rime fog
        51, 53, 55 -> 7 // Drizzle -> Light rain
        56, 57 -> 7     // Freezing drizzle
        61 -> 7         // Slight rain
        63 -> 8         // Moderate rain
        65 -> 9         // Heavy rain
        66, 67 -> 8     // Freezing rain
        71, 77 -> 14    // Slight snow / grains
        73 -> 15        // Moderate snow
        75 -> 16        // Heavy snow
        80 -> 3         // Slight rain showers
        81 -> 8         // Moderate rain showers
        82 -> 9         // Violent rain showers
        85 -> 14        // Slight snow showers
        86 -> 16        // Heavy snow showers
        95, 96, 99 -> 4 // Thunderstorm
        else -> 1
    }

    fun imsCodeToOplusCode(imsCode: Int): Int = when (imsCode) {
        1250 -> 0       // Clear
        1220 -> 1       // Partly cloudy
        1230 -> 2       // Cloudy
        1570 -> 53      // Dust / Haze
        1160 -> 18      // Fog
        1530, 1540 -> 3 // Partly cloudy / cloudy, possible rain
        1560 -> 7       // Cloudy, light rain
        1140 -> 8       // Rainy
        1020 -> 4       // Thunderstorms
        1060, 1070 -> 14 // Snow / Light snow
        1080 -> 16      // Heavy snow
        1580, 1590 -> 0 // Hot / Extremely hot (clear)
        else -> 1
    }

    fun windKmhToBeaufort(kmh: Double): Int = when {
        kmh < 1.0 -> 0
        kmh < 6.0 -> 1
        kmh < 12.0 -> 2
        kmh < 20.0 -> 3
        kmh < 29.0 -> 4
        kmh < 39.0 -> 5
        kmh < 50.0 -> 6
        kmh < 62.0 -> 7
        kmh < 75.0 -> 8
        kmh < 89.0 -> 9
        kmh < 103.0 -> 10
        kmh < 118.0 -> 11
        else -> 12
    }
}
