package vn.canhbao.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Tự kiểm tra dữ liệu mới mỗi 12 giờ. Mặc định chỉ tải khi có Wi-Fi vì gói cảnh báo khoảng 13 MB, gói đường nhỏ (mỗi tháng một lần) còn nặng hơn. */
class UpdateWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        DataStore.open(applicationContext)
        return when (DataStore.update(applicationContext)) {
            is DataStore.Result.Failed -> if (runAttemptCount < 3) Result.retry() else Result.failure()
            else -> {
                Prefs(applicationContext).lastCheck = System.currentTimeMillis()
                Result.success()
            }
        }
    }

    companion object {
        fun schedule(ctx: Context) {
            val net = if (Prefs(ctx).wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val req = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(net).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("cap-nhat-du-lieu", ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
