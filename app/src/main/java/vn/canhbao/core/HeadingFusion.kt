package vn.canhbao.core

import kotlin.math.abs

/**
 * Hướng xe để vẽ bản đồ. GPS chỉ cho hướng mỗi giây một lần và trễ khi rẽ; con quay của điện thoại thấy ngay cú rẽ
 * nhưng không biết đâu là hướng bắc. Ghép lại: lấy góc xoay từ con quay, còn độ lệch giữa điện thoại và đầu xe học dần từ GPS.
 * Chưa chạy lần nào thì tạm dùng la bàn. Chỉ gọi từ một luồng.
 */
class HeadingFusion {
    /** NaN khi chưa biết. */
    var heading = Float.NaN
        private set

    private var offset = Double.NaN
    private var yaw = Double.NaN
    private var yawMs = 0L
    private var gpsMs = NEVER
    private var misses = 0

    private val histMs = LongArray(SAMPLES)
    private val histYaw = DoubleArray(SAMPLES)
    private var count = 0
    private var head = 0

    /** Con quay đang chạy và đã biết độ lệch. */
    fun alive(nowMs: Long) = yawFresh(nowMs) && !offset.isNaN()

    fun reset() {
        heading = Float.NaN; offset = Double.NaN; yaw = Double.NaN; yawMs = 0L; gpsMs = NEVER; misses = 0; count = 0; head = 0
    }

    /** Góc xoay của máy quanh trục đứng, gốc bất kỳ, tăng theo chiều kim đồng hồ. */
    fun onYaw(deg: Double, ms: Long) {
        if (!yawFresh(ms)) {
            // Cảm biến vừa bật lại, gốc có thể đã khác: giữ hướng đang có.
            count = 0
            if (!heading.isNaN()) offset = Geo.turn(heading - deg)
        }
        yaw = deg
        yawMs = ms
        if (count == 0 || ms - histMs[head] >= 20) {
            head = if (count == 0) 0 else (head + 1) % SAMPLES
            histMs[head] = ms
            histYaw[head] = deg
            if (count < SAMPLES) count++
        }
        if (!offset.isNaN()) heading = Geo.norm(deg + offset).toFloat()
    }

    /** Hướng theo la bàn. Trong xe la bàn hay sai nên bỏ qua khi đã có hướng từ GPS. */
    fun onCompass(deg: Double, ms: Long) {
        if (gpsMs != NEVER && ms - gpsMs < LOCK_MS) return
        if (!yawFresh(ms)) { heading = Geo.norm(deg).toFloat(); return }
        offset = if (offset.isNaN()) Geo.turn(deg - yaw) else Geo.turn(offset + 0.03 * Geo.turn(deg - yaw - offset))
        heading = Geo.norm(yaw + offset).toFloat()
    }

    /** @param course NaN khi GPS không cho hướng. @param ms lúc định vị. */
    fun onGps(course: Float, speedMps: Float, ms: Long, nowMs: Long) {
        if (course.isNaN() || speedMps < AlertEngine.MIN_MOVING) return
        val first = gpsMs == NEVER || nowMs - gpsMs >= LOCK_MS
        gpsMs = nowMs
        if (!yawFresh(nowMs)) { heading = course; return }
        val want = Geo.turn(course - yawAt(ms))
        if (first || offset.isNaN()) {
            offset = want
            misses = 0
        } else {
            val e = Geo.turn(want - offset)
            val turning = turning(nowMs)
            // Lệch lớn nhiều lần liền là máy đã bị xoay trên giá: học lại ngay. Đang rẽ thì GPS trễ, chờ lâu hơn.
            misses = if (abs(e) > 35) misses + 1 else 0
            if (misses >= (if (turning) 4 else 2)) { offset = want; misses = 0 } else offset = Geo.turn(offset + e * (if (turning) 0.05 else 0.3))
        }
        heading = Geo.norm(yaw + offset).toFloat()
    }

    private fun yawFresh(ms: Long) = !yaw.isNaN() && ms - yawMs <= GAP_MS

    private inline fun history(use: (Long, Double) -> Boolean) {
        for (n in 0 until count) { val i = (head - n + SAMPLES) % SAMPLES; if (!use(histMs[i], histYaw[i])) return }
    }

    private fun yawAt(ms: Long): Double {
        var y = yaw
        history { t, v -> y = v; t > ms }
        return y
    }

    private fun turning(nowMs: Long): Boolean {
        var most = 0.0
        history { t, v -> most = maxOf(most, abs(Geo.turn(v - yaw))); nowMs - t < 1500 }
        return most > 12
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val SAMPLES = 128
        const val GAP_MS = 800L
        const val LOCK_MS = 300_000L
    }
}
