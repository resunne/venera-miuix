package com.venera.compose.sync

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * WebDAV 周期性自动同步。
 *
 * 口径由用户拍板：**先上传本机备份，再恢复云端最新一份**。不做"云端为准覆盖本机"，
 * 导入走 [BackupManager.importBackup] 的合并语义（已存在的收藏不重复写）。
 *
 * 为什么不是 `PeriodicWorkRequest`：WorkManager 的周期任务硬下限是 15 分钟，
 * 而用户要 2 分钟粒度。这里用一次性任务 + 完成后续排下一趟来实现同样的周期语义，
 * 代价是每轮都是一笔新 work，但换来了真正可配的短周期。
 *
 * 失败不 `Result.retry()`：下一趟已经排在后面，WorkManager 的指数退避只会在
 * "服务器一直不通"时白白把任务堆起来。日志必须留下，静默失败最难查。
 */
class WebDavAutoSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val manager = WebDavSyncManager.getInstance(applicationContext)
        val config = manager.getConfig()
        if (!config.autoSync || config.serverUrl.isBlank()) return Result.success()

        val outcome = try {
            val syncResult = manager.syncNow()
            if (syncResult.isFailure) {
                Log.w(
                    TAG,
                    "WebDAV 自动同步失败：${syncResult.exceptionOrNull()?.message}",
                    syncResult.exceptionOrNull(),
                )
            } else {
                Log.i(TAG, "WebDAV 自动同步完成：${syncResult.getOrNull()}")
            }
            Result.success()
        } catch (e: Exception) {
            Log.w(TAG, "WebDAV 自动同步抛异常", e)
            Result.success()
        }

        // 再排下一趟；任务跑到一半用户关了开关就不续，避免关掉后还阴魂不散。
        val latest = manager.getConfig()
        if (latest.autoSync && latest.serverUrl.isNotBlank()) {
            WebDavAutoSyncScheduler.scheduleNext(applicationContext, latest.autoSyncIntervalMinutes)
        }
        return outcome
    }

    private companion object {
        const val TAG = "WebDavAutoSync"
    }
}

/** 周期任务的注册与取消入口。 */
object WebDavAutoSyncScheduler {

    private const val WORK_NAME = "venera_webdav_auto_sync"

    /**
     * 允许的最小周期。WorkManager 的一次性任务没有 15 分钟限制，
     * 所以这里按用户要求放到 2 分钟；再短就没有意义（同步本身要联网打包）。
     */
    const val MIN_INTERVAL_MINUTES = 2L

    /** 用户在输入框里填的分钟数 → 真正下发的周期；低于下限的值按最小周期下发。 */
    fun normalizeIntervalMinutes(raw: Long): Long =
        if (raw < MIN_INTERVAL_MINUTES) MIN_INTERVAL_MINUTES else raw

    /** 开启（或按新周期改写）周期同步。任意已连接网络都执行，不要求充电。 */
    fun enable(context: Context, intervalMinutes: Long) = scheduleNext(context, intervalMinutes)

    /** 排下一趟；workers 在收尾时也会调它，所以必须是 internal。 */
    internal fun scheduleNext(context: Context, intervalMinutes: Long) {
        val minutes = normalizeIntervalMinutes(intervalMinutes)
        val request = OneTimeWorkRequestBuilder<WebDavAutoSyncWorker>()
            .setInitialDelay(minutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    fun disable(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
    }
}
