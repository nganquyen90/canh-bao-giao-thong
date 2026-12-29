package vn.canhbao.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lõi cảnh báo. Mỗi lần định vị:
 * 1. khớp xe vào đoạn đường gần nhất đúng hướng chạy;
 * 2. dò tuyến phía trước bằng cách đi tiếp trên đường thẳng nhất;
 * 3. chỉ báo camera, biển nằm trên tuyến đó và đúng chiều chạy.
 * Không phụ thuộc Android. Chỉ gọi từ một luồng.
 */
class AlertEngine(source: TileSource) {
    var config = EngineConfig()
        set(v) { field = v; scene = null }
    /** Điểm người dùng tự lưu trên máy. */
    var userPois: List<Poi> = emptyList()
        set(v) { field = v; scene = null }
    private var scene: MapScene? = null

    private val map = RoadMap(source)
    private class Match(val road: Road, val seg: Int, val t: Double, val forward: Boolean, val connected: Boolean) {
        val atEnd get() = if (forward) seg == road.size - 2 && t > 0.999 else seg == 0 && t < 0.001
    }
    private class Seen(var far: Boolean, var near: Boolean, var lastMs: Long)

    private var match: Match? = null
    private var pendingRoad: Long = 0
    private var pendingWins = 0
    private var heading = Float.NaN
    private var spokenLimit = 0
    private var limitSinceMs = 0L
    private var candidateLimit = 0
    private var lastOverMs = -60_000L
    private val seen = HashMap<Long, Seen>()

    fun reloadData() { map.clear(); match = null; scene = null }

    fun update(fix: Fix): Pair<DriveState, List<Event>> {
        map.moveTo(fix.lat, fix.lon)
        val moving = fix.speedMps >= MIN_MOVING
        // Dưới ~7 km/h hướng GPS nhảy lung tung: giữ hướng cũ.
        if (moving && !fix.bearing.isNaN()) heading = fix.bearing
        val m = matchRoad(fix, moving)
        match = m

        val kmh = (fix.speedMps * 3.6f).roundToInt()
        val limit = m?.let { SpeedRules.limit(it.road, it.forward, config.vehicle) }
        val events = ArrayList<Event>()

        val path = if (m != null) pathAhead(m, PATH_LEN) else straightAhead(fix)
        val ahead = if (heading.isNaN()) emptyList() else findAhead(fix, path, m != null)
        if (moving) announceAhead(fix, ahead, events)

        limitEvents(fix, limit, events)
        val over = overspeed(fix, kmh, limit, ahead, events)

        val state = DriveState(
            fix = fix, heading = if (heading.isNaN()) 0f else heading, speedKmh = kmh, road = m?.road, limit = limit, over = over,
            upcoming = ahead.take(4), scene = sceneAt(fix),
            path = path.map { GeoPoint(it.lat, it.lon) }, covered = map.covered,
        )
        return state to events
    }

    /** Dựng lại bản đồ vẽ khi xe đã đi xa gốc cũ hoặc vừa đổi cài đặt. */
    private fun sceneAt(fix: Fix): MapScene {
        scene?.let { if (Geo.dist(it.lat0, it.lon0, fix.lat, fix.lon) < MapScene.REBUILD) return it }
        val cams = (map.poisWithin(fix.lat, fix.lon, MapScene.FAR) + userPois).filter { it.kind.camera && relevant(it) }
        return MapScene.build(map, fix.lat, fix.lon, cams).also { scene = it }
    }

    // ---------- 1. Khớp đường ----------
    private fun matchRoad(fix: Fix, moving: Boolean): Match? {
        val radius = 22.0 + fix.accuracy.coerceIn(0f, 25f)
        val old = match
        var best: Match? = null
        var bestCost = Double.MAX_VALUE
        var stay: Match? = null
        var stayCost = Double.MAX_VALUE
        for (s in map.segmentsNear(fix.lat, fix.lon)) {
            val r = s.road
            val p = Geo.project(fix.lat, fix.lon, r.lat[s.i], r.lon[s.i], r.lat[s.i + 1], r.lon[s.i + 1])
            if (p.d > radius) continue
            var forward = true
            var cost = p.d
            if (!heading.isNaN()) {
                val b = Geo.bearing(r.lat[s.i], r.lon[s.i], r.lat[s.i + 1], r.lon[s.i + 1])
                val df = Geo.angle(b, heading.toDouble())
                forward = r.oneway || df <= 90
                val diff = if (r.oneway || forward) df else 180 - df
                if (moving && diff > MAX_ANGLE) continue
                cost += diff * 0.35
            }
            val same = old != null && old.road.id == r.id
            val connected = old != null && touches(old.road, r)
            // Nhảy sang đường không nối thường là nhầm đường song song hoặc đường trên cao.
            if (old != null && !same) cost += if (connected) 3.0 else 8.0
            if (r.link) cost += 3.0
            if (cost < bestCost) { bestCost = cost; best = Match(r, s.i, p.t, forward, connected) }
            if (same && cost < stayCost) { stayCost = cost; stay = Match(r, s.i, p.t, forward, true) }
        }
        val b = best ?: run { pendingRoad = 0; return null }
        // Muốn đổi đường phải thắng nhiều lần liền: 1 lần nếu đã đi hết đường cũ, 2 lần nếu hai đường nối nhau, 3 lần nếu không nối.
        // Các mức này chọn qua chạy mô phỏng có nhiễu GPS trên 8 tuyến thật.
        val st = stay
        if (st != null && b.road.id != st.road.id) {
            pendingWins = if (pendingRoad == b.road.id) pendingWins + 1 else 1
            pendingRoad = b.road.id
            if (pendingWins < (if (!b.connected) 3 else if (st.atEnd) 1 else 2)) return st
        }
        pendingRoad = 0
        return b
    }

    private fun touches(a: Road, b: Road): Boolean {
        val s = Geo.nodeKey(a.lat[0], a.lon[0])
        val e = Geo.nodeKey(a.lat[a.size - 1], a.lon[a.size - 1])
        val s2 = Geo.nodeKey(b.lat[0], b.lon[0])
        val e2 = Geo.nodeKey(b.lat[b.size - 1], b.lon[b.size - 1])
        return s == s2 || s == e2 || e == s2 || e == e2
    }

    // ---------- 2. Tuyến phía trước ----------
    private class P(val lat: Double, val lon: Double, val at: Double)

    private fun pathAhead(m: Match, length: Double): List<P> {
        val out = ArrayList<P>()
        var r = m.road
        var fwd = m.forward
        val lat0 = r.lat[m.seg] + (r.lat[m.seg + 1] - r.lat[m.seg]) * m.t
        val lon0 = r.lon[m.seg] + (r.lon[m.seg + 1] - r.lon[m.seg]) * m.t
        out += P(lat0, lon0, 0.0)
        var i = if (fwd) m.seg + 1 else m.seg
        val visited = hashSetOf(r.id)
        while (true) {
            while (i in 0 until r.size) {
                val q = out.last()
                val d = Geo.dist(q.lat, q.lon, r.lat[i], r.lon[i])
                if (d > 0.01) out += P(r.lat[i], r.lon[i], q.at + d)
                if (out.last().at >= length) return out
                i += if (fwd) 1 else -1
            }
            // Hết đường này: chọn đường nối tiếp thẳng nhất, ưu tiên cùng tên.
            // Lấy hướng từ chính đường, không từ `out`: xe vừa qua điểm cuối thì `out` mới có một điểm.
            val end = if (fwd) r.size - 1 else 0
            val before = if (fwd) r.size - 2 else 1
            val b0 = Geo.bearing(r.lat[before], r.lon[before], r.lat[end], r.lon[end])
            val node = Geo.nodeKey(r.lat[end], r.lon[end])
            var next: Road? = null
            var nextFwd = true
            var bestA = MAX_TURN
            for (c in map.roadsEndingAt(node)) {
                if (c.id in visited) continue
                val fromStart = Geo.nodeKey(c.lat[0], c.lon[0]) == node
                if (!fromStart && c.oneway) continue
                val a = if (fromStart) Geo.bearing(c.lat[0], c.lon[0], c.lat[1], c.lon[1])
                else Geo.bearing(c.lat[c.size - 1], c.lon[c.size - 1], c.lat[c.size - 2], c.lon[c.size - 2])
                var diff = Geo.angle(a, b0)
                if (c.name.isNotEmpty() && c.name == r.name) diff -= 25
                if (c.link && !r.link) diff += 20
                if (diff < bestA) { bestA = diff; next = c; nextFwd = fromStart }
            }
            val n = next ?: return out
            visited += n.id
            r = n
            fwd = nextFwd
            i = if (fwd) 1 else r.size - 2
        }
    }

    /** Không khớp được đường nào (đường nhỏ chưa có trong dữ liệu): nhìn thẳng 300 m. */
    private fun straightAhead(fix: Fix): List<P> {
        if (heading.isNaN()) return emptyList()
        val rad = Math.toRadians(heading.toDouble())
        val d = 300.0
        return listOf(
            P(fix.lat, fix.lon, 0.0),
            P(fix.lat + Math.cos(rad) * d / Geo.M_LAT, fix.lon + Math.sin(rad) * d / Geo.mLon(fix.lat), d),
        )
    }

    // ---------- 3. Điểm phía trước ----------
    private fun relevant(p: Poi): Boolean {
        val truck = config.vehicle.isTruck
        if (p.kind.camera) return config.cameras && (config.plannedCameras || !p.planned)
        if (p.truckOnly && !truck) return false
        return when (p.kind) {
            Kind.NO_LEFT, Kind.NO_RIGHT, Kind.NO_UTURN, Kind.NO_STRAIGHT, Kind.ONLY_LEFT, Kind.ONLY_RIGHT, Kind.ONLY_STRAIGHT -> config.turnSigns
            Kind.NO_TRUCK -> config.accessSigns && truck
            // Xe con chỉ quan tâm khi giới hạn đủ thấp để ảnh hưởng tới mình.
            Kind.MAX_WEIGHT -> config.accessSigns && (truck || p.value <= 25)
            Kind.MAX_HEIGHT -> config.accessSigns && (truck || p.value <= 25)
            Kind.MAXSPEED_SIGN, Kind.URBAN_START, Kind.URBAN_END -> true
            else -> config.accessSigns
        }
    }

    private fun range(p: Poi, mps: Float): Double =
        if (p.kind.camera) (mps * 20.0).coerceIn(250.0, 1000.0) else (mps * 10.0).coerceIn(80.0, 300.0)

    private fun findAhead(fix: Fix, path: List<P>, onRoad: Boolean): List<Upcoming> {
        if (path.size < 2) return emptyList()
        val reach = path.last().at
        val near = map.poisWithin(fix.lat, fix.lon, reach + 60) + userPois.filter { Geo.dist(fix.lat, fix.lon, it.lat, it.lon) < reach + 60 }
        val out = ArrayList<Upcoming>()
        for (p in near) {
            if (!relevant(p)) continue
            // Nút giao rộng nên camera AI lấy dung sai lớn; biển gắn đúng đỉnh đường nên dung sai nhỏ.
            val tol = when {
                p.kind == Kind.AI_CAMERA || p.kind == Kind.RED_LIGHT_CAMERA -> 40.0
                p.kind.camera -> 28.0
                p.kind.code >= 30 -> 18.0
                else -> if (onRoad) 10.0 else 15.0
            }
            val maxR = range(p, fix.speedMps)
            for (i in 0 until path.size - 1) {
                val a = path[i]
                if (a.at > maxR) break
                val b = path[i + 1]
                val pr = Geo.project(p.lat, p.lon, a.lat, a.lon, b.lat, b.lon)
                if (pr.d > tol) continue
                val at = a.at + (b.at - a.at) * pr.t
                if (at > maxR) break
                if (at <= 3 && i == 0 && pr.t == 0.0) continue // đã ở sau lưng
                if (p.dir >= 0 && !directionOk(p, path, i, a, b)) continue
                out += Upcoming(p, at.roundToInt())
                break
            }
        }
        out.sortBy { it.distance }
        // Một biển có thể nằm ở nhiều nguồn: giữ một điểm mỗi loại trong 60 m.
        val res = ArrayList<Upcoming>()
        for (u in out) if (res.none { it.poi.kind == u.poi.kind && abs(it.distance - u.distance) < 60 && it.poi.value == u.poi.value }) res += u
        return res
    }

    /** Biển cấm vào đường (đặt ở đầu đoạn cấm) xét hướng đoạn sau nút; biển cấm rẽ xét hướng đoạn trước nút. */
    private fun directionOk(p: Poi, path: List<P>, i: Int, a: P, b: P): Boolean {
        val d = p.dir.toDouble()
        if (Geo.angle(Geo.bearing(a.lat, a.lon, b.lat, b.lon), d) <= 45) return true
        if (i + 2 < path.size) {
            val c = path[i + 2]
            if (Geo.dist(p.lat, p.lon, b.lat, b.lon) < 5 && Geo.angle(Geo.bearing(b.lat, b.lon, c.lat, c.lon), d) <= 45) return true
        }
        return false
    }

    private fun announceAhead(fix: Fix, ahead: List<Upcoming>, events: MutableList<Event>) {
        seen.values.removeAll { fix.timeMs - it.lastMs > FORGET_MS }
        for (u in ahead) {
            val p = u.poi
            if (p.kind.code >= 30) continue // biển tốc độ, khu dân cư: đã có thông báo đổi giới hạn
            val s = seen.getOrPut(p.key) { Seen(false, false, fix.timeMs) }
            s.lastMs = fix.timeMs
            val nearAt = (fix.speedMps * 6.0).coerceIn(60.0, 200.0)
            if (!s.far) {
                s.far = true
                if (u.distance <= nearAt) s.near = true
                events += Event.Ahead(p, u.distance, false, "${p.describe()}, ${spoken(u.distance)}")
            } else if (!s.near && u.distance <= nearAt) {
                s.near = true
                if (p.kind.camera) events += Event.Ahead(p, u.distance, true, p.kind.label)
            }
        }
    }

    // ---------- 4. Giới hạn tốc độ ----------
    private fun limitEvents(fix: Fix, limit: Limit?, events: MutableList<Event>) {
        val v = limit?.kmh ?: 0
        if (v != candidateLimit) { candidateLimit = v; limitSinceMs = fix.timeMs }
        // Chỉ đọc khi mức mới đứng yên 3 giây và là số theo biển.
        if (v == 0 || v == spokenLimit || fix.timeMs - limitSinceMs < 3000) return
        spokenLimit = v
        if (limit!!.source == LimitSource.SIGNED) events += Event.LimitChanged(limit, "Giới hạn $v")
    }

    private fun overspeed(fix: Fix, kmh: Int, limit: Limit?, ahead: List<Upcoming>, events: MutableList<Event>): Over {
        // Camera tốc độ có ghi mức riêng thì lấy mức thấp hơn.
        val cam = ahead.firstOrNull { it.poi.kind == Kind.SPEED_CAMERA && it.poi.value > 0 }?.poi?.value ?: 0
        val shown = listOf(limit?.kmh ?: 0, cam).filter { it > 0 }.minOrNull() ?: return Over.NONE
        val voice = listOf(limit?.ceiling ?: 0, cam).filter { it > 0 }.min()
        if (kmh <= shown) return Over.NONE
        if (kmh > voice + config.tolerance) {
            // Vượt càng nhiều nhắc càng dày.
            val gap = if (kmh > voice + 10) 8_000L else 15_000L
            if (fix.timeMs - lastOverMs >= gap) {
                lastOverMs = fix.timeMs
                events += Event.Overspeed(voice, "Quá tốc độ, giới hạn $voice")
            }
        }
        return if (kmh > shown + config.tolerance) Over.OVER else Over.SLIGHT
    }

    companion object {
        const val MIN_MOVING = 2f
        private const val MAX_ANGLE = 50.0
        private const val MAX_TURN = 60.0
        private const val PATH_LEN = 1050.0
        private const val FORGET_MS = 90_000L

        fun spoken(d: Int): String = when {
            d >= 950 -> "còn 1 ki lô mét"
            d >= 100 -> "còn ${max(1, (d + 25) / 50) * 50} mét"
            else -> "ngay phía trước"
        }
    }
}
