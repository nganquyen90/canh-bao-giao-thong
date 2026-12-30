package vn.canhbao.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Vị trí xe tại một khung hình.
 * @param travelled mét đã đi kể từ lần định vị gần nhất.
 * @param heading hướng mũi tên xe, đổi ngay theo con quay.
 * @param course hướng xe chạy trên đường, dùng để xoay bản đồ. Không đổi khi chỉ xoay điện thoại; NaN khi xe đứng yên.
 * @param next đỉnh kế tiếp trên tuyến phía trước, 0 khi xe không bám tuyến.
 */
class Pose(val lat: Double, val lon: Double, val heading: Float, val travelled: Float = 0f, val next: Int = 0, val course: Float = Float.NaN)

/**
 * GPS chỉ cho vị trí mỗi giây một lần. Giữa hai lần, cho xe chạy tiếp dọc đường đang khớp theo tốc độ hiện tại;
 * khi có vị trí mới thì trượt dần về, không nhảy. Chỉ gọi từ một luồng.
 */
class MotionModel {
    private var st: DriveState? = null
    private var px = DoubleArray(0)
    private var py = DoubleArray(0)
    private var cum = DoubleArray(0)

    private var fresh = false
    private var onPath = false
    private var lat = Double.NaN
    private var lon = 0.0
    private var heading = Double.NaN
    private var frameMs = 0L
    private var offE = 0.0
    private var offN = 0.0
    private var offMs = 0L

    /** Còn chuyển động, cần vẽ khung tiếp theo. */
    var active = false
        private set

    fun onState(s: DriveState) {
        if (s === st) return
        st = s
        val fix = s.fix
        if (fix == null) { lat = Double.NaN; heading = Double.NaN; active = false; return }
        fresh = true
        active = true
        val k = Geo.mLon(fix.lat)
        val p = s.path
        px = DoubleArray(p.size) { (p[it].lon - fix.lon) * k }
        py = DoubleArray(p.size) { (p[it].lat - fix.lat) * Geo.M_LAT }
        cum = DoubleArray(p.size)
        for (i in 1 until p.size) cum[i] = cum[i - 1] + hypot(px[i] - px[i - 1], py[i] - py[i - 1])
    }

    private fun dir(i: Int) = Geo.norm(Math.toDegrees(atan2(px[i + 1] - px[i], py[i + 1] - py[i])))

    /** @param now cùng đồng hồ với [Fix.timeMs]. @param sensor hướng từ [HeadingFusion], NaN khi máy không có con quay. */
    fun frame(now: Long, sensor: Float): Pose? {
        val s = st ?: return null
        val fix = s.fix ?: return null
        val moving = fix.speedMps >= CREEP
        val age = ((now - fix.timeMs) / 1000.0).coerceIn(0.0, MAX_AGE)
        val dist = if (moving) fix.speedMps * age else 0.0
        val steady = fix.speedMps >= AlertEngine.MIN_MOVING

        // Bám tuyến, trừ khi GPS cho thấy xe đã rẽ. Không hỏi con quay: người dùng có thể chỉ đang xoay điện thoại.
        val gps = s.heading.toDouble()
        val has = s.road != null && px.size > 1
        var i = 0
        var follow = has
        if (has) {
            while (i < px.size - 2 && cum[i + 1] < dist) i++
            follow = !steady || (0..minOf(i + 1, px.size - 2)).any { Geo.angle(dir(it), gps) <= LEAVE }
        }

        // Đường thẳng thì theo đường cho khỏi rung, bắt đầu rẽ thì tin GPS.
        val course = if (follow && steady && Geo.angle(dir(0), gps) <= 12) dir(i) else gps
        val aim = if (sensor.isNaN()) course else sensor.toDouble()
        val e: Double
        val n: Double
        if (follow) {
            val len = cum[i + 1] - cum[i]
            val f = if (len > 0) ((dist - cum[i]) / len).coerceIn(0.0, 1.0) else 0.0
            e = px[i] + (px[i + 1] - px[i]) * f
            n = py[i] + (py[i + 1] - py[i]) * f
        } else {
            val r = Math.toRadians(course)
            e = sin(r) * dist
            n = cos(r) * dist
        }
        val k = Geo.mLon(fix.lat)
        val tLat = fix.lat + n / Geo.M_LAT
        val tLon = fix.lon + e / k

        // Lệch giữa chỗ đang vẽ và chỗ mới tính thì xoá dần trong khoảng một giây.
        if ((fresh || follow != onPath) && !lat.isNaN()) {
            offE = (lon - tLon) * k
            offN = (lat - tLat) * Geo.M_LAT
            offMs = now
            if (hypot(offE, offN) > JUMP) { offE = 0.0; offN = 0.0 }
        }
        fresh = false
        onPath = follow
        val left = exp(-(now - offMs) / SETTLE_MS)
        lat = tLat + offN * left / Geo.M_LAT
        lon = tLon + offE * left / k

        val dt = (now - frameMs).coerceIn(0L, 1000L)
        frameMs = now
        val turn = if (heading.isNaN()) 0.0 else Geo.turn(aim - heading)
        heading = if (heading.isNaN()) aim else Geo.norm(heading + turn * (1 - exp(-dt / (if (sensor.isNaN()) 200.0 else 90.0))))
        active = (moving && age < MAX_AGE) || abs(turn) > 0.3 || hypot(offE, offN) * left > 0.2
        return Pose(lat, lon, heading.toFloat(), dist.toFloat(), if (follow) i + 1 else 0, if (steady) course.toFloat() else Float.NaN)
    }

    private companion object {
        /** Chậm hơn mức này coi như đứng yên. */
        const val CREEP = 0.8f
        /** Mất GPS quá số giây này thì dừng xe tại chỗ, không đoán tiếp. */
        const val MAX_AGE = 2.5
        /** Lệch quá số độ này so với tuyến là đã rẽ. Hướng GPS trễ nên phải nhạy. */
        const val LEAVE = 20.0
        const val JUMP = 60.0
        const val SETTLE_MS = 350.0
    }
}
