package de.zivi.flimmerkiste.skip

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import de.zivi.flimmerkiste.container
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Untersucht am Ladegerät alle Serien, damit die Knöpfe schon beim ersten Anschauen da sind. */
class SkipJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = container.scope.launch {
            val isDone = container.prepareAllSkips()
            // Ist noch etwas offen, kommt Android später wieder.
            jobFinished(params, !isDone)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        private const val ID = 1

        /** Einmal einrichten genügt. Ein vorhandener Auftrag bleibt, sonst begänne seine Wartezeit jedes Mal neu. */
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(ID) != null) return
            val info = JobInfo.Builder(ID, ComponentName(context, SkipJobService::class.java))
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .setPeriodic(TimeUnit.HOURS.toMillis(6))
                .build()
            try {
                scheduler.schedule(info)
            } catch (_: RuntimeException) {
                // Manche Hersteller begrenzen die Aufträge. Dann bleibt es bei der Vorarbeit beim Schauen.
            }
        }
    }
}
