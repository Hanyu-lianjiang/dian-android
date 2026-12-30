package fr.kdns.weiyun.dormmonitor

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Network-constrained retries plus a persisted safety net for deferred/missed alarms. */
class RefreshJobService : JobService() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = scope.launch {
            try {
                val retry = WidgetSync.runJob(applicationContext)
                jobFinished(params, retry)
            } finally {
                running.remove(params.jobId, coroutineContext[Job])
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return SessionStore.hasSession(this) && DormWidgetProvider.getWidgetIds(this).isNotEmpty()
    }

    override fun onDestroy() {
        scope.cancel()
        running.clear()
        super.onDestroy()
    }

    internal companion object {
        private const val RETRY = 27106
        private const val PERIODIC = 27107

        private fun builder(context: Context, id: Int) =
            JobInfo.Builder(id, ComponentName(context, RefreshJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)

        private fun register(scheduler: JobScheduler, job: JobInfo) {
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                Log.w("RefreshJobService", "The system declined widget job ${job.id}")
            }
        }

        fun enqueueRetry(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(RETRY) == null) {
                register(scheduler, builder(context, RETRY).setMinimumLatency(0).build())
            }
        }

        fun ensurePeriodic(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(PERIODIC) == null) {
                register(scheduler, builder(context, PERIODIC).setPeriodic(15 * 60_000L).setPersisted(true).build())
            }
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.apply {
                cancel(RETRY)
                cancel(PERIODIC)
            }
        }
    }
}
