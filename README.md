# OnePlusILWeatherMod (IMS Only v2.1)

LSPosed module for `net.oneplus.weather` and `com.coloros.weather.service`:
- Fixed signing keystore (`app/module.jks`) so updates install in-place without uninstalling
- Hidden from launcher app drawer (opens only via LSPosed Manager settings icon)
- High-contrast dark Settings UI with 175 IMS cities selector + live connection test
- OkHttp 4 / R8-compatible ResponseBody reconstruction (fixes `NoSuchMethodError`)
