package vn.canhbao.core

import kotlin.math.max
import kotlin.math.min

/** Một đường đã đổi sang mét so với gốc của [MapScene]: x về đông, y về bắc. */
class SceneRoad(val cls: Int, val link: Boolean, val x: FloatArray, val y: FloatArray, /** Đỉnh cần bo tròn khi vẽ nét dày. */ val joints: IntArray) {
    val minX = x.min()
    val maxX = x.max()
    val minY = y.min()
    val maxY = y.max()
}

/**
 * Bản đồ quanh xe, chuẩn bị sẵn ở luồng nền để mỗi khung hình chỉ còn việc vẽ.
 * Đường lớn lấy rất xa để thu nhỏ được, đường nhỏ chỉ lấy gần.
 */
class MapScene private constructor(val lat0: Double, val lon0: Double, val roads: List<SceneRoad>, val cameras: List<Poi>) {
    private val k = Geo.mLon(lat0)
    fun x(lon: Double) = ((lon - lon0) * k).toFloat()
    fun y(lat: Double) = ((lat - lat0) * Geo.M_LAT).toFloat()

    companion object {
        const val FAR = 3500.0
        const val NEAR = 1500.0
        /** Xe đi quá quãng này so với gốc thì dựng lại. */
        const val REBUILD = 300.0

        fun build(map: RoadMap, lat: Double, lon: Double, cameras: List<Poi>): MapScene {
            val all = LinkedHashMap<Long, Road>()
            for (r in map.roadsWithin(lat, lon, NEAR)) all[r.id] = r
            for (r in map.roadsWithin(lat, lon, FAR)) if (r.cls <= Road.TERTIARY) all.putIfAbsent(r.id, r)
            val k = Geo.mLon(lat)
            // Đường nhỏ vẽ trước để đường lớn nằm trên.
            val roads = all.values.sortedWith(compareByDescending<Road> { it.cls }.thenByDescending { it.link }).map { r ->
                val x = FloatArray(r.size) { ((r.lon[it] - lon) * k).toFloat() }
                val y = FloatArray(r.size) { ((r.lat[it] - lat) * Geo.M_LAT).toFloat() }
                SceneRoad(r.cls, r.link, x, y, joints(r))
            }
            return MapScene(lat, lon, roads, cameras)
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
