package app.orbit

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = OrbitApp.instance
        if (!OrbitApp.isConfigured(applicationContext)) return@withContext Result.success()
        try {
            app.client.setNetworkActive(true)
            app.events.publish(applicationContext, app.client.sync(System.currentTimeMillis().toULong()))
            Result.success()
        } catch (e: Exception) {
            Result.success() // try again on the next run, not in a retry loop
        } finally {
            app.client.setNetworkActive(false)
        }
    }
}

/** Hourly "have you moved?" check; runs only while online (see OrbitApp). */
class LocateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (OrbitApp.isConfigured(applicationContext)) LocationService.hourlyCheck?.invoke()
        return Result.success()
    }
}
