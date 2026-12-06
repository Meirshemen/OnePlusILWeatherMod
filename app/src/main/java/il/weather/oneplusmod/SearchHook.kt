package il.weather.oneplusmod

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap

/**
 * Hooks OnePlus Weather's SearchDataSource so searching any Israeli city
 * in Hebrew or English (e.g., "בני ברק", "ירושלים", "פתח תקווה")
 * injects matching Israeli cities from Open-Meteo Geocoding directly into the search results.
 */
object SearchHook {

    private const val CLASS_SEARCH_DS = "com.oplus.weather.service.network.datasource.SearchDataSource"
    private const val CLASS_CITY_BEAN = "com.oplus.weather.service.network.CityInfoBean"

    private val queryByInstance = Collections.synchronizedMap(WeakHashMap<Any, String>())

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val searchCls = XposedHelpers.findClassIfExists(CLASS_SEARCH_DS, lpparam.classLoader)
        val cityBeanCls = XposedHelpers.findClassIfExists(CLASS_CITY_BEAN, lpparam.classLoader)
        if (searchCls == null || cityBeanCls == null) {
            XposedBridge.log("${HookEntry.TAG}: SearchHook skipped (classes not found)")
            return
        }

        // Capture the search keyword whenever startSearch(word, ...) is called
        XposedBridge.hookAllMethods(searchCls, "startSearch", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val word = param.args.firstOrNull { it is String } as? String
                if (!word.isNullOrBlank()) {
                    queryByInstance[param.thisObject] = word.trim()
                }
            }
        })

        // Inject Israeli cities into resultToCityInfo(List) -> List<CityInfoBean>
        XposedBridge.hookAllMethods(searchCls, "resultToCityInfo", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    val query = queryByInstance[param.thisObject] ?: return
                    val extraCities = buildIsraeliCityBeans(query, cityBeanCls)
                    if (extraCities.isEmpty()) return

                    val merged = ArrayList<Any>()
                    merged.addAll(extraCities)

                    val existing = param.result as? List<*>
                    if (existing != null) {
                        val seenNames = extraCities.mapNotNull {
                            try { XposedHelpers.callMethod(it, "getCityName") as? String } catch (_: Throwable) { null }
                        }.map { it.lowercase(Locale.ROOT) }.toHashSet()

                        for (item in existing) {
                            if (item == null) continue
                            val n = try { XposedHelpers.callMethod(item, "getCityName") as? String } catch (_: Throwable) { null }
                            if (n == null || !seenNames.contains(n.lowercase(Locale.ROOT))) {
                                merged.add(item)
                            }
                        }
                    }

                    param.result = merged
                    XposedBridge.log("${HookEntry.TAG}: SearchHook injected ${extraCities.size} IL cities for '$query'")
                } catch (t: Throwable) {
                    XposedBridge.log("${HookEntry.TAG}: SearchHook error: ${t.message}")
                }
            }
        })

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_SEARCH_DS (Hebrew/IL city search)")
    }

    private fun buildIsraeliCityBeans(query: String, cityBeanCls: Class<*>): List<Any> {
        val hits = WeatherFetcher.searchIsraeliCities(query)
        if (hits.isEmpty()) return emptyList()

        val beans = mutableListOf<Any>()
        for (hit in hits) {
            try {
                val bean = XposedHelpers.newInstance(cityBeanCls)
                val geoHash = WeatherFetcher.encodeGeoHash(hit.lat, hit.lon, 7)
                val locKey = String.format(Locale.US, "IL_%.4f_%.4f", hit.lat, hit.lon)

                XposedHelpers.callMethod(bean, "setCityName", hit.nameHe)
                XposedHelpers.callMethod(bean, "setCityNameEn", hit.nameEn)
                XposedHelpers.callMethod(bean, "setEnName", hit.nameEn)
                XposedHelpers.callMethod(bean, "setPlaceName", hit.nameHe)
                XposedHelpers.callMethod(bean, "setHighlightDisplayName", hit.nameHe)
                XposedHelpers.callMethod(bean, "setCountryName", hit.countryName)
                XposedHelpers.callMethod(bean, "setCountryEnName", if (hit.countryCode == "IL") "Israel" else hit.countryName)
                XposedHelpers.callMethod(bean, "setCountryID", hit.countryCode.ifBlank { "IL" })
                if (hit.region.isNotBlank()) {
                    XposedHelpers.callMethod(bean, "setRegionName", hit.region)
                    XposedHelpers.callMethod(bean, "setRegionEnName", hit.region)
                }
                XposedHelpers.callMethod(bean, "setLatitude", hit.lat)
                XposedHelpers.callMethod(bean, "setLongitude", hit.lon)
                XposedHelpers.callMethod(bean, "setGeoHash", geoHash)
                XposedHelpers.callMethod(bean, "setLocationKey", locKey)
                XposedHelpers.callMethod(bean, "setTimezone", hit.timezone)
                XposedHelpers.callMethod(bean, "setLanguage", "iw-IL")
                beans.add(bean)
            } catch (t: Throwable) {
                XposedBridge.log("${HookEntry.TAG}: Failed to build CityInfoBean for ${hit.nameHe}: ${t.message}")
            }
        }
        return beans
    }
}
