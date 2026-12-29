package vn.canhbao.drive

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarNotificationManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import vn.canhbao.MainActivity
import vn.canhbao.R
import vn.canhbao.core.DriveState
import vn.canhbao.core.Event

/** Giữ cảnh báo chạy khi tắt màn hình hoặc khi đang mở Google Maps. */
class DriveService : Service(), DriveHub.Listener {
    private var lastText = ""

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RUN, "Đang chạy", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Cảnh báo trên màn hình xe", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // đã có giọng nói
            enableVibration(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, "Cảnh báo khi đang mở app", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, ID_RUN, notification("Đang chờ GPS"), type)
        } catch (e: Exception) {
            // Android 12+ có thể từ chối khi khởi động từ nền: màn hình xe vẫn tự giữ GPS.
            Log.w("DriveService", "Không chạy nền được", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!DriveHub.acquire(this, HOLDER)) { stopSelf(); return START_NOT_STICKY }
        running = true
        DriveHub.addListener(this)
        DriveHub.notifyListeners()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        DriveHub.removeListener(this)
        DriveHub.release(HOLDER)
        super.onDestroy()
    }

    override fun onState(state: DriveState) {
        if (!running) return
        val lim = state.limit?.let { "giới hạn ${it.kmh}" } ?: "chưa rõ giới hạn"
        val text = if (state.fix == null) "Đang chờ GPS" else listOfNotNull(state.road?.title?.ifEmpty { null }, lim).joinToString(", ")
        if (text == lastText) return
        lastText = text
        getSystemService(NotificationManager::class.java).notify(ID_RUN, notification(text))
    }

    /** Khi trên xe đang mở app khác (Google Maps), hiện cảnh báo nổi trên màn hình xe. */
    override fun onEvents(events: List<Event>) {
        if (carScreenVisible) return
        val e = events.firstOrNull { it is Event.Ahead && it.poi.kind.camera } ?: return
        val ahead = e as Event.Ahead
        val title = ahead.poi.describe()
        val text = listOfNotNull("Còn ${ahead.distance} m", ahead.poi.label.ifEmpty { null }).joinToString(" · ")
        // Đang nhìn app trên điện thoại thì không để thông báo nổi che cảnh báo trong app; màn hình xe vẫn hiện nổi.
        val b = NotificationCompat.Builder(this, if (phoneScreenVisible) CH_QUIET else CH_ALERT)
            .setSmallIcon(R.drawable.ic_camera).setContentTitle(title).setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION).setOnlyAlertOnce(false).setTimeoutAfter(12_000)
            .extend(CarAppExtender.Builder().setContentTitle(title).setContentText(text).setSmallIcon(R.drawable.ic_camera).setImportance(NotificationManager.IMPORTANCE_HIGH).build())
        CarNotificationManager.from(this).notify(ID_ALERT, b)
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CH_RUN)
        .setSmallIcon(R.drawable.ic_camera).setContentTitle("Đang cảnh báo giao thông").setContentText(text)
        .setOngoing(true).setSilent(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, "Dừng", PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    companion object {
        private const val HOLDER = "service"
        private const val CH_RUN = "run"
        private const val CH_ALERT = "alert"
        private const val CH_QUIET = "alert-quiet"
        private const val ID_RUN = 1
        private const val ID_ALERT = 2
        private const val ACTION_STOP = "stop"

        @Volatile var running = false
            private set
        @Volatile var carScreenVisible = false
        @Volatile var phoneScreenVisible = false

        fun start(ctx: Context): Boolean = try {
            ctx.startForegroundService(Intent(ctx, DriveService::class.java))
            true
        } catch (e: Exception) {
            Log.w("DriveService", "Hệ thống không cho khởi động từ nền", e)
            false
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, DriveService::class.java)) }
    }
}
