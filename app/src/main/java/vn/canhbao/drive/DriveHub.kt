package vn.canhbao.drive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import vn.canhbao.core.AlertEngine
import vn.canhbao.core.DriveState
import vn.canhbao.core.EngineConfig
import vn.canhbao.core.Event
import vn.canhbao.core.Fix
import vn.canhbao.core.Geo
import vn.canhbao.core.HeadingFilter
import vn.canhbao.core.HeadingFusion
import vn.canhbao.core.Kind
import vn.canhbao.core.Poi
import vn.canhbao.data.DataStore
import vn.canhbao.data.Prefs
import vn.canhbao.data.UserPoints
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Một nguồn duy nhất cho cả điện thoại và màn hình xe: đọc GPS, chạy engine ở luồng nền, phát trạng thái ở luồng chính.
 * Giữ chạy khi còn ít nhất một bên cần (màn hình điện thoại, dịch vụ nền, màn hình xe).
 */
@SuppressLint("StaticFieldLeak") // chỉ giữ application context
object DriveHub {
    interface Listener {
        fun onState(state: DriveState)
        fun onEvents(events: List<Event>) {}
        /** Hướng xe theo con quay vừa đổi, gọi nhiều lần mỗi giây. */
        fun onHeading() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val holders = HashSet<String>()
    private var worker: Handler? = null
    private var ctx: Context? = null
    private var voice: Voice? = null
    private var points: UserPoints? = null

    private val engine = AlertEngine(DataStore)
    private var dataGeneration = -1
    private var lastFix: Fix? = null
    private val headings = HeadingFilter()

    // Hướng để vẽ, chỉ dùng ở luồng chính.
    private val fusion = HeadingFusion()
    private var sensor: HeadingSensor? = null
    private val viewers = HashSet<String>()
    private var toldHeading = Float.NaN

    @Volatile var state: DriveState = DriveState.EMPTY
        private set
    /** Cài đặt và camera tự lưu, để màn hình vẽ đúng những gì người dùng chọn. */
    @Volatile var mapConfig = EngineConfig()
        private set
    @Volatile var userCameras: List<Poi> = emptyList()
        private set
    val running get() = holders.isNotEmpty()
    val userPoints: UserPoints? get() = points

    fun hasPermission(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun addListener(l: Listener) { listeners += l; l.onState(state) }
    fun removeListener(l: Listener) { listeners -= l }

    /** Gọi ở luồng chính. Trả về false nếu chưa có quyền vị trí. */
    @SuppressLint("MissingPermission")
    fun acquire(context: Context, who: String): Boolean {
        val c = context.applicationContext
        if (!hasPermission(c)) return false
        val first = holders.isEmpty()
        holders += who
        if (!first) return true
        ctx = c
        points = points ?: UserPoints(c)
        voice = Voice(c)
        val t = HandlerThread("drive").apply { start() }
        worker = Handler(t.looper).also { w ->
            w.post { DataStore.open(c); applySettings(c) }
        }
        val lm = c.getSystemService(LocationManager::class.java)
        val provider = when {
            LocationManager.GPS_PROVIDER in lm.allProviders -> LocationManager.GPS_PROVIDER
            else -> lm.allProviders.firstOrNull { it != LocationManager.PASSIVE_PROVIDER } ?: LocationManager.PASSIVE_PROVIDER
        }
        lm.requestLocationUpdates(provider, 1000L, 0f, gps, t.looper)
        updateSensor()
        return true
    }

    fun release(who: String) {
        if (!holders.remove(who) || holders.isNotEmpty()) return
        ctx?.getSystemService(LocationManager::class.java)?.removeUpdates(gps)
        worker?.looper?.quitSafely()
        worker = null
        voice?.close()
        voice = null
        lastFix = null
        updateSensor()
        fusion.reset()
        state = DriveState.EMPTY
        notifyListeners()
    }

    /** Báo có màn hình đang xem bản đồ hay không, để chỉ bật con quay khi cần. */
    fun viewer(who: String, visible: Boolean) {
        if (visible) viewers += who else viewers -= who
        updateSensor()
    }

    /** Hướng xe ngay lúc này, NaN khi máy không có con quay hoặc chưa biết hướng. */
    fun headingNow(nowMs: Long): Float = if (fusion.alive(nowMs)) fusion.heading else Float.NaN

    private fun updateSensor() {
        val c = ctx
        if (c == null || !running || viewers.isEmpty()) { sensor?.stop(); sensor = null; return }
        if (sensor == null) sensor = HeadingSensor(c, fusion, ::headingChanged).also { it.start() }
    }

    private fun headingChanged() {
        val h = fusion.heading
        if (h.isNaN() || Geo.angle(h.toDouble(), toldHeading.toDouble()) < 0.4) return
        toldHeading = h
        listeners.forEach { it.onHeading() }
    }

    fun notifyListeners() { listeners.forEach { it.onState(state) } }

    /** Gọi sau khi đổi cài đặt. */
    fun refreshSettings() { val c = ctx ?: return; worker?.post { applySettings(c) } }

    private fun applySettings(c: Context) {
        engine.config = Prefs(c).engineConfig()
        engine.userPois = points?.pois() ?: emptyList()
        mapConfig = engine.config
        userCameras = engine.userPois.filter { it.kind.camera }
    }

    /** Lưu điểm tại vị trí hiện tại. Trả về null nếu chưa có GPS. */
    fun report(kind: Kind, value: Int = 0): String? {
        val s = state
        val fix = s.fix ?: return null
        val p = points ?: return null
        val poi = p.add(kind, fix, s.heading, value)
        refreshSettings()
        return poi.describe()
    }

    fun undoReport(): Boolean = (points?.removeLast() ?: false).also { refreshSettings() }

    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) = process(l)
        // Android 9-10 vẫn gọi các hàm này; thiếu là văng app.
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {
            main.post { state = state.copy(fix = null); listeners.forEach { it.onState(state) } }
        }
        @Deprecated("Chỉ cho Android cũ")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun process(l: Location) {
        if (l.hasAccuracy() && l.accuracy > 80f) return
        val prev = lastFix
        val time = l.elapsedRealtimeNanos / 1_000_000
        // Một số máy không trả tốc độ: tự tính từ hai lần định vị.
        val dt = prev?.let { (time - it.timeMs) / 1000.0 } ?: 0.0
        val moved = prev?.let { Geo.dist(it.lat, it.lon, l.latitude, l.longitude) } ?: 0.0
        val speed = if (l.hasSpeed()) l.speed else if (dt in 0.5..5.0) (moved / dt).toFloat() else 0f
        val bearing = headings.next(l.latitude, l.longitude, if (l.hasBearing()) l.bearing else Float.NaN, time)
        val fix = Fix(l.latitude, l.longitude, speed, bearing, if (l.hasAccuracy()) l.accuracy else 20f, time)
        lastFix = fix
        if (dataGeneration != DataStore.generation) { dataGeneration = DataStore.generation; engine.reloadData() }
        val (s, events) = engine.update(fix)
        main.post {
            if (!running) return@post
            state = s
            fusion.onGps(bearing, speed, time, SystemClock.elapsedRealtime())
            listeners.forEach { it.onState(s) }
            if (events.isNotEmpty()) {
                val c = ctx
                if (c != null) voice?.speak(events, Prefs(c))
                listeners.forEach { it.onEvents(events) }
            }
        }
    }
}
