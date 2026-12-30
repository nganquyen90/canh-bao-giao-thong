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

/** Các đường nhỏ của một vùng trong ô. pts là x, y xen kẽ, tính như [SceneRoad]; ends[i] là chỗ hết của đường i trong pts. */
class SmallCell(val pts: FloatArray, val ends: IntArray) {
    val minX = bound(0, false)
    val maxX = bound(0, true)
    val minY = bound(1, false)
    val maxY = bound(1, true)

    private fun bound(from: Int, high: Boolean): Float {
        var v = pts[from]
        for (i in from until pts.size step 2) v = if (high) max(v, pts[i]) else min(v, pts[i])
        return v
    }
}

/** Đường nhỏ chỉ để nhìn: không tên, không tốc độ, phần cảnh báo không dùng tới. */
class SmallTile(val lat0: Double, val lon0: Double, val cells: List<SmallCell>)

fun interface SmallSource {
    fun load(latIdx: Int, lonIdx: Int): SmallTile?
}

/**
 * Bản đồ để vẽ, nạp từng ô quanh chỗ đang xem nên kéo đi đâu trong cả nước cũng được.
 * Ô chưa có thì nạp ở luồng nền, xong gọi [onLoaded] để vẽ lại.
 */
class MapTiles(
    source: TileSource,
    worker: Executor,
    /** Đổi số này là dữ liệu đã thay bằng bản khác, phải nạp lại. */
    generation: () -> Int = { 0 },
    smallSource: SmallSource = SmallSource { _, _ -> null },
    onLoaded: () -> Unit = {},
) {
    private val main = TileCache<SceneTile>(160, worker, generation, onLoaded) { i, j -> source.load(i, j)?.let { build(i, j, it) } }
    // Ô đường nhỏ ở thành phố khá nặng và chỉ cần khi phóng gần, nên giữ ít.
    private val small = TileCache<SmallTile>(12, worker, generation, onLoaded) { i, j -> smallSource.load(i, j) }

    /** Các ô đã nạp xong trong bán kính này. Gọi được ở mỗi khung hình. */
    fun around(lat: Double, lon: Double, meters: Double): List<SceneTile> = main.around(lat, lon, meters)

    /** Như [around], cho đường nhỏ. Không gọi thì không nạp. */
    fun smallAround(lat: Double, lon: Double, meters: Double): List<SmallTile> = small.around(lat, lon, meters)

    companion object {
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

/** Bộ nhớ các ô quanh chỗ đang xem. Gần chỗ xem nạp trước, lâu không dùng thì bỏ. */
private class TileCache<T : Any>(
    private val keep: Int,
    private val worker: Executor,
    private val generation: () -> Int,
    private val onLoaded: () -> Unit,
    private val load: (Int, Int) -> T?,
) {
    /** tile null: vùng không có dữ liệu. */
    private class Slot<S>(val tile: S?)

    private var limit = keep
    private val cache = object : LinkedHashMap<Long, Slot<T>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, Slot<T>>) = size > limit
    }
    private var gen = -1
    private var i0 = 0
    private var i1 = -1
    private var j0 = 0
    private var j1 = -1
    private var wanted: List<Long> = emptyList()
    private var ready: List<T> = emptyList()
    private var dirty = true
    private var busy = false

    @Synchronized
    fun around(lat: Double, lon: Double, meters: Double): List<T> {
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
            limit = max(keep, wanted.size + keep / 3)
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
            val t = try { load(latOf(k), lonOf(k)) } catch (e: RuntimeException) { null }
            synchronized(this) { if (g == gen) { cache[k] = Slot(t); dirty = true } }
            if (t != null) onLoaded()
        }
    }

    private companion object {
        const val STRIDE = 100_000L
        fun key(i: Int, j: Int) = i * STRIDE + j
        fun latOf(k: Long) = (k / STRIDE).toInt()
        fun lonOf(k: Long) = (k % STRIDE).toInt()
    }
}
