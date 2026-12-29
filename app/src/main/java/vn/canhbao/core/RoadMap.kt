package vn.canhbao.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/** Nguồn ô dữ liệu: file ZIP trên máy, hoặc bộ nhớ khi kiểm thử. */
fun interface TileSource {
    fun load(latIdx: Int, lonIdx: Int): Tile?
}

/** Bản đồ quanh xe: nạp 3x3 ô, có chỉ mục để tìm đường gần và đường nối tiếp. */
class RoadMap(private val source: TileSource) {
    class Seg(val road: Road, val i: Int)
    private class Loaded(val tile: Tile, val grid: HashMap<Long, ArrayList<Seg>>, val ends: HashMap<Long, ArrayList<Road>>)

    private val cache = object : LinkedHashMap<Long, Loaded>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, Loaded>) = size > 20
    }
    private val missing = HashSet<Long>()
    private var around: List<Loaded> = emptyList()
    private var center = Long.MIN_VALUE

    /** Gọi khi gói dữ liệu vừa được thay bằng bản mới. */
    fun clear() {
        cache.clear(); missing.clear(); around = emptyList(); center = Long.MIN_VALUE
    }

    val covered get() = around.isNotEmpty()

    fun moveTo(lat: Double, lon: Double) {
        val i = TileCodec.tileIndex(lat)
        val j = TileCodec.tileIndex(lon)
        val c = key(i, j)
        if (c == center) return
        center = c
        val out = ArrayList<Loaded>(9)
        for (a in i - 1..i + 1) for (b in j - 1..j + 1) tile(a, b)?.let { out += it }
        around = out
    }

    private fun key(a: Int, b: Int) = a * 100_000L + b

    private fun tile(a: Int, b: Int): Loaded? {
        val k = key(a, b)
        cache[k]?.let { return it }
        if (k in missing) return null
        val t = source.load(a, b)
        if (t == null) { missing += k; return null }
        val grid = HashMap<Long, ArrayList<Seg>>()
        val ends = HashMap<Long, ArrayList<Road>>()
        for (r in t.roads) {
            for (n in 0 until r.size - 1) {
                // Rải đoạn vào mọi ô lưới nó đi qua.
                val steps = max(1, ceil(max(Math.abs(r.lat[n + 1] - r.lat[n]), Math.abs(r.lon[n + 1] - r.lon[n])) / (CELL / 2)).toInt())
                var last = Long.MIN_VALUE
                val seg = Seg(r, n)
                for (s in 0..steps) {
                    val f = s.toDouble() / steps
                    val c = cell(r.lat[n] + (r.lat[n + 1] - r.lat[n]) * f, r.lon[n] + (r.lon[n + 1] - r.lon[n]) * f)
                    if (c != last) { grid.getOrPut(c) { ArrayList(4) } += seg; last = c }
                }
            }
            val a0 = Geo.nodeKey(r.lat[0], r.lon[0])
            val z0 = Geo.nodeKey(r.lat[r.size - 1], r.lon[r.size - 1])
            ends.getOrPut(a0) { ArrayList(3) } += r
            if (z0 != a0) ends.getOrPut(z0) { ArrayList(3) } += r
        }
        return Loaded(t, grid, ends).also { cache[k] = it }
    }

    private fun cell(lat: Double, lon: Double) = floor(lat / CELL).toLong() * 1_000_000L + floor(lon / CELL).toLong()

    fun segmentsNear(lat: Double, lon: Double, rings: Int = 1): List<Seg> {
        val i = floor(lat / CELL).toLong()
        val j = floor(lon / CELL).toLong()
        val seen = HashSet<Long>()
        val out = ArrayList<Seg>()
        for (l in around) for (a in i - rings..i + rings) for (b in j - rings..j + rings)
            l.grid[a * 1_000_000L + b]?.forEach { if (seen.add(it.road.id * 70_001L + it.i)) out += it }
        return out
    }

    fun roadsWithin(lat: Double, lon: Double, meters: Double): List<Road> {
        val seen = LinkedHashMap<Long, Road>()
        for (s in segmentsNear(lat, lon, ceil(meters / (CELL * Geo.M_LAT)).toInt())) seen.putIfAbsent(s.road.id, s.road)
        return seen.values.toList()
    }

    fun poisWithin(lat: Double, lon: Double, meters: Double): List<Poi> =
        around.flatMap { l -> l.tile.pois.filter { Geo.dist(lat, lon, it.lat, it.lon) <= meters } }

    fun roadsEndingAt(node: Long): List<Road> {
        val seen = LinkedHashMap<Long, Road>()
        for (l in around) l.ends[node]?.forEach { seen.putIfAbsent(it.id, it) }
        return seen.values.toList()
    }

    private companion object {
        const val CELL = 0.002 // khoảng 220 m
    }
}
