package com.meir.oneplusilweather

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class MainHook : IXposedHookLoadPackage {

    companion object {
        private const val TAG = "[OnePlusILWeather-IMS]"
        private val TARGET_PACKAGES = setOf(
            "net.oneplus.weather",
            "com.coloros.weather.service"
        )
        private val FORECAST_URL_HINTS = listOf(
            "/weather/data/", "gzipjson", "/forecast", "/current", "/hourly",
            "/daily", "/conditions", "/observation", "weather-data"
        )
        private val LOCATION_OBSERVE_HINTS = listOf(
            "/location/", "/city/", "/search", "/locate"
        )
        private val SKIP_URL_HINTS = listOf(
            "ims.gov.il", "/app/config", "/suggest", "/autocomplete", "/hotcity",
            "analytics", "/log", "/ad/", "/splash", "/update", "/version"
        )
        private val LAT_REGEX = Pattern.compile("(?:lat|latitude)=([0-9.-]+)")
        private val LON_REGEX = Pattern.compile("(?:lon|lng|longitude)=([0-9.-]+)")
        private val AUTH_MASK_REGEX = Regex("authCode=[^&]+")

        /** Passive read-only map of Allawnos/OnePlus locationId -> JsonLocationInfo */
        private val passiveLocationMap = ConcurrentHashMap<String, JsonLocationInfo>()
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName !in TARGET_PACKAGES) return

        val cfg = Prefs.readConfig()
        XposedBridge.log("$TAG Loaded v2.6 in: ${lpparam.packageName} (enabled=${cfg.enabled}, city=${cfg.cityName})")

        Thread {
            val cities = ImsOnlyFetcher.loadAllCities()
            XposedBridge.log("$TAG Loaded ${cities.size} IMS cities (HE+EN)")
        }.start()

        if (lpparam.packageName == "net.oneplus.weather") {
            SettingsUiHook.install()
        }

        hookHttpUrlConnection()
        hookOkHttp(lpparam.classLoader)
    }

    private fun isForecastRequest(url: String): Boolean {
        val lower = url.lowercase()
        if (SKIP_URL_HINTS.any { lower.contains(it) }) return false
        if (LOCATION_OBSERVE_HINTS.any { lower.contains(it) }) return false
        return FORECAST_URL_HINTS.any { lower.contains(it) }
    }

    private fun isLocationObserveRequest(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("ims.gov.il")) return false
        return (lower.contains("weather") || lower.contains("allawnos") || lower.contains("heytap")) &&
            LOCATION_OBSERVE_HINTS.any { lower.contains(it) }
    }

    private fun maskUrl(url: String): String = url.replace(AUTH_MASK_REGEX, "authCode=***")

    private fun isGzip(bytes: ByteArray): Boolean {
        return bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
    }

    private fun gunzip(bytes: ByteArray): String {
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { gis ->
            gis.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun gzip(text: String): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { gos ->
            gos.write(text.toByteArray(Charsets.UTF_8))
        }
        return bos.toByteArray()
    }

    private fun extractRequestBodyText(request: Any, classLoader: ClassLoader): String {
        return try {
            val reqBody = XposedHelpers.callMethod(request, "body") ?: return ""
            val len = runCatching { XposedHelpers.callMethod(reqBody, "contentLength") as? Long }.getOrNull() ?: -1L
            if (len > 16384L) return ""
            val isOneShot = runCatching { XposedHelpers.callMethod(reqBody, "isOneShot") as? Boolean }.getOrNull() ?: false
            if (isOneShot) return ""

            val bufferCls = XposedHelpers.findClassIfExists("okio.Buffer", classLoader) ?: return ""
            val buffer = bufferCls.getDeclaredConstructor().newInstance()
            XposedHelpers.callMethod(reqBody, "writeTo", buffer)
            val raw = XposedHelpers.callMethod(buffer, "readByteArray") as? ByteArray ?: return ""
            if (isGzip(raw)) gunzip(raw) else raw.toString(Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun observeLocationPayload(rawBytes: ByteArray, debug: Boolean) {
        try {
            val plain = if (isGzip(rawBytes)) gunzip(rawBytes) else rawBytes.toString(Charsets.UTF_8)
            val entries = JsonPatcher.extractAllLocationEntries(plain)
            var added = 0
            for (entry in entries) {
                for (id in entry.locationIds) {
                    passiveLocationMap[id] = entry
                    added++
                }
            }
            if (debug && added > 0) {
                XposedBridge.log("$TAG Observed $added location ID mappings (total=${passiveLocationMap.size})")
            }
        } catch (_: Throwable) {
        }
    }

    private fun matchFromLocationInfo(loc: JsonLocationInfo, debug: Boolean, label: String): Pair<Boolean, ImsCity?> {
        loc.countryCode?.let { cc ->
            val u = cc.uppercase()
            if (u != "IL" && u != "ISR" && u != "ISRAEL" && u != "ישראל") {
                if (debug) XposedBridge.log("$TAG [$label] Foreign country ($cc) -> skipping IMS")
                return true to null
            }
        }

        if (loc.lat != null && loc.lon != null) {
            val city = ImsOnlyFetcher.findNearestIsraeliCity(loc.lat, loc.lon)
            if (city == null) {
                if (debug) XposedBridge.log("$TAG [$label] Coords (${loc.lat},${loc.lon}) outside Israel -> skipping IMS")
                return true to null
            }
            return true to city
        }

        if (loc.cityNames.isNotEmpty()) {
            for (name in loc.cityNames) {
                val matched = ImsOnlyFetcher.findCityByName(name)
                if (matched != null) {
                    if (debug) XposedBridge.log("$TAG [$label] Matched city '$name' -> IMS ${matched.name} (#${matched.id})")
                    return true to matched
                }
            }
            if (debug) XposedBridge.log("$TAG [$label] City names ${loc.cityNames} not in IMS -> skipping IMS")
            return true to null
        }

        return false to null
    }

    private fun resolveImsForecast(
        url: String,
        reqBodyText: String,
        plainJson: String,
        cfg: ModuleConfig,
        debug: Boolean
    ): ImsForecast? {
        ImsOnlyFetcher.syncCacheBust(cfg.cacheBustTs)

        if (cfg.cityId > 0) {
            return ImsOnlyFetcher.fetchForecastByCityId(cfg.cityId)
        }

        val combinedParams = if (reqBodyText.isNotEmpty()) "$url&$reqBodyText" else url
        val latMatcher = LAT_REGEX.matcher(combinedParams)
        val lonMatcher = LON_REGEX.matcher(combinedParams)
        if (latMatcher.find() && lonMatcher.find()) {
            val lat = latMatcher.group(1)?.toDoubleOrNull()
            val lon = lonMatcher.group(1)?.toDoubleOrNull()
            if (lat != null && lon != null) {
                val city = ImsOnlyFetcher.findNearestIsraeliCity(lat, lon)
                if (city == null) {
                    if (debug) XposedBridge.log("$TAG URL/Req coords ($lat,$lon) outside Israel -> skipping IMS")
                    return null
                }
                return ImsOnlyFetcher.fetchForecastForCity(city)
            }
        }

        val respLoc = JsonPatcher.extractLocationInfo(plainJson)
        val (respDecided, respCity) = matchFromLocationInfo(respLoc, debug, "RespJSON")
        if (respDecided) return respCity?.let { ImsOnlyFetcher.fetchForecastForCity(it) }

        val reqLoc = if (reqBodyText.isNotEmpty()) JsonPatcher.extractLocationInfo(reqBodyText) else JsonLocationInfo()
        val (reqDecided, reqCity) = matchFromLocationInfo(reqLoc, debug, "ReqJSON")
        if (reqDecided) return reqCity?.let { ImsOnlyFetcher.fetchForecastForCity(it) }

        val allIds = respLoc.locationIds + reqLoc.locationIds
        for (id in allIds) {
            val cachedLoc = passiveLocationMap[id] ?: continue
            val (mapDecided, mapCity) = matchFromLocationInfo(cachedLoc, debug, "LocMap:$id")
            if (mapDecided) return mapCity?.let { ImsOnlyFetcher.fetchForecastForCity(it) }
        }

        if (debug) {
            XposedBridge.log("$TAG Auto mode could not identify city (req=${reqBodyText.take(180)}) -> leaving original untouched")
        }
        return null
    }

    /** Returns patched bytes if modified, or null if the original response should stay untouched */
    private fun tryPatchPayload(url: String, reqBodyText: String, rawBytes: ByteArray, source: String): ByteArray? {
        val cfg = Prefs.readConfig()
        if (!cfg.enabled) return null
        val debug = cfg.debugLog

        val compressed = isGzip(rawBytes)
        val plainText = try {
            if (compressed) gunzip(rawBytes) else rawBytes.toString(Charsets.UTF_8)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [$source] Decompress error: ${t.message}")
            return null
        }

        if (debug) {
            val mode = if (compressed) "GZIP" else "PLAIN"
            val topKeys = try {
                if (plainText.trimStart().startsWith("{")) {
                    JSONObject(plainText).keys().asSequence().toList().joinToString(",")
                } else "not-object"
            } catch (_: Exception) {
                "invalid-json"
            }
            val reqHint = if (reqBodyText.isNotEmpty()) " req=${reqBodyText.take(180)}" else ""
            XposedBridge.log("$TAG [$source/$mode] keys=[$topKeys] ${maskUrl(url)}$reqHint -> ${plainText.take(650)}")
        }

        val ims = resolveImsForecast(url, reqBodyText, plainText, cfg, debug) ?: return null

        val patched = JsonPatcher.patchWeatherJson(plainText, ims)
        if (patched != null) {
            XposedBridge.log(
                "$TAG [$source] Patched JSON with IMS (${ims.cityName}, now=${ims.currentTemp}°, days=${ims.daily.size}, hrs=${ims.upcomingHourly.size})"
            )
            return if (compressed) gzip(patched) else patched.toByteArray(Charsets.UTF_8)
        }

        XposedBridge.log("$TAG [$source] No matching temp keys in JSON (returning original untouched)")
        return null
    }

    private fun createOkHttpResponseBodyBytes(
        classLoader: ClassLoader,
        contentType: Any?,
        bytes: ByteArray
    ): Any? {
        val responseBodyCls = XposedHelpers.findClassIfExists("okhttp3.ResponseBody", classLoader) ?: return null
        val mediaTypeCls = contentType?.javaClass
            ?: XposedHelpers.findClassIfExists("okhttp3.MediaType", classLoader)

        fun isMediaTypeParam(paramType: Class<*>): Boolean {
            if (mediaTypeCls != null) return paramType.isAssignableFrom(mediaTypeCls)
            return paramType.name.contains("MediaType")
        }

        fun tryInvokeBytesOn(targetCls: Class<*>, instance: Any?): Any? {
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
                            p0 == ByteArray::class.java && isMediaTypeParam(p1) ->
                                return m.invoke(instance, bytes, contentType)
                            p1 == ByteArray::class.java && isMediaTypeParam(p0) ->
                                return m.invoke(instance, contentType, bytes)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            return null
        }

        val targets = mutableListOf<Pair<Class<*>, Any?>>(responseBodyCls to null)
        for (f in responseBodyCls.declaredFields) {
            if (!Modifier.isStatic(f.modifiers)) continue
            try {
                f.isAccessible = true
                val obj = f.get(null) ?: continue
                if (!responseBodyCls.isInstance(obj)) {
                    targets.add(obj.javaClass to obj)
                }
            } catch (_: Throwable) {
            }
        }

        for ((cls, inst) in targets) {
            tryInvokeBytesOn(cls, inst)?.let { return it }
        }

        try {
            val bufferCls = XposedHelpers.findClassIfExists("okio.Buffer", classLoader) ?: return null
            val buffer = bufferCls.getDeclaredConstructor().newInstance()
            XposedHelpers.callMethod(buffer, "write", bytes)

            for ((cls, inst) in targets) {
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

    private fun hookHttpUrlConnection() {
        try {
            XposedBridge.hookAllMethods(
                HttpURLConnection::class.java,
                "getInputStream",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (ImsOnlyFetcher.isInternalFetch()) return
                        try {
                            val conn = param.thisObject as? HttpURLConnection ?: return
                            val url = conn.url?.toString() ?: return
                            val forecast = isForecastRequest(url)
                            val observe = !forecast && isLocationObserveRequest(url)
                            if (!forecast && !observe) return

                            val origStream = param.result as? InputStream ?: return
                            val rawBytes = origStream.readBytes()
                            if (observe) {
                                observeLocationPayload(rawBytes, Prefs.readConfig().debugLog)
                                param.result = ByteArrayInputStream(rawBytes)
                            } else {
                                val patched = tryPatchPayload(url, "", rawBytes, "HttpURL")
                                param.result = ByteArrayInputStream(patched ?: rawBytes)
                            }
                        } catch (t: Throwable) {
                            XposedBridge.log("$TAG HttpURL safe-catch: ${t.message}")
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG HttpURL hook error: ${t.message}")
        }
    }

    private fun handleOkHttpResponse(param: XC_MethodHook.MethodHookParam, classLoader: ClassLoader) {
        try {
            val response = param.result ?: return
            val request = XposedHelpers.callMethod(response, "request") ?: return
            val url = XposedHelpers.callMethod(request, "url")?.toString() ?: return
            val forecast = isForecastRequest(url)
            val observe = !forecast && isLocationObserveRequest(url)
            if (!forecast && !observe) return

            // Try non-destructive peekBody first so untouched responses & /location/ never get consumed
            val peekedBody = runCatching {
                XposedHelpers.callMethod(response, "peekBody", 1024L * 1024L)
            }.getOrNull()

            if (observe) {
                if (peekedBody != null) {
                    val peekBytes = runCatching { XposedHelpers.callMethod(peekedBody, "bytes") as? ByteArray }.getOrNull()
                    if (peekBytes != null) {
                        observeLocationPayload(peekBytes, Prefs.readConfig().debugLog)
                    }
                }
                return
            }

            val reqBodyText = extractRequestBodyText(request, classLoader)

            if (peekedBody != null) {
                val peekBytes = XposedHelpers.callMethod(peekedBody, "bytes") as? ByteArray ?: return
                val patchedBytes = tryPatchPayload(url, reqBodyText, peekBytes, "OkHttp") ?: return

                val origBody = XposedHelpers.callMethod(response, "body") ?: return
                val contentType = XposedHelpers.callMethod(origBody, "contentType")
                val newBody = createOkHttpResponseBodyBytes(classLoader, contentType, patchedBytes)
                if (newBody != null) {
                    runCatching { XposedHelpers.callMethod(origBody, "close") }
                    val builder = XposedHelpers.callMethod(response, "newBuilder")
                    XposedHelpers.callMethod(builder, "body", newBody)
                    runCatching {
                        XposedHelpers.callMethod(builder, "removeHeader", "Content-Length")
                        XposedHelpers.callMethod(builder, "header", "Content-Length", patchedBytes.size.toString())
                    }
                    param.result = XposedHelpers.callMethod(builder, "build")
                } else {
                    XposedBridge.log("$TAG [OkHttp] Failed to rebuild ResponseBody (original preserved via peekBody)")
                }
                return
            }

            // Fallback if peekBody is unavailable
            val body = XposedHelpers.callMethod(response, "body") ?: return
            val contentType = XposedHelpers.callMethod(body, "contentType")
            val rawBytes = XposedHelpers.callMethod(body, "bytes") as? ByteArray ?: return
            val outBytes = tryPatchPayload(url, reqBodyText, rawBytes, "OkHttp") ?: rawBytes
            val newBody = createOkHttpResponseBodyBytes(classLoader, contentType, outBytes)
            if (newBody != null) {
                val builder = XposedHelpers.callMethod(response, "newBuilder")
                XposedHelpers.callMethod(builder, "body", newBody)
                runCatching {
                    XposedHelpers.callMethod(builder, "removeHeader", "Content-Length")
                    XposedHelpers.callMethod(builder, "header", "Content-Length", outBytes.size.toString())
                }
                param.result = XposedHelpers.callMethod(builder, "build")
            } else {
                XposedBridge.log("$TAG [OkHttp] Failed to rebuild ResponseBody")
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG [OkHttp] safe-catch: ${t.message}")
        }
    }

    private fun hookOkHttp(classLoader: ClassLoader) {
        val candidateClasses = listOf(
            "okhttp3.RealCall",
            "okhttp3.internal.connection.RealCall"
        )
        for (clsName in candidateClasses) {
            try {
                val realCallCls = XposedHelpers.findClassIfExists(clsName, classLoader) ?: continue
                val chainMethods = realCallCls.declaredMethods.filter {
                    it.name.startsWith("getResponseWithInterceptorChain") && it.parameterTypes.isEmpty()
                }
                if (chainMethods.isNotEmpty()) {
                    for (m in chainMethods) {
                        XposedBridge.hookMethod(m, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                handleOkHttpResponse(param, classLoader)
                            }
                        })
                    }
                    XposedBridge.log("$TAG Hooked OkHttp chain method(s) on $clsName (sync+async)")
                } else {
                    XposedBridge.hookAllMethods(
                        realCallCls,
                        "execute",
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                handleOkHttpResponse(param, classLoader)
                            }
                        }
                    )
                    XposedBridge.log("$TAG Hooked OkHttp execute() on $clsName")
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG OkHttp hook error ($clsName): ${t.message}")
            }
        }
    }
}
