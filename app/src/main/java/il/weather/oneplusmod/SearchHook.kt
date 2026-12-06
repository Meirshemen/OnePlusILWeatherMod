package il.weather.oneplusmod

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Proxy
import java.util.Locale

/**
 * Hooks SearchService.searchCity(int, String word, String lang, CoroutineScope, boolean, Function1 callback)
 * and wraps the result callback so that even when HeyTap returns 0 results for Israeli cities
 * (e.g., "טבריה", "בני ברק", "ירושלים"), matching Israeli cities from Open-Meteo Geocoding
 * are converted via SearchService.resultToCityInfoLocal() and injected at the top of the list.
 */
object SearchHook {

    private const val CLASS_SEARCH_SERVICE = "com.oplus.weather.service.service.SearchService"
    private const val CLASS_CITY_BEAN = "com.oplus.weather.service.network.CityInfoBean"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val serviceCls = XposedHelpers.findClassIfExists(CLASS_SEARCH_SERVICE, lpparam.classLoader)
        val cityBeanCls = XposedHelpers.findClassIfExists(CLASS_CITY_BEAN, lpparam.classLoader)
        val fn1Cls = XposedHelpers.findClassIfExists("kotlin.jvm.functions.Function1", lpparam.classLoader)
        if (serviceCls == null || cityBeanCls == null || fn1Cls == null) {
            XposedBridge.log("${HookEntry.TAG}: SearchHook skipped (classes not found)")
            return
        }

        XposedBridge.hookAllMethods(serviceCls, "searchCity", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                try {
                    val args = param.args
                    if (args.size < 6) return
                    val query = (args[1] as? String)?.trim() ?: return
                    if (query.length < 2) return
                    val origCallback = args[5] ?: return
                    if (!fn1Cls.isInstance(origCallback)) return

                    val serviceInstance = param.thisObject
                    val wrapped = Proxy.newProxyInstance(
                        lpparam.classLoader,
                        arrayOf(fn1Cls)
                    ) { _, method, cbArgs ->
                        if (method.name == "invoke") {
                            val originalList = cbArgs?.getOrNull(0) as? List<*>
                            val merged = mergeIsraeliResults(serviceInstance, cityBeanCls, query, originalList)
                            XposedHelpers.callMethod(origCallback, "invoke", merged)
                        } else {
                            method.invoke(origCallback, *(cbArgs ?: emptyArray()))
                        }
                    }
                    args[5] = wrapped
                } catch (t: Throwable) {
                    XposedBridge.log("${HookEntry.TAG}: SearchHook.searchCity wrap error: ${t.message}")
                }
            }
        })

        XposedBridge.log("${HookEntry.TAG}: Hooked $CLASS_SEARCH_SERVICE.searchCity (Hebrew/IL city search)")
    }

    private fun mergeIsraeliResults(
        serviceInstance: Any,
        cityBeanCls: Class<*>,
        query: String,
        originalList: List<*>?
    ): List<Any> {
        val merged = ArrayList<Any>()
        val extraLocals = buildIsraeliCityLocals(serviceInstance, cityBeanCls, query)
        merged.addAll(extraLocals)

        if (!originalList.isNullOrEmpty()) {
            val seen = extraLocals.mapNotNull {
                try { XposedHelpers.callMethod(it, "getCityName") as? String } catch (_: Throwable) { null }
            }.map { it.lowercase(Locale.ROOT) }.toHashSet()

            for (item in originalList) {
                if (item == null) continue
                val n = try { XposedHelpers.callMethod(item, "getCityName") as? String } catch (_: Throwable) { null }
                if (n == null || !seen.contains(n.lowercase(Locale.ROOT))) {
                    merged.add(item)
                }
            }
        }
        if (extraLocals.isNotEmpty()) {
            XposedBridge.log("${HookEntry.TAG}: SearchService injected ${extraLocals.size} IL cities for '$query'")
        }
        return merged
    }

    private fun buildIsraeliCityLocals(
        serviceInstance: Any,
        cityBeanCls: Class<*>,
        query: String
    ): List<Any> {
        val hits = WeatherFetcher.searchIsraeliCities(query)
        if (hits.isEmpty()) return emptyList()

        val locals = mutableListOf<Any>()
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
                XposedHelpers.callMethod(bean, "setTimezone", "Asia/Jerusalem")
                XposedHelpers.callMethod(bean, "setLanguage", "iw-IL")

                android.app.AndroidAppHelper.currentApplication()?.let { appCtx ->
                    ModConfig.saveCustomCityMeta(appCtx, locKey, hit.nameHe, hit.region, hit.lat, hit.lon)
                }
                val local = XposedHelpers.callMethod(serviceInstance, "resultToCityInfoLocal", bean)
                if (local != null) {
                    locals.add(local)
                }
            } catch (t: Throwable) {
                XposedBridge.log("${HookEntry.TAG}: Failed to convert ${hit.nameHe} to CityInfoLocal: ${t.message}")
            }
        }
        return locals
    }
}
