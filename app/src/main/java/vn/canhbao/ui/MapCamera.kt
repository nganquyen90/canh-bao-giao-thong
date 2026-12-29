package vn.canhbao.ui

import kotlin.math.abs
import kotlin.math.exp

/** Mức phóng to và vị trí nhìn. Tự rộng ra khi chạy nhanh; người dùng chụm, kéo để đổi thêm. */
class MapCamera {
    var zoom = 1f
        private set
    var panX = 0f
        private set
    var panY = 0f
        private set
    /** Còn đang đổi dần, cần vẽ khung tiếp theo. */
    var active = false
        private set
    val moved get() = zoom != 1f || panX != 0f || panY != 0f

    private var shown = 0f
    private var frameMs = 0L
    private var touchMs = 0L

    /** @param smooth đổi dần, dùng cho nút bấm; chụm tay thì đổi ngay theo ngón. */
    fun zoomBy(factor: Float, smooth: Boolean = false) {
        if (!factor.isFinite() || factor <= 0f) return
        val old = zoom
        zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (abs(zoom - 1f) < 0.03f) zoom = 1f
        if (!smooth && shown > 0f) { val f = zoom / old; shown *= f; panX *= f; panY *= f }
        active = true
    }

    fun panBy(dx: Float, dy: Float, limit: Float, now: Long) {
        panX = (panX + dx).coerceIn(-limit, limit)
        panY = (panY + dy).coerceIn(-limit, limit)
        touchMs = now
        active = true
    }

    fun recenter() { zoom = 1f; panX = 0f; panY = 0f; active = true }

    /** Điểm ảnh trên mét, chưa nhân mật độ màn hình. Gọi một lần mỗi khung. */
    fun scale(speedKmh: Int, now: Long): Float {
        val dt = (now - frameMs).coerceIn(0L, 200L)
        frameMs = now
        val want = (auto(speedKmh) * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        val old = if (shown > 0f) shown else want
        shown = if (abs(want - old) < want * 0.003f) want else old + (want - old) * (1 - exp(-dt / 220f))
        panX *= shown / old
        panY *= shown / old
        // Đang chạy mà để lệch khỏi xe quá lâu thì tự quay về.
        val back = (panX != 0f || panY != 0f) && speedKmh > 5 && now - touchMs > RETURN_MS
        if (back) {
            val f = exp(-dt / 180f)
            panX = if (abs(panX) < 1f) 0f else panX * f
            panY = if (abs(panY) < 1f) 0f else panY * f
        }
        active = shown != want || back
        return shown
    }

    companion object {
        const val MIN_ZOOM = 0.2f
        const val MAX_ZOOM = 4f
        private const val MIN_SCALE = 0.16f
        private const val MAX_SCALE = 5f
        private const val RETURN_MS = 10_000L

        /** Chạy càng nhanh nhìn càng rộng. */
        fun auto(speedKmh: Int): Float = 0.95f - ((speedKmh - 30) / 60f).coerceIn(0f, 1f) * 0.5f
    }
}
