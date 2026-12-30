package vn.canhbao.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chuyển động giữa hai lần định vị và hướng ghép từ GPS với con quay. */
class MotionTest {
    private val lat0 = 21.02
    private val lon0 = 105.82
    private fun lat(north: Double) = lat0 + north / Geo.M_LAT
    private fun lon(east: Double) = lon0 + east / Geo.mLon(lat0)
    private fun north(p: Pose) = (p.lat - lat0) * Geo.M_LAT

    private val road = Road(1, Road.PRIMARY, false, false, true, false, false, 50, 50, 0, 0, 2, "Bắc", "", doubleArrayOf(lat(0.0), lat(2000.0)), doubleArrayOf(lon0, lon0))

    /** Xe trên đường thẳng về bắc, GPS lệch sang ngang [side] mét. */
    private fun state(n: Double, ms: Long, mps: Float = 10f, side: Double = 0.0) = DriveState.EMPTY.copy(
        fix = Fix(lat(n), lon(side), mps, 0f, 5f, ms), heading = 0f, road = road,
        path = listOf(GeoPoint(lat(n), lon0), GeoPoint(lat(2000.0), lon0)),
    )

    @Test fun `xe truot deu giua hai lan dinh vi`() {
        val m = MotionModel()
        var last = Double.NaN
        var fixes = 0
        var ms = 0L
        while (ms < 10_000) {
            // Vị trí tới trễ 300 ms, sai số xen kẽ 3 m.
            if (ms % 1000 == 304L) { val t = ms - 304; m.onState(state(t / 100.0 + (if (fixes++ % 2 == 0) 3 else -3), t, side = 4.0)) }
            val p = m.frame(ms, Float.NaN)
            if (p != null) {
                val n = north(p)
                if (!last.isNaN()) assertTrue("Nhảy ${n - last} m ở $ms", n - last in -0.4..0.8)
                assertEquals("Lệch vị trí ở $ms", ms / 100.0, n, 4.0)
                assertEquals("Phải bám tim đường", lon0, p.lon, 1e-7)
                last = n
            }
            ms += 8
        }
        assertTrue(fixes >= 9)
        assertTrue(m.active)
    }

    @Test fun `mat GPS hoac dung lai thi xe khong chay tiep`() {
        val m = MotionModel()
        m.onState(state(100.0, 0))
        m.frame(0, Float.NaN)
        val a = m.frame(3_000, Float.NaN)!!
        val b = m.frame(9_000, Float.NaN)!!
        assertEquals(125.0, north(a), 0.5)
        assertEquals(north(a), north(b), 0.01)
        assertFalse("Hết chuyển động thì ngừng vẽ", m.active)
        m.onState(DriveState.EMPTY)
        assertNull(m.frame(9_100, Float.NaN))
    }

    @Test fun `xoay dien thoai chi xoay mui ten, xe van tren duong`() {
        val m = MotionModel()
        m.onState(state(100.0, 0))
        m.frame(0, 0f)
        var p = m.frame(100, 0f)!!
        for (ms in 116L..1000L step 16) p = m.frame(ms, 90f)!!
        assertEquals(90f, p.heading, 2f)
        assertEquals("Hướng chạy không đổi nên bản đồ không xoay", 0f, p.course, 0.1f)
        assertTrue("Vẫn bám tuyến", p.next > 0)
        assertEquals(lon0, p.lon, 1e-7)
        assertEquals(110.0, north(p), 0.5)
    }

    @Test fun `GPS thay re thi roi tuyen cu`() {
        val m = MotionModel()
        m.onState(state(100.0, 0))
        m.frame(0, Float.NaN)
        m.onState(state(110.0, 1000).copy(heading = 90f))
        var p = m.frame(1000, Float.NaN)!!
        for (ms in 1016L..2000L step 16) p = m.frame(ms, Float.NaN)!!
        assertEquals("Không còn bám tuyến thẳng", 0, p.next)
        assertEquals(90f, p.course, 0.1f)
        assertTrue("Đi về hướng đông", p.lon > lon(5.0))
    }

    @Test fun `dung yen thi khong co huong chay`() {
        val m = MotionModel()
        m.onState(state(100.0, 0, mps = 0f))
        assertTrue(m.frame(0, 45f)!!.course.isNaN())
    }

    @Test fun `con quay cho huong ngay khi re`() {
        val f = HeadingFusion()
        // Máy đặt lệch 77 độ so với đầu xe. Xe đi hướng 10 độ, từ giây thứ 5 rẽ phải 90 độ trong 3 giây.
        fun real(ms: Long) = 10.0 + ((ms - 5000) / 3000.0).coerceIn(0.0, 1.0) * 90
        var worst = 0.0
        for (ms in 0L..12_000L step 20) {
            f.onYaw(real(ms) - 77, ms)
            // GPS trễ nửa giây.
            if (ms % 1000 == 0L) f.onGps(real(ms - 500).toFloat(), 9f, ms, ms)
            if (ms >= 2000) worst = maxOf(worst, Geo.angle(f.heading.toDouble(), real(ms)))
        }
        assertTrue(f.alive(12_000))
        assertTrue("Lệch nhiều nhất $worst độ", worst < 6)
    }

    @Test fun `xoay may tren gia thi hoc lai huong`() {
        val f = HeadingFusion()
        for (ms in 0L..12_000L step 20) {
            f.onYaw(if (ms < 5000) 0.0 else 120.0, ms)
            if (ms % 1000 == 0L) f.onGps(45f, 9f, ms, ms)
        }
        assertEquals(45f, f.heading, 3f)
    }

    @Test fun `la ban chi dung khi chua co GPS`() {
        val f = HeadingFusion()
        f.onYaw(0.0, 0)
        f.onCompass(200.0, 0)
        assertEquals(200f, f.heading, 0.1f)
        f.onGps(90f, 9f, 10, 10)
        assertEquals(90f, f.heading, 0.1f)
        f.onCompass(200.0, 20)
        assertEquals(90f, f.heading, 0.1f)
        // Tắt màn hình rồi bật lại: gốc con quay đổi nhưng hướng phải giữ nguyên.
        f.onYaw(-60.0, 60_000)
        assertEquals(90f, f.heading, 0.1f)
        f.onYaw(-50.0, 60_020)
        assertEquals(100f, f.heading, 0.1f)
    }
}
