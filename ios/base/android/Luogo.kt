package android.location
import pb.ponte.sistema
class Location(val latitude: Double = 0.0, val longitude: Double = 0.0, val speed: Float = 0f, private val v: Boolean = true) { fun hasSpeed() = v }
fun interface LocationListener { fun onLocationChanged(l: Location); fun onProviderEnabled(p: String) {}; fun onProviderDisabled(p: String) {} }
class LocationManager { companion object { const val GPS_PROVIDER = "gps"; const val NETWORK_PROVIDER = "network" }
    fun requestLocationUpdates(p: String, t: Long, d: Float, l: LocationListener, k: android.os.Looper?) { sistema.altro("posizione", { v: Float -> l.onLocationChanged(Location(speed = maxOf(0f, v), v = v >= 0)) }) }
    fun removeUpdates(l: LocationListener) { sistema.altro("posizione", null) }; fun isProviderEnabled(p: String) = true }
