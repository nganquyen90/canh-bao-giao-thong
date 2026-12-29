package vn.canhbao.core

/** Một lần định vị. bearing = NaN khi GPS chưa cho hướng (xe đứng yên). */
data class Fix(
    val lat: Double,
    val lon: Double,
    val speedMps: Float,
    val bearing: Float,
    val accuracy: Float,
    val timeMs: Long,
)

/** Nhóm xe theo bảng tốc độ ngoài khu đông dân cư, Điều 6 Thông tư 38/2024/TT-BGTVT. */
enum class Vehicle(val label: String, val ruralMulti: Int, val ruralSingle: Int, val isTruck: Boolean) {
    CAR("Ô tô con đến 28 chỗ, tải đến 3,5 tấn", 90, 80, false),
    HEAVY("Xe khách trên 28 chỗ, tải trên 3,5 tấn", 80, 70, true),
    TRACTOR("Xe buýt, đầu kéo sơ mi rơ moóc, xe chuyên dùng", 70, 60, true),
    TRAILER("Xe kéo rơ moóc, xi téc, trộn bê tông", 60, 50, true),
}

class Road(
    val id: Long,
    val cls: Int,
    val oneway: Boolean,
    /** Đường một chiều (gồm mỗi nửa của đường đôi) có từ hai làn trở lên. */
    val multi: Boolean,
    val urban: Boolean,
    val link: Boolean,
    val tunnel: Boolean,
    val limitForward: Int,
    val limitBackward: Int,
    val limitTruck: Int,
    val minSpeed: Int,
    val lanes: Int,
    val name: String,
    val ref: String,
    val lat: DoubleArray,
    val lon: DoubleArray,
) {
    val size get() = lat.size
    val title: String
        get() = when {
            name.isEmpty() -> ref
            ref.isEmpty() || name.contains(ref) -> name
            else -> "$name ($ref)"
        }

    companion object {
        const val MOTORWAY = 0
        const val TRUNK = 1
        const val PRIMARY = 2
        const val SECONDARY = 3
        const val TERTIARY = 4
    }
}

enum class Kind(val code: Int, val label: String, val camera: Boolean = false) {
    SPEED_CAMERA(1, "Camera bắn tốc độ", true),
    RED_LIGHT_CAMERA(2, "Camera phạt vượt đèn đỏ", true),
    TRAFFIC_CAMERA(3, "Camera giao thông", true),
    AI_CAMERA(4, "Camera AI phạt nguội", true),
    NO_LEFT(10, "Cấm rẽ trái"),
    NO_RIGHT(11, "Cấm rẽ phải"),
    NO_UTURN(12, "Cấm quay đầu"),
    NO_STRAIGHT(13, "Cấm đi thẳng"),
    NO_ENTRY(14, "Đường cấm"),
    NO_CAR(15, "Cấm ô tô"),
    NO_TRUCK(16, "Cấm xe tải"),
    MAX_WEIGHT(17, "Hạn chế tải trọng"),
    MAX_HEIGHT(18, "Hạn chế chiều cao"),
    NO_OVERTAKING(19, "Cấm vượt"),
    NO_STOPPING(20, "Cấm dừng, đỗ xe"),
    ONLY_STRAIGHT(21, "Chỉ được đi thẳng"),
    ONLY_LEFT(22, "Chỉ được rẽ trái"),
    ONLY_RIGHT(23, "Chỉ được rẽ phải"),
    MAXSPEED_SIGN(30, "Biển tốc độ tối đa"),
    URBAN_START(31, "Bắt đầu khu đông dân cư"),
    URBAN_END(32, "Hết khu đông dân cư");

    companion object {
        private val byCode = entries.associateBy { it.code }
        fun of(code: Int): Kind? = byCode[code]
    }
}

data class Poi(
    val kind: Kind,
    val source: Int,
    val flags: Int,
    /** Tốc độ km/h với camera và biển tốc độ; tấn x10 hoặc mét x10 với biển tải trọng, chiều cao. */
    val value: Int,
    /** Hướng xe chạy bị áp dụng (0-359), -1 là mọi hướng. */
    val dir: Int,
    val lat: Double,
    val lon: Double,
    val label: String,
) {
    val truckOnly get() = flags and 1 != 0
    /** Điểm trong danh sách "dự kiến lắp", chưa xác nhận đã hoạt động. */
    val planned get() = flags and 2 != 0
    val key: Long get() = ((lat * 1e5).toLong() * 100_000_000L + (lon * 1e5).toLong()) * 40L + kind.code

    fun describe(): String = when (kind) {
        Kind.SPEED_CAMERA -> if (value > 0) "${kind.label} $value" else kind.label
        Kind.MAXSPEED_SIGN -> "Tốc độ tối đa $value"
        Kind.MAX_WEIGHT -> "Cấm xe trên ${tenth(value)} tấn"
        Kind.MAX_HEIGHT -> "Cấm xe cao trên ${tenth(value)} mét"
        else -> kind.label
    } + if (planned) " (dự kiến)" else ""

    private fun tenth(v: Int) = if (v % 10 == 0) "${v / 10}" else "${v / 10},${v % 10}"
}

class Tile(val roads: List<Road>, val pois: List<Poi>)

enum class LimitSource { SIGNED, ESTIMATED }

/**
 * @param ceiling mức cao nhất luật có thể cho phép tại đây. Với giới hạn ước lượng, chỉ cảnh báo
 *   bằng giọng nói khi vượt ceiling, để không nhắc sai liên tục ở nơi app đoán nhầm khu đông dân cư.
 */
data class Limit(val kmh: Int, val source: LimitSource, val ceiling: Int = kmh)

enum class Over { NONE, SLIGHT, OVER }

data class Upcoming(val poi: Poi, val distance: Int)

sealed interface Event {
    val speech: String

    data class Ahead(val poi: Poi, val distance: Int, val near: Boolean, override val speech: String) : Event
    data class LimitChanged(val limit: Limit, override val speech: String) : Event
    data class Overspeed(val limit: Int, override val speech: String) : Event
}

data class DriveState(
    val fix: Fix?,
    val heading: Float,
    val speedKmh: Int,
    val road: Road?,
    val limit: Limit?,
    val over: Over,
    val upcoming: List<Upcoming>,
    val roads: List<Road>,
    val pois: List<Poi>,
    val path: List<GeoPoint>,
    /** Đã có dữ liệu bản đồ tại vị trí này chưa. */
    val covered: Boolean,
) {
    companion object {
        val EMPTY = DriveState(null, 0f, 0, null, null, Over.NONE, emptyList(), emptyList(), emptyList(), emptyList(), false)
    }
}

data class EngineConfig(
    val vehicle: Vehicle = Vehicle.CAR,
    /** Chỉ nhắc khi vượt giới hạn quá số km/h này. */
    val tolerance: Int = 3,
    val cameras: Boolean = true,
    val plannedCameras: Boolean = true,
    val turnSigns: Boolean = true,
    val accessSigns: Boolean = true,
)
