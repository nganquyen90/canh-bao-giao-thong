package vn.canhbao.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCameraTest {
    @Test fun `chum tay doi ngay, nut bam doi dan`() {
        val c = MapCamera()
        val a = c.scale(20, 0)
        c.zoomBy(0.5f)
        assertEquals(a / 2, c.scale(20, 16), 0.01f)
        c.zoomBy(2f, smooth = true)
        val mid = c.scale(20, 116)
        assertTrue("Phải nằm giữa: $mid", mid > a / 2 && mid < a)
        assertTrue(c.active)
        for (t in 132L..4000L step 16) c.scale(20, t)
        assertEquals(a, c.scale(20, 4016), 0.01f)
        assertFalse(c.active)
        assertFalse(c.moved)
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

    @Test fun `keo ban do roi tu quay ve khi xe chay`() {
        val c = MapCamera()
        c.scale(40, 0)
        c.panBy(200f, -100f, 1000f, 0)
        c.scale(40, 5_000)
        assertEquals(200f, c.panX, 0.1f)
        for (t in 10_016L..13_000L step 16) c.scale(40, t)
        assertEquals(0f, c.panX, 0f)
        assertEquals(0f, c.panY, 0f)
        assertFalse(c.active)
    }
}
