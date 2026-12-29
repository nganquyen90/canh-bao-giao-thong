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
import vn.canhbao.core.Kind
import vn.canhbao.core.LimitSource
import vn.canhbao.core.Over
import vn.canhbao.core.Poi
import vn.canhbao.core.Pose
import vn.canhbao.core.Road
import vn.canhbao.core.Upcoming
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Vẽ toàn bộ màn hình lái xe. Dùng chung cho điện thoại và bề mặt bản đồ của Android Auto. */
class HudRenderer {
    private class Theme(val bg: Int, val road: Int, val casing: Int, val major: Int, val motorway: Int, val panel: Int, val text: Int, val dim: Int)

    private val light = Theme(0xFFE9EDF0.toInt(), Color.WHITE, 0xFFC4CCD3.toInt(), 0xFFFFE3A3.toInt(), 0xFFF7B267.toInt(), 0xF2FFFFFF.toInt(), 0xFF14202B.toInt(), 0xFF5B6B7A.toInt())
    private val dark = Theme(0xFF10171E.toInt(), 0xFF34424F.toInt(), 0xFF0A0F14.toInt(), 0xFF5A5338.toInt(), 0xFF7A5227.toInt(), 0xF21B2630.toInt(), 0xFFF2F6F9.toInt(), 0xFF9DB0C0.toInt())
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
    private val layers = ArrayList<Layer>()

    /** Các đường cùng loại đang nằm trong màn hình, đã đổi sang điểm ảnh. */
    private class Layer {
        var cls = 0
        var link = false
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
    fun draw(c: Canvas, area: Rect, d: Float, s: DriveState, night: Boolean, message: String? = null, pose: Pose? = null, camera: MapCamera? = null, now: Long = 0L) {
        val t = if (night) dark else light
        c.drawColor(t.bg)
        val a = if (area.isEmpty) Rect(0, 0, c.width, c.height) else area
        val wide = a.width() > a.height()
        // Xe nằm ở 2/3 dưới để nhìn được xa phía trước; màn ngang chừa cột trái cho đồng hồ.
        val cx = if (wide) a.left + a.width() * 0.62f else a.exactCenterX()
        val cy = a.top + a.height() * (if (wide) 0.72f else 0.60f)
        val fix = s.fix
        val p = pose ?: fix?.let { Pose(it.lat, it.lon, s.heading) }
        if (p != null) {
            val scale = camera?.scale(s.speedKmh, now) ?: MapCamera.auto(s.speedKmh)
            map(c, t, d, s, p, scale, cx + (camera?.panX ?: 0f), cy + (camera?.panY ?: 0f))
        }
        speedPanel(c, t, d, a, wide, s)
        banner(c, t, d, a, wide, s, message ?: status(s), p?.travelled ?: 0f)
    }

    private fun status(s: DriveState): String? = when {
        s.fix == null -> "Đang chờ tín hiệu GPS"
        !s.covered -> "Chưa có dữ liệu bản đồ tại đây"
        else -> null
    }

    /** @param scale điểm ảnh trên mét, chưa nhân mật độ. @param cx,cy chỗ vẽ xe. */
    private fun map(c: Canvas, t: Theme, d: Float, s: DriveState, pose: Pose, scale: Float, cx: Float, cy: Float) {
        val sc = s.scene ?: return
        val ppm = scale * d
        val rad = Math.toRadians(pose.heading.toDouble())
        val co = (cos(rad) * ppm).toFloat()
        val si = (sin(rad) * ppm).toFloat()
        val x0 = sc.x(pose.lon)
        val y0 = sc.y(pose.lat)
        fun sx(x: Float, y: Float) = cx + (x - x0) * co - (y - y0) * si
        fun sy(x: Float, y: Float) = cy - (x - x0) * si - (y - y0) * co

        // Chỉ lấy đường chạm vào vòng tròn quanh xe phủ kín màn hình.
        val reach = hypot(max(cx, c.width - cx), max(cy, c.height - cy)) / ppm + 30f
        var used = 0
        var cur: Layer? = null
        for (r in sc.roads) {
            // Thu nhỏ nhiều thì bỏ đường nhỏ cho đỡ rối.
            if (scale < 0.30f && r.cls > Road.TERTIARY || scale < 0.20f && r.cls > Road.SECONDARY) continue
            if (r.maxX < x0 - reach || r.minX > x0 + reach || r.maxY < y0 - reach || r.minY > y0 + reach) continue
            var l = cur
            if (l == null || l.cls != r.cls || l.link != r.link) {
                if (used == layers.size) layers += Layer()
                l = layers[used++]
                l.cls = r.cls; l.link = r.link; l.lineCount = 0; l.dotCount = 0
                cur = l
            }
            var ax = sx(r.x[0], r.y[0])
            var ay = sy(r.x[0], r.y[0])
            for (i in 1 until r.x.size) {
                val bx = sx(r.x[i], r.y[i])
                val by = sy(r.x[i], r.y[i])
                l.line(ax, ay, bx, by)
                ax = bx; ay = by
            }
            for (i in r.joints) l.dot(sx(r.x[i], r.y[i]), sy(r.x[i], r.y[i]))
        }
        val thick = sqrt(scale / 0.95f).coerceIn(0.4f, 1.5f)
        for (pass in 0..1) for (n in 0 until used) {
            val l = layers[n]
            val base = when (l.cls) { Road.MOTORWAY -> 11f; Road.TRUNK -> 10f; Road.PRIMARY -> 9f; Road.SECONDARY -> 7.5f; Road.TERTIARY -> 6f; else -> 4.5f }
            val w = d * base * thick * (if (l.link) 0.7f else 1f) + (if (pass == 0) 2.5f * d else 0f)
            val color = if (pass == 0) t.casing else when (l.cls) { Road.MOTORWAY -> t.motorway; Road.TRUNK, Road.PRIMARY -> t.major; else -> t.road }
            seg.strokeWidth = w; seg.color = color
            c.drawLines(l.lines, 0, l.lineCount, seg)
            dot.strokeWidth = w; dot.color = color
            c.drawPoints(l.dots, 0, l.dotCount, dot)
        }
        // Tuyến phía trước, bắt đầu từ chỗ xe đang vẽ.
        if (s.path.size > 1) {
            path.rewind()
            path.moveTo(cx, cy)
            for (i in max(1, pose.next) until s.path.size) { val p = s.path[i]; val x = sc.x(p.lon); val y = sc.y(p.lat); path.lineTo(sx(x, y), sy(x, y)) }
            line.color = blue; line.alpha = 150; line.strokeWidth = 4f * d
            c.drawPath(path, line)
            line.alpha = 255
        }
        // Biển sắp gặp vẽ rõ, còn lại chỉ vẽ camera để màn hình không rối.
        val far = 9f * d * thick
        for (p in sc.cameras) {
            if (s.upcoming.any { it.poi.key == p.key }) continue
            val x = sc.x(p.lon)
            val y = sc.y(p.lat)
            val px = sx(x, y)
            val py = sy(x, y)
            if (px > -far && py > -far && px < c.width + far && py < c.height + far) camera(c, p, px, py, far, 150)
        }
        for (u in s.upcoming) { val x = sc.x(u.poi.lon); val y = sc.y(u.poi.lat); sign(c, d, u.poi, sx(x, y), sy(x, y), 15f * d) }

        // Xe.
        path.rewind()
        path.moveTo(cx, cy - 15f * d); path.lineTo(cx + 11f * d, cy + 12f * d); path.lineTo(cx, cy + 6f * d); path.lineTo(cx - 11f * d, cy + 12f * d); path.close()
        fill.color = Color.WHITE; fill.style = Paint.Style.FILL
        c.drawCircle(cx, cy, 20f * d, fill)
        fill.color = blue
        c.drawPath(path, fill)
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
}
