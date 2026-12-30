package vn.canhbao.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class MapTilesTest {
    private val loads = ArrayList<Pair<Int, Int>>()

    /** Mỗi ô một đường ngang giữa ô, trừ các ô có vĩ độ từ 22 trở lên là không có dữ liệu. */
    private val source = TileSource { i, j ->
        loads += i to j
        if (i >= 220) null else Tile(
            listOf(Road(i * 1000L + j, Road.PRIMARY, false, false, true, false, false, 50, 50, 0, 0, 2, "", "", doubleArrayOf(i / 10.0 + 0.05, i / 10.0 + 0.05), doubleArrayOf(j / 10.0, j / 10.0 + 0.1))),
            emptyList(),
        )
    }

    @Test fun `keo di dau cung co ban do`() {
        val m = MapTiles(source, Executor { it.run() })
        // Hà Nội, Đà Nẵng, TP.HCM.
        for ((lat, lon) in listOf(21.03 to 105.85, 16.05 to 108.20, 10.78 to 106.70)) {
            val t = m.around(lat, lon, 1000.0)
            assertTrue("Phải có ô chứa $lat, $lon", t.any { lat >= it.lat0 && lat < it.lat0 + 0.1 && lon >= it.lon0 && lon < it.lon0 + 0.1 })
        }
    }

    @Test fun `o gan nap truoc, khong nap lai o da co`() {
        val m = MapTiles(source, Executor { it.run() })
        val a = m.around(21.05, 105.85, 15_000.0)
        assertEquals(210 to 1058, loads.first())
        assertEquals(loads.size, a.size)
        val n = loads.size
        assertSame("Khung sau dùng lại danh sách cũ", a, m.around(21.0501, 105.8501, 15_000.0))
        assertEquals(n, loads.size)
        // Vùng không có dữ liệu cũng chỉ hỏi một lần.
        m.around(22.55, 105.85, 1000.0)
        val k = loads.size
        m.around(21.05, 105.85, 1000.0)
        m.around(22.55, 105.85, 1000.0)
        assertEquals(k, loads.size)
    }

    @Test fun `nap o luong nen xong thi bao ve lai`() {
        val jobs = ArrayList<Runnable>()
        var told = 0
        val m = MapTiles(source, Executor { jobs += it }, onLoaded = { told++ })
        assertTrue(m.around(21.05, 105.85, 1000.0).isEmpty())
        assertTrue(m.around(21.05, 105.85, 1000.0).isEmpty())
        assertEquals("Chỉ một việc chạy nền", 1, jobs.size)
        jobs.removeAt(0).run()
        assertEquals(1, told)
        assertEquals(1, m.around(21.05, 105.85, 1000.0).size)
    }

    @Test fun `doi du lieu thi nap lai`() {
        var gen = 1
        val m = MapTiles(source, Executor { it.run() }, { gen })
        val a = m.around(21.05, 105.85, 1000.0).single()
        gen = 2
        assertNotSame(a, m.around(21.05, 105.85, 1000.0).single())
        assertEquals(2, loads.size)
    }

    @Test fun `cac o khop mep voi nhau`() {
        val a = MapTiles.build(210, 1058, source.load(210, 1058)!!)
        val b = MapTiles.build(210, 1059, source.load(210, 1059)!!)
        val end = (a.lon0 * Geo.M_LAT + a.roads[0].x.last())
        val start = (b.lon0 * Geo.M_LAT + b.roads[0].x.first())
        assertEquals(end, start, 0.05)
    }
}
