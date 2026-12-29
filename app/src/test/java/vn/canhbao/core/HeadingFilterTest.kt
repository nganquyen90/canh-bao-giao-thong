package vn.canhbao.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadingFilterTest {
    /** Chạy về hướng đông, mỗi giây đi [step] mét, máy báo hướng [reported]. */
    private fun drive(reported: Float, step: Double = 10.0): List<Float> {
        val f = HeadingFilter()
        return (0..8).map { f.next(21.0, 105.0 + it * step / Geo.mLon(21.0), reported, it * 1000L) }
    }

    @Test fun `may bao dung 0 do thi tu tinh huong`() {
        val got = drive(0f).filter { !it.isNaN() }
        assertTrue(got.size >= 3)
        got.forEach { assertEquals(90f, it, 1f) }
    }

    @Test fun `may khong bao huong va xe chay cham van tinh duoc`() {
        val got = drive(Float.NaN, 3.0).filter { !it.isNaN() }
        assertTrue(got.isNotEmpty())
        got.forEach { assertEquals(90f, it, 1f) }
    }

    @Test fun `may bao huong that thi dung so cua may`() {
        drive(87f).forEach { assertEquals(87f, it, 0f) }
    }
}
