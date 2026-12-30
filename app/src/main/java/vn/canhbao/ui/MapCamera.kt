package vn.canhbao.ui

import vn.canhbao.core.Geo
import vn.canhbao.core.Pose
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Chỗ đang nhìn, độ phóng to và góc xoay của bản đồ.
 * Bình thường bản đồ đi theo xe. Người dùng kéo thì bản đồ đứng yên tại chỗ kéo tới, xe chạy đi đâu cũng mặc.
 * Bản đồ chỉ xoay theo hướng xe đang chạy trên đường, không xoay theo điện thoại.
 */
class MapCamera {
    var zoom = 1f
        private set
    /** Điểm trên bản đồ nằm ở chỗ vẽ xe. NaN khi chưa biết. */
    var lat = Double.NaN
        private set
    var lon = Double.NaN
        private set
    /** Hướng nằm ở phía trên màn hình. */
    var bearing = 0.0
        private set
    /** Điểm ảnh trên mét, chưa nhân mật độ màn hình. */
    var scale = auto(0)
        private set
    /** Đang xem chỗ khác, không đi theo xe. */
    var free = false
        private set
    /** Còn đang đổi dần, cần vẽ khung tiếp theo. */
    var active = false
        private set
    val moved get() = free || zoom != 1f

    /** Luôn để hướng bắc ở trên. */
    var northUp = false
        set(v) { if (field != v) { field = v; turning = true; active = true } }

    private var base = auto(0)
    private var density = 1f
    private var placed = false
    private var frameMs = 0L
    private var touchMs = 0L
    private var velX = 0f
    private var velY = 0f
    private var gliding = false
    private var turning = false

    /**
     * @param smooth đổi dần, dùng cho nút bấm; chụm tay thì đổi ngay theo ngón.
     * @param fx,fy chỗ chụm tay so với chỗ vẽ xe, để điểm dưới ngón tay đứng yên.
     */
    fun zoomBy(factor: Float, smooth: Boolean = false, fx: Float = 0f, fy: Float = 0f) {
        if (!factor.isFinite() || factor <= 0f) return
        zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        touchMs = frameMs
        active = true
        if (smooth) {
            // Bấm phóng to rồi thu nhỏ thì về đúng mức cũ. Không làm vậy khi chụm: mỗi nấc chụm rất nhỏ.
            if (abs(zoom - 1f) < 0.03f) zoom = 1f
            return
        }
        val old = scale
        scale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        if (free) { val f = scale / old; shift(fx * (1 - f), fy * (1 - f)) }
    }

    /** Kéo bản đồ theo ngón tay, đơn vị điểm ảnh. */
    fun panBy(dx: Float, dy: Float, now: Long) {
        if (!placed) return
        free = true
        gliding = false
        touchMs = now
        active = true
        shift(dx, dy)
    }

    /** Vuốt nhanh rồi nhả: bản đồ trôi tiếp rồi dừng dần. */
    fun fling(vx: Float, vy: Float) {
        if (!free) return
        velX = vx.coerceIn(-MAX_FLING, MAX_FLING)
        velY = vy.coerceIn(-MAX_FLING, MAX_FLING)
        active = true
    }

    /** Chạm tay vào thì ngừng trôi. */
    fun halt() { velX = 0f; velY = 0f }

    fun recenter() { zoom = 1f; follow() }

    /** Quay lại đi theo xe, giữ nguyên mức phóng to. */
    fun follow() {
        halt()
        if (free) gliding = true
        free = false
        active = true
    }

    /** Gọi một lần mỗi khung, trước khi vẽ. */
    fun frame(pose: Pose?, speedKmh: Int, density: Float, now: Long) {
        this.density = density
        val dt = if (placed) (now - frameMs).coerceIn(0L, 200L) else 0L
        frameMs = now
        if (!placed) {
            if (pose == null) { active = false; return }
            placed = true
            base = auto(speedKmh)
            scale = (base * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
            lat = pose.lat; lon = pose.lon
            if (!northUp && !pose.course.isNaN()) bearing = pose.course.toDouble()
            turning = false
        }
        // Xe chạy mà quên quay lại thì tự về, sau một lúc không chạm.
        if (free && pose != null && speedKmh > 5 && now - touchMs > RETURN_MS) follow()

        if (!free) base = auto(speedKmh)
        val want = (base * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        scale = if (abs(want - scale) < want * 0.003f) want else scale + (want - scale) * (1 - exp(-dt / 220f))

        if (velX != 0f || velY != 0f) {
            shift(velX * dt / 1000f, velY * dt / 1000f)
            touchMs = now
            val f = exp(-dt / 380f)
            velX *= f; velY *= f
            if (hypot(velX, velY) < 30f) halt()
        }

        if (!free && pose != null) {
            val k = Geo.mLon(pose.lat)
            val f = exp(-dt / 160.0)
            val e = (lon - pose.lon) * k * f
            val n = (lat - pose.lat) * Geo.M_LAT * f
            val left = hypot(e, n) * scale * density
            // Xa quá thì nhảy thẳng về, trôi qua cả tỉnh chỉ tổ chóng mặt.
            if (left < 0.7 || left > MAX_GLIDE) gliding = false
            lat = pose.lat + (if (gliding) n / Geo.M_LAT else 0.0)
            lon = pose.lon + (if (gliding) e / k else 0.0)
        }
        rotate(pose, dt)
        active = scale != want || velX != 0f || velY != 0f || (gliding && pose != null) || turning
    }

    /** Lệch ít thì giữ nguyên cho đỡ chóng mặt; lệch đủ nhiều mới xoay, xoay êm cho tới khi thẳng. */
    private fun rotate(pose: Pose?, dt: Long) {
        val want = when {
            northUp -> 0.0
            free || pose == null || pose.course.isNaN() -> { turning = false; return }
            else -> pose.course.toDouble()
        }
        val diff = Geo.turn(want - bearing)
        if (abs(diff) > DEAD) turning = true
        if (!turning) return
        if (abs(diff) < 0.4) { bearing = want; turning = false; return }
        val most = MAX_TURN * dt / 1000.0
        bearing = Geo.norm(bearing + (diff * (1 - exp(-dt / 350.0))).coerceIn(-most, most))
    }

    private fun shift(dx: Float, dy: Float) {
        val ppm = scale * density.toDouble()
        val r = Math.toRadians(bearing)
        val u = -dx / ppm
        val v = dy / ppm
        lat = (lat + (v * cos(r) - u * sin(r)) / Geo.M_LAT).coerceIn(SOUTH, NORTH)
        lon = (lon + (u * cos(r) + v * sin(r)) / Geo.mLon(lat)).coerceIn(WEST, EAST)
    }

    companion object {
        const val MIN_ZOOM = 0.02f
        const val MAX_ZOOM = 6f
        const val MIN_SCALE = 0.02f
        const val MAX_SCALE = 5f
        const val DEAD = 8.0
        private const val MAX_TURN = 120.0
        private const val RETURN_MS = 30_000L
        private const val MAX_FLING = 12_000f
        private const val MAX_GLIDE = 6_000.0

        // Khung bao cả nước, để kéo quá tay cũng không lạc ra biển xa.
        private const val SOUTH = 7.5
        private const val NORTH = 24.0
        private const val WEST = 101.5
        private const val EAST = 118.0

        /** Chạy càng nhanh nhìn càng rộng. */
        fun auto(speedKmh: Int): Float = 0.95f - ((speedKmh - 30) / 60f).coerceIn(0f, 1f) * 0.5f
    }
}
