# OnePlusILWeatherMod (IMS Only v2.6)

LSPosed module for `net.oneplus.weather` and `com.coloros.weather.service`:
- In-app Settings card inside OnePlus Weather Settings (Activity name + title fallback + navigation bar inset safe)
- Cross-process `ImsPrefsProvider` with instant multi-process cache invalidation (`cacheBustTs`)
- Sync + Async OkHttp interception (`getResponseWithInterceptorChain` with `execute` fallback)
- Passive read-only `/location/` observer + POST body reader so multi-city switching & adding cities work accurately without falling back to the wrong city
- Context-aware JSON patching (`CURRENT`, `HOURLY`, `DAILY`, `DAY_PART`, `NIGHT_PART`, nested JSON strings)
- Fixed signing keystore (`app/module.jks`) for in-place updates
