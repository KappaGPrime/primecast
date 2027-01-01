package android.net.wifi
class WifiManager { companion object { const val WIFI_MODE_FULL_LOW_LATENCY = 4; const val WIFI_MODE_FULL_HIGH_PERF = 3 }; class WifiLock { var isHeld = false; fun acquire() { isHeld = true }; fun release() { isHeld = false }; fun setReferenceCounted(b: Boolean) {} }; fun createWifiLock(m: Int, t: String) = WifiLock() }
