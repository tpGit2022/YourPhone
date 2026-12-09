package com.seeksky.yourdevice.usage

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val USAGE_SYNC_JOB_ID = 1351

internal fun scheduleUsageJob(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    if (scheduler.getPendingJob(USAGE_SYNC_JOB_ID) != null) return
    scheduler.schedule(
        JobInfo.Builder(USAGE_SYNC_JOB_ID, ComponentName(context, UsageSyncJob::class.java))
            .setPeriodic(TimeUnit.HOURS.toMillis(6), TimeUnit.HOURS.toMillis(1))
            .setPersisted(true)
            .build(),
    )
}

class UsageSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = scope.launch {
            val status = syncUsageHistory(applicationContext, scheduleBackground = false)
            jobFinished(params, status == UsageSyncStatus.UNAVAILABLE)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
