package vn.canhbao.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.canhbao.core.Geo
import vn.canhbao.core.Pose

class MapCameraTest {
    private val lat0 = 21.02
    private val lon0 = 105.82

    private fun car(course: Float = Float.NaN, heading: Float = 0f, lat: Double = lat0) = Pose(lat, lon0, heading, course = course)

    /** Chạy liên tục từ [from] tới [to] mili giây. */
    private fun MapCamera.run(from: Long, to: Long, pose: Pose? = car(), speed: Int = 20) { for (t in from..to step 16) frame(pose, speed, 1f, t) }

    @Test fun `chum tay doi ngay, nut bam doi dan`() {
        val c = MapCamera()
        c.frame(car(), 20, 1f, 0)
        val a = c.scale
        c.zoomBy(0.5f)
        c.frame(car(), 20, 1f, 16)
        assertEquals(a / 2, c.scale, 0.01f)
        c.zoomBy(2f, smooth = true)
        c.frame(car(), 20, 1f, 116)
        assertTrue("Phải nằm giữa: ${c.scale}", c.scale > a / 2 && c.scale < a)
        assertTrue(c.active)
        c.run(132, 4_000)
        assertEquals(a, c.scale, 0.01f)
        assertFalse(c.active)
        assertFalse(c.moved)
    }

    @Test fun `chum tay cham van phong to duoc`() {
        val c = MapCamera()
        c.frame(car(), 20, 1f, 0)
        repeat(100) { c.zoomBy(1.01f) }
        assertEquals(2.7f, c.zoom, 0.05f)
    }

    @Test fun `khong phong to thu nho qua muc`() {
        val c = MapCamera()
        repeat(30) { c.zoomBy(1.5f) }
        assertEquals(MapCamera.MAX_ZOOM, c.zoom, 0f)
        repeat(30) { c.zoomBy(0.5f) }
        assertEquals(MapCamera.MIN_ZOOM, c.zoom, 0f)
        c.zoomBy(Float.NaN)
        assertEquals(MapCamera.MIN_ZOOM, c.zoom, 0f)
        c.recenter()
        assertFalse(c.moved)
    }

    @Test fun `keo ban do di xa bao nhieu cung duoc`() {
        val c = MapCamera()
        c.frame(car(), 0, 1f, 0)
        // Vuốt xuống 200 lần, mỗi lần 500 điểm ảnh: đi về bắc khoảng 105 km.
        repeat(200) { c.panBy(0f, 500f, 100L + it) }
        val km = Geo.dist(lat0, lon0, c.lat, c.lon) / 1000
        assertEquals(200 * 500 / c.scale / 1000.0, km, 0.5)
        assertTrue(km > 100)
        // Xe đứng yên thì cứ để đó mãi.
        c.run(400, 120_000, speed = 0)
        assertEquals(km, Geo.dist(lat0, lon0, c.lat, c.lon) / 1000, 0.001)
        assertTrue(c.moved)
        c.recenter()
        c.run(120_016, 122_000, speed = 0)
        assertEquals(lat0, c.lat, 1e-9)
        assertEquals(lon0, c.lon, 1e-9)
        assertFalse(c.moved)
        assertFalse(c.active)
    }

    @Test fun `diem duoi ngon tay di theo ngon tay ke ca khi ban do nghieng`() {
        val c = MapCamera()
        c.frame(car(course = 90f), 20, 1f, 0) // hướng đông ở trên
        assertEquals(90.0, c.bearing, 0.0)
        // Kéo xuống 95 điểm ảnh thì nhìn thấy phần phía trước, tức là phía đông.
        c.panBy(0f, 95f, 16)
        assertEquals(95 / c.scale.toDouble(), (c.lon - lon0) * Geo.mLon(lat0), 0.1)
        assertEquals(0.0, (c.lat - lat0) * Geo.M_LAT, 0.1)
    }

    @Test fun `vuot nhanh thi troi tiep roi dung`() {
        val c = MapCamera()
        c.frame(car(), 0, 1f, 0)
        c.panBy(0f, 10f, 0)
        val a = c.lat
        c.fling(0f, 3000f)
        c.run(16, 4_000, speed = 0)
        val m = (c.lat - a) * Geo.M_LAT * c.scale
        assertTrue("Trôi $m điểm ảnh", m in 900.0..1300.0)
        assertFalse(c.active)
    }

    @Test fun `xe chay thi mot luc sau tu quay ve`() {
        val c = MapCamera()
        c.frame(car(), 40, 1f, 0)
        c.panBy(200f, -100f, 0)
        c.run(16, 29_000, speed = 40)
        assertTrue("Chưa đủ lâu thì còn giữ chỗ đang xem", c.free)
        c.run(29_016, 33_000, speed = 40)
        assertFalse(c.free)
        assertEquals(lat0, c.lat, 1e-9)
    }

    @Test fun `xoay dien thoai thi ban do dung yen`() {
        val c = MapCamera()
        c.frame(car(course = 30f, heading = 30f), 40, 1f, 0)
        for (i in 1..200) c.frame(car(course = 30f, heading = i * 7f % 360), 40, 1f, i * 16L)
        assertEquals(30.0, c.bearing, 0.0)
        // Đứng yên không biết hướng chạy: giữ nguyên.
        for (i in 201..400) c.frame(car(heading = i * 7f % 360), 0, 1f, i * 16L)
        assertEquals(30.0, c.bearing, 0.0)
        assertFalse(c.active)
    }

    @Test fun `duong hoi cong thi giu nguyen, re that thi xoay em`() {
        val c = MapCamera()
        c.frame(car(course = 0f), 40, 1f, 0)
        c.run(16, 2_000, car(course = 6f), 40)
        assertEquals(0.0, c.bearing, 0.0)
        var last = 0.0
        for (t in 2_016L..6_000L step 16) {
            c.frame(car(course = 90f), 40, 1f, t)
            assertTrue("Xoay giật ở $t", c.bearing - last in 0.0..2.0)
            last = c.bearing
        }
        assertEquals(90.0, c.bearing, 0.5)
        assertFalse(c.active)
    }

    @Test fun `de huong bac o tren`() {
        val c = MapCamera()
        c.frame(car(course = 200f), 40, 1f, 0)
        c.northUp = true
        c.run(16, 5_000, car(course = 200f), 40)
        assertEquals(0.0, Geo.angle(c.bearing, 0.0), 0.0)
        c.run(5_016, 8_000, car(course = 90f), 40)
        assertEquals(0.0, Geo.angle(c.bearing, 0.0), 0.0)
    }

    @Test fun `mat GPS van giu ban do dang xem`() {
        val c = MapCamera()
        c.frame(null, 0, 1f, 0)
        assertTrue(c.lat.isNaN())
        c.frame(car(), 20, 1f, 16)
        c.run(32, 1_000, null, 0)
        assertEquals(lat0, c.lat, 0.0)
        c.panBy(0f, 95f, 1_000)
        assertTrue(c.lat > lat0)
    }
}
