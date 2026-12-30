package vn.canhbao.core

import java.nio.ByteBuffer
import kotlin.math.floor

/** Đọc ô dữ liệu do pipeline/format.mjs ghi (encodeTile, encodeSmall). Đổi định dạng thì phải đổi cả hai nơi. */
object TileCodec {
    private const val MAGIC = 0x56524131
    private const val SMALL_MAGIC = 0x56525331
    /** Toạ độ đường nhỏ tính bằng 1e-5 độ, khoảng 1,1 m. */
    private const val SMALL_UNIT = 1e-5
    const val TILE_PER_DEGREE = 10

    fun tileIndex(v: Double): Int = floor(v * TILE_PER_DEGREE + 1e-9).toInt()
    fun tileName(latIdx: Int, lonIdx: Int) = "t/${latIdx}_$lonIdx.bin"

    fun decode(bytes: ByteArray): Tile {
        val b = ByteBuffer.wrap(bytes) // mặc định big-endian
        require(b.int == MAGIC) { "Sai định dạng ô dữ liệu" }
        val roads = ArrayList<Road>()
        repeat(b.int) {
            val id = b.long
            val cls = b.u8()
            val fl = b.u8()
            val f = b.u8()
            val back = b.u8()
            val truck = b.u8()
            val min = b.u8()
            val lanes = b.u8()
            val name = b.str()
            val ref = b.str()
            val n = b.u16()
            val lat = DoubleArray(n)
            val lon = DoubleArray(n)
            var a = 0
            var o = 0
            for (i in 0 until n) {
                a += b.int
                o += b.int
                lat[i] = a / 1e6
                lon[i] = o / 1e6
            }
            roads += Road(
                id, cls, fl and 1 != 0, fl and 2 != 0, fl and 4 != 0, fl and 8 != 0, fl and 16 != 0,
                f, back, truck, min, lanes, name, ref, lat, lon,
            )
        }
        val pois = ArrayList<Poi>()
        repeat(b.int) {
            val kind = Kind.of(b.u8())
            val src = b.u8()
            val flags = b.u8()
            val value = b.short.toInt()
            val dir = b.short.toInt()
            val lat = b.int / 1e6
            val lon = b.int / 1e6
            val label = b.str()
            // Loại điểm lạ (dữ liệu mới hơn app) thì bỏ qua thay vì hỏng cả ô.
            if (kind != null) pois += Poi(kind, src, flags, value, dir, lat, lon, label)
        }
        return Tile(roads, pois)
    }

    /** Ô đường nhỏ: chỉ có hình, đổi thẳng sang mét để vẽ. */
    fun decodeSmall(latIdx: Int, lonIdx: Int, bytes: ByteArray): SmallTile {
        val b = ByteBuffer.wrap(bytes)
        require(b.int == SMALL_MAGIC) { "Sai định dạng ô đường nhỏ" }
        val unit = (SMALL_UNIT * Geo.M_LAT).toFloat()
        val cells = List(b.varint()) {
            val ends = IntArray(b.varint())
            var pts = FloatArray(ends.size * 6)
            var n = 0
            var y = 0
            var x = 0
            for (r in ends.indices) {
                val size = b.varint()
                if (n + size * 2 > pts.size) pts = pts.copyOf(maxOf(pts.size * 2, n + size * 2))
                repeat(size) {
                    y += b.zigzag()
                    x += b.zigzag()
                    pts[n++] = x * unit
                    pts[n++] = y * unit
                }
                ends[r] = n
            }
            SmallCell(pts.copyOf(n), ends)
        }
        return SmallTile(latIdx.toDouble() / TILE_PER_DEGREE, lonIdx.toDouble() / TILE_PER_DEGREE, cells)
    }

    private fun ByteBuffer.varint(): Int {
        var r = 0
        var s = 0
        while (true) {
            val v = get().toInt()
            r = r or ((v and 127) shl s)
            if (v >= 0) return r
            s += 7
        }
    }
    private fun ByteBuffer.zigzag(): Int { val n = varint(); return (n ushr 1) xor -(n and 1) }
    private fun ByteBuffer.u8() = get().toInt() and 0xFF
    private fun ByteBuffer.u16() = short.toInt() and 0xFFFF
    private fun ByteBuffer.str(): String {
        val a = ByteArray(u16())
        get(a)
        return String(a, Charsets.UTF_8)
    }
}
