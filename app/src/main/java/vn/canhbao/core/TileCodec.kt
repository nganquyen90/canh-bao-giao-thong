package vn.canhbao.core

import java.nio.ByteBuffer
import kotlin.math.floor

/** Đọc ô dữ liệu do pipeline/format.mjs ghi. Đổi định dạng thì phải đổi cả hai nơi. */
object TileCodec {
    private const val MAGIC = 0x56524131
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

    private fun ByteBuffer.u8() = get().toInt() and 0xFF
    private fun ByteBuffer.u16() = short.toInt() and 0xFFFF
    private fun ByteBuffer.str(): String {
        val a = ByteArray(u16())
        get(a)
        return String(a, Charsets.UTF_8)
    }
}
