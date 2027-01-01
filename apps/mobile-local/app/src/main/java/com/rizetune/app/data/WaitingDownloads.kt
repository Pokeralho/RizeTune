package com.rizetune.app.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.rizetune.app.App
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Tries the waiting downloads (Online.waiting) again with the app closed: Android wakes it once the rest is over and there is internet. */
class WaitingDownloads : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as App; val online = app.api.online
        work = app.scope.launch {
            catching { online.tryWaiting() }.onFailure { android.util.Log.w("RizeTune", "waiting downloads", it) }
            jobFinished(params, false)
            if (online.waiting.value.isNotEmpty()) plan(app, online.restingMs(), again = true)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }

    companion object {
        private const val ID = 7401
        /** Once, [ms] from now or later, never sooner than a quarter of an hour. One that is planned or running stays:
         *  another with its id would stop it, and the app it has just started plans one too. [again]: it has finished. */
        fun plan(ctx: Context, ms: Long, again: Boolean = false) {
            val jobs = ctx.getSystemService(JobScheduler::class.java)
            if (!again && jobs.getPendingJob(ID) != null) return
            val job = JobInfo.Builder(ID, ComponentName(ctx, WaitingDownloads::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(ms.coerceAtLeast(Rest.MIN)).build()
            runCatching { jobs.schedule(job) }.onFailure { android.util.Log.w("RizeTune", "waiting downloads", it) }
        }
    }
}
