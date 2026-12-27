package sh.portus.adapter.local.files

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the app running for the transfers that start with it in the background, as when another app
 * saves a file on a server: from Android 12 [PortusTransferService] is refused there, and without
 * either the app is frozen within seconds.
 */
class BackgroundTransferJob : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        run.set(this to params)
        return hasWork().also { if (!it) run.set(null) }
    }

    /** Android gives it some minutes at a time; what is left goes on in another run. */
    override fun onStopJob(params: JobParameters): Boolean {
        run.set(null)
        return hasWork()
    }

    private fun hasWork() = PortusTransferService.currentSummary.get().activeCount > 0

    companion object {
        private const val JOB_ID = 4103
        private val run = AtomicReference<Pair<BackgroundTransferJob, JobParameters>?>(null)

        internal fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackgroundTransferJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setExpedited(true) }
                .build()
            context.getSystemService(JobScheduler::class.java)?.schedule(job)
        }

        /** Nothing is left to do. */
        internal fun finish() {
            run.getAndSet(null)?.let { (job, params) -> job.jobFinished(params, false) }
        }
    }
}
