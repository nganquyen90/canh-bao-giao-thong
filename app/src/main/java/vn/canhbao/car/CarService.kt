package vn.canhbao.car

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import vn.canhbao.R
import vn.canhbao.core.DriveState
import vn.canhbao.core.Event
import vn.canhbao.core.Kind
import vn.canhbao.core.MapTiles
import vn.canhbao.core.MotionModel
import vn.canhbao.data.DataStore
import vn.canhbao.data.Prefs
import vn.canhbao.drive.DriveHub
import vn.canhbao.drive.DriveService
import vn.canhbao.ui.HudRenderer
import vn.canhbao.ui.MapCamera

/** Điểm vào của Android Auto. */
class CarService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onCreateSession(): Session = DriveSession()
}

class DriveSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen = DriveScreen(carContext)
}

class DriveScreen(ctx: CarContext) : Screen(ctx), DefaultLifecycleObserver, SurfaceCallback, DriveHub.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val hud = HudRenderer(MapTiles(DataStore, HudRenderer.loader, { DataStore.mapGeneration }, DataStore.smallRoads) { main.post(::schedule) })
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var density = 1f
    private var area = Rect()
    private var alertId = 100

    // Vẽ liên tục khi xe chạy, khoảng 30 khung mỗi giây.
    private val motion = MotionModel()
    private val camera = MapCamera()
    private var visible = false
    private var ticking = false
    private var hardware = true
    private val tick = Choreographer.FrameCallback { ticking = false; render() }

    init { lifecycle.addObserver(this) }

    // ---------- Vòng đời ----------
    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        startDriving()
    }

    override fun onStart(owner: LifecycleOwner) {
        DriveService.carScreenVisible = true
        visible = true
        DriveHub.addListener(this)
        DriveHub.viewer(HOLDER, true)
    }

    override fun onStop(owner: LifecycleOwner) {
        DriveService.carScreenVisible = false
        visible = false
        DriveHub.viewer(HOLDER, false)
        DriveHub.removeListener(this)
    }

    override fun onDestroy(owner: LifecycleOwner) { DriveHub.release(HOLDER) }

    private fun startDriving() {
        if (!DriveHub.acquire(carContext, HOLDER)) return
        // Chạy thêm dịch vụ nền để vẫn cảnh báo khi chuyển sang Google Maps trên xe.
        if (!DriveService.running) DriveService.start(carContext)
    }

    // ---------- Khuôn mẫu ----------
    override fun onGetTemplate(): Template {
        if (!DriveHub.hasPermission(carContext)) return permissionTemplate()
        val muted = !Prefs(carContext).voice
        val b = NavigationTemplate.Builder().setActionStrip(
            ActionStrip.Builder()
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_add_camera)).setOnClickListener(::reportCamera).build())
                .addAction(Action.Builder().setIcon(icon(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)).setOnClickListener(::toggleVoice).build())
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_north)).setOnClickListener(::toggleNorth).build())
                .build(),
        )
        // Xe đời cũ không có kéo, phóng to bản đồ. Phải có nút kéo thì xe mới chuyển thao tác chạm cho app.
        if (carApi() >= 2) b.setMapActionStrip(
            ActionStrip.Builder()
                .addAction(Action.Builder(Action.PAN).setIcon(icon(R.drawable.ic_pan)).build())
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_zoom_in)).setOnClickListener { camera.zoomBy(1.5f, smooth = true); schedule() }.build())
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_zoom_out)).setOnClickListener { camera.zoomBy(1 / 1.5f, smooth = true); schedule() }.build())
                .addAction(Action.Builder().setIcon(icon(R.drawable.ic_recenter)).setOnClickListener { camera.recenter(); schedule() }.build())
                .build(),
        )
        return b.build()
    }

    private fun carApi() = try { carContext.carAppApiLevel } catch (e: IllegalStateException) { 1 }

    private fun permissionTemplate(): Template =
        MessageTemplate.Builder("App cần quyền vị trí chính xác để biết xe đang ở đường nào.")
            .setHeaderAction(Action.APP_ICON)
            .addAction(
                Action.Builder().setTitle("Cấp quyền").setOnClickListener(
                    ParkedOnlyOnClickListener.create {
                        carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { _, _ ->
                            startDriving()
                            invalidate()
                        }
                    },
                ).build(),
            ).build()

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    private fun reportCamera() {
        val text = DriveHub.report(Kind.TRAFFIC_CAMERA)?.let { "Đã lưu camera tại đây" } ?: "Chưa có GPS, chưa lưu được"
        CarToast.makeText(carContext, text, CarToast.LENGTH_SHORT).show()
    }

    private fun toggleVoice() {
        val p = Prefs(carContext)
        p.voice = !p.voice
        CarToast.makeText(carContext, if (p.voice) "Đã bật giọng nói" else "Đã tắt giọng nói", CarToast.LENGTH_SHORT).show()
        invalidate()
    }

    private fun toggleNorth() {
        val p = Prefs(carContext)
        p.northUp = !p.northUp
        camera.northUp = p.northUp
        if (!p.northUp) camera.follow()
        CarToast.makeText(carContext, if (p.northUp) "Bản đồ để hướng bắc ở trên" else "Bản đồ xoay theo hướng xe chạy", CarToast.LENGTH_SHORT).show()
        schedule()
    }

    // ---------- Trạng thái ----------
    override fun onState(state: DriveState) { camera.northUp = Prefs(carContext).northUp; motion.onState(state); schedule() }
    override fun onHeading() = schedule()

    override fun onEvents(events: List<Event>) {
        if (carContext.carAppApiLevel < 5) return
        val e = events.filterIsInstance<Event.Ahead>().firstOrNull { it.poi.kind.camera && !it.near } ?: return
        try {
            carContext.getCarService(AppManager::class.java).showAlert(alertFor(e))
        } catch (ex: Exception) {
            Log.w("DriveScreen", "Xe không hiện được cảnh báo", ex)
        }
    }

    internal fun alertFor(e: Event.Ahead): Alert =
        Alert.Builder(alertId++, CarText.create(e.poi.describe()), 8_000L)
            .setIcon(icon(R.drawable.ic_camera))
            .setSubtitle(CarText.create(listOfNotNull("Còn ${e.distance} m", e.poi.label.ifEmpty { null }).joinToString(" · ")))
            .setCallback(object : AlertCallback {
                override fun onCancel(reason: Int) {}
                override fun onDismiss() {}
            }).build()

    // ---------- Vẽ ----------
    override fun onSurfaceAvailable(c: SurfaceContainer) {
        surface = c.surface
        width = c.width
        height = c.height
        density = (c.dpi / 160f).coerceAtLeast(0.75f)
        render()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) { area = Rect(visibleArea); render() }

    override fun onSurfaceDestroyed(c: SurfaceContainer) {
        surface?.release()
        surface = null
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        camera.halt()
        camera.panBy(-distanceX, -distanceY, SystemClock.elapsedRealtime())
        schedule()
    }

    override fun onFling(velocityX: Float, velocityY: Float) { camera.fling(velocityX, velocityY); schedule() }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        camera.zoomBy(scaleFactor, fx = focusX - hud.anchorX, fy = focusY - hud.anchorY)
        schedule()
    }

    private fun schedule() {
        if (ticking || !visible || surface == null) return
        ticking = true
        Choreographer.getInstance().postFrameCallbackDelayed(tick, 20L)
    }

    /** Vẽ bằng GPU cho mượt; xe nào không cho thì quay về cách vẽ thường. */
    private fun lock(s: Surface): Canvas? {
        if (hardware) try { return s.lockHardwareCanvas() } catch (e: Exception) { hardware = false; Log.w("DriveScreen", "Không vẽ được bằng GPU", e) }
        return s.lockCanvas(null)
    }

    private fun render() {
        val s = surface ?: return
        if (!s.isValid || width == 0) return
        try {
            val canvas = lock(s) ?: return
            val now = SystemClock.elapsedRealtime()
            hud.config = DriveHub.mapConfig
            hud.userCameras = DriveHub.userCameras
            try {
                hud.draw(canvas, area, density, DriveHub.state, carContext.isDarkMode, null, motion.frame(now, DriveHub.headingNow(now)), camera, now)
            } finally {
                s.unlockCanvasAndPost(canvas)
            }
        } catch (e: Exception) {
            // Xe có thể thu hồi bề mặt giữa chừng khi chuyển app.
            Log.w("DriveScreen", "Không vẽ được", e)
            return
        }
        if (motion.active || camera.active) schedule()
    }

    private companion object { const val HOLDER = "car" }
}
