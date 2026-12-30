package vn.canhbao.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import vn.canhbao.core.DriveState
import vn.canhbao.core.EngineConfig
import vn.canhbao.core.Geo
import vn.canhbao.core.Kind
import vn.canhbao.core.LimitSource
import vn.canhbao.core.MapTiles
import vn.canhbao.core.Over
import vn.canhbao.core.Poi
import vn.canhbao.core.Pose
import vn.canhbao.core.Road
import vn.canhbao.core.Upcoming
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Vẽ toàn bộ màn hình lái xe. Dùng chung cho điện thoại và bề mặt bản đồ của Android Auto. */
class HudRenderer(private val tiles: MapTiles) {
    var config = EngineConfig()
    var userCameras: List<Poi> = emptyList()
    /** Chỗ vẽ xe trên màn hình khi bản đồ đi theo xe. */
    var anchorX = 0f
        private set
    var anchorY = 0f
        private set

    private class Theme(val bg: Int, val road: Int, val casing: Int, val major: Int, val motorway: Int, val panel: Int, val text: Int, val dim: Int, val small: Int)

    private val light = Theme(0xFFE9EDF0.toInt(), Color.WHITE, 0xFFC4CCD3.toInt(), 0xFFFFE3A3.toInt(), 0xFFF7B267.toInt(), 0xF2FFFFFF.toInt(), 0xFF14202B.toInt(), 0xFF5B6B7A.toInt(), 0xFFD0D8DE.toInt())
    private val dark = Theme(0xFF10171E.toInt(), 0xFF34424F.toInt(), 0xFF0A0F14.toInt(), 0xFF5A5338.toInt(), 0xFF7A5227.toInt(), 0xF21B2630.toInt(), 0xFFF2F6F9.toInt(), 0xFF9DB0C0.toInt(), 0xFF25313C.toInt())
    private val red = 0xFFD7261E.toInt()
    private val amber = 0xFFE58A00.toInt()
    private val blue = 0xFF1769D2.toInt()

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val path = Path()
    // Đường vẽ bằng đoạn thẳng và chấm tròn ở chỗ gập: nhẹ hơn nhiều so với nét liền có bo góc.
    private val seg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    // Mỗi loại đường một lớp, đường nhỏ vẽ trước để đường lớn nằm trên.
    private val layers = Array(CLASSES * 2) { Layer(it / 2, it % 2 == 0) }
    /** Đường nhỏ chỉ để nhìn, nằm dưới cùng. */
    private val small = Layer(CLASSES, false)

    /** Các đường cùng loại đang nằm trong màn hình, đã đổi sang điểm ảnh. */
    private class Layer(val cls: Int, val link: Boolean) {
        var lines = FloatArray(1024)
        var lineCount = 0
        var dots = FloatArray(512)
        var dotCount = 0
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (lineCount + 4 > lines.size) lines = lines.copyOf(lines.size * 2)
            lines[lineCount++] = x1; lines[lineCount++] = y1; lines[lineCount++] = x2; lines[lineCount++] = y2
        }
        fun dot(x: Float, y: Float) {
            if (dotCount + 2 > dots.size) dots = dots.copyOf(dots.size * 2)
            dots[dotCount++] = x; dots[dotCount++] = y
        }
    }
    private val box = RectF()

    /**
     * @param area vùng không bị nút của xe che. @param d mật độ điểm ảnh.
     * @param pose vị trí xe tại khung hình này, bỏ trống thì vẽ đúng chỗ định vị gần nhất.
     */
    fun draw(c: Canvas, area: Rect, d: Float, s: DriveState, night: Boolean, message: String? = null, pose: Pose? = null, camera: MapCamera = MapCamera(), now: Long = 0L) {
        val t = if (night) dark else light
        c.drawColor(t.bg)
        val a = if (area.isEmpty) Rect(0, 0, c.width, c.height) else area
        val wide = a.width() > a.height()
        // Xe nằm ở 2/3 dưới để nhìn được xa phía trước; màn ngang chừa cột trái cho đồng hồ.
        val cx = if (wide) a.left + a.width() * 0.62f else a.exactCenterX()
        val cy = a.top + a.height() * (if (wide) 0.72f else 0.60f)
        val fix = s.fix
        val p = pose ?: fix?.let { Pose(it.lat, it.lon, s.heading, course = s.heading) }
        anchorX = cx
        anchorY = cy
        camera.frame(p, s.speedKmh, d, now)
        // Mất GPS vẫn giữ bản đồ đang xem.
        if (!camera.lat.isNaN()) map(c, t, d, s, p, camera, cx, cy)
        speedPanel(c, t, d, a, wide, s)
        banner(c, t, d, a, wide, s, message ?: status(s), p?.travelled ?: 0f)
    }

    private fun status(s: DriveState): String? = when {
        s.fix == null -> "Đang chờ tín hiệu GPS"
        !s.covered -> "Chưa có dữ liệu bản đồ tại đây"
        else -> null
    }

    /** @param pose null khi chưa có GPS: vẫn vẽ bản đồ, không vẽ xe. @param cx,cy chỗ vẽ điểm camera đang nhìn. */
    private fun map(c: Canvas, t: Theme, d: Float, s: DriveState, pose: Pose?, cam: MapCamera, cx: Float, cy: Float) {
        val scale = cam.scale
        val ppm = scale * d
        val rad = Math.toRadians(cam.bearing)
        val co = (cos(rad) * ppm).toFloat()
        val si = (sin(rad) * ppm).toFloat()
        val kLon = Geo.mLon(cam.lat)
        // Đông, bắc tính bằng mét so với điểm đang nhìn.
        fun east(lon: Double) = ((lon - cam.lon) * kLon).toFloat()
        fun north(lat: Double) = ((lat - cam.lat) * Geo.M_LAT).toFloat()
        fun sx(e: Float, n: Float) = cx + e * co - n * si
        fun sy(e: Float, n: Float) = cy - e * si - n * co

        // Chỉ lấy đường chạm vào vòng tròn phủ kín màn hình.
        val reach = hypot(max(cx, c.width - cx), max(cy, c.height - cy)) / ppm + 30f
        // Thu nhỏ nhiều thì bỏ đường nhỏ cho đỡ rối.
        val smallest = when { scale < 0.05f -> Road.PRIMARY; scale < 0.20f -> Road.SECONDARY; scale < 0.30f -> Road.TERTIARY; else -> CLASSES - 1 }
        val dots = scale >= 0.10f
        val edge = 8f * d // nét vẽ còn lấn vào màn hình dù đường nằm ngoài
        for (l in layers) { l.lineCount = 0; l.dotCount = 0 }
        val near = tiles.around(cam.lat, cam.lon, reach * 1.15 + 300)
        val shrink = (kLon / Geo.M_LAT).toFloat() // xem SceneRoad
        for (tile in near) {
            val e0 = east(tile.lon0)
            val n0 = north(tile.lat0)
            for (r in tile.roads) {
                if (r.cls > smallest || r.link && scale < 0.05f) continue
                if (e0 + r.maxX * shrink < -reach || e0 + r.minX * shrink > reach || n0 + r.maxY < -reach || n0 + r.minY > reach) continue
                val l = layers[min(r.cls, CLASSES - 1) * 2 + (if (r.link) 0 else 1)]
                val last = r.x.size - 1
                var e = e0 + r.x[0] * shrink
                var n = n0 + r.y[0]
                var ax = sx(e, n)
                var ay = sy(e, n)
                for (i in 1..last) {
                    e = e0 + r.x[i] * shrink
                    n = n0 + r.y[i]
                    val bx = sx(e, n)
                    val by = sy(e, n)
                    // Hai đỉnh sát nhau dưới 2 điểm ảnh thì gộp lại, nhìn không khác mà nhẹ hơn nhiều khi thu nhỏ.
                    if (i < last && abs(bx - ax) < 2f && abs(by - ay) < 2f) continue
                    l.line(ax, ay, bx, by)
                    ax = bx; ay = by
                }
                if (dots) for (i in r.joints) { e = e0 + r.x[i] * shrink; n = n0 + r.y[i]; l.dot(sx(e, n), sy(e, n)) }
            }
        }
        val thick = sqrt(scale / 0.95f).coerceIn(0.2f, 1.5f)
        // Đường nhỏ: một nét mờ, chỉ hiện khi phóng gần.
        if (scale >= SMALL_FROM) {
            small.lineCount = 0
            for (tile in tiles.smallAround(cam.lat, cam.lon, reach * 1.15 + 300)) {
                val e0 = east(tile.lon0)
                val n0 = north(tile.lat0)
                for (k in tile.cells) {
                    if (e0 + k.maxX * shrink < -reach || e0 + k.minX * shrink > reach || n0 + k.maxY < -reach || n0 + k.minY > reach) continue
                    var i = 0
                    for (end in k.ends) {
                        var e = e0 + k.pts[i] * shrink
                        var n = n0 + k.pts[i + 1]
                        var ax = sx(e, n)
                        var ay = sy(e, n)
                        i += 2
                        while (i < end) {
                            e = e0 + k.pts[i] * shrink
                            n = n0 + k.pts[i + 1]
                            i += 2
                            val bx = sx(e, n)
                            val by = sy(e, n)
                            if (i < end && abs(bx - ax) < 2f && abs(by - ay) < 2f) continue
                            if (max(ax, bx) > -edge && min(ax, bx) < c.width + edge && max(ay, by) > -edge && min(ay, by) < c.height + edge) small.line(ax, ay, bx, by)
                            ax = bx; ay = by
                        }
                    }
                }
            }
            seg.color = t.small; seg.strokeWidth = 3.2f * d * thick
            seg.strokeCap = if (scale >= 0.6f) Paint.Cap.ROUND else Paint.Cap.BUTT
            c.drawLines(small.lines, 0, small.lineCount, seg)
            seg.strokeCap = Paint.Cap.BUTT
        }
        val casing = 2.5f * d * min(1f, thick / 0.4f)
        for (pass in 0..1) for (n in layers.indices.reversed()) {
            val l = layers[n]
            if (l.lineCount == 0) continue
            val base = when (l.cls) { Road.MOTORWAY -> 11f; Road.TRUNK -> 10f; Road.PRIMARY -> 9f; Road.SECONDARY -> 7.5f; Road.TERTIARY -> 6f; else -> 4.5f }
            val w = d * base * thick * (if (l.link) 0.7f else 1f) + (if (pass == 0) casing else 0f)
            val color = if (pass == 0) t.casing else when (l.cls) { Road.MOTORWAY -> t.motorway; Road.TRUNK, Road.PRIMARY -> t.major; else -> t.road }
            seg.strokeWidth = w; seg.color = color
            c.drawLines(l.lines, 0, l.lineCount, seg)
            dot.strokeWidth = w; dot.color = color
            c.drawPoints(l.dots, 0, l.dotCount, dot)
        }
        val carX = if (pose == null) 0f else sx(east(pose.lon), north(pose.lat))
        val carY = if (pose == null) 0f else sy(east(pose.lon), north(pose.lat))
        // Tuyến phía trước, bắt đầu từ chỗ xe đang vẽ.
        if (pose != null && s.path.size > 1) {
            path.rewind()
            path.moveTo(carX, carY)
            for (i in max(1, pose.next) until s.path.size) { val e = east(s.path[i].lon); val n = north(s.path[i].lat); path.lineTo(sx(e, n), sy(e, n)) }
            line.color = blue; line.alpha = 150; line.strokeWidth = 4f * d * thick.coerceIn(0.5f, 1f)
            c.drawPath(path, line)
            line.alpha = 255
        }
        // Biển sắp gặp vẽ rõ, còn lại chỉ vẽ camera để màn hình không rối.
        val mini = 9f * d * max(0.3f, thick)
        fun mark(p: Poi) {
            if (!config.showsCamera(p) || s.upcoming.any { it.poi.key == p.key }) return
            val e = east(p.lon)
            val n = north(p.lat)
            val x = sx(e, n)
            val y = sy(e, n)
            if (x > -mini && y > -mini && x < c.width + mini && y < c.height + mini) camera(c, p, x, y, mini, 150)
        }
        for (tile in near) for (p in tile.cameras) mark(p)
        for (p in userCameras) mark(p)
        for (u in s.upcoming) { val e = east(u.poi.lon); val n = north(u.poi.lat); sign(c, d, u.poi, sx(e, n), sy(e, n), 15f * d) }

        // Xe: mũi tên xoay theo hướng xe, bản đồ đứng yên.
        if (pose == null) return
        fill.color = Color.WHITE; fill.style = Paint.Style.FILL
        c.drawCircle(carX, carY, 20f * d, fill)
        path.rewind()
        path.moveTo(0f, -15f * d); path.lineTo(11f * d, 12f * d); path.lineTo(0f, 6f * d); path.lineTo(-11f * d, 12f * d); path.close()
        fill.color = blue
        c.save()
        c.translate(carX, carY)
        c.rotate((pose.heading - cam.bearing).toFloat())
        c.drawPath(path, fill)
        c.restore()
    }

    private fun speedPanel(c: Canvas, t: Theme, d: Float, a: Rect, wide: Boolean, s: DriveState) {
        val m = 12f * d
        val h = if (wide) min(a.height() * 0.46f, 190f * d) else 132f * d
        val w = if (wide) min(a.width() * 0.34f, 300f * d) else a.width() - 2 * m
        box.set(a.left + m, a.bottom - m - h, a.left + m + w, a.bottom - m)
        fill.color = if (s.over == Over.OVER) red else t.panel
        c.drawRoundRect(box, 18f * d, 18f * d, fill)
        val fg = if (s.over == Over.OVER) Color.WHITE else t.text
        val dim = if (s.over == Over.OVER) Color.WHITE else t.dim

        val roadH = 26f * d
        val top = box.top + 8f * d
        val mid = (top + box.bottom - roadH) / 2
        // Tốc độ hiện tại.
        val size = min(h * 0.52f, w * 0.34f)
        txt.typeface = bold; txt.textSize = size; txt.textAlign = Paint.Align.CENTER
        txt.color = if (s.over == Over.SLIGHT) amber else fg
        val sx = box.left + w * 0.30f
        c.drawText(if (s.fix == null) "--" else "${s.speedKmh}", sx, mid + size * 0.28f, txt)
        txt.typeface = Typeface.DEFAULT; txt.textSize = 13f * d; txt.color = dim
        c.drawText("km/h", sx, mid + size * 0.28f + 17f * d, txt)
        // Giới hạn.
        val r = min(h * 0.30f, w * 0.17f)
        val lx = box.left + w * 0.74f
        limitSign(c, d, s.limit?.kmh ?: 0, lx, mid - 5f * d, r)
        if (s.limit != null) {
            txt.textAlign = Paint.Align.CENTER; txt.typeface = Typeface.DEFAULT; txt.textSize = 12f * d; txt.color = dim
            c.drawText(if (s.limit.source == LimitSource.SIGNED) "theo biển" else "ước lượng", lx, mid - 5f * d + r + 15f * d, txt)
        }
        // Tên đường.
        txt.textAlign = Paint.Align.LEFT; txt.textSize = 15f * d; txt.color = fg; txt.typeface = bold
        val name = s.road?.title?.ifEmpty { "Đường không tên" } ?: if (s.fix == null) "" else "Đường nhỏ, chú ý biển báo"
        c.drawText(TextUtils.ellipsize(name, txt, w - 28f * d, TextUtils.TruncateAt.END).toString(), box.left + 14f * d, box.bottom - 11f * d, txt)
    }

    private fun banner(c: Canvas, t: Theme, d: Float, a: Rect, wide: Boolean, s: DriveState, message: String?, travelled: Float) {
        val m = 12f * d
        val w = if (wide) min(a.width() * 0.34f, 300f * d) else a.width() - 2 * m
        var y = a.top + m
        if (message != null) {
            box.set(a.left + m, y, a.left + m + w, y + 44f * d)
            fill.color = t.panel
            c.drawRoundRect(box, 14f * d, 14f * d, fill)
            txt.typeface = bold; txt.textAlign = Paint.Align.LEFT; txt.textSize = 15f * d; txt.color = t.text
            c.drawText(TextUtils.ellipsize(message, txt, w - 28f * d, TextUtils.TruncateAt.END).toString(), box.left + 14f * d, box.centerY() + 5f * d, txt)
            y = box.bottom + 8f * d
        }
        val rowH = 64f * d
        val room = if (wide) a.bottom - m - min(a.height() * 0.46f, 190f * d) - 8f * d else a.top + a.height() * 0.45f
        for (u in order(s.upcoming)) {
            if (y + rowH > room) break
            row(c, t, d, u, u.distance - travelled.toInt(), a.left + m, y, w, rowH)
            y += rowH + 8f * d
        }
    }

    /** Camera lên đầu, rồi tới biển gần hơn. */
    private fun order(l: List<Upcoming>) = l.sortedWith(compareByDescending<Upcoming> { it.poi.kind.camera }.thenBy { it.distance })

    private fun row(c: Canvas, t: Theme, d: Float, u: Upcoming, distance: Int, x: Float, y: Float, w: Float, h: Float) {
        box.set(x, y, x + w, y + h)
        fill.color = t.panel
        c.drawRoundRect(box, 14f * d, 14f * d, fill)
        val r = h * 0.34f
        sign(c, d, u.poi, x + r + 12f * d, y + h / 2, r)
        val tx = x + 2 * r + 24f * d
        val room = w - 2 * r - 36f * d
        txt.textAlign = Paint.Align.LEFT; txt.typeface = bold; txt.textSize = 20f * d; txt.color = if (u.poi.kind.camera) red else t.text
        c.drawText("${max(0, distance / 10 * 10)} m", tx, y + h * 0.42f, txt)
        txt.typeface = Typeface.DEFAULT; txt.textSize = 14f * d; txt.color = t.text
        val note = if (u.poi.kind.camera || u.poi.label.isEmpty()) u.poi.describe() else "${u.poi.describe()}, ${u.poi.label}"
        c.drawText(TextUtils.ellipsize(note, txt, room, TextUtils.TruncateAt.END).toString(), tx, y + h * 0.76f, txt)
    }

    private fun limitSign(c: Canvas, d: Float, v: Int, x: Float, y: Float, r: Float) {
        fill.color = Color.WHITE
        c.drawCircle(x, y, r, fill)
        line.color = if (v > 0) red else 0xFF9AA7B2.toInt(); line.strokeWidth = r * 0.2f
        c.drawCircle(x, y, r * 0.9f, line)
        txt.typeface = bold; txt.textAlign = Paint.Align.CENTER; txt.color = 0xFF111111.toInt()
        txt.textSize = r * (if (v >= 100) 0.78f else 0.98f)
        c.drawText(if (v > 0) "$v" else "?", x, y + txt.textSize * 0.35f, txt)
    }

    /** Biển cảnh báo vẽ bằng nét, theo hình dạng của QCVN 41: vành đỏ là cấm, nền xanh là hiệu lệnh. */
    private fun sign(c: Canvas, d: Float, p: Poi, x: Float, y: Float, r: Float) {
        when (p.kind) {
            Kind.SPEED_CAMERA, Kind.RED_LIGHT_CAMERA, Kind.TRAFFIC_CAMERA, Kind.AI_CAMERA -> camera(c, p, x, y, r, 255)
            Kind.MAXSPEED_SIGN -> limitSign(c, d, p.value, x, y, r)
            Kind.ONLY_LEFT, Kind.ONLY_RIGHT, Kind.ONLY_STRAIGHT -> {
                fill.color = blue; c.drawCircle(x, y, r, fill)
                arrow(c, x, y, r, Color.WHITE, when (p.kind) { Kind.ONLY_LEFT -> Turn.LEFT; Kind.ONLY_RIGHT -> Turn.RIGHT; else -> Turn.STRAIGHT })
            }
            Kind.URBAN_START, Kind.URBAN_END -> {
                fill.color = blue; box.set(x - r, y - r * 0.7f, x + r, y + r * 0.7f); c.drawRoundRect(box, r * 0.15f, r * 0.15f, fill)
                label(c, "KDC", x, y, r * 0.75f, Color.WHITE)
                if (p.kind == Kind.URBAN_END) { line.color = red; line.strokeWidth = r * 0.14f; c.drawLine(x - r * 0.9f, y + r * 0.6f, x + r * 0.9f, y - r * 0.6f, line) }
            }
            Kind.NO_ENTRY -> { ring(c, x, y, r) }
            Kind.NO_STOPPING -> {
                fill.color = blue; c.drawCircle(x, y, r, fill); line.color = red; line.strokeWidth = r * 0.18f
                c.drawCircle(x, y, r * 0.9f, line); val k = r * 0.62f; c.drawLine(x - k, y - k, x + k, y + k, line); c.drawLine(x + k, y - k, x - k, y + k, line)
            }
            Kind.MAX_WEIGHT -> { ring(c, x, y, r); label(c, "${num(p.value)}t", x, y, r * 0.75f, 0xFF111111.toInt()) }
            Kind.MAX_HEIGHT -> { ring(c, x, y, r); label(c, "${num(p.value)}m", x, y, r * 0.68f, 0xFF111111.toInt()) }
            else -> {
                ring(c, x, y, r)
                when (p.kind) {
                    Kind.NO_LEFT -> arrow(c, x, y, r * 0.85f, 0xFF111111.toInt(), Turn.LEFT)
                    Kind.NO_RIGHT -> arrow(c, x, y, r * 0.85f, 0xFF111111.toInt(), Turn.RIGHT)
                    Kind.NO_STRAIGHT -> arrow(c, x, y, r * 0.85f, 0xFF111111.toInt(), Turn.STRAIGHT)
                    Kind.NO_UTURN -> arrow(c, x, y, r * 0.85f, 0xFF111111.toInt(), Turn.UTURN)
                    Kind.NO_CAR -> car(c, x, y, r * 0.5f, false)
                    Kind.NO_TRUCK -> car(c, x, y, r * 0.5f, true)
                    Kind.NO_OVERTAKING -> { car(c, x - r * 0.32f, y, r * 0.3f, false, red); car(c, x + r * 0.32f, y, r * 0.3f, false) }
                    else -> {}
                }
                line.color = red; line.strokeWidth = r * 0.14f
                c.drawLine(x - r * 0.62f, y - r * 0.62f, x + r * 0.62f, y + r * 0.62f, line)
            }
        }
    }

    private enum class Turn { LEFT, RIGHT, STRAIGHT, UTURN }

    private fun ring(c: Canvas, x: Float, y: Float, r: Float) {
        fill.color = Color.WHITE; c.drawCircle(x, y, r, fill)
        line.color = red; line.strokeWidth = r * 0.18f; c.drawCircle(x, y, r * 0.91f, line)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
        txt.typeface = bold; txt.textAlign = Paint.Align.CENTER; txt.textSize = size; txt.color = color
        c.drawText(s, x, y + size * 0.35f, txt)
    }

    private fun arrow(c: Canvas, x: Float, y: Float, r: Float, color: Int, t: Turn) {
        line.color = color; line.strokeWidth = r * 0.17f
        val k = r * 0.5f
        val h = r * 0.24f
        path.rewind()
        when (t) {
            Turn.STRAIGHT -> { path.moveTo(x, y + k); path.lineTo(x, y - k); path.moveTo(x - h, y - k + h); path.lineTo(x, y - k); path.lineTo(x + h, y - k + h) }
            Turn.UTURN -> {
                path.moveTo(x + k * 0.6f, y + k); path.lineTo(x + k * 0.6f, y - k * 0.2f)
                box.set(x - k * 0.6f, y - k * 0.8f, x + k * 0.6f, y + k * 0.4f); path.arcTo(box, 0f, -180f)
                path.lineTo(x - k * 0.6f, y + k * 0.5f); path.moveTo(x - k * 0.6f - h, y + k * 0.5f - h); path.lineTo(x - k * 0.6f, y + k * 0.5f); path.lineTo(x - k * 0.6f + h, y + k * 0.5f - h)
            }
            else -> {
                val s = if (t == Turn.LEFT) -1 else 1
                path.moveTo(x - s * k * 0.5f, y + k); path.lineTo(x - s * k * 0.5f, y - k * 0.3f); path.lineTo(x + s * k, y - k * 0.3f)
                path.moveTo(x + s * (k - h), y - k * 0.3f - h); path.lineTo(x + s * k, y - k * 0.3f); path.lineTo(x + s * (k - h), y - k * 0.3f + h)
            }
        }
        c.drawPath(path, line)
    }

    private fun car(c: Canvas, x: Float, y: Float, k: Float, truck: Boolean, color: Int = 0xFF111111.toInt()) {
        fill.color = color
        if (truck) {
            c.drawRect(x - k, y - k * 0.6f, x + k * 0.35f, y + k * 0.4f, fill); c.drawRect(x + k * 0.45f, y - k * 0.2f, x + k, y + k * 0.4f, fill)
        } else {
            c.drawRect(x - k * 0.55f, y - k * 0.6f, x + k * 0.55f, y, fill); c.drawRect(x - k, y - k * 0.05f, x + k, y + k * 0.4f, fill)
        }
        c.drawCircle(x - k * 0.55f, y + k * 0.5f, k * 0.22f, fill); c.drawCircle(x + k * 0.55f, y + k * 0.5f, k * 0.22f, fill)
    }

    private fun camera(c: Canvas, p: Poi, x: Float, y: Float, r: Float, alpha: Int) {
        fill.color = if (p.planned) amber else red
        fill.alpha = alpha
        c.drawCircle(x, y, r, fill)
        fill.color = Color.WHITE
        fill.alpha = alpha
        box.set(x - r * 0.55f, y - r * 0.32f, x + r * 0.2f, y + r * 0.32f); c.drawRoundRect(box, r * 0.1f, r * 0.1f, fill)
        path.rewind(); path.moveTo(x + r * 0.25f, y); path.lineTo(x + r * 0.6f, y - r * 0.3f); path.lineTo(x + r * 0.6f, y + r * 0.3f); path.close(); c.drawPath(path, fill)
    }

    private fun num(v: Int) = if (v % 10 == 0) "${v / 10}" else "${v / 10},${v % 10}"

    companion object {
        private const val CLASSES = 8
        /** Cùng mức phóng mà các đường không phải trục chính bắt đầu hiện. */
        private const val SMALL_FROM = 0.30f
        /** Luồng nền nạp ô bản đồ, dùng chung cho điện thoại và màn hình xe. */
        val loader: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "map").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 } }
    }
}
