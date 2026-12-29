package vn.canhbao.core

/**
 * Chọn hướng chạy đáng tin. Có máy (và máy ảo) luôn báo hướng đúng 0 độ khi thật ra không biết hướng;
 * tin số đó thì app nhìn nhầm sang phố cắt ngang. Khi thiếu hướng hoặc hướng bằng đúng 0, tự tính từ quãng xe vừa đi.
 */
class HeadingFilter {
    private var lat = Double.NaN
    private var lon = 0.0
    private var ms = 0L

    /** @return NaN khi chưa đủ căn cứ, nơi gọi giữ hướng cũ. */
    fun next(newLat: Double, newLon: Double, reported: Float, timeMs: Long): Float {
        val fresh = !lat.isNaN() && timeMs - ms <= MAX_AGE_MS
        val far = fresh && Geo.dist(lat, lon, newLat, newLon) >= MIN_BASE
        val derived = if (far) Geo.bearing(lat, lon, newLat, newLon).toFloat() else Float.NaN
        if (far || !fresh) { lat = newLat; lon = newLon; ms = timeMs }
        return if (!reported.isNaN() && reported != 0f) reported else derived
    }

    private companion object {
        /** Quãng ngắn hơn thì sai số GPS làm lệch hướng quá nhiều. */
        const val MIN_BASE = 12.0
        const val MAX_AGE_MS = 10_000L
    }
}
