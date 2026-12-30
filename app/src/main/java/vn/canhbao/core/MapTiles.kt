package vn.canhbao.core

import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.min

/**
 * Một đường đã đổi sang mét so với gốc của ô: y về bắc, x về đông.
 * x tính ở xích đạo, lúc vẽ mới nhân cos(vĩ độ) chung cho cả màn hình, nhờ vậy các ô khớp mép với nhau.
 */
class SceneRoad(val cls: Int, val link: Boolean, val x: FloatArray, val y: FloatArray, /** Đỉnh cần bo tròn khi vẽ nét dày. */ val joints: IntArray) {
    val minX = x.min()
    val maxX = x.max()
    val minY = y.min()
    val maxY = y.max()
}

class SceneTile(val lat0: Double, val lon0: Double, val roads: List<SceneRoad>, val cameras: List<Poi>)

/**
 * Bản đồ để vẽ, nạp từng ô quanh chỗ đang xem nên kéo đi đâu trong cả nước cũng được.
 * Ô chưa có thì nạp ở luồng nền, gần chỗ xem nạp trước, xong gọi [onLoaded] để vẽ lại.
 */
class MapTiles(
    private val source: TileSource,
    private val worker: Executor,
    /** Đổi số này là dữ liệu đã thay bằng bản khác, phải nạp lại. */
    private val generation: () -> Int = { 0 },
    private val onLoaded: () -> Unit = {},
) {
    /** tile null: vùng không có dữ liệu. */
    private class Slot(val tile: SceneTile?)

    private var limit = KEEP
    private val cache = object : LinkedHashMap<Long, Slot>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, Slot>) = size > limit
    }
    private var gen = -1
    private var i0 = 0
    private var i1 = -1
    private var j0 = 0
    private var j1 = -1
    private var wanted: List<Long> = emptyList()
    private var ready: List<SceneTile> = emptyList()
    private var dirty = true
    private var busy = false

    /** Các ô đã nạp xong trong bán kính này. Gọi được ở mỗi khung hình. */
    @Synchronized
    fun around(lat: Double, lon: Double, meters: Double): List<SceneTile> {
        val g = generation()
        if (g != gen) { gen = g; cache.clear(); i1 = i0 - 1; dirty = true }
        val dLat = meters / Geo.M_LAT
        val dLon = meters / Geo.mLon(lat)
        val a0 = TileCodec.tileIndex(lat - dLat)
        val a1 = TileCodec.tileIndex(lat + dLat)
        val b0 = TileCodec.tileIndex(lon - dLon)
        val b1 = TileCodec.tileIndex(lon + dLon)
        if (a0 != i0 || a1 != i1 || b0 != j0 || b1 != j1) {
            i0 = a0; i1 = a1; j0 = b0; j1 = b1
            val ci = TileCodec.tileIndex(lat)
            val cj = TileCodec.tileIndex(lon)
            wanted = (a0..a1).flatMap { a -> (b0..b1).map { b -> key(a, b) } }
                .sortedBy { val a = latOf(it) - ci; val b = lonOf(it) - cj; a * a + b * b }
            limit = max(KEEP, wanted.size + 60)
            dirty = true
        }
        if (!dirty) return ready
        if (!busy && wanted.any { !cache.containsKey(it) }) { busy = true; worker.execute(::work) }
        dirty = false
        ready = wanted.mapNotNull { cache[it]?.tile }
        return ready
    }

    /** Ô cần nạp kế tiếp và số bản dữ liệu lúc đó; null là hết việc. */
    @Synchronized
    private fun next(): Pair<Long, Int>? {
        val k = wanted.firstOrNull { !cache.containsKey(it) }
        if (k == null) { busy = false; return null }
        return k to gen
    }

    private fun work() {
        while (true) {
            val (k, g) = next() ?: return
            val t = try { source.load(latOf(k), lonOf(k))?.let { build(latOf(k), lonOf(k), it) } } catch (e: RuntimeException) { null }
            synchronized(this) { if (g == gen) { cache[k] = Slot(t); dirty = true } }
            if (t != null) onLoaded()
        }
    }

    companion object {
        private const val KEEP = 160
        private const val STRIDE = 100_000L
        private fun key(i: Int, j: Int) = i * STRIDE + j
        private fun latOf(k: Long) = (k / STRIDE).toInt()
        private fun lonOf(k: Long) = (k % STRIDE).toInt()

        fun build(i: Int, j: Int, t: Tile): SceneTile {
            val lat0 = i.toDouble() / TileCodec.TILE_PER_DEGREE
            val lon0 = j.toDouble() / TileCodec.TILE_PER_DEGREE
            val roads = t.roads.filter { it.size > 1 }.map { r ->
                SceneRoad(
                    r.cls, r.link,
                    FloatArray(r.size) { ((r.lon[it] - lon0) * Geo.M_LAT).toFloat() },
                    FloatArray(r.size) { ((r.lat[it] - lat0) * Geo.M_LAT).toFloat() },
                    joints(r),
                )
            }
            return SceneTile(lat0, lon0, roads, t.pois.filter { it.kind.camera })
        }

        /** Hai đầu và các chỗ gập trên 8 độ. */
        private fun joints(r: Road): IntArray {
            val last = r.size - 1
            return (0..last).filter { i ->
                i == 0 || i == last || Geo.angle(
                    Geo.bearing(r.lat[max(0, i - 1)], r.lon[max(0, i - 1)], r.lat[i], r.lon[i]),
                    Geo.bearing(r.lat[i], r.lon[i], r.lat[min(last, i + 1)], r.lon[min(last, i + 1)]),
                ) > 8
            }.toIntArray()
        }
    }
}
