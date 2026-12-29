package vn.canhbao.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

data class GeoPoint(val lat: Double, val lon: Double)

/** Hình học phẳng cục bộ, sai số không đáng kể trong phạm vi vài km. */
object Geo {
    const val M_LAT = 111_320.0
    fun mLon(lat: Double) = M_LAT * cos(lat * PI / 180)

    fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double =
        hypot((bLon - aLon) * mLon((aLat + bLat) / 2), (bLat - aLat) * M_LAT)

    fun bearing(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val x = (bLon - aLon) * mLon((aLat + bLat) / 2)
        val y = (bLat - aLat) * M_LAT
        return (atan2(x, y) * 180 / PI + 360) % 360
    }

    /** Góc lệch 0-180. */
    fun angle(a: Double, b: Double): Double = abs(((a - b) % 360 + 540) % 360 - 180)

    /** Góc xoay có dấu, đưa về khoảng [-180, 180). */
    fun turn(deg: Double): Double = ((deg + 180) % 360 + 360) % 360 - 180

    /** Hướng đưa về khoảng [0, 360). */
    fun norm(deg: Double): Double = (deg % 360 + 360) % 360

    class Proj(val d: Double, val t: Double)

    fun project(pLat: Double, pLon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Proj {
        val k = mLon(pLat)
        val ax = (aLon - pLon) * k
        val ay = (aLat - pLat) * M_LAT
        val dx = (bLon - aLon) * k
        val dy = (bLat - aLat) * M_LAT
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        return Proj(hypot(ax + t * dx, ay + t * dy), t)
    }

    /** Khoá đỉnh ở độ chính xác 1e-6 độ, đúng bằng độ chính xác của dữ liệu. */
    fun nodeKey(lat: Double, lon: Double): Long = Math.round(lat * 1e6) * 1_000_000_000L + Math.round(lon * 1e6)
}
