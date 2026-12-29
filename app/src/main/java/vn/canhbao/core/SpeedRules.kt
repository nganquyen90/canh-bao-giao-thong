package vn.canhbao.core

import kotlin.math.min

/**
 * Tốc độ tối đa: ưu tiên số ghi trên bản đồ (theo biển), nếu không có thì ước lượng theo
 * Điều 6 Thông tư 38/2024/TT-BGTVT (hiệu lực 01/01/2025, còn nguyên mức số trong bản hợp nhất 74/2026/VBHN-TT-BXD).
 *
 * Trong khu đông dân cư: 60 với đường đôi hoặc một chiều từ 2 làn, 50 với các đường còn lại.
 * Ngoài khu đông dân cư: theo nhóm xe, xem [Vehicle].
 */
object SpeedRules {
    fun limit(road: Road, forward: Boolean, vehicle: Vehicle): Limit? {
        val rural = if (road.multi) vehicle.ruralMulti else vehicle.ruralSingle
        val signed = if (forward) road.limitForward else road.limitBackward
        if (signed > 0) {
            if (!vehicle.isTruck) return Limit(signed, LimitSource.SIGNED)
            if (road.limitTruck > 0) return Limit(min(road.limitTruck, signed), LimitSource.SIGNED)
            // Biển ghi mức chung; xe nặng vẫn phải theo mức của nhóm mình nếu thấp hơn. Cao tốc theo biển.
            return Limit(if (road.cls == Road.MOTORWAY) signed else min(signed, rural), LimitSource.SIGNED)
        }
        // Cao tốc và nhánh ra vào bắt buộc theo biển, không có mức mặc định để đoán.
        if (road.cls == Road.MOTORWAY || road.link) return null
        val urban = if (road.multi) 60 else 50
        return if (road.urban) Limit(min(urban, rural), LimitSource.ESTIMATED, rural) else Limit(rural, LimitSource.ESTIMATED, rural)
    }
}
