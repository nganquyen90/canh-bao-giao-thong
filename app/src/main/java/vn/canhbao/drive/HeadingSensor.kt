package vn.canhbao.drive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import vn.canhbao.core.HeadingFusion
import kotlin.math.atan2
import kotlin.math.hypot

/** Đọc con quay và la bàn, đưa góc xoay của máy vào [HeadingFusion]. Chỉ chạy khi có màn hình đang xem bản đồ. */
class HeadingSensor(ctx: Context, private val fusion: HeadingFusion, private val onChange: () -> Unit) : SensorEventListener {
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private val compass: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    // Loại này không dùng từ trường nên không bị vỏ xe làm lệch.
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: compass
    private val vec = FloatArray(4)
    private val m = FloatArray(9)
    private var on = false

    fun start() {
        if (on) return
        on = true
        gyro?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        if (compass != null && compass !== gyro) sm.registerListener(this, compass, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        if (!on) return
        on = false
        sm.unregisterListener(this)
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        if (e.values.size < 4) return
        // Một số máy trả hơn 4 số và hàm đổi ma trận sẽ báo lỗi.
        System.arraycopy(e.values, 0, vec, 0, 4)
        SensorManager.getRotationMatrixFromVector(m, vec)
        // Hướng "phía trước" của máy: cạnh trên màn hình cộng với mặt lưng, đúng cả khi máy nằm phẳng lẫn dựng đứng trên giá.
        var ux = 0f
        var uy = 0f
        when (display?.rotation) { Surface.ROTATION_90 -> ux = 1f; Surface.ROTATION_180 -> uy = -1f; Surface.ROTATION_270 -> ux = -1f; else -> uy = 1f }
        val east = m[0] * ux + m[1] * uy - m[2]
        val north = m[3] * ux + m[4] * uy - m[5]
        if (hypot(east, north) < 0.35f) return
        val deg = Math.toDegrees(atan2(east, north).toDouble())
        val now = SystemClock.elapsedRealtime()
        if (e.sensor.type == gyro?.type) fusion.onYaw(deg, now)
        if (e.sensor.type == compass?.type) fusion.onCompass(deg, now)
        onChange()
    }
}
