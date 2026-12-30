package vn.canhbao.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import vn.canhbao.core.DriveState
import vn.canhbao.core.MapTiles
import vn.canhbao.core.MotionModel
import vn.canhbao.data.DataStore
import vn.canhbao.drive.DriveHub

/**
 * Bản đồ trên điện thoại: vẽ liên tục khi xe chạy. Chụm hai ngón để phóng to thu nhỏ, một ngón để kéo, vuốt nhanh để trôi xa,
 * chạm hai lần để phóng to.
 */
@SuppressLint("ViewConstructor")
class MapView(ctx: Context, private val onCameraChange: () -> Unit) : View(ctx) {
    private val hud = HudRenderer(MapTiles(DataStore, HudRenderer.loader, { DataStore.mapGeneration }, DataStore.smallRoads) { postInvalidate() })
    private val motion = MotionModel()
    private val area = Rect()
    val camera = MapCamera()
    private var state: DriveState = DriveState.EMPTY
    private var idle = true
    private var wasMoved = false

    fun show(s: DriveState, idle: Boolean) {
        state = s
        this.idle = idle
        motion.onState(s)
        invalidate()
    }

    fun zoom(factor: Float) { camera.zoomBy(factor, smooth = true); changed() }
    fun recenter() { camera.recenter(); changed() }
    fun northUp(on: Boolean) { camera.northUp = on; if (!on) camera.follow(); changed() }

    private fun changed() { invalidate(); notifyCamera() }

    private fun notifyCamera() { if (camera.moved != wasMoved) { wasMoved = camera.moved; onCameraChange() } }

    override fun onDraw(c: Canvas) {
        area.set(0, 0, width, height)
        val now = SystemClock.elapsedRealtime()
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val pose = motion.frame(now, DriveHub.headingNow(now))
        hud.config = DriveHub.mapConfig
        hud.userCameras = DriveHub.userCameras
        hud.draw(c, area, resources.displayMetrics.density, state, night, if (idle) "Bấm Bắt đầu để nhận cảnh báo" else null, pose, camera, now)
        if (motion.active || camera.active) postInvalidateOnAnimation()
        // Bản đồ có thể vừa tự quay về xe: ẩn nút sau khi vẽ xong.
        if (camera.moved != wasMoved) post { notifyCamera() }
    }

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastX = 0f
        private var lastY = 0f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { lastX = d.focusX; lastY = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            camera.zoomBy(d.scaleFactor, fx = d.focusX - hud.anchorX, fy = d.focusY - hud.anchorY)
            // Đang xem chỗ khác thì hai ngón vừa chụm vừa kéo được.
            if (camera.free) camera.panBy(d.focusX - lastX, d.focusY - lastY, SystemClock.elapsedRealtime())
            lastX = d.focusX
            lastY = d.focusY
            changed()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { camera.halt(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean { zoom(1.6f); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1 || scaler.isInProgress) return true
            camera.panBy(-dx, -dy, SystemClock.elapsedRealtime())
            changed()
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e2.pointerCount > 1 || scaler.isInProgress) return true
            camera.fling(vx, vy)
            invalidate()
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility") // có nút phóng to, thu nhỏ riêng cho người dùng trình đọc màn hình
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }
}
