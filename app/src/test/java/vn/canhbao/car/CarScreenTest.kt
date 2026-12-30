package vn.canhbao.car

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.car.app.HandshakeInfo
import androidx.car.app.model.MessageTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import vn.canhbao.core.AlertEngine
import vn.canhbao.core.DriveState
import vn.canhbao.core.Event
import vn.canhbao.core.Fix
import vn.canhbao.core.Geo
import vn.canhbao.core.Kind
import vn.canhbao.core.MapTiles
import vn.canhbao.core.Over
import vn.canhbao.core.Poi
import vn.canhbao.core.Pose
import vn.canhbao.core.SmallSource
import vn.canhbao.core.TileCodec
import vn.canhbao.core.TileSource
import vn.canhbao.ui.HudRenderer
import vn.canhbao.ui.MapCamera
import java.io.File
import java.util.zip.ZipFile

/** Màn hình Android Auto chạy với thư viện giả lập xe của Google: khuôn mẫu phải hợp lệ, và vẽ ảnh ở cỡ màn hình xe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarScreenTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun `chua co quyen thi hien man hinh xin quyen`() {
        val screen = DriveScreen(TestCarContext.createCarContext(app))
        assertTrue(screen.onGetTemplate() is MessageTemplate)
    }

    @Test fun `co quyen thi hien ban do va nhan be mat ve`() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val car = TestCarContext.createCarContext(app)
        val screen = DriveScreen(car)
        val c = ScreenController(screen).moveToState(Lifecycle.State.STARTED)
        try {
            // Chưa biết đời xe thì coi như đời cũ, không có nút bản đồ.
            assertNull((screen.onGetTemplate() as NavigationTemplate).mapActionStrip)
            car.updateHandshakeInfo(HandshakeInfo("host", CarAppApiLevels.LEVEL_2))
            val t = screen.onGetTemplate() as NavigationTemplate
            assertEquals("Nút kéo, phóng to, thu nhỏ, về xe", 4, t.mapActionStrip?.actions?.size)
            assertNotNull(car.getCarService(TestAppManager::class.java).surfaceCallback)
        } finally {
            c.moveToState(Lifecycle.State.DESTROYED)
        }
    }

    @Test fun `canh bao noi tren xe dung noi dung`() {
        val screen = DriveScreen(TestCarContext.createCarContext(app))
        val poi = Poi(Kind.AI_CAMERA, 1, 0, 0, -1, 21.0, 105.8, "Hai Bà Trưng - Quán Sứ")
        val a = screen.alertFor(Event.Ahead(poi, 250, false, ""))
        assertEquals("Camera AI phạt nguội", a.title.toString())
        assertEquals("Còn 250 m · Hai Bà Trưng - Quán Sứ", a.subtitle.toString())
    }

    @Test fun `ve man hinh xe tren pho that`() {
        val s = driveHaiBaTrung()
        assertEquals("Phố Hai Bà Trưng", s.road?.name)
        assertTrue("Phải thấy camera phía trước, đang có ${s.upcoming.map { "${it.poi.kind} ${it.distance} m" }}", s.upcoming.any { it.poi.kind == Kind.AI_CAMERA })
        shot("xe-1280x720-ngay", 1280, 720, 1.33f, s, false)
        shot("xe-1280x720-dem", 1280, 720, 1.33f, s, true)
        shot("xe-800x480-ngay", 800, 480, 1f, s, false)
        shot("xe-1920x720-qua-toc-do", 1920, 720, 1.33f, s.copy(speedKmh = 62, over = Over.OVER), true)
        shot("xe-1280x720-thu-nho", 1280, 720, 1.33f, s, false, MapCamera().apply { zoomBy(0.25f) })
        shot("xe-1280x720-phong-to", 1280, 720, 1.33f, s, false, MapCamera().apply { zoomBy(2.5f) })
        // Kéo đi xa 30 km về phía nam rồi thu nhỏ cả vùng: vẫn phải có đường.
        val far = MapCamera().apply {
            northUp = true
            frame(Pose(s.fix!!.lat, s.fix!!.lon, s.heading), 0, 1.33f, 0)
            repeat(100) { panBy(0f, -380f, 0) }
        }
        val b = shot("xe-1280x720-keo-xa", 1280, 720, 1.33f, s, false, far)
        // Chỗ này không có đường lớn nào trong 900 m: có nét trên nền tức là đường nhỏ đã vẽ. Bỏ cột trái vì có đồng hồ.
        if (File(System.getProperty("roadsZip") ?: "").exists()) {
            val bg = 0xFFE9EDF0.toInt() // nền ban ngày của HudRenderer
            var ink = 0
            for (y in 0 until 720 step 2) for (x in 440 until 1280 step 2) if (b.getPixel(x, y) != bg) ink++
            assertTrue("Phải thấy đường nhỏ, đang có $ink điểm ảnh", ink > 1000)
        }
        far.zoomBy(0.03f)
        shot("xe-1280x720-ca-vung", 1280, 720, 1.33f, s, false, far)
    }

    /** Cùng đường chạy với tools/smoke.sh. */
    private fun driveHaiBaTrung(): DriveState {
        val f = File(System.getProperty("dataZip") ?: "")
        assumeTrue("Chưa có dist/vn-data.zip", f.exists())
        val e = AlertEngine(realTiles)
        val heading = Geo.bearing(21.02655, 105.84560, 21.02655 - 0.0000350, 105.84560 + 0.0000890).toFloat()
        var s = DriveState.EMPTY
        // Giây 24: camera kế tiếp còn khoảng 190 m, trong tầm nhìn trước 250 m ở 35 km/h.
        for (i in 0..24) s = e.update(Fix(21.02655 - i * 0.0000350, 105.84560 + i * 0.0000890, 9.8f, heading, 6f, i * 1000L)).first
        return s
    }

    private val realTiles = TileSource { a, b ->
        ZipFile(System.getProperty("dataZip")!!).use { z ->
            z.getEntry(TileCodec.tileName(a, b))?.let { t -> TileCodec.decode(z.getInputStream(t).use { it.readBytes() }) }
        }
    }

    private val smallTiles = SmallSource { a, b ->
        val f = File(System.getProperty("roadsZip") ?: "")
        if (!f.exists()) null else ZipFile(f).use { z ->
            z.getEntry(TileCodec.tileName(a, b))?.let { t -> TileCodec.decodeSmall(a, b, z.getInputStream(t).use { it.readBytes() }) }
        }
    }

    private fun shot(name: String, w: Int, h: Int, d: Float, s: DriveState, night: Boolean, camera: MapCamera = MapCamera()): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        HudRenderer(MapTiles(realTiles, { it.run() }, smallSource = smallTiles)).draw(Canvas(b), Rect(0, 0, w, h), d, s, night, camera = camera)
        val dir = File(System.getProperty("shots") ?: return b).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return b
    }
}
