package vn.canhbao.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.zip.ZipFile

/** Chạy engine trên gói dữ liệu thật của Việt Nam. Tự bỏ qua khi chưa build dữ liệu. */
class RealDataTest {
    private fun source(): TileSource {
        val f = File(System.getProperty("dataZip") ?: "")
        assumeTrue("Chưa có dist/vn-data.zip", f.exists())
        val z = ZipFile(f)
        return TileSource { a, b -> z.getEntry(TileCodec.tileName(a, b))?.let { e -> TileCodec.decode(z.getInputStream(e).use { it.readBytes() }) } }
    }

    @Test fun `doc duoc moi o du lieu`() {
        val f = File(System.getProperty("dataZip") ?: "")
        assumeTrue(f.exists())
        var roads = 0
        var cams = 0
        ZipFile(f).use { z ->
            for (e in z.entries()) {
                val t = TileCodec.decode(z.getInputStream(e).use { it.readBytes() })
                roads += t.roads.size
                cams += t.pois.count { it.kind.camera }
                assertTrue(t.roads.all { it.size >= 2 && it.lat[0] in 5.0..24.0 && it.lon[0] in 101.0..118.0 })
            }
        }
        assertTrue("Đường: $roads", roads > 150_000)
        assertTrue("Camera: $cams", cams > 300)
    }

    @Test fun `doc duoc moi o duong nho`() {
        val f = File(System.getProperty("roadsZip") ?: "")
        assumeTrue("Chưa có dist/vn-roads.zip", f.exists())
        var roads = 0
        ZipFile(f).use { z ->
            for (e in z.entries()) {
                val (i, j) = e.name.removePrefix("t/").removeSuffix(".bin").split("_").map { it.toInt() }
                val t = TileCodec.decodeSmall(i, j, z.getInputStream(e).use { it.readBytes() })
                roads += t.cells.sumOf { it.ends.size }
                assertTrue(e.name, t.cells.all { it.minX >= 0 && it.minY >= 0 && it.maxX < 11_140 && it.maxY < 11_140 })
            }
        }
        assertTrue("Đường nhỏ: $roads", roads > 1_400_000)
    }

    /** Phố Hai Bà Trưng, Hà Nội: 6 nút có camera AI trong danh sách công bố nằm liên tiếp trên 1,1 km. */
    @Test fun `lai xe doc pho Hai Ba Trung`() {
        val e = AlertEngine(source())
        val a = GeoPoint(21.02640, 105.84560)
        val road = RoadMap(source()).also { it.moveTo(a.lat, a.lon) }.roadsWithin(21.0250, 105.8500, 900.0).filter { it.name == "Phố Hai Bà Trưng" }
        assertTrue("Không thấy phố Hai Bà Trưng", road.isNotEmpty())
        val pts = road.flatMap { r -> r.lat.indices.map { GeoPoint(r.lat[it], r.lon[it]) } }.sortedBy { it.lon }
        val rnd = Random(3)
        val heard = LinkedHashSet<String>()
        var t = 0L
        var onRoad = 0
        var n = 0
        for (i in 0 until pts.size - 1) {
            val p = pts[i]
            val q = pts[i + 1]
            val d = Geo.dist(p.lat, p.lon, q.lat, q.lon)
            if (d < 1 || d > 400) continue
            val b = Geo.bearing(p.lat, p.lon, q.lat, q.lon)
            if (Geo.angle(b, 105.0) > 40) continue
            var s = 0.0
            while (s < d) {
                val f = s / d
                val fix = Fix(
                    p.lat + (q.lat - p.lat) * f + rnd.nextGaussian() * 4 / Geo.M_LAT, p.lon + (q.lon - p.lon) * f + rnd.nextGaussian() * 4 / Geo.mLon(p.lat),
                    9.7f, b.toFloat(), 8f, t,
                )
                val (st, ev) = e.update(fix)
                ev.filterIsInstance<Event.Ahead>().filter { it.poi.kind == Kind.AI_CAMERA }.forEach { heard += it.poi.label }
                n++
                if (st.road?.name == "Phố Hai Bà Trưng") onRoad++
                s += 9.7
                t += 1000
            }
        }
        println("Hai Bà Trưng: $n lần định vị, $onRoad khớp, nghe: $heard")
        assertTrue("Khớp $onRoad/$n", onRoad >= n * 0.9)
        assertTrue("Chỉ báo: $heard", heard.count { it.startsWith("Hai Bà Trưng") } >= 4)
    }

    @Test fun `cao toc co gioi han theo bien`() {
        val m = RoadMap(source()).also { it.moveTo(20.75, 105.92) }
        val r = m.roadsWithin(20.75, 105.92, 9000.0).filter { it.cls == Road.MOTORWAY && !it.link && it.name.contains("Pháp Vân") }
        assertTrue(r.isNotEmpty())
        assertEquals(LimitSource.SIGNED, SpeedRules.limit(r.first(), true, Vehicle.CAR)!!.source)
    }
}
