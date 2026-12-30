package vn.canhbao.data

import android.content.Context
import vn.canhbao.core.EngineConfig
import vn.canhbao.core.Vehicle

class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("cai-dat", Context.MODE_PRIVATE)

    var voice by Bool("voice", true)
    var voiceTurns by Bool("voiceTurns", false)
    var cameras by Bool("cameras", true)
    var plannedCameras by Bool("plannedCameras", true)
    var turnSigns by Bool("turnSigns", true)
    var accessSigns by Bool("accessSigns", true)
    /** Bản đồ luôn để hướng bắc ở trên thay vì hướng xe chạy. */
    var northUp by Bool("northUp", false)
    var wifiOnly by Bool("wifiOnly", true)

    var vehicle: Vehicle
        get() = runCatching { Vehicle.valueOf(p.getString("vehicle", null) ?: "") }.getOrDefault(Vehicle.CAR)
        set(v) = p.edit().putString("vehicle", v.name).apply()
    var tolerance: Int
        get() = p.getInt("tolerance", 3)
        set(v) = p.edit().putInt("tolerance", v).apply()
    var lastCheck: Long
        get() = p.getLong("lastCheck", 0)
        set(v) = p.edit().putLong("lastCheck", v).apply()
    var acceptedNotice by Bool("acceptedNotice", false)

    fun engineConfig() = EngineConfig(vehicle, tolerance, cameras, plannedCameras, turnSigns, accessSigns)

    private inner class Bool(val key: String, val def: Boolean) {
        operator fun getValue(t: Any?, prop: kotlin.reflect.KProperty<*>) = p.getBoolean(key, def)
        operator fun setValue(t: Any?, prop: kotlin.reflect.KProperty<*>, v: Boolean) = p.edit().putBoolean(key, v).apply()
    }
}
