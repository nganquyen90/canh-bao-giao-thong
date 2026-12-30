package vn.canhbao

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import vn.canhbao.core.DriveState
import vn.canhbao.core.Kind
import vn.canhbao.core.Vehicle
import vn.canhbao.data.DataStore
import vn.canhbao.data.Prefs
import vn.canhbao.data.UpdateWorker
import vn.canhbao.data.UserPoints
import vn.canhbao.drive.DriveHub
import vn.canhbao.drive.DriveService
import vn.canhbao.ui.MapView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity(), DriveHub.Listener {
    private lateinit var map: MapView
    private lateinit var mapButtons: LinearLayout
    private lateinit var recenter: Button
    private lateinit var direction: Button
    private lateinit var toggle: Button
    private lateinit var prefs: Prefs
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Bản đồ chạy liên tục: 60 khung mỗi giây là đủ mượt, màn 120 Hz chỉ tốn thêm pin.
        window.attributes = window.attributes.apply { preferredRefreshRate = 60f }
        map = MapView(this) { recenter.visibility = if (map.camera.moved) View.VISIBLE else View.GONE }
        recenter = mapButton("Về xe", "Đưa bản đồ về vị trí xe") { map.recenter() }.apply { visibility = View.GONE; textSize = 13f }
        direction = mapButton("", "Đổi cách xoay bản đồ") { prefs.northUp = !prefs.northUp; applyDirection(); toast(if (prefs.northUp) "Bản đồ đứng yên, hướng bắc ở trên" else "Bản đồ xoay theo hướng xe chạy") }.apply { textSize = 13f }
        applyDirection()
        mapButtons = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            addView(recenter, buttonSize(72)) // ẩn hiện, nên nằm trên cùng cho các nút khác đứng yên
            addView(direction, buttonSize(72))
            addView(mapButton("+", "Phóng to bản đồ") { map.zoom(1.5f) }, buttonSize(48))
            addView(mapButton("−", "Thu nhỏ bản đồ") { map.zoom(1 / 1.5f) }, buttonSize(48))
        }
        val screen = FrameLayout(this).apply {
            addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(mapButtons, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM))
        }
        placeMapButtons(resources.configuration)
        toggle = button("Bắt đầu") { if (DriveService.running) stopDriving() else startDriving() }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(px(8), px(6), px(8), px(6))
            addView(toggle, weight())
            addView(button("Báo điểm") { reportDialog() }, weight())
            addView(button("Cài đặt") { settingsDialog() }, weight())
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(screen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar)
            // Android 15 vẽ tràn viền: chừa thanh trạng thái và thanh điều hướng.
            setOnApplyWindowInsetsListener { v, i ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(s.left, s.top, s.right, s.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
                }
                i
            }
        }
        setContentView(root)
        UpdateWorker.schedule(this)
        thread { DataStore.open(applicationContext) }
        if (!prefs.acceptedNotice) notice() else startDriving()
    }

    override fun onStart() { super.onStart(); DriveService.phoneScreenVisible = true; DriveHub.addListener(this); DriveHub.viewer("phone", true) }
    override fun onStop() { DriveService.phoneScreenVisible = false; DriveHub.viewer("phone", false); DriveHub.removeListener(this); super.onStop() }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); placeMapButtons(c) }

    /** Màn dọc có ô tốc độ chạy ngang phía dưới, màn ngang thì ô đó nằm bên trái. */
    private fun placeMapButtons(c: Configuration) {
        val p = mapButtons.layoutParams as FrameLayout.LayoutParams
        p.setMargins(0, 0, px(12), px(if (c.orientation == Configuration.ORIENTATION_LANDSCAPE) 12 else 156))
        mapButtons.layoutParams = p
    }

    override fun onState(state: DriveState) {
        map.show(state, !DriveHub.running)
        toggle.text = if (DriveService.running) "Dừng" else "Bắt đầu"
    }

    override fun onHeading() = map.invalidate()

    private fun applyDirection() {
        direction.text = if (prefs.northUp) "Bắc" else "Theo xe"
        map.northUp(prefs.northUp)
    }

    private fun notice() {
        AlertDialog.Builder(this).setTitle("Trước khi dùng").setCancelable(false)
            .setMessage(
                "App nhắc theo dữ liệu bản đồ mở và danh sách camera đã công bố. Dữ liệu không đầy đủ: nhiều camera và biển báo chưa có, " +
                    "mức ghi \"ước lượng\" là app suy ra từ loại đường.\n\nBiển báo và hiệu lệnh ngoài đường luôn đúng hơn app. " +
                    "Hãy thao tác khi xe đã dừng.",
            )
            .setPositiveButton("Đã hiểu") { _, _ -> prefs.acceptedNotice = true; startDriving() }.show()
    }

    // ---------- Chạy / dừng ----------
    private fun startDriving() {
        if (!DriveHub.hasPermission(this)) {
            val need = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions(need.toTypedArray(), 1)
            return
        }
        if (!DriveService.start(this)) toast("Máy không cho chạy nền, hãy mở lại app")
    }

    private fun stopDriving() { DriveService.stop(this) }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        val i = p.indexOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (i >= 0 && r[i] == PackageManager.PERMISSION_GRANTED) startDriving()
        else toast("Cần quyền vị trí chính xác. Bật trong Cài đặt của máy, mục quyền của app.")
    }

    // ---------- Báo điểm ----------
    private fun reportDialog() {
        val kinds = listOf(Kind.SPEED_CAMERA, Kind.RED_LIGHT_CAMERA, Kind.TRAFFIC_CAMERA, Kind.NO_LEFT, Kind.NO_RIGHT, Kind.NO_UTURN, Kind.NO_CAR, Kind.NO_STOPPING)
        AlertDialog.Builder(this).setTitle("Lưu điểm tại vị trí xe")
            .setItems(kinds.map { it.label }.toTypedArray()) { _, i ->
                val r = DriveHub.report(kinds[i])
                toast(if (r != null) "Đã lưu: $r" else "Chưa có GPS, chưa lưu được")
            }
            .setNeutralButton("Xoá điểm vừa lưu") { _, _ -> toast(if (DriveHub.undoReport()) "Đã xoá" else "Không có điểm nào để xoá") }
            .setNegativeButton("Đóng", null).show()
    }

    // ---------- Cài đặt ----------
    private fun settingsDialog() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(8), px(20), px(8)) }
        fun title(s: String) = col.addView(TextView(this).apply { text = s; textSize = 14f; alpha = 0.7f; setPadding(0, px(14), 0, px(2)) })
        fun check(s: String, get: () -> Boolean, set: (Boolean) -> Unit) = col.addView(CheckBox(this).apply {
            text = s; textSize = 16f; isChecked = get(); minHeight = px(48)
            setOnCheckedChangeListener { _, v -> set(v); DriveHub.refreshSettings() }
        })
        fun action(s: String, f: (Button) -> Unit): Button { val b = Button(this).apply { text = s; isAllCaps = false }; b.setOnClickListener { f(b) }; col.addView(b); return b }

        title("Loại xe, dùng để tính tốc độ khi đường chưa có dữ liệu biển")
        action(prefs.vehicle.label) { btn ->
            val all = Vehicle.entries
            AlertDialog.Builder(this).setTitle("Loại xe").setSingleChoiceItems(all.map { it.label }.toTypedArray(), prefs.vehicle.ordinal) { d, i ->
                prefs.vehicle = all[i]; btn.text = all[i].label; DriveHub.refreshSettings(); d.dismiss()
            }.show()
        }
        title("Nhắc khi vượt quá giới hạn")
        action("Trên ${prefs.tolerance} km/h") { btn ->
            val opts = intArrayOf(0, 3, 5)
            AlertDialog.Builder(this).setTitle("Nhắc khi vượt quá").setItems(opts.map { "Trên $it km/h" }.toTypedArray()) { _, i ->
                prefs.tolerance = opts[i]; btn.text = "Trên ${opts[i]} km/h"; DriveHub.refreshSettings()
            }.show()
        }
        title("Cảnh báo")
        check("Giọng nói", { prefs.voice }) { prefs.voice = it }
        check("Đọc cả biển cấm rẽ, cấm quay đầu", { prefs.voiceTurns }) { prefs.voiceTurns = it }
        check("Camera phạt nguội", { prefs.cameras }) { prefs.cameras = it }
        check("Gồm camera trong danh sách dự kiến lắp", { prefs.plannedCameras }) { prefs.plannedCameras = it }
        check("Biển cấm rẽ, cấm quay đầu", { prefs.turnSigns }) { prefs.turnSigns = it }
        check("Biển cấm xe, tải trọng, chiều cao", { prefs.accessSigns }) { prefs.accessSigns = it }

        title("Dữ liệu bản đồ")
        val info = TextView(this).apply { text = dataInfo(); textSize = 14f }
        col.addView(info)
        check("Chỉ tự tải khi có Wi-Fi", { prefs.wifiOnly }) { prefs.wifiOnly = it; UpdateWorker.schedule(this) }
        action("Cập nhật ngay") { btn ->
            btn.isEnabled = false; btn.text = "Đang kiểm tra"
            thread {
                val r = DataStore.update(applicationContext)
                if (r !is DataStore.Result.Failed) prefs.lastCheck = System.currentTimeMillis()
                runOnUiThread {
                    btn.isEnabled = true; btn.text = "Cập nhật ngay"; info.text = dataInfo()
                    toast(when (r) {
                        is DataStore.Result.Updated -> "Đã cập nhật dữ liệu mới"
                        DataStore.Result.UpToDate -> "Đang dùng bản mới nhất"
                        is DataStore.Result.Failed -> "Chưa cập nhật được: ${r.message}"
                    })
                }
            }
        }
        val mine = DriveHub.userPoints ?: UserPoints(this)
        action("Chia sẻ ${mine.count} điểm đã lưu") {
            if (mine.count == 0) toast("Chưa có điểm nào") else
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, mine.geoJson()), "Chia sẻ điểm đã lưu"))
        }
        AlertDialog.Builder(this).setTitle("Cài đặt").setView(ScrollView(this).apply { addView(col) }).setPositiveButton("Xong", null).show()
    }

    private fun dataInfo(): String {
        val m = DataStore.manifest ?: return "Chưa có dữ liệu bản đồ"
        val checked = if (prefs.lastCheck == 0L) "chưa kiểm tra lần nào" else SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.ROOT).format(Date(prefs.lastCheck))
        return "Bản đồ ngày ${m.osmTimestamp.take(10)}: ${m.cameras} camera, ${m.signs} biển, ${m.taggedRoads} đoạn đường có tốc độ theo biển.${DataStore.roadsManifest?.let { "\nĐường nhỏ ngày ${it.osmTimestamp.take(10)}." } ?: ""}\nKiểm tra lần cuối: $checked\n${m.attribution}"
    }

    // ---------- Tiện ích ----------
    private fun px(v: Int) = (v * dp).toInt()
    private fun weight() = LinearLayout.LayoutParams(0, px(56), 1f)
    private fun button(s: String, f: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; textSize = 16f; setOnClickListener { f() } }
    private fun buttonSize(w: Int) = LinearLayout.LayoutParams(px(w), px(48)).apply { topMargin = px(8) }
    private fun mapButton(s: String, hint: String, f: () -> Unit) = Button(this).apply {
        text = s; contentDescription = hint; isAllCaps = false; textSize = 22f
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(0, 0, 0, 0)
        setTextColor(0xFF14202B.toInt())
        background = RippleDrawable(ColorStateList.valueOf(0x33000000), GradientDrawable().apply { setColor(0xF2FFFFFF.toInt()); cornerRadius = 14 * dp }, null)
        setOnClickListener { f() }
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
