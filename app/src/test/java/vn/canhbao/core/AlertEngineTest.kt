package vn.canhbao.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class AlertEngineTest {
    private val lat0 = 21.0205
    private val lon0 = 105.8205
    private fun at(north: Double, east: Double) = GeoPoint(lat0 + north / Geo.M_LAT, lon0 + east / Geo.mLon(lat0))

    private fun road(id: Long, vararg p: GeoPoint, cls: Int = Road.PRIMARY, oneway: Boolean = false, urban: Boolean = true, limit: Int = 50, back: Int = limit, name: String = "Đường $id") =
        Road(id, cls, oneway, oneway, urban, false, false, limit, back, 0, 0, 2, name, "", p.map { Math.round(it.lat * 1e6) / 1e6 }.toDoubleArray(), p.map { Math.round(it.lon * 1e6) / 1e6 }.toDoubleArray())

    private fun poi(kind: Kind, p: GeoPoint, dir: Int = -1, value: Int = 0, flags: Int = 0) = Poi(kind, 1, flags, value, dir, p.lat, p.lon, "")

    private fun engine(roads: List<Road>, pois: List<Poi> = emptyList()): AlertEngine {
        val i = TileCodec.tileIndex(lat0)
        val j = TileCodec.tileIndex(lon0)
        return AlertEngine { a, b -> if (a == i && b == j) Tile(roads, pois) else null }
    }

    private class Run(val states: List<DriveState>, val events: List<Event>)

    /** Chạy thẳng từ điểm (n0,e0) theo hướng heading. */
    private fun drive(e: AlertEngine, n0: Double, e0: Double, heading: Double, kmh: Double, seconds: Int, t0: Long = 0): Run {
        val v = kmh / 3.6
        val r = Math.toRadians(heading)
        val st = ArrayList<DriveState>()
        val ev = ArrayList<Event>()
        for (t in 0..seconds) {
            val p = at(n0 + cos(r) * v * t, e0 + sin(r) * v * t)
            val (s, x) = e.update(Fix(p.lat, p.lon, v.toFloat(), heading.toFloat(), 5f, t0 + t * 1000L))
            st += s
            ev += x
        }
        return Run(st, ev)
    }

    private val north = road(1, at(0.0, 0.0), at(500.0, 0.0), at(1500.0, 0.0))

    @Test fun `lay gioi han theo chieu chay`() {
        val r = road(1, at(0.0, 0.0), at(1000.0, 0.0), limit = 60, back = 40)
        assertEquals(60, drive(engine(listOf(r)), 100.0, 0.0, 0.0, 40.0, 3).states.last().limit!!.kmh)
        assertEquals(40, drive(engine(listOf(r)), 900.0, 0.0, 180.0, 40.0, 3).states.last().limit!!.kmh)
    }

    @Test fun `uoc luong theo thong tu 38`() {
        fun l(v: Vehicle, multi: Boolean, urban: Boolean, cls: Int = Road.TRUNK) = SpeedRules.limit(road(1, at(0.0, 0.0), at(9.0, 0.0), oneway = multi, urban = urban, limit = 0, cls = cls), true, v)
        assertEquals(60, l(Vehicle.CAR, true, true)!!.kmh)
        assertEquals(50, l(Vehicle.CAR, false, true)!!.kmh)
        assertEquals(90, l(Vehicle.CAR, true, false)!!.kmh)
        assertEquals(80, l(Vehicle.CAR, false, false)!!.kmh)
        assertEquals(80, l(Vehicle.HEAVY, true, false)!!.kmh)
        assertEquals(50, l(Vehicle.TRAILER, false, false)!!.kmh)
        assertEquals(LimitSource.ESTIMATED, l(Vehicle.CAR, true, true)!!.source)
        assertNull("Cao tốc không có biển thì không được đoán", l(Vehicle.CAR, true, false, Road.MOTORWAY))
    }

    @Test fun `bao camera phia truoc dung hai lan roi thoi`() {
        val r = drive(engine(listOf(north), listOf(poi(Kind.SPEED_CAMERA, at(800.0, 8.0), value = 50))), 100.0, 0.0, 0.0, 45.0, 90)
        val a = r.events.filterIsInstance<Event.Ahead>()
        assertEquals(2, a.size)
        assertTrue(a[0].distance in 200..260)
        assertTrue(a[1].near && a[1].distance <= 80)
        assertTrue("Qua rồi thì hết hiện", r.states.last().upcoming.isEmpty())
    }

    @Test fun `khong bao camera nguoc chieu, duong khac, da o sau`() {
        val side = road(2, at(500.0, 60.0), at(500.0, 900.0))
        val p = listOf(
            poi(Kind.SPEED_CAMERA, at(700.0, 0.0), dir = 180),
            poi(Kind.SPEED_CAMERA, at(500.0, 300.0)),
            poi(Kind.SPEED_CAMERA, at(50.0, 0.0)),
        )
        assertTrue(drive(engine(listOf(north, side), p), 100.0, 0.0, 0.0, 45.0, 80).events.filterIsInstance<Event.Ahead>().isEmpty())
    }

    @Test fun `theo duong cong`() {
        // Đường rẽ 40 độ sang phải sau 300 m, camera nằm cách trục nhìn thẳng hơn 100 m.
        val a = road(1, at(0.0, 0.0), at(300.0, 0.0), name = "Cong")
        val b = road(2, at(300.0, 0.0), at(300.0 + 383.0, 321.0), name = "Cong")
        val cam = poi(Kind.TRAFFIC_CAMERA, at(300.0 + 153.0, 128.0))
        val r = drive(engine(listOf(a, b), listOf(cam)), 200.0, 0.0, 0.0, 60.0, 4)
        assertEquals(1, r.events.filterIsInstance<Event.Ahead>().size)
        val d = r.states.first().upcoming.first().distance
        assertTrue("Khoảng cách theo đường, thực tế $d", d in 285..315)
    }

    @Test fun `camera khong bien mat khi qua cho noi hai doan duong`() {
        val a = road(1, at(0.0, 0.0), at(300.0, 0.0), name = "Nối")
        val b = road(2, at(300.0, 0.0), at(1500.0, 0.0), name = "Nối")
        // Giây thứ 10 xe ở mét 302: đã qua hết đoạn 1 nhưng vẫn còn khớp đoạn 1.
        val r = drive(engine(listOf(a, b), listOf(poi(Kind.AI_CAMERA, at(500.0, 0.0)))), 202.0, 0.0, 0.0, 36.0, 22)
        assertEquals(1L, r.states[10].road!!.id)
        assertEquals(emptyList<Int>(), (6..22).filter { r.states[it].upcoming.size != 1 })
    }

    @Test fun `bien cam re chi bao khi di dung huong`() {
        val p = listOf(poi(Kind.NO_LEFT, at(500.0, 0.0), dir = 0))
        assertEquals(1, drive(engine(listOf(north), p), 300.0, 0.0, 0.0, 40.0, 15).events.filterIsInstance<Event.Ahead>().size)
        assertEquals(0, drive(engine(listOf(north), p), 700.0, 0.0, 180.0, 40.0, 15).events.filterIsInstance<Event.Ahead>().size)
    }

    @Test fun `loc theo loai xe va cai dat`() {
        val p = listOf(poi(Kind.NO_TRUCK, at(400.0, 0.0), dir = 0, flags = 1), poi(Kind.MAX_WEIGHT, at(420.0, 0.0), dir = 0, value = 100), poi(Kind.AI_CAMERA, at(440.0, 0.0), flags = 2))
        fun kinds(c: EngineConfig) = engine(listOf(north), p).also { it.config = c }.let { drive(it, 300.0, 0.0, 0.0, 40.0, 12) }.events.filterIsInstance<Event.Ahead>().map { it.poi.kind }.toSet()
        assertEquals(setOf(Kind.AI_CAMERA), kinds(EngineConfig()))
        assertEquals(emptySet<Kind>(), kinds(EngineConfig(plannedCameras = false)))
        assertEquals(setOf(Kind.NO_TRUCK, Kind.MAX_WEIGHT, Kind.AI_CAMERA), kinds(EngineConfig(vehicle = Vehicle.HEAVY)))
    }

    @Test fun `nhac qua toc do co gian cach`() {
        val r = drive(engine(listOf(north)), 0.0, 0.0, 0.0, 57.0, 40)
        val n = r.events.filterIsInstance<Event.Overspeed>().size
        assertTrue("Nhắc $n lần trong 40 giây", n in 2..3)
        assertEquals(Over.OVER, r.states.last().over)
        val ok = drive(engine(listOf(north)), 0.0, 0.0, 0.0, 52.0, 20)
        assertTrue("Vượt trong mức dung sai thì không nhắc", ok.events.none { it is Event.Overspeed })
        assertEquals(Over.SLIGHT, ok.states.last().over)
    }

    @Test fun `gioi han uoc luong khong nhac nham`() {
        val r = listOf(road(1, at(0.0, 0.0), at(1500.0, 0.0), limit = 0, urban = true))
        // Đoán 50 nhưng có thể là đoạn 80: đi 70 chỉ đổi màu, không đọc.
        val s = drive(engine(r), 0.0, 0.0, 0.0, 70.0, 20)
        assertTrue(s.events.none { it is Event.Overspeed })
        assertEquals(Over.OVER, s.states.last().over)
        assertTrue(drive(engine(r), 0.0, 0.0, 0.0, 90.0, 20).events.any { it is Event.Overspeed })
    }

    @Test fun `duong mot chieu nguoc huong khong duoc khop`() {
        val r = road(1, at(0.0, 0.0), at(1000.0, 0.0), oneway = true)
        assertNull(drive(engine(listOf(r)), 900.0, 0.0, 180.0, 40.0, 3).states.last().road)
    }

    @Test fun `dung den do van giu duong va huong cu`() {
        val e = engine(listOf(north))
        drive(e, 100.0, 0.0, 0.0, 40.0, 5)
        val p = at(160.0, 3.0)
        val (s, _) = e.update(Fix(p.lat, p.lon, 0f, 213f, 8f, 10_000))
        assertEquals(1L, s.road!!.id)
        assertEquals(0f, s.heading, 0.1f)
    }

    @Test fun `khong co du lieu thi khong vang`() {
        val (s, ev) = AlertEngine { _, _ -> null }.update(Fix(10.0, 106.0, 10f, 90f, 5f, 0))
        assertFalse(s.covered)
        assertNull(s.limit)
        assertTrue(ev.isEmpty())
        assertNotNull(s.fix)
    }

    @Test fun `loi doc khoang cach`() {
        assertEquals("còn 250 mét", AlertEngine.spoken(243))
        assertEquals("còn 1 ki lô mét", AlertEngine.spoken(990))
        assertEquals("ngay phía trước", AlertEngine.spoken(40))
        assertEquals("Cấm xe trên 2,5 tấn", poi(Kind.MAX_WEIGHT, at(0.0, 0.0), value = 25).describe())
    }
}
